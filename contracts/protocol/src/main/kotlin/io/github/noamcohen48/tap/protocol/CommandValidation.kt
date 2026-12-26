package io.github.noamcohen48.tap.protocol

import com.google.re2j.Pattern
import com.google.re2j.PatternSyntaxException
import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.Command.OpCase
import io.github.noamcohen48.tap.api.v1.Direction
import io.github.noamcohen48.tap.api.v1.DisplayRotation
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.MatchMode
import io.github.noamcohen48.tap.api.v1.NotificationMatch
import io.github.noamcohen48.tap.api.v1.Node
import io.github.noamcohen48.tap.api.v1.NodeFlag
import io.github.noamcohen48.tap.api.v1.Orientation
import io.github.noamcohen48.tap.api.v1.PressKey
import io.github.noamcohen48.tap.api.v1.LocationAccuracy
import io.github.noamcohen48.tap.api.v1.PerformAccessibilityAction
import io.github.noamcohen48.tap.api.v1.PermissionChoice
import io.github.noamcohen48.tap.api.v1.StandardAction
import io.github.noamcohen48.tap.api.v1.PinchDirection
import io.github.noamcohen48.tap.api.v1.Relation
import io.github.noamcohen48.tap.api.v1.Selector
import io.github.noamcohen48.tap.api.v1.StabilitySignal
import io.github.noamcohen48.tap.api.v1.SystemPanel
import io.github.noamcohen48.tap.api.v1.TextProperty
import io.github.noamcohen48.tap.wire.v1.Request
import io.github.noamcohen48.tap.wire.v1.Request.BodyCase

/** Which internal evaluator a selector compiles to. */
enum class SelectorPlanKind {
    /** Every predicate maps onto one window-scoped `BySelector`. */
    NATIVE,

    /**
     * Needs the driver's accessibility traversal evaluator: any `REGEX` match, any `any_of`, or a
     * conjunction repeating a predicate `BySelector` holds only once (a text property, a flag,
     * the resource, a parent or an ancestor).
     */
    TRAVERSAL,
}

/**
 * A command the driver must not execute. [code] is `INVALID_SELECTOR` for a selector problem
 * (with a stable [detail]) and `INVALID_REQUEST` for any other argument, `UNSUPPORTED` when no
 * operation is set.
 */
class InvalidCommandException(
    val code: ErrorCode,
    val detail: String?,
    message: String,
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause) {
    fun toFailure(): CommandFailure = CommandFailure(code, detail, message)
}

private fun invalidSelector(
    detail: String,
    message: String,
    cause: Throwable? = null,
): Nothing = throw InvalidCommandException(ErrorCode.ERR_INVALID_SELECTOR, detail, message, cause)

private fun invalidRequest(message: String): Nothing = throw InvalidCommandException(ErrorCode.ERR_INVALID_REQUEST, null, message)

/**
 * Structural command validation shared by the daemon (pre-flight, before any device work), host
 * core (before transmitting, so a malformed command never consumes a request ID) and the driver
 * (which trusts nothing on the wire). Never weakens a command: anything not representable is
 * rejected, including enum values this build does not know.
 */
