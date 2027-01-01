package io.github.noamcohen48.tap.driver

import android.app.Instrumentation
import android.graphics.Point
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import io.github.noamcohen48.tap.api.v1.AwaitNotification
import io.github.noamcohen48.tap.api.v1.AwaitToast
import io.github.noamcohen48.tap.api.v1.Reachable
import io.github.noamcohen48.tap.api.v1.ReadToastHistory
import io.github.noamcohen48.tap.api.v1.ToastHistory
import io.github.noamcohen48.tap.api.v1.ChoosePermission
import io.github.noamcohen48.tap.api.v1.ClearText
import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.Count
import io.github.noamcohen48.tap.api.v1.DeviceInfo
import io.github.noamcohen48.tap.api.v1.DeviceInfoQuery
import io.github.noamcohen48.tap.api.v1.DeviceNotification
import io.github.noamcohen48.tap.api.v1.DismissKeyguard
import io.github.noamcohen48.tap.api.v1.DismissNotification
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
import io.github.noamcohen48.tap.api.v1.LongTap
import io.github.noamcohen48.tap.api.v1.MultiTap
import io.github.noamcohen48.tap.api.v1.NotificationList
import io.github.noamcohen48.tap.api.v1.OpenNotification
import io.github.noamcohen48.tap.api.v1.OpenSystemPanel
import io.github.noamcohen48.tap.api.v1.OutsideTouch
import io.github.noamcohen48.tap.api.v1.PerformAccessibilityAction
import io.github.noamcohen48.tap.api.v1.PerformImeAction
import io.github.noamcohen48.tap.api.v1.PermissionPrompt
import io.github.noamcohen48.tap.api.v1.Pinch
import io.github.noamcohen48.tap.api.v1.PressKey
import io.github.noamcohen48.tap.api.v1.Scroll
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
import io.github.noamcohen48.tap.api.v1.Swipe
import io.github.noamcohen48.tap.api.v1.Tap
import io.github.noamcohen48.tap.api.v1.TapOutsidePanel
import io.github.noamcohen48.tap.api.v1.TimedPress
import io.github.noamcohen48.tap.api.v1.Toast
import io.github.noamcohen48.tap.api.v1.TypeText
import io.github.noamcohen48.tap.api.v1.UnfreezeRotation
import io.github.noamcohen48.tap.api.v1.WaitAppVisible
import io.github.noamcohen48.tap.api.v1.WaitGone
import io.github.noamcohen48.tap.api.v1.WaitPermissionPrompt
import io.github.noamcohen48.tap.api.v1.WaitScreenStable
import io.github.noamcohen48.tap.api.v1.WaitCount
import io.github.noamcohen48.tap.api.v1.WaitReachable
import io.github.noamcohen48.tap.api.v1.WaitStable
import io.github.noamcohen48.tap.api.v1.WaitState
import io.github.noamcohen48.tap.api.v1.WaitVisible
import io.github.noamcohen48.tap.driver.engine.CommandContext
import io.github.noamcohen48.tap.protocol.isMutation
import io.github.noamcohen48.tap.protocol.CommandFailure
import io.github.noamcohen48.tap.protocol.CommandHandler
import io.github.noamcohen48.tap.protocol.ErrorDetail
import io.github.noamcohen48.tap.protocol.InvalidCommandException
import io.github.noamcohen48.tap.protocol.Responses
import io.github.noamcohen48.tap.protocol.dispatch
import io.github.noamcohen48.tap.protocol.selectors
import io.github.noamcohen48.tap.protocol.stamped
import io.github.noamcohen48.tap.wire.v1.ArtifactInfo
import io.github.noamcohen48.tap.wire.v1.CaptureEvidence
import io.github.noamcohen48.tap.wire.v1.CaptureScreenshot
import io.github.noamcohen48.tap.wire.v1.CapturedEvidence
import io.github.noamcohen48.tap.wire.v1.Request
import io.github.noamcohen48.tap.wire.v1.Response
import io.github.noamcohen48.tap.wire.v1.SyncBootstrap
import io.github.noamcohen48.tap.wire.v1.SyncPoll
import io.github.noamcohen48.tap.wire.v1.SyncState
import java.util.IdentityHashMap

/**
 * Turns an accepted, screened [Request] into its terminal [Response]: selector compilation,
 * then the typed [CommandHandler] dispatch to the command groups.
 * Handlers return their result or throw [CommandFailure]; a `StaleObjectException` is
 * [staleElement], by whether the mutation gate had opened ([mappingStaleElements]). This is the only place responses are
 * built. Every response is stamped with its duration and the request identity it answers.
 */
