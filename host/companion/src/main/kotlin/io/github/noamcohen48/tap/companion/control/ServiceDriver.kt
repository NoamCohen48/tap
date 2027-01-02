package io.github.noamcohen48.tap.companion.control

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.CommandResult
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.companion.SETTINGS_PACKAGE
import io.github.noamcohen48.tap.companion.TapLog
import io.github.noamcohen48.tap.driver.ScreenEngine
import io.github.noamcohen48.tap.driver.ScrollWatch
import io.github.noamcohen48.tap.driver.TouchDisplays
import io.github.noamcohen48.tap.driver.TraversalCompiler
import io.github.noamcohen48.tap.driver.engine.Clock
import io.github.noamcohen48.tap.driver.engine.CommandPipeline
import io.github.noamcohen48.tap.driver.engine.Outbound
import io.github.noamcohen48.tap.driver.engine.PipelineListener
import io.github.noamcohen48.tap.driver.engine.RequestScreening
import io.github.noamcohen48.tap.host.CommandTransportException
import io.github.noamcohen48.tap.host.RemoteCommandException
import io.github.noamcohen48.tap.host.TransmissionState
import io.github.noamcohen48.tap.protocol.Requests
import io.github.noamcohen48.tap.protocol.withEnvelope
import io.github.noamcohen48.tap.wire.v1.Response
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * The driver's engine inside Ask Tap, on an accessibility service. Commands go through the same
 * [CommandPipeline] as in the test driver, without a connection: one at a time, each with a deadline, and
 * cancelled only while nothing was sent.
 */
internal class ServiceDriver(private val service: AccessibilityService) : PhoneDriver {
    private val screen = ServiceScreen(service)
    private val scrolls = ScrollWatch()
    private val displays = TouchDisplays(service) { it == Display.DEFAULT_DISPLAY }
    private val engine = ScreenEngine(
        screen, ServiceElements(screen), TraversalCompiler,
        ServiceElementTouch(DispatchedTouch(service), displays::density), displays, scrolls,
    )
    private val waiting = ConcurrentHashMap<Long, CompletableDeferred<Response>>()
    private val ids = AtomicLong()

    /** Android never came back from a command. This driver takes no more of them. */
    @Volatile var stuck = false
        private set

    private val pipeline = CommandPipeline(
        clock = Clock(SystemClock::elapsedRealtime),
        sink = { message -> if (message is Outbound.TerminalResponse) waiting.remove(message.requestId)?.complete(message.response) },
        listener = object : PipelineListener {
            override fun onPoisoned(reason: String) {
                stuck = true
                TapLog.add("phone", "Phone control is stuck: $reason")
            }
            override fun onWriteFailed(error: Throwable) = TapLog.fail("phone", "Answering a command", error)
        },
        threadNamePrefix = "phone-control",
    ).start()

    override suspend fun execute(command: Command, timeoutMs: Long): CommandResult {
        val id = ids.incrementAndGet()
        val request = Requests.of(command).withEnvelope(SESSION, GENERATION, timeoutMs)
        val answer = CompletableDeferred<Response>()
        val response = RequestScreening.screen(request, SESSION, GENERATION) ?: run {
            waiting[id] = answer
            val admission = pipeline.submit(id, timeoutMs) { context ->
                screen.idleTimeoutMs = if (command.responsiveUi || command.fast) 0 else IDLE_TIMEOUT_MS
                engine.run(context, request, GENERATION) { turn -> ServiceHandlers(engine, turn) }
            }
            try {
                if (admission == CommandPipeline.Admission.CLOSED) throw switchedOff(command, id)
                answer.await()
            } finally {
                if (waiting.remove(id) != null) pipeline.cancel(id)
            }
        }
        if (response.result.hasError()) {
            throw RemoteCommandException.from(response, command.opCase.name, id, GENERATION, timeoutMs = timeoutMs)
        }
        return response.result
    }

    override fun openApp(launcher: String) {
        val component = requireNotNull(ComponentName.unflattenFromString(launcher)) { "Invalid app launcher." }
        start(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(component))
    }

    override fun openSettings() = start(Intent(Settings.ACTION_SETTINGS).setPackage(SETTINGS_PACKAGE).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK))

    private fun start(intent: Intent) = try {
        service.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
    } catch (failure: RuntimeException) { // Not there any more, or not for other apps to open.
        throw IllegalStateException("Android could not open this app.", failure)
    }

    fun onEvent(event: AccessibilityEvent) {
        screen.onEvent(event)
        scrolls.onEvent(event)
    }

    /** What waits is answered as cancelled. An action that Android already accepted can still finish. */
    fun close() {
        pipeline.discardQueued()
        thread(name = "phone-control-end") { pipeline.awaitTermination(END_MS) }
    }

    private fun switchedOff(command: Command, id: Long) = CommandTransportException(
        ErrorCode.ERR_TRANSPORT_LOST, command.opCase.name, id, GENERATION, TransmissionState.NOT_WRITTEN,
        IllegalStateException("Phone control was switched off."),
    )

    private companion object {
        const val SESSION = "ask-tap"
        const val GENERATION = 1L

        const val END_MS = 10_000L

        /** As the test driver waits for a screen that keeps changing. */
        const val IDLE_TIMEOUT_MS = 1_000L
    }
}