object CommandValidation {
    /** @throws InvalidCommandException when the request body is unset or invalid. */
    fun validate(request: Request) {
        when (request.bodyCase) {
            BodyCase.COMMAND -> {
                validate(request.command)
            }

            BodyCase.SYNC_BOOTSTRAP -> {
                val bootstrap = request.syncBootstrap
                if (bootstrap.observedStartToken.isBlank()) invalidRequest("observed_start_token must not be blank")
                requirePackage(bootstrap.packageName)
                if (bootstrap.authority.isBlank()) invalidRequest("authority must not be blank")
            }

            BodyCase.SYNC_POLL -> {
                val poll = request.syncPoll
                if (poll.observedStartToken.isBlank()) invalidRequest("observed_start_token must not be blank")
                if (poll.expectedProcessStartUuid.isBlank()) invalidRequest("expected_process_start_uuid must not be blank")
                if (poll.expectedSessionIdentity.isBlank()) invalidRequest("expected_session_identity must not be blank")
                requirePackage(poll.packageName)
                if (poll.authority.isBlank()) invalidRequest("authority must not be blank")
            }

            BodyCase.SCREENSHOT -> {
                val screenshot = request.screenshot
                if (screenshot.hasElement()) {
                    if (screenshot.includeSnapshot) invalidRequest("element and include_snapshot are mutually exclusive")
                    validateSelector(screenshot.element)
                }
            }

            BodyCase.CAPTURE_EVIDENCE -> {
                val capture = request.captureEvidence
                if (capture.afterRequestId < 0) invalidRequest("after_request_id must not be negative")
                if (capture.budgetMs !in 1..MAX_EVIDENCE_BUDGET_MS) invalidRequest("budget_ms must be in 1..$MAX_EVIDENCE_BUDGET_MS")
                if (capture.maxImageEdge < 0) invalidRequest("max_image_edge must not be negative")
                if (capture.settleMs !in 0..MAX_EVIDENCE_SETTLE_MS) invalidRequest("settle_ms must be in 0..$MAX_EVIDENCE_SETTLE_MS")
            }

            BodyCase.HEALTH -> {
                Unit
            }

            BodyCase.BODY_NOT_SET, null -> {
                throw InvalidCommandException(ErrorCode.ERR_UNSUPPORTED, null, "No operation is set")
            }
        }
    }

