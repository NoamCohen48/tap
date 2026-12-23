package io.github.noamcohen48.tap.daemon.appmap

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.AppMap
import io.github.noamcohen48.tap.api.v1.CrawlReport
import io.github.noamcohen48.tap.api.v1.EditMapRequest
import io.github.noamcohen48.tap.api.v1.EvidenceScreen
import io.github.noamcohen48.tap.api.v1.HistoryEntry
import io.github.noamcohen48.tap.api.v1.HistoryIssue
import io.github.noamcohen48.tap.api.v1.HistorySelection
import io.github.noamcohen48.tap.api.v1.MapScreen
import io.github.noamcohen48.tap.api.v1.SavedMap
import io.github.noamcohen48.tap.api.v1.UnopenedControl
import io.github.noamcohen48.tap.daemon.core.EvidenceStore
import io.github.noamcohen48.tap.daemon.core.atomicPrivateFile
import io.github.noamcohen48.tap.daemon.core.privateDirectory
import io.github.noamcohen48.tap.daemon.core.privateFile
import io.github.noamcohen48.tap.daemon.storage.ExportedMapHeader
import io.github.noamcohen48.tap.daemon.storage.ExportedMapPart
import io.github.noamcohen48.tap.daemon.storage.StoredCrawl
import io.github.noamcohen48.tap.daemon.storage.StoredMap
import io.github.noamcohen48.tap.daemon.storage.StoredMapEdit
import io.github.noamcohen48.tap.daemon.storage.StoredMapLane
import io.github.noamcohen48.tap.daemon.storage.StoredMapStep
import io.github.noamcohen48.tap.daemon.storage.StoredMerge
import io.github.noamcohen48.tap.daemon.storage.StoredRename
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID

/** Why a call on a saved map failed; the message is for people. */
class SavedMapException(
    val problem: Problem,
    message: String,
) : RuntimeException(message) {
    enum class Problem { NOT_FOUND, NAME_TAKEN, NOT_APPLICABLE, STORAGE }
}

/**
 * The app maps people keep, under [root]: per map its steps, trimmed ([MapSteps]) and without
 * redrawing anything, the pictures of its looks and its edits (`maps.proto`). A map is drawn from
 * them each time by the same rule as one from history, so a better rule improves old maps too.
 *
 * What a call writes becomes part of the map with its last file, `map.pb`; before that it is in a
 * directory of its own, or a lane file that says more than `map.pb` knows, which adding again repeats.
 */
