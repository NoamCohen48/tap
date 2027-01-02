package io.github.noamcohen48.tap.companion

import kotlin.math.sqrt

/**
 * Lets sound through to the recognizer and keeps back silence, which costs as much to recognize as speech.
 * What counts as silence follows the room. The moments before a sound go along with it, so no word loses its start.
 */
internal class SilenceGate {
    private val before = ArrayDeque<ShortArray>()
    private var room = 0.0
    private var open = 0

    fun pass(chunk: ShortArray): List<ShortArray> {
        val loudness = sqrt(chunk.sumOf { it.toDouble() * it } / chunk.size.coerceAtLeast(1))
        // Falls at once and rises slowly, so speech does not become the room.
        room = if (room == 0.0 || loudness < room) loudness else room + (loudness - room) * RISE
        if (loudness > maxOf(room * ABOVE_ROOM, FAINT)) open = HOLD
        if (open == 0) {
            before.addLast(chunk)
            if (before.size > LEAD) before.removeFirst()
            return emptyList()
        }
        open--
        return (before + listOf(chunk)).also { before.clear() }
    }

    /** In chunks of a tenth of a second. The recognizer needs the silence after a phrase to end it. */
    private companion object {
        const val LEAD = 5
        const val HOLD = 20
        const val RISE = .01
        const val ABOVE_ROOM = 1.6
        const val FAINT = 40.0
    }
}