    /** @throws InvalidCommandException when an argument or selector of [command] is invalid. */
    fun validate(command: Command) {
        if (command.hasTimeoutMs() && command.timeoutMs !in 0..MAX_REQUEST_TIMEOUT_MS) {
            invalidRequest("timeout_ms must be in 0..$MAX_REQUEST_TIMEOUT_MS")
        }
        when (command.opCase) {
            OpCase.PRESS_KEY -> {
                val key = command.pressKey
                if (key.keyCode < 0) invalidRequest("key_code must not be negative")
                if (key.holdCase == PressKey.HoldCase.LONG_PRESS && !key.longPress) invalidRequest("long_press must be true when set")
                if (key.holdCase == PressKey.HoldCase.DURATION_MS && key.durationMs !in 1..MAX_TOUCH_SEQUENCE_MS) {
                    invalidRequest("duration_ms must be in 1..$MAX_TOUCH_SEQUENCE_MS")
                }
                if (key.hasCount() && key.count !in 1..MAX_TAP_COUNT) invalidRequest("count must be in 1..$MAX_TAP_COUNT")
                if (key.hasIntervalMs() && key.intervalMs !in 40..1_000) invalidRequest("interval_ms must be in 40..1000")
                // A long press is counted at its worst case, so the cap holds on every device.
                if (keyPressesDurationMs(key, LONG_PRESS_WORST_CASE_MS) > MAX_TOUCH_SEQUENCE_MS) {
                    invalidRequest("The key sequence must not exceed $MAX_TOUCH_SEQUENCE_MS ms (a long press counts $LONG_PRESS_WORST_CASE_MS ms)")
                }
            }

            OpCase.WAIT_APP_VISIBLE -> {
                requirePackage(command.waitAppVisible.packageName)
            }

            OpCase.WAIT_SCREEN_STABLE -> {
                val wait = command.waitScreenStable
                requirePackage(wait.packageName)
                if (wait.hasStableForMs() && wait.stableForMs !in 1..MAX_STABLE_FOR_MS) {
                    invalidRequest("stable_for_ms must be in 1..$MAX_STABLE_FOR_MS")
                }
                if (wait.signal == StabilitySignal.UNRECOGNIZED) invalidRequest("Unknown stability signal")
            }

            OpCase.MULTI_TAP -> {
                val tap = command.multiTap
                if (tap.count !in 1..MAX_TAP_COUNT) invalidRequest("count must be in 1..$MAX_TAP_COUNT")
                val interval = if (tap.hasIntervalMs()) tap.intervalMs else DEFAULT_TAP_INTERVAL_MS
                if (interval !in 40..1_000) invalidRequest("interval_ms must be in 40..1000")
                if (multiTapDurationMs(tap.count, interval) > MAX_TOUCH_SEQUENCE_MS) {
                    invalidRequest("The tap sequence must not exceed $MAX_TOUCH_SEQUENCE_MS ms")
                }
            }

            OpCase.HOLD -> {
                if (command.hold.durationMs !in 1..MAX_TOUCH_SEQUENCE_MS) {
                    invalidRequest("duration_ms must be in 1..$MAX_TOUCH_SEQUENCE_MS")
                }
            }

            OpCase.SET_TEXT -> {
                checkText(command.setText.text)
            }

            OpCase.TYPE_TEXT -> {
                checkText(command.typeText.text)
            }

            OpCase.SWIPE -> {
                requireDirection(command.swipe.direction)
                if (command.swipe.hasDistancePercent()) checkPercent(command.swipe.distancePercent)
            }

            OpCase.SCROLL -> {
                requireDirection(command.scroll.direction)
                if (command.scroll.hasDistancePercent()) checkPercent(command.scroll.distancePercent)
            }

            OpCase.OPEN_SYSTEM_PANEL -> {
                val panel = command.openSystemPanel.panel
                if (panel == SystemPanel.SYSTEM_PANEL_UNSPECIFIED || panel == SystemPanel.UNRECOGNIZED) invalidRequest("A panel is required")
            }

            OpCase.SET_ORIENTATION -> {
                val orientation = command.setOrientation.orientation
                if (orientation == Orientation.ORIENTATION_UNSPECIFIED || orientation == Orientation.UNRECOGNIZED) {
                    invalidRequest("A known orientation is required")
                }
            }

            OpCase.SET_DISPLAY_ROTATION -> {
                val rotation = command.setDisplayRotation.rotation
                if (rotation == DisplayRotation.DISPLAY_ROTATION_UNSPECIFIED || rotation == DisplayRotation.UNRECOGNIZED) {
                    invalidRequest("A known display rotation is required")
                }
            }

            OpCase.PINCH -> {
                val direction = command.pinch.direction
                if (direction == PinchDirection.PINCH_UNSPECIFIED || direction == PinchDirection.UNRECOGNIZED) {
                    invalidRequest("A pinch direction is required")
                }
                if (command.pinch.hasPercent() && command.pinch.percent !in 1..100) invalidRequest("percent must be in 1..100")
            }

            OpCase.FLING -> {
                requireDirection(command.fling.direction)
            }

            OpCase.CHOOSE_PERMISSION -> {
                val choice = command.choosePermission.choice
                if (choice == PermissionChoice.PERMISSION_CHOICE_UNSPECIFIED || choice == PermissionChoice.UNRECOGNIZED) {
                    invalidRequest("A known permission choice is required")
                }
                if (command.choosePermission.accuracy == LocationAccuracy.UNRECOGNIZED) invalidRequest("Unknown location accuracy")
            }

            OpCase.SET_CLIPBOARD -> {
                val text = command.setClipboard.text
                if (text.length > MAX_CLIPBOARD_CHARS) invalidRequest("text must be at most $MAX_CLIPBOARD_CHARS chars")
            }

            OpCase.AWAIT_TOAST -> {
                val toast = command.awaitToast
                if (toast.mode == MatchMode.UNRECOGNIZED) invalidRequest("Unknown match mode")
                if (toast.hasText()) {
                    if (toast.text.length > MAX_SELECTOR_STRING_CHARS) invalidRequest("text must be at most $MAX_SELECTOR_STRING_CHARS chars")
                    if (toast.mode == MatchMode.MATCH_REGEX) {
                        try {
                            Pattern.compile(toast.text)
                        } catch (error: PatternSyntaxException) {
                            invalidRequest("Invalid regex '${toast.text}': ${error.message}")
                        }
                    }
                } else if (toast.mode != MatchMode.MATCH_UNSPECIFIED) {
                    invalidRequest("mode needs text")
                } else if (toast.ignoreCase) {
                    invalidRequest("ignore_case needs text")
                }
                if (toast.hasPackageName()) requirePackage(toast.packageName)
            }

            OpCase.READ_TOAST_HISTORY -> {
                if (command.readToastHistory.afterSequence < 0) invalidRequest("after_sequence must be nonnegative")
                if (command.readToastHistory.streamId.length > 128) invalidRequest("stream_id must be at most 128 chars")
            }

            OpCase.AWAIT_NOTIFICATION -> validateMatch(command.awaitNotification.match)

            OpCase.OPEN_NOTIFICATION -> {
                val open = command.openNotification
                validateMatch(open.match)
                if (open.hasAction()) {
                    if (open.action.isEmpty()) invalidRequest("action must not be empty")
                    if (open.action.length > MAX_SELECTOR_STRING_CHARS) invalidRequest("action must be at most $MAX_SELECTOR_STRING_CHARS chars")
                }
            }

            OpCase.DISMISS_NOTIFICATION -> validateMatch(command.dismissNotification.match)

            OpCase.PERFORM_ACCESSIBILITY_ACTION -> {
                val action = command.performAccessibilityAction
                when (action.actionCase) {
                    PerformAccessibilityAction.ActionCase.STANDARD ->
                        if (action.standard == StandardAction.STANDARD_ACTION_UNSPECIFIED || action.standard == StandardAction.UNRECOGNIZED) {
                            invalidRequest("A known standard action is required")
                        }
                    PerformAccessibilityAction.ActionCase.CUSTOM -> {
                        if (action.custom.isEmpty()) invalidRequest("custom must not be empty")
                        if (action.custom.length > MAX_SELECTOR_STRING_CHARS) invalidRequest("custom must be at most $MAX_SELECTOR_STRING_CHARS chars")
                    }
                    PerformAccessibilityAction.ActionCase.ACTION_NOT_SET, null -> invalidRequest("standard or custom is required")
                }
            }

            OpCase.SET_PROGRESS -> {
                if (!command.setProgress.value.isFinite()) invalidRequest("value must be finite")
            }

            OpCase.SET_LOCATION -> {
                val location = command.setLocation
                if (!(location.latitude in -90.0..90.0)) invalidRequest("latitude must be -90 to 90")
                if (!(location.longitude in -180.0..180.0)) invalidRequest("longitude must be -180 to 180")
                if (location.hasAccuracyM() && !(location.accuracyM.isFinite() && location.accuracyM > 0f)) {
                    invalidRequest("accuracy_m must be a positive number of meters")
                }
                if (location.hasAltitudeM() && !location.altitudeM.isFinite()) invalidRequest("altitude_m must be finite")
            }

            OpCase.SNAPSHOTS -> {
                if (command.snapshots.selector.pickCase == Selector.PickCase.FIRST ||
                    command.snapshots.selector.pickCase == Selector.PickCase.AT
                ) {
                    invalidRequest("snapshots does not accept first/at; use snapshot for a single match")
                }
            }

            OpCase.WAIT_STABLE -> {
                val wait = command.waitStable
                if (wait.stableForMs !in 1..MAX_REQUEST_TIMEOUT_MS ||
                    (command.hasTimeoutMs() && wait.stableForMs > command.timeoutMs)
                ) invalidRequest("wait_stable duration must be positive and fit within the timeout")
                val predicate = Command.newBuilder()
                when (wait.predicateCase) {
                    io.github.noamcohen48.tap.api.v1.WaitStable.PredicateCase.VISIBLE -> predicate.waitVisible = wait.visible
                    io.github.noamcohen48.tap.api.v1.WaitStable.PredicateCase.GONE -> predicate.waitGone = wait.gone
                    io.github.noamcohen48.tap.api.v1.WaitStable.PredicateCase.COUNT -> predicate.waitCount = wait.count
                    io.github.noamcohen48.tap.api.v1.WaitStable.PredicateCase.STATE -> predicate.waitState = wait.state
                    io.github.noamcohen48.tap.api.v1.WaitStable.PredicateCase.REACHABLE -> predicate.waitReachable = wait.reachable
                    else -> invalidRequest("wait_stable needs a predicate")
                }
                validate(predicate.build())
            }

            OpCase.WAIT_VISIBLE -> {
                val wait = command.waitVisible
                if (wait.exactlyOne && wait.selector.pickCase in listOf(Selector.PickCase.FIRST, Selector.PickCase.AT)) {
                    invalidRequest("wait_visible exactly_one does not accept first/at: the pick already names one match; wait without exactly_one")
                }
            }

            OpCase.WAIT_COUNT -> {
                if (command.waitCount.expected !in 0..1000) invalidRequest("wait_count expected must be in 0..1000")
            }

            OpCase.WAIT_STATE -> {
                val wait = command.waitState
                if (!wait.hasCondition()) invalidSelector(ErrorDetail.EMPTY_NODE, "wait_state needs a condition")
                // The condition is a selector predicate: the same checks, and one size limit for both.
                val nodes = visit(wait.condition, depth = 1).nodeCount + (if (wait.selector.hasNode()) visit(wait.selector.node, depth = 1).nodeCount else 0)
                if (nodes > MAX_SELECTOR_NODES) invalidSelector(ErrorDetail.SELECTOR_TOO_LARGE, "Selector and condition exceed $MAX_SELECTOR_NODES nodes")
            }

            OpCase.OP_NOT_SET, null -> {
                throw InvalidCommandException(ErrorCode.ERR_UNSUPPORTED, null, "No command op is set")
            }

            OpCase.DEVICE_INFO, OpCase.DUMP_HIERARCHY, OpCase.EXISTS, OpCase.COUNT, OpCase.SNAPSHOT,
            OpCase.REACHABLE, OpCase.WAIT_REACHABLE, OpCase.WAIT_GONE, OpCase.TAP, OpCase.LONG_TAP, OpCase.TAP_OUTSIDE_PANEL, OpCase.CLEAR_TEXT,
            OpCase.UNFREEZE_ROTATION, OpCase.DISMISS_KEYGUARD, OpCase.DOUBLE_TAP, OpCase.DRAG,
            OpCase.WAIT_PERMISSION_PROMPT, OpCase.HIDE_KEYBOARD, OpCase.PERFORM_IME_ACTION, OpCase.GET_CLIPBOARD,
            OpCase.LIST_NOTIFICATIONS,
            -> {
                Unit
            }
        }
        command.targetSelector?.let { checkPresent(command, it) }
        if (command.opCase == OpCase.DRAG) checkPresent(command, command.drag.target)
        command.selectors.forEach { validateSelector(it) }
    }

