package io.github.noamcohen48.tap.daemon.appmap

import io.github.noamcohen48.tap.api.v1.AppMap
import io.github.noamcohen48.tap.api.v1.CompareMapsResponse
import io.github.noamcohen48.tap.api.v1.EvidenceScreen
import io.github.noamcohen48.tap.api.v1.HistoryEntry
import io.github.noamcohen48.tap.api.v1.HistoryIssue
import io.github.noamcohen48.tap.api.v1.MapAction
import io.github.noamcohen48.tap.api.v1.MapControl
import io.github.noamcohen48.tap.api.v1.MapScreen
import io.github.noamcohen48.tap.api.v1.MapVisit
import io.github.noamcohen48.tap.api.v1.ScreenChange
import io.github.noamcohen48.tap.api.v1.ScreenChangeKind
import io.github.noamcohen48.tap.daemon.storage.StoredCrawl
import io.github.noamcohen48.tap.daemon.storage.StoredMap
import io.github.noamcohen48.tap.daemon.storage.StoredMapEdit
import io.github.noamcohen48.tap.daemon.storage.StoredMapLane
import io.github.noamcohen48.tap.daemon.storage.StoredMerge

/**
 * What differs between two sets of paths of [packageName]. Both are drawn as one map, so the rule and
 * a person's corrections say which screens are the same. Feed [before] whole, then [after], then ask
 * for the [result]; [of] does that.
 *
 * Both sides can have the path of one device: a session, and a map it was saved to before it went on, or
 * that was thinned since. Then each side's path is drawn, unless the [first] comparison of the same two
 * sides found the path the same on both: that one is drawn once. A session may go on between the two, so
 * the steps that [first] did not see are left out: the path would no longer be the same.
 *
 * A screen that a new version changed so much that the rule keeps it apart would be one new screen and
 * one that was not reached; two such screens are joined when they still look mostly alike.
 */
