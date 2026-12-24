package io.github.noamcohen48.tap.daemon.appmap

import io.github.noamcohen48.tap.api.v1.AppMap
import io.github.noamcohen48.tap.api.v1.FindWayResponse
import io.github.noamcohen48.tap.api.v1.MapAction
import io.github.noamcohen48.tap.api.v1.MapArrow
import io.github.noamcohen48.tap.api.v1.MapPassage
import io.github.noamcohen48.tap.api.v1.MapWayStep
import java.util.PriorityQueue

/** The ways on a drawn [map] from one screen to another. */
internal class MapWays(
    private val map: AppMap,
) {
    private val lanes = map.lanesList.associateBy { it.id }

    fun find(
        from: String,
        to: String,
    ): FindWayResponse {
        val screens = map.screensList.mapTo(HashSet()) { it.id }
        listOf(from, to).firstOrNull { it.isNotEmpty() && it !in screens }?.let {
            throw SavedMapException(SavedMapException.Problem.NOT_FOUND, "The map has no screen $it")
        }
        val way = shortest(from, to)
        return FindWayResponse
            .newBuilder()
            .setFound(way != null)
            .addAllSteps(way.orEmpty().map(::step))
            .build()
    }

    /** Empty from a screen to itself; null when no way was seen. */
    private fun shortest(
        from: String,
        to: String,
    ): List<MapArrow>? {
        val leaving = map.arrowsList.groupBy { it.fromScreenId }
        val cost = hashMapOf(from to 0)
        val via = HashMap<String, MapArrow>()
        val open = PriorityQueue<Pair<String, Int>>(compareBy { it.second })
        open += from to 0
        while (true) {
            val (at, soFar) = open.poll() ?: return null
            if (at == to) break
            if (soFar > cost.getValue(at)) continue
            for (arrow in leaving[at].orEmpty()) {
                val next = soFar + cost(arrow)
                if (next >= (cost[arrow.toScreenId] ?: Int.MAX_VALUE)) continue
                cost[arrow.toScreenId] = next
                via[arrow.toScreenId] = arrow
                open += arrow.toScreenId to next
            }
        }
        return generateSequence(to.takeIf { it != from }?.let(via::getValue)) { arrow ->
            arrow.fromScreenId.takeIf { it != from }?.let(via::getValue)
        }.toList().asReversed()
    }

    private fun cost(arrow: MapArrow): Int =
        1 + (if (arrow.passagesList.all { it.uncertain }) DETOUR else 0) + (if (arrow.throughPackage.isNotEmpty()) DETOUR else 0)

    private fun step(arrow: MapArrow): MapWayStep {
        // The least that was needed; of equals the newest, and one that is sure before one that is not.
        val (passage, before) =
            arrow.passagesList
                .map { it to before(it, arrow.fromScreenId) }
                .minWith(compareBy({ it.first.uncertain }, { it.second.size }, { -(lanes[it.first.laneId]?.startedAtMs ?: 0) }))
        return MapWayStep
            .newBuilder()
            .setArrow(arrow.toBuilder().clearPassages().addPassages(passage))
            .addAllBefore(before.takeLast(MAX_BEFORE))
            .build()
    }

    /** What the lane of [passage] did on the screen since it came there, without the action that left it. */
    private fun before(
        passage: MapPassage,
        screenId: String,
    ): List<MapAction> {
        if (passage.callSeq == 0L || screenId.isEmpty()) return emptyList()
        val visits = lanes[passage.laneId]?.visitsList ?: return emptyList()
        val left = visits.indexOfFirst { it.callSeq == passage.callSeq }
        if (left < 0) return emptyList()
        // The step that left is the last of these; a visit after a cut follows from nothing before it.
        val here = visits.subList(0, left + 1)
        val path = here.subList(here.indexOfLast { it.afterCut }.coerceAtLeast(0), left)
        return path
            .takeLastWhile { it.screenId == screenId }
            .filter { it.hasAction() }
            .map { it.action }
    }

    companion object {
        /** How many more arrows a surer way may have. */
        private const val DETOUR = 3
        const val MAX_BEFORE = 50
    }
}