    /**
     * Validates [selector] and returns the device evaluator needed to preserve its semantics.
     *
     * @throws InvalidCommandException when the selector is structurally invalid.
     */
    fun validateSelector(selector: Selector): SelectorPlanKind {
        if (!selector.hasNode()) invalidSelector(ErrorDetail.EMPTY_NODE, "Selector has no node")
        // The evaluators look for index + 1 matches.
        if (selector.pickCase == Selector.PickCase.AT && selector.at.index !in 0 until Int.MAX_VALUE) {
            invalidRequest("at.index must be in 0..${Int.MAX_VALUE - 1}")
        }
        val result = visit(selector.node, depth = 1)
        return if (result.needsTraversal) SelectorPlanKind.TRAVERSAL else SelectorPlanKind.NATIVE
    }

    /**
     * Compiles a `REGEX` match for full-string matching with RE2 semantics, [ignoreCase] or not.
     *
     * @throws InvalidCommandException when [source] is not valid RE2 syntax.
     */
    fun compileRegex(
        source: String,
        ignoreCase: Boolean = false,
    ): Pattern =
        try {
            Pattern.compile(source, if (ignoreCase) Pattern.CASE_INSENSITIVE else 0)
        } catch (error: PatternSyntaxException) {
            invalidSelector(ErrorDetail.INVALID_REGEX, "Invalid regex '$source': ${error.message}", error)
        }

