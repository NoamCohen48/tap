package io.github.noamcohen48.tap.protocol

import io.github.noamcohen48.tap.api.v1.AwaitNotification
import io.github.noamcohen48.tap.api.v1.AwaitToast
import io.github.noamcohen48.tap.api.v1.ImageFormat
import io.github.noamcohen48.tap.api.v1.Reachable
import io.github.noamcohen48.tap.api.v1.ReadToastHistory
import io.github.noamcohen48.tap.api.v1.ToastHistory
import io.github.noamcohen48.tap.api.v1.ChoosePermission
import io.github.noamcohen48.tap.api.v1.ClearText
import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.Command.OpCase
import io.github.noamcohen48.tap.api.v1.CommandResult
import io.github.noamcohen48.tap.api.v1.Count
import io.github.noamcohen48.tap.api.v1.DeviceInfo
import io.github.noamcohen48.tap.api.v1.DeviceInfoQuery
import io.github.noamcohen48.tap.api.v1.DeviceNotification
import io.github.noamcohen48.tap.api.v1.Direction
import io.github.noamcohen48.tap.api.v1.DismissKeyguard
import io.github.noamcohen48.tap.api.v1.DismissNotification
import io.github.noamcohen48.tap.api.v1.DisplayRotation
import io.github.noamcohen48.tap.api.v1.Done
import io.github.noamcohen48.tap.api.v1.DoubleTap
import io.github.noamcohen48.tap.api.v1.Drag
import io.github.noamcohen48.tap.api.v1.DumpHierarchy
import io.github.noamcohen48.tap.api.v1.ElementSnapshot
import io.github.noamcohen48.tap.api.v1.ElementSnapshotList
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.Exists
import io.github.noamcohen48.tap.api.v1.Fling
import io.github.noamcohen48.tap.api.v1.GetClipboard
import io.github.noamcohen48.tap.api.v1.HideKeyboard
import io.github.noamcohen48.tap.api.v1.ListNotifications
import io.github.noamcohen48.tap.api.v1.LocationAccuracy
import io.github.noamcohen48.tap.api.v1.LongTap
import io.github.noamcohen48.tap.api.v1.MatchMode
import io.github.noamcohen48.tap.api.v1.MultiTap
import io.github.noamcohen48.tap.api.v1.Node
import io.github.noamcohen48.tap.api.v1.NotificationList
import io.github.noamcohen48.tap.api.v1.NotificationMatch
import io.github.noamcohen48.tap.api.v1.OpenNotification
import io.github.noamcohen48.tap.api.v1.OpenSystemPanel
import io.github.noamcohen48.tap.api.v1.Orientation
import io.github.noamcohen48.tap.api.v1.OutsideTouch
import io.github.noamcohen48.tap.api.v1.PerformAccessibilityAction
import io.github.noamcohen48.tap.api.v1.PerformImeAction
import io.github.noamcohen48.tap.api.v1.PermissionChoice
import io.github.noamcohen48.tap.api.v1.PermissionPrompt
import io.github.noamcohen48.tap.api.v1.Pinch
import io.github.noamcohen48.tap.api.v1.PinchDirection
import io.github.noamcohen48.tap.api.v1.PressKey
import io.github.noamcohen48.tap.api.v1.Scroll
import io.github.noamcohen48.tap.api.v1.ScrollObservation
import io.github.noamcohen48.tap.api.v1.Selector
import io.github.noamcohen48.tap.api.v1.SelectorNarrowing
import io.github.noamcohen48.tap.api.v1.SetClipboard
import io.github.noamcohen48.tap.api.v1.SetDisplayRotation
import io.github.noamcohen48.tap.api.v1.SetLocation
import io.github.noamcohen48.tap.api.v1.SetOrientation
import io.github.noamcohen48.tap.api.v1.SetProgress
import io.github.noamcohen48.tap.api.v1.SetText
import io.github.noamcohen48.tap.api.v1.Snapshot
import io.github.noamcohen48.tap.api.v1.Snapshots
import io.github.noamcohen48.tap.api.v1.StabilitySignal
import io.github.noamcohen48.tap.api.v1.StandardAction
import io.github.noamcohen48.tap.api.v1.Swipe
import io.github.noamcohen48.tap.api.v1.SystemPanel
import io.github.noamcohen48.tap.api.v1.Tap
import io.github.noamcohen48.tap.api.v1.TapOutsidePanel
import io.github.noamcohen48.tap.api.v1.TimedPress
import io.github.noamcohen48.tap.api.v1.Toast
import io.github.noamcohen48.tap.api.v1.TypeText
import io.github.noamcohen48.tap.api.v1.UnfreezeRotation
import io.github.noamcohen48.tap.api.v1.WaitAppVisible
import io.github.noamcohen48.tap.api.v1.WaitCount
import io.github.noamcohen48.tap.api.v1.WaitGone
import io.github.noamcohen48.tap.api.v1.WaitPermissionPrompt
import io.github.noamcohen48.tap.api.v1.WaitScreenStable
import io.github.noamcohen48.tap.api.v1.WaitReachable
import io.github.noamcohen48.tap.api.v1.WaitStable
import io.github.noamcohen48.tap.api.v1.WaitState
import io.github.noamcohen48.tap.api.v1.WaitVisible
import io.github.noamcohen48.tap.wire.v1.ArtifactInfo
import io.github.noamcohen48.tap.wire.v1.CaptureEvidence
import io.github.noamcohen48.tap.wire.v1.CaptureScreenshot
import io.github.noamcohen48.tap.wire.v1.CapturedEvidence
import io.github.noamcohen48.tap.wire.v1.Health
import io.github.noamcohen48.tap.wire.v1.Request
import io.github.noamcohen48.tap.wire.v1.Request.BodyCase
import io.github.noamcohen48.tap.wire.v1.Response
import io.github.noamcohen48.tap.wire.v1.SyncBootstrap
import io.github.noamcohen48.tap.wire.v1.SyncPoll
import io.github.noamcohen48.tap.wire.v1.SyncState
import io.github.noamcohen48.tap.api.v1.Error as CommandError

