package io.github.noamcohen48.tap.driver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StandstillTest {
    private val budget = FakeBudget(10_000)

    /** Animations run in [animations]; the platform call returns when the current one ends, or gives up after its limit. */
    private fun await(
        vararg animations: LongRange,
        places: (atMs: Long) -> Long?,
    ) = Standstill(
        budget,
        animationsOver = { max ->
            val end = animations.firstOrNull { budget.nowMs() in it }?.last?.plus(1)
            val left = (end ?: budget.nowMs()) - budget.nowMs()
            budget.sleep(minOf(left, max))
            left <= max
        },
        places = { places(budget.nowMs()) },
    ).await()

    @Test
    fun aStillScreenTakesOneStandstill() {
        assertTrue(await { 1 })
        assertEquals(160, budget.nowMs())
    }

    @Test
    fun placesThatDoNotChangeDuringAWindowAnimationDoNotCount() {
        // Traced: the reported window stays at one stale place while it slides, and jumps after the end.
        assertTrue(await(0L..299L) { at -> if (at < 380) 53 else 0 })
        assertTrue(budget.nowMs() >= 380 + Standstill.STILL_MS)
    }

    @Test
    fun controlsThatSlideInsideAWindowAreWaitedFor() {
        // A Compose drawer: no window animation, and no event either.
        assertTrue(await { at -> minOf(at, 320) })
        assertTrue(budget.nowMs() >= 320 + Standstill.STILL_MS)
    }

    @Test
    fun anAnimationThatBeginsDuringTheStandstillIsWaitedFor() {
        assertTrue(await(100L..499L) { 1 })
        assertTrue(budget.nowMs() >= 500 + Standstill.STILL_MS)
    }

    @Test
    fun aScreenThatAlwaysMovesOrCannotBeReadIsGivenUp() {
        assertFalse(await { it })
        assertTrue(budget.nowMs() in Standstill.LIMIT_MS..Standstill.LIMIT_MS + 100)
        assertFalse(await { null })
    }

    @Test
    fun anAnimationThatNeverEndsIsGivenUp() {
        assertFalse(await(0L..100_000L) { 1 })
        assertEquals(Standstill.ANIMATION_LIMIT_MS, budget.nowMs())
    }

    @Test
    fun aLongAnimationStillLeavesTimeForAStandstill() {
        assertTrue(await(0L..1_499L) { 1 })
        assertTrue(budget.nowMs() >= 1_500 + Standstill.STILL_MS)
    }
}
