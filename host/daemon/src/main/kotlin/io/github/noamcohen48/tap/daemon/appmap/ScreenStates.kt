package io.github.noamcohen48.tap.daemon.appmap

import io.github.noamcohen48.tap.api.v1.MapAction
import io.github.noamcohen48.tap.api.v1.MapPassage
import io.github.noamcohen48.tap.api.v1.MapSign
import io.github.noamcohen48.tap.api.v1.MapSignKind
import io.github.noamcohen48.tap.api.v1.MapState
import io.github.noamcohen48.tap.api.v1.MapStateCause
import io.github.noamcohen48.tap.daemon.storage.StoredMapEdit
import kotlin.math.ceil

/** One time an action was followed by [signs] on the screen at [place], which [evidenceId] shows. */
internal class StateSeen(
    val place: Place,
    val evidenceId: String,
    val hasPicture: Boolean,
    val signs: List<Sign>,
    /** Where the action was made; null = from outside the app. */
    val from: Place?,
    val action: MapAction,
    val filled: List<String>,
    val passage: MapPassage,
    /** The visit of its path that the action led to. */
    val visit: Int,
)

/**
 * Sorts what the screens showed after an action into states. Two times are the same state when their
 * strongest signs are the same: an error stays one state whatever else changed with it. A text that is
 * another one nearly every time is data, and no state. Nor is something that only went away: mostly it was
 * covered, or left with the state before.
 */
