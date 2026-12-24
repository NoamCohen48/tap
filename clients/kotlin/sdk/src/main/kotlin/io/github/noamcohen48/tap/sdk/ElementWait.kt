package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.ErrorCode as ErrorCodeProto
import io.github.noamcohen48.tap.api.v1.Node
import io.github.noamcohen48.tap.api.v1.NodeFlag
import io.github.noamcohen48.tap.api.v1.TextProperty
import io.github.noamcohen48.tap.api.v1.WaitCount
import io.github.noamcohen48.tap.api.v1.WaitGone
import io.github.noamcohen48.tap.api.v1.WaitReachable
import io.github.noamcohen48.tap.api.v1.WaitStable
import io.github.noamcohen48.tap.api.v1.WaitState
import io.github.noamcohen48.tap.api.v1.WaitVisible
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Wait builder returned by [App.await] / [Screen.await] / [Element.await]. Waits poll on the device in a single RPC.
 *
 * All terminal methods are `suspend` and require an owning scope (`tapScope`/`tapTest`).
 */
class ElementWait internal constructor(
    private val device: Device,
    private val selector: Selector,
    private val timeout: Duration,
    private val stableMs: Long = 0,
) {
    /** Require successful polls spanning [duration] within the wait timeout. */
    fun stableFor(duration: Duration): ElementWait {
        require(duration >= 1.milliseconds && duration <= minOf(timeout, 120.seconds)) {
            "stability duration must be at least 1 ms and fit within the wait timeout"
        }
        val wholeMs = duration.inWholeMilliseconds
        val stableMs = if (duration == wholeMs.milliseconds) wholeMs else wholeMs + 1
        require(stableMs <= timeout.inWholeMilliseconds) {
            "stability duration exceeds the wait timeout at millisecond precision"
        }
        return ElementWait(device, selector, timeout, stableMs)
    }

    /**
     * Waits until at least one match exists; returns the lazy element. A timeout's
     * [WaitTimeoutException.reason] is [WaitReason.NO_MATCH].
     */
    suspend fun visible(): Element {
        deviceWait("wait_visible", "${selector.render()} to be visible") {
            waitVisible =
                WaitVisible.newBuilder().setSelector(selector.proto).build()
        }
        return Element(device, selector)
    }

    /**
     * Waits until exactly one match exists — what a mutation such as `tap()` needs — and returns
     * the lazy element. A timeout's [WaitTimeoutException.reason] is [WaitReason.NO_MATCH] or
     * [WaitReason.AMBIGUOUS] with [WaitTimeoutException.matchCount] from the last poll.
     */
    suspend fun one(): Element {
        deviceWait("wait_visible", "${selector.render()} to match exactly one node") {
            waitVisible =
                WaitVisible
                    .newBuilder()
                    .setSelector(selector.proto)
                    .setExactlyOne(true)
                    .build()
        }
        return Element(device, selector)
    }

    /**
     * Waits until a tap would land on the one matching node, and returns the lazy element: exactly
     * one match, with nothing covering its centre ([Element.isReachable]). [visible] also passes
     * for a node behind a sheet or a popup, so this is the wait that says which screen the user is
     * on. Name a node of the screen's own, such as its title: a container's centre may be inside
     * the very overlay it contains. A timeout's [WaitTimeoutException.reason] is
     * [WaitReason.OBSCURED] ([WaitTimeoutException.lastObservation] names what covers it),
     * [WaitReason.NO_MATCH] or [WaitReason.AMBIGUOUS].
     */
    suspend fun reachable(): Element {
        deviceWait("wait_reachable", "${selector.render()} to be reachable") {
            waitReachable = WaitReachable.newBuilder().setSelector(selector.proto).build()
        }
        return Element(device, selector)
    }

    /** Waits until no match exists. A timeout's reason is [WaitReason.STILL_PRESENT], with the count. */
    suspend fun gone() {
        deviceWait("wait_gone", "${selector.render()} to be gone") { waitGone = WaitGone.newBuilder().setSelector(selector.proto).build() }
    }

    /**
     * Waits until the one node the selector picks satisfies [condition], then returns it.
     *
     * The selector says *which* node: exactly one match, or its `first()` / `at(n)`. The condition
     * says what that node must become, written with the selector builders
     * (`enabled() and text("Pay")`, `checked(false)`, `text("Total", MatchMode.STARTS_WITH)`,
     * `hasChild(text("Done"))`), and is checked on that node alone, every poll, all parts at the
     * same moment. Polled on the device in one RPC. With several matches and no pick the wait
     * fails at once with `AMBIGUOUS`. A timeout's [WaitTimeoutException.reason] is
     * [WaitReason.STATE_NOT_REACHED] ([WaitTimeoutException.lastState] is the node at the end and
     * [WaitTimeoutException.conditionParts] says which part failed) or [WaitReason.NO_MATCH].
     *
     * @throws IllegalArgumentException when [condition] has its own `first()` / `at(n)`.
     */
    suspend fun until(condition: Selector): Element {
        require(!condition.hasPick) {
            "until: the condition ${condition.render()} has a match choice (first()/at()); " +
                "a condition is checked on the one node the selector picks, so put the pick on the selector"
        }
        return state(condition.proto.node)
    }

    /** `until(enabled())`: wait until the one matching node is enabled. */
    suspend fun enabled(): Element = state(flag(NodeFlag.FLAG_ENABLED, true))

    /** `until(enabled(false))`. */
    suspend fun disabled(): Element = state(flag(NodeFlag.FLAG_ENABLED, false))

    /** `until(checked())`; a node that is not checkable never is. */
    suspend fun checked(): Element = state(flag(NodeFlag.FLAG_CHECKED, true))

    /** `until(checked(false))`. */
    suspend fun unchecked(): Element = state(flag(NodeFlag.FLAG_CHECKED, false))

    /** `until(focused())`: wait until the one matching node has input focus. */
    suspend fun focused(): Element = state(flag(NodeFlag.FLAG_FOCUSED, true))

    /** `until(text(expected))`: the raw accessibility text equals [expected]. */
    suspend fun textEquals(expected: String): Element = state(match(TextProperty.PROPERTY_TEXT, expected, MatchMode.EXACT))

    /** `until(text(part, MatchMode.CONTAINS))`: the raw accessibility text contains [part] (non-empty). */
    suspend fun textContains(part: String): Element = state(match(TextProperty.PROPERTY_TEXT, part, MatchMode.CONTAINS))

    /** Waits until exactly [expected] matches are visible. */
    suspend fun count(expected: Int): Element {
        require(expected in 0..1000) { "expected count must be in 0..1000" }
        val description = "${selector.render()} count == $expected"
        val element = Element(device, selector)
        try {
            deviceWait("wait_count", description) {
                waitCount = WaitCount.newBuilder().setSelector(selector.proto).setExpected(expected).build()
            }
        } catch (error: ServerException) {
            // Older daemons reject the unknown oneof before the command reaches a device.
            if (stableMs != 0L || error.reason != FailureReason.INVALID_ARGUMENT || error.details != "No command op is set") throw error
            legacyCount(element, description, expected)
        } catch (error: CommandException) {
            if (stableMs != 0L || error.code != ErrorCode.UNSUPPORTED) throw error
            legacyCount(element, description, expected)
        }
        return element
    }

    private suspend fun legacyCount(element: Element, description: String, expected: Int) {
        var last: Int? = null
        device.awaitUntil(description, timeout, observe = { "count=$last" }) {
            last = element.count()
            last == expected
        }
    }

    private suspend fun deviceWait(
        operation: String,
        description: String,
        // A state wait's condition, for its timeout report.
        condition: Node? = null,
        build: Command.Builder.() -> Unit,
    ) {
        val result = device.execute(timeout) {
            build.invoke(this)
            if (stableMs > 0) {
                val stable = WaitStable.newBuilder().setStableForMs(stableMs)
                when (opCase) {
                    Command.OpCase.WAIT_VISIBLE -> stable.visible = waitVisible
                    Command.OpCase.WAIT_GONE -> stable.gone = waitGone
                    Command.OpCase.WAIT_COUNT -> stable.count = waitCount
                    Command.OpCase.WAIT_STATE -> stable.state = waitState
                    Command.OpCase.WAIT_REACHABLE -> stable.reachable = waitReachable
                    else -> error("Expected an element wait")
                }
                waitStable = stable.build()
            }
        }
        val waitDescription = if (stableMs > 0) "$description for $stableMs ms" else description
        if (!result.hasError()) return
        if (result.error.code == ErrorCodeProto.ERR_WAIT_TIMEOUT) {
            throw WaitTimeoutException.of(result, waitDescription, device.serial, condition = condition, selectors = listOf(selector.proto))
        }
        throw CommandException.of(result, if (stableMs > 0) "wait_stable" else operation, device.serial, selector.render(), listOf(selector.proto))
    }

    private suspend fun state(condition: Node): Element {
        deviceWait("wait_state", "${selector.render()} to satisfy ${describe(condition)}", condition) {
            waitState = WaitState.newBuilder().setSelector(selector.proto).setCondition(condition).build()
        }
        return Element(device, selector)
    }
}