/*
 * A TAP1 operation is a `tap.wire.v1.Request` body: a public `tap.v1.Command` or one of the
 * host-internal operations. The helpers below are the one place that knows which operations
 * exist, which of them mutate, what they target and what they return; every `when` over a case
 * enum is exhaustive, so a new schema case does not compile until it is classified here.
 */

/** The protocol names of every operation this build executes, sorted; advertised in the challenge. */
object Operations {
    /** Public commands: the `tap.v1.Command.op` cases, named like their proto field. */
    val PUBLIC: List<String> =
        OpCase
            .values()
            .filter { it != OpCase.OP_NOT_SET }
            .map { it.wireName }
            .sorted()

    /** Host-internal operations: the other `tap.wire.v1.Request.body` cases. */
    val HOST_INTERNAL: List<String> =
        BodyCase
            .values()
            .filter { it != BodyCase.COMMAND && it != BodyCase.BODY_NOT_SET }
            .map { it.wireName }
            .sorted()

    val ALL: List<String> = (PUBLIC + HOST_INTERNAL).sorted()
}

private val OpCase.wireName: String get() = name.lowercase()
private val BodyCase.wireName: String get() = name.lowercase()

/** Protocol name of this command (`tap`, `set_text`, …); `unset` when no op is set. */
val Command.op: String get() = if (opCase == OpCase.OP_NOT_SET) "unset" else opCase.wireName

/** Protocol name of this request's operation: the command's op or the internal operation's name. */
val Request.op: String
    get() =
        when (bodyCase) {
            BodyCase.COMMAND -> command.op
            BodyCase.HEALTH, BodyCase.SCREENSHOT, BodyCase.CAPTURE_EVIDENCE, BodyCase.SYNC_BOOTSTRAP, BodyCase.SYNC_POLL -> bodyCase.wireName
            BodyCase.BODY_NOT_SET, null -> "unset"
        }

/** A command that may change device state; a lost response leaves it `INDETERMINATE`. */
val Command.isMutation: Boolean
    get() =
        when (opCase) {
            OpCase.PRESS_KEY, OpCase.TAP, OpCase.LONG_TAP, OpCase.MULTI_TAP, OpCase.HOLD, OpCase.TAP_OUTSIDE_PANEL, OpCase.SET_TEXT, OpCase.TYPE_TEXT,
            OpCase.CLEAR_TEXT, OpCase.SWIPE, OpCase.SCROLL, OpCase.OPEN_SYSTEM_PANEL,
            OpCase.SET_ORIENTATION, OpCase.SET_DISPLAY_ROTATION, OpCase.UNFREEZE_ROTATION,
            OpCase.DISMISS_KEYGUARD, OpCase.DOUBLE_TAP, OpCase.DRAG, OpCase.PINCH, OpCase.FLING,
            OpCase.CHOOSE_PERMISSION, OpCase.HIDE_KEYBOARD, OpCase.PERFORM_IME_ACTION, OpCase.SET_CLIPBOARD,
            OpCase.PERFORM_ACCESSIBILITY_ACTION, OpCase.SET_PROGRESS, OpCase.SET_LOCATION,
            OpCase.OPEN_NOTIFICATION, OpCase.DISMISS_NOTIFICATION,
            -> true

            OpCase.DEVICE_INFO, OpCase.DUMP_HIERARCHY, OpCase.EXISTS, OpCase.COUNT, OpCase.SNAPSHOT, OpCase.SNAPSHOTS, OpCase.REACHABLE,
            OpCase.WAIT_REACHABLE, OpCase.WAIT_VISIBLE, OpCase.WAIT_GONE, OpCase.WAIT_COUNT, OpCase.WAIT_STATE, OpCase.WAIT_STABLE, OpCase.WAIT_APP_VISIBLE, OpCase.WAIT_SCREEN_STABLE,
            OpCase.WAIT_PERMISSION_PROMPT, OpCase.GET_CLIPBOARD, OpCase.AWAIT_TOAST, OpCase.READ_TOAST_HISTORY,
            OpCase.AWAIT_NOTIFICATION, OpCase.LIST_NOTIFICATIONS, OpCase.OP_NOT_SET, null,
            -> false
        }

/** Host-internal operations never mutate the AUT. */
val Request.isMutation: Boolean get() = bodyCase == BodyCase.COMMAND && command.isMutation