internal class ScreenStates<S : Any>(
    seen: List<StateSeen>,
    private val screenOf: (Place) -> S,
    private val idOf: (S) -> String,
    edits: List<StoredMapEdit>,
) {
    private class Group(
        /** Stays the same whatever is merged. */
        val number: Int,
        val times: MutableList<Time>,
        var hidden: Boolean = false,
    )

    private class Time(
        val seen: StateSeen,
        val signs: List<Sign>,
    )

    private val seen: Map<S, List<StateSeen>> = seen.groupBy { screenOf(it.place) }
    private val data: Map<String, Set<String>> = this.seen.entries.associate { (screen, seen) -> idOf(screen) to data(seen) }
    private val groups: Map<S, List<Group>>

    init {
        val byScreen =
            this.seen.mapValues { (screen, seen) ->
                group(seen.map { Time(it, told(idOf(screen), it.signs)) }.filter { it.signs.isNotEmpty() })
            }
        val byEvidence = HashMap<String, Pair<MutableList<Group>, Group>>()
        for (states in byScreen.values) for (state in states) for (time in state.times) byEvidence.putIfAbsent(time.seen.evidenceId, states to state)
        for (edit in edits) {
            if (edit.hasMergeStates()) {
                val same = edit.mergeStates.evidenceIdsList.mapNotNull(byEvidence::get).distinctBy { it.second }
                val (states, into) = same.firstOrNull() ?: continue
                for ((of, other) in same.drop(1)) {
                    // A correction of the screens may have moved it to another one since.
                    if (of !== states) continue
                    into.times += other.times
                    into.hidden = into.hidden || other.hidden
                    states -= other
                    other.times.forEach { byEvidence[it.seen.evidenceId] = states to into }
                }
            } else if (edit.hasHideStateEvidenceId()) {
                byEvidence[edit.hideStateEvidenceId]?.second?.hidden = true
            }
        }
        groups = byScreen
    }

    /** One time a state was seen on screen [screenId]; the times of one state have the same [key]. */
    class Shown(
        val seen: StateSeen,
        val screenId: String,
        val key: Set<Any>,
        val hidden: Boolean,
    )

    fun shown(): List<Shown> =
        groups.flatMap { (screen, states) ->
            states.flatMap { state -> state.times.map { Shown(it.seen, idOf(screen), key(it.signs), state.hidden) } }
        }

    /** The times that tell data from what a screen says: without the others the same texts are data. The first in [order] are taken. */
    fun samples(order: Comparator<StateSeen>): Set<StateSeen> {
        val samples = HashSet<StateSeen>()
        for (times in seen.values) {
            val bySlot = HashMap<Pair<String, MapSignKind>, MutableList<Pair<StateSeen, String>>>()
            for (time in times.sortedWith(order)) {
                for (sign in time.signs) if (sign.kind in TEXTS) bySlot.getOrPut(sign.slot to sign.kind, ::mutableListOf) += time to sign.text
            }
            for (said in bySlot.values) {
                val different = said.distinctBy { it.second }
                if (different.size < MANY_TEXTS) continue
                if (isData(different.size, said.size)) {
                    different.take(MANY_TEXTS).mapTo(samples) { it.first }
                } else {
                    different.mapTo(samples) { it.first }
                    val again = said.toMutableList().apply { different.forEach(::remove) }
                    again.take(ceil(different.size / REPEATED).toInt() - different.size).mapTo(samples) { it.first }
                }
            }
        }
        return samples
    }

    /** The states of [screen], messages and errors first. */
    fun of(screen: S): List<MapState> =
        groups[screen].orEmpty().map { it to "${idOf(screen)}/${it.number}" }.sortedBy { strength(it.first.times.first().signs) }.map { (state, id) ->
            // A merged state says what its first one does.
            val key = key(state.times.first().signs)
            val alike = state.times.filter { key(it.signs) == key }
            val example = alike.firstOrNull { it.seen.hasPicture } ?: alike.first()
            val always = alike.map { time -> time.signs.mapTo(HashSet(), ::plain) }.reduce { all, next -> all.apply { retainAll(next) } }
            MapState
                .newBuilder()
                .setId(id)
                .addAllSigns(example.signs.filter { plain(it) in always }.sortedBy { STRENGTH.getValue(it.kind) }.take(MAX_SIGNS).map(::sign))
                .addAllCauses(causes(state))
                .setEvidenceId(example.seen.evidenceId)
                .setHidden(state.hidden)
                .build()
        }

    private fun causes(state: Group): List<MapStateCause> =
        state.times
            .groupBy { Triple(it.seen.from?.let(screenOf), it.seen.action, it.seen.filled) }
            .entries
            .sortedByDescending { it.value.size }
            .map { (cause, times) ->
                val (from, action, filled) = cause
                MapStateCause
                    .newBuilder()
                    .setFromScreenId(from?.let(idOf).orEmpty())
                    .setAction(action)
                    .addAllFilled(filled)
                    .addAllPassages(times.map { it.seen.passage })
                    .build()
            }

    /** The places on a screen that say data. What came and went said it once, not twice. */
    private fun data(seen: List<StateSeen>): Set<String> =
        seen
            .flatMap { it.signs }
            .filter { it.kind in TEXTS }
            .groupBy({ it.slot to it.kind }, { it.text })
            .filterValues { isData(it.distinct().size, it.size) }
            .keys
            .mapTo(HashSet()) { it.first }

    /** What of [signs] on screen [screenId] is not known to be data; nothing when all that is left is that something went away. */
    fun told(
        screenId: String,
        signs: List<Sign>,
    ): List<Sign> {
        val known = data[screenId].orEmpty()
        return signs.filterNot { it.kind in TEXTS && it.slot in known }.takeIf { left -> left.any { it.kind != MapSignKind.MAP_SIGN_KIND_HIDES } }.orEmpty()
    }

    private fun group(times: List<Time>): MutableList<Group> = times.groupBy { key(it.signs) }.values.mapIndexedTo(mutableListOf()) { index, times -> Group(index + 1, times.toMutableList()) }

    companion object {
        /** A place that said this many different things, and each not much more than once, says data. */
        private const val MANY_TEXTS = 4
        private const val REPEATED = 0.5
        private const val MAX_SIGNS = 12
        private const val MAX_QUOTED = 120
        private val TEXTS = setOf(MapSignKind.MAP_SIGN_KIND_SHOWS, MapSignKind.MAP_SIGN_KIND_HIDES)
        private val STRENGTH =
            mapOf(
                MapSignKind.MAP_SIGN_KIND_MESSAGE to 0,
                MapSignKind.MAP_SIGN_KIND_ERROR to 0,
                MapSignKind.MAP_SIGN_KIND_SHOWS to 1,
                MapSignKind.MAP_SIGN_KIND_ENABLED to 2,
                MapSignKind.MAP_SIGN_KIND_DISABLED to 2,
                MapSignKind.MAP_SIGN_KIND_CHECKED to 2,
                MapSignKind.MAP_SIGN_KIND_UNCHECKED to 2,
                MapSignKind.MAP_SIGN_KIND_SELECTED to 2,
                MapSignKind.MAP_SIGN_KIND_HIDES to 3,
            )

        /** Whether a place that said [different] texts in [times] times says data. */
        private fun isData(
            different: Int,
            times: Int,
        ): Boolean = different >= MANY_TEXTS && different > times * REPEATED

        private fun strength(signs: List<Sign>): Int = signs.minOf { STRENGTH.getValue(it.kind) }

        private fun plain(sign: Sign): Triple<MapSignKind, String, String> = Triple(sign.kind, sign.control, ScreenLook.plain(sign.text.ifEmpty { sign.label }))

        /** What makes [signs] the same state as others. */
        fun key(signs: List<Sign>): Set<Any> = strength(signs).let { strongest -> signs.filter { STRENGTH.getValue(it.kind) == strongest }.mapTo(HashSet(), ::plain) }

        private fun sign(sign: Sign): MapSign =
            MapSign
                .newBuilder()
                .setKind(sign.kind)
                .setResourceName(sign.control)
                .setLabel(sign.label)
                .setText(sign.text)
                .setTextBefore(sign.before)
                .setSummary(summary(sign))
                .build()

        private fun summary(sign: Sign): String {
            fun quoted(text: String) = "“${if (text.length <= MAX_QUOTED) text else text.take(MAX_QUOTED - 1) + "…"}”"
            val control = quoted(sign.label.ifEmpty { sign.control })
            val said = quoted(sign.text.ifEmpty { sign.label.ifEmpty { sign.control } })
            return when (sign.kind) {
                MapSignKind.MAP_SIGN_KIND_MESSAGE -> "says $said"
                MapSignKind.MAP_SIGN_KIND_ERROR -> if (sign.label.isEmpty()) "says $said" else "$control says $said"
                MapSignKind.MAP_SIGN_KIND_SHOWS -> "shows $said"
                MapSignKind.MAP_SIGN_KIND_HIDES -> "no longer shows $said"
                MapSignKind.MAP_SIGN_KIND_ENABLED -> "$control is enabled"
                MapSignKind.MAP_SIGN_KIND_DISABLED -> "$control is disabled"
                MapSignKind.MAP_SIGN_KIND_CHECKED -> "$control is checked"
                MapSignKind.MAP_SIGN_KIND_UNCHECKED -> "$control is unchecked"
                MapSignKind.MAP_SIGN_KIND_SELECTED -> "$control is selected"
                MapSignKind.MAP_SIGN_KIND_UNSPECIFIED, MapSignKind.UNRECOGNIZED -> ""
            }
        }
    }
}
