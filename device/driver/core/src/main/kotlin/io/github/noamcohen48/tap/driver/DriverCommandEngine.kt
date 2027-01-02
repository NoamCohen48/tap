package io.github.noamcohen48.tap.driver

import android.app.Instrumentation
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import io.github.noamcohen48.tap.api.v1.AwaitNotification
import io.github.noamcohen48.tap.api.v1.AwaitToast
import io.github.noamcohen48.tap.api.v1.ChoosePermission
import io.github.noamcohen48.tap.api.v1.DeviceInfo
import io.github.noamcohen48.tap.api.v1.DeviceInfoQuery
import io.github.noamcohen48.tap.api.v1.DeviceNotification
import io.github.noamcohen48.tap.api.v1.DismissKeyguard
import io.github.noamcohen48.tap.api.v1.DismissNotification
import io.github.noamcohen48.tap.api.v1.GetClipboard
import io.github.noamcohen48.tap.api.v1.HideKeyboard
import io.github.noamcohen48.tap.api.v1.ListNotifications
import io.github.noamcohen48.tap.api.v1.NotificationList
import io.github.noamcohen48.tap.api.v1.OpenNotification
import io.github.noamcohen48.tap.api.v1.PermissionPrompt
import io.github.noamcohen48.tap.api.v1.PressKey
import io.github.noamcohen48.tap.api.v1.ReadToastHistory
import io.github.noamcohen48.tap.api.v1.SetClipboard
import io.github.noamcohen48.tap.api.v1.SetDisplayRotation
import io.github.noamcohen48.tap.api.v1.SetLocation
import io.github.noamcohen48.tap.api.v1.SetOrientation
import io.github.noamcohen48.tap.api.v1.Toast
import io.github.noamcohen48.tap.api.v1.ToastHistory
import io.github.noamcohen48.tap.api.v1.TypeText
import io.github.noamcohen48.tap.api.v1.UnfreezeRotation
import io.github.noamcohen48.tap.api.v1.WaitPermissionPrompt
import io.github.noamcohen48.tap.api.v1.WaitScreenStable
import io.github.noamcohen48.tap.driver.engine.CommandContext
import io.github.noamcohen48.tap.protocol.isMutation
import io.github.noamcohen48.tap.protocol.selectors
import io.github.noamcohen48.tap.wire.v1.ArtifactInfo
import io.github.noamcohen48.tap.wire.v1.CaptureEvidence
import io.github.noamcohen48.tap.wire.v1.CaptureScreenshot
import io.github.noamcohen48.tap.wire.v1.CapturedEvidence
import io.github.noamcohen48.tap.wire.v1.Request
import io.github.noamcohen48.tap.wire.v1.Response
import io.github.noamcohen48.tap.wire.v1.SyncBootstrap
import io.github.noamcohen48.tap.wire.v1.SyncPoll
import io.github.noamcohen48.tap.wire.v1.SyncState

/**
 * Turns an accepted, screened [Request] into its terminal [Response] inside the instrumentation: the
 * [ScreenEngine] both kinds of driver share, the idle waits around it, and the commands that only a test
 * driver has the rights for.
 */