/** The selector the command acts on. */
val Command.targetSelector: Selector?
    get() =
        when (opCase) {
            OpCase.EXISTS -> exists.selector

            OpCase.COUNT -> count.selector

            OpCase.SNAPSHOT -> snapshot.selector

            OpCase.SNAPSHOTS -> snapshots.selector

            OpCase.REACHABLE -> reachable.selector

            OpCase.WAIT_REACHABLE -> waitReachable.selector

            OpCase.WAIT_VISIBLE -> waitVisible.selector

            OpCase.WAIT_GONE -> waitGone.selector

            OpCase.WAIT_COUNT -> waitCount.selector

            OpCase.WAIT_STATE -> waitState.selector

            OpCase.WAIT_STABLE -> when (waitStable.predicateCase) {
                WaitStable.PredicateCase.VISIBLE -> waitStable.visible.selector
                WaitStable.PredicateCase.GONE -> waitStable.gone.selector
                WaitStable.PredicateCase.COUNT -> waitStable.count.selector
                WaitStable.PredicateCase.STATE -> waitStable.state.selector
                WaitStable.PredicateCase.REACHABLE -> waitStable.reachable.selector
                WaitStable.PredicateCase.PREDICATE_NOT_SET, null -> null
            }

            OpCase.TAP -> tap.selector

            OpCase.LONG_TAP -> longTap.selector

            OpCase.MULTI_TAP -> multiTap.selector

            OpCase.HOLD -> hold.selector

            OpCase.TAP_OUTSIDE_PANEL -> tapOutsidePanel.selector

            OpCase.SET_TEXT -> setText.selector

            OpCase.CLEAR_TEXT -> clearText.selector

            OpCase.SWIPE -> swipe.selector

            OpCase.SCROLL -> scroll.selector

            OpCase.DOUBLE_TAP -> doubleTap.selector

            OpCase.DRAG -> drag.selector

            OpCase.PINCH -> pinch.selector

            OpCase.FLING -> fling.selector

            OpCase.PERFORM_IME_ACTION -> performImeAction.selector

            OpCase.PERFORM_ACCESSIBILITY_ACTION -> performAccessibilityAction.selector

            OpCase.SET_PROGRESS -> setProgress.selector

            OpCase.DEVICE_INFO, OpCase.PRESS_KEY, OpCase.TYPE_TEXT, OpCase.DUMP_HIERARCHY, OpCase.WAIT_APP_VISIBLE,
            OpCase.WAIT_SCREEN_STABLE, OpCase.OPEN_SYSTEM_PANEL, OpCase.SET_ORIENTATION,
            OpCase.SET_DISPLAY_ROTATION, OpCase.UNFREEZE_ROTATION, OpCase.DISMISS_KEYGUARD,
            OpCase.WAIT_PERMISSION_PROMPT, OpCase.CHOOSE_PERMISSION, OpCase.HIDE_KEYBOARD, OpCase.SET_CLIPBOARD,
            OpCase.GET_CLIPBOARD, OpCase.AWAIT_TOAST, OpCase.READ_TOAST_HISTORY, OpCase.SET_LOCATION, OpCase.AWAIT_NOTIFICATION,
            OpCase.LIST_NOTIFICATIONS, OpCase.OPEN_NOTIFICATION, OpCase.DISMISS_NOTIFICATION, OpCase.OP_NOT_SET, null,
            -> null
        }

val Request.targetSelector: Selector? get() = if (bodyCase == BodyCase.COMMAND) command.targetSelector else null

/** Every selector the command carries: the target, and a drag's destination. */
val Command.selectors: List<Selector>
    get() = if (opCase == OpCase.DRAG) listOf(drag.selector, drag.target) else listOfNotNull(targetSelector)

/** The input command with every selector it carries as [change] makes it; a query or a wait stays as it is. */
fun Command.mapInputSelectors(change: (Selector) -> Selector): Command =
    when (opCase) {
        OpCase.TAP -> toBuilder().setTap(tap.toBuilder().setSelector(change(tap.selector))).build()

        OpCase.LONG_TAP -> toBuilder().setLongTap(longTap.toBuilder().setSelector(change(longTap.selector))).build()

        OpCase.MULTI_TAP -> toBuilder().setMultiTap(multiTap.toBuilder().setSelector(change(multiTap.selector))).build()

        OpCase.HOLD -> toBuilder().setHold(hold.toBuilder().setSelector(change(hold.selector))).build()

        OpCase.TAP_OUTSIDE_PANEL -> toBuilder().setTapOutsidePanel(tapOutsidePanel.toBuilder().setSelector(change(tapOutsidePanel.selector))).build()

        OpCase.SET_TEXT -> toBuilder().setSetText(setText.toBuilder().setSelector(change(setText.selector))).build()

        OpCase.CLEAR_TEXT -> toBuilder().setClearText(clearText.toBuilder().setSelector(change(clearText.selector))).build()

        OpCase.SWIPE -> toBuilder().setSwipe(swipe.toBuilder().setSelector(change(swipe.selector))).build()

        OpCase.SCROLL -> toBuilder().setScroll(scroll.toBuilder().setSelector(change(scroll.selector))).build()

        OpCase.DOUBLE_TAP -> toBuilder().setDoubleTap(doubleTap.toBuilder().setSelector(change(doubleTap.selector))).build()

        OpCase.PINCH -> toBuilder().setPinch(pinch.toBuilder().setSelector(change(pinch.selector))).build()

        OpCase.FLING -> toBuilder().setFling(fling.toBuilder().setSelector(change(fling.selector))).build()

        OpCase.PERFORM_IME_ACTION -> toBuilder().setPerformImeAction(performImeAction.toBuilder().setSelector(change(performImeAction.selector))).build()

        OpCase.PERFORM_ACCESSIBILITY_ACTION -> toBuilder().setPerformAccessibilityAction(performAccessibilityAction.toBuilder().setSelector(change(performAccessibilityAction.selector))).build()

        OpCase.SET_PROGRESS -> toBuilder().setSetProgress(setProgress.toBuilder().setSelector(change(setProgress.selector))).build()

        OpCase.DRAG -> toBuilder().setDrag(drag.toBuilder().setSelector(change(drag.selector)).setTarget(change(drag.target))).build()

        OpCase.EXISTS, OpCase.COUNT, OpCase.SNAPSHOT, OpCase.SNAPSHOTS, OpCase.REACHABLE, OpCase.WAIT_REACHABLE, OpCase.WAIT_VISIBLE,
        OpCase.WAIT_GONE, OpCase.WAIT_COUNT, OpCase.WAIT_STATE, OpCase.WAIT_STABLE,
        OpCase.DEVICE_INFO, OpCase.PRESS_KEY, OpCase.TYPE_TEXT, OpCase.DUMP_HIERARCHY, OpCase.WAIT_APP_VISIBLE,
        OpCase.WAIT_SCREEN_STABLE, OpCase.OPEN_SYSTEM_PANEL, OpCase.SET_ORIENTATION,
        OpCase.SET_DISPLAY_ROTATION, OpCase.UNFREEZE_ROTATION, OpCase.DISMISS_KEYGUARD,
        OpCase.WAIT_PERMISSION_PROMPT, OpCase.CHOOSE_PERMISSION, OpCase.HIDE_KEYBOARD, OpCase.SET_CLIPBOARD,
        OpCase.GET_CLIPBOARD, OpCase.AWAIT_TOAST, OpCase.READ_TOAST_HISTORY, OpCase.SET_LOCATION, OpCase.AWAIT_NOTIFICATION,
        OpCase.LIST_NOTIFICATIONS, OpCase.OPEN_NOTIFICATION, OpCase.DISMISS_NOTIFICATION, OpCase.OP_NOT_SET, null,
        -> this
    }

