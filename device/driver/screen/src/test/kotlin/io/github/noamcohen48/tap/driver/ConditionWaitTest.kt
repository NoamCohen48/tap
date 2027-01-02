package io.github.noamcohen48.tap.driver

import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.protocol.CommandFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ConditionWaitTest {
    private val budget = FakeBudget(3_000)

    /** A screen whose idle wait takes 500 ms and whose settling takes [settleMs]. */
    private inner class Screen(
        override val available: Boolean = true,
        override var isSettled: Boolean = false,
        override var isNewScreen: Boolean = false,
        val settleMs: Long = 200,
    ) : Settling {
        var idles = 0
        var settles = 0
        private var quick = false

        /** Nodes read while the screen may still have moved are cached. */
        var stale = false

        override fun settle(budget: WaitBudget) {
            settles++
            budget.sleep(settleMs)
            stale = false
            isSettled = true
        }

        override fun <T> withoutIdleWait(block: () -> T): T {
            quick = true
            return try {
                block()
            } finally {
                quick = false
                if (!isSettled) stale = true
            }
        }

        override fun forgetUnsettled() {
            stale = false
        }

        fun until(holds: (atMs: Long, idle: Boolean) -> Boolean) =
            ConditionWait(this).until(budget) {
                if (!quick) {
                    assertFalse("an idle look used nodes from before it", stale)
                    idles++
                    budget.sleep(500)
                }
                holds(budget.nowMs(), !quick)
            }
    }

    @Test
    fun aConditionThatCameTrueEndsTheWaitOnceTheScreenSettled() {
        val screen = Screen()
        assertTrue(screen.until { at, _ -> at >= 100 })
        assertEquals(300, budget.nowMs())
        assertEquals(0, screen.idles)
    }

    @Test
    fun aConditionThatHeldAtOnceMayBeTheScreenBeforeTheInput() {
        val screen = Screen()
        // Both screens have the title; only the idle wait outlasts the old one.
        assertTrue(screen.until { _, _ -> true })
        assertEquals(1, screen.idles)
        assertEquals(500, budget.nowMs())
    }

    @Test
    fun aConditionThatOnlyTheOldScreenMetIsWaitedForAgain() {
        val screen = Screen()
        assertTrue(screen.until { at, _ -> at < 400 || at >= 1_000 })
        assertTrue(budget.nowMs() >= 1_200)
        assertEquals(1, screen.settles)
    }

    @Test
    fun aSettledScreenOrAnotherWindowNeedsNoIdleWait() {
        for (screen in listOf(Screen(isSettled = true), Screen(isNewScreen = true))) {
            assertTrue(screen.until { _, _ -> true })
            assertEquals(0, screen.idles)
            assertEquals(1, screen.settles)
        }
    }

    @Test
    fun aConditionThatIsGoneOnceTheScreenSettledDoesNotCount() {
        val screen = Screen()
        // True only while two screens show at once, then for good.
        assertTrue(screen.until { at, _ -> at in 100..200 || at >= 600 })
        assertTrue(budget.nowMs() >= 800)
        assertEquals(2, screen.settles)
    }

    @Test
    fun aConditionThatHoldsWhenTimeRunsOutCounts() {
        assertTrue(Screen(settleMs = 5_000).until { at, _ -> at >= 100 })
        assertEquals(3_000, budget.nowMs())
    }

    @Test
    fun noNodeReadBeforeTheScreenCameToRestStaysCached() {
        // Traced: a Compose drawer read half way open kept that place for the next command.
        for (holds in listOf<(Long) -> Boolean>({ true }, { false }, { it >= 100 }, { it >= 2_900 })) {
            val screen = Screen()
            screen.until { at, _ -> holds(at) }
            assertFalse(screen.stale)
        }
    }

    @Test
    fun aConditionThatNeverHoldsTimesOut() {
        val screen = Screen()
        assertFalse(screen.until { _, _ -> false })
        assertEquals(3_000, budget.nowMs())
        assertEquals(0, screen.settles)
    }

    @Test
    fun severalMatchesAreJudgedAfterTheIdleWaitOnly() {
        val passing = Screen()
        assertTrue(passing.until { _, idle -> if (idle) true else throw CommandFailure(ErrorCode.ERR_AMBIGUOUS) })
        assertEquals(1, passing.idles)
        val ambiguous = assertThrows(CommandFailure::class.java) { Screen().until { _, _ -> throw CommandFailure(ErrorCode.ERR_AMBIGUOUS) } }
        assertEquals(ErrorCode.ERR_AMBIGUOUS, ambiguous.code)
    }

    @Test
    fun withoutTheSignalEveryLookWaitsForIdle() {
        val screen = Screen(available = false, isSettled = true)
        assertTrue(screen.until { at, idle -> idle && at >= 1_000 })
        assertEquals(2, screen.idles)
        assertEquals(0, screen.settles)
    }
}

/** A clock that only its own sleeps move. */
internal class FakeBudget(
    private val timeoutMs: Long,
) : WaitBudget {
    private var now = 0L

    override fun nowMs() = now

    override fun remainingMs() = timeoutMs - now

    override fun sleep(ms: Long) {
        now += minOf(ms, remainingMs()).coerceAtLeast(0)
    }

    override fun checkCancelled() = Unit
}
