package io.github.noamcohen48.tap.driver

import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.driver.engine.CommandContext
import io.github.noamcohen48.tap.protocol.CommandFailure

/** What a wait may still spend: the parts of [CommandContext] it needs, so its rules are tested without a device. */
interface WaitBudget {
    fun nowMs(): Long

    fun remainingMs(): Long

    fun sleep(ms: Long)

    fun checkCancelled()
}

fun CommandContext.waitBudget(): WaitBudget {
    val context = this
    return object : WaitBudget {
        override fun nowMs() = context.nowMs()

        override fun remainingMs() = context.remainingMs()

        override fun sleep(ms: Long) = context.sleep(ms)

        override fun checkCancelled() = context.checkCancelled()
    }
}

/** What [ConditionWait] asks of the screen; [ScreenSettling] on a device. */
interface Settling {
    /** False where the screen's rest cannot be told: every look then waits for idle. */
    val available: Boolean

    /** The screen was at rest a moment ago and nothing happened to it since. */
    val isSettled: Boolean

    /** Another window took the place of the full-screen one that the last input went to. */
    val isNewScreen: Boolean

    fun settle(budget: WaitBudget)

    fun <T> withoutIdleWait(block: () -> T): T

    /**
     * Drops the nodes read by [withoutIdleWait] while the screen was not known to be at rest. A
     * panel that slides inside its window sends no event, so they would stay cached with the places
     * they had half way, and the commands after the wait would aim by them.
     */
    fun forgetUnsettled()
}

/** For a screen whose rest nothing tells: every look of a wait then waits for idle. */
object NoSettling : Settling {
    override val available get() = false
    override val isSettled get() = false
    override val isNewScreen get() = false

    override fun settle(budget: WaitBudget) = Unit

    override fun <T> withoutIdleWait(block: () -> T): T = block()

    override fun forgetUnsettled() = Unit
}

/**
 * The polls of one condition wait. A look that waits for idle costs 500 ms at best and up to a
 * second on a busy screen, so the looks do not, and the wait ends when the condition holds on a
 * screen that has come to rest.
 *
 * That needs a reason to believe the screen is the right one. A condition that was false and came
 * true is one, and so is another window in front than the one the last input went to. A condition
 * that holds at the first look is not: right after an input it may still be the screen before it (a
 * title both screens have). The idle wait gives the app its time to react then, unless the screen
 * was at rest a moment ago and no input came since. Several matches where one is wanted are judged
 * the same way, since a transition shows two screens at once.
 */
class ConditionWait(
    private val settling: Settling,
) {
    /** Polls [condition] until it holds (true) or the deadline passes (false). */
    fun until(
        budget: WaitBudget,
        condition: () -> Boolean,
    ): Boolean {
        try {
            return poll(budget, condition)
        } finally {
            settling.forgetUnsettled()
        }
    }

    private fun poll(
        budget: WaitBudget,
        condition: () -> Boolean,
    ): Boolean {
        var cameTrue = false
        do {
            budget.checkCancelled()
            when (if (settling.available) look(condition) else null) {
                true ->
                    if (cameTrue || settling.isSettled || settling.isNewScreen) {
                        settling.settle(budget)
                        // Without time for another look the one before it counts.
                        if (budget.remainingMs() <= 0 || look(condition) == true) return true
                    } else if (atRest(condition)) {
                        return true
                    }
                false -> Unit
                null -> if (atRest(condition)) return true
            }
            cameTrue = true
            if (budget.remainingMs() <= 0) break
            budget.sleep(POLL_MS)
        } while (budget.remainingMs() > 0)
        return false
    }

    /** The condition after UiAutomator's idle wait, from nodes read after it. */
    private fun atRest(condition: () -> Boolean): Boolean {
        settling.forgetUnsettled()
        return condition()
    }

    /** The condition right now; null when only a screen at rest can tell. */
    private fun look(condition: () -> Boolean): Boolean? =
        try {
            settling.withoutIdleWait(condition)
        } catch (failure: CommandFailure) {
            if (failure.code != ErrorCode.ERR_AMBIGUOUS) throw failure
            null
        }

    private companion object {
        const val POLL_MS = 50L
    }
}
