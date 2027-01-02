package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.CommandResult
import io.github.noamcohen48.tap.api.v1.Direction
import io.github.noamcohen48.tap.api.v1.Done
import io.github.noamcohen48.tap.api.v1.ElementSnapshot
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.FailureReason
import io.github.noamcohen48.tap.api.v1.OutsideTouch
import io.github.noamcohen48.tap.api.v1.SystemPanel
import java.nio.file.Files
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import io.github.noamcohen48.tap.api.v1.CommandEvidence as CommandEvidenceProto
import io.github.noamcohen48.tap.api.v1.Error as ErrorProto
import io.github.noamcohen48.tap.api.v1.InputOutcome as InputOutcomeProto

class DeviceCommandsTest : TapClientFixture() {
    @Test
    fun `Android intents cross the SDK transport with the attachment identity`() = runBlocking<Unit> {
        withDevice { device ->
            val result = device.android.startIntentActivity(
                AndroidIntent(dataUri = "content://fixture/item", extras = mapOf("text" to "payload")),
            )
            assertEquals(AndroidComponent("test.app", "test.app.Entry"), result.activity)
        }
    }

    @Test
    fun `app usage reads keep what Android left out apart from zero`() = runBlocking<Unit> {
        withDevice { device ->
            assertEquals(
                AndroidAudioUsage(emptyList(), emptyList(), listOf(AndroidAudioFocus("GAIN", null))),
                device.android.audioUsage("test.app"),
            )
            assertEquals(
                listOf(AndroidLocationRequest("gps", 0, null, false, "test.app")),
                device.android.listLocationRequests("test.app"),
            )
        }
    }

    @Test
    fun `fragment stack maps absent managers, tags and children to null`() = runBlocking<Unit> {
        withDevice { device ->
            val (top, unloaded) = device.android.fragmentStack("test.app")
            val fragment = checkNotNull(top.fragmentManager).fragments.single()
            assertEquals("HomeFragment", fragment.className)
            assertEquals(listOf<Any?>(null, null), listOf(fragment.tag, fragment.children))
            assertEquals(listOf(FragmentBackStackEntry("home", emptyList())), top.fragmentManager?.backStack)
            assertEquals(null, unloaded.fragmentManager)
        }
    }