    private fun checkPresent(
        command: Command,
        selector: Selector,
    ) {
        if (selector == Selector.getDefaultInstance()) invalidSelector(ErrorDetail.EMPTY_NODE, "${command.op} needs a selector")
    }

    private fun visit(
        node: Node,
        depth: Int,
    ): ValidationResult {
        if (depth > MAX_SELECTOR_DEPTH) invalidSelector(ErrorDetail.SELECTOR_TOO_DEEP, "Selector nesting exceeds $MAX_SELECTOR_DEPTH")

        val needsTraversal =
            when (node.kindCase) {
                Node.KindCase.MATCH -> {
                    val match = node.match
                    if (match.property == TextProperty.PROPERTY_UNSPECIFIED || match.property == TextProperty.UNRECOGNIZED) {
                        invalidSelector(ErrorDetail.UNSPECIFIED_VALUE, "match needs a known property")
                    }
                    if (match.mode == MatchMode.UNRECOGNIZED) invalidSelector(ErrorDetail.UNSPECIFIED_VALUE, "Unknown match mode")
                    val name = match.property.name.removePrefix("PROPERTY_")
                    checkLength(name, match.value)
                    // `CONTAINS ""` (and every other non-exact empty pattern) matches every node,
                    // so with `first` a mutation would hit an arbitrary one. Only EXACT "" is
                    // meaningful: it matches an empty value.
                    if (match.value.isEmpty() && match.mode.isNonExact) {
                        invalidSelector(ErrorDetail.EMPTY_VALUE, "$name ${match.mode.name.removePrefix("MATCH_")} needs a non-empty value")
                    }
                    if (match.ignoreCase && match.property !in CASE_FOLDED_PROPERTIES) {
                        invalidRequest("ignore_case applies to text, content description and hint, not $name")
                    }
                    if (match.mode == MatchMode.MATCH_REGEX) compileRegex(match.value)
                    match.mode == MatchMode.MATCH_REGEX
                }

                Node.KindCase.FLAG -> {
                    if (node.flag.property == NodeFlag.FLAG_UNSPECIFIED || node.flag.property == NodeFlag.UNRECOGNIZED) {
                        invalidSelector(ErrorDetail.UNSPECIFIED_VALUE, "flag needs a known property")
                    }
                    // BySelector has no `editable`: the driver walks the tree for it.
                    node.flag.property == NodeFlag.FLAG_EDITABLE
                }

                Node.KindCase.RESOURCE -> {
                    val resource = node.resource
                    checkLength("resource.name", resource.name)
                    if (resource.name.isEmpty()) invalidSelector(ErrorDetail.EMPTY_VALUE, "resource.name must not be empty")
                    if (":id/" in resource.name) {
                        invalidSelector(ErrorDetail.QUALIFIED_RESOURCE_NAME, "resource.name must not contain ':id/'; set resource.package_name")
                    }
                    if (resource.hasPackageName()) {
                        checkLength("resource.package_name", resource.packageName)
                        if (resource.packageName.isEmpty()) {
                            invalidSelector(ErrorDetail.EMPTY_VALUE, "resource.package_name must not be empty")
                        }
                    }
                    false
                }

                Node.KindCase.RELATED -> {
                    val relation = node.related.relation
                    if (relation == Relation.RELATION_UNSPECIFIED || relation == Relation.UNRECOGNIZED) {
                        invalidSelector(ErrorDetail.UNSPECIFIED_VALUE, "related needs a known relation")
                    }
                    if (!node.related.hasNode()) invalidSelector(ErrorDetail.EMPTY_NODE, "related needs a node")
                    false
                }

                Node.KindCase.ALL_OF -> {
                    if (node.allOf.nodesCount < 2) invalidSelector(ErrorDetail.EMPTY_NODE, "all_of needs at least two nodes")
                    repeatsSingleValuedPredicate(node.conjunction)
                }

                Node.KindCase.ANY_OF -> {
                    if (node.anyOf.nodesCount < 2) invalidSelector(ErrorDetail.EMPTY_NODE, "any_of needs at least two nodes")
                    true
                }

                Node.KindCase.KIND_NOT_SET, null -> {
                    invalidSelector(ErrorDetail.EMPTY_NODE, "Selector node has no kind")
                }
            }

        return node.children.fold(ValidationResult(needsTraversal, nodeCount = 1)) { result, child ->
            val childResult = visit(child, depth + 1)
            val nodeCount = result.nodeCount + childResult.nodeCount
            if (nodeCount > MAX_SELECTOR_NODES) invalidSelector(ErrorDetail.SELECTOR_TOO_LARGE, "Selector exceeds $MAX_SELECTOR_NODES nodes")
            ValidationResult(
                needsTraversal = result.needsTraversal || childResult.needsTraversal,
                nodeCount = nodeCount,
            )
        }
    }