/** Public commands. Optional arguments left `null` are absent on the wire (the driver's default). */
object Commands {
    fun deviceInfo(): Command = Command.newBuilder().setDeviceInfo(DeviceInfoQuery.getDefaultInstance()).build()

    fun pressKey(keyCode: Int): Command = Command.newBuilder().setPressKey(PressKey.newBuilder().setKeyCode(keyCode)).build()

    fun openSystemPanel(panel: SystemPanel): Command =
        Command.newBuilder().setOpenSystemPanel(OpenSystemPanel.newBuilder().setPanel(panel)).build()

    fun setOrientation(orientation: Orientation): Command =
        Command.newBuilder().setSetOrientation(SetOrientation.newBuilder().setOrientation(orientation)).build()

    fun setDisplayRotation(rotation: DisplayRotation): Command =
        Command.newBuilder().setSetDisplayRotation(SetDisplayRotation.newBuilder().setRotation(rotation)).build()

    fun unfreezeRotation(): Command = Command.newBuilder().setUnfreezeRotation(UnfreezeRotation.getDefaultInstance()).build()

    fun dismissKeyguard(): Command = Command.newBuilder().setDismissKeyguard(DismissKeyguard.getDefaultInstance()).build()

    fun waitPermissionPrompt(): Command = Command.newBuilder().setWaitPermissionPrompt(WaitPermissionPrompt.getDefaultInstance()).build()

    fun choosePermission(
        choice: PermissionChoice,
        accuracy: LocationAccuracy = LocationAccuracy.LOCATION_ACCURACY_UNSPECIFIED,
    ): Command = Command.newBuilder().setChoosePermission(ChoosePermission.newBuilder().setChoice(choice).setAccuracy(accuracy)).build()

    fun hideKeyboard(): Command = Command.newBuilder().setHideKeyboard(HideKeyboard.getDefaultInstance()).build()

    fun setClipboard(text: String): Command = Command.newBuilder().setSetClipboard(SetClipboard.newBuilder().setText(text)).build()

    fun getClipboard(): Command = Command.newBuilder().setGetClipboard(GetClipboard.getDefaultInstance()).build()

    /** A toast whose text matches [text] under [mode] (any text when null), from [packageName] (any package when null). */
    fun awaitToast(
        text: String? = null,
        mode: MatchMode = MatchMode.MATCH_UNSPECIFIED,
        packageName: String? = null,
        ignoreCase: Boolean = false,
    ): Command =
        Command
            .newBuilder()
            .setAwaitToast(
                AwaitToast.newBuilder().setMode(mode).setIgnoreCase(ignoreCase).apply {
                    text?.let { setText(it) }
                    packageName?.let { setPackageName(it) }
                },
            ).build()

    /** Ordered retained toast observations after an exclusive cursor; never waits or consumes. */
    fun readToastHistory(afterSequence: Long = 0, streamId: String = ""): Command =
        Command.newBuilder().setReadToastHistory(
            ReadToastHistory.newBuilder().setAfterSequence(afterSequence).setStreamId(streamId),
        ).build()

    /** A notification matching [match] (any active one when every field is null), the newest. */
    fun awaitNotification(match: NotificationMatch = NotificationMatch.getDefaultInstance()): Command =
        Command.newBuilder().setAwaitNotification(AwaitNotification.newBuilder().setMatch(match)).build()

    fun listNotifications(): Command = Command.newBuilder().setListNotifications(ListNotifications.getDefaultInstance()).build()

    /** Opens the one notification matching [match]: its content intent, or the button titled [action]. */
    fun openNotification(
        match: NotificationMatch,
        action: String? = null,
    ): Command =
        Command
            .newBuilder()
            .setOpenNotification(
                OpenNotification.newBuilder().setMatch(match).apply { action?.let { setAction(it) } },
            ).build()

    fun dismissNotification(match: NotificationMatch): Command =
        Command.newBuilder().setDismissNotification(DismissNotification.newBuilder().setMatch(match)).build()

    /** The notifications from [packageName] whose title and text match under [mode]; null fields match anything. */
    fun notificationMatch(
        packageName: String? = null,
        title: String? = null,
        text: String? = null,
        mode: MatchMode = MatchMode.MATCH_UNSPECIFIED,
        ignoreCase: Boolean = false,
    ): NotificationMatch =
        NotificationMatch
            .newBuilder()
            .setMode(mode)
            .setIgnoreCase(ignoreCase)
            .apply {
                packageName?.let { setPackageName(it) }
                title?.let { setTitle(it) }
                text?.let { setText(it) }
            }.build()

    fun dumpHierarchy(): Command = Command.newBuilder().setDumpHierarchy(DumpHierarchy.getDefaultInstance()).build()

    fun exists(selector: Selector): Command = Command.newBuilder().setExists(Exists.newBuilder().setSelector(selector)).build()

