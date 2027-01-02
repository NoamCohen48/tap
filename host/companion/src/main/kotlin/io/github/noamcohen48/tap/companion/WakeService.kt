package io.github.noamcohen48.tap.companion

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import io.github.noamcohen48.tap.companion.control.PhoneControlService
import io.github.noamcohen48.tap.companion.voice.AssistantOverlay
import io.github.noamcohen48.tap.companion.voice.BuiltInSpeech
import io.github.noamcohen48.tap.companion.voice.Conversation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer

internal enum class WakeState(val active: Boolean, val label: Int) {
    OFF(false, R.string.wake_off),
    PREPARING(true, R.string.wake_preparing),
    LISTENING(true, R.string.wake_listening),
    MUTED(true, R.string.wake_muted),
    CAPTURING(true, R.string.wake_capturing),
    RUNNING(true, R.string.wake_running),
    ASKING(true, R.string.wake_asking),
    FAILED(false, R.string.wake_failed);

    /** A request is open, so there is something to stop besides listening itself. */
    val busy: Boolean get() = this == CAPTURING || this == RUNNING || this == ASKING
}

/** User-started foreground microphone session. Recordings are not stored; what was said to Tap is in [TapLog]. */
class WakeService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val runtime get() = application as CompanionApplication
    private val manager get() = getSystemService(NotificationManager::class.java)
    private var session: Job? = null
    private var request: Job? = null
    private var conversation: Conversation? = null
    private var lastResult: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            START -> if (session == null) start()
            CANCEL -> request?.cancel()
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun start() {
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.wake_title), NotificationManager.IMPORTANCE_LOW))
        try {
            startForeground(NOTIFICATION_ID, notification(WakeState.PREPARING), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (failure: SecurityException) {
            fail(failure)
            return
        }
        runtime.wakeState.value = WakeState.PREPARING
        manager.cancel(FAILURE_ID)
        scope.launch(Dispatchers.IO) { keepReady() }
        scope.launch { runtime.phone.problem.collect { show() } }
        session = scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    LibVosk.setLogLevel(LogLevel.WARNINGS)
                    Model(installWakeModel(this@WakeService).path).use { model ->
                        Recognizer(model, WAKE_SAMPLE_RATE.toFloat(), WAKE_GRAMMAR).use { wake ->
                            Recognizer(model, WAKE_SAMPLE_RATE.toFloat()).use { dictation -> listen(wake, dictation) }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                fail(failure)
            } catch (failure: LinkageError) {
                fail(failure)
            }
        }
    }

    /**
     * Without phone control through Accessibility, connects now and whenever debugging is switched on or off, so a
     * lost connection is shown at once and comes back by itself. A new version brings a new driver, which takes
     * Android up to a minute to install.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun keepReady() = PhoneControlService.running.flatMapLatest { service ->
        if (service != null || !runtime.wirelessHost.paired) emptyFlow() else debuggingChanges(this)
    }.collectLatest {
        delay(1_500) // Android flips it back at once when it does not trust the network.
        try {
            runtime.wirelessHost.withBridge(wait = true) { TapLog.add("phone", "Ready for requests") }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            TapLog.fail("phone", "Getting ready", failure)
        }
    }

    private suspend fun listen(wake: Recognizer, dictation: Recognizer) {
        val overlay = AssistantOverlay(this) { request?.cancel() }
        val talk = Conversation(runtime, overlay, BuiltInSpeech(dictation, runtime.mic, ::phoneReady), ::phoneReady, ::update) { PhoneAssistant(runtime, it) }
        conversation = talk
        while (true) {
            awaitWakePhrase(wake, runtime.mic, ::phoneReady) { hearing -> update(if (hearing) WakeState.LISTENING else WakeState.MUTED) }
            val turn = scope.launch { lastResult = talk.hold() }
            request = turn
            turn.join()
        }
    }

    private fun fail(reason: Throwable) {
        TapLog.fail("voice", "Listening", reason)
        runtime.wakeState.value = WakeState.FAILED
        // The other notification goes away with the service, and nobody would know that Tap stopped.
        manager.notify(FAILURE_ID, builder(getString(WakeState.FAILED.label)).setAutoCancel(true).build())
        stopSelf()
    }

    private fun phoneReady(): Boolean = getSystemService(PowerManager::class.java).isInteractive &&
        !getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private suspend fun update(state: WakeState) = withContext(Dispatchers.Main.immediate) {
        if (runtime.wakeState.value == state) return@withContext
        runtime.wakeState.value = state
        if (state.busy) lastResult = null
        show()
    }

    private fun show() {
        val state = runtime.wakeState.value
        if (state.active) manager.notify(NOTIFICATION_ID, notification(state))
    }

    private fun notification(state: WakeState): Notification {
        val problem = runtime.phone.currentProblem.takeIf { state == WakeState.LISTENING }
        return builder(problem ?: getString(state.label))
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .apply {
                if (state.busy) addAction(action(R.string.wake_cancel, CANCEL))
                addAction(action(R.string.wake_stop, STOP))
                (problem ?: lastResult)?.let { setStyle(Notification.BigTextStyle().bigText(it)) }
            }
            .build()
    }

    private fun builder(text: String): Notification.Builder {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_tap_mark)
            .setContentTitle(getString(R.string.wake_title))
            .setContentText(text)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setContentIntent(open)
    }

    private fun action(label: Int, name: String): Notification.Action {
        val intent = PendingIntent.getService(this, 0, Intent(this, WakeService::class.java).setAction(name), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Action.Builder(null, getString(label), intent).build()
    }

    override fun onDestroy() {
        scope.cancel()
        conversation?.close()
        if (runtime.wakeState.value.active) runtime.wakeState.value = WakeState.OFF
        super.onDestroy()
    }

    internal companion object {
        private const val START = "start_listening"
        private const val STOP = "stop_listening"
        private const val CANCEL = "cancel_request"
        private const val CHANNEL = "hey_tap"
        private const val NOTIFICATION_ID = 16
        private const val FAILURE_ID = 17

        fun startIntent(context: Context) = Intent(context, WakeService::class.java).setAction(START)
    }
}