internal class DriverCommandEngine(
    instrumentation: Instrumentation,
    device: UiDevice,
    faults: FaultHooks,
    private val sync: SyncProviderClient,
) {
    private val screen = UiScreen(instrumentation, device)
    private val displays = TouchDisplays(instrumentation.context, EventDisplay::canTarget)
    val events = AccessibilityEvents()
    private val settling = ScreenSettling(instrumentation, VisibleBounds(instrumentation.context))
    private val scrolls = ScrollWatch()
    private val toasts = ToastWatcher(instrumentation) { event ->
        settling.onEvent(event)
        events.onEvent(event)
        scrolls.onEvent(event)
    }
    private val engine =
        ScreenEngine(
            screen,
            UiObjectAccess(device),
            NativeSelectorCompiler(),
            UiElementTouch(
                instrumentation,
                PointerGestures(InjectedStrokes(FingerInjector { instrumentation.uiAutomation }), displays::density),
            ),
            displays,
            scrolls,
            settling,
            faults,
        )
    private val keys = KeyCommands(instrumentation)
    private val rotation = RotationCommands(instrumentation, device)
    private val lockScreen = ScreenCommands(instrumentation)
    private val permissions = PermissionCommands(device, displays)
    private val keyboard = KeyboardCommands(instrumentation)
    private val clipboard = ClipboardCommands(instrumentation)
    private val location = LocationCommands(instrumentation)
    private val notifications = NotificationCommands(instrumentation)
    private val deviceInfo =
        DeviceInfoReader(
            device,
            lockScreen,
            keyboard,
            rotation,
            DeviceConditionsReader(instrumentation),
            DeviceMetadataReader.from(instrumentation),
        )
    private val screenStability = ScreenStability(instrumentation)
    private val artifacts = ArtifactCommands(instrumentation, engine.dump, engine.objects, engine.visibleBounds)
    private val commandEnds = CommandEnds()
    private val evidence = EvidenceCommands(instrumentation, artifacts, commandEnds, toasts.history)

    @Volatile private var syncUsed = false
    private var toastGeneration: Long? = null

    /** Sync provider work is deferred: never reuse a process that may retain a provider call. */
    fun closeForReuse() {
        check(!syncUsed) { "Sessions using synchronization require a cold driver" }
        check(evidence.idle) { "A screen read is still running" }
        location.close()
        toasts.reset()
    }

    /** Runs on the pipeline executor. Deadlines are measured from [CommandContext.acceptedAtMs]. */
    fun execute(
        context: CommandContext,
        request: Request,
        generation: Long,
    ): Response {
        // Events can arrive while a reusable runtime is parked: never expose them to its next owner.
        if (toastGeneration != generation) {
            toasts.reset()
            toastGeneration = generation
        }
        if (request.hasSyncBootstrap() || request.hasSyncPoll()) syncUsed = true
        val configurator = Configurator.getInstance()
        val idleTimeout = configurator.waitForIdleTimeout
        val input = request.hasCommand() && request.command.isMutation
        try {
            if (input) settling.beforeInput()
            if (request.command.responsiveUi || request.command.fast) configurator.waitForIdleTimeout = 0
            if (request.command.fast) settling.beforeFast(context.waitBudget(), input)
            return inputWithoutIdleWait(context, request, generation) ?: engine.run(context, request, generation, handlers = ::Handlers)
        } finally {
            configurator.waitForIdleTimeout = idleTimeout
            if (input) settling.afterInput()
            if (request.hasCommand()) commandEnds.ended(context.requestId, context.nowMs())
        }
    }

    /**
     * An input to a node on a screen that a wait just left at rest needs no idle wait to find it.
     * Null when it was not tried, or when it was refused before anything was sent (no match,
     * several, covered): only the ordinary lookup, after the idle wait, may say so.
     */
    private fun inputWithoutIdleWait(
        context: CommandContext,
        request: Request,
        generation: Long,
    ): Response? {
        if (!request.hasCommand() || !request.command.isMutation || request.command.selectors.isEmpty()) return null
        if (!settling.available || !settling.isSettled) return null
        val response = settling.withoutIdleWait { engine.run(context, request, generation, explain = false, handlers = ::Handlers) }
        if (!response.result.hasError() || context.mutationStarted) return response
        settling.forgetUnsettled()
        return null
    }

    private inner class Handlers(
        turn: CommandTurn,
    ) : ScreenHandlers(engine, turn) {
        private val context = turn.context
        private val selectors = turn.selectors
        private val pace = turn.pace

        override fun health() = Unit

        override fun screenshot(command: CaptureScreenshot): ArtifactInfo =
            artifacts.screenshot(context, if (command.hasElement()) selectors[command.element] else null, command.includeSnapshot, command.format)

        override fun captureEvidence(command: CaptureEvidence): CapturedEvidence = evidence.capture(context, command)

        override fun syncBootstrap(command: SyncBootstrap): SyncState = sync.bootstrap(context, command)

        override fun syncPoll(command: SyncPoll): SyncState = sync.poll(context, command)

        override fun deviceInfo(command: DeviceInfoQuery): DeviceInfo = deviceInfo.read()

        override fun pressKey(command: PressKey) = keys.pressKey(context, command, pace)

        override fun setOrientation(command: SetOrientation) = rotation.setOrientation(context, command)

        override fun setDisplayRotation(command: SetDisplayRotation) = rotation.setDisplayRotation(context, command)

        override fun unfreezeRotation(command: UnfreezeRotation) = rotation.unfreezeRotation(context)

        override fun dismissKeyguard(command: DismissKeyguard) = lockScreen.dismissKeyguard(context)

        override fun waitPermissionPrompt(command: WaitPermissionPrompt): PermissionPrompt = staleAware { permissions.waitPrompt(context) }

        override fun choosePermission(command: ChoosePermission) = staleAware { permissions.choose(context, command.choice, command.accuracy) }

        override fun hideKeyboard(command: HideKeyboard) = keyboard.hide(context, pace)

        override fun setLocation(command: SetLocation) = location.set(context, command)

        override fun setClipboard(command: SetClipboard) = clipboard.set(context, command.text)

        override fun getClipboard(command: GetClipboard): String = clipboard.get(context)

        override fun awaitToast(command: AwaitToast): Toast = toasts.await(context, command)

        override fun readToastHistory(command: ReadToastHistory): ToastHistory = toasts.history.read(command)

        override fun awaitNotification(command: AwaitNotification): DeviceNotification = notifications.await(context, command.match)

        override fun listNotifications(command: ListNotifications): NotificationList = notifications.list(context)

        override fun openNotification(command: OpenNotification) = notifications.open(context, command)

        override fun dismissNotification(command: DismissNotification) = notifications.dismiss(context, command.match)

        override fun waitScreenStable(command: WaitScreenStable) = screenStability.waitScreenStable(context, command)

        override fun typeText(command: TypeText) = keys.typeText(context, command, pace)
    }
}