    fun count(selector: Selector): Command = Command.newBuilder().setCount(Count.newBuilder().setSelector(selector)).build()

    fun snapshot(selector: Selector): Command = Command.newBuilder().setSnapshot(Snapshot.newBuilder().setSelector(selector)).build()

    /** All current matches in accessibility order; no first/at pick, waiting or scrolling. */
    fun snapshots(selector: Selector): Command = Command.newBuilder().setSnapshots(Snapshots.newBuilder().setSelector(selector)).build()

    /** [Reachable]: whether a tap on the one node [selector] resolves to would land on it now. */
    fun reachable(selector: Selector): Command = Command.newBuilder().setReachable(Reachable.newBuilder().setSelector(selector)).build()

    /** [WaitReachable]: wait until [reachable] holds. */
    fun waitReachable(selector: Selector): Command =
        Command.newBuilder().setWaitReachable(WaitReachable.newBuilder().setSelector(selector)).build()

    fun waitVisible(selector: Selector): Command =
        Command.newBuilder().setWaitVisible(WaitVisible.newBuilder().setSelector(selector)).build()

    fun waitGone(selector: Selector): Command = Command.newBuilder().setWaitGone(WaitGone.newBuilder().setSelector(selector)).build()

    /** [WaitState]: wait until the one node [selector] resolves to satisfies [condition]. */
    fun waitState(
        selector: Selector,
        condition: Node,
    ): Command = Command.newBuilder().setWaitState(WaitState.newBuilder().setSelector(selector).setCondition(condition)).build()

    fun waitAppVisible(packageName: String): Command =
        Command.newBuilder().setWaitAppVisible(WaitAppVisible.newBuilder().setPackageName(packageName)).build()

    fun waitScreenStable(
        packageName: String,
        stableForMs: Long? = null,
        signal: StabilitySignal? = null,
    ): Command =
        Command
            .newBuilder()
            .setWaitScreenStable(
                WaitScreenStable.newBuilder().setPackageName(packageName).apply {
                    stableForMs?.let { setStableForMs(it) }
                    signal?.let { setSignal(it) }
                },
            ).build()

    fun tap(selector: Selector): Command = Command.newBuilder().setTap(Tap.newBuilder().setSelector(selector)).build()

    fun longTap(selector: Selector): Command = Command.newBuilder().setLongTap(LongTap.newBuilder().setSelector(selector)).build()

    fun multiTap(
        selector: Selector,
        count: Int,
        intervalMs: Long? = null,
    ): Command =
        Command
            .newBuilder()
            .setMultiTap(
                MultiTap.newBuilder().setSelector(selector).setCount(count).apply {
                    intervalMs?.let { setIntervalMs(it) }
                },
            ).build()

    fun tapOutsidePanel(
        selector: Selector,
        allowReachBelow: Boolean = false,
    ): Command =
        Command
            .newBuilder()
            .setTapOutsidePanel(
                TapOutsidePanel.newBuilder().setSelector(selector).setAllowReachBelow(allowReachBelow),
            ).build()

    fun hold(
        selector: Selector,
        durationMs: Long,
    ): Command = Command.newBuilder().setHold(TimedPress.newBuilder().setSelector(selector).setDurationMs(durationMs)).build()

    fun setText(
        selector: Selector,
        text: String,
    ): Command = Command.newBuilder().setSetText(SetText.newBuilder().setSelector(selector).setText(text)).build()

    /** Key events for [text] into whatever has input focus now; tap the field first. */
    fun typeText(text: String): Command = Command.newBuilder().setTypeText(TypeText.newBuilder().setText(text)).build()

    fun clearText(selector: Selector): Command = Command.newBuilder().setClearText(ClearText.newBuilder().setSelector(selector)).build()

    fun swipe(
        selector: Selector,
        direction: Direction,
        distancePercent: Int? = null,
    ): Command =
        Command
            .newBuilder()
            .setSwipe(
                Swipe.newBuilder().setSelector(selector).setDirection(direction).apply {
                    distancePercent?.let { setDistancePercent(it) }
                },
            ).build()

    fun scroll(
        selector: Selector,
        direction: Direction,
        distancePercent: Int? = null,
    ): Command =
        Command
            .newBuilder()
            .setScroll(
                Scroll.newBuilder().setSelector(selector).setDirection(direction).apply {
                    distancePercent?.let { setDistancePercent(it) }
                },
            ).build()

    fun performImeAction(selector: Selector): Command =
        Command.newBuilder().setPerformImeAction(PerformImeAction.newBuilder().setSelector(selector)).build()

    fun performAccessibilityAction(
        selector: Selector,
        action: StandardAction,
    ): Command =
        Command
            .newBuilder()
            .setPerformAccessibilityAction(
                PerformAccessibilityAction.newBuilder().setSelector(selector).setStandard(action),
            ).build()

    fun performCustomAction(
        selector: Selector,
        label: String,
    ): Command =
        Command
            .newBuilder()
            .setPerformAccessibilityAction(
                PerformAccessibilityAction.newBuilder().setSelector(selector).setCustom(label),
            ).build()

    fun setProgress(
        selector: Selector,
        value: Float,
    ): Command = Command.newBuilder().setSetProgress(SetProgress.newBuilder().setSelector(selector).setValue(value)).build()

    /** A mock location fix; [accuracyM] null = the driver's default, [altitudeM] null = none. */
    fun setLocation(
        latitude: Double,
        longitude: Double,
        accuracyM: Float? = null,
        altitudeM: Double? = null,
    ): Command =
        Command
            .newBuilder()
            .setSetLocation(
                SetLocation
                    .newBuilder()
                    .setLatitude(latitude)
                    .setLongitude(longitude)
                    .apply {
                        accuracyM?.let(::setAccuracyM)
                        altitudeM?.let(::setAltitudeM)
                    },
            ).build()

