package io.github.noamcohen48.tap.protocol

import io.github.noamcohen48.tap.api.v1.Direction
import io.github.noamcohen48.tap.api.v1.ScrollObservation
import io.github.noamcohen48.tap.api.v1.ScrollObservation.Edge
import io.github.noamcohen48.tap.api.v1.ScrollObservation.Movement

/**
 * What one command's scroll target said about its own scrolling: the events attributed to it, and
 * the directional scroll actions it offers afterwards. Where the two disagree, the edge is unknown.
 */
class ScrollEvidence(
    private val direction: Direction,
) {
    private var moved = false
    private var events = 0L
    private var edge = Edge.EDGE_UNSPECIFIED
    private var offered = Edge.EDGE_UNSPECIFIED
    private var stopSeen = true

    /** Missing/zero deltas do not establish absence of movement. Latest usable edge wins. */
    @Synchronized
    fun observe(
        position: Int,
        maximum: Int,
        delta: Int,
    ) {
        events++
        // Android 9 uses -1 for an unset delta; a real -1 pixel move is indistinguishable.
        if (delta != 0 && delta != -1) moved = true
        val atEdge =
            when {
                position >= 0 && maximum > 0 && position <= maximum -> {
                    when (direction) {
                        Direction.DIR_UP, Direction.DIR_LEFT -> position == 0
                        Direction.DIR_DOWN, Direction.DIR_RIGHT -> position == maximum
                        else -> return
                    }
                }

                else -> {
                    return
                }
            }
        edge = if (atEdge) Edge.EDGE_REACHED else Edge.EDGE_NOT_REACHED
    }

    /**
     * The scroll actions the target offers now: [further] in the command's direction, [back] in
     * the opposite one. Not offering [further] is an end only from a target that offers [back]:
     * one that offers neither is disabled, has nothing to scroll or does not use these actions.
     */
    @Synchronized
    fun offers(
        further: Boolean,
        back: Boolean,
    ) {
        offered =
            when {
                further -> Edge.EDGE_NOT_REACHED
                back -> Edge.EDGE_REACHED
                else -> Edge.EDGE_UNSPECIFIED
            }
    }

    /**
     * Waits until the target has been still for [quietMs]: no scroll event, and no change in
     * [content], a comparable reading of where its content is (null when it cannot be read).
     * [before] is that reading from before the input. False when the target was still moving after
     * [limitMs], or when [sleep] gave up (returned false).
     *
     * A target that neither sent an event nor visibly moved may be moving unseen, so being quiet
     * does not show that it stopped: [snapshot] then trusts an offered action only for an end.
     */
    fun awaitQuiet(
        quietMs: Long,
        limitMs: Long,
        nowMs: () -> Long,
        before: Any? = null,
        content: () -> Any? = { null },
        sleep: (Long) -> Boolean,
    ): Boolean {
        val started = nowMs()
        var seen = eventCount()
        var place = before
        setStopSeen(seen > 0)
        var quietSince = started
        while (true) {
            val read = content()
            val now = nowMs()
            val count = eventCount()
            val shifted = read != null && place != null && read != place
            if (read != null) place = read
            if (count != seen || shifted) {
                seen = count
                quietSince = now
                setStopSeen(true)
            }
            if (now - quietSince >= quietMs) return true
            val left = limitMs - (now - started)
            if (left <= 0 || !sleep(minOf(QUIET_POLL_MS, left))) return false
        }
    }

    @Synchronized
    private fun eventCount(): Long = events

    @Synchronized
    private fun setStopSeen(value: Boolean) {
        stopSeen = value
    }

    /**
     * Detached evidence; no event or node retained. Content that has not [settled] is still
     * moving, so its last position says nothing about where it will stop: the edge is unknown.
     */
    @Synchronized
    fun snapshot(settled: Boolean = true): ScrollObservation =
        ScrollObservation
            .newBuilder()
            .setMovement(if (moved) Movement.MOVEMENT_MOVED else Movement.MOVEMENT_UNSPECIFIED)
            .setEdge(if (settled) agreedEdge() else Edge.EDGE_UNSPECIFIED)
            .build()

    private fun agreedEdge(): Edge {
        val action = if (offered == Edge.EDGE_NOT_REACHED && !stopSeen) Edge.EDGE_UNSPECIFIED else offered
        return when {
            action == Edge.EDGE_UNSPECIFIED -> edge
            edge == Edge.EDGE_UNSPECIFIED || edge == action -> action
            else -> Edge.EDGE_UNSPECIFIED
        }
    }

    private companion object {
        const val QUIET_POLL_MS = 50L
    }
}
