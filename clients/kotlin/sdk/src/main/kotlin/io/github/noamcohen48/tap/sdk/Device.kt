package io.github.noamcohen48.tap.sdk

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.AndroidSystemServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.DeviceDataServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.GetEmulatorNetworkRequest
import io.github.noamcohen48.tap.api.v1.SetEmulatorNetworkSpeedRequest
import io.github.noamcohen48.tap.api.v1.SetEvidencePolicyRequest
import io.github.noamcohen48.tap.api.v1.SetEmulatorNetworkLatencyRequest
import io.github.noamcohen48.tap.api.v1.SetEmulatorCameraImageRequest
import io.github.noamcohen48.tap.api.v1.ClearEmulatorCameraImageRequest
import io.github.noamcohen48.tap.api.v1.EmulatorActionRequest
import io.github.noamcohen48.tap.api.v1.EmulatorActionKind
import io.github.noamcohen48.tap.api.v1.AttachRequest
import io.github.noamcohen48.tap.api.v1.AwaitNotification
import io.github.noamcohen48.tap.api.v1.AwaitToast
import io.github.noamcohen48.tap.api.v1.ChoosePermission
import io.github.noamcohen48.tap.api.v1.CaptureEvidenceRequest
import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.CommandResult
import io.github.noamcohen48.tap.api.v1.DeviceInfoQuery
import io.github.noamcohen48.tap.api.v1.DeviceLogsRequest
import io.github.noamcohen48.tap.api.v1.DeviceServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.DismissKeyguard
import io.github.noamcohen48.tap.api.v1.DismissNotification
import io.github.noamcohen48.tap.api.v1.DriverLogRequest
import io.github.noamcohen48.tap.api.v1.DumpHierarchy
import io.github.noamcohen48.tap.api.v1.ExecuteRequest
import io.github.noamcohen48.tap.api.v1.GetClipboard
import io.github.noamcohen48.tap.api.v1.GetDeviceCapabilitiesRequest
import io.github.noamcohen48.tap.api.v1.GetForegroundActivityRequest
import io.github.noamcohen48.tap.api.v1.HideKeyboard
import io.github.noamcohen48.tap.api.v1.ListNotifications
import io.github.noamcohen48.tap.api.v1.OpenNotification
import io.github.noamcohen48.tap.api.v1.OpenSystemPanel
import io.github.noamcohen48.tap.api.v1.PressKey
import io.github.noamcohen48.tap.api.v1.ScreenshotRequest
import io.github.noamcohen48.tap.api.v1.SetAccessibilityDisplayRequest
import io.github.noamcohen48.tap.api.v1.SetAnimationsRequest
import io.github.noamcohen48.tap.api.v1.SetClipboard
import io.github.noamcohen48.tap.api.v1.SetDarkModeRequest
import io.github.noamcohen48.tap.api.v1.SetDensityRequest
import io.github.noamcohen48.tap.api.v1.SetDisplayRotation
import io.github.noamcohen48.tap.api.v1.SetFontScaleRequest
import io.github.noamcohen48.tap.api.v1.SetLocationRequest
import io.github.noamcohen48.tap.api.v1.SetNetworkRequest
import io.github.noamcohen48.tap.api.v1.SetOrientation
import io.github.noamcohen48.tap.api.v1.SetShowImeWithHardKeyboardRequest
import io.github.noamcohen48.tap.api.v1.SetStayAwakeRequest
import io.github.noamcohen48.tap.api.v1.SetSystemLocalesRequest
import io.github.noamcohen48.tap.api.v1.StartSystemTraceRequest
import io.github.noamcohen48.tap.api.v1.SystemPanel
import io.github.noamcohen48.tap.api.v1.TypeText
import io.github.noamcohen48.tap.api.v1.UnfreezeRotation
import io.github.noamcohen48.tap.api.v1.WaitAppVisible
import io.github.noamcohen48.tap.api.v1.WaitPermissionPrompt
import io.github.noamcohen48.tap.api.v1.WaitScreenStable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import io.github.noamcohen48.tap.api.v1.ErrorCode as ErrorCodeProto
import io.github.noamcohen48.tap.api.v1.ImageFormat as WireImageFormat

/**
 * A long press is the device's long-press timeout: 400-500 ms by default, up to 1500 ms with the
 * accessibility setting. The server counts it at 1500 ms against the 30 s key sequence cap, and so do we.
 */
private val LONG_PRESS_WORST_CASE: Duration = 1500.milliseconds

/** Largest file [Device.pushFile], [Device.pullFile] and [Device.addMedia] move (512 MiB). */
const val MAX_FILE_BYTES = 512L shl 20

const val DEFAULT_GESTURE_PERCENT = 80

/**
 * Extra time the gRPC deadline of a device RPC allows past the command's own timeout: the
 * server enforces the command timeout on the device, and the slack covers the server-side
 * session handshake and transport so that a command timeout is reported by the device as a
 * result rather than as a client-side `DEADLINE_EXCEEDED`.
 */
internal const val RPC_DEADLINE_SLACK_MS = 60_000L

/**
 * One attached device backed by one live driver session, proxied by the host server. All calls are
 * `suspend`. The client does not serialize calls on one device: issue them sequentially (the
 * normal test style), and use `coroutineScope` + `async` for concurrency across devices
 * (sibling failure cancels the other's in-flight RPC). Nothing here caches UI
 * state: [App.element] and [Screen.element] return a lazy selector that every action resolves again, and mutations
 * fail with `AMBIGUOUS`/`NOT_FOUND` before any input when the selector does not match exactly
 * one node.
 *
 * Every suspending call requires an owning scope (`tapScope` in scripts, `tapTest` in JUnit);
 * construction ([attachDevice]) does too. Detaching is `suspend` (no `AutoCloseable`): callers use
 * `try`/`finally` inside the scope. Per-call `withDeadlineAfter` is still applied
 * server-side; caller cancellation promptly cancels the gRPC call client-side.
 *
 * Command admission is linearized with [detach]: each operation is admitted under a short lock
 * (closed/invalidated gates checked at admission, an in-flight counter incremented), runs its
 * RPC without holding the lock, then releases the counter in a cancellation-safe `finally`.
 * Admission is reentrant by counting, so compound helpers ([awaitUntil], `ElementWait`,
 * `App` calls that fan back into [execute]) never deadlock. Once [detachAndReport] starts,
 * new operations are rejected locally with [TapUsageException] and the connection-invalid
 * gate ([ServerException] `UNAVAILABLE`) applies at the same admission point; admitted
 * operations finish before the single `Detach` RPC (120 s gRPC deadline, mapped).
 * Concurrent and duplicate closes share one RPC and one result, including the quarantine
 * detail.
 */
