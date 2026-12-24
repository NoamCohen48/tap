package io.github.noamcohen48.tap.daemon.appmap

import io.github.noamcohen48.tap.api.v1.AppMap
import io.github.noamcohen48.tap.api.v1.MapAction
import io.github.noamcohen48.tap.api.v1.MapLane
import io.github.noamcohen48.tap.api.v1.MapVisit
import io.github.noamcohen48.tap.daemon.storage.StoredCrawl
import io.github.noamcohen48.tap.daemon.storage.StoredMapEdit
import io.github.noamcohen48.tap.daemon.storage.StoredMapLane
import io.github.noamcohen48.tap.daemon.storage.StoredMapStep
import java.nio.file.Path
import java.util.BitSet

/**
 * Chooses which steps of the learned paths of a drawn [map] stay when there are too many: first those
 * without which a screen, a look, a way, an exit or a correction would be gone, then the newest.
 * Paths that a person or a crawler added are never touched, and what they show need not be kept twice.
 */
internal class MapThinning(
    private val map: AppMap,
    private val builder: AppMapBuilder,
    private val edits: List<StoredMapEdit>,
    private val crawls: List<StoredCrawl>,
    private val pictured: Set<String>,
) {
    /** What stays of one path: of its visits, and of the steps between them. */
    inner class Stays(
        val lane: MapLane,
        /** Older paths first. */
        val age: Int,
    ) {
        val visits: List<MapVisit> = lane.visitsList
        private val kept = BitSet()

        /** The visits after which the path went to another app that must stay on the map. */
        private val left = BitSet()
        val walks = HashMap<Int, AppMapBuilder.Walk>()
        val count: Int get() = kept.cardinality()

        fun keep(visit: Int) {
            if (lane.learned && !kept[visit]) {
                kept.set(visit)
                total++
            }
        }

        /** The visits of the stay on the screen that ends with [visit], as [MapWays] reads what was done on it. */
        fun stay(visit: Int): IntRange {
            var first = visit
            while (first > 0 && visit - first < MapWays.MAX_BEFORE && !visits[first].afterCut && visits[first - 1].screenId == visits[visit].screenId) first--
            return first..visit
        }

        /** Keeps how [visit] was reached, with what was done on the screen before it. */
        fun keepWay(visit: Int) {
            keep(visit)
            if (walks[visit]?.from.orEmpty().isNotEmpty()) stay(visit - 1).forEach(::keep)
        }

        fun keepExit(visit: Int) {
            stay(visit).forEach(::keep)
            left.set(visit)
        }

        /** Whether what lies before [visit] stays: only where it says how that was reached, and says it whole. */
        private fun reached(visit: Int): Boolean {
            val walk = walks[visit]
            return when {
                visit == visits.size -> visit > 0 && kept[visit - 1]
                !kept[visit] -> visit > 0 && left[visit - 1]
                visit == 0 || walk?.from == "" -> true
                !kept[visit - 1] -> false
                walk == null || walk.from == walk.to -> true
                else -> stay(visit - 1).all { kept[it] }
            }
        }

        /** Writes what stays of the path from [from] to [to]; null when nothing does. */
        fun write(
            stored: StoredMapLane,
            from: Path,
            to: Path,
        ): StoredMapLane? {
            if (count == visits.size) return stored
            if (count == 0) return null
            val screens = visits.withIndex().associate { it.value.evidenceId to it.index }
            val calls = visits.withIndex().filter { it.value.callSeq > 0 }.associate { it.value.callSeq to it.index }
            // The visit whose call and screen come now, and the last one whose screen came.
            var at = -1
            var past = -1
            var dropped = 0L
            var last = 0L
            MessageWriter(to).use { out ->
                MessageReader.steps(from) { step ->
                    val entry = step.entry
                    last = entry.sequence
                    val visit = if (entry.hasEvidence()) screens[entry.evidence.evidenceId]?.also { past = it } else calls[entry.call.seq]
                    // Its other half is written already: nothing may come between the two.
                    val begun = visit != null && visit == at
                    if (visit != null) at = visit
                    // The language of all that follows is told by it.
                    val stays = entry.call.app.operation == "set_locales" || if (visit != null) kept[visit] else reached(past + 1)
                    if (stays) {
                        val apart = visit != null && visit > 0 && kept[visit - 1] && !reached(visit)
                        val cut = if (begun) 0 else if (apart) last else dropped
                        out.write(if (cut > step.cutAfter) step.toBuilder().setCutAfter(cut).build() else step)
                        dropped = 0
                    } else {
                        dropped = last
                    }
                    true
                }
                out.commit()
            }
            return stored
                .toBuilder()
                .setVisits(count)
                .setStartedAtMs(lane.startedAtMs)
                .setThinnedThrough(maxOf(stored.thinnedThrough, last))
                .build()
        }
    }

    private var total = 0
    private val paths = map.lanesList.sortedBy { it.startedAtMs }.mapIndexed { age, lane -> Stays(lane, age) }

    /** One visit, or the way that led to it. */
    private class Step(
        val path: Stays,
        val visit: Int,
        val walk: AppMapBuilder.Walk? = null,
    ) {
        val shown: MapVisit get() = path.visits[visit]
    }

    /** The newest first. */
    private val newest = compareByDescending<Step> { it.path.age }.thenByDescending { it.visit }

    /** The paths by their attached device, with at most [most] visits in at most [mostPaths] paths; null when more must stay. */
    fun plan(
        most: Int,
        mostPaths: Int,
    ): Map<String, Stays>? {
        val byLane = paths.associateBy { it.lane.id }
        val ways = builder.walks().map { Step(byLane.getValue(it.laneId), it.visit, it) }
        ways.forEach { it.path.walks[it.visit] = it.walk!! }
        val visits = paths.flatMap { path -> path.visits.indices.map { Step(path, it) } }.sortedWith(newest)
        val byEvidence = visits.associateBy { it.shown.evidenceId }

        builder.founders().mapNotNull(byEvidence::get).forEach { it.path.keepWay(it.visit) }
        val named = map.screensList.flatMap { screen -> screen.looksList.map { it.evidenceId } } + edits.flatMap(::anchors)
        named.mapNotNull(byEvidence::get).forEach { it.path.keep(it.visit) }

        // Of each version what it showed, once; the newest versions must have it.
        val seen =
            visits
                .groupBy { it.path.lane.appVersion.code }
                .entries
                .sortedByDescending { it.key }
                .map { (_, steps) ->
                    steps.groupBy { builder.placeOf(it.shown.evidenceId) }.values.map { same -> same.firstOrNull { it.shown.evidenceId in pictured } ?: same.first() }
                }
        seen.take(VERSIONS).flatten().forEach { it.path.keep(it.visit) }

        val moves = ways.filter { it.walk!!.from != it.walk.to }
        val best =
            compareBy<Step> { it.walk!!.uncertain }
                .thenBy { if (it.walk!!.from.isEmpty()) 0 else it.path.stay(it.visit - 1).count() }
                .then(newest)
        moves.groupBy { Triple(it.walk!!.from, it.walk.to, it.walk.through) }.values.forEach { same -> same.minWith(best).let { it.path.keepWay(it.visit) } }
        builder
            .exits()
            .map { (lane, visit, app) -> Step(byLane.getValue(lane), visit) to app }
            .groupBy({ (step, app) -> step.shown.screenId to app }, { it.first })
            .values
            .forEach { same -> same.minWith(newest).let { it.path.keepExit(it.visit) } }
        keepOpened(moves, visits)
        if (total > most || paths.count { it.count > 0 } > mostPaths) return null

        val enough = most * 4L / 5
        val enoughPaths = mostPaths * 4L / 5
        var used = paths.count { it.count > 0 }

        /** Whether [step] still fits; counts its path when it is the first that stays of it. */
        fun fits(step: Step): Boolean {
            if (total >= enough || !step.path.lane.learned) return false
            if (step.path.count > 0) return true
            if (used >= enoughPaths) return false
            used++
            return true
        }
        seen.drop(VERSIONS).flatten().forEach { if (fits(it)) it.path.keep(it.visit) }
        moves
            .sortedWith(newest)
            .distinctBy { ArrowKey(it.walk!!.from, it.walk.to, it.walk.action, it.walk.through) }
            .forEach { if (fits(it)) it.path.keepWay(it.visit) }
        visits.forEach { if (fits(it)) it.path.keep(it.visit) }
        return paths.filter { it.lane.learned }.associateBy { it.lane.id }
    }

    private data class ArrowKey(
        val from: String,
        val to: String,
        val action: MapAction?,
        val through: String,
    )

    /** What a crawler left and somebody did since stays done. */
    private fun keepOpened(
        moves: List<Step>,
        visits: List<Step>,
    ) {
        val left =
            crawls.flatMap { it.unopenedList }.mapNotNullTo(HashSet()) { control ->
                map.lanesList
                    .firstNotNullOfOrNull { lane -> lane.visitsList.firstOrNull { it.evidenceId == control.evidenceId } }
                    ?.let { it.screenId to control.control.lowercase() }
            }
        if (left.isEmpty()) return
        moves
            .sortedWith(newest)
            .distinctBy { it.walk!!.from to it.walk.action?.target?.lowercase() }
            .filter { it.walk!!.from to it.walk.action?.target?.lowercase() in left }
            .forEach { it.path.keepWay(it.visit) }
        visits
            .distinctBy { it.shown.screenId to it.shown.action.target.lowercase() }
            .filter { it.shown.screenId to it.shown.action.target.lowercase() in left }
            .forEach { it.path.keep(it.visit) }
    }

    private fun anchors(edit: StoredMapEdit): List<String> =
        when (edit.changeCase) {
            StoredMapEdit.ChangeCase.MERGE -> edit.merge.evidenceIdsList
            StoredMapEdit.ChangeCase.SEPARATE_EVIDENCE_ID -> listOf(edit.separateEvidenceId)
            StoredMapEdit.ChangeCase.RENAME -> listOf(edit.rename.evidenceId)
            StoredMapEdit.ChangeCase.HIDE_EVIDENCE_ID -> listOf(edit.hideEvidenceId)
            StoredMapEdit.ChangeCase.CHANGE_NOT_SET, null -> emptyList()
        }

    companion object {
        /** Of how many versions every look stays. */
        private const val VERSIONS = 3

        /** What a map says that must be the same after steps were left out. */
        fun outline(map: AppMap): Set<Any> {
            val outline = HashSet<Any>()
            for (screen in map.screensList) {
                outline.add(listOf(screen.id, screen.smallWindow, screen.hidden, screen.looksList.mapTo(HashSet()) { it.look }))
                screen.exitsList.forEach { outline.add(listOf("exit", screen.id, it.packageName)) }
                screen.unopenedList.forEach { outline.add(listOf("unopened", screen.id, it)) }
            }
            map.arrowsList
                .groupBy { Triple(it.fromScreenId, it.toScreenId, it.throughPackage) }
                .forEach { (way, arrows) -> outline.add(listOf("way", way, arrows.all { arrow -> arrow.passagesList.all { it.uncertain } })) }
            return outline
        }
    }
}