    /** Properties holding words for people; class and package names are identifiers. */
    private val CASE_FOLDED_PROPERTIES =
        setOf(TextProperty.PROPERTY_TEXT, TextProperty.PROPERTY_CONTENT_DESCRIPTION, TextProperty.PROPERTY_HINT)

    private val MatchMode.isNonExact: Boolean
        get() = this != MatchMode.MATCH_EXACT && this != MatchMode.MATCH_UNSPECIFIED

    /**
     * `BySelector` keeps one constraint per text property, flag and resource and one parent and
     * ancestor selector; a conjunction naming any of them twice is only expressible by traversal.
     */
    private fun repeatsSingleValuedPredicate(conjunction: List<Node>): Boolean {
        val seen = HashSet<Any>()
        return conjunction.any { operand ->
            val key: Any =
                when (operand.kindCase) {
                    Node.KindCase.MATCH -> {
                        operand.match.property
                    }

                    Node.KindCase.FLAG -> {
                        operand.flag.property
                    }

                    Node.KindCase.RESOURCE -> {
                        Node.KindCase.RESOURCE
                    }

                    Node.KindCase.RELATED -> {
                        when (operand.related.relation) {
                            Relation.RELATION_PARENT, Relation.RELATION_ANCESTOR -> operand.related.relation
                            else -> return@any false
                        }
                    }

                    Node.KindCase.ALL_OF, Node.KindCase.ANY_OF, Node.KindCase.KIND_NOT_SET, null -> {
                        return@any false
                    }
                }
            !seen.add(key)
        }
    }

