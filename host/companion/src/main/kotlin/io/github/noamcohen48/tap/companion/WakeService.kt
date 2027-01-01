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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer

internal enum class WakeState(val active: Boolean, val label: Int) {
    OFF(false, 0),
    PREPARING(true, R.string.wake_preparing),
    LISTENING(true, R.string.wake_listening),
    CAPTURING(true, R.string.wake_capturing),
    RUNNING(true, R.string.wake_running),
    FAILED(false, R.string.wake_failed),
}

/** User-started foreground microphone session. Neither recordings nor transcripts are stored. */
class WakeService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val runtime get() = application as CompanionApplication
    private val manager get() = getSystemService(NotificationManager::class.java)
    private var job: Job? = null
    private var lastResult: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != START) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (job != null) return START_NOT_STICKY
        val allApps = intent.getBooleanExtra(ALL_APPS, false)
        val selected = intent.getStringArrayListExtra(PACKAGES).orEmpty().toSet()
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.wake_title), NotificationManager.IMPORTANCE_LOW))
        try {
            startForeground(NOTIFICATION_ID, notification(WakeState.PREPARING.label), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (_: SecurityException) {
            runtime.wakeState.value = WakeState.FAILED
            stopSelf()
            return START_NOT_STICKY
        }
        runtime.wakeState.value = WakeState.PREPARING
        job = scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    LibVosk.setLogLevel(LogLevel.WARNINGS)
                    Model(installWakeModel(this@WakeService).path).use { model ->
                        Recognizer(model, WAKE_SAMPLE_RATE.toFloat(), WAKE_GRAMMAR).use { wake ->
                            Recognizer(model, WAKE_SAMPLE_RATE.toFloat()).use { dictation ->
                                while (true) {
                                    val request = listenForTask(wake, dictation, ::phoneReady) { capturing ->
                                        update(if (capturing) WakeState.CAPTURING else WakeState.LISTENING)
                                    }
                                    ensureActive()
                                    if (!phoneReady()) continue
                                    update(WakeState.RUNNING)
                                    runRequest(request, selected, allApps)
                                }
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                runtime.wakeState.value = WakeState.FAILED
                stopSelf()
            } catch (_: LinkageError) {
                runtime.wakeState.value = WakeState.FAILED
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun runRequest(request: String, selected: Set<String>, allApps: Boolean) {
        val message = try {
            runAssistantTask(runtime, request, selected, allApps) {
                check(phoneReady()) { getString(R.string.wake_unlock) }
            }
        } catch (_: TimeoutCancellationException) {
            getString(R.string.task_timeout)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            (failure as? IllegalStateException)?.message ?: getString(R.string.task_connection_error)
        }
        update(WakeState.LISTENING, message)
    }

    private fun phoneReady(): Boolean = getSystemService(PowerManager::class.java).isInteractive &&
        !getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private suspend fun update(state: WakeState, message: String? = null) = withContext(Dispatchers.Main.immediate) {
        runtime.wakeState.value = state
        if (state == WakeState.CAPTURING || state == WakeState.RUNNING) lastResult = null
        if (message != null) lastResult = message
        manager.notify(NOTIFICATION_ID, notification(state.label, lastResult))
    }

    private fun notification(label: Int, message: String? = null): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, AssistantActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 0, Intent(this, WakeService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(getString(R.string.wake_title))
            .setContentText(getString(label))
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, getString(R.string.wake_stop), stop).build())
            .apply { message?.let { setStyle(Notification.BigTextStyle().bigText(it)) } }
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        if (runtime.wakeState.value.active) runtime.wakeState.value = WakeState.OFF
        super.onDestroy()
    }

    internal companion object {
        private const val START = "start_listening"
        private const val STOP = "stop_listening"
        private const val ALL_APPS = "all_apps"
        private const val PACKAGES = "packages"
        private const val CHANNEL = "hey_tap"
        private const val NOTIFICATION_ID = 16

        fun startIntent(context: Context, allApps: Boolean, packages: Set<String>) =
            Intent(context, WakeService::class.java).setAction(START)
                .putExtra(ALL_APPS, allApps).putStringArrayListExtra(PACKAGES, ArrayList(packages))
    }
}