class Device internal constructor(
    val ownerConnection: TapConnection,
    val attachedDeviceId: String,
    val serial: String,
    val generation: Long,
    val timeouts: Timeouts,
    bounds: DeviceBounds = DeviceBounds(),
    /**
     * Why the device is quarantined, when it was attached with [DeviceOptions.inspectQuarantined]
     * and is; null otherwise.
     */
    val quarantineReason: String? = null,
    /** Whether this new attachment reused instrumentation; null for older servers/resumed handles. */
    val driverReused: Boolean? = null,
    /**
     * The apps that are learned from this device as it was attached: the server reads the screen
     * before each input on them and adds what it sees to the app's saved map.
     */
    val learnedPackages: List<String> = emptyList(),
    evidencePolicy: EvidencePolicy? = null,
) {
    /** Android system-server inspection and control for this attachment. */
    val android: AndroidSystem = AndroidSystem(this)

    internal suspend fun <T> androidCall(
        operation: String,
        block: suspend AndroidSystemServiceGrpcKt.AndroidSystemServiceCoroutineStub.() -> T,
    ): T {
        ensureTapBound(operation)
        return admitted(operation) {
            mapped(serial) {
                client.androidSystem.withDeadlineAfter(45, TimeUnit.SECONDS).block()
            }
        }
    }

    /** The contacts, calendar events, calls and text messages that apps on the device read. */
    val data: DeviceData = DeviceData(this)

    internal suspend fun <T> dataCall(
        operation: String,
        block: suspend DeviceDataServiceGrpcKt.DeviceDataServiceCoroutineStub.() -> T,
    ): T {
        ensureTapBound(operation)
        return admitted(operation) { mapped(serial) { client.deviceData.block() } }
    }

    private val client get() = ownerConnection.client
    private val lifecycle = DeviceLifecycle(this, bounds)
    private val files = DeviceFiles(this)
    private val audio = DeviceAudio(this, lifecycle)
    private val recordings = DeviceRecordings(this)
    private val profiling = DeviceProfiling(this)

    /** True once the drain-timeout path launched its fail-closed job. Test-observable. */
    internal val failClosedStarted: Boolean get() = lifecycle.failClosedStarted

    /** The fail-closed job, if launched. Test-observable (must be terminal after fail-closed). */
    internal val failClosedHandle: Job? get() = lifecycle.failClosedHandle

    /** True once the owned cleanup scope terminated. Test-observable. */
    internal val cleanupTerminated: Boolean get() = lifecycle.cleanupTerminated

    /** True once [detachAndReport] started (new operations are rejected locally). */
    val isDetached: Boolean get() = lifecycle.isDetached

    // --- Protocol commands (internal: the public API is the typed methods) ------------------------

    /**
     * Runs one protocol command and returns the result as data (the outcome may be `error`).
     * [build] sets exactly one `op` case on the builder; [timeout] defaults to [Timeouts.action].
     */
    internal suspend fun execute(
        timeout: Duration? = null,
        build: Command.Builder.() -> Unit,
    ): CommandResult {
        ensureTapBound("Device.execute")
        return admitted("Device.execute") {
            rpcExecute(timeout ?: timeouts.action, build)
        }
    }

    /** [execute] that throws [CommandException] instead of returning a failed result. */
    internal suspend fun executeOrThrow(
        timeout: Duration? = null,
        selector: Selector? = null,
        build: Command.Builder.() -> Unit,
    ): CommandResult {
        ensureTapBound("Device.executeOrThrow")
        return admitted("Device.executeOrThrow") {
            val sent = command(timeout ?: timeouts.action, build)
            val result = rpcExecute(sent)
            if (result.hasError()) {
                throw CommandException.of(
                    result,
                    "execute",
                    serial,
                    selector?.render(),
                    commandSelectors(sent, selector?.proto),
                )
            }
            result
        }
    }

    // --- Selector contexts --------------------------------------------------------------------------

    /** Elements of any window, of any app or the system UI; see [Screen]. */
    val screen: Screen = Screen(this)

    /**
     * The device log since the attachment opened: logcat lines, Tap's actions and markers
     * ([DeviceLog.read], [DeviceLog.follow], [DeviceLog.mark], [DeviceLog.redact]).
     */
    val logs: DeviceLog = DeviceLog(this)

    /** The app [packageName] on this device: its elements, lifecycle and waits; see [App]. Performs no I/O. */
    fun app(packageName: String): App = App(this, packageName)

    /** API level, model, display size and the package owning the focused window. */
    suspend fun info(): DeviceInfo = executeOrThrow { deviceInfo = DeviceInfoQuery.getDefaultInstance() }.deviceInfo.toModel()

    /**
     * Read operation eligibility and remaining prerequisites without changing device state.
     * This is not a guarantee of execution success; matching and runtime checks still apply.
     */
    suspend fun capabilities(): DeviceCapabilities {
        ensureTapBound("Device.capabilities")
        return admitted("Device.capabilities") {
            mapped(serial) {
                client.devices
                    .withDeadlineAfter(30, TimeUnit.SECONDS)
                    .getDeviceCapabilities(
                        GetDeviceCapabilitiesRequest
                            .newBuilder()
                            .setClientConnectionId(ownerConnection.id)
                            .setAttachedDeviceId(attachedDeviceId)
                            .build(),
                    ).toModel()
            }
        }
    }

    /**
     * Whether [capability] is worth trying here: false only when it is known not to work. To skip
     * a test: `assumeTrue(device.supports(Capability.INJECT_MICROPHONE))`.
     * `capabilities()[capability]` says why, and what else an operation needs.
     */
    suspend fun supports(capability: Capability): Boolean = capabilities()[capability].usable

    /** Send [Keys.BACK]. */
    suspend fun pressBack(fast: Boolean = false) = pressKey(Keys.BACK, fast = fast)

    /** Send [Keys.HOME]. */
    suspend fun pressHome(fast: Boolean = false) = pressKey(Keys.HOME, fast = fast)

    /**
     * Presses an Android key code ([Keys]) [count] times (a mutation: never replayed on transport
     * loss), [interval] apart from each release to the next press (40..1000 ms). [timeout] defaults
     * to the action timeout plus the sequence. Only whether the key events were injected is
     * reported: what the key does is up to the device and the app in front.
     * [fast] does not wait for the app to handle the key either, nor for the animation it starts.
     */
    suspend fun pressKey(
        keyCode: Int,
        count: Int = 1,
        interval: Duration = 100.milliseconds,
        timeout: Duration? = null,
        fast: Boolean = false,
    ) = pressKeys(keyCode, hold = null, longPress = false, count, interval, timeout, fast)

    /**
     * Holds an Android key code down, [count] times, as [pressKey]. Without [duration] each press
     * lasts the device's long-press timeout and sends the repeat Android reports as a long press
     * (`KeyEvent.FLAG_LONG_PRESS`). With [duration] (1..30000 ms) it stays down that long and
     * repeats as a held key does, so holding Volume Down steps the volume; the repeat at the
     * long-press timeout is the long press. The sequence must fit in 30000 ms, a long press
     * counted at 1500 ms (the longest long-press timeout Android offers).
     */
    suspend fun longPressKey(
        keyCode: Int,
        duration: Duration? = null,
        count: Int = 1,
        interval: Duration = 100.milliseconds,
        timeout: Duration? = null,
        fast: Boolean = false,
    ) {
        if (duration != null) require(duration in 1.milliseconds..30000.milliseconds) { "duration must be in 1..30000 ms" }
        pressKeys(keyCode, duration, longPress = duration == null, count, interval, timeout, fast)
    }

    private suspend fun pressKeys(
        keyCode: Int,
        hold: Duration?,
        longPress: Boolean,
        count: Int,
        interval: Duration,
        timeout: Duration?,
        fast: Boolean,
    ) {
        require(count in 1..100) { "count must be in 1..100" }
        require(interval in 40.milliseconds..1000.milliseconds) { "interval must be in 40..1000 ms" }
        val press = if (longPress) LONG_PRESS_WORST_CASE else hold ?: Duration.ZERO
        val sequence = press * count + interval * (count - 1)
        require(sequence <= 30000.milliseconds) { "The key sequence must not exceed 30000 ms (a long press counts 1500 ms)" }
        val key =
            PressKey.newBuilder().setKeyCode(keyCode).apply {
                if (count != 1) setCount(count).setIntervalMs(interval.inWholeMilliseconds)
                if (hold != null) setDurationMs(hold.inWholeMilliseconds)
                if (longPress) setLongPress(true)
            }.build()
        executeOrThrow(timeout ?: (timeouts.action + sequence)) {
            pressKey = key
            this.fast = fast
        }
    }

    /**
     * Opens the notification shade (the system's accessibility action, as a swipe down from the
     * status bar would). Only whether the system accepted it is reported: wait for what the test
     * needs in the shade, and [pressBack] closes it.
     */
    suspend fun openNotifications() = openSystemPanel(SystemPanel.SYSTEM_PANEL_NOTIFICATIONS)

    /** Opens the quick settings panel; otherwise as [openNotifications]. */
    suspend fun openQuickSettings() = openSystemPanel(SystemPanel.SYSTEM_PANEL_QUICK_SETTINGS)

    private suspend fun openSystemPanel(panel: SystemPanel) {
        executeOrThrow { openSystemPanel = OpenSystemPanel.newBuilder().setPanel(panel).build() }
    }

    /**
     * Rotates the display to [orientation] geometry, whatever the device's natural orientation,
     * and freezes it there until [unfreezeRotation]. Fails only when Android refuses the request;
     * the call then waits briefly for the display to turn. The foreground app may pin its own
     * orientation and keep the display where it wants it: assert with [info] (`orientation`,
     * `displayRotation`). The rotation settings the device had before the session's first
     * rotation call are restored when the device is detached.
     */
    suspend fun setOrientation(orientation: Orientation) {
        executeOrThrow { setOrientation = SetOrientation.newBuilder().setOrientation(orientation.toProto()).build() }
    }

    /** Rotates the display to the exact [rotation] and freezes it there; otherwise as [setOrientation]. */
    suspend fun setDisplayRotation(rotation: DisplayRotation) {
        executeOrThrow { setDisplayRotation = SetDisplayRotation.newBuilder().setRotation(rotation.toProto()).build() }
    }

    /** Hands rotation back to the device's sensor (auto-rotate), without choosing a rotation. */
    suspend fun unfreezeRotation() {
        executeOrThrow { unfreezeRotation = UnfreezeRotation.getDefaultInstance() }
    }

    /** Turns the screen on ([Keys.WAKEUP]; nothing happens when it is on). The keyguard may still show: see [dismissKeyguard]. */
    suspend fun wake() = pressKey(Keys.WAKEUP)

    /** Turns the screen off ([Keys.SLEEP]; nothing happens when it is off). */
    suspend fun sleep() = pressKey(Keys.SLEEP)

    /**
     * Dismisses a keyguard that has no PIN, pattern or password (`wm dismiss-keyguard`); with no
     * keyguard showing it sends nothing. A secure keyguard fails with `ACTION_REJECTED` /
     * `KEYGUARD_SECURE` before any input: Tap never unlocks one. [info] reports the state.
     */
    suspend fun dismissKeyguard() {
        executeOrThrow { dismissKeyguard = DismissKeyguard.getDefaultInstance() }
    }

    /**
     * Waits until a runtime-permission dialog shows and returns the choices it offers. Buttons
     * are recognised by the permission controller's resource ids, never by label or position.
     * Throws [WaitTimeoutException] (`NO_PERMISSION_PROMPT`) when none appears within [timeout].
     */
    suspend fun awaitPermissionPrompt(timeout: Duration = timeouts.wait, fast: Boolean = false): PermissionPrompt {
        ensureTapBound("Device.awaitPermissionPrompt")
        return admitted("Device.awaitPermissionPrompt") {
            val result = rpcExecute(timeout) { waitPermissionPrompt = WaitPermissionPrompt.getDefaultInstance(); this.fast = fast }
            if (result.hasError()) {
                if (result.error.code != ErrorCodeProto.ERR_WAIT_TIMEOUT) {
                    throw CommandException.of(result, "wait_permission_prompt", serial, null)
                }
                throw WaitTimeoutException.of(result, "a permission dialog", serial)
            }
            result.permissionPrompt.toModel()
        }
    }

    /**
     * Taps the permission dialog's button for [choice] (`NOT_FOUND` before any input when the
     * dialog does not offer it). With [accuracy], the location dialog's Precise / Approximate
     * radio is selected first; it must be offered too ([PermissionPrompt.accuracies], Android 12+
     * when the app asks for fine location), or nothing is tapped. Only the taps are reported:
     * assert the outcome, e.g. the dialog gone and the app's state.
     */
    suspend fun choosePermission(
        choice: PermissionChoice,
        accuracy: LocationAccuracy? = null,
        timeout: Duration? = null,
        fast: Boolean = false,
    ) {
        executeOrThrow(timeout) {
            this.fast = fast
            choosePermission =
                ChoosePermission
                    .newBuilder()
                    .setChoice(choice.toProto())
                    .apply { accuracy?.let { setAccuracy(it.toProto()) } }
                    .build()
        }
    }

    /** Whether a soft keyboard (any input method's window) is on screen; [info] reports the same. */
    suspend fun keyboardShown(): Boolean = info().keyboardShown

    /**
     * Hides the soft keyboard with one Back key, which the keyboard consumes; with no keyboard
     * showing nothing is sent, so Back never reaches the app. Only the key is reported: assert
     * [keyboardShown] when it matters.
     */
    suspend fun hideKeyboard(timeout: Duration? = null, fast: Boolean = false) {
        executeOrThrow(timeout) { hideKeyboard = HideKeyboard.getDefaultInstance(); this.fast = fast }
    }

    /** Puts [text] on the device clipboard as plain text (at most 4096 characters). */
    suspend fun setClipboard(
        text: String,
        timeout: Duration? = null,
    ) {
        executeOrThrow(timeout) { setClipboard = SetClipboard.newBuilder().setText(text).build() }
    }

    /** The device clipboard as text; `""` when it is empty or holds nothing that reads as text. */
    suspend fun clipboard(timeout: Duration? = null): String =
        executeOrThrow(timeout) { getClipboard = GetClipboard.getDefaultInstance() }.text

    /**
     * Turns the window, transition and animator animations off (all three scales 0) or on (all
     * 1) for this session. Like every device condition below, the value the device had before
     * the session's first change is restored on [detach] (or by the next attach when the daemon
     * died first), and the change is read back: a value the device did not take throws
     * [ServerException] ([FailureReason.DEVICE_SETTING]). [info] reports
     * [DeviceInfo.animationsEnabled].
     */
    suspend fun setAnimations(enabled: Boolean) {
        condition("Device.setAnimations") {
            setAnimations(
                SetAnimationsRequest
                    .newBuilder()
                    .setClientConnectionId(ownerConnection.id)
                    .setAttachedDeviceId(attachedDeviceId)
                    .setEnabled(enabled)
                    .build(),
            )
        }
    }

    /**
     * Dark theme on or off (`cmd uimode night`) until [detach], see [setAnimations]. API 29+:
     * below, [ServerException] ([FailureReason.UNSUPPORTED_API]). Read back with [DeviceInfo.darkMode].
     */
    suspend fun setDarkMode(enabled: Boolean) {
        condition("Device.setDarkMode") {
            setDarkMode(
                SetDarkModeRequest
                    .newBuilder()
                    .setClientConnectionId(ownerConnection.id)
                    .setAttachedDeviceId(attachedDeviceId)
                    .setEnabled(enabled)
                    .build(),
            )
        }
    }

    /**
     * The system font scale, 0.5 to 2.0 (1.0 = default), until [detach], see [setAnimations].
     * Read back with [DeviceInfo.fontScale].
     */
    suspend fun setFontScale(scale: Float) {
        condition("Device.setFontScale") {
            setFontScale(
                SetFontScaleRequest
                    .newBuilder()
                    .setClientConnectionId(ownerConnection.id)
                    .setAttachedDeviceId(attachedDeviceId)
                    .setScale(scale)
                    .build(),
            )
        }
    }

    /**
     * Overrides the display density with [dpi] (100 to 1000), or with `null` goes back to the
     * display's physical density, until [detach], see [setAnimations]. Read back with
     * [DeviceInfo.densityDpi].
     */
    suspend fun setDensity(dpi: Int?) {
        condition("Device.setDensity") {
            setDensity(
                SetDensityRequest
                    .newBuilder()
                    .setClientConnectionId(ownerConnection.id)
                    .setAttachedDeviceId(attachedDeviceId)
                    .apply { if (dpi != null) setDpi(dpi) }
                    .build(),
            )
        }
    }

    /**
     * Switches airplane mode, Wi-Fi and mobile data on or off until [detach], see [setAnimations];
     * a `null` switch is left as it is. These are the device's real switches (nothing is mocked):
     * the app sees what it would see if a user flipped them, and turning Wi-Fi on says nothing about
     * when it connects. Airplane mode is applied first, so `setNetwork(airplaneMode = true, wifi =
     * true)` is airplane mode with Wi-Fi on. API 29+. A device reached over ADB on the network
     * refuses Wi-Fi off or airplane mode on ([FailureReason.DEVICE_SETTING]): that would cut Tap off.
     * Read back with [DeviceInfo.airplaneMode], [DeviceInfo.wifiEnabled] and
     * [DeviceInfo.mobileDataEnabled].
     */
    suspend fun setNetwork(
        airplaneMode: Boolean? = null,
        wifi: Boolean? = null,
        mobileData: Boolean? = null,
    ) {
        require(airplaneMode != null || wifi != null || mobileData != null) { "set at least one of airplaneMode, wifi or mobileData" }
        condition("Device.setNetwork") {
            setNetwork(
                SetNetworkRequest
                    .newBuilder()
                    .setClientConnectionId(ownerConnection.id)
                    .setAttachedDeviceId(attachedDeviceId)
                    .apply {
                        airplaneMode?.let(::setAirplaneMode)
                        wifi?.let(::setWifi)
                        mobileData?.let(::setMobileData)
                    }.build(),
            )
        }
    }

    /**
     * Sets the device's languages (Settings › Languages) until [detach], see [setAnimations]:
     * BCP-47 tags in preference order, 1 to 16 of them (`"fr-FR"`, `"en"`). Every app that
     * follows the system sees the change as a configuration change; an app with its own
     * languages ([App.setLocales]) keeps them. Android has no shell command for this: the Tap
     * driver app applies it as Settings' language picker does, and the result is read back
     * ([FailureReason.DEVICE_SETTING] when the device reports another list). Read back with
     * [DeviceInfo.systemLocales].
     */
    suspend fun setSystemLocales(locales: List<String>) {
        require(locales.isNotEmpty()) { "set at least one locale" }
        condition("Device.setSystemLocales") {
            setSystemLocales(
                SetSystemLocalesRequest
                    .newBuilder()
                    .setClientConnectionId(ownerConnection.id)
                    .setAttachedDeviceId(attachedDeviceId)
                    .addAllLocales(locales)
                    .build(),
            )
        }
    }

    /**
     * Mocks the device location until [detach]: the gps and network providers (and fused, API
     * 31+) report this fix, sent again every second so an app that starts listening later still
     * gets one. [latitude] -90..90, [longitude] -180..180, [accuracyM] in meters (> 0; null = 5),
     * [altitudeM] in meters (null = none). The Tap driver app becomes the device's mock-location
     * app and, when location is off, location is turned on; both are restored on [detach], which
     * ends the mock. Calling it again moves the fix. Apps that read location through Google Play
     * services see it as Play services relays the platform providers.
     */
    suspend fun setLocation(
        latitude: Double,
        longitude: Double,
        accuracyM: Float? = null,
        altitudeM: Double? = null,
    ) {
        require(latitude in -90.0..90.0) { "latitude must be -90 to 90, not $latitude" }
        require(longitude in -180.0..180.0) { "longitude must be -180 to 180, not $longitude" }
        require(
            accuracyM == null || (accuracyM.isFinite() && accuracyM > 0f),
        ) { "accuracyM must be a positive number of meters, not $accuracyM" }
        require(altitudeM == null || altitudeM.isFinite()) { "altitudeM must be finite, not $altitudeM" }
        condition("Device.setLocation") {
            setLocation(
                SetLocationRequest
                    .newBuilder()
                    .setClientConnectionId(ownerConnection.id)
                    .setAttachedDeviceId(attachedDeviceId)
                    .setLatitude(latitude)
                    .setLongitude(longitude)
                    .apply {
                        accuracyM?.let(::setAccuracyM)
                        altitudeM?.let(::setAltitudeM)
                    }.build(),
            )
        }
    }

    /**
     * Keeps the screen on while the device is plugged in (USB, AC or wireless), or lets it time out
     * again, until [detach], see [setAnimations]: what Developer options › Stay awake sets. A device
     * on ADB over USB is plugged in, so a long test does not find the screen off. Read back with
     * [DeviceInfo.stayAwake].
     */
    suspend fun setStayAwake(enabled: Boolean) {
        condition("Device.setStayAwake") {
            setStayAwake(
                SetStayAwakeRequest
                    .newBuilder()
                    .setClientConnectionId(
                        ownerConnection.id,
                    ).setAttachedDeviceId(attachedDeviceId)
                    .setEnabled(enabled)
                    .build(),
            )
        }
    }

    /**
     * Shows the soft keyboard while a hardware keyboard is connected, or not, until [detach], see
     * [setAnimations]: Settings › Physical keyboard › Show on-screen keyboard. Input methods that
     * follow it hide the soft keyboard while a hardware keyboard is connected unless it is on (an
     * emulator usually has one); Gboard on an API 34 emulator showed the keyboard either way. With
     * no hardware keyboard it changes nothing. Read back with [DeviceInfo.showImeWithHardKeyboard].
     */
    suspend fun setShowImeWithHardKeyboard(enabled: Boolean) {
        condition("Device.setShowImeWithHardKeyboard") {
            setShowImeWithHardKeyboard(
                SetShowImeWithHardKeyboardRequest
                    .newBuilder()
                    .setClientConnectionId(ownerConnection.id)
                    .setAttachedDeviceId(attachedDeviceId)
                    .setEnabled(enabled)
                    .build(),
            )
        }
    }

    /**
     * Turns the accessibility display settings on or off until [detach], see [setAnimations]; a
     * `null` setting is left as it is. [highContrastText] draws text with an outline in black or
     * white, [colorInversion] inverts the display's colors (screenshots stay uninverted: the
     * inversion happens in the display pipeline), and [boldText] makes the system font bold (API
     * 31+, [FailureReason.UNSUPPORTED_API] below, before anything changes). The values are what
     * Settings › Accessibility writes, read back ([FailureReason.DEVICE_SETTING] when the device
     * did not take one). Read back with [DeviceInfo.highContrastText], [DeviceInfo.colorInversion]
     * and [DeviceInfo.boldText].
     */
    suspend fun setAccessibilityDisplay(
        highContrastText: Boolean? = null,
        colorInversion: Boolean? = null,
        boldText: Boolean? = null,
    ) {
        require(highContrastText != null || colorInversion != null || boldText != null) {
            "set at least one of highContrastText, colorInversion or boldText"
        }
        condition("Device.setAccessibilityDisplay") {
            setAccessibilityDisplay(
                SetAccessibilityDisplayRequest
                    .newBuilder()
                    .setClientConnectionId(ownerConnection.id)
                    .setAttachedDeviceId(attachedDeviceId)
                    .apply {
                        highContrastText?.let(::setHighContrastText)
                        colorInversion?.let(::setColorInversion)
                        boldText?.let(::setBoldText)
                    }.build(),
            )
        }
    }

    /**
     * The activity on top of the screen (the resumed one, the focused one in multi-window), or
     * `null` when none is resumed: the keyguard is showing, or an activity is starting. Read on
     * the host from `dumpsys activity`; changes nothing. Use it to check that a deep link or a
     * notification opened the right screen.
     */
    suspend fun foregroundActivity(): ForegroundActivity? {
        val operation = "Device.foregroundActivity"
        ensureTapBound(operation)
        val response =
            admitted(operation) {
                mapped(serial) {
                    client.devices
                        .withDeadlineAfter(timeouts.lifecycle.inWholeMilliseconds + RPC_DEADLINE_SLACK_MS, TimeUnit.MILLISECONDS)
                        .getForegroundActivity(
                            GetForegroundActivityRequest
                                .newBuilder()
                                .setClientConnectionId(
                                    ownerConnection.id,
                                ).setAttachedDeviceId(attachedDeviceId)
                                .build(),
                        )
                }
            }
        return if (response.hasPackageName()) ForegroundActivity(response.packageName, response.activity) else null
    }

    /**
     * Runs [command] with `adb shell` on this device and returns its output and exit code.
     *
     * Use a typed method where there is one.
     * Tap neither checks a shell command nor puts back what it changes on [detach].
     *
     * [command] is a command line for the device's shell, so pipes and variables work and quoting is
     * yours; the overload with a list quotes for you. A non-zero exit code does not throw: check
     * [ShellResult.exitCode]. The command has no terminal and an empty stdin. After [timeout] (at most 10
     * minutes), or 16 MiB of output, Tap kills it with everything it started and throws a
     * [ServerException]; cancelling the coroutine kills it too. It is sent once: an error whose
     * [TapException.outcome] is [CallOutcome.UNKNOWN] means it may have run, so check before you repeat it.
     * A process that shall go on afterwards must not keep the output open: `cmd >/dev/null 2>&1 &`.
     */
    suspend fun shell(
        command: String,
        timeout: Duration = SHELL_TIMEOUT,
    ): ShellResult = runShell(timeout) { script = command }

    /** [shell] of one program and its arguments, which reach it unchanged: `listOf("rm", "-f", path)`. */
    suspend fun shell(
        arguments: List<String>,
        timeout: Duration = SHELL_TIMEOUT,
    ): ShellResult = runShell(timeout) { setArguments(shellArguments(arguments)) }

    /** [setSystemLocales] with the tags as arguments. */
    suspend fun setSystemLocales(
        first: String,
        vararg more: String,
    ) = setSystemLocales(listOf(first, *more))

    /**
     * Copies [bytes] to [devicePath] on the device (absolute and normalised, at most 512 MiB):
     * `/data/local/tmp/…`, or shared storage (`/sdcard/Download/…`) for an app with storage
     * access to read. The directory must exist. A file already there is refused
     * ([FailureReason.DEVICE_FILE]) unless this device handle pushed it, so a test never
     * overwrites the device's own files; the size is read back. The file is deleted on [detach].
     */
    suspend fun pushFile(
        devicePath: String,
        bytes: ByteArray,
    ) = files.pushFile(devicePath, bytes.size.toLong()) { bytes.inputStream() }

    /** [pushFile] with the bytes of the local file [source], streamed. */
    suspend fun pushFile(
        devicePath: String,
        source: Path,
    ) {
        require(Files.isRegularFile(source)) { "$source is not a readable file" }
        files.pushFile(devicePath, Files.size(source)) { Files.newInputStream(source) }
    }

    /** The bytes of the regular file at [devicePath] on the device (at most 512 MiB). */
    suspend fun pullFile(devicePath: String): ByteArray = ByteArrayOutputStream().also { files.pullFile(devicePath, it) }.toByteArray()

    /** [pullFile] into the local file [target], replaced only once the whole file has arrived. */
    suspend fun pullFile(
        devicePath: String,
        target: Path,
    ) {
        files.pullFile(devicePath, target)
    }

    /**
     * Adds a photo or video to the device's gallery and returns its device path: [bytes] are
     * written as [fileName] (letters, digits, `.`, `_`, `-` or spaces, with a photo extension —
     * jpg, jpeg, png, gif, webp, heic, heif, bmp — or a video one — mp4, 3gp, webm, mkv, mov)
     * to `/sdcard/Pictures/Tap/` or `/sdcard/Movies/Tap/`, and indexed by the media scanner so
     * gallery apps and photo pickers list it (read back). A name already there is refused
     * ([FailureReason.DEVICE_FILE]) unless this device handle added it. Deleted, and dropped
     * from the index, on [detach]; nothing else in the gallery is touched.
     */
    suspend fun addMedia(
        fileName: String,
        bytes: ByteArray,
    ): String = files.addMedia(fileName, bytes.size.toLong()) { bytes.inputStream() }

    /** [addMedia] with the bytes of the local file [source], named [fileName] (its own name by default). */
    suspend fun addMedia(
        source: Path,
        fileName: String = source.fileName.toString(),
    ): String {
        require(Files.isRegularFile(source)) { "$source is not a readable file" }
        return files.addMedia(fileName, Files.size(source)) { Files.newInputStream(source) }
    }

    /**
     * Replaces the microphone apps hear while [block] runs; experimental, Android 13+ (10+ with
     * `adb root`). [block] starts once apps hear it; when they cannot, this throws instead:
     *
     * ```
     * device.microphone {
     *     play(Path.of("turn-on-the-lights.wav")) // in the background
     *     app.element(res("listening")).tap()
     * }
     * ```
     *
     * [Microphone.play] plays a WAV, PCM bytes or a flow of PCM chunks without waiting;
     * [Microphone.write] sends live PCM you produce, held to real time. Between them apps hear
     * silence, not the room. The call returns once the rest has played; an exception in [block],
     * cancellation, [Microphone.abort] or [detach] stops the audio at once.
     *
     * Only apps recording with [preset] hear it, one injection at a time per device. A
     * [ServerException] says why it cannot run: [FailureReason.UNSUPPORTED_API] when Android is
     * too old, [FailureReason.MICROPHONE_INJECTION] when the firmware refuses it or another
     * injection runs. An app may record with another preset or route, so assert on what the app
     * recorded.
     */
    suspend fun <T> microphone(
        preset: MicrophonePreset = MicrophonePreset.MIC,
        block: suspend Microphone.() -> T,
    ): T = audio.microphone(preset, block)

    /**
     * Plays the local 16-bit PCM WAV file [wav] (mono or stereo, any sample rate, any length)
     * into the microphone, waits until all of it played (real time) and returns its frames at
     * 48 kHz: [microphone] with one [Microphone.play], whose rules apply. The file is checked
     * first ([IllegalArgumentException]) and converted as it plays, so a long one does not fill
     * memory. To act while it plays, use [microphone].
     */
    suspend fun injectMicrophone(
        wav: Path,
        preset: MicrophonePreset = MicrophonePreset.MIC,
    ): Long = audio.injectMicrophone(MicrophoneAudio.of(wav), preset)

    /** [injectMicrophone] with 48 kHz stereo signed 16-bit little-endian PCM ([MicrophonePcm]), of any length. */
    suspend fun injectMicrophone(
        pcm: ByteArray,
        preset: MicrophonePreset = MicrophonePreset.MIC,
    ): Long = audio.injectMicrophone(MicrophoneAudio.of(pcm), preset)

    /**
     * [injectMicrophone] with [chunks] of PCM (each 4 to 32768 bytes of whole frames), for example
     * from a speech synthesizer. A pause between chunks plays silence; [chunks] is collected only
     * as fast as the device plays it.
     */
    suspend fun injectMicrophone(
        chunks: Flow<ByteArray>,
        preset: MicrophonePreset = MicrophonePreset.MIC,
    ): Long = audio.injectMicrophone(MicrophoneAudio(chunks), preset)

    /**
     * Hands all of the WAV file [wav] to the server, which plays it into the microphone while
     * this program does something else or even ends (as long as the connection is held). Returns
     * once apps hear it; follow it with [microphoneStatus], cut it with [stopMicrophone]. In a
     * test, prefer [microphone].
     */
    suspend fun startMicrophone(
        wav: Path,
        preset: MicrophonePreset = MicrophonePreset.MIC,
    ): MicrophoneStatus = audio.startMicrophone(MicrophoneAudio.of(wav, MicrophonePcm.MAX_CHUNK_BYTES), preset)

    /** [startMicrophone] with 48 kHz stereo signed 16-bit little-endian PCM ([MicrophonePcm]). */
    suspend fun startMicrophone(
        pcm: ByteArray,
        preset: MicrophonePreset = MicrophonePreset.MIC,
    ): MicrophoneStatus = audio.startMicrophone(MicrophoneAudio.of(pcm), preset)

    /** Stops [startMicrophone]'s playback at once and returns how far it got; harmless when none runs. */
    suspend fun stopMicrophone(): MicrophoneStatus = audio.stopMicrophone()

    /** How [startMicrophone]'s running, or else last, playback is doing. */
    suspend fun microphoneStatus(): MicrophoneStatus = audio.microphoneStatus()

    /**
     * Listens for [duration] and returns what was heard, as PCM:
     *
     * ```
     * app.element(res("play")).tap()
     * val heard = device.hear(duration = 3.seconds)
     * assertFalse(heard.isSilent())
     * heard.save(Path.of("heard.wav"))
     * ```
     *
     * `AudioFormat.Pcm(16_000, 1)` is what most speech recognizers want: pass them
     * [HeardAudio.pcm]. To catch a sound from its first moment, start listening before you cause
     * it: [listenAudio], whose rules apply.
     */
    suspend fun hear(
        source: AudioSource = AudioSource.AUTO,
        duration: Duration = 5.seconds,
        format: AudioFormat.Pcm = AudioFormat.Pcm(),
    ): HeardAudio = listenAudio(source, duration, format) { hear() }

    /**
     * Listens to the device's audio live while [block] runs, which starts once the capture does:
     *
     * ```
     * val heard = device.listenAudio {
     *     app.element(res("play")).tap()
     *     hear(3.seconds)
     * }
     * assertFalse(heard.isSilent())
     * ```
     *
     * Read it with [AudioListener.hear], [AudioListener.save] or [AudioListener.packets], which
     * hold [format]. The stream ends [duration] after its start, or with [block] when null.
     *
     * Needs the server's scrcpy server (`tap start --scrcpy-server`; else a [ServerException] with
     * [FailureReason.CAPTURE_BACKEND_MISSING]); [FailureReason.UNSUPPORTED_API] when Android is
     * too old for [source]. One capture per device and source is shared, so any number of
     * listeners run alongside [record] and [microphone]. Up to about five seconds wait for a slow
     * reader; then packets are lost, counted in [AudioListener.dropped]. Detach stops it with a
     * [TapException].
     */
    suspend fun <T> listenAudio(
        source: AudioSource = AudioSource.AUTO,
        duration: Duration? = null,
        format: AudioFormat = AudioFormat.Pcm(),
        block: suspend AudioListener.() -> T,
    ): T = audio.listenAudio(source, duration, format, block)

    /** Read emulator Ethernet/cellular shaping settings. */
    suspend fun getEmulatorNetwork(): EmulatorNetwork =
        emulatorCall("Device.getEmulatorNetwork") {
            getEmulatorNetwork(
                GetEmulatorNetworkRequest.newBuilder().setClientConnectionId(ownerConnection.id)
                    .setAttachedDeviceId(attachedDeviceId).build(),
            ).network.toNetwork()
        }

    /** Set emulator rates in bits/s. Two zeros remove the cap. */
    suspend fun setEmulatorNetworkSpeed(uploadBps: Long, downloadBps: Long): EmulatorNetwork =
        emulatorCall("Device.setEmulatorNetworkSpeed") {
            setEmulatorNetworkSpeed(
                SetEmulatorNetworkSpeedRequest.newBuilder().setClientConnectionId(ownerConnection.id)
                    .setAttachedDeviceId(attachedDeviceId).setUploadBps(uploadBps).setDownloadBps(downloadBps).build(),
            ).network.toNetwork()
        }

    /** Set added latency in milliseconds. Equal bounds set a fixed delay. */
    suspend fun setEmulatorNetworkLatency(minMs: Int, maxMs: Int): EmulatorNetwork =
        emulatorCall("Device.setEmulatorNetworkLatency") {
            setEmulatorNetworkLatency(
                SetEmulatorNetworkLatencyRequest.newBuilder().setClientConnectionId(ownerConnection.id)
                    .setAttachedDeviceId(attachedDeviceId).setMinMs(minMs).setMaxMs(maxMs).build(),
            ).network.toNetwork()
        }

    /** Set a VirtualScene poster on a caller-owned AVD with a confirmed default baseline. */
    suspend fun setEmulatorCameraImage(slot: EmulatorPosterSlot, png: ByteArray, defaultBaseline: Boolean) {
        emulatorCall("Device.setEmulatorCameraImage") {
            setEmulatorCameraImage(
                SetEmulatorCameraImageRequest.newBuilder().setClientConnectionId(ownerConnection.id)
                    .setAttachedDeviceId(attachedDeviceId).setSlot(slot.toProto())
                    .setPng(com.google.protobuf.ByteString.copyFrom(png)).setDefaultBaseline(defaultBaseline).build(),
            )
        }
    }

    /** Restore the default for a VirtualScene slot used by this attachment. */
    suspend fun clearEmulatorCameraImage(slot: EmulatorPosterSlot) {
        emulatorCall("Device.clearEmulatorCameraImage") {
            clearEmulatorCameraImage(
                ClearEmulatorCameraImageRequest.newBuilder().setClientConnectionId(ownerConnection.id)
                    .setAttachedDeviceId(attachedDeviceId).setSlot(slot.toProto()).build(),
            )
        }
    }

    /** Run a named emulator control and return the console output. */
    suspend fun emulatorAction(
        kind: EmulatorAction,
        sensor: String = "",
        axes: List<Double> = emptyList(),
        capacityPercent: Int? = null,
        acConnected: Boolean? = null,
        fingerprintId: Int = 0,
        phoneNumber: String = "",
        message: String = "",
        postureId: Int = 0,
    ): String =
        emulatorCall("Device.emulatorAction") {
            emulatorAction(
                EmulatorActionRequest.newBuilder().setClientConnectionId(ownerConnection.id)
                    .setAttachedDeviceId(attachedDeviceId).setKind(EmulatorActionKind.valueOf("EMULATOR_ACTION_KIND_${kind.name}"))
                    .setSensor(sensor).addAllAxes(axes).setFingerprintId(fingerprintId).setPhoneNumber(phoneNumber).setMessage(message)
                    .setPostureId(postureId)
                    .apply {
                        capacityPercent?.let(::setCapacityPercent)
                        acConnected?.let(::setAcConnected)
                    }
                    .build(),
            ).output
        }

    private suspend fun <T> emulatorCall(
        operation: String,
        block: suspend DeviceServiceGrpcKt.DeviceServiceCoroutineStub.() -> T,
    ): T {
        ensureTapBound(operation)
        return admitted(operation) {
            mapped(serial) {
                client.devices.withDeadlineAfter(timeouts.lifecycle.inWholeMilliseconds + RPC_DEADLINE_SLACK_MS, TimeUnit.MILLISECONDS).block()
            }
        }
    }

    private suspend fun condition(
        operation: String,
        block: suspend DeviceServiceGrpcKt.DeviceServiceCoroutineStub.() -> Unit,
    ) {
        ensureTapBound(operation)
        admitted(operation) {
            mapped(serial) {
                client.devices
                    .withDeadlineAfter(timeouts.lifecycle.inWholeMilliseconds + RPC_DEADLINE_SLACK_MS, TimeUnit.MILLISECONDS)
                    .block()
            }
        }
    }

    /**
     * Waits for a toast and returns it: one shown in the last 3.5 s (the longest a toast stays up)
     * or arriving within [timeout]. [text] matches with [mode], in any case with [ignoreCase] (any text
     * when null); a toast from
     * any package counts unless [packageName] names one ([App.awaitToast] passes its own). Not
     * consuming: the same toast can satisfy two calls in a row. Throws [WaitTimeoutException]
     * (`NO_TOAST`) when none matches.
     */
    suspend fun awaitToast(
        text: String? = null,
        mode: MatchMode = MatchMode.EXACT,
        packageName: String? = null,
        timeout: Duration = timeouts.wait,
        ignoreCase: Boolean = false,
    ): Toast {
        ensureTapBound("Device.awaitToast")
        return admitted("Device.awaitToast") {
            val result =
                rpcExecute(timeout) {
                    awaitToast =
                        AwaitToast
                            .newBuilder()
                            .apply {
                                text?.let { setText(it).setMode(mode.toProto()).setIgnoreCase(ignoreCase) }
                                packageName?.let(::setPackageName)
                            }.build()
                }
            if (result.hasError()) {
                if (result.error.code != ErrorCodeProto.ERR_WAIT_TIMEOUT) throw CommandException.of(result, "await_toast", serial, null)
                val what = text?.let { "a toast \"$it\"" } ?: "a toast"
                val from = packageName?.let { " from $it" }.orEmpty()
                throw WaitTimeoutException.of(result, what + from, serial)
            }
            result.toast.toModel()
        }
    }

    /**
     * Waits until a matching notification is active (one already posted counts) and returns the
     * newest. [title] and [text] match with [mode], in any case with [ignoreCase] (any when null); [packageName] narrows it to
     * one app's notifications ([App.awaitNotification] passes its own). Notifications are read as
     * data from a notification listener in the Tap driver app, not from the shade, so nothing is
     * opened on screen; the server gives the driver notification access for the session (taken
     * back on [detach]). Group summaries are left out. Throws [WaitTimeoutException]
     * (`NO_NOTIFICATION`) when none matches within [timeout].
     */
    suspend fun awaitNotification(
        title: String? = null,
        text: String? = null,
        mode: MatchMode = MatchMode.EXACT,
        packageName: String? = null,
        timeout: Duration = timeouts.wait,
        ignoreCase: Boolean = false,
    ): Notification {
        ensureTapBound("Device.awaitNotification")
        return admitted("Device.awaitNotification") {
            val result =
                rpcExecute(timeout) {
                    awaitNotification = AwaitNotification.newBuilder().setMatch(notificationMatch(title, text, mode, packageName, ignoreCase)).build()
                }
            if (result.hasError()) {
                if (result.error.code != ErrorCodeProto.ERR_WAIT_TIMEOUT) throw CommandException.of(result, "await_notification", serial, null)
                val what = listOfNotNull(title?.let { "title \"$it\"" }, text?.let { "text \"$it\"" }).joinToString(" and ")
                val from = packageName?.let { " from $it" }.orEmpty()
                throw WaitTimeoutException.of(result, "a notification" + (if (what.isEmpty()) "" else " with $what") + from, serial)
            }
            result.notification.toModel()
        }
    }

    /** The active notifications, newest first (group summaries left out), as [awaitNotification] reads them. */
    suspend fun notifications(timeout: Duration? = null): List<Notification> =
        executeOrThrow(timeout) { listNotifications = ListNotifications.getDefaultInstance() }
            .notifications.notificationsList
            .map { it.toModel() }

    /**
     * Opens the one active notification that matches (as for [awaitNotification]) as a tap on it
     * in the shade does: sends its content intent and, when it auto-cancels, removes it. With
     * [action], presses its action button with exactly that title instead, and the notification
     * stays. No match or several matches, of the notification or of its button, throw
     * [CommandException] (`NOT_FOUND` / `AMBIGUOUS`),
     * and a notification that opens nothing or has no such action `ACTION_REJECTED`
     * (`ACTION_NOT_OFFERED`), before anything is sent. What the app does then is for the test to
     * assert (an activity, say: [foregroundActivity]).
     */
    suspend fun openNotification(
        title: String? = null,
        text: String? = null,
        mode: MatchMode = MatchMode.EXACT,
        packageName: String? = null,
        action: String? = null,
        timeout: Duration? = null,
        ignoreCase: Boolean = false,
    ) {
        executeOrThrow(timeout) {
            openNotification =
                OpenNotification
                    .newBuilder()
                    .setMatch(
                        notificationMatch(title, text, mode, packageName, ignoreCase),
                    ).apply { action?.let(::setAction) }
                    .build()
        }
    }

    /**
     * Dismisses the one active notification that matches (as for [awaitNotification]) as a swipe
     * does. No match or several matches throw [CommandException] (`NOT_FOUND` / `AMBIGUOUS`), and
     * an ongoing notification `ACTION_REJECTED` (`NOT_CLEARABLE`), before anything changes.
     */
    suspend fun dismissNotification(
        title: String? = null,
        text: String? = null,
        mode: MatchMode = MatchMode.EXACT,
        packageName: String? = null,
        timeout: Duration? = null,
        ignoreCase: Boolean = false,
    ) {
        executeOrThrow(timeout) {
            dismissNotification =
                DismissNotification.newBuilder().setMatch(notificationMatch(title, text, mode, packageName, ignoreCase)).build()
        }
    }

    /**
     * Types [value] as real key events into whatever has input focus now: no target and no
     * click (see [Element.typeText] for tap-then-type). Unsupported characters are rejected
     * before any input with `INVALID_REQUEST`/`UNSUPPORTED_CHARACTERS`; otherwise it reports
     * whether every key event was accepted. Where the characters landed is for the test to assert.
     * With [sensitive] (a password, a token) the server logs the call without [value].
     */
    suspend fun typeText(
        value: String,
        timeout: Duration? = null,
        sensitive: Boolean = false,
        fast: Boolean = false,
    ) {
        executeOrThrow(timeout ?: timeouts.action) {
            this.fast = fast
            typeText =
                TypeText
                    .newBuilder()
                    .setText(value)
                    .setSensitive(sensitive)
                    .build()
        }
    }

    /**
     * Starts sampling how [packageName] performs on this device, read-only and with nothing
     * changed in the app: per-frame render timings when [frames] (`dumpsys gfxinfo framestats`,
     * read every [frameInterval]), `dumpsys meminfo` every [memoryInterval] and `/proc` CPU time,
     * threads and RSS every [processInterval] (null = not sampled). The package's process is
     * followed across restarts. Sampling ends by itself after [maxDuration]; collect it with
     * [stopPerformanceCapture]. One capture per attached device at a time; detaching discards an
     * unfinished one.
     *
     * Frames cover what the app draws with Android's renderer (Views, Compose), not SurfaceView,
     * GL or Vulkan content. A meminfo dump makes the app's own process walk its memory: keep
     * [memoryInterval] long. See [PerformanceCapture] for what comes back; budgets are the caller's.
     */
    suspend fun startPerformanceCapture(
        packageName: String,
        frames: Boolean = true,
        frameInterval: Duration = 500.milliseconds,
        memoryInterval: Duration? = null,
        processInterval: Duration? = null,
        maxDuration: Duration = 10.minutes,
    ) {
        profiling.startPerformanceCapture(packageName, frames, frameInterval, memoryInterval, processInterval, maxDuration)
    }

    /**
     * Ends the running performance capture after one last frame read, and returns everything it
     * collected. Fails when no capture is running on this attachment.
     */
    suspend fun stopPerformanceCapture(): PerformanceCapture = profiling.stopPerformanceCapture()

    /**
     * Starts a Perfetto system trace of the whole device with Tap's config (Android 10+): CPU
     * scheduling and frequency, Android's trace sections in [categories] (empty: am, wm, gfx, view,
     * input, dalvik, binder_driver, res), process names, the frame timeline on Android 12+, and the
     * app trace sections (`android.os.Trace`) of [appPackages]. The ring buffer is [bufferSizeKb]
     * (it keeps the end of a long trace); perfetto ends the trace by itself after [maxDuration].
     * Collect it with [stopSystemTrace]. Returns the config perfetto runs, in text format.
     *
     * Heap profiles of apps, in the same trace (a profileable or debuggable app on user builds):
     * [nativeHeapPackages] are sampled by heapprofd (native malloc, Android 10+, about one sample
     * per [nativeHeapSamplingBytes] allocated; the profile of what was allocated and not freed is
     * written as the trace ends, and an app Android will not profile gets an empty one), and
     * [javaHeapPackages] get a Java heap graph (every object, its class, size and references,
     * Android 11+) taken as the trace starts. Open them in ui.perfetto.dev.
     *
     * On Android 10, where Perfetto's tracing service may be off, the server turns it on
     * (`persist.traced.enable`) and restores it at detach. One trace per attached device at a time;
     * detaching drops an unfinished one. Nothing in the app changes.
     */
    suspend fun startSystemTrace(
        appPackages: List<String> = emptyList(),
        categories: List<String> = emptyList(),
        bufferSizeKb: Int = 32_768,
        maxDuration: Duration = 1.minutes,
        nativeHeapPackages: List<String> = emptyList(),
        nativeHeapSamplingBytes: Int = 4_096,
        javaHeapPackages: List<String> = emptyList(),
    ): String = profiling.startSystemTrace(appPackages, categories, bufferSizeKb, maxDuration, nativeHeapPackages, nativeHeapSamplingBytes, javaHeapPackages)

    /**
     * Starts a Perfetto system trace with [configText], a Perfetto `TraceConfig` in text format
     * passed to `perfetto --txt` unchanged. It must set a top-level `duration_ms` (at most one
     * hour), so the trace ends on the device even if the server is lost. Android 10+.
     */
    suspend fun startSystemTrace(configText: String): String = profiling.startSystemTrace(StartSystemTraceRequest.newBuilder().setConfigText(configText))

    /**
     * Ends the running system trace, waits for perfetto to write it and saves it to [target]
     * (replaced once the checksum matches). Fails when no trace is running on this attachment.
     */
    suspend fun stopSystemTrace(target: Path): SystemTrace = profiling.stopSystemTrace(target)

    /**
     * Dumps the Java heap of [packageName]'s main process (`am dumpheap`, Android 10+) and saves it
     * to [target] (replaced once the checksum matches). Android dumps only a debuggable app, or
     * any app on a debuggable (userdebug or eng) build; otherwise this fails. The app pauses while
     * the dump is written, which can take seconds. [collectGarbage] runs a collection first, so the
     * dump holds only reachable objects.
     */
    suspend fun dumpHeap(
        packageName: String,
        target: Path,
        collectGarbage: Boolean = false,
    ): HeapDump = profiling.dumpHeap(packageName, target, collectGarbage)

    /**
     * Starts sampling [packageName]'s CPU with simpleperf (`simpleperf record --app`, Android 10+):
     * the native and Java call stacks of its threads, [frequencyHz] samples per second of
     * [event] (`cpu-clock`: time on a CPU, works on emulators; `cpu-cycles` needs hardware
     * counters), unwound per [callGraph]. Processes the app starts while it runs are included.
     * simpleperf ends by itself after [maxDuration]. Collect it with [stopAppProfile].
     *
     * Android profiles only a profileable (`<profileable android:shell="true"/>`) or debuggable
     * app on user builds; any other is refused. One app profile per attached device at a time;
     * detaching drops an unfinished one. Nothing in the app changes.
     */
    suspend fun startCpuProfile(
        packageName: String,
        frequencyHz: Int = 1_000,
        event: String = "cpu-clock",
        callGraph: CallGraph = CallGraph.DWARF,
        maxDuration: Duration = 1.minutes,
    ) {
        profiling.startCpuProfile(packageName, frequencyHz, event, callGraph, maxDuration)
    }

    /**
     * Starts ART's method tracer in [packageName]'s main process (`am profile start`, Android
     * 10+): its Java and Kotlin call stacks every [samplingInterval], or with [everyCall] every
     * method entry and exit (exact counts, but the app runs many times slower). The process must
     * be running; ART writes the trace when [stopAppProfile] stops it, so a process that ends
     * first leaves none. Returns the traced process's pid. Same app and attachment rules as
     * [startCpuProfile].
     */
    suspend fun startMethodTrace(
        packageName: String,
        samplingInterval: Duration = 1.milliseconds,
        everyCall: Boolean = false,
    ): Int = profiling.startMethodTrace(packageName, samplingInterval, everyCall)

    /**
     * Ends the running app profile ([startCpuProfile] or [startMethodTrace]), waits for it to be
     * written and saves it to [target] (replaced once the checksum matches). Fails when no
     * profile is running on this attachment.
     */
    suspend fun stopAppProfile(target: Path): AppProfile = profiling.stopAppProfile(target)

    /**
     * Samples [packageName]'s CPU with simpleperf around [block] and saves the profile to
     * [target]; it is stopped (and saved) even when [block] throws, and a stop failure is then
     * suppressed into the block's. See [startCpuProfile].
     */
    suspend fun cpuProfile(
        packageName: String,
        target: Path,
        frequencyHz: Int = 1_000,
        event: String = "cpu-clock",
        callGraph: CallGraph = CallGraph.DWARF,
        maxDuration: Duration = 1.minutes,
        block: suspend () -> Unit,
    ): AppProfile {
        startCpuProfile(packageName, frequencyHz, event, callGraph, maxDuration)
        return profiling.profiled(target, block)
    }

    /**
     * Traces [packageName]'s methods around [block] and saves the trace to [target], like
     * [cpuProfile]. See [startMethodTrace].
     */
    suspend fun methodTrace(
        packageName: String,
        target: Path,
        samplingInterval: Duration = 1.milliseconds,
        everyCall: Boolean = false,
        block: suspend () -> Unit,
    ): AppProfile {
        startMethodTrace(packageName, samplingInterval, everyCall)
        return profiling.profiled(target, block)
    }

    /**
     * Records a system trace with Tap's config around [block] and saves it to [target]; the trace
     * is stopped (and saved) even when [block] throws, and a stop failure is then suppressed into
     * the block's. See [startSystemTrace].
     */
    suspend fun systemTrace(
        target: Path,
        appPackages: List<String> = emptyList(),
        categories: List<String> = emptyList(),
        bufferSizeKb: Int = 32_768,
        maxDuration: Duration = 1.minutes,
        nativeHeapPackages: List<String> = emptyList(),
        nativeHeapSamplingBytes: Int = 4_096,
        javaHeapPackages: List<String> = emptyList(),
        block: suspend () -> Unit,
    ): SystemTrace {
        startSystemTrace(appPackages, categories, bufferSizeKb, maxDuration, nativeHeapPackages, nativeHeapSamplingBytes, javaHeapPackages)
        try {
            block()
        } catch (failure: Throwable) {
            runCatching { stopSystemTrace(target) }.exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
        }
        return stopSystemTrace(target)
    }

    /**
     * Records [block] to [path] and returns what was recorded, the saved file included:
     *
     * ```
     * val recording = device.record(Path.of("artifacts/checkout"), audio = AudioSource.AUTO) {
     *     app.element(res("pay")).tap()
     * }
     * println("${recording.path} ${recording.audioLevel}")
     * ```
     *
     * The options are [startRecording]'s: silent video by default. The file gets the extension of
     * what was recorded (`mp4`; `mkv` or `opus` without a scrcpy server). It is saved also when
     * [block] throws, and that exception stays the one you see. Blocks may overlap or nest.
     */
    suspend fun record(
        path: Path,
        video: Boolean = true,
        audio: AudioSource? = null,
        maxDuration: Duration? = null,
        maxSize: Int? = null,
        block: suspend () -> Unit,
    ): RecordingInfo = recordings.record(path, video, audio, maxDuration, maxSize, block)

    /**
     * Begins recording this device on the server host, until [stopRecording]; [record] does both
     * around a block. Returns the audio source (the one [AudioSource.AUTO] chose), null without
     * audio.
     *
     * Silent video by default. [audio] adds a track; with [video] false only audio is recorded.
     * It runs until stopped, for hours if need be, unless [maxDuration] is given. [maxSize] limits
     * the video's long edge in pixels (null for 1024, 0 for the native resolution). [name] tells
     * recordings apart when you want several at once (up to 4 per device).
     *
     * On a server started with `--scrcpy-server JAR`, this returns once the first frame is
     * recorded and the audio is running, so every later action is recorded, in one MP4. Otherwise
     * the server runs its scrcpy executable (`tap start --scrcpy`, default `scrcpy` on its
     * `PATH`): then capture begins shortly after this returns, what the device refuses is
     * reported by [stopRecording], both tracks are Matroska and audio only is Opus.
     * [FailureReason.UNSUPPORTED_API] when Android is too old for the source,
     * [FailureReason.RECORDING_ACTIVE] when [name] is already recording. It runs alongside
     * [microphone] and [listenAudio]; detach discards an unfinished recording.
     */
    suspend fun startRecording(
        video: Boolean = true,
        audio: AudioSource? = null,
        maxDuration: Duration? = null,
        maxSize: Int? = null,
        name: String = "",
    ): AudioSource? = recordings.startRecording(video, audio, maxDuration, maxSize, name)

    /** Stops the recording [startRecording] began (under [name]) and returns its verified bytes: MP4, Matroska or Opus. */
    suspend fun stopRecording(name: String = ""): Recording {
        val out = ByteArrayOutputStream()
        val info = recordings.downloadRecording(out, name)
        return Recording(out.toByteArray(), info.format, info)
    }

    /**
     * Stops the recording [startRecording] began (under [name]) and streams it to [target], which
     * is replaced only after verification.
     */
    suspend fun stopRecording(
        target: Path,
        name: String = "",
    ): RecordingInfo = recordings.saveRecording(target, name, fitName = false)

    /**
     * A [Screenshot] of the screen, with its size: a PNG, or with [ImageFormat.JPEG] a picture that is
     * faster to take but lossy, so not for comparing pixels. The server verifies the bytes against the
     * driver's checksum and the client checks the returned `sha256` again, so a corrupted
     * transfer fails instead of producing a broken file. Keep it with [Screenshot.save] or use
     * [Screenshot.bytes] directly.
     */
    suspend fun screenshot(
        timeout: Duration = timeouts.lifecycle,
        format: ImageFormat = ImageFormat.PNG,
    ): Screenshot {
        ensureTapBound("Device.screenshot")
        return admitted("Device.screenshot") {
            val response =
                mapped(serial) {
                    client.devices
                        .withDeadlineAfter(timeout.inWholeMilliseconds + RPC_DEADLINE_SLACK_MS, TimeUnit.MILLISECONDS)
                        .screenshot(
                            ScreenshotRequest
                                .newBuilder()
                                .setClientConnectionId(ownerConnection.id)
                                .setAttachedDeviceId(attachedDeviceId)
                                .setTimeoutMs(timeout.inWholeMilliseconds)
                                .setFormat(
                                    when (format) {
                                        ImageFormat.PNG -> WireImageFormat.IMAGE_FORMAT_PNG
                                        ImageFormat.JPEG -> WireImageFormat.IMAGE_FORMAT_JPEG
                                    },
                                ).build(),
                        )
                }
            if (response.sha256.isNotEmpty()) {
                val actual = sha256Hex(response.image.toByteArray())
                if (!actual.equals(response.sha256, ignoreCase = true)) {
                    throw TapException("screenshot of $serial failed its checksum: sha256 $actual, server said ${response.sha256}")
                }
            }
            Screenshot.of(response)
        }
    }

    /** The diagnostic accessibility [Hierarchy]. Never used by selectors; keep it out of assertions. */
    suspend fun dumpHierarchy(timeout: Duration = timeouts.lifecycle): Hierarchy =
        Hierarchy(executeOrThrow(timeout) { dumpHierarchy = DumpHierarchy.getDefaultInstance() }.text)

    /** The driver instrumentation's recent output. */
    suspend fun driverLog(): DriverLog {
        ensureTapBound("Device.driverLog")
        return admitted("Device.driverLog") {
            mapped(serial) {
                client.devices
                    .withDeadlineAfter(30, TimeUnit.SECONDS)
                    .driverLog(
                        DriverLogRequest
                            .newBuilder()
                            .setClientConnectionId(ownerConnection.id)
                            .setAttachedDeviceId(attachedDeviceId)
                            .build(),
                    ).linesList
                    .let(::DriverLog)
            }
        }
    }

    /**
     * What the device recorded since this attachment opened, as text: the whole device log
     * ([logs]), crashes and ANRs, and the activity and window state now ([DeviceLogs]).
     * Diagnostic; not in the event log. For part of the log, or its entries, use [logs].
     */
    suspend fun deviceLogs(timeout: Duration = 30.seconds): DeviceLogs {
        ensureTapBound("Device.deviceLogs")
        return admitted("Device.deviceLogs") {
            mapped(serial) {
                client.devices
                    .withDeadlineAfter(timeout.inWholeMilliseconds, TimeUnit.MILLISECONDS)
                    .deviceLogs(
                        DeviceLogsRequest
                            .newBuilder()
                            .setClientConnectionId(ownerConnection.id)
                            .setAttachedDeviceId(attachedDeviceId)
                            .build(),
                    ).let { DeviceLogs(it.logcat, it.logcatTruncated, it.crashes, it.activities, it.windows) }
            }
        }
    }

    /**
     * The crashes and ANRs Android logged on this device since the attachment opened, oldest first
     * (the newest 256): those with a [AppDeath.sequence] above [after], of [packageName] when given.
     * Every app is listed; [AppDeath.watched] says which ones count for this attachment. Reads the
     * server's record (it follows the device's crash log), so it is cheap to call.
     */
    suspend fun appDeaths(
        after: Long = 0,
        packageName: String? = null,
    ): List<AppDeath> = listAppDeaths(this, "Device.appDeaths", after, packageName).first

    /**
     * Waits until a death after [after] is recorded (of [packageName] when given; [AppDeath.watched]
     * says whether it counts), at most [timeout], and returns the deaths after [after], oldest first:
     * empty when none came in time. Fails when the device is detached meanwhile. The wait runs on
     * the server and does not count as use of a held connection, so it never keeps an idle session
     * alive. Changes nothing: the deaths stay unhandled.
     */
    suspend fun awaitAppDeaths(
        after: Long,
        timeout: Duration,
        packageName: String? = null,
    ): List<AppDeath> = awaitedDeaths(this, after, timeout, packageName, "Device.awaitAppDeaths")

    /**
     * The latest [AppDeath.sequence] the server recorded on this attachment (0 = none): pass it to
     * [appDeaths] or [takeUnhandledDeaths] as `after` to see only later deaths.
     */
    suspend fun deathSequence(): Long = deathMark(this, "Device.deathSequence")

    /**
     * The watched deaths after [after] that no client has yet ([AppDeath.handled]: no command's
     * error carried them, and no [guard] / [allowDeaths] / [expectDeath] block took them), and takes
     * them, so a second call does not return them. It first waits until 300 ms after the latest
     * input, because Android logs a crash shortly after the input that caused it. This is the
     * end-of-test check the JUnit extension runs; another test framework can run it the same way.
     */
    suspend fun takeUnhandledDeaths(after: Long): List<AppDeath> =
        openDeaths(this, after, null, "Device.takeUnhandledDeaths").also { acknowledge(this, "Device.takeUnhandledDeaths", it) }

    /**
     * Runs [block] and throws [AppDiedException] if any watched app crashed or stopped responding
     * while it ran: from the command that failed because of it (its [CommandException] is the
     * cause), when the block ends without failing, or in place of the block's own failure (which
     * is then suppressed). Without a death, the block's value or failure comes through unchanged.
     *
     * ```kotlin
     * try {
     *     device.guard { app.element(text("Pay")).tap(); app.await(text("Paid")).visible() }
     * } catch (died: AppDiedException) {
     *     println(died.death.stackTrace)
     * }
     * ```
     *
     * A death the block threw for is handled ([AppDeath.handled]): no outer block or end-of-test
     * check reports it again, and it explains no later failure. The client learns of a death at the
     * next Tap call or at the end of the block (up to 300 ms after the latest input, because
     * Android logs a crash shortly after the input that caused it); it cannot stop the block's own
     * code at the moment of the crash.
     *
     * Inside a JUnit test the end-of-test check already fails a test whose app died; `guard` moves
     * that failure to the end of the block, for code that goes on after it, or outside a test.
     */
    suspend fun <T> guard(block: suspend () -> T): T = guarded(this, null, "Device.guard", block)

    /**
     * Runs [block] and lets watched apps die during it: those deaths are handled, so they fail no
     * test and explain no later failure. Nothing else changes: the block's value or exception
     * comes through as it is, including a command's [CommandException] for a death. For monkey and
     * stress sections; [appDeaths] lists what died.
     */
    suspend fun <T> allowDeaths(block: suspend () -> T): T = allowing(this, null, "Device.allowDeaths", block)

    /**
     * Runs [block], which should make a watched app crash or stop responding ([kind] when given),
     * and returns that death: the one a failing command in the block carried, or the first logged
     * during the block or within [timeout] after it. Fails with [AssertionError] when none came. A
     * command failing because of the death does not fail the block; any other failure does. Only
     * the returned death is handled: another one during the block still fails the test.
     */
    suspend fun expectDeath(
        kind: AppDeath.Kind? = null,
        timeout: Duration = timeouts.wait,
        block: suspend () -> Unit,
    ): AppDeath = expectedDeath(this, null, kind, timeout, "Device.expectDeath", block)

    /** [App.awaitVisible]. */
    internal suspend fun awaitAppVisible(
        packageName: String,
        timeout: Duration,
    ) {
        ensureTapBound("App.awaitVisible")
        admitted("App.awaitVisible") {
            val result =
                rpcExecute(timeout) {
                    waitAppVisible = WaitAppVisible.newBuilder().setPackageName(packageName).build()
                }
            if (result.hasError()) {
                if (result.error.code != ErrorCodeProto.ERR_WAIT_TIMEOUT) {
                    throw CommandException.of(result, "wait_app_visible", serial, null)
                }
                throw WaitTimeoutException.of(
                    result,
                    "package $packageName to be in the foreground",
                    serial,
                    "currentPackage=${observeOrNull { infoInner() }?.currentPackage}",
                )
            }
        }
    }

    /** [App.awaitScreenStable] and its single-signal shorthands. */
    internal suspend fun awaitScreenStable(
        packageName: String,
        stableFor: Duration,
        timeout: Duration,
        signal: StabilitySignal,
    ) {
        ensureTapBound("App.awaitScreenStable")
        admitted("App.awaitScreenStable") {
            val result =
                rpcExecute(timeout) {
                    waitScreenStable =
                        WaitScreenStable
                            .newBuilder()
                            .setPackageName(packageName)
                            .setStableForMs(stableFor.inWholeMilliseconds)
                            .setSignal(signal.toProto())
                            .build()
                }
            if (result.hasError()) {
                if (result.error.code != ErrorCodeProto.ERR_WAIT_TIMEOUT) {
                    throw CommandException.of(result, "wait_screen_stable", serial, null)
                }
                val what =
                    when (signal) {
                        StabilitySignal.TREE -> "hierarchy"
                        StabilitySignal.PIXELS -> "pixels"
                        StabilitySignal.ALL -> "screen"
                    }
                throw WaitTimeoutException.of(result, "the $packageName $what to stay unchanged for $stableFor", serial)
            }
        }
    }

    /**
     * Host-side polling for conditions the driver cannot evaluate in one command (cross-device,
     * backend state). Prefer [App.await] / [Screen.await] for UI conditions: they poll on the device in one RPC.
     * Uses [delay], so test-root cancellation and sibling failure cancel the poll promptly.
     * Admitted like any command, so [detachAndReport] waits for an in-flight poll and rejects
     * new polls once close starts; the [condition] runs inside the admission (reentrant), so
     * device helpers called from it do not deadlock. The outcome of its timeout is
     * [CallOutcome.UNKNOWN]: Tap cannot tell what [condition] did.
     */
    suspend fun awaitUntil(
        description: String,
        timeout: Duration = timeouts.wait,
        pollInterval: Duration = timeouts.pollInterval,
        observe: suspend () -> String? = { null },
        condition: suspend () -> Boolean,
    ) {
        ensureTapBound("Device.awaitUntil")
        admitted("Device.awaitUntil") {
            val started = System.nanoTime()
            val deadline = started + timeout.inWholeNanoseconds
            var polls = 0
            while (true) {
                polls++
                if (condition()) return@admitted
                if (System.nanoTime() >= deadline) {
                    val elapsedMs = (System.nanoTime() - started) / 1_000_000
                    // Before observe(), whose own calls may take long.
                    val asked = askForEvidence()
                    throw WaitTimeoutException(
                        description,
                        serial,
                        elapsedMs,
                        polls,
                        observeOrNull { observe() },
                        evidenceId = asked.id,
                        evidenceMissing = asked.missing,
                    )
                }
                delay(pollInterval)
            }
        }
    }

    /**
     * The screen as it was when [failure] happened, from the exception or from the one that
     * caused it. A [TapException] says why when it carries none. A capture that is still running
     * is waited for; the read works after [detach] too, until the connection ends or 16 newer
     * captures displace it ([ServerException] with [FailureReason.UNKNOWN_EVIDENCE]).
     *
     * ```
     * try { pay.tap() } catch (failed: CommandException) {
     *     device.evidence(failed).saveTo(Path.of("artifacts"))
     *     throw failed
     * }
     * ```
     */
    suspend fun evidence(failure: Throwable): ScreenEvidence = client.evidence(failure)

    /** The evidence with this id ([CommandException.evidenceId], [captureEvidence]). */
    suspend fun evidence(evidenceId: String): ScreenEvidence = client.evidence(evidenceId)

    /**
     * Asks for evidence of the screen as it is now and returns its id at once, for a failure the
     * server cannot see (an assertion of the test). The server captures it before any later
     * command of this device; read it with [evidence]. [image] null = the attachment's policy.
     */
    suspend fun captureEvidence(image: Boolean? = null): String {
        ensureTapBound("Device.captureEvidence")
        return admitted("Device.captureEvidence") { requestEvidence(image) }
    }

    /** What the server captures around this device's commands, as set at attach or by [setEvidencePolicy]. */
    @Volatile
    var evidencePolicy: EvidencePolicy? = evidencePolicy
        private set

    /**
     * Changes what the server captures around the inputs from here on, without a new attachment:
     * `beforeInput = true` to start recording the screens around them, `EvidencePolicy()` to go
     * back to the defaults (which captures the screen the last input led to). It replaces the
     * policy: a field left null takes the server's default. Returns the policy now in force, every
     * field set.
     */
    suspend fun setEvidencePolicy(policy: EvidencePolicy): EvidencePolicy {
        ensureTapBound("Device.setEvidencePolicy")
        return admitted("Device.setEvidencePolicy") {
            mapped(serial) {
                client.evidenceStub
                    .withDeadlineAfter(5, TimeUnit.SECONDS)
                    .setEvidencePolicy(
                        SetEvidencePolicyRequest
                            .newBuilder()
                            .setClientConnectionId(ownerConnection.id)
                            .setAttachedDeviceId(attachedDeviceId)
                            .setPolicy(policy.toProto())
                            .build(),
                    ).policy
                    .toModel()
            }.also { evidencePolicy = it }
        }
    }

    private suspend fun requestEvidence(image: Boolean?): String =
        mapped(serial) {
            client.evidenceStub
                .withDeadlineAfter(5, TimeUnit.SECONDS)
                .captureEvidence(
                    CaptureEvidenceRequest
                        .newBuilder()
                        .setClientConnectionId(ownerConnection.id)
                        .setAttachedDeviceId(attachedDeviceId)
                        .apply { if (image != null) setImage(image) }
                        .build(),
                ).evidenceId
        }

    /** Evidence for a wait the client polls, as the policy asks; never replaces the timeout it is for. */
    internal suspend fun askForEvidence(): AskedEvidence {
        val policy = (currentCoroutineContext()[EvidenceScope]?.policy ?: EvidencePolicy()).over(evidencePolicy)
        if (policy.onFailure == false) return AskedEvidence(null, null)
        return try {
            AskedEvidence(requestEvidence(policy.image), null)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            AskedEvidence(null, failure.message ?: failure.javaClass.simpleName)
        }
    }

    /**
     * Detaches the device. Returns the quarantine detail when the device could not be left
     * clean (the pool keeps it out of circulation), else null. Single-flight: concurrent and
     * duplicate callers share one `Detach` RPC (120 s gRPC deadline, mapped) and one
     * shared completion, including the quarantine detail. Admitted operations finish before the
     * RPC under an explicit total drain bound ([DeviceBounds.drainMs]); operations starting
     * after detach began are rejected locally. A detach invoked from the same admitted operation
     * (for example an [awaitUntil] condition calling detach) fails immediately with
     * [TapUsageException] instead of waiting for itself. Runs under a bounded non-cancellable
     * context so teardown completes even when the caller is cancelled.
     *
     * Drain-timeout contract (fail closed, this device only): when admitted operations are
     * still in flight past the per-instance drain bound, the first caller throws
     * `DEADLINE_EXCEEDED` immediately. The handle is already poisoned (detach started, so every
     * new operation is rejected locally) and exactly one fail-closed job is launched on the
     * explicitly owned per-Device scope (never `GlobalScope`). That job sends one
     * best-effort, bounded `Detach` for this device — the server tears the session down
     * even with the stuck command in flight — then unregisters the handle and publishes the
     * shared terminal failure. The owner [TapConnection] and every other device attached
     * through it are left untouched: one wedged command must not tear down unrelated devices
     * (in JUnit, the connection is shared by every later test). A `Detach` failure or
     * quarantine detail is suppressed into that failure (observable via `suppressed`) without
     * stranding the registry or the scope. Subsequent callers await the same shared
     * completion and receive the same terminal failure instance. The normal path (drain
     * succeeds) issues one bounded `Detach` and returns its quarantine result.
     */
    suspend fun detachAndReport(): String? = lifecycle.detachAndReport()

    /** [detachAndReport] that fails when the device was quarantined. */
    suspend fun detach() {
        detachAndReport()?.let { throw TapException("$serial quarantined on detach: $it") }
    }

    override fun toString(): String = "Device($serial, generation=$generation)"

    /** Runs [block] as an operation that [detach] waits for; see [DeviceLifecycle.admitted]. */
    internal suspend fun <T> admitted(
        operation: String,
        block: suspend () -> T,
    ): T = lifecycle.admitted(operation, block)

    /** Marks this handle invalid after the connection liveness stream ended unexpectedly. */
    internal fun markConnectionInvalid(cause: Throwable) = lifecycle.markConnectionInvalid(cause)

    /** `info()` without re-entering admission (for use inside an already-admitted block). */
    private suspend fun infoInner(): DeviceInfo {
        val result = rpcExecute(timeouts.action) { deviceInfo = DeviceInfoQuery.getDefaultInstance() }
        if (result.hasError()) throw CommandException.of(result, "info", serial, null)
        return result.deviceInfo.toModel()
    }

    /**
     * The one `Execute` RPC every command goes through: [build] sets the `op`; [timeout] becomes
     * the command timeout unless [build] sets one, and the gRPC deadline allows
     * [RPC_DEADLINE_SLACK_MS] on top. Does not admit; callers run it inside [admitted].
     */
    private suspend fun rpcExecute(
        timeout: Duration,
        build: Command.Builder.() -> Unit,
    ): CommandResult = rpcExecute(command(timeout, build))

    private fun command(
        timeout: Duration,
        build: Command.Builder.() -> Unit,
    ): Command =
        Command
            .newBuilder()
            .setTimeoutMs(timeout.inWholeMilliseconds)
            .apply(build)
            .build()

    private suspend fun rpcExecute(command: Command): CommandResult {
        val policy = currentCoroutineContext()[EvidenceScope]?.policy
        return mapped(serial) {
            client.devices
                .withDeadlineAfter(command.timeoutMs + RPC_DEADLINE_SLACK_MS, TimeUnit.MILLISECONDS)
                .execute(
                    ExecuteRequest
                        .newBuilder()
                        .setClientConnectionId(ownerConnection.id)
                        .setAttachedDeviceId(attachedDeviceId)
                        .setCommand(command)
                        .apply { if (policy != null) setEvidence(policy.toProto()) }
                        .build(),
                ).result
        }
    }

    /** Best-effort diagnostics for a timeout message: null on failure, but never swallows cancellation. */
    private suspend fun <T> observeOrNull(block: suspend () -> T): T? =
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }

    companion object {
        internal suspend fun attachDevice(
            connection: TapConnection,
            serials: List<String>,
            timeouts: Timeouts,
            options: DeviceOptions,
            bounds: DeviceBounds = DeviceBounds(),
        ): Device {
            ensureTapBound("Device.attachDevice")
            connection.ensureUsable("Device.attachDevice")
            val request =
                AttachRequest
                    .newBuilder()
                    .setClientConnectionId(connection.id)
                    .setSerial(serials.first())
                    .addAllAlternativeSerials(serials.drop(1))
                    .setDefaultTimeoutMs(timeouts.action.inWholeMilliseconds)
                    .setDriverStart(
                        if (options.driverStart == DriverStart.COLD) {
                            io.github.noamcohen48.tap.api.v1.DriverStartPolicy.DRIVER_START_COLD
                        } else {
                            io.github.noamcohen48.tap.api.v1.DriverStartPolicy.DRIVER_START_AUTO
                        },
                    ).apply {
                        // Absent = fail at once when another session holds the device.
                        if (options.waitForDevice.isPositive()) setLeaseTimeoutMs(options.waitForDevice.inWholeMilliseconds)
                        if (options.skipDriverInstall) setSkipDriverInstall(true)
                        if (options.inspectQuarantined) setInspectQuarantined(true)
                        // Absent = the server captures the device log.
                        if (!options.captureLogs) setCaptureLogs(false)
                        if (options.evidence != EvidencePolicy()) setEvidence(options.evidence.toProto())
                        if (!options.learn) setLearn(false)
                    }.build()
            val response =
                mapped(serials.singleOrNull()) {
                    connection.client.devices
                        .withDeadlineAfter(180 + options.waitForDevice.inWholeSeconds, TimeUnit.SECONDS)
                        .attach(request)
                }
            return Device(
                connection,
                response.attachedDeviceId,
                response.serial,
                response.generation,
                timeouts,
                bounds,
                quarantineReason = if (response.hasQuarantineReason()) response.quarantineReason else null,
                driverReused = if (response.hasDriverReused()) response.driverReused else null,
                learnedPackages = response.learnedPackagesList.toList(),
                evidencePolicy = options.evidence,
            )
        }
    }
}

/** Lower-case hex SHA-256 of [bytes]. */
internal fun sha256Hex(bytes: ByteArray): String =
    java.util.HexFormat
        .of()
        .formatHex(
            java.security.MessageDigest
                .getInstance("SHA-256")
                .digest(bytes),
        )