internal class SavedMaps(
    private val root: Path,
    private val reader: AppMapReader,
    private val screen: (evidenceId: String) -> EvidenceScreen?,
    private val picture: (evidenceId: String) -> ByteString?,
    private val maxBytes: Long = MAX_BYTES,
    private val maxVisits: Int = MapFeed.MAX_VISITS,
    private val freeBytes: (Path) -> Long = { Files.getFileStore(it).usableSpace },
    private val now: () -> Long = System::currentTimeMillis,
) {
    private class Drawn(
        val map: AppMap,
        val builder: AppMapBuilder,
        /** The picture's file by evidence id. */
        val pictures: Map<String, String>,
    )

    private val mutex = Mutex()
    private val drawn =
        object : LinkedHashMap<String, Drawn>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<String, Drawn>) = size > CACHED
        }
    private var recovered = false

    suspend fun list(): List<SavedMap> = locked { names().mapNotNull { name -> runCatching { saved(load(name)) }.getOrNull() }.sortedBy { it.name } }

    suspend fun map(name: String): AppMap = locked { draw(load(name)).map }

    /** Which screen of the map [screen] is; null when it does not show the map's app. */
    suspend fun locate(
        name: String,
        screen: StepScreen,
    ): AppMapBuilder.Located? = locked { draw(load(name)).builder.locate(screen) }

    suspend fun packageName(name: String): String = locked { load(name).packageName }

    /** Gives the steps and corrections of the map to [side], only the steps of [version] unless it is empty. */
    suspend fun replay(
        name: String,
        version: String,
        side: MapComparison.Side,
    ) = locked {
        val stored = load(name)
        val devices = if (version.isEmpty()) null else draw(stored).map.ofVersion(version)
        side.correct(stored)
        var room = true
        for (lane in stored.lanesList) {
            if (!room || (devices != null && lane.attachedDeviceId !in devices)) continue
            MessageReader.steps(lane(name, lane)) { step ->
                room = side.take(step.entry) { step.screen.takeIf { step.hasScreen() } }
                room
            }
        }
    }

    suspend fun picture(
        name: String,
        evidenceId: String,
    ): ByteString =
        locked {
            val file = draw(load(name)).pictures[evidenceId]?.let { directory(name).resolve(PICTURES).resolve("$it.jpg") }
            if (file == null || !Files.exists(file, NOFOLLOW_LINKS)) {
                throw SavedMapException(SavedMapException.Problem.NOT_FOUND, "Map $name keeps no picture of step $evidenceId")
            }
            privateFile(file)
            ByteString.copyFrom(Files.readAllBytes(file))
        }

    suspend fun delete(name: String) =
        locked {
            load(name)
            drawn.remove(name)
            // Without its map.pb it is no map any more, whatever happens to the rest.
            Files.delete(directory(name).resolve(MAP))
            deleteTree(directory(name))
        }

    /**
     * Adds what [selection] has and the map has not; returns the map and how many visits are new.
     * With [crawl], the paths of the selection are a crawler's and this is what it did not open.
     */
    suspend fun add(
        name: String,
        selection: HistorySelection,
        packageName: String,
        crawl: CrawlReport? = null,
    ): Pair<SavedMap, Int> =
        locked {
            crawl?.unopenedList?.let(::check)
            val old = find(name)
            require(old == null || packageName.isEmpty() || packageName == old.packageName) {
                "map $name is of ${old?.packageName}, not $packageName"
            }
            val app = old?.packageName ?: packageName.ifEmpty { reader.mainPackage(selection) } ?: throw noScreens("any app")
            Addition(name, old, app).use { addition ->
                val issues =
                    reader.read(selection) { entry ->
                        addition.take(entry)
                        true
                    }
                if (!addition.shown) throw noScreens(app)
                addition.commit(issues, crawl) to addition.visits
            }
        }

    private fun check(controls: List<UnopenedControl>) {
        require(controls.size <= MAX_UNOPENED) { "a crawl report has at most $MAX_UNOPENED controls" }
        controls.forEach {
            require(it.control.length <= MAX_NAME && it.detail.length <= MAX_DETAIL) {
                "a control's name has at most $MAX_NAME characters and its detail $MAX_DETAIL"
            }
        }
    }

    private fun noScreens(app: String) =
        SavedMapException(
            SavedMapException.Problem.NOT_APPLICABLE,
            "The selected history kept no screen of $app: run with screens kept with each step (EvidencePolicy.before_input)",
        )

    /** Makes one correction or takes one back; returns the map after it. */
    suspend fun edit(request: EditMapRequest): AppMap =
        locked {
            val stored = load(request.mapName)
            val changed = stored.toBuilder().setUpdatedAtMs(now())
            if (request.hasUndoEditId()) {
                val index = stored.editsList.indexOfFirst { it.id == request.undoEditId }
                if (index < 0) throw missing("edit ${request.undoEditId}", stored.name)
                changed.removeEdits(index)
            } else {
                if (stored.editsCount >= MAX_EDITS) {
                    throw SavedMapException(SavedMapException.Problem.STORAGE, "Map ${stored.name} has $MAX_EDITS edits, which is the most")
                }
                changed.addEdits(change(draw(stored).map, request).setId("e${stored.editsMade + 1}").setAtMs(now())).setEditsMade(stored.editsMade + 1)
            }
            val result = changed.build()
            val map = draw(result, cache = false)
            writeMap(result)
            drawn[result.name] = map
            map.map
        }

    private fun change(
        map: AppMap,
        request: EditMapRequest,
    ): StoredMapEdit.Builder {
        fun screen(id: String): MapScreen = map.screensList.firstOrNull { it.id == id } ?: throw missing("screen $id", map.name)

        fun MapScreen.anchor() = getLooks(0).evidenceId
        val edit = StoredMapEdit.newBuilder()
        return when (request.changeCase) {
            EditMapRequest.ChangeCase.MERGE -> {
                val ids = request.merge.screenIdsList.distinct()
                require(ids.size >= 2) { "a merge needs two screens" }
                val screens = ids.map(::screen).sortedBy(map.screensList::indexOf)
                val others = screens.drop(1).joinToString(", ") { "“${it.name}”" }
                edit
                    .setMerge(StoredMerge.newBuilder().addAllEvidenceIds(screens.map { it.anchor() }))
                    .setSummary("Merged $others into “${screens.first().name}”")
            }

            EditMapRequest.ChangeCase.SEPARATE -> {
                val from = screen(request.separate.screenId)
                val evidenceId = request.separate.evidenceId
                if (from.looksList.none { it.evidenceId == evidenceId }) throw missing("look $evidenceId of screen ${from.id}", map.name)
                if (from.looksCount < 2) {
                    throw SavedMapException(SavedMapException.Problem.NOT_APPLICABLE, "“${from.name}” has only this look")
                }
                edit.setSeparateEvidenceId(evidenceId).setSummary("Separated a look from “${from.name}”")
            }

            EditMapRequest.ChangeCase.RENAME -> {
                val name = request.rename.name.trim()
                require(name.length in 1..MAX_NAME && name.none(Char::isISOControl)) { "a screen's name has 1 to $MAX_NAME characters" }
                val old = screen(request.rename.screenId)
                edit
                    .setRename(StoredRename.newBuilder().setEvidenceId(old.anchor()).setName(name))
                    .setSummary("Renamed “${old.name}” to “$name”")
            }

            EditMapRequest.ChangeCase.HIDE -> {
                val old = screen(request.hide.screenId)
                if (old.hidden) throw SavedMapException(SavedMapException.Problem.NOT_APPLICABLE, "“${old.name}” is hidden already")
                edit.setHideEvidenceId(old.anchor()).setSummary("Hid “${old.name}”")
            }

            EditMapRequest.ChangeCase.UNDO_EDIT_ID, EditMapRequest.ChangeCase.CHANGE_NOT_SET, null -> {
                throw IllegalArgumentException("an edit needs a change")
            }
        }
    }

    /** Writes the map as one file and hands it to [send], outside the lock; the file is then deleted. */
    suspend fun export(
        name: String,
        send: suspend (Path) -> Unit,
    ) {
        val file = root.resolve("$PENDING${UUID.randomUUID()}")
        try {
            locked {
                val map = load(name)
                MessageWriter(file).use { out ->
                    out.write(part { header = ExportedMapHeader.newBuilder().setFormat(FORMAT).setMap(map).build() })
                    pictures(directory(name)).forEach { out.write(part { picture = ByteString.copyFrom(Files.readAllBytes(it)) }) }
                    for (lane in map.lanesList) {
                        MessageReader.steps(lane(name, lane)) { step ->
                            out.write(part { this.step = step })
                            true
                        }
                    }
                }
            }
            send(file)
        } finally {
            withContext(Dispatchers.IO) { Files.deleteIfExists(file) }
        }
    }

    private fun part(set: ExportedMapPart.Builder.() -> Unit): ExportedMapPart = ExportedMapPart.newBuilder().apply(set).build()

    /**
     * Saves the exported map [file] as [name]. The file may come from anywhere: everything in it is
     * checked or trimmed again, and no name in it becomes a path.
     */
    suspend fun import(
        name: String,
        file: Path,
    ): SavedMap =
        locked {
            if (find(name) != null) throw SavedMapException(SavedMapException.Problem.NAME_TAKEN, "There is already a map named $name")
            try {
                read(name, file)
            } catch (damaged: DamagedFileException) {
                throw IllegalArgumentException("the file is not an exported map, or it is damaged: ${damaged.message}")
            }
        }

    private fun read(
        name: String,
        file: Path,
    ): SavedMap {
        MessageReader(file, ExportedMapPart.parser()).use { parts ->
            val first = parts.next()
            require(first != null && first.hasHeader()) { "the file is not an exported map" }
            require(first.header.format == FORMAT) { "the file has format ${first.header.format}, not $FORMAT" }
            val map = first.header.map
            require(map.packageName.length in 1..MAX_PACKAGE) { "the file names no app" }
            return Addition(name, null, map.packageName).use { import(map, parts, it) }
        }
    }

    private fun import(
        map: StoredMap,
        parts: MessageReader<ExportedMapPart>,
        into: Addition,
    ): SavedMap {
        while (true) {
            val part = parts.next() ?: break
            when {
                part.hasPicture() -> into.picture(part.picture)
                part.hasStep() -> into.takeExported(part.step)
            }
        }
        require(into.shown) { "the file has no screen of its app" }
        val edits =
            map.editsList.take(MAX_EDITS).map {
                val edit = it.toBuilder().setId(it.id.take(MAX_NAME)).setSummary(it.summary.take(4 * MAX_NAME))
                if (it.hasRename()) edit.setRename(it.rename.toBuilder().setName(it.rename.name.take(MAX_NAME)))
                edit.build()
            }
        map.crawlsList.forEach { check(it.unopenedList) }
        return into.commit(map.issuesList) {
            it
                .addAllEdits(edits)
                .setEditsMade(maxOf(map.editsMade, edits.size))
                .addAllCrawls(map.crawlsList)
                .setCreatedAtMs(map.createdAtMs)
        }
    }

    /** New steps on their way into map [name] of [app]; nothing of the map changes before [commit]. */
    private inner class Addition(
        private val name: String,
        private val old: StoredMap?,
        private val app: String,
    ) : Closeable {
        /** One device's path; [saved] is the file with its steps so far, read when the first new one comes. */
        private inner class Lane(
            val stored: StoredMapLane,
            val saved: Path?,
        ) {
            val known = HashSet<Long>()

            /** One picture is kept for each look on each screen, told apart as the map does it. */
            private val cards = ScreenCards()
            private val pictured = HashSet<Place>()
            var visits = 0
            var added = 0
            val new: Path = pending.resolve("new-${stored.number}")

            init {
                saved?.let { file ->
                    MessageReader.steps(file) { step ->
                        known += step.entry.sequence
                        seen(step) { true }
                        true
                    }
                }
            }

            /** Counts [step] if it shows the app; true when its picture is the first of its place and [keep] kept it. */
            fun seen(
                step: StoredMapStep,
                keep: () -> Boolean,
            ): Boolean {
                val screen = step.takeIf { it.hasScreen() }?.let { MapFeed.screen(it.entry.evidence, it.screen, app) } ?: return false
                val look = ScreenLook.of(screen, app) ?: return false
                visits++
                val place = Place(cards.place(look, null, screen.locales, screen).index, look.hash)
                return MapSteps.pictured(step) && place !in pictured && keep() && pictured.add(place)
            }

            /** A new file for the lane with the steps so far and the new ones, in the order of their sequence. */
            fun merge(): Path {
                val target = pending.resolve(laneFile(stored))
                MessageWriter(target).use { out ->
                    MessageReader(new, StoredMapStep.parser()).use { fresh ->
                        var next = fresh.next()
                        if (saved != null) {
                            MessageReader.steps(saved) { step ->
                                while (next.let { it != null && it.entry.sequence < step.entry.sequence }) {
                                    out.write(next!!)
                                    next = fresh.next()
                                }
                                out.write(step)
                                true
                            }
                        }
                        while (next != null) {
                            out.write(next!!)
                            next = fresh.next()
                        }
                    }
                    out.commit()
                }
                return target
            }
        }

        private val pending: Path = Files.createDirectory(root.resolve("$PENDING${UUID.randomUUID()}"), OWNER_ONLY)
        private val stored = old?.lanesList.orEmpty().associateBy { it.attachedDeviceId }
        private val lanes = LinkedHashMap<String, Lane>()
        private val writers =
            object : LinkedHashMap<Lane, MessageWriter>(8, 0.75f, true) {
                override fun removeEldestEntry(eldest: Map.Entry<Lane, MessageWriter>): Boolean =
                    (size > OPEN_FILES).also { if (it) eldest.value.close() }
            }
        private var written = 0L
        private val evidenceIds = HashSet<String>()

        /** Whether the selection had a screen of the app, new or not. */
        var shown = false
            private set
        var visits = 0
            private set

        init {
            Files.createDirectory(pending.resolve(PICTURES), OWNER_ONLY)
        }

        /** Adds an entry of kept history. */
        fun take(entry: HistoryEntry) =
            take(entry, { MapFeed.kept(entry)?.let { screen(it.evidenceId) } }) { step ->
                val evidence = step.entry.evidence
                this@SavedMaps.picture(evidence.evidenceId)?.takeIf { !it.isEmpty }?.let(::picture) == evidence.imageSha256
            }

        /** Adds a step of an exported map; its pictures came before it. */
        fun takeExported(step: StoredMapStep) =
            take(step.entry, { step.screen.takeIf { step.hasScreen() } }) {
                val hash = it.entry.evidence.imageSha256
                HASH.matches(hash) && Files.exists(pictureFile(hash))
            }

        /** [keepPicture] says whether the picture of a screen that has none yet is there. */
        private fun take(
            entry: HistoryEntry,
            content: () -> EvidenceScreen?,
            keepPicture: (StoredMapStep) -> Boolean,
        ) {
            if (!MapSteps.matters(entry)) return
            MapFeed.kept(entry)?.let { evidenceIds += it.evidenceId }
            val device = MapSteps.device(entry)
            val lane = lanes.getOrPut(device) { lane(device) }
            if (entry.sequence in lane.known) {
                shown = shown || lane.visits > 0
                return
            }
            var step = MapSteps.trim(entry, content(), app)
            val before = lane.visits
            val keep = lane.seen(step) { keepPicture(step) }
            if (lane.visits > before) {
                shown = true
                visits++
            }
            if (MapSteps.pictured(step) && !keep) step = MapSteps.withoutPicture(step)
            val writer = writers[lane] ?: MessageWriter(lane.new).also { writers[lane] = it }
            writer.write(step)
            lane.known += entry.sequence
            lane.added++
        }

        private fun lane(device: String): Lane {
            stored[device]?.let { return Lane(it, lane(name, it)) }
            // Lanes this addition did not touch keep their numbers.
            val number = 1 + (stored.values.map { it.number } + lanes.values.map { it.stored.number }).maxOrZero()
            if (number > MAX_LANES) throw SavedMapException(SavedMapException.Problem.STORAGE, "Map $name has the paths of $MAX_LANES devices, which is the most")
            return Lane(
                StoredMapLane
                    .newBuilder()
                    .setNumber(number)
                    .setAttachedDeviceId(device)
                    .build(),
                null,
            )
        }

        private fun List<Int>.maxOrZero() = maxOrNull() ?: 0

        /** Keeps a picture under the hash of its content, and returns that. */
        fun picture(jpeg: ByteString): String {
            require(jpeg.size() in 1..MAX_PICTURE) { "a picture of ${jpeg.size()} bytes" }
            val content = jpeg.toByteArray()
            val hash = EvidenceStore.sha256(content)
            if (Files.exists(pictureFile(hash)) || Files.exists(directory(name).resolve(PICTURES).resolve("$hash.jpg"))) return hash
            written += content.size
            checkSpace(written)
            Files.createFile(pictureFile(hash), PRIVATE)
            Files.write(pictureFile(hash), content)
            return hash
        }

        private fun pictureFile(hash: String): Path = pending.resolve(PICTURES).resolve("$hash.jpg")

        fun commit(
            issues: List<HistoryIssue>,
            crawl: CrawlReport? = null,
            change: (StoredMap.Builder) -> Unit = {},
        ): SavedMap {
            crawl?.unopenedList?.forEach { require(it.evidenceId in evidenceIds) { "step ${it.evidenceId} is not in the selected sessions" } }
            closeWriters()
            // A path that never showed the app draws nothing; if it does later, adding it again finds all of it.
            val shown = lanes.values.filter { it.visits > 0 }
            val changed = shown.filter { it.added > 0 }
            if (changed.isEmpty() && old != null && crawl == null) return saved(old)
            val merged = changed.map { it to it.merge() }
            merged.forEach { (lane, file) -> written += Files.size(file) - (lane.saved?.let(Files::size) ?: 0) }
            checkSpace(written)
            val map = old?.toBuilder() ?: StoredMap.newBuilder().setName(name).setPackageName(app).setCreatedAtMs(now())
            val untouched = stored.values.filter { it.attachedDeviceId !in lanes }
            map
                .setUpdatedAtMs(now())
                .clearLanes()
                .addAllLanes((untouched + shown.map { it.stored.toBuilder().setVisits(it.visits).build() }).sortedBy { it.number })
            val known = (map.issuesList + issues).distinct().take(MAX_ISSUES)
            map.clearIssues().addAllIssues(known).apply(change)
            crawl?.let { crawled(map, shown.map { it.stored.attachedDeviceId }, it) }
            val target = directory(name)
            privateDirectory(target)
            privateDirectory(target.resolve(PICTURES))
            pictures(pending).forEach { Files.move(it, target.resolve(PICTURES).resolve(it.fileName.toString()), StandardCopyOption.REPLACE_EXISTING) }
            merged.forEach { (lane, file) -> Files.move(file, lane(name, lane.stored), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
            drawn.remove(name)
            return map.build().let {
                writeMap(it)
                saved(it)
            }
        }

        /** The newest crawl of [devices] replaces what older ones of theirs said. */
        private fun crawled(
            map: StoredMap.Builder,
            devices: List<String>,
            crawl: CrawlReport,
        ) {
            val older =
                map.crawlsList
                    .map { it.toBuilder().clearAttachedDeviceIds().addAllAttachedDeviceIds(it.attachedDeviceIdsList - devices.toSet()).build() }
                    .filter { it.attachedDeviceIdsCount > 0 }
            map
                .clearCrawls()
                .addAllCrawls(older)
                .addCrawls(StoredCrawl.newBuilder().addAllAttachedDeviceIds(devices).addAllUnopened(crawl.unopenedList))
        }

        private fun closeWriters() {
            writers.values.forEach { it.close() }
            writers.clear()
        }

        override fun close() {
            runCatching { closeWriters() }
            deleteTree(pending)
        }
    }

    /** Draws [stored] with its edits; its lanes one after the other, in the order they were added. */
    private fun draw(
        stored: StoredMap,
        cache: Boolean = true,
    ): Drawn {
        drawn[stored.name]?.takeIf { cache }?.let { return it }
        val builder = AppMapBuilder(stored.packageName, stored.editsList, stored.crawlsList)
        val feed = MapFeed(builder, stored.packageName, maxVisits)
        val pictures = HashMap<String, String>()
        stored.issuesList.forEach(builder::issue)
        var room = true
        for (lane in stored.lanesList) {
            if (room) {
                MessageReader.steps(lane(stored.name, lane)) { step ->
                    if (MapSteps.pictured(step)) pictures[step.entry.evidence.evidenceId] = step.entry.evidence.imageSha256
                    room = feed.take(step.entry) { step.screen.takeIf { step.hasScreen() } }
                    room
                }
            }
        }
        feed.end()
        val result =
            Drawn(
                builder
                    .build()
                    .toBuilder()
                    .setName(stored.name)
                    .build(),
                builder,
                pictures,
            )
        if (cache) drawn[stored.name] = result
        return result
    }

    private fun saved(map: StoredMap): SavedMap =
        SavedMap
            .newBuilder()
            .setName(map.name)
            .setPackageName(map.packageName)
            .setCreatedAtMs(map.createdAtMs)
            .setUpdatedAtMs(map.updatedAtMs)
            .setLanes(map.lanesCount)
            .setVisits(map.lanesList.sumOf { it.visits })
            .setRetainedBytes(bytes(directory(map.name)))
            .build()

    private fun checkSpace(more: Long) {
        val used = names().sumOf { bytes(directory(it)) }
        if (used + more > maxBytes) {
            throw SavedMapException(
                SavedMapException.Problem.STORAGE,
                "The saved maps hold ${used / MIB} MiB and may hold ${maxBytes / MIB} MiB together: delete a map, or export it first",
            )
        }
        if (freeBytes(root) < more + MIN_FREE_BYTES) throw SavedMapException(SavedMapException.Problem.STORAGE, "The disk with the saved maps is full")
    }

    private fun missing(
        what: String,
        map: String,
    ) = SavedMapException(SavedMapException.Problem.NOT_FOUND, "Map $map has no $what")

    private fun load(name: String): StoredMap =
        find(name) ?: throw SavedMapException(SavedMapException.Problem.NOT_FOUND, "There is no map named $name")

    private fun find(name: String): StoredMap? {
        require(NAME.matches(name)) { "a map's name is 1 to 80 letters, digits, dots, dashes and underscores and starts with a letter or digit" }
        val file = directory(name).resolve(MAP)
        if (!Files.exists(file, NOFOLLOW_LINKS)) return null
        privateDirectory(directory(name))
        privateFile(file)
        return Files.newInputStream(file).use(StoredMap::parseFrom)
    }

    private fun writeMap(map: StoredMap) = atomicPrivateFile(directory(map.name).resolve(MAP), map::writeTo)

    private fun directory(name: String): Path = root.resolve(name)

    private fun lane(
        name: String,
        lane: StoredMapLane,
    ): Path = directory(name).resolve(laneFile(lane))

    private fun laneFile(lane: StoredMapLane) = "lane-${lane.number}.pb.gz"

    private fun names(): List<String> =
        Files.list(root).use { paths -> paths.map { it.fileName.toString() }.filter { NAME.matches(it) && Files.exists(root.resolve(it).resolve(MAP)) }.toList() }

    private fun pictures(directory: Path): List<Path> = Files.list(directory.resolve(PICTURES)).use { paths -> paths.sorted().toList() }

    private fun bytes(directory: Path): Long = Files.walk(directory).use { paths -> paths.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) }.mapToLong(Files::size).sum() }

    /** One call at a time: maps are small, and a half-added session must not be drawn. */
    private suspend fun <T> locked(block: suspend () -> T): T =
        mutex.withLock {
            withContext(Dispatchers.IO) {
                privateDirectory(root)
                if (!recovered) recover()
                try {
                    block()
                } catch (failed: IOException) {
                    throw SavedMapException(SavedMapException.Problem.STORAGE, "The saved maps could not be read or written: ${failed.message}")
                }
            }
        }

    /** Deletes what a daemon that stopped in the middle left. */
    private fun recover() {
        Files.list(root).use { paths -> paths.filter { it.fileName.toString().startsWith(PENDING) || !Files.exists(it.resolve(MAP), NOFOLLOW_LINKS) }.toList() }.forEach(::deleteTree)
        recovered = true
    }

    private fun deleteTree(path: Path) {
        if (!Files.exists(path, NOFOLLOW_LINKS)) return
        Files.walk(path).use { paths -> paths.sorted(Comparator.reverseOrder()).toList() }.forEach(Files::deleteIfExists)
    }

    companion object {
        private const val MIB = 1L shl 20
        const val MAX_BYTES = 512 * MIB
        private const val MIN_FREE_BYTES = 256 * MIB
        private const val MAX_EDITS = 1000
        private const val MAX_ISSUES = 100
        private const val MAX_UNOPENED = 2000
        private const val MAX_DETAIL = 200
        private const val MAX_LANES = 5000
        private const val OPEN_FILES = 16
        private const val MAX_NAME = 80
        private const val MAX_PACKAGE = 256
        private const val MAX_PICTURE = 8 shl 20
        private const val CACHED = 4
        private const val FORMAT = 1
        private const val MAP = "map.pb"
        private const val PICTURES = "pictures"
        private const val PENDING = ".pending-"
        private val NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,79}")
        private val HASH = Regex("[0-9a-f]{64}")
        private val OWNER_ONLY = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
        private val PRIVATE = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
    }
}