    fun doubleTap(selector: Selector): Command = Command.newBuilder().setDoubleTap(DoubleTap.newBuilder().setSelector(selector)).build()

    fun drag(
        selector: Selector,
        target: Selector,
    ): Command = Command.newBuilder().setDrag(Drag.newBuilder().setSelector(selector).setTarget(target)).build()

    fun pinch(
        selector: Selector,
        direction: PinchDirection,
        percent: Int? = null,
    ): Command =
        Command
            .newBuilder()
            .setPinch(
                Pinch.newBuilder().setSelector(selector).setDirection(direction).apply {
                    percent?.let { setPercent(it) }
                },
            ).build()

    fun fling(
        selector: Selector,
        direction: Direction,
    ): Command = Command.newBuilder().setFling(Fling.newBuilder().setSelector(selector).setDirection(direction)).build()
}

/**
 * Request bodies. The session envelope (`session_id`, `generation`, `timeout_ms`) is left unset:
 * the host transport stamps it with [withEnvelope] when it transmits.
 */
object Requests {
    fun of(command: Command): Request = Request.newBuilder().setCommand(command).build()

    fun health(): Request = Request.newBuilder().setHealth(Health.getDefaultInstance()).build()

    fun screenshot(
        element: Selector? = null,
        includeSnapshot: Boolean = false,
        format: ImageFormat = ImageFormat.IMAGE_FORMAT_UNSPECIFIED,
    ): Request =
        Request.newBuilder().setScreenshot(
            CaptureScreenshot.newBuilder().setIncludeSnapshot(includeSnapshot).setFormat(format).apply { element?.let(::setElement) },
        ).build()

    fun captureEvidence(
        afterRequestId: Long,
        budgetMs: Long,
        image: Boolean,
        maxImageEdge: Int = 0,
        settleMs: Long = 0,
        imageLast: Boolean = false,
        packages: Set<String> = emptySet(),
        keepToasts: Boolean = false,
    ): Request =
        Request
            .newBuilder()
            .setCaptureEvidence(
                CaptureEvidence
                    .newBuilder()
                    .setAfterRequestId(afterRequestId)
                    .setBudgetMs(budgetMs)
                    .setImage(image)
                    .setMaxImageEdge(maxImageEdge)
                    .setSettleMs(settleMs)
                    .setImageLast(imageLast)
                    .addAllPackages(packages)
                    .setKeepToasts(keepToasts),
            ).build()

    fun syncBootstrap(
        observedPid: Int,
        observedStartToken: String,
        packageName: String,
        authority: String,
    ): Request =
        Request
            .newBuilder()
            .setSyncBootstrap(
                SyncBootstrap
                    .newBuilder()
                    .setObservedPid(observedPid)
                    .setObservedStartToken(observedStartToken)
                    .setPackageName(packageName)
                    .setAuthority(authority),
            ).build()

    fun syncPoll(
        observedPid: Int,
        observedStartToken: String,
        expectedProcessStartUuid: String,
        expectedSessionIdentity: String,
        packageName: String,
        authority: String,
    ): Request =
        Request
            .newBuilder()
            .setSyncPoll(
                SyncPoll
                    .newBuilder()
                    .setObservedPid(observedPid)
                    .setObservedStartToken(observedStartToken)
                    .setExpectedProcessStartUuid(expectedProcessStartUuid)
                    .setExpectedSessionIdentity(expectedSessionIdentity)
                    .setPackageName(packageName)
                    .setAuthority(authority),
            ).build()
}

fun Command.toRequest(): Request = Requests.of(this)

/** This request body inside the session envelope, ready to encode. */
fun Request.withEnvelope(
    sessionId: String,
    generation: Long,
    timeoutMs: Long,
): Request =
    toBuilder()
        .setSessionId(sessionId)
        .setGeneration(generation)
        .setTimeoutMs(timeoutMs)
        .build()

// Results -----------------------------------------------------------------------------------------

val CommandResult.ok: Boolean get() =
    outcomeCase != CommandResult.OutcomeCase.ERROR &&
        outcomeCase != CommandResult.OutcomeCase.OUTCOME_NOT_SET

/** The error, or null for a successful outcome. */
val CommandResult.errorOrNull: CommandError? get() = if (outcomeCase == CommandResult.OutcomeCase.ERROR) error else null

val Response.ok: Boolean get() = hasResult() && result.ok
val Response.errorOrNull: CommandError? get() = result.errorOrNull

/** The error code as this build understands it; null on success. */
val Response.errorCode: ErrorCode? get() = errorOrNull?.code?.normalized()
val Response.detail: String? get() = errorOrNull?.takeIf { it.hasDetail() }?.detail
val Response.message: String? get() = errorOrNull?.takeIf { it.hasMessage() }?.message

object Responses {
    fun of(
        result: CommandResult.Builder,
        durationMs: Long,
    ): Response = Response.newBuilder().setResult(result.setDurationMs(durationMs)).build()

    fun done(durationMs: Long = 0): Response = of(CommandResult.newBuilder().setDone(Done.getDefaultInstance()), durationMs)

    fun failure(
        code: ErrorCode,
        durationMs: Long = 0,
        detail: String? = null,
        message: String? = null,
        matchCount: Int? = null,
        lastState: ElementSnapshot? = null,
        conditionHolds: List<Boolean> = emptyList(),
        narrowing: SelectorNarrowing? = null,
    ): Response {
        require(code != ErrorCode.UNRECOGNIZED && code != ErrorCode.ERR_UNSPECIFIED && code != ErrorCode.ERR_UNKNOWN) {
            "$code is a decode fallback and is never sent"
        }
        val error =
            CommandError.newBuilder().setCode(code).apply {
                detail?.let { setDetail(it) }
                message?.let { setMessage(it) }
                matchCount?.let { setMatchCount(it) }
                lastState?.let { setLastState(it) }
                addAllConditionHolds(conditionHolds)
                narrowing?.let { setNarrowing(it) }
            }
        return of(CommandResult.newBuilder().setError(error), durationMs)
    }
}

