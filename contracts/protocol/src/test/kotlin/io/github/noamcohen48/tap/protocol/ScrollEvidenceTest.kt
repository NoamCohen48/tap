package io.github.noamcohen48.tap.protocol

import io.github.noamcohen48.tap.api.v1.Direction
import io.github.noamcohen48.tap.api.v1.ScrollObservation.Edge
import io.github.noamcohen48.tap.api.v1.ScrollObservation.Movement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ScrollEvidenceTest {
    @Test
    fun `no events zero ranges and unset deltas stay unknown`() {
        val evidence = ScrollEvidence(Direction.DIR_DOWN)
        assertEquals(Edge.EDGE_UNSPECIFIED, evidence.snapshot().edge)
        evidence.observe(0, 0, 0)
        evidence.observe(-1, -1, -1)
        assertEquals(Edge.EDGE_UNSPECIFIED, evidence.snapshot().edge)
        assertEquals(Movement.MOVEMENT_UNSPECIFIED, evidence.snapshot().movement)
    }

    @Test
    fun `last gesture can move and reach edge`() {
        val evidence = ScrollEvidence(Direction.DIR_DOWN)
        evidence.observe(100, 100, 25)
        assertEquals(Edge.EDGE_REACHED, evidence.snapshot().edge)
        assertEquals(Movement.MOVEMENT_MOVED, evidence.snapshot().movement)
    }

    @Test
    fun `latest usable offset supersedes earlier edge`() {
        val evidence = ScrollEvidence(Direction.DIR_UP)
        evidence.observe(0, 100, -10)
        evidence.observe(10, 100, 10)
        evidence.observe(-1, -1, 0)
        assertEquals(Edge.EDGE_NOT_REACHED, evidence.snapshot().edge)
    }

    @Test
    fun `content is settled once it reports no scroll event for the quiet period`() {
        val evidence = ScrollEvidence(Direction.DIR_DOWN)
        var now = 0L
        val settled =
            evidence.awaitQuiet(quietMs = 300, limitMs = 5_000, nowMs = { now }) { ms ->
                now += ms
                if (now <= 1_000 && now % 100 == 0L) evidence.observe(now.toInt(), 1_000, 100)
                true
            }
        assertEquals(true, settled)
        assertEquals(1_300L, now)
        assertEquals(Edge.EDGE_REACHED, evidence.snapshot(settled).edge)
    }

    @Test
    fun `content that is still moving has no known edge`() {
        val evidence = ScrollEvidence(Direction.DIR_DOWN)
        var now = 0L
        val settled =
            evidence.awaitQuiet(quietMs = 300, limitMs = 1_000, nowMs = { now }) { ms ->
                now += ms
                evidence.observe(now.toInt(), 9_000, 50)
                true
            }
        assertEquals(false, settled)
        assertEquals(1_000L, now)
        assertEquals(Edge.EDGE_UNSPECIFIED, evidence.snapshot(settled).edge)
        assertEquals(Movement.MOVEMENT_MOVED, evidence.snapshot(settled).movement)
    }

    @Test
    fun `an interrupted or too short wait is not settled`() {
        val evidence = ScrollEvidence(Direction.DIR_DOWN)
        assertEquals(false, evidence.awaitQuiet(300, 5_000, { 0L }) { false })
        assertEquals(false, evidence.awaitQuiet(300, 0, { 0L }) { true })
    }

    @Test
    fun `offered actions answer when events give no position`() {
        val evidence = ScrollEvidence(Direction.DIR_DOWN)
        evidence.observe(0, 0, 0)
        evidence.offers(further = true, back = true)
        assertEquals(Edge.EDGE_NOT_REACHED, evidence.snapshot().edge)
        evidence.offers(further = false, back = true)
        assertEquals(Edge.EDGE_REACHED, evidence.snapshot().edge)
        assertEquals(Edge.EDGE_UNSPECIFIED, evidence.snapshot(settled = false).edge)
        assertEquals(Movement.MOVEMENT_UNSPECIFIED, evidence.snapshot().movement)
    }

    @Test
    fun `a target that offers no scroll action at all is not at an end`() {
        val evidence = ScrollEvidence(Direction.DIR_DOWN)
        evidence.offers(further = false, back = false)
        assertEquals(Edge.EDGE_UNSPECIFIED, evidence.snapshot().edge)
        evidence.observe(100, 100, 25)
        assertEquals(Edge.EDGE_REACHED, evidence.snapshot().edge)
    }

    @Test
    fun `a position and an offered action that disagree leave the edge unknown`() {
        val evidence = ScrollEvidence(Direction.DIR_DOWN)
        evidence.observe(100, 100, 25)
        evidence.offers(further = true, back = true)
        assertEquals(Edge.EDGE_UNSPECIFIED, evidence.snapshot().edge)
        evidence.observe(50, 100, -50)
        assertEquals(Edge.EDGE_NOT_REACHED, evidence.snapshot().edge)
    }

    @Test
    fun `content that moves without events is waited for`() {
        val evidence = ScrollEvidence(Direction.DIR_DOWN)
        var now = 0L
        val settled =
            evidence.awaitQuiet(300, 5_000, { now }, before = 0L, content = { minOf(now, 1_000L) }) { ms ->
                now += ms
                true
            }
        assertEquals(true, settled)
        assertEquals(1_300L, now)
        evidence.offers(further = true, back = true)
        assertEquals(Edge.EDGE_NOT_REACHED, evidence.snapshot(settled).edge)
    }

    @Test
    fun `more to scroll needs a stop that was seen but an end does not`() {
        val evidence = ScrollEvidence(Direction.DIR_DOWN)
        var now = 0L
        val settled =
            evidence.awaitQuiet(300, 5_000, { now }, before = "same", content = { "same" }) { ms ->
                now += ms
                true
            }
        assertEquals(true, settled)
        evidence.offers(further = true, back = true)
        assertEquals(Edge.EDGE_UNSPECIFIED, evidence.snapshot(settled).edge)
        evidence.offers(further = false, back = true)
        assertEquals(Edge.EDGE_REACHED, evidence.snapshot(settled).edge)
    }

    @Test
    fun `all four directional edges use offsets not item ordering`() {
        for (direction in listOf(Direction.DIR_DOWN, Direction.DIR_RIGHT)) {
            val evidence = ScrollEvidence(direction)
            evidence.observe(100, 100, 0)
            assertEquals(Edge.EDGE_REACHED, evidence.snapshot().edge)
        }
        for (direction in listOf(Direction.DIR_UP, Direction.DIR_LEFT)) {
            val evidence = ScrollEvidence(direction)
            evidence.observe(0, 100, 0)
            assertEquals(Edge.EDGE_REACHED, evidence.snapshot().edge)
        }
    }
}