internal class DriverCommandEngine(
    instrumentation: Instrumentation,
    device: UiDevice,
    faults: FaultHooks,
    private val sync: SyncProviderClient,
) {
    private val compiler = SelectorCompiler()
    private val objects = UiObjectAccess(device)
    private val visibleBounds = VisibleBounds(instrumentation.context)
    private val reachability = TouchReachability { instrumentation.uiAutomation }
    private val aim = InputAim()
    private val displays = TouchDisplays(instrumentation.context)
    val events = AccessibilityEvents()
    private val settling = ScreenSettling(instrumentation, VisibleBounds(instrumentation.context))
    private val toasts = ToastWatcher(instrumentation) { event ->
        settling.onEvent(event)
        events.onEvent(event)
    }
    private val gestures =
        GestureCommands(
            instrumentation,
            objects,
            reachability,
            visibleBounds,
            OutsidePanel(instrumentation.context) { instrumentation.uiAutomation },
            faults,
            toasts,
            aim,
            displays,
        )
    private val textInput = TextInputCommands(instrumentation, objects, aim)
    private val rotation = RotationCommands(instrumentation, device)
    private val screen = ScreenCommands(instrumentation)
    private val permissions = PermissionCommands(device, displays)
    private val waits = WaitCommands(device, objects, settling)
    private val narrowing = SelectorNarrowingReader(compiler, objects)
    private val keyboard = KeyboardCommands(instrumentation, objects, aim)
    private val accessibilityActions = AccessibilityActionCommands(objects, aim)
    private val clipboard = ClipboardCommands(instrumentation)
    private val location = LocationCommands(instrumentation)
    private val notifications = NotificationCommands(instrumentation)
    private val queries =
        QueryCommands(
            device,
            objects,
            visibleBounds,
            screen,
            keyboard,
            rotation,
            DeviceConditionsReader(instrumentation),
            DeviceMetadataReader.from(instrumentation),
        )
    private val screenStability = ScreenStability(instrumentation)
    private val artifacts = ArtifactCommands(instrumentation, device, objects, visibleBounds)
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
            return inputWithoutIdleWait(context, request, generation) ?: run(context, request, generation)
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
        val response = settling.withoutIdleWait { run(context, request, generation, explain = false) }
        if (!response.result.hasError() || context.mutationStarted) return response
        settling.forgetUnsettled()
        return null
    }

    private fun run(
        context: CommandContext,
        request: Request,
        generation: Long,
        explain: Boolean = true,
    ): Response {
        var compiledOk = false
        aim.take()
        val taps = mutableListOf<ObservedTap>()
        val response =
            try {
                val compiled = compileSelectors(request).also { compiledOk = true }
                context.checkpoint()
                mappingStaleElements({ context.mutationStarted }) {
                    request.dispatch(Handlers(context, compiled, if (request.command.fast) Pace.FAST else Pace.NORMAL) { tap -> taps.add(tap) })
                }
            } catch (failure: CommandFailure) {
                Responses.failure(
                    failure.code,
                    detail = failure.detail,
                    message = failure.remoteMessage,
                    matchCount = failure.matchCount,
                    lastState = failure.lastState,
                    conditionHolds = failure.conditionHolds,
                    narrowing = if (compiledOk && explain) explainMiss(context, request, failure) else null,
                )
            }
        val stamped = response.stamped(context.elapsed(), context.requestId, generation)
        val target = aim.take()
        if (!request.hasCommand() || !request.command.isMutation) return stamped
        val result = stamped.result.toBuilder().setMutationStarted(context.mutationStarted)
        target?.let(result::setInputTarget)
        val now = System.nanoTime()
        return stamped.toBuilder().setResult(result).addAllTapContacts(taps.map { tap ->
            tap.contact.toBuilder().setAgeNs(now - tap.timeNs).build()
        }).build()
    }

    /**
     * Why the command's selector resolved no node, for a `NOT_FOUND` or a `NO_MATCH` wait timeout
     * before any input was sent. Read once from the screen as it is now, within the narrowing's
     * time budget; never fails the response. Not for `snapshot`: a host loop polling a node into
     * existence gets `NOT_FOUND` on every poll and would pay the lookups each time.
     */
    private fun explainMiss(
        context: CommandContext,
        request: Request,
        failure: CommandFailure,
    ): SelectorNarrowing? {
        val missed =
            failure.code == ErrorCode.ERR_NOT_FOUND ||
                (failure.code == ErrorCode.ERR_WAIT_TIMEOUT && failure.detail == ErrorDetail.NO_MATCH)
        if (!missed || context.mutationStarted || request.bodyCase != Request.BodyCase.COMMAND) return null
        if (request.command.opCase == Command.OpCase.SNAPSHOT) return null
        return narrowing.explain(request.command.selectors, context::nowMs)
    }

    /**
     * Compiles every selector the command carries, once for the whole request. Package
     * ownership is already an ordinary predicate in the selector tree. The result is what every
     * poll of the command reuses. Session identity,
     * the timeout range and the shared structural validation already ran on the reader lane
     * (`RequestScreening`), so a request that reaches this point is well formed. A denied
     * selector never touches UI.
     */
    private fun compileSelectors(request: Request): CompiledSelectors {
        val compiled = CompiledSelectors(compiler)
        try {
            if (request.bodyCase == Request.BodyCase.COMMAND) request.command.selectors.forEach(compiled::add)
        } catch (invalid: InvalidCommandException) {
            throw invalid.toFailure()
        }
        return compiled
    }

    /**
     * The request's compiled selectors, keyed by the (immutable) wire message instance the
     * command carries. A selector not seen by [add] is compiled on first use.
     */
    private class CompiledSelectors(
        private val compiler: SelectorCompiler,
    ) {
        private val bySelector = IdentityHashMap<Selector, CompiledSelector>()

        fun add(selector: Selector) {
            bySelector[selector] = compiler.compile(selector)
        }

        operator fun get(selector: Selector): CompiledSelector =
            bySelector.getOrPut(selector) {
                try {
                    compiler.compile(selector)
                } catch (invalid: InvalidCommandException) {
                    throw invalid.toFailure()
                }
            }
    }

    private inner class Handlers(
        private val context: CommandContext,
        private val selectors: CompiledSelectors,
        private val pace: Pace,
        private val observeTap: (ObservedTap) -> Unit,
    ) : CommandHandler {
        override fun health() = Unit

        override fun screenshot(command: CaptureScreenshot): ArtifactInfo =
            artifacts.screenshot(context, if (command.hasElement()) selectors[command.element] else null, command.includeSnapshot, command.format)

        override fun captureEvidence(command: CaptureEvidence): CapturedEvidence = evidence.capture(context, command)

        override fun syncBootstrap(command: SyncBootstrap): SyncState = sync.bootstrap(context, command)

        override fun syncPoll(command: SyncPoll): SyncState = sync.poll(context, command)

        override fun deviceInfo(command: DeviceInfoQuery): DeviceInfo = queries.deviceInfo()

        override fun pressKey(command: PressKey) = gestures.pressKey(context, command, pace)

        override fun openSystemPanel(command: OpenSystemPanel) = gestures.openSystemPanel(context, command)

        override fun setOrientation(command: SetOrientation) = rotation.setOrientation(context, command)

        override fun setDisplayRotation(command: SetDisplayRotation) = rotation.setDisplayRotation(context, command)

        override fun unfreezeRotation(command: UnfreezeRotation) = rotation.unfreezeRotation(context)

        override fun dismissKeyguard(command: DismissKeyguard) = screen.dismissKeyguard(context)

        override fun waitPermissionPrompt(command: WaitPermissionPrompt): PermissionPrompt = permissions.waitPrompt(context)

        override fun choosePermission(command: ChoosePermission) = permissions.choose(context, command.choice, command.accuracy)

        override fun hideKeyboard(command: HideKeyboard) = keyboard.hide(context, pace)

        override fun performImeAction(command: PerformImeAction) = keyboard.performImeAction(context, selectors[command.selector])

        override fun performAccessibilityAction(command: PerformAccessibilityAction) =
            accessibilityActions.perform(context, selectors[command.selector], command)

        override fun setProgress(command: SetProgress) =
            accessibilityActions.setProgress(context, selectors[command.selector], command.value)

        override fun setLocation(command: SetLocation) = location.set(context, command)

        override fun setClipboard(command: SetClipboard) = clipboard.set(context, command.text)

        override fun getClipboard(command: GetClipboard): String = clipboard.get(context)

        override fun awaitToast(command: AwaitToast): Toast = toasts.await(context, command)

        override fun readToastHistory(command: ReadToastHistory): ToastHistory = toasts.history.read(command)

        override fun awaitNotification(command: AwaitNotification): DeviceNotification = notifications.await(context, command.match)

        override fun listNotifications(command: ListNotifications): NotificationList = notifications.list(context)

        override fun openNotification(command: OpenNotification) = notifications.open(context, command)

        override fun dismissNotification(command: DismissNotification) = notifications.dismiss(context, command.match)

        override fun dumpHierarchy(command: DumpHierarchy): String = artifacts.dumpHierarchy()

        override fun exists(command: Exists): Boolean = queries.exists(context, selectors[command.selector])

        override fun count(command: Count): Int = queries.count(context, selectors[command.selector])

        override fun snapshot(command: Snapshot): ElementSnapshot = queries.snapshot(selectors[command.selector])

        override fun snapshots(command: Snapshots): ElementSnapshotList = queries.snapshots(context, selectors[command.selector])

        override fun reachable(command: Reachable): Boolean = queries.reachable(context, probe(command.selector))

        override fun waitReachable(command: WaitReachable) =
            waits.waitReachable(context, selectors[command.selector], probe(command.selector))

        /** The check a tap on [selector]'s node makes before input, at the point it would touch. */
        private fun probe(selector: Selector) =
            ReachabilityProbe(
                resolve = { objects.resolve(selectors[selector]).let { it.element to it.errorCode } },
                coverOf = { element ->
                    val bounds = visibleBounds.of(element.accessibilityNodeInfo)
                    reachability.coverOf(element, Point(bounds.centerX(), bounds.centerY()))
                },
                recycle = UiObject2::recycle,
            )

        override fun waitVisible(command: WaitVisible) =
            waits.waitVisible(context, selectors[command.selector], exactlyOne = command.exactlyOne)

        override fun waitGone(command: WaitGone) = waits.waitGone(context, selectors[command.selector])

        override fun waitCount(command: WaitCount) =
            waits.waitCount(context, selectors[command.selector], command.expected)

        override fun waitStable(command: WaitStable) {
            val stable = command.stableForMs
            when (command.predicateCase) {
                WaitStable.PredicateCase.VISIBLE -> waits.waitVisible(context, selectors[command.visible.selector], command.visible.exactlyOne, stable)
                WaitStable.PredicateCase.GONE -> waits.waitGone(context, selectors[command.gone.selector], stable)
                WaitStable.PredicateCase.COUNT -> waits.waitCount(context, selectors[command.count.selector], command.count.expected, stable)
                WaitStable.PredicateCase.STATE -> waits.waitState(context, selectors[command.state.selector], command.state, queries::snapshotOf, stable)
                WaitStable.PredicateCase.REACHABLE ->
                    waits.waitReachable(context, selectors[command.reachable.selector], probe(command.reachable.selector), stable)
                else -> error("Validated stable wait has no predicate")
            }
        }

        override fun waitState(command: WaitState) =
            waits.waitState(context, selectors[command.selector], command, queries::snapshotOf)

        override fun waitAppVisible(command: WaitAppVisible) = waits.waitAppVisible(context, command)

        override fun waitScreenStable(command: WaitScreenStable) = screenStability.waitScreenStable(context, command)

        override fun tap(command: Tap) = gestures.tap(context, command, selectors[command.selector], pace, observeTap)

        override fun longTap(command: LongTap) = gestures.longTap(context, selectors[command.selector], pace, observeTap)

        override fun multiTap(command: MultiTap) = gestures.multiTap(context, command, selectors[command.selector], pace, observeTap)

        override fun hold(command: TimedPress) = gestures.hold(context, command, selectors[command.selector], pace, observeTap)

        override fun tapOutsidePanel(command: TapOutsidePanel): OutsideTouch =
            gestures.tapOutsidePanel(context, command, selectors[command.selector], pace, observeTap)

        override fun setText(command: SetText) = textInput.setText(context, command, selectors[command.selector])

        override fun typeText(command: TypeText) = textInput.typeText(context, command, pace)

        override fun clearText(command: ClearText) = textInput.clearText(context, selectors[command.selector])

        override fun swipe(command: Swipe) = gestures.swipe(context, command, selectors[command.selector])

        override fun scroll(command: Scroll) {
            gestures.scroll(context, command, selectors[command.selector], pace)
        }

        override fun scrollObserved(command: Scroll) = gestures.scroll(context, command, selectors[command.selector], pace)

        override fun doubleTap(command: DoubleTap) = gestures.doubleTap(context, selectors[command.selector], pace, observeTap)

        override fun drag(command: Drag) = gestures.drag(context, selectors[command.selector], selectors[command.target], pace)

        override fun pinch(command: Pinch) = gestures.pinch(context, command, selectors[command.selector])

        override fun fling(command: Fling) = gestures.fling(context, command, selectors[command.selector], pace)
    }
}