/** This response stamped with the driver's timing and the request identity it answers. */
fun Response.stamped(
    durationMs: Long,
    requestId: Long,
    generation: Long,
): Response =
    toBuilder()
        .setResult(
            result
                .toBuilder()
                .setDurationMs(durationMs)
                .setRequestId(requestId)
                .setSessionGeneration(generation),
        ).build()

// Dispatch ----------------------------------------------------------------------------------------

/**
 * One method per operation with that operation's own result type. The driver implements it;
 * [dispatch] is exhaustive over the schema's cases, so adding an operation without a handler
 * does not compile. A handler ends a command with an error by throwing [CommandFailure].
 */
interface CommandHandler {
    fun health()

    fun screenshot(command: CaptureScreenshot): ArtifactInfo

    fun captureEvidence(command: CaptureEvidence): CapturedEvidence

    fun syncBootstrap(command: SyncBootstrap): SyncState

    fun syncPoll(command: SyncPoll): SyncState

    fun deviceInfo(command: DeviceInfoQuery): DeviceInfo

    fun pressKey(command: PressKey)

    fun dumpHierarchy(command: DumpHierarchy): String

    fun exists(command: Exists): Boolean

    fun count(command: Count): Int

    fun snapshot(command: Snapshot): ElementSnapshot

    fun snapshots(command: Snapshots): ElementSnapshotList

    fun reachable(command: Reachable): Boolean

    fun waitReachable(command: WaitReachable)

    fun waitVisible(command: WaitVisible)

    fun waitGone(command: WaitGone)

    fun waitCount(command: WaitCount)

    fun waitState(command: WaitState)

    fun waitStable(command: WaitStable)

    fun waitAppVisible(command: WaitAppVisible)

    fun waitScreenStable(command: WaitScreenStable)

    fun tap(command: Tap)

    fun longTap(command: LongTap)

    fun multiTap(command: MultiTap)

    fun hold(command: TimedPress)

    fun tapOutsidePanel(command: TapOutsidePanel): OutsideTouch

    fun setText(command: SetText)

    fun typeText(command: TypeText)

    fun clearText(command: ClearText)

    fun swipe(command: Swipe)

    fun scroll(command: Scroll)

    /** Older handlers retain unknown evidence without changing input behavior. */
    fun scrollObserved(command: Scroll): ScrollObservation {
        scroll(command)
        return ScrollObservation.getDefaultInstance()
    }

    fun openSystemPanel(command: OpenSystemPanel)

    fun doubleTap(command: DoubleTap)

    fun drag(command: Drag)

    fun pinch(command: Pinch)

    /** What the target reported once the content stopped; unknown where it reported nothing usable. */
    fun fling(command: Fling): ScrollObservation

    fun dismissKeyguard(command: DismissKeyguard)

    fun waitPermissionPrompt(command: WaitPermissionPrompt): PermissionPrompt

    fun choosePermission(command: ChoosePermission)

    fun hideKeyboard(command: HideKeyboard)

    fun performImeAction(command: PerformImeAction)

    fun performAccessibilityAction(command: PerformAccessibilityAction)

    fun setProgress(command: SetProgress)

    fun setLocation(command: SetLocation)

    fun setClipboard(command: SetClipboard)

    fun getClipboard(command: GetClipboard): String

    fun awaitToast(command: AwaitToast): Toast

    fun readToastHistory(command: ReadToastHistory): ToastHistory

    fun awaitNotification(command: AwaitNotification): DeviceNotification

    fun listNotifications(command: ListNotifications): NotificationList

    fun openNotification(command: OpenNotification)

    fun dismissNotification(command: DismissNotification)

    fun setOrientation(command: SetOrientation)

    fun setDisplayRotation(command: SetDisplayRotation)

    fun unfreezeRotation(command: UnfreezeRotation)
}

/**
 * Runs this request's operation on [handler] and wraps what it returned. Duration, request id
 * and generation are left for [stamped].
 *
 * @throws CommandFailure from the handler, or `UNSUPPORTED` when no operation this build knows is set.
 */
fun Request.dispatch(handler: CommandHandler): Response {
    val done = CommandResult.newBuilder().setDone(Done.getDefaultInstance())
    val response = Response.newBuilder()
    when (bodyCase) {
        BodyCase.HEALTH -> {
            handler.health()
            response.setResult(done)
        }

        BodyCase.SCREENSHOT -> {
            response.setResult(done).setArtifact(handler.screenshot(screenshot))
        }

        BodyCase.CAPTURE_EVIDENCE -> {
            response.setResult(done).setEvidence(handler.captureEvidence(captureEvidence))
        }

        BodyCase.SYNC_BOOTSTRAP -> {
            response.setResult(done).setSync(handler.syncBootstrap(syncBootstrap))
        }

        BodyCase.SYNC_POLL -> {
            response.setResult(done).setSync(handler.syncPoll(syncPoll))
        }

        BodyCase.COMMAND -> {
            response.setResult(command.dispatch(handler))
        }

        BodyCase.BODY_NOT_SET, null -> {
            throw CommandFailure(ErrorCode.ERR_UNSUPPORTED, message = "No operation this driver knows is set")
        }
    }
    return response.build()
}