    @Test
    fun `capabilities names the owner and attachment without Execute and rejects after detach`() =
        runBlocking<Unit> {
            val connection = client().connect("capabilities")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    val entries = device.capabilities()
                    assertEquals(CapabilityStatus.UNKNOWN, entries[Capability.APP_SET_LOCALES].status)
                    assertEquals(connection.id, fakeDevices.capabilityRequests.single().clientConnectionId)
                    assertEquals(device.attachedDeviceId, fakeDevices.capabilityRequests.single().attachedDeviceId)
                    assertEquals(0, fakeDevices.executeCalls.get())
                    device.detach()
                    assertFailsWith<TapUsageException> { device.capabilities() }
                    assertEquals(1, fakeDevices.capabilityRequests.size)
                }
            } finally {
                connection.close()
            }
        }

    @Test
    fun `capture keeps the parts it got and records why the others are missing`() {
        runBlocking {
            fakeDevices.executeResponder = { request ->
                when {
                    request.command.hasDeviceInfo() -> {
                        CommandResult
                            .newBuilder()
                            .setDeviceInfo(
                                io.github.noamcohen48.tap.api.v1.DeviceInfo
                                    .newBuilder()
                                    .setApiLevel(34),
                            ).build()
                    }

                    request.command.hasDumpHierarchy() -> {
                        CommandResult
                            .newBuilder()
                            .setError(
                                io.github.noamcohen48.tap.api.v1.Error
                                    .newBuilder()
                                    .setCode(ErrorCode.ERR_DRIVER_UNHEALTHY),
                            ).build()
                    }

                    else -> {
                        null
                    }
                }
            }
            val dir = Files.createTempDirectory("tap-capture-test")
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        val capture = device.capture()
                        assertEquals(34, capture.info?.apiLevel)
                        assertEquals(null, capture.hierarchy)
                        // Nothing crashed: no crashes part.
                        assertEquals(
                            listOf(
                                Capture.SCREENSHOT,
                                Capture.DEVICE_INFO,
                                Capture.DRIVER_LOG,
                                Capture.LOGCAT,
                                Capture.ACTIVITIES,
                                Capture.WINDOWS,
                            ),
                            capture.artifacts.keys.toList(),
                        )
                        assertEquals(setOf(Capture.HIERARCHY), capture.failures.keys)
                        assertEquals(
                            ErrorCode.ERR_DRIVER_UNHEALTHY.toModel(),
                            assertIs<CommandException>(capture.failures[Capture.HIERARCHY]).code,
                        )
                        val saved = capture.saveTo(dir, "main-emulator-5554").map { it.fileName.toString() }
                        assertEquals(
                            listOf(
                                "main-emulator-5554.screenshot.png",
                                "main-emulator-5554.device-info.json",
                                "main-emulator-5554.driver-log.txt",
                                "main-emulator-5554.logcat.txt",
                                "main-emulator-5554.activities.txt",
                                "main-emulator-5554.windows.txt",
                            ),
                            saved,
                        )
                        fakeDevices.deviceLogs =
                            fakeDevices.deviceLogs
                                .toBuilder()
                                .setCrashes("E AndroidRuntime: FATAL EXCEPTION: main")
                                .build()
                        val logs = device.deviceLogs()
                        assertEquals("E AndroidRuntime: FATAL EXCEPTION: main", logs.crashes)
                        assertEquals(
                            listOf(Capture.LOGCAT, Capture.CRASHES, Capture.ACTIVITIES, Capture.WINDOWS),
                            logs.artifacts.keys.toList(),
                        )
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                fakeDevices.executeResponder = null
                connection.close()
            }
        }
    }

    @Test
    fun `every command carries the timeout and one deadline policy`() {
        runBlocking {
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554", Timeouts(action = 3.seconds, wait = 7.seconds))
                    device.info()
                    device.app("com.test").awaitVisible()
                    device.execute(
                        timeout = 2.seconds,
                    ) {
                        deviceInfo =
                            io.github.noamcohen48.tap.api.v1.DeviceInfoQuery
                                .getDefaultInstance()
                    }
                    assertEquals(listOf(3_000L, 7_000L, 2_000L), fakeDevices.executeRequests.map { it.command.timeoutMs })
                    device.detach()
                }
            } finally {
                connection.close()
            }
        }
    }

    /** Runs [call] against a fake whose every Execute fails with [code]; returns what it threw. */
    @Test
    fun `an app binds its package into the selector and the screen binds none`() {
        runBlocking {
            fakeDevices.executeResponder = { request ->
                if (request.command.hasExists()) CommandResult.newBuilder().setBool(true).build() else null
            }
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        device.app("com.test").element(text("OK")).exists()
                        device.screen.element(text("OK")).exists()
                        val (inApp, onScreen) =
                            fakeDevices.executeRequests
                                .map { it.command }
                                .filter { it.hasExists() }
                                .map { it.exists.selector }
                        assertEquals(text("OK").inPackage("com.test").proto, inApp)
                        assertEquals(text("OK").proto, onScreen)
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                fakeDevices.executeResponder = null
                connection.close()
            }
        }
    }

    @Test
    fun `openNotifications and openQuickSettings send the system panel command`() {
        runBlocking {
            fakeDevices.executeResponder = { request ->
                if (request.command.hasOpenSystemPanel()) CommandResult.newBuilder().setDone(Done.getDefaultInstance()).build() else null
            }
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        device.openNotifications()
                        device.openQuickSettings()
                        val panels =
                            fakeDevices.executeRequests
                                .map { it.command }
                                .filter { it.hasOpenSystemPanel() }
                                .map { it.openSystemPanel.panel }
                        assertEquals(listOf(SystemPanel.SYSTEM_PANEL_NOTIFICATIONS, SystemPanel.SYSTEM_PANEL_QUICK_SETTINGS), panels)
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                fakeDevices.executeResponder = null
                connection.close()
            }
        }
    }

    @Test
    fun `rotation methods send one typed mutation each`() {
        runBlocking {
            fakeDevices.executeResponder = { request ->
                if (request.command.opCase in
                    setOf(
                        Command.OpCase.SET_ORIENTATION,
                        Command.OpCase.SET_DISPLAY_ROTATION,
                        Command.OpCase.UNFREEZE_ROTATION,
                    )
                ) {
                    CommandResult.newBuilder().setDone(Done.getDefaultInstance()).build()
                } else {
                    null
                }
            }
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        device.setOrientation(Orientation.LANDSCAPE)
                        device.setDisplayRotation(DisplayRotation.UPSIDE_DOWN)
                        device.unfreezeRotation()
                        val commands =
                            fakeDevices.executeRequests.map { it.command }.filter {
                                it.opCase in
                                    setOf(
                                        Command.OpCase.SET_ORIENTATION,
                                        Command.OpCase.SET_DISPLAY_ROTATION,
                                        Command.OpCase.UNFREEZE_ROTATION,
                                    )
                            }
                        assertEquals(
                            listOf(
                                Command.OpCase.SET_ORIENTATION,
                                Command.OpCase.SET_DISPLAY_ROTATION,
                                Command.OpCase.UNFREEZE_ROTATION,
                            ),
                            commands.map { it.opCase },
                        )
                        assertEquals(
                            io.github.noamcohen48.tap.api.v1.Orientation.ORIENTATION_LANDSCAPE,
                            commands[0].setOrientation.orientation,
                        )
                        assertEquals(
                            io.github.noamcohen48.tap.api.v1.DisplayRotation.DISPLAY_ROTATION_UPSIDE_DOWN,
                            commands[1].setDisplayRotation.rotation,
                        )
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                fakeDevices.executeResponder = null
                connection.close()
            }
        }
    }

    @Test
    fun `counted taps and timed presses are single bounded commands`() =
        runBlocking<Unit> {
            fakeDevices.executeResponder = { CommandResult.newBuilder().setDone(Done.getDefaultInstance()).build() }
            val connection = client().connect("timed-touch")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        val element = device.screen.element(res("target"))
                        element.tap(2.seconds)
                        element.longTap(2.seconds)
                        val legacy =
                            fakeDevices.executeRequests.map { it.command }.filter {
                                it.opCase == Command.OpCase.TAP || it.opCase == Command.OpCase.LONG_TAP
                            }
                        assertEquals(listOf(Command.OpCase.TAP, Command.OpCase.LONG_TAP), legacy.map { it.opCase })
                        assertTrue(legacy.all { it.timeoutMs == 2000L })
                        element.tripleTap()
                        element.tap(count = 7, interval = 200.milliseconds)
                        element.longTap(duration = 2500.milliseconds, timeout = 4.seconds)
                        val commands =
                            fakeDevices.executeRequests.map { it.command }.filter {
                                it.opCase == Command.OpCase.MULTI_TAP || it.opCase == Command.OpCase.HOLD
                            }
                        assertEquals(3, commands.size)
                        assertEquals(3, commands[0].multiTap.count)
                        assertEquals(100L, commands[0].multiTap.intervalMs)
                        assertEquals(7, commands[1].multiTap.count)
                        assertEquals(200L, commands[1].multiTap.intervalMs)
                        assertEquals(2500L, commands[2].hold.durationMs)
                        assertEquals(4000L, commands[2].timeoutMs)
                        assertEquals(res("target").proto, commands[2].hold.selector)
                        val before = fakeDevices.executeRequests.size
                        assertFailsWith<IllegalArgumentException> { element.tap(count = 0) }
                        assertFailsWith<IllegalArgumentException> { element.tap(count = 101) }
                        assertFailsWith<IllegalArgumentException> { element.tap(count = 1, interval = 39.milliseconds) }
                        assertFailsWith<IllegalArgumentException> { element.tap(count = 100, interval = 1.seconds) }
                        assertFailsWith<IllegalArgumentException> { element.longTap(duration = 0.milliseconds) }
                        assertFailsWith<IllegalArgumentException> { element.longTap(duration = 31.seconds) }
                        assertEquals(before, fakeDevices.executeRequests.size)
                        device.pressKey(25)
                        device.pressKey(Keys.VOLUME_DOWN, count = 2, interval = 300.milliseconds)
                        device.longPressKey(25, duration = 2.seconds)
                        device.longPressKey(26)
                        val keys = fakeDevices.executeRequests.map { it.command }.filter { it.opCase == Command.OpCase.PRESS_KEY }
                        assertEquals(listOf(false, false, false, true), keys.map { it.pressKey.longPress })
                        assertFalse(keys[0].pressKey.hasCount() || keys[0].pressKey.hasDurationMs())
                        assertEquals(2 to 300L, keys[1].pressKey.count to keys[1].pressKey.intervalMs)
                        assertEquals(2000L, keys[2].pressKey.durationMs)
                        assertTrue(keys[2].timeoutMs > 2000L, "the default timeout covers the hold")
                        val sent = fakeDevices.executeRequests.size
                        assertFailsWith<IllegalArgumentException> { device.pressKey(25, count = 0) }
                        assertFailsWith<IllegalArgumentException> { device.longPressKey(25, duration = 31.seconds) }
                        assertFailsWith<IllegalArgumentException> { device.longPressKey(25, duration = 1.seconds, count = 100) }
                        // A long press counts at its worst case (1500 ms): twenty do not fit in 30 s.
                        assertFailsWith<IllegalArgumentException> { device.longPressKey(25, count = 20) }
                        assertEquals(sent, fakeDevices.executeRequests.size)
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                connection.close()
            }
        }

    @Test
    fun `tapOutsidePanel sends one command naming the panel's node`() =
        runBlocking<Unit> {
            fakeDevices.executeResponder = {
                CommandResult.newBuilder().setOutsideTouch(OutsideTouch.newBuilder().setX(540).setY(1519).setPanel("window [28,943][1052,1456], below")).build()
            }
            val connection = client().connect("tap-outside")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        device.screen.element(text("Dialog title")).tapOutsidePanel()
                        device.screen.element(res("dropdown")).tapOutsidePanel(timeout = 3.seconds, allowReachBelow = true)
                        val commands = fakeDevices.executeRequests.map { it.command }.filter { it.opCase == Command.OpCase.TAP_OUTSIDE_PANEL }
                        assertEquals(2, commands.size)
                        assertEquals(text("Dialog title").proto, commands[0].tapOutsidePanel.selector)
                        assertFalse(commands[0].tapOutsidePanel.allowReachBelow)
                        assertTrue(commands[1].tapOutsidePanel.allowReachBelow)
                        assertEquals(3000L, commands[1].timeoutMs)
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                connection.close()
            }
        }

    @Test
    fun `screen, permission and gesture methods send their typed commands`() {
        runBlocking {
            val sent =
                setOf(
                    Command.OpCase.PRESS_KEY,
                    Command.OpCase.DISMISS_KEYGUARD,
                    Command.OpCase.WAIT_PERMISSION_PROMPT,
                    Command.OpCase.CHOOSE_PERMISSION,
                    Command.OpCase.DOUBLE_TAP,
                    Command.OpCase.DRAG,
                    Command.OpCase.PINCH,
                    Command.OpCase.FLING,
                )
            fakeDevices.executeResponder = { request ->
                when (request.command.opCase) {
                    Command.OpCase.WAIT_PERMISSION_PROMPT -> {
                        CommandResult
                            .newBuilder()
                            .setPermissionPrompt(
                                io.github.noamcohen48.tap.api.v1.PermissionPrompt
                                    .newBuilder()
                                    .setPackageName("com.android.permissioncontroller")
                                    .addChoices(io.github.noamcohen48.tap.api.v1.PermissionChoice.PERMISSION_ALLOW_FOREGROUND_ONLY)
                                    .addChoices(io.github.noamcohen48.tap.api.v1.PermissionChoice.PERMISSION_DENY),
                            ).build()
                    }

                    Command.OpCase.FLING -> {
                        CommandResult
                            .newBuilder()
                            .setDone(Done.getDefaultInstance())
                            .setScrollObservation(
                                io.github.noamcohen48.tap.api.v1.ScrollObservation
                                    .newBuilder()
                                    .setMovementValue(1)
                                    .setEdgeValue(2),
                            ).build()
                    }

                    in sent -> {
                        CommandResult.newBuilder().setDone(Done.getDefaultInstance()).build()
                    }

                    else -> {
                        null
                    }
                }
            }
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        device.wake()
                        device.sleep()
                        device.dismissKeyguard()
                        val prompt = device.awaitPermissionPrompt()
                        assertEquals(
                            PermissionPrompt(
                                "com.android.permissioncontroller",
                                listOf(PermissionChoice.ALLOW_FOREGROUND_ONLY, PermissionChoice.DENY),
                            ),
                            prompt,
                        )
                        device.choosePermission(PermissionChoice.DENY_AND_DONT_ASK_AGAIN)
                        val card = device.screen.element(res("card"))
                        card.doubleTap()
                        card.dragTo(res("bin"))
                        card.pinchOpen()
                        card.pinchClose(percent = 40)
                        val flung = card.fling(io.github.noamcohen48.tap.sdk.Direction.DOWN)
                        assertEquals(ScrollResult(Movement.MOVED, ScrollEdge.NOT_REACHED), flung)
                        assertEquals(true, flung.canScrollMore)
                        assertEquals(false, ScrollResult(edge = ScrollEdge.REACHED).canScrollMore)
                        assertEquals(null, ScrollResult().canScrollMore)
                        val commands = fakeDevices.executeRequests.map { it.command }.filter { it.opCase in sent }
                        assertEquals(
                            listOf(
                                Command.OpCase.PRESS_KEY,
                                Command.OpCase.PRESS_KEY,
                                Command.OpCase.DISMISS_KEYGUARD,
                                Command.OpCase.WAIT_PERMISSION_PROMPT,
                                Command.OpCase.CHOOSE_PERMISSION,
                                Command.OpCase.DOUBLE_TAP,
                                Command.OpCase.DRAG,
                                Command.OpCase.PINCH,
                                Command.OpCase.PINCH,
                                Command.OpCase.FLING,
                            ),
                            commands.map { it.opCase },
                        )
                        assertEquals(listOf(224, 223), commands.take(2).map { it.pressKey.keyCode })
                        assertEquals(
                            io.github.noamcohen48.tap.api.v1.PermissionChoice.PERMISSION_DENY_AND_DONT_ASK_AGAIN,
                            commands[4].choosePermission.choice,
                        )
                        assertEquals(res("card").proto, commands[6].drag.selector)
                        assertEquals(res("bin").proto, commands[6].drag.target)
                        assertEquals(
                            listOf(
                                io.github.noamcohen48.tap.api.v1.PinchDirection.PINCH_OPEN to 80,
                                io.github.noamcohen48.tap.api.v1.PinchDirection.PINCH_CLOSE to 40,
                            ),
                            commands.slice(7..8).map { it.pinch.direction to it.pinch.percent },
                        )
                        assertEquals(Direction.DIR_DOWN, commands[9].fling.direction)
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                fakeDevices.executeResponder = null
                connection.close()
            }
        }
    }

    @Test
    fun `keyboard, clipboard and toast methods send their typed commands`() {
        runBlocking {
            fakeDevices.executeResponder = { request ->
                val result = CommandResult.newBuilder()
                when (request.command.opCase) {
                    Command.OpCase.GET_CLIPBOARD -> {
                        result.setText("copied").build()
                    }

                    Command.OpCase.AWAIT_TOAST -> {
                        result
                            .setToast(
                                io.github.noamcohen48.tap.api.v1.Toast
                                    .newBuilder()
                                    .setText("Saved")
                                    .setPackageName("com.test"),
                            ).build()
                    }

                    Command.OpCase.DEVICE_INFO -> {
                        result
                            .setDeviceInfo(
                                io.github.noamcohen48.tap.api.v1.DeviceInfo
                                    .newBuilder()
                                    .setApiLevel(34)
                                    .setKeyboardShown(true),
                            ).build()
                    }

                    Command.OpCase.HIDE_KEYBOARD, Command.OpCase.PERFORM_IME_ACTION, Command.OpCase.SET_CLIPBOARD -> {
                        result.setDone(Done.getDefaultInstance()).build()
                    }

                    else -> {
                        null
                    }
                }
            }
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        assertTrue(device.keyboardShown())
                        device.hideKeyboard()
                        device.screen.element(res("search")).imeAction()
                        device.setClipboard("hello")
                        assertEquals("copied", device.clipboard())
                        assertEquals(Toast("Saved", "com.test"), device.awaitToast())
                        device.app("com.test").awaitToast("Sav", MatchMode.STARTS_WITH)
                        device.awaitToast(packageName = "com.android.systemui")
                        device.app("com.test").awaitToast("SAVED", ignoreCase = true)
                        val commands = fakeDevices.executeRequests.map { it.command }
                        val toasts = commands.filter { it.hasAwaitToast() }.map { it.awaitToast }
                        assertEquals(4, toasts.size)
                        assertEquals(listOf(false, false, false, true), toasts.map { it.ignoreCase })
                        assertFalse(toasts[0].hasText())
                        assertEquals(io.github.noamcohen48.tap.api.v1.MatchMode.MATCH_UNSPECIFIED, toasts[0].mode)
                        assertFalse(toasts[0].hasPackageName())
                        assertEquals("Sav", toasts[1].text)
                        assertEquals(io.github.noamcohen48.tap.api.v1.MatchMode.MATCH_STARTS_WITH, toasts[1].mode)
                        assertEquals("com.test", toasts[1].packageName)
                        assertEquals("com.android.systemui", toasts[2].packageName)
                        assertEquals(res("search").proto, commands.single { it.hasPerformImeAction() }.performImeAction.selector)
                        assertEquals("hello", commands.single { it.hasSetClipboard() }.setClipboard.text)
                        assertTrue(commands.any { it.hasHideKeyboard() } && commands.any { it.hasGetClipboard() })
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                fakeDevices.executeResponder = null
                connection.close()
            }
        }
    }

    @Test
    fun `accessibility actions, progress and location accuracy send their typed commands`() {
        runBlocking {
            fakeDevices.executeResponder = { request ->
                val result = CommandResult.newBuilder()
                when (request.command.opCase) {
                    Command.OpCase.SNAPSHOT -> {
                        result
                            .setSnapshot(
                                io.github.noamcohen48.tap.api.v1.ElementSnapshot
                                    .newBuilder()
                                    .addActions(io.github.noamcohen48.tap.api.v1.StandardAction.A11Y_COLLAPSE)
                                    .addActionsValue(999)
                                    .addCustomActions("Archive")
                                    .setWeb(true)
                                    .setRange(
                                        io.github.noamcohen48.tap.api.v1.Range
                                            .newBuilder()
                                            .setType(io.github.noamcohen48.tap.api.v1.RangeType.RANGE_INT)
                                            .setMax(100f)
                                            .setCurrent(20f),
                                    ),
                            ).build()
                    }

                    Command.OpCase.PERFORM_ACCESSIBILITY_ACTION, Command.OpCase.SET_PROGRESS, Command.OpCase.CHOOSE_PERMISSION -> {
                        result.setDone(Done.getDefaultInstance()).build()
                    }

                    else -> {
                        null
                    }
                }
            }
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        val card = device.screen.element(res("card"))
                        val snapshot = card.snapshot()
                        assertEquals(listOf(StandardAction.COLLAPSE), snapshot.actions)
                        assertEquals(listOf("Archive"), snapshot.customActions)
                        assertTrue(snapshot.web)
                        assertEquals(Range(RangeType.INT, 0f, 100f, 20f), snapshot.range)
                        card.performAction(StandardAction.EXPAND)
                        card.performCustomAction("Archive")
                        card.setProgress(55f)
                        assertFailsWith<IllegalArgumentException> { card.setProgress(Float.NaN) }
                        device.choosePermission(PermissionChoice.ALLOW_FOREGROUND_ONLY, LocationAccuracy.APPROXIMATE)
                        val commands = fakeDevices.executeRequests.map { it.command }
                        val (standard, custom) =
                            commands
                                .filter {
                                    it.hasPerformAccessibilityAction()
                                }.map { it.performAccessibilityAction }
                        assertEquals(io.github.noamcohen48.tap.api.v1.StandardAction.A11Y_EXPAND, standard.standard)
                        assertEquals(res("card").proto, standard.selector)
                        assertEquals("Archive", custom.custom)
                        assertEquals(55f, commands.single { it.hasSetProgress() }.setProgress.value)
                        assertEquals(
                            io.github.noamcohen48.tap.api.v1.LocationAccuracy.LOCATION_APPROXIMATE,
                            commands.single { it.hasChoosePermission() }.choosePermission.accuracy,
                        )
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                fakeDevices.executeResponder = null
                connection.close()
            }
        }
    }

    @Test
    fun `notifications are matched, listed, opened and dismissed through Execute`() {
        runBlocking {
            val message =
                io.github.noamcohen48.tap.api.v1.DeviceNotification
                    .newBuilder()
                    .setPackageName("com.test")
                    .setTitle("New message")
                    .addActions("Reply")
                    .setClearable(true)
                    .setPostedAtMs(1_790_000_000_000)
                    .build()
            fakeDevices.executeResponder = { request ->
                val result = CommandResult.newBuilder()
                when (request.command.opCase) {
                    Command.OpCase.AWAIT_NOTIFICATION -> {
                        result.setNotification(message).build()
                    }

                    Command.OpCase.LIST_NOTIFICATIONS -> {
                        result
                            .setNotifications(
                                io.github.noamcohen48.tap.api.v1.NotificationList
                                    .newBuilder()
                                    .addNotifications(message),
                            ).build()
                    }

                    Command.OpCase.OPEN_NOTIFICATION, Command.OpCase.DISMISS_NOTIFICATION -> {
                        result.setDone(Done.getDefaultInstance()).build()
                    }

                    else -> {
                        null
                    }
                }
            }
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        val expected =
                            Notification(
                                "com.test",
                                "New message",
                                null,
                                listOf("Reply"),
                                true,
                                java.time.Instant.ofEpochMilli(1_790_000_000_000),
                            )
                        assertEquals(expected, device.app("com.test").awaitNotification("New", mode = MatchMode.STARTS_WITH, ignoreCase = true))
                        assertEquals(listOf(expected), device.notifications())
                        device.openNotification(title = "New message", action = "Reply")
                        device.dismissNotification(text = "Sync", packageName = "android")
                        val commands = fakeDevices.executeRequests.map { it.command }
                        val awaited = commands.single { it.hasAwaitNotification() }.awaitNotification.match
                        assertEquals("New", awaited.title)
                        assertEquals(io.github.noamcohen48.tap.api.v1.MatchMode.MATCH_STARTS_WITH, awaited.mode)
                        assertEquals("com.test", awaited.packageName)
                        assertTrue(awaited.ignoreCase)
                        assertFalse(awaited.hasText())
                        val opened = commands.single { it.hasOpenNotification() }.openNotification
                        assertEquals("Reply", opened.action)
                        assertFalse(opened.match.hasPackageName())
                        assertFalse(opened.match.ignoreCase)
                        val dismissed = commands.single { it.hasDismissNotification() }.dismissNotification.match
                        assertEquals("Sync", dismissed.text)
                        assertEquals("android", dismissed.packageName)
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                fakeDevices.executeResponder = null
                connection.close()
            }
        }
    }

    @Test
    fun `foreground, background and openLink reach the app service`() {
        runBlocking {
            fakeDevices.executeResponder = { request ->
                if (request.command.hasPressKey()) CommandResult.newBuilder().setDone(Done.getDefaultInstance()).build() else null
            }
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        val app = device.app("com.test")
                        app.background()
                        app.foreground(timeout = 7.seconds)
                        assertEquals("com.test/.Orders", app.openLink("test://orders/42"))
                        assertEquals(null, app.openLink("https://example.com/x", anyApp = true))
                        assertEquals(
                            3,
                            fakeDevices.executeRequests
                                .single { it.command.hasPressKey() }
                                .command.pressKey.keyCode,
                        )
                        val foreground = fakeApps.requests.filterIsInstance<io.github.noamcohen48.tap.api.v1.ForegroundRequest>().single()
                        assertEquals(7_000, foreground.timeoutMs)
                        val links = fakeApps.requests.filterIsInstance<io.github.noamcohen48.tap.api.v1.OpenLinkRequest>()
                        assertEquals(
                            listOf("test://orders/42" to false, "https://example.com/x" to true),
                            links.map { it.uri to it.anyApp },
                        )
                        assertEquals("com.test", links.first().app.packageName)
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                fakeDevices.executeResponder = null
                connection.close()
            }
        }
    }

    @Test
    fun `typeText taps the field, waits for its focus, then types into the focus`() {
        runBlocking {
            fakeDevices.executeResponder = { request ->
                when {
                    request.command.hasTap() || request.command.hasWaitState() || request.command.hasTypeText() -> {
                        CommandResult.newBuilder().setDone(Done.getDefaultInstance()).build()
                    }

                    else -> {
                        null
                    }
                }
            }
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        device.screen.element(res("email")).typeText("abc")
                        val ops =
                            fakeDevices.executeRequests.map { it.command }.filter {
                                it.hasTap() || it.hasSnapshot() || it.hasWaitState() ||
                                    it.hasTypeText()
                            }
                        assertEquals(
                            listOf(Command.OpCase.TAP, Command.OpCase.WAIT_STATE, Command.OpCase.TYPE_TEXT),
                            ops.map { it.opCase },
                        )
                        assertEquals(focused().proto.node, ops[1].waitState.condition)
                        assertEquals("abc", ops.last().typeText.text)

                        fakeDevices.executeRequests.clear()
                        device.screen.element(res("email")).typeText("d", awaitFocus = false)
                        val unwaited = fakeDevices.executeRequests.map { it.command.opCase }.filter { it != Command.OpCase.DEVICE_INFO }
                        assertEquals(listOf(Command.OpCase.TAP, Command.OpCase.TYPE_TEXT), unwaited)

                        fakeDevices.executeRequests.clear()
                        device.screen.element(res("email")).typeText("e", 2.seconds, focusTimeout = 700.milliseconds)
                        val timed = fakeDevices.executeRequests.map { it.command }.filter { !it.hasDeviceInfo() }
                        assertEquals(listOf(2000L, 700L, 2000L), timed.map { it.timeoutMs })
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                fakeDevices.executeResponder = null
                connection.close()
            }
        }
    }

    @Test
    fun `a call that fails after its first input is not said to be repeatable`() =
        runBlocking<Unit> {
            var failing = Command.OpCase.WAIT_STATE
            fakeDevices.executeResponder = { request ->
                val op = request.command.opCase
                when (op) {
                    failing ->
                        CommandResult
                            .newBuilder()
                            .setError(ErrorProto.newBuilder().setCode(ErrorCode.ERR_NOT_FOUND))
                            .setEvidence(CommandEvidenceProto.newBuilder().setInputOutcome(InputOutcomeProto.INPUT_OUTCOME_NOT_SENT))
                            .build()

                    Command.OpCase.TAP, Command.OpCase.WAIT_STATE, Command.OpCase.SCROLL ->
                        CommandResult.newBuilder().setDone(Done.getDefaultInstance()).build()

                    Command.OpCase.EXISTS -> CommandResult.newBuilder().setBool(false).build()

                    else -> null
                }
            }
            val connection = client().connect("test")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    try {
                        val field = device.screen.element(res("email"))
                        assertEquals(CallOutcome.FAILED_AFTER_START, assertFailsWith<TapException> { field.typeText("abc") }.outcome)
                        failing = Command.OpCase.TYPE_TEXT
                        assertEquals(CallOutcome.FAILED_AFTER_START, assertFailsWith<TapException> { field.typeText("abc") }.outcome)
                        assertEquals(CallOutcome.NOT_STARTED, assertFailsWith<TapException> { device.typeText("abc") }.outcome)

                        failing = Command.OpCase.EXISTS
                        assertEquals(CallOutcome.NOT_STARTED, assertFailsWith<TapException> { field.scrollUntil(text("x")) }.outcome)
                        val respond = fakeDevices.executeResponder!!
                        var reads = 0
                        fakeDevices.executeResponder = { request ->
                            if (request.command.hasExists() && reads++ == 0) CommandResult.newBuilder().setBool(false).build() else respond(request)
                        }
                        assertEquals(CallOutcome.FAILED_AFTER_START, assertFailsWith<TapException> { field.scrollUntil(text("x")) }.outcome)

                        val waited = assertFailsWith<WaitTimeoutException> { device.awaitUntil("never", 10.milliseconds, 5.milliseconds) { false } }
                        assertEquals(CallOutcome.UNKNOWN, waited.outcome)
                    } finally {
                        device.detach()
                    }
                }
            } finally {
                fakeDevices.executeResponder = null
                connection.close()
            }
        }

    @Test
    fun `app calls name their target, pass timeouts and stream the apk in chunks`() {
        runBlocking {
            val connection = client().connect("test")
            try {
                val device = tapScope { connection.attachDevice("emulator-5554") }
                try {
                    val app = device.app("com.test")
                    val apk = Files.createTempFile("tap-app-test", ".apk")
                    val bytes = ByteArray(2 * 1024 * 1024 + 17) { it.toByte() }
                    Files.write(apk, bytes)
                    tapScope {
                        assertTrue(app.isRunning())
                        app.install(apk, timeout = 90.seconds)
                        app.grantPermission("android.permission.CAMERA")
                        app.revokePermission("android.permission.CAMERA")
                        assertTrue(app.isPermissionGranted("android.permission.CAMERA"))
                        assertFalse(app.isPermissionGranted("android.permission.RECORD_AUDIO"))
                        app.setLocales(listOf("fr-FR", "en"))
                        assertEquals(listOf("fr-FR", "en"), app.locales())
                        app.launch(".Main", timeout = 7.seconds)
                        app.launch(extras = mapOf("query" to "shoes", "flag" to true, "count" to 3, "id" to 42L, "ratio" to 0.5f))
                        assertEquals(AppProcess(4242, "token"), app.coldLaunch(timeout = 9.seconds, extras = mapOf("id" to 7L)))
                        assertFailsWith<IllegalArgumentException> { app.launch(extras = mapOf("ratio" to 0.5)) }
                        val refused = assertFailsWith<ServerException> { app.grantPermission("android.permission.NOPE") }
                        assertEquals("FAILED_PRECONDITION", refused.status)
                    }
                    assertEquals(listOf(1024 * 1024, 1024 * 1024, 17), fakeApps.installChunks)
                    assertContentEquals(bytes, fakeApps.installed.toByteArray())

                    val requests = fakeApps.requests
                    val header = requests.filterIsInstance<io.github.noamcohen48.tap.api.v1.InstallHeader>().single()
                    assertEquals(bytes.size.toLong(), header.sizeBytes)
                    assertEquals(90_000, header.timeoutMs)
                    val launches = requests.filterIsInstance<io.github.noamcohen48.tap.api.v1.LaunchRequest>()
                    assertEquals(
                        listOf(".Main" to 7_000L, "" to device.timeouts.lifecycle.inWholeMilliseconds),
                        launches.map {
                            it.activity to
                                it.timeoutMs
                        },
                    )
                    assertFalse(launches[1].hasActivity())
                    assertEquals(
                        listOf("query" to "shoes", "flag" to true, "count" to 3, "id" to 42L, "ratio" to 0.5f),
                        launches[1].extrasList.map {
                            it.key to
                                when (it.valueCase) {
                                    io.github.noamcohen48.tap.api.v1.IntentExtra.ValueCase.STRING_VALUE -> it.stringValue
                                    io.github.noamcohen48.tap.api.v1.IntentExtra.ValueCase.BOOL_VALUE -> it.boolValue
                                    io.github.noamcohen48.tap.api.v1.IntentExtra.ValueCase.INT_VALUE -> it.intValue
                                    io.github.noamcohen48.tap.api.v1.IntentExtra.ValueCase.LONG_VALUE -> it.longValue
                                    else -> it.floatValue
                                }
                        },
                    )
                    val cold = requests.filterIsInstance<io.github.noamcohen48.tap.api.v1.ColdLaunchRequest>().single()
                    assertEquals(9_000, cold.timeoutMs)
                    assertEquals(7L, cold.extrasList.single().longValue)
                    val revoke = requests.filterIsInstance<io.github.noamcohen48.tap.api.v1.RevokePermissionRequest>().single()
                    assertEquals("android.permission.CAMERA", revoke.permission)
                    val targets =
                        requests.map { request ->
                            when (request) {
                                is io.github.noamcohen48.tap.api.v1.IsRunningRequest -> request.app
                                is io.github.noamcohen48.tap.api.v1.InstallHeader -> request.app
                                is io.github.noamcohen48.tap.api.v1.GrantPermissionRequest -> request.app
                                is io.github.noamcohen48.tap.api.v1.RevokePermissionRequest -> request.app
                                is io.github.noamcohen48.tap.api.v1.IsPermissionGrantedRequest -> request.app
                                is io.github.noamcohen48.tap.api.v1.SetLocalesRequest -> request.app
                                is io.github.noamcohen48.tap.api.v1.GetLocalesRequest -> request.app
                                is io.github.noamcohen48.tap.api.v1.LaunchRequest -> request.app
                                is io.github.noamcohen48.tap.api.v1.ColdLaunchRequest -> request.app
                                else -> error("unexpected request $request")
                            }
                        }
                    assertEquals(12, targets.size)
                    assertEquals(
                        listOf("fr-FR", "en"),
                        requests.filterIsInstance<io.github.noamcohen48.tap.api.v1.SetLocalesRequest>().single().localesList,
                    )
                    for (target in targets) {
                        assertEquals("com.test", target.packageName)
                        assertEquals(connection.id, target.clientConnectionId)
                        assertEquals(device.attachedDeviceId, target.attachedDeviceId)
                    }
                } finally {
                    tapScope { device.detach() }
                }
            } finally {
                connection.close()
            }
        }
    }

    @Test
    fun `files stream in chunks both ways, name the attached device and keep the failure reason`() {
        runBlocking {
            val connection = client().connect("test")
            try {
                val device = tapScope { connection.attachDevice("emulator-5554") }
                val local = Files.createTempFile("tap-sdk-push", ".bin")
                val pulled = Files.createTempFile("tap-sdk-pull", ".bin")
                try {
                    // Over one chunk, so the upload is split.
                    val big = ByteArray((1 shl 20) + 3) { it.toByte() }
                    Files.write(local, big)
                    tapScope {
                        device.pushFile("/data/local/tmp/a.txt", "hello".toByteArray())
                        device.pushFile("/data/local/tmp/big.bin", local)
                        assertEquals("hello", device.pullFile("/data/local/tmp/a.txt").decodeToString())
                        device.pullFile("/data/local/tmp/big.bin", pulled)
                        assertTrue(big.contentEquals(Files.readAllBytes(pulled)))
                        val taken = assertFailsWith<ServerException> { device.pushFile("/data/local/tmp/a.txt", ByteArray(1)) }
                        assertEquals(io.github.noamcohen48.tap.sdk.FailureReason.DEVICE_FILE, taken.reason)
                        assertEquals("/sdcard/Pictures/Tap/cat.png", device.addMedia("cat.png", byteArrayOf(1, 2)))
                        assertEquals("/sdcard/Pictures/Tap/${local.fileName}", device.addMedia(local))
                    }
                    assertEquals(listOf(1 shl 20, 3), fakeDevices.fileChunks.drop(1).take(2))
                    for (header in fakeDevices.fileHeaders) {
                        val ids =
                            when (header) {
                                is io.github.noamcohen48.tap.api.v1.PushFileHeader -> header.clientConnectionId to header.attachedDeviceId
                                is io.github.noamcohen48.tap.api.v1.PullFileRequest -> header.clientConnectionId to header.attachedDeviceId
                                is io.github.noamcohen48.tap.api.v1.AddMediaHeader -> header.clientConnectionId to header.attachedDeviceId
                                else -> error("unexpected request $header")
                            }
                        assertEquals(connection.id to device.attachedDeviceId, ids)
                    }
                    val sizes =
                        fakeDevices.fileHeaders.filterIsInstance<io.github.noamcohen48.tap.api.v1.PushFileHeader>().map {
                            it.sizeBytes
                        }
                    assertEquals(listOf(5L, big.size.toLong(), 1L), sizes)
                } finally {
                    Files.deleteIfExists(local)
                    Files.deleteIfExists(pulled)
                    tapScope { device.detach() }
                }
            } finally {
                connection.close()
            }
        }
    }

    @Test
    fun `device conditions name the attached device and keep the failure reason`() {
        runBlocking {
            val connection = client().connect("test")
            try {
                val device = tapScope { connection.attachDevice("emulator-5554") }
                try {
                    tapScope {
                        device.setAnimations(false)
                        device.setFontScale(1.3f)
                        device.setDensity(320)
                        device.setDensity(null)
                        val old = assertFailsWith<ServerException> { device.setDarkMode(true) }
                        assertEquals("FAILED_PRECONDITION", old.status)
                        assertEquals(io.github.noamcohen48.tap.sdk.FailureReason.UNSUPPORTED_API, old.reason)
                        val stuck = assertFailsWith<ServerException> { device.setDensity(999) }
                        assertEquals(io.github.noamcohen48.tap.sdk.FailureReason.DEVICE_SETTING, stuck.reason)
                        device.setNetwork(airplaneMode = true, mobileData = false)
                        assertFailsWith<IllegalArgumentException> { device.setNetwork() }
                        device.setSystemLocales("fr-FR", "en")
                        assertFailsWith<IllegalArgumentException> { device.setSystemLocales(emptyList()) }
                        device.setLocation(48.8584, 2.2945, accuracyM = 3.5f)
                        assertFailsWith<IllegalArgumentException> { device.setLocation(91.0, 0.0) }
                        assertFailsWith<IllegalArgumentException> { device.setLocation(0.0, 0.0, accuracyM = 0f) }
                        device.setStayAwake(true)
                        device.setAccessibilityDisplay(highContrastText = true, boldText = false)
                        assertFailsWith<IllegalArgumentException> { device.setAccessibilityDisplay() }
                        device.setShowImeWithHardKeyboard(true)
                        assertEquals(ForegroundActivity("io.example", "io.example.MainActivity"), device.foregroundActivity())
                        fakeDevices.foreground = null
                        assertEquals(null, device.foregroundActivity())
                    }
                    val sent = fakeDevices.conditions
                    assertFalse((sent[0] as io.github.noamcohen48.tap.api.v1.SetAnimationsRequest).enabled)
                    assertEquals(1.3f, (sent[1] as io.github.noamcohen48.tap.api.v1.SetFontScaleRequest).scale)
                    assertEquals(320, (sent[2] as io.github.noamcohen48.tap.api.v1.SetDensityRequest).dpi)
                    assertFalse((sent[3] as io.github.noamcohen48.tap.api.v1.SetDensityRequest).hasDpi())
                    assertTrue((sent[4] as io.github.noamcohen48.tap.api.v1.SetDarkModeRequest).enabled)
                    val network = sent[6] as io.github.noamcohen48.tap.api.v1.SetNetworkRequest
                    assertTrue(network.airplaneMode && network.hasMobileData() && !network.mobileData && !network.hasWifi())
                    assertEquals(listOf("fr-FR", "en"), (sent[7] as io.github.noamcohen48.tap.api.v1.SetSystemLocalesRequest).localesList)
                    val location = sent[8] as io.github.noamcohen48.tap.api.v1.SetLocationRequest
                    assertTrue(location.latitude == 48.8584 && location.accuracyM == 3.5f && !location.hasAltitudeM())
                    assertTrue((sent[9] as io.github.noamcohen48.tap.api.v1.SetStayAwakeRequest).enabled)
                    assertTrue((sent.last() as io.github.noamcohen48.tap.api.v1.SetShowImeWithHardKeyboardRequest).enabled)
                    val display = sent[10] as io.github.noamcohen48.tap.api.v1.SetAccessibilityDisplayRequest
                    assertTrue(display.highContrastText && display.hasBoldText() && !display.boldText && !display.hasColorInversion())
                    for (request in sent) {
                        val ids =
                            when (request) {
                                is io.github.noamcohen48.tap.api.v1.SetAnimationsRequest -> {
                                    request.clientConnectionId to
                                        request.attachedDeviceId
                                }

                                is io.github.noamcohen48.tap.api.v1.SetFontScaleRequest -> {
                                    request.clientConnectionId to
                                        request.attachedDeviceId
                                }

                                is io.github.noamcohen48.tap.api.v1.SetDensityRequest -> {
                                    request.clientConnectionId to
                                        request.attachedDeviceId
                                }

                                is io.github.noamcohen48.tap.api.v1.SetDarkModeRequest -> {
                                    request.clientConnectionId to
                                        request.attachedDeviceId
                                }

                                is io.github.noamcohen48.tap.api.v1.SetNetworkRequest -> {
                                    request.clientConnectionId to
                                        request.attachedDeviceId
                                }

                                is io.github.noamcohen48.tap.api.v1.SetSystemLocalesRequest -> {
                                    request.clientConnectionId to
                                        request.attachedDeviceId
                                }

                                is io.github.noamcohen48.tap.api.v1.SetLocationRequest -> {
                                    request.clientConnectionId to
                                        request.attachedDeviceId
                                }

                                is io.github.noamcohen48.tap.api.v1.SetStayAwakeRequest -> {
                                    request.clientConnectionId to
                                        request.attachedDeviceId
                                }

                                is io.github.noamcohen48.tap.api.v1.SetShowImeWithHardKeyboardRequest -> {
                                    request.clientConnectionId to
                                        request.attachedDeviceId
                                }

                                is io.github.noamcohen48.tap.api.v1.SetAccessibilityDisplayRequest -> {
                                    request.clientConnectionId to
                                        request.attachedDeviceId
                                }

                                else -> {
                                    error("unexpected request $request")
                                }
                            }
                        assertEquals(connection.id to device.attachedDeviceId, ids)
                    }
                } finally {
                    tapScope { device.detach() }
                }
            } finally {
                connection.close()
            }
        }
    }

    @Test
    fun `an app that is not installed is its own exception`(): Unit =
        runBlocking {
            val connection = client().connect("missing")
            try {
                tapScope {
                    val device = connection.attachDevice("emulator-5554")
                    fakeDevices.executeResponder = {
                        CommandResult
                            .newBuilder()
                            .setError(
                                io.github.noamcohen48.tap.api.v1.Error
                                    .newBuilder()
                                    .setCode(ErrorCode.ERR_AUT_NOT_INSTALLED)
                                    .setDetail("NOT_FOUND")
                                    .setPackageName("com.example.shop"),
                            ).build()
                    }
                    val app = device.app("com.example.shop")
                    val tapped = assertFailsWith<AppNotInstalledException> { app.element(text("Pay")).tap() }
                    assertEquals("com.example.shop", tapped.packageName)
                    assertEquals("NOT_FOUND", tapped.detail)
                    assertFailsWith<AppNotInstalledException> { app.await(text("Pay")).visible() }
                    assertFailsWith<AppNotInstalledException> { app.awaitVisible() }
                    fakeDevices.executeResponder = null
                    device.detach()
                }
            } finally {
                connection.close()
            }
        }
}