    /** A title and text (≤ 1024 chars, a valid regex under REGEX), a mode only with one of them. */
    private fun validateMatch(match: NotificationMatch) {
        if (match.mode == MatchMode.UNRECOGNIZED) invalidRequest("Unknown match mode")
        val strings =
            buildList {
                if (match.hasTitle()) add("title" to match.title)
                if (match.hasText()) add("text" to match.text)
            }
        for ((name, value) in strings) {
            if (value.length > MAX_SELECTOR_STRING_CHARS) invalidRequest("$name must be at most $MAX_SELECTOR_STRING_CHARS chars")
            if (match.mode == MatchMode.MATCH_REGEX) {
                try {
                    Pattern.compile(value)
                } catch (error: PatternSyntaxException) {
                    invalidRequest("Invalid regex '$value': ${error.message}")
                }
            }
        }
        if (strings.isEmpty() && match.mode != MatchMode.MATCH_UNSPECIFIED) invalidRequest("mode needs a title or text")
        if (strings.isEmpty() && match.ignoreCase) invalidRequest("ignore_case needs a title or text")
        if (match.hasPackageName()) requirePackage(match.packageName)
    }

    private fun requirePackage(packageName: String) {
        if (packageName.isBlank()) invalidRequest("package_name must not be blank")
    }

    private fun requireDirection(direction: Direction) {
        if (direction == Direction.DIR_UNSPECIFIED || direction == Direction.UNRECOGNIZED) invalidRequest("A direction is required")
    }

    private fun checkPercent(value: Int) {
        if (value !in 1..100) invalidRequest("distance_percent must be in 1..100")
    }

    private fun checkText(text: String) {
        if (text.length > MAX_TEXT_INPUT_CHARS) invalidRequest("text must be at most $MAX_TEXT_INPUT_CHARS chars")
    }

    private fun checkLength(
        name: String,
        value: String,
    ) {
        if (value.length > MAX_SELECTOR_STRING_CHARS) {
            invalidSelector(ErrorDetail.STRING_TOO_LONG, "$name exceeds $MAX_SELECTOR_STRING_CHARS characters")
        }
    }

    private data class ValidationResult(
        val needsTraversal: Boolean,
        val nodeCount: Int,
    )
}