private fun Command.dispatch(handler: CommandHandler): CommandResult.Builder {
    val result = CommandResult.newBuilder()
    val done = Done.getDefaultInstance()
    when (opCase) {
        OpCase.DEVICE_INFO -> result.setDeviceInfo(handler.deviceInfo(deviceInfo))
        OpCase.PRESS_KEY -> result.setDone(done).also { handler.pressKey(pressKey) }
        OpCase.DUMP_HIERARCHY -> result.setText(handler.dumpHierarchy(dumpHierarchy))
        OpCase.EXISTS -> result.setBool(handler.exists(exists))
        OpCase.COUNT -> result.setCount(handler.count(count))
        OpCase.SNAPSHOT -> result.setSnapshot(handler.snapshot(snapshot))
        OpCase.SNAPSHOTS -> result.setSnapshots(handler.snapshots(snapshots))
        OpCase.REACHABLE -> result.setBool(handler.reachable(reachable))
        OpCase.WAIT_REACHABLE -> result.setDone(done).also { handler.waitReachable(waitReachable) }
        OpCase.WAIT_VISIBLE -> result.setDone(done).also { handler.waitVisible(waitVisible) }
        OpCase.WAIT_GONE -> result.setDone(done).also { handler.waitGone(waitGone) }
        OpCase.WAIT_COUNT -> result.setDone(done).also { handler.waitCount(waitCount) }
        OpCase.WAIT_STATE -> result.setDone(done).also { handler.waitState(waitState) }
        OpCase.WAIT_STABLE -> result.setDone(done).also { handler.waitStable(waitStable) }
        OpCase.WAIT_APP_VISIBLE -> result.setDone(done).also { handler.waitAppVisible(waitAppVisible) }
        OpCase.WAIT_SCREEN_STABLE -> result.setDone(done).also { handler.waitScreenStable(waitScreenStable) }
        OpCase.TAP -> result.setDone(done).also { handler.tap(tap) }
        OpCase.LONG_TAP -> result.setDone(done).also { handler.longTap(longTap) }
        OpCase.MULTI_TAP -> result.setDone(done).also { handler.multiTap(multiTap) }
        OpCase.HOLD -> result.setDone(done).also { handler.hold(hold) }
        OpCase.TAP_OUTSIDE_PANEL -> result.setOutsideTouch(handler.tapOutsidePanel(tapOutsidePanel))
        OpCase.SET_TEXT -> result.setDone(done).also { handler.setText(setText) }
        OpCase.TYPE_TEXT -> result.setDone(done).also { handler.typeText(typeText) }
        OpCase.CLEAR_TEXT -> result.setDone(done).also { handler.clearText(clearText) }
        OpCase.SWIPE -> result.setDone(done).also { handler.swipe(swipe) }
        OpCase.SCROLL -> result.setDone(done).setScrollObservation(handler.scrollObserved(scroll))
        OpCase.OPEN_SYSTEM_PANEL -> result.setDone(done).also { handler.openSystemPanel(openSystemPanel) }
        OpCase.SET_ORIENTATION -> result.setDone(done).also { handler.setOrientation(setOrientation) }
        OpCase.SET_DISPLAY_ROTATION -> result.setDone(done).also { handler.setDisplayRotation(setDisplayRotation) }
        OpCase.UNFREEZE_ROTATION -> result.setDone(done).also { handler.unfreezeRotation(unfreezeRotation) }
        OpCase.DISMISS_KEYGUARD -> result.setDone(done).also { handler.dismissKeyguard(dismissKeyguard) }
        OpCase.DOUBLE_TAP -> result.setDone(done).also { handler.doubleTap(doubleTap) }
        OpCase.DRAG -> result.setDone(done).also { handler.drag(drag) }
        OpCase.PINCH -> result.setDone(done).also { handler.pinch(pinch) }
        OpCase.FLING -> result.setDone(done).setScrollObservation(handler.fling(fling))
        OpCase.WAIT_PERMISSION_PROMPT -> result.setPermissionPrompt(handler.waitPermissionPrompt(waitPermissionPrompt))
        OpCase.CHOOSE_PERMISSION -> result.setDone(done).also { handler.choosePermission(choosePermission) }
        OpCase.HIDE_KEYBOARD -> result.setDone(done).also { handler.hideKeyboard(hideKeyboard) }
        OpCase.PERFORM_IME_ACTION -> result.setDone(done).also { handler.performImeAction(performImeAction) }
        OpCase.PERFORM_ACCESSIBILITY_ACTION -> result.setDone(done).also { handler.performAccessibilityAction(performAccessibilityAction) }
        OpCase.SET_PROGRESS -> result.setDone(done).also { handler.setProgress(setProgress) }
        OpCase.SET_LOCATION -> result.setDone(done).also { handler.setLocation(setLocation) }
        OpCase.SET_CLIPBOARD -> result.setDone(done).also { handler.setClipboard(setClipboard) }
        OpCase.GET_CLIPBOARD -> result.setText(handler.getClipboard(getClipboard))
        OpCase.AWAIT_TOAST -> result.setToast(handler.awaitToast(awaitToast))
        OpCase.READ_TOAST_HISTORY -> result.setToastHistory(handler.readToastHistory(readToastHistory))
        OpCase.AWAIT_NOTIFICATION -> result.setNotification(handler.awaitNotification(awaitNotification))
        OpCase.LIST_NOTIFICATIONS -> result.setNotifications(handler.listNotifications(listNotifications))
        OpCase.OPEN_NOTIFICATION -> result.setDone(done).also { handler.openNotification(openNotification) }
        OpCase.DISMISS_NOTIFICATION -> result.setDone(done).also { handler.dismissNotification(dismissNotification) }
        OpCase.OP_NOT_SET, null -> throw CommandFailure(ErrorCode.ERR_UNSUPPORTED, message = "No command op this driver knows is set")
    }
    return result
}
