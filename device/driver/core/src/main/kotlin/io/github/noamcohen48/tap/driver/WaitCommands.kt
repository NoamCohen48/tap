package io.github.noamcohen48.tap.driver

import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import io.github.noamcohen48.tap.api.v1.ElementSnapshot
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.Node
import io.github.noamcohen48.tap.api.v1.WaitAppVisible
import io.github.noamcohen48.tap.api.v1.WaitState
import io.github.noamcohen48.tap.driver.engine.CommandContext
import io.github.noamcohen48.tap.protocol.CommandFailure
import io.github.noamcohen48.tap.protocol.ErrorDetail

/** Condition waits that poll the device until the deadline (`wait_visible`, `wait_gone`, `wait_state`, `wait_reachable`, `wait_app_visible`). */
internal class WaitCommands(
    private val device: UiDevice,
    private val objects: UiObjectAccess,
    settling: Settling,
) {
    private val conditions = ConditionWait(settling)

    /**
     * Polls until [target] matches: one or more nodes, or exactly one with [exactlyOne]. A
     * timeout says why from the last poll that was not stale; see [visibleTimeoutDetail].
     */
    fun waitVisible(
        context: CommandContext,
        target: CompiledSelector,
        exactlyOne: Boolean,
        stableForMs: Long = 0,
    ) {
        var lastCount: Int? = null
        val satisfied =
            pollUntil(context, stableForMs) {
                if (exactlyOne) {
                    objects.count(target)?.also { lastCount = it } == 1
                } else {
                    objects.presence(target)?.also { lastCount = if (it) 1 else 0 } == true
                }
            }
        if (satisfied) return
        val count = lastCount ?: throw CommandFailure(ErrorCode.ERR_WAIT_TIMEOUT)
        throw CommandFailure(
            ErrorCode.ERR_WAIT_TIMEOUT,
            detail = visibleTimeoutDetail(count),
            matchCount = count,
        )
    }

    /**
     * Polls presence until [target] is gone. A stale read (the tree changed under the search)
     * does not count as gone, so a re-render never passes. A timeout is `STILL_PRESENT` with
     * the number of matches, counted once after the deadline.
     */
    fun waitGone(
        context: CommandContext,
        target: CompiledSelector,
        stableForMs: Long = 0,
    ) {
        if (pollUntil(context, stableForMs) { objects.presence(target) == false }) return
        val count = objects.count(target)?.takeIf { it > 0 }
        throw CommandFailure(ErrorCode.ERR_WAIT_TIMEOUT, detail = ErrorDetail.STILL_PRESENT, matchCount = count)
    }

    fun waitCount(context: CommandContext, target: CompiledSelector, expected: Int, stableForMs: Long = 0) {
        var lastCount: Int? = null
        if (pollUntil(context, stableForMs) { objects.count(target, limit = 1001)?.also { lastCount = it } == expected }) return
        throw CommandFailure(ErrorCode.ERR_WAIT_TIMEOUT, detail = "COUNT_NOT_REACHED", matchCount = lastCount)
    }

    /**
     * Polls until the one node [target] resolves to (its pick applied first) satisfies
     * [command]'s condition, evaluated on that node alone with the traversal predicate; the rules
     * (stale and missing keep polling, `AMBIGUOUS` at once, one final read) are [StateWait]'s.
     */
    fun waitState(
        context: CommandContext,
        target: CompiledSelector,
        command: WaitState,
        snapshot: (UiObject2) -> ElementSnapshot,
        stableForMs: Long = 0,
    ) {
        val condition = NodePredicate(command.condition)
        val operands =
            when (command.condition.kindCase) {
                Node.KindCase.ALL_OF -> command.condition.allOf.nodesList
                Node.KindCase.ANY_OF -> command.condition.anyOf.nodesList
                else -> listOf(command.condition)
            }.map(::NodePredicate)
        val wait =
            StateWait(
                resolve = { objects.resolve(target).let { it.element to it.errorCode } },
                holds = condition::matches,
                parts = { element -> operands.map { it.matches(element) } },
                snapshot = snapshot,
                recycle = UiObject2::recycle,
            )
        if (pollUntil(context, stableForMs) { wait.poll() }) return
        wait.timedOut()
    }

    /**
     * Polls [probe] until a tap would land on the node [target] resolves to. A covered or missing
     * node, several matches (a transition can show two screens at once) and stale reads keep
     * polling; a timeout reports the last read that was not stale.
     */
    fun waitReachable(
        context: CommandContext,
        target: CompiledSelector,
        probe: ReachabilityProbe<UiObject2>,
        stableForMs: Long = 0,
    ) {
        var last: Reach? = null
        if (pollUntil(context, stableForMs) { probe.read()?.also { last = it } == Reach.Reachable }) return
        throw reachableTimeout(last) { objects.count(target) }
    }

    /** Waits until the named package owns a focused window; a timeout is `APP_NOT_VISIBLE`. */
    fun waitAppVisible(
        context: CommandContext,
        command: WaitAppVisible,
    ) {
        if (pollStable(context, 0) { device.findWindow(By.Window.pkg(command.packageName).focused(true)) != null }) return
        throw CommandFailure(ErrorCode.ERR_WAIT_TIMEOUT, detail = ErrorDetail.APP_NOT_VISIBLE)
    }

    private fun pollUntil(
        context: CommandContext,
        stableForMs: Long,
        condition: () -> Boolean,
    ): Boolean = if (stableForMs == 0L) conditions.until(context.waitBudget(), condition) else pollStable(context, stableForMs, condition)

    /**
     * Polls [condition] every [POLL_MS], each look after UiAutomator's idle wait, until it held for
     * [stableForMs] (true) or the deadline passes (false).
     */
    private inline fun pollStable(
        context: CommandContext,
        stableForMs: Long,
        condition: () -> Boolean,
    ): Boolean {
        var firstMatchRemaining: Long? = null
        do {
            context.checkCancelled()
            val matches = condition()
            val remaining = context.remainingMs()
            if (matches) {
                if (stableForMs == 0L) return true
                val first = firstMatchRemaining ?: remaining.also { firstMatchRemaining = it }
                if (remaining >= 0 && first - remaining >= stableForMs) return true
            } else {
                firstMatchRemaining = null
            }
            if (remaining <= 0) break
            val untilEligible = firstMatchRemaining?.let { stableForMs - (it - remaining) }
            context.sleep(minOf(POLL_MS, untilEligible ?: POLL_MS))
        } while (!context.isExpired())
        if (firstMatchRemaining != null) throw CommandFailure(ErrorCode.ERR_WAIT_TIMEOUT, detail = STABILITY_NOT_REACHED)
        return false
    }

    private companion object {
        const val POLL_MS = 50L
    }
}