internal class MapComparison(
    private val packageName: String,
    maxVisits: Int = MapFeed.MAX_VISITS,
    first: MapComparison? = null,
) {
    /** The devices whose paths are the same on both sides. */
    private val drawnOnce: Set<String> = first?.same().orEmpty()

    /** A step's screen as far as a comparison needs it. */
    private class Seen(
        val title: String?,
        val elements: Set<String>,
        val parts: Set<String>,
        val controls: Set<ScreenControl>,
        val hasPicture: Boolean,
    )

    private val seen = HashMap<String, Seen>()
    private val edits = mutableListOf<StoredMapEdit>()
    private val crawls = mutableListOf<StoredCrawl>()
    private val stored = HashMap<String, StoredMapLane>()
    private val sets = HashMap<Set<*>, Set<*>>()
    private val builder =
        AppMapBuilder(packageName, edits, crawls, stored) { screen, look ->
            val controls = ScreenLook.controls(screen, packageName)
            seen[screen.evidenceId] = Seen(look.title, shared(look.elements), shared(look.elements + look.frame), shared(controls), screen.hasPicture)
        }
    private val feed = MapFeed(builder, packageName, maxVisits)

    /** The after side's paths of the devices that the before side has too. */
    private val again = MapFeed(builder, packageName, maxVisits, ::afterLane)

    /** Most visits of a screen show the same: one set for all of them. */
    @Suppress("UNCHECKED_CAST")
    private fun <T> shared(set: Set<T>): Set<T> = sets.getOrPut(set) { set } as Set<T>

    inner class Side(
        /** How many steps of each device this side had in the first comparison; null: all are taken. */
        private val limit: Map<String, Int>?,
        private val other: () -> Side?,
    ) {
        /** How many steps of each device were taken. */
        val taken = HashMap<String, Int>()

        /** The paths of this side, by `MapLane.id`. */
        val lanes = LinkedHashSet<String>()

        /** The corrections of a saved map on this side. */
        fun correct(map: StoredMap) {
            map.editsList.filterNot(edits::contains).forEach(edits::add)
            map.crawlsList.filterNot(crawls::contains).forEach(crawls::add)
            map.issuesList.forEach(builder::issue)
            for (lane in map.lanesList) {
                stored.putIfAbsent(lane.attachedDeviceId, lane)
                if (other() != null) stored[afterLane(lane.attachedDeviceId)] = lane
            }
        }

        fun issue(issue: HistoryIssue) = builder.issue(issue)

        /** False when the map is full. */
        fun take(
            entry: HistoryEntry,
            cut: Boolean = false,
            content: () -> EvidenceScreen?,
        ): Boolean {
            if (!MapSteps.matters(entry)) return true
            val device = MapSteps.device(entry)
            if (limit != null && (taken[device] ?: 0) >= (limit[device] ?: 0)) return true
            taken.merge(device, 1, Int::plus)
            if (other()?.lanes?.contains(device) != true) {
                lanes += device
                return feed.take(entry, cut, content)
            }
            if (device in drawnOnce) {
                lanes += device
                return true
            }
            lanes += afterLane(device)
            return again.take(entry, cut, content)
        }
    }

    val before: Side = Side(first?.before?.taken) { null }
    val after: Side = Side(first?.after?.taken) { before }

    /** The visits of one screen on each side. */
    private class Visits(
        val before: List<MapVisit>,
        val after: List<MapVisit>,
    )

    private fun end() {
        feed.end()
        again.end()
    }

    /** The devices whose paths were drawn for each side and differ in nothing. */
    private fun same(): Set<String> {
        end()
        return before.lanes.filterTo(HashSet()) { afterLane(it) in after.lanes && builder.told(it) == builder.told(afterLane(it)) }
    }

    fun result(): CompareMapsResponse {
        end()
        var map = builder.build()
        require(map, before, "before")
        require(map, after, "after")
        val joined = join(map)
        if (joined.isNotEmpty()) {
            edits += joined.map { ids -> StoredMapEdit.newBuilder().setMerge(StoredMerge.newBuilder().addAllEvidenceIds(ids)).build() }
            map = builder.build()
        }
        val visits = visits(map)
        val states = StateChanges(builder.tries())
        val drawn = map.lanesList.filter { it.visitsCount > 0 }.map { it.id }
        return CompareMapsResponse
            .newBuilder()
            .setMap(map.toBuilder().clearEdits())
            .addAllBeforeLaneIds(drawn.filter { it in before.lanes })
            .addAllAfterLaneIds(drawn.filter { it in after.lanes })
            .addAllChanges(
                map.screensList.filterNot { it.hidden }.mapNotNull { screen ->
                    val both = visits.getValue(screen.id)
                    change(screen, both, states, both.before.any { visit -> joined.any { visit.evidenceId in it } })?.setScreenId(screen.id)?.build()
                },
            ).build()
    }

    private fun require(
        map: AppMap,
        side: Side,
        name: String,
    ) {
        if (map.lanesList.none { it.id in side.lanes && it.visitsCount > 0 }) {
            throw SavedMapException(SavedMapException.Problem.NOT_APPLICABLE, "The $name side has no screen of $packageName")
        }
    }

    private fun visits(map: AppMap): Map<String, Visits> {
        fun of(side: Side) = map.lanesList.filter { it.id in side.lanes }.flatMap { it.visitsList }.groupBy { it.screenId }
        val before = of(before)
        val after = of(after)
        return map.screensList.associate { it.id to Visits(before[it.id].orEmpty(), after[it.id].orEmpty()) }
    }

    /** The steps of a screen only the before side has with those of the one only the after side has, best pairs first. */
    private fun join(map: AppMap): List<List<String>> {
        val visits = visits(map)
        val shown = map.screensList.filterNot { it.hidden }
        val left = shown.filter { visits.getValue(it.id).after.isEmpty() }.toMutableSet()
        val right = shown.filter { visits.getValue(it.id).before.isEmpty() }.toMutableSet()
        val pairs =
            left.flatMap { a -> right.filter { it.smallWindow == a.smallWindow }.map { b -> Triple(a, b, alike(a, b)) } }
                .filter { it.third > 0 }
                .sortedByDescending { it.third }
        return pairs.mapNotNull { (a, b, _) ->
            if (a !in left || b !in right) return@mapNotNull null
            left -= a
            right -= b
            listOf(a.getLooks(0).evidenceId, b.getLooks(0).evidenceId)
        }
    }

    /** How alike two screens the rule kept apart are, or 0 when it is too little to be one that changed. */
    private fun alike(
        a: MapScreen,
        b: MapScreen,
    ): Double =
        a.looksList.maxOf { one ->
            b.looksList.maxOf { other ->
                val left = seen.getValue(one.evidenceId)
                val right = seen.getValue(other.evidenceId)
                // Names alone say more than names and texts, when there are enough of them.
                val named = if (minOf(left.elements.size, right.elements.size) >= FEW_NAMES) shared(left.elements, right.elements) else 0.0
                val shared = maxOf(named, shared(left.parts, right.parts))
                val enough = if (left.title != null && left.title == right.title) SAME_TITLE else OTHER_TITLE
                if (shared >= enough) shared else 0.0
            }
        }

    /** The states that one side's actions led to, and the same actions on the other side did not. */
    private inner class StateChanges(
        tries: List<AppMapBuilder.Try>,
    ) {
        private val before = tries.filter { it.passage.laneId in this@MapComparison.before.lanes }.groupBy(::cause)
        private val after = tries.filter { it.passage.laneId in this@MapComparison.after.lanes }.groupBy(::cause)

        private fun cause(made: AppMapBuilder.Try) = Triple(made.screenId, made.action, made.filled)

        fun new(screen: MapScreen): List<String> = only(screen, after, before)

        fun notSeen(screen: MapScreen): List<String> = only(screen, before, after)

        /** As for controls: what [side] showed every time, and [other] never. */
        private fun only(
            screen: MapScreen,
            side: Map<Triple<String, MapAction, List<String>>, List<AppMapBuilder.Try>>,
            other: Map<Triple<String, MapAction, List<String>>, List<AppMapBuilder.Try>>,
        ): List<String> =
            screen.statesList
                .filterNot { it.hidden }
                .filter { state ->
                    val times = state.causesList.flatMapTo(HashSet()) { it.passagesList }
                    other.values.none { made -> made.any { it.passage in times } } &&
                        state.causesList.any { cause ->
                            val key = Triple(cause.fromScreenId, cause.action, cause.filledList.toList())
                            key in other && side[key].orEmpty().let { made -> made.isNotEmpty() && made.all { it.passage in times } }
                        }
                }.map { it.id }
    }

    private fun change(
        screen: MapScreen,
        visits: Visits,
        states: StateChanges,
        joined: Boolean,
    ): ScreenChange.Builder? {
        val change = ScreenChange.newBuilder().setBeforeEvidenceId(example(visits.before)).setAfterEvidenceId(example(visits.after))
        if (visits.before.isEmpty()) return change.setKind(ScreenChangeKind.SCREEN_CHANGE_KIND_NEW)
        if (visits.after.isEmpty()) return change.setKind(ScreenChangeKind.SCREEN_CHANGE_KIND_NOT_REACHED)
        // Texts of two languages do not compare; names do.
        val languages = visits.before.map { it.locales }.toSet() intersect visits.after.map { it.locales }.toSet()

        fun controls(side: List<MapVisit>): List<Set<ScreenControl>> =
            side
                .filter { languages.isEmpty() || it.locales in languages }
                .map { visit -> seen.getValue(visit.evidenceId).controls.filterTo(LinkedHashSet()) { languages.isNotEmpty() || it.resourceName.isNotEmpty() } }

        val before = controls(visits.before)
        val after = controls(visits.after)
        change.addAllAdded(only(after, before)).addAllRemoved(only(before, after))
        if (languages.isNotEmpty()) change.addAllNewStateIds(states.new(screen)).addAllNotSeenStateIds(states.notSeen(screen))
        val lists = change.addedCount + change.removedCount + change.newStateIdsCount + change.notSeenStateIdsCount
        if (lists == 0 && !joined) return null
        return change.setKind(ScreenChangeKind.SCREEN_CHANGE_KIND_CHANGED)
    }

    /** What every visit of [side] had and none of [other]: a control that comes and goes proves nothing. */
    private fun only(
        side: List<Set<ScreenControl>>,
        other: List<Set<ScreenControl>>,
    ): List<MapControl> {
        val elsewhere = other.flatMapTo(HashSet()) { controls -> controls.map { it.key } }
        return side
            .first()
            .distinctBy { it.key }
            .filter { control -> control.key !in elsewhere && side.all { controls -> controls.any { it.key == control.key } } }
            .map {
                MapControl
                    .newBuilder()
                    .setResourceName(it.resourceName)
                    .setText(it.text)
                    .build()
            }
    }

    private fun example(visits: List<MapVisit>): String =
        (visits.firstOrNull { seen.getValue(it.evidenceId).hasPicture } ?: visits.firstOrNull())?.evidenceId.orEmpty()

    companion object {
        private const val SAME_TITLE = 0.5
        private const val OTHER_TITLE = 0.7
        private const val FEW_NAMES = 3

        private fun afterLane(device: String) = "$device/after"

        /**
         * Compares what [replay] gives to the two sides. It is called again when they share whole paths:
         * whether a path is the same is only known at its end.
         */
        suspend fun of(
            packageName: String,
            maxVisits: Int = MapFeed.MAX_VISITS,
            replay: suspend (MapComparison) -> Unit,
        ): CompareMapsResponse {
            val comparison = MapComparison(packageName, maxVisits).also { replay(it) }
            if (comparison.same().isEmpty()) return comparison.result()
            return MapComparison(packageName, maxVisits, comparison).also { replay(it) }.result()
        }
    }
}
