package io.github.noamcohen48.tap.daemon.appmap

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.AppMap
import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.CrawlReport
import io.github.noamcohen48.tap.api.v1.EditMapRequest
import io.github.noamcohen48.tap.api.v1.EvidenceScreen
import io.github.noamcohen48.tap.api.v1.HistoryEntry
import io.github.noamcohen48.tap.api.v1.HistoryIssue
import io.github.noamcohen48.tap.api.v1.HistoryIssueKind
import io.github.noamcohen48.tap.api.v1.HistorySelection
import io.github.noamcohen48.tap.api.v1.LoggedEvent
import io.github.noamcohen48.tap.api.v1.MapScreen
import io.github.noamcohen48.tap.api.v1.MapSignKind
import io.github.noamcohen48.tap.api.v1.MapState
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
 * What a call writes becomes part of the map with its last file, `map.pb`: a path that changes gets a
 * new lane file, and until `map.pb` names that the map is as it was. See [publish].
 */
internal class SavedMaps(
    private val root: Path,
    private val reader: AppMapReader,
    private val screen: (evidenceId: String) -> EvidenceScreen?,
    private val picture: (evidenceId: String) -> ByteString?,
    private val maxBytes: Long = MAX_BYTES,
    private val maxVisits: Int = MapFeed.MAX_VISITS,
    private val maxLearned: Int = MAX_LEARNED,
    private val maxLearnedLanes: Int = MAX_LEARNED_LANES,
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
            MessageReader.path(lane(name, lane)) { step, cut ->
                room = side.take(step.entry, cut) { step.screen.takeIf { step.hasScreen() } }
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

    /**
     * Adds what the daemon learned of [packageName] since [fromMs] in the connections' histories
     * [sources]: the paths of the devices it was learned on, from the moment it was switched on
     * ([sinceMs]). Returns how many visits are new; 0 as well when there is nothing of the app.
     */
    suspend fun learn(
        name: String,
        packageName: String,
        sources: List<String>,
        fromMs: Long,
        sinceMs: Long,
        pictures: Boolean,
    ): Int =
        locked {
            val old = find(name)
            if (old != null && old.packageName != packageName) throw otherApp(old)
            val selections = sources.map { HistorySelection.newBuilder().addSourceIds(it).build() }
            // A path the map has goes on when it is outside the app, too.
            val devices = HashSet<String>()
            val known = old?.lanesList.orEmpty().mapTo(HashSet()) { it.attachedDeviceId }

            fun HistoryEntry.learned() = hasEvidence() && packageName in evidence.learnedPackagesList

            /** What the client kept after an input or a wait is not read to learn, but can show what is gone by the next step. */
            fun HistoryEntry.between() = hasEvidence() && evidence.moment in MapFeed.BETWEEN && receivedAtMs >= sinceMs
            for (selection in selections) {
                reader.read(selection, fromMs) { entry ->
                    if (entry.learned() && (entry.evidence.packageName == packageName || entry.evidence.attachedDeviceId in known)) {
                        devices += entry.evidence.attachedDeviceId
                    }
                    true
                }
            }
            if (devices.isEmpty()) return@locked 0
            Addition(name, old, packageName, Learned(old, packageName, sinceMs, pictures)).use { addition ->
                val issues =
                    selections.flatMap { selection ->
                        reader.read(selection, fromMs) { entry ->
                            if (MapSteps.device(entry) in devices && (entry.learned() || entry.between() || entry.hasCall())) addition.take(entry)
                            true
                        }
                    }
                if (!addition.shown) return@locked 0
                addition.commit(issues.filter { it.kind == HistoryIssueKind.HISTORY_ISSUE_KIND_EXPIRED }.distinctBy { it.sourceId })
                addition.visits
            }
        }

    /** How many visits of the map the daemon learned; 0 when there is no such map. */
    suspend fun learnedVisits(name: String): Int = locked { find(name)?.let(::learnedVisits) ?: 0 }

    /** Refuses a map for learning [packageName] into that is of another app. */
    suspend fun checkLearning(
        name: String,
        packageName: String,
    ) = locked { find(name)?.let { if (it.packageName != packageName) throw otherApp(it) } }

    private fun otherApp(map: StoredMap) =
        SavedMapException(SavedMapException.Problem.NOT_APPLICABLE, "Map ${map.name} is of ${map.packageName}: learn into another one")

    private fun learnedVisits(map: StoredMap): Int = map.lanesList.filter { it.learned }.sumOf { it.visits }

    /**
     * Leaves out learned steps that show nothing new when map [name] has too many of them, so that
     * there is room for more; [SavedMapException] says why there is none.
     */
    suspend fun makeRoom(name: String) =
        locked {
            checkSpace(SPARE_BYTES)
            val map = find(name) ?: return@locked
            val most = minOf(maxLearned, maxVisits - (map.lanesList.sumOf { it.visits } - learnedVisits(map)))
            if (learnedVisits(map) > most || map.lanesList.count { it.learned } > maxLearnedLanes) thin(map, most)
        }

    /** Leaves out steps of learned paths until at most [most] visits are left, and less if that loses nothing. */
    private fun thin(
        map: StoredMap,
        most: Int,
    ) {
        fun full(why: String) = SavedMapException(SavedMapException.Problem.STORAGE, "Map ${map.name} is full: $why")
        val before = draw(map, cache = false, limit = Int.MAX_VALUE)
        val kept =
            MapThinning(before.map, before.builder, map.editsList, map.crawlsList, before.pictures.keys).plan(most, maxLearnedLanes)
                ?: throw full("each of its learned steps shows a screen or a way that no other shows")
        pendingDirectory { pending ->
            val lanes =
                map.lanesList.mapNotNull { lane ->
                    val keep = kept[lane.attachedDeviceId] ?: return@mapNotNull lane
                    keep.write(lane, lane(map.name, lane), pending.resolve("${lane.number}"))?.let { if (it === lane) it else it.changed() }
                }
            val shorter = lanes.associateWith { pending.resolve("${it.number}") }.filterValues { Files.exists(it) }
            val thinner = map.toBuilder().clearLanes().addAllLanes(lanes).build()
            val after = draw(thinner, cache = false, limit = Int.MAX_VALUE) { shorter[it] ?: lane(map.name, it) }
            if (MapThinning.outline(before.map) != MapThinning.outline(after.map)) throw full("no step can be left out without losing a screen or a way")
            publish(thinner, shorter, emptyList())
            runCatching { clean(map.name) }
        }
    }

    /**
     * Makes [map] what is on disk, with the new [lanes] and [pictures]: they come under names that the
     * old `map.pb` does not know, so a failure at any point leaves the old map whole.
     */
    private fun publish(
        map: StoredMap,
        lanes: Map<StoredMapLane, Path>,
        pictures: List<Path>,
    ) {
        val target = directory(map.name)
        drawn.remove(map.name)
        try {
            privateDirectory(target)
            privateDirectory(target.resolve(PICTURES))
            // Lanes before pictures: a lane file that no map names says that there may be such pictures, too.
            lanes.forEach { (lane, file) -> Files.move(file, lane(map.name, lane), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
            pictures.forEach { Files.move(it, target.resolve(PICTURES).resolve(it.fileName.toString()), StandardCopyOption.REPLACE_EXISTING) }
            writeMap(map)
        } catch (failed: Throwable) {
            runCatching { clean(map.name) }
            throw failed
        }
    }

    /** The lane files of [map] that it does not name. */
    private fun leftovers(map: StoredMap): List<Path> {
        val named = map.lanesList.mapTo(HashSet(), ::laneFile)
        return Files.list(directory(map.name)).use { files -> files.filter { it.fileName.toString().let { name -> name.startsWith(LANE) && name !in named } }.sorted().toList() }
    }

    /** Deletes the lanes that map [name] does not name, and the pictures that came or went with them. */
    private fun clean(name: String) {
        val map = find(name) ?: return deleteTree(directory(name))
        val left = leftovers(map).ifEmpty { return }
        val used = pictured(map)
        pictures(directory(name)).filter { it.fileName.toString().removeSuffix(JPG) !in used }.forEach(Files::deleteIfExists)
        left.forEach(Files::deleteIfExists)
    }

    /** The hashes of the pictures that the steps of [map] have. */
    private fun pictured(map: StoredMap): Set<String> {
        val hashes = HashSet<String>()
        for (lane in map.lanesList) {
            MessageReader.steps(lane(map.name, lane)) { step ->
                if (MapSteps.pictured(step)) hashes += step.entry.evidence.imageSha256
                true
            }
        }
        return hashes
    }

    private fun pendingDirectory(use: (Path) -> Unit) {
        val pending = Files.createDirectory(root.resolve("$PENDING${UUID.randomUUID()}"), OWNER_ONLY)
        try {
            use(pending)
        } finally {
            deleteTree(pending)
        }
    }

    /** How an [Addition] of the daemon itself differs from one that somebody asked for. */
    private inner class Learned(
        map: StoredMap?,
        private val packageName: String,
        val sinceMs: Long,
        private val pictures: Boolean,
    ) {
        private val drawn = map?.let { draw(it) }
        private val states = drawn?.builder?.states()

        /** The screens, looks or states, and versions the map has a picture of. */
        private val pictured = HashSet<Triple<String, Any, Long>>()

        /** The screens that are not on the map yet. */
        private val fresh = ScreenCards()

        init {
            if (drawn != null) {
                val versions = drawn.map.lanesList.associate { it.id to it.appVersion.code }
                for (lane in drawn.map.lanesList) {
                    lane.visitsList.filter { it.evidenceId in drawn.pictures }.forEach { pictured += Triple(it.screenId, it.look, versions.getValue(lane.id)) }
                }
                states!!.shown().filter { it.seen.evidenceId in drawn.pictures }.forEach {
                    pictured += Triple(it.screenId, it.key, versions.getValue(it.seen.passage.laneId))
                }
            }
        }

        /**
         * Whether [step] shows something the map has no picture of, and [keep] kept its picture: its look,
         * when it is a visit, or the state that [signs] tell.
         */
        fun picture(
            step: StoredMapStep,
            visit: Boolean,
            signs: List<Sign>,
            keep: () -> Boolean,
        ): Boolean {
            if (!pictures) return false
            val screen = MapFeed.screen(step.entry.evidence, step.screen, packageName) ?: return false
            val look = ScreenLook.of(screen, packageName) ?: return false
            val at = drawn?.builder?.locate(screen)?.screenId ?: "new ${fresh.place(look, null, screen.locales, screen).index}"
            val state = (states?.told(at, signs) ?: signs).ifEmpty { null }?.let { ScreenStates.key(it) }
            val shown = listOfNotNull(look.hash.takeIf { visit }, state).map { Triple(at, it, step.entry.evidence.appVersion.code) }.filterNot(pictured::contains)
            return shown.isNotEmpty() && keep() && pictured.addAll(shown)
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

        fun state(id: String): Pair<MapScreen, MapState> =
            map.screensList.firstNotNullOfOrNull { screen -> screen.statesList.firstOrNull { it.id == id }?.let { screen to it } } ?: throw missing("state $id", map.name)

        fun MapState.words() = getSigns(0).summary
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

            EditMapRequest.ChangeCase.MERGE_STATES -> {
                val ids = request.mergeStates.stateIdsList.distinct()
                require(ids.size >= 2) { "a merge needs two states" }
                val states = ids.map(::state)
                require(states.all { it.first.id == states.first().first.id }) { "states of two screens cannot be one" }
                edit
                    .setMergeStates(StoredMerge.newBuilder().addAllEvidenceIds(states.map { it.second.evidenceId }))
                    .setSummary("Merged states of “${states.first().first.name}”: ${states.joinToString(", ") { it.second.words() }}")
            }

            EditMapRequest.ChangeCase.HIDE_STATE -> {
                val (screen, old) = state(request.hideState.stateId)
                if (old.hidden) throw SavedMapException(SavedMapException.Problem.NOT_APPLICABLE, "this state of “${screen.name}” is hidden already")
                edit.setHideStateEvidenceId(old.evidenceId).setSummary("Hid a state of “${screen.name}”: ${old.words()}")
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
                    val used = pictured(map)
                    pictures(directory(name)).filter { it.fileName.toString().removeSuffix(JPG) in used }.forEach { out.write(part { picture = ByteString.copyFrom(Files.readAllBytes(it)) }) }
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
            return Addition(name, null, map.packageName, imported = map.lanesList.associateBy { it.attachedDeviceId }).use { import(map, parts, it) }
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
        private val learned: Learned? = null,
        /** The paths as an exported map had them. */
        private val imported: Map<String, StoredMapLane> = emptyMap(),
    ) : Closeable {
        /**
         * One device's path; [saved] is the file with its steps so far, read when the first new one
         * comes, and steps up to [thinnedThrough] that it has not were left out.
         */
        private inner class Lane(
            val stored: StoredMapLane,
            val saved: Path?,
            val thinnedThrough: Long = 0,
        ) {
            val known = HashSet<Long>()

            /** From the oldest to the newest step it had before. */
            private var span = LongRange.EMPTY

            /** One picture is kept for each look and each state on each screen, told apart as the map does it. */
            private val cards = ScreenCards()
            private val toasts = Toasts(app)
            private val pictured = HashSet<Any>()
            private var at: Triple<Card, ScreenLook, ScreenFacts>? = null
            private val typed = TypedValues()

            /** The screens that were here before, since the last new one. */
            private val passed = mutableListOf<Pair<HistoryEntry, () -> EvidenceScreen?>>()

            /** A call that looks for a text, until its screen says whether that was typed, and what came after it. */
            private var waiting: Pair<LoggedEvent, (LoggedEvent) -> Unit>? = null
            private val behind = mutableListOf<() -> Unit>()

            /** The screen of a call that came before the call. */
            private var early: Pair<Long, TypedValues.Read>? = null
            var visits = 0
            var added = 0
            val new: Path = pending.resolve("new-${stored.number}")

            init {
                saved?.let { file ->
                    MessageReader.steps(file) { step ->
                        known += step.entry.sequence
                        span = (if (span.isEmpty()) step.entry.sequence else span.first)..step.entry.sequence
                        seen(step) { _, _ -> true }
                        true
                    }
                }
            }

            /** Passes over [entry], which is no new one; what was typed there can still show on the next. */
            fun passed(
                entry: HistoryEntry,
                content: () -> EvidenceScreen?,
            ) {
                if (entry.hasEvidence()) passed += entry to content
            }

            /** Gives [store] the screen or the call of [entry] without what was typed, in the order the entries come. */
            fun take(
                entry: HistoryEntry,
                content: () -> EvidenceScreen?,
                store: (EvidenceScreen?, LoggedEvent?) -> Unit,
            ) {
                passed.forEach { (before, screen) -> screen()?.let { typed.read(it, MapFeed.step(before.evidence)) } }
                passed.clear()
                if (entry.hasCall()) {
                    release(TypedValues::hideAll)
                    val call = entry.call
                    val read = early?.takeIf { it.first == call.seq }?.second
                    when {
                        !call.hasCommand() || TypedValues.hideAll(call.command) == call.command -> store(null, call)
                        read != null -> store(null, call.toBuilder().setCommand(read.hide(call.command)).build())
                        else -> waiting = call to { store(null, it) }
                    }
                    return
                }
                val kept = entry.evidence
                val read = content()?.let { typed.read(it, MapFeed.step(kept)) }
                if (MapFeed.step(kept) && kept.hasCallSeq()) {
                    early = read?.let { kept.callSeq to it }
                    if (read != null && waiting?.first?.seq == kept.callSeq) release(read::hide)
                }
                if (waiting == null) store(read?.screen, null) else behind += { store(read?.screen, null) }
            }

            /** Lets the call that waits go, as [hide] makes it. */
            fun release(hide: (Command) -> Command) {
                val (call, store) = waiting ?: return
                waiting = null
                store(call.toBuilder().setCommand(hide(call.command)).build())
                behind.forEach { it() }
                behind.clear()
            }

            /** Whether [entry] was here before; a screen between two steps that said nothing was left out then. */
            fun has(entry: HistoryEntry): Boolean = entry.sequence in known || (between(entry) && entry.sequence in span)

            private fun between(entry: HistoryEntry) = entry.evidence.moment in MapFeed.BETWEEN

            /**
             * Counts [step] if it shows the app, and returns what to keep of it: its picture only when that is
             * the first of its look or its state and [keep], told whether it is a visit and the signs of its
             * state, kept it; nothing (null) when no map needs the step.
             */
            fun seen(
                step: StoredMapStep,
                keep: (visit: Boolean, signs: List<Sign>) -> Boolean,
            ): StoredMapStep? {
                if (step.cutAfter > 0) at = null
                val between = between(step.entry)
                val bare = if (MapSteps.pictured(step)) MapSteps.withoutPicture(step) else step
                val screen = step.takeIf { it.hasScreen() }?.let { MapFeed.screen(it.entry.evidence, it.screen, app) }
                val look = screen?.let { ScreenLook.of(it, app) } ?: return bare.takeIf { !between }
                val facts = checkNotNull(ScreenLook.facts(screen, app, toasts.new(screen)))
                val before = at
                val card: Card
                if (between) {
                    card = cards.find(look, null, screen.locales) ?: before?.first ?: return null
                } else {
                    visits++
                    card = cards.place(look, null, screen.locales, screen, before?.let { ScreenCards.Previous(it.first, it.second) })
                    at = Triple(card, look, facts)
                }
                var signs = if (before == null || before.first !== card) facts.messagesSince(before?.third) else facts.signsSince(before.third, scrolled = between)
                if (between) signs = signs.filter { it.kind in AppMapBuilder.PASSING }.ifEmpty { return null }
                // Something that only went away is no state.
                if (signs.all { it.kind == MapSignKind.MAP_SIGN_KIND_HIDES }) signs = emptyList()
                val shown =
                    listOfNotNull(
                        Place(card.index, look.hash).takeIf { !between },
                        // The map shows a state on the screen kept after the input or on the next one.
                        signs.ifEmpty { null }?.let { Triple(card.index, ScreenStates.key(it), between) },
                    ).filterNot(pictured::contains)
                return if (MapSteps.pictured(step) && shown.isNotEmpty() && keep(!between, signs) && pictured.addAll(shown)) step else bare
            }

            /**
             * [step], which is new, marked when steps between it and [last], the one before it that was
             * here already, are not: thinned out, made while the app was not learned, or [expired].
             */
            private fun joined(
                step: StoredMapStep,
                last: StoredMapStep?,
                expired: Boolean,
            ): StoredMapStep {
                if (last == null) return step
                val gap = last.entry.sequence < thinnedThrough || (learned != null && (expired || last.entry.receivedAtMs < learned.sinceMs))
                return if (gap) step.toBuilder().setCutAfter(maxOf(step.cutAfter, step.entry.sequence - 1)).build() else step
            }

            /** The lane as the map will name it. */
            fun result(): StoredMapLane = stored.toBuilder().setVisits(visits).build().let { if (saved != null && added > 0) it.changed() else it }

            /** A new file for the lane with the steps so far and the new ones, in the order of their sequence. */
            fun merge(expired: Boolean): Path {
                val target = pending.resolve("${stored.number}")
                MessageWriter(target).use { out ->
                    MessageReader(new, StoredMapStep.parser()).use { fresh ->
                        var next = fresh.next()
                        var last: StoredMapStep? = null

                        fun add() {
                            out.write(joined(next!!, last, expired))
                            last = null
                            next = fresh.next()
                        }
                        if (saved != null) {
                            MessageReader.steps(saved) { step ->
                                while (next.let { it != null && it.entry.sequence < step.entry.sequence }) add()
                                out.write(step)
                                last = step
                                true
                            }
                        }
                        while (next != null) add()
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
        val shown: Boolean get() = lanes.values.forEach { it.release(TypedValues::hideAll) }.let { showed }
        private var showed = false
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
            take(step.entry, { step.screen.takeIf { step.hasScreen() } }, step.cutAfter) {
                val hash = it.entry.evidence.imageSha256
                HASH.matches(hash) && Files.exists(pictureFile(hash))
            }

        /** [keepPicture] says whether the picture of a screen that has none yet is there. */
        private fun take(
            entry: HistoryEntry,
            content: () -> EvidenceScreen?,
            cutAfter: Long = 0,
            keepPicture: (StoredMapStep) -> Boolean,
        ) {
            if (!MapSteps.matters(entry)) return
            MapFeed.kept(entry)?.let { evidenceIds += it.evidenceId }
            val device = MapSteps.device(entry)
            val lane = lanes.getOrPut(device) { lane(device) }
            if (lane.has(entry)) {
                showed = showed || lane.visits > 0
                lane.passed(entry, content)
                return
            }
            if (learned != null && entry.sequence <= lane.thinnedThrough) return lane.passed(entry, content)
            lane.take(entry, content) { screen, call ->
                val trimmed = MapSteps.trim(call?.let { entry.toBuilder().setCall(it).build() } ?: entry, screen, app)
                store(lane, if (cutAfter > 0) trimmed.toBuilder().setCutAfter(cutAfter).build() else trimmed, keepPicture)
            }
        }

        private fun store(
            lane: Lane,
            trimmed: StoredMapStep,
            keepPicture: (StoredMapStep) -> Boolean,
        ) {
            val before = lane.visits
            val step = lane.seen(trimmed) { visit, signs -> if (learned == null) keepPicture(trimmed) else learned.picture(trimmed, visit, signs) { keepPicture(trimmed) } }
            if (lane.visits > before) {
                showed = true
                visits++
            }
            if (step == null) return
            val writer = writers[lane] ?: MessageWriter(lane.new).also { writers[lane] = it }
            writer.write(step)
            lane.known += trimmed.entry.sequence
            lane.added++
        }

        private fun lane(device: String): Lane {
            stored[device]?.let {
                // Somebody asked for this path now: from here on it is kept whole.
                val kept = if (learned == null && it.learned) it.toBuilder().clearLearned().clearThinnedThrough().build() else it
                return Lane(kept, lane(name, it), it.thinnedThrough)
            }
            // Lanes this addition did not touch keep their numbers.
            val number = 1 + (stored.values.map { it.number } + lanes.values.map { it.stored.number }).maxOrZero()
            if (stored.size + lanes.keys.count { it !in stored } >= MAX_LANES) throw SavedMapException(SavedMapException.Problem.STORAGE, "Map $name has the paths of $MAX_LANES devices, which is the most")
            return Lane(
                (imported[device]?.toBuilder()?.clearRevision() ?: StoredMapLane.newBuilder().setLearned(learned != null))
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
            val same = changed.isEmpty() && shown.all { stored[it.stored.attachedDeviceId]?.learned == it.stored.learned }
            if (same && old != null && crawl == null) return saved(old)
            val expired = issues.any { it.kind == HistoryIssueKind.HISTORY_ISSUE_KIND_EXPIRED }
            val merged = changed.map { it to it.merge(expired) }
            merged.forEach { (lane, file) -> written += Files.size(file) - (lane.saved?.let(Files::size) ?: 0) }
            val map = old?.toBuilder() ?: StoredMap.newBuilder().setName(name).setPackageName(app).setCreatedAtMs(now())
            val untouched = stored.values.filter { it.attachedDeviceId !in lanes }
            map
                .setUpdatedAtMs(now())
                .clearLanes()
                .addAllLanes((untouched + shown.map { it.result() }).sortedBy { it.number })
            val known = (map.issuesList + issues).distinct().take(MAX_ISSUES)
            map.clearIssues().addAllIssues(known).apply(change)
            crawl?.let { crawled(map, shown.map { it.stored.attachedDeviceId }, it) }
            val result = map.build()
            written += result.serializedSize - (old?.serializedSize ?: 0)
            checkSpace(written)
            publish(result, merged.associate { (lane, file) -> lane.result() to file }, pictures(pending))
            // Nothing refers to the shorter paths; if they cannot be deleted now, the next start does it.
            runCatching { leftovers(result).forEach(Files::deleteIfExists) }
            return saved(result)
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
        limit: Int = maxVisits,
        file: (StoredMapLane) -> Path = { lane(stored.name, it) },
    ): Drawn {
        drawn[stored.name]?.takeIf { cache }?.let { return it }
        val builder = AppMapBuilder(stored.packageName, stored.editsList, stored.crawlsList, stored.lanesList.associateBy { it.attachedDeviceId })
        val feed = MapFeed(builder, stored.packageName, limit)
        val pictures = HashMap<String, String>()
        stored.issuesList.forEach(builder::issue)
        var room = true
        for (lane in stored.lanesList) {
            if (room) {
                MessageReader.path(file(lane)) { step, cut ->
                    if (MapSteps.pictured(step)) pictures[step.entry.evidence.evidenceId] = step.entry.evidence.imageSha256
                    room = feed.take(step.entry, cut) { step.screen.takeIf { step.hasScreen() } }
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

    private fun laneFile(lane: StoredMapLane) = LANE + lane.number + (if (lane.revision > 0) "-${lane.revision}" else "") + ".pb.gz"

    /** The lane with a file name of its own, for a path that is not what it was. */
    private fun StoredMapLane.changed(): StoredMapLane = toBuilder().setRevision(revision + 1).build()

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
        // A map that cannot be read says so when it is asked for.
        names().forEach { runCatching { clean(it) } }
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

        /** Learned visits a map holds before some are left out. */
        const val MAX_LEARNED = 5000
        private const val MAX_LEARNED_LANES = 2000

        /** What must be free for learning to go on: a few sessions with pictures. */
        private const val SPARE_BYTES = 16 * MIB
        private const val OPEN_FILES = 16
        private const val MAX_NAME = 80
        private const val MAX_PACKAGE = 256
        private const val MAX_PICTURE = 8 shl 20
        private const val CACHED = 4
        private const val FORMAT = 1
        private const val MAP = "map.pb"
        private const val LANE = "lane-"
        private const val PICTURES = "pictures"
        private const val JPG = ".jpg"
        private const val PENDING = ".pending-"
        private val NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,79}")
        private val HASH = Regex("[0-9a-f]{64}")
        private val OWNER_ONLY = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
        private val PRIVATE = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
    }
}