/**
 * Why a visible wait timed out, from the matches it last [count]ed: none, too many, or the right
 * one that did not stay for the asked time before the tree changed under the search.
 */
internal fun visibleTimeoutDetail(count: Int): String =
    when (count) {
        0 -> ErrorDetail.NO_MATCH
        1 -> STABILITY_NOT_REACHED
        else -> ErrorDetail.AMBIGUOUS
    }

/** Why a reachable wait timed out, from the [last] read that was not stale; [count] is asked only for several matches. */
internal fun reachableTimeout(
    last: Reach?,
    count: () -> Int?,
): CommandFailure =
    when (last) {
        is Reach.Covered -> CommandFailure(ErrorCode.ERR_WAIT_TIMEOUT, detail = ErrorDetail.OBSCURED, message = last.cover)
        Reach.Missing -> CommandFailure(ErrorCode.ERR_WAIT_TIMEOUT, detail = ErrorDetail.NO_MATCH)
        Reach.Ambiguous -> CommandFailure(ErrorCode.ERR_WAIT_TIMEOUT, detail = ErrorDetail.AMBIGUOUS, matchCount = count()?.takeIf { it > 1 })
        Reach.Reachable, null -> CommandFailure(ErrorCode.ERR_WAIT_TIMEOUT)
    }

private const val STABILITY_NOT_REACHED = "STABILITY_NOT_REACHED"
