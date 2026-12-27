package io.github.noamcohen48.tap.protocol

import io.github.noamcohen48.tap.api.v1.AwaitToast
import io.github.noamcohen48.tap.api.v1.Reachable
import io.github.noamcohen48.tap.api.v1.ReadToastHistory
import io.github.noamcohen48.tap.api.v1.ToastHistory
import io.github.noamcohen48.tap.api.v1.NodeFlag
import io.github.noamcohen48.tap.api.v1.OpenNotification
import io.github.noamcohen48.tap.api.v1.NotificationList
import io.github.noamcohen48.tap.api.v1.OutsideTouch
import io.github.noamcohen48.tap.api.v1.TapOutsidePanel
import io.github.noamcohen48.tap.api.v1.ListNotifications
import io.github.noamcohen48.tap.api.v1.DismissNotification
import io.github.noamcohen48.tap.api.v1.DeviceNotification
import io.github.noamcohen48.tap.api.v1.AwaitNotification
import io.github.noamcohen48.tap.api.v1.ChoosePermission
import io.github.noamcohen48.tap.api.v1.ClearText
import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.Command.OpCase
import io.github.noamcohen48.tap.api.v1.CommandResult.OutcomeCase
import io.github.noamcohen48.tap.api.v1.Count
import io.github.noamcohen48.tap.api.v1.DeviceInfo
import io.github.noamcohen48.tap.api.v1.DeviceInfoQuery
import io.github.noamcohen48.tap.api.v1.Direction
import io.github.noamcohen48.tap.api.v1.DismissKeyguard
import io.github.noamcohen48.tap.api.v1.DisplayRotation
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
import io.github.noamcohen48.tap.api.v1.LongTap
import io.github.noamcohen48.tap.api.v1.MultiTap
import io.github.noamcohen48.tap.api.v1.TimedPress
import io.github.noamcohen48.tap.api.v1.MatchMode
import io.github.noamcohen48.tap.api.v1.OpenSystemPanel
import io.github.noamcohen48.tap.api.v1.Orientation
import io.github.noamcohen48.tap.api.v1.PerformAccessibilityAction
import io.github.noamcohen48.tap.api.v1.PerformImeAction
import io.github.noamcohen48.tap.api.v1.SetLocation
import io.github.noamcohen48.tap.api.v1.SetProgress
import io.github.noamcohen48.tap.api.v1.StandardAction
import io.github.noamcohen48.tap.api.v1.PermissionChoice
import io.github.noamcohen48.tap.api.v1.PermissionPrompt
import io.github.noamcohen48.tap.api.v1.Pinch
import io.github.noamcohen48.tap.api.v1.PinchDirection
import io.github.noamcohen48.tap.api.v1.PressKey
import io.github.noamcohen48.tap.api.v1.Scroll
import io.github.noamcohen48.tap.api.v1.ScrollObservation
import io.github.noamcohen48.tap.api.v1.SetClipboard
import io.github.noamcohen48.tap.api.v1.SetDisplayRotation
import io.github.noamcohen48.tap.api.v1.SetOrientation
import io.github.noamcohen48.tap.api.v1.SetText
import io.github.noamcohen48.tap.api.v1.Snapshot
import io.github.noamcohen48.tap.api.v1.Snapshots
import io.github.noamcohen48.tap.api.v1.StabilitySignal
import io.github.noamcohen48.tap.api.v1.Swipe
import io.github.noamcohen48.tap.api.v1.SystemPanel
import io.github.noamcohen48.tap.api.v1.Tap
import io.github.noamcohen48.tap.api.v1.Toast
import io.github.noamcohen48.tap.api.v1.TypeText
import io.github.noamcohen48.tap.api.v1.UnfreezeRotation
import io.github.noamcohen48.tap.api.v1.WaitAppVisible
import io.github.noamcohen48.tap.api.v1.WaitCount
import io.github.noamcohen48.tap.api.v1.WaitGone
import io.github.noamcohen48.tap.api.v1.WaitReachable
import io.github.noamcohen48.tap.api.v1.WaitStable
import io.github.noamcohen48.tap.api.v1.WaitState
import io.github.noamcohen48.tap.api.v1.WaitPermissionPrompt
import io.github.noamcohen48.tap.api.v1.WaitScreenStable
import io.github.noamcohen48.tap.api.v1.WaitVisible
import io.github.noamcohen48.tap.wire.v1.ArtifactInfo
import io.github.noamcohen48.tap.wire.v1.CaptureEvidence
import io.github.noamcohen48.tap.wire.v1.CaptureScreenshot
import io.github.noamcohen48.tap.wire.v1.CapturedEvidence
import io.github.noamcohen48.tap.wire.v1.Request
import io.github.noamcohen48.tap.wire.v1.Request.BodyCase
import io.github.noamcohen48.tap.wire.v1.Response
import io.github.noamcohen48.tap.wire.v1.SyncBootstrap
import io.github.noamcohen48.tap.wire.v1.SyncPoll
import io.github.noamcohen48.tap.wire.v1.SyncState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OperationsTest {
    @Test
    fun theCatalogueIsTheSchemaCases() {
        val ops = OpCase.entries.filter { it != OpCase.OP_NOT_SET }.map { it.name.lowercase() }
        assertEquals(ops.sorted(), Operations.PUBLIC)
        assertEquals(listOf("capture_evidence", "health", "screenshot", "sync_bootstrap", "sync_poll"), Operations.HOST_INTERNAL)
        assertEquals((Operations.PUBLIC + Operations.HOST_INTERNAL).sorted(), Operations.ALL)
        assertEquals(Operations.ALL.distinct(), Operations.ALL)
        assertTrue("tap" in Operations.PUBLIC && "scroll" in Operations.PUBLIC && "wait_screen_stable" in Operations.PUBLIC)
        assertFalse("scroll_until" in Operations.PUBLIC)
    }

    @Test
    fun samplesCoverEveryOperation() {
        assertEquals(OpCase.entries.toSet() - OpCase.OP_NOT_SET, sampleCommands.values.map { it.opCase }.toSet())
        assertEquals(sampleCommands.keys, sampleCommands.values.map { it.op }.toSet())
        assertEquals(Operations.HOST_INTERNAL.toSet(), sampleRequests.keys)
        sampleRequests.forEach { (name, request) -> assertEquals(name, request.op) }
        assertEquals("unset", Command.getDefaultInstance().op)
        assertEquals("unset", Request.getDefaultInstance().op)
        assertEquals("tap", Requests.of(Commands.tap(Selectors.text("x"))).op)
    }

    @Test
    fun mutationsAreExactlyTheInputCommands() {
        val mutations = setOf(
            "press_key", "tap", "long_tap", "multi_tap", "hold", "tap_outside_panel", "set_text", "type_text", "clear_text", "swipe", "scroll",
            "open_system_panel", "set_orientation", "set_display_rotation", "unfreeze_rotation",
            "dismiss_keyguard", "choose_permission", "double_tap", "drag", "pinch", "fling",
            "hide_keyboard", "perform_ime_action", "set_clipboard", "perform_accessibility_action", "set_progress",
            "set_location", "open_notification", "dismiss_notification",
        )
        sampleCommands.forEach { (name, command) ->
            assertEquals(name in mutations, command.isMutation, name)
            assertEquals(name in mutations, command.toRequest().isMutation, name)
        }
        sampleRequests.values.forEach { assertFalse(it.isMutation, it.op) }
        assertFalse(Command.getDefaultInstance().isMutation)
    }

    @Test
    fun targetSelectorIsTheActedOnSelector() {
        val target = Selectors.text("Row 40")
        val scroll = Commands.scroll(target, Direction.DIR_DOWN)
        assertEquals(target, scroll.targetSelector)
        assertEquals(listOf(target), scroll.selectors)
        assertNull(Commands.deviceInfo().targetSelector)
        assertEquals(emptyList(), Commands.pressKey(KEYCODE_BACK).selectors)
        assertNull(Requests.health().targetSelector)
        assertEquals(target, Requests.of(Commands.tap(target)).targetSelector)
        val targeted = sampleCommands.filterValues { it.targetSelector != null }.keys
        assertEquals(
            sampleCommands.keys - setOf(
                "device_info", "press_key", "type_text", "dump_hierarchy", "wait_app_visible", "wait_screen_stable",
                "open_system_panel", "set_orientation", "set_display_rotation", "unfreeze_rotation",
                "dismiss_keyguard", "wait_permission_prompt", "choose_permission",
                "hide_keyboard", "set_clipboard", "get_clipboard", "await_toast", "read_toast_history", "set_location",
                "await_notification", "list_notifications", "open_notification", "dismiss_notification",
            ),
            targeted,
        )
        val drag = Commands.drag(target, list)
        assertEquals(target, drag.targetSelector)
        assertEquals(listOf(target, list), drag.selectors)
        val other = Selectors.text("Other")
        sampleCommands.forEach { (name, command) ->
            val changed = command.mapInputSelectors { other }
            assertEquals(if (command.isMutation) command.selectors.map { other } else command.selectors, changed.selectors, name)
            assertEquals(command, changed.mapInputSelectors { if (it == other) command.selectors.first() else it }.takeIf { name != "drag" } ?: command, name)
        }
    }

    @Test
    fun optionalArgumentsLeftNullAreAbsentOnTheWire() {
        val swipe = Commands.swipe(Selectors.text("x"), Direction.DIR_UP).swipe
        assertFalse(swipe.hasDistancePercent())
        assertFalse(Commands.scroll(Selectors.text("x"), Direction.DIR_DOWN).scroll.hasDistancePercent())
        val stable = Commands.waitScreenStable(AUT).waitScreenStable
        assertFalse(stable.hasStableForMs())
        assertEquals(StabilitySignal.STABILITY_UNSPECIFIED, stable.signal)
        assertFalse(Commands.tap(Selectors.text("x")).hasTimeoutMs())
    }

    @Test
    fun dispatchCallsTheMatchingHandlerAndWrapsItsResult() {
        val expected =
            mapOf(
                "device_info" to OutcomeCase.DEVICE_INFO,
                "dump_hierarchy" to OutcomeCase.TEXT,
                "exists" to OutcomeCase.BOOL,
                "reachable" to OutcomeCase.BOOL,
                "count" to OutcomeCase.COUNT,
                "snapshot" to OutcomeCase.SNAPSHOT,
                "snapshots" to OutcomeCase.SNAPSHOTS,
                "wait_permission_prompt" to OutcomeCase.PERMISSION_PROMPT,
                "get_clipboard" to OutcomeCase.TEXT,
                "await_toast" to OutcomeCase.TOAST,
                "read_toast_history" to OutcomeCase.TOAST_HISTORY,
                "await_notification" to OutcomeCase.NOTIFICATION,
                "list_notifications" to OutcomeCase.NOTIFICATIONS,
                "tap_outside_panel" to OutcomeCase.OUTSIDE_TOUCH,
            )
        sampleCommands.forEach { (name, command) ->
            val handler = RecordingHandler()
            val response = command.toRequest().dispatch(handler)
            assertEquals(listOf(name), handler.calls, name)
            assertEquals(expected[name] ?: OutcomeCase.DONE, response.result.outcomeCase, name)
            assertEquals(Response.InternalCase.INTERNAL_NOT_SET, response.internalCase, name)
            assertTrue(response.ok, name)
        }
        val handler = RecordingHandler()
        assertEquals(7, Commands.count(Selectors.text("x")).toRequest().dispatch(handler).result.count)
        assertEquals("<hierarchy/>", Commands.dumpHierarchy().toRequest().dispatch(handler).result.text)
        assertEquals(34, Commands.deviceInfo().toRequest().dispatch(handler).result.deviceInfo.apiLevel)
        assertEquals(
            listOf(PermissionChoice.PERMISSION_DENY),
            Commands.waitPermissionPrompt().toRequest().dispatch(handler).result.permissionPrompt.choicesList,
        )
        val flung = Commands.fling(Selectors.text("x"), Direction.DIR_DOWN).toRequest().dispatch(handler).result
        assertTrue(flung.hasDone())
        assertEquals(FLUNG, flung.scrollObservation)
        assertEquals("copied", Commands.getClipboard().toRequest().dispatch(handler).result.text)
        assertEquals("Saved", Commands.awaitToast().toRequest().dispatch(handler).result.toast.text)
        assertEquals("New message", Commands.awaitNotification().toRequest().dispatch(handler).result.notification.title)
        assertEquals(1, Commands.listNotifications().toRequest().dispatch(handler).result.notifications.notificationsCount)
    }

    @Test
    fun dispatchCarriesHostInternalDataBesideDone() {
        val internal =
            mapOf(
                "capture_evidence" to Response.InternalCase.EVIDENCE,
                "health" to Response.InternalCase.INTERNAL_NOT_SET,
                "screenshot" to Response.InternalCase.ARTIFACT,
                "sync_bootstrap" to Response.InternalCase.SYNC,
                "sync_poll" to Response.InternalCase.SYNC,
            )
        sampleRequests.forEach { (name, request) ->
            val handler = RecordingHandler()
            val response = request.dispatch(handler)
            assertEquals(listOf(name), handler.calls)
            assertEquals(OutcomeCase.DONE, response.result.outcomeCase, name)
            assertEquals(internal.getValue(name), response.internalCase, name)
        }
        assertEquals("blob", Requests.screenshot().dispatch(RecordingHandler()).artifact.blobId)
    }

    @Test
    fun dispatchOfAnUnsetOperationIsUnsupported() {
        listOf(Request.getDefaultInstance(), Requests.of(Command.getDefaultInstance())).forEach { request ->
            val handler = RecordingHandler()
            val failure = assertFailsWith<CommandFailure> { request.dispatch(handler) }
            assertEquals(ErrorCode.ERR_UNSUPPORTED, failure.code)
            assertEquals(emptyList(), handler.calls)
        }
    }

    @Test
    fun handlerFailuresPropagate() {
        val failing =
            object : CommandHandler by RecordingHandler() {
                override fun tap(command: Tap): Unit = throw CommandFailure(ErrorCode.ERR_AMBIGUOUS)
            }
        val failure = assertFailsWith<CommandFailure> { Commands.tap(Selectors.text("x")).toRequest().dispatch(failing) }
        assertEquals(ErrorCode.ERR_AMBIGUOUS, failure.code)
    }

    @Test
    fun responsesExposeTheirOutcome() {
        val done = Responses.done(12)
        assertTrue(done.ok)
        assertEquals(12, done.result.durationMs)
        assertNull(done.errorCode)
        assertNull(done.detail)
        assertNull(done.message)

        val failure = Responses.failure(ErrorCode.ERR_ACTION_REJECTED, 5, detail = ErrorDetail.PARTIAL_INPUT, message = "why")
        assertFalse(failure.ok)
        assertEquals(ErrorCode.ERR_ACTION_REJECTED, failure.errorCode)
        assertEquals(ErrorDetail.PARTIAL_INPUT, failure.detail)
        assertEquals("why", failure.message)

        val bare = Responses.failure(ErrorCode.ERR_WAIT_TIMEOUT)
        assertFalse(bare.result.error.hasDetail())
        assertFalse(bare.result.error.hasMessage())
        assertNull(bare.detail)

        assertFalse(Response.getDefaultInstance().ok, "a response without a result is not a success")
        val newerCode = Response.newBuilder().setResult(failure.result.toBuilder().setError(failure.result.error.toBuilder().setCodeValue(999))).build()
        assertEquals(ErrorCode.ERR_UNKNOWN, newerCode.errorCode)
    }

    @Test
    fun decodeFallbacksAreNeverSent() {
        listOf(ErrorCode.ERR_UNSPECIFIED, ErrorCode.ERR_UNKNOWN, ErrorCode.UNRECOGNIZED).forEach { code ->
            assertFailsWith<IllegalArgumentException> { Responses.failure(code) }
        }
    }

    @Test
    fun stampingFillsTheDriverOwnedFields() {
        val stamped = Responses.failure(ErrorCode.ERR_OVERLOADED).stamped(durationMs = 31, requestId = 9, generation = 4)
        assertEquals(31, stamped.result.durationMs)
        assertEquals(9, stamped.result.requestId)
        assertEquals(4, stamped.result.sessionGeneration)
        assertEquals(ErrorCode.ERR_OVERLOADED, stamped.errorCode)
    }

    @Test
    fun envelopeWrapsTheBody() {
        val request = Requests.of(Commands.tap(Selectors.text("x"))).withEnvelope("session", 3, 5_000)
        assertEquals("session", request.sessionId)
        assertEquals(3, request.generation)
        assertEquals(5_000, request.timeoutMs)
        assertEquals(BodyCase.COMMAND, request.bodyCase)
    }

    @Test
    fun parseRequestMapsGarbageToInvalidRequest() {
        val request = Requests.health().withEnvelope("s", 1, 100)
        assertEquals(request, parseRequest(request.toByteArray()))
        val error = assertFailsWith<InvalidCommandException> { parseRequest(byteArrayOf(0x0A, 0x05, 0x01)) }
        assertEquals(ErrorCode.ERR_INVALID_REQUEST, error.code)
        assertFailsWith<ProtocolException> { parsePayload("HELLO", byteArrayOf(0x0A, 0x7F), Request::parseFrom) }
    }

    /** Records which method ran and returns a fixed value per result type. */
    private class RecordingHandler : CommandHandler {
        val calls = mutableListOf<String>()

        private fun <T> record(
            name: String,
            value: T,
        ): T = value.also { calls += name }

        override fun health() = record("health", Unit)

        override fun captureEvidence(command: CaptureEvidence): CapturedEvidence =
            record("capture_evidence", CapturedEvidence.newBuilder().setHierarchyXml("<hierarchy/>").build())

        override fun screenshot(command: CaptureScreenshot): ArtifactInfo = record("screenshot", ArtifactInfo.newBuilder().setBlobId("blob").build())

        override fun syncBootstrap(command: SyncBootstrap): SyncState = record("sync_bootstrap", SyncState.newBuilder().setInitialized(true).build())

        override fun syncPoll(command: SyncPoll): SyncState = record("sync_poll", SyncState.newBuilder().setBusyCount(1).build())

        override fun deviceInfo(command: DeviceInfoQuery): DeviceInfo = record("device_info", DeviceInfo.newBuilder().setApiLevel(34).build())

        override fun pressKey(command: PressKey) = record("press_key", Unit)

        override fun dumpHierarchy(command: DumpHierarchy): String = record("dump_hierarchy", "<hierarchy/>")

        override fun exists(command: Exists): Boolean = record("exists", true)

        override fun count(command: Count): Int = record("count", 7)

        override fun snapshot(command: Snapshot): ElementSnapshot = record("snapshot", ElementSnapshot.newBuilder().setText("x").build())

        override fun snapshots(command: Snapshots): ElementSnapshotList = record("snapshots", ElementSnapshotList.getDefaultInstance())

        override fun reachable(command: Reachable): Boolean = record("reachable", true)

        override fun waitReachable(command: WaitReachable) = record("wait_reachable", Unit)

        override fun waitVisible(command: WaitVisible) = record("wait_visible", Unit)

        override fun waitGone(command: WaitGone) = record("wait_gone", Unit)

        override fun waitCount(command: WaitCount) = record("wait_count", Unit)

        override fun waitStable(command: WaitStable) = record("wait_stable", Unit)

        override fun waitState(command: WaitState) = record("wait_state", Unit)

        override fun waitAppVisible(command: WaitAppVisible) = record("wait_app_visible", Unit)

        override fun waitScreenStable(command: WaitScreenStable) = record("wait_screen_stable", Unit)

        override fun tap(command: Tap) = record("tap", Unit)

        override fun longTap(command: LongTap) = record("long_tap", Unit)

        override fun multiTap(command: MultiTap) = record("multi_tap", Unit)

        override fun hold(command: TimedPress) = record("hold", Unit)

        override fun tapOutsidePanel(command: TapOutsidePanel): OutsideTouch =
            record("tap_outside_panel", OutsideTouch.newBuilder().setX(540).setY(1519).setPanel("window [28,943][1052,1456], below").build())

        override fun setText(command: SetText) = record("set_text", Unit)

        override fun typeText(command: TypeText) = record("type_text", Unit)

        override fun clearText(command: ClearText) = record("clear_text", Unit)

        override fun swipe(command: Swipe) = record("swipe", Unit)

        override fun scroll(command: Scroll) = record("scroll", Unit)

        override fun openSystemPanel(command: OpenSystemPanel) = record("open_system_panel", Unit)

        override fun setOrientation(command: SetOrientation) = record("set_orientation", Unit)

        override fun setDisplayRotation(command: SetDisplayRotation) = record("set_display_rotation", Unit)

        override fun unfreezeRotation(command: UnfreezeRotation) = record("unfreeze_rotation", Unit)

        override fun doubleTap(command: DoubleTap) = record("double_tap", Unit)

        override fun drag(command: Drag) = record("drag", Unit)

        override fun pinch(command: Pinch) = record("pinch", Unit)

        override fun fling(command: Fling): ScrollObservation = record("fling", FLUNG)

        override fun dismissKeyguard(command: DismissKeyguard) = record("dismiss_keyguard", Unit)

        override fun waitPermissionPrompt(command: WaitPermissionPrompt): PermissionPrompt =
            record("wait_permission_prompt", PermissionPrompt.newBuilder().addChoices(PermissionChoice.PERMISSION_DENY).build())

        override fun choosePermission(command: ChoosePermission) = record("choose_permission", Unit)

        override fun hideKeyboard(command: HideKeyboard) = record("hide_keyboard", Unit)

        override fun performImeAction(command: PerformImeAction) = record("perform_ime_action", Unit)

        override fun performAccessibilityAction(command: PerformAccessibilityAction) = record("perform_accessibility_action", Unit)

        override fun setProgress(command: SetProgress) = record("set_progress", Unit)

        override fun setLocation(command: SetLocation) = record("set_location", Unit)

        override fun setClipboard(command: SetClipboard) = record("set_clipboard", Unit)

        override fun getClipboard(command: GetClipboard): String = record("get_clipboard", "copied")

        override fun awaitToast(command: AwaitToast): Toast = record("await_toast", Toast.newBuilder().setText("Saved").setPackageName(AUT).build())

        override fun readToastHistory(command: ReadToastHistory): ToastHistory = record("read_toast_history", ToastHistory.getDefaultInstance())

        override fun awaitNotification(command: AwaitNotification): DeviceNotification = record("await_notification", notification)

        override fun listNotifications(command: ListNotifications): NotificationList =
            record("list_notifications", NotificationList.newBuilder().addNotifications(notification).build())

        override fun openNotification(command: OpenNotification) = record("open_notification", Unit)

        override fun dismissNotification(command: DismissNotification) = record("dismiss_notification", Unit)

        private val notification = DeviceNotification.newBuilder().setPackageName(AUT).setTitle("New message").build()
    }

    companion object {
        private val button = Selectors.androidResource(AUT, "login")
        private val list = Selectors.androidResource(AUT, "list")

        private val FLUNG =
            ScrollObservation
                .newBuilder()
                .setMovement(ScrollObservation.Movement.MOVEMENT_MOVED)
                .setEdge(ScrollObservation.Edge.EDGE_REACHED)
                .build()

        /** One valid command per public operation, keyed by its protocol name. */
        val sampleCommands: Map<String, Command> =
            mapOf(
                "device_info" to Commands.deviceInfo(),
                "press_key" to Commands.pressKey(KEYCODE_ENTER),
                "dump_hierarchy" to Commands.dumpHierarchy(),
                "exists" to Commands.exists(Selectors.text("Sign in")),
                "count" to Commands.count(Selectors.text("Row", MatchMode.MATCH_STARTS_WITH)),
                "snapshot" to Commands.snapshot(Selectors.of(Nodes.resource("status"))),
                "snapshots" to Commands.snapshots(Selectors.of(Nodes.resource("title"))),
                "reachable" to Commands.reachable(button),
                "wait_reachable" to Commands.waitReachable(button),
                "wait_visible" to Commands.waitVisible(Selectors.text("Welcome")),
                "wait_gone" to Commands.waitGone(Selectors.resource("spinner")),
                "wait_count" to Command.newBuilder().setWaitCount(WaitCount.newBuilder().setSelector(button).setExpected(2)).build(),
                "wait_state" to Commands.waitState(button, Nodes.flag(NodeFlag.FLAG_ENABLED)),
                "wait_stable" to Command.newBuilder().setWaitStable(
                    WaitStable.newBuilder().setStableForMs(200).setGone(WaitGone.newBuilder().setSelector(button)),
                ).build(),
                "wait_app_visible" to Commands.waitAppVisible(AUT),
                "wait_screen_stable" to Commands.waitScreenStable(AUT, stableForMs = 750, signal = StabilitySignal.STABILITY_PIXELS),
                "tap" to Commands.tap(button),
                "long_tap" to Commands.longTap(Selectors.contentDescription("More")),
                "multi_tap" to Commands.multiTap(button, 3),
                "hold" to Commands.hold(button, 2_000),
                "tap_outside_panel" to Commands.tapOutsidePanel(Selectors.text("Settings title")),
                "set_text" to Commands.setText(button, "user@example.com"),
                "type_text" to Commands.typeText("typed"),
                "clear_text" to Commands.clearText(button),
                "swipe" to Commands.swipe(list, Direction.DIR_LEFT, distancePercent = 60),
                "scroll" to Commands.scroll(list, Direction.DIR_DOWN),
                "open_system_panel" to Commands.openSystemPanel(SystemPanel.SYSTEM_PANEL_NOTIFICATIONS),
                "set_orientation" to Commands.setOrientation(Orientation.ORIENTATION_LANDSCAPE),
                "set_display_rotation" to Commands.setDisplayRotation(DisplayRotation.DISPLAY_ROTATION_RIGHT),
                "unfreeze_rotation" to Commands.unfreezeRotation(),
                "dismiss_keyguard" to Commands.dismissKeyguard(),
                "wait_permission_prompt" to Commands.waitPermissionPrompt(),
                "choose_permission" to Commands.choosePermission(PermissionChoice.PERMISSION_ALLOW_FOREGROUND_ONLY),
                "double_tap" to Commands.doubleTap(button),
                "drag" to Commands.drag(Selectors.text("Card"), list),
                "pinch" to Commands.pinch(Selectors.resource("map"), PinchDirection.PINCH_OPEN, percent = 50),
                "fling" to Commands.fling(list, Direction.DIR_DOWN),
                "hide_keyboard" to Commands.hideKeyboard(),
                "perform_ime_action" to Commands.performImeAction(Selectors.androidResource(AUT, "search")),
                "set_clipboard" to Commands.setClipboard("copied"),
                "get_clipboard" to Commands.getClipboard(),
                "await_toast" to Commands.awaitToast("Saved", MatchMode.MATCH_CONTAINS),
                "read_toast_history" to Commands.readToastHistory(7, "stream"),
                "perform_accessibility_action" to Commands.performAccessibilityAction(button, StandardAction.A11Y_EXPAND),
                "set_progress" to Commands.setProgress(Selectors.resource("volume"), 40f),
                "set_location" to Commands.setLocation(48.8584, 2.2945),
                "await_notification" to Commands.awaitNotification(Commands.notificationMatch(AUT, title = "New message")),
                "list_notifications" to Commands.listNotifications(),
                "open_notification" to Commands.openNotification(Commands.notificationMatch(AUT), action = "Reply"),
                "dismiss_notification" to Commands.dismissNotification(Commands.notificationMatch(text = "Sync", mode = MatchMode.MATCH_CONTAINS)),
            )

        /** One valid request per host-internal operation. */
        val sampleRequests: Map<String, Request> =
            mapOf(
                "capture_evidence" to Requests.captureEvidence(7, 2_000, image = true),
                "health" to Requests.health(),
                "screenshot" to Requests.screenshot(),
                "sync_bootstrap" to Requests.syncBootstrap(4242, "1234567", AUT, AUTHORITY),
                "sync_poll" to Requests.syncPoll(4242, "1234567", "5b4c2f4e-0a8d-4d2a-9d63-7a0c9f5f6f01", "session-identity", AUT, AUTHORITY),
            )
    }
}
