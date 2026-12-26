package io.github.noamcohen48.tap.daemon.core

import io.github.noamcohen48.tap.host.DeviceSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Closes what one attached device holds (its logs, captures and driver session), each time within a bound. */
internal class DeviceCleanup(
    private val cleanupScope: CoroutineScope,
    private val log: (String) -> Unit,
    /** A device's session is ending and its evidence is complete. */
    private val onSessionEnded: () -> Unit,
) {
    /**
     * Returns null on clean cleanup, otherwise the quarantine detail (failure message or timeout).
     * The close runs in an independent daemon scope because the production [DeviceSession.close]
     * is deliberately NonCancellable. Merely wrapping it in `withTimeoutOrNull` would therefore
     * not bound this caller. On a daemon-side timeout the core close keeps running under its own
     * deadline so it can still journal quarantine and release the lease, while shutdown proceeds
     * to later attached devices.
     */
    suspend fun closeSession(
        device: DaemonDeviceSession,
        timeoutMs: Long,
        label: String,
    ): String? {
        // A session already poisoned by an uncertain reap still closes (the lease must release),
        // but its detach is not clean.
        val poison = runCatching { device.checkUsable() }.exceptionOrNull()
        // The core close gets a slightly shorter deadline than this wait, so a close that honours
        // its own deadline is observed finishing instead of racing the outer timeout.
        val coreTimeoutMs = (timeoutMs - minOf(CLOSE_TIMEOUT_MARGIN_MS, timeoutMs / 10)).coerceAtLeast(1L)
        val close = cleanupScope.async { runCatching { device.close(coreTimeoutMs) } }
        val outcome = withTimeoutOrNull(timeoutMs.coerceAtLeast(1L)) { close.await() }
        if (outcome == null) {
            // Returned, not logged: the caller logs the detach once with this detail.
            val timeoutDetail = "SESSION_CLEANUP_TIMEOUT: $label exceeded ${timeoutMs}ms; cleanup continues under its core deadline"
            close.invokeOnCompletion { error ->
                if (error != null) log("$label eventual cleanup failed: ${error.message}")
            }
            return timeoutDetail
        }
        return outcome.exceptionOrNull()?.let { it.message ?: it.toString() } ?: poison?.let { it.message ?: it.toString() }
    }

    /**
     * Fire-and-forget device cleanup for exhausted shutdown: state is already detached.
     * Best effort: process exit may cut it short; the next attachment recovers a non-terminal journal.
     */
    fun launchDetached(
        device: AttachedDevice,
        timeoutMs: Long,
        label: String,
    ) {
        device.appDeaths.close()
        device.detached.complete(Unit)
        cleanupScope.launch {
            device.closeEvidence(shutdown = true)
            // Detached cleanup already runs in its own job; pass the full core close bound.
            val outcome =
                runCatching {
                    device.closeLogs()
                    device.performance.close()
                    device.systemTrace.close()
                    device.appProfile.close()
                    runCatching { device.microphone.close() }
                    val audioError = runCatching { device.recording.close() }.exceptionOrNull()?.message
                    val coreError = runCatching { device.deviceSession.close(timeoutMs.coerceAtLeast(1L)) }.exceptionOrNull()?.message
                    listOfNotNull(audioError, coreError).takeIf { it.isNotEmpty() }?.joinToString("; ")
                }
            val detail = outcome.getOrNull() ?: outcome.exceptionOrNull()?.message
            log("$label detached cleanup finished" + (detail?.let { " (quarantined: $it)" } ?: ""))
        }
    }

    /** Stop scrcpy before releasing this session's serial lock. An audio failure does not skip
     * driver cleanup; both diagnostics are preserved in the detach detail. */
    suspend fun close(
        device: AttachedDevice,
        timeoutMs: Long,
        shutdown: Boolean,
    ): String? {
        device.appDeaths.close()
        device.detached.complete(Unit)
        // The last command may have failed: its capture is why the caller will read it.
        device.closeEvidence(shutdown)
        onSessionEnded()
        // The logcat child is reaped off the caller's thread; it never fails a detach.
        withContext(Dispatchers.IO) {
            device.closeLogs()
            device.performance.close()
            device.systemTrace.close()
            device.appProfile.close()
        }
        val started = System.nanoTime()
        // The session's own close stops the helper too, so a playback that did not end costs nothing here.
        runCatching { device.microphone.close() }
        if (!shutdown) {
            // Outside shutdown nothing imposes a deadline, so the recorder does not borrow the
            // driver's: reaping scrcpy always ends (SIGTERM, then SIGKILL), and a slow scrcpy must
            // not leave the driver close too little time and quarantine a healthy session.
            val audioError = runCatching { device.recording.close() }.exceptionOrNull()?.message
            val sessionError = closeSession(device.deviceSession, timeoutMs, "attached device ${device.id}")
            return listOfNotNull(audioError, sessionError).takeIf { it.isNotEmpty() }?.joinToString("; ")
        }
        val audioError = runCatching { device.recording.close() }.exceptionOrNull()?.message
        val elapsedMs = (System.nanoTime() - started).coerceAtLeast(0L) / 1_000_000L
        // Audio and driver cleanup share the same device budget, rather than adding two full
        // shutdown deadlines. Even an audio failure must not skip journal/driver close.
        val remainingMs = (timeoutMs - elapsedMs).coerceAtLeast(1L)
        val sessionError = closeSession(device.deviceSession, remainingMs, "attached device ${device.id}")
        val audioTimeout =
            if (elapsedMs >=
                timeoutMs
            ) {
                "AUDIO_CLEANUP_TIMEOUT: attached device ${device.id} exceeded ${timeoutMs}ms"
            } else {
                null
            }
        return listOfNotNull(audioError, audioTimeout, sessionError).takeIf { it.isNotEmpty() }?.joinToString("; ")
    }
}

/** Slack between the core close deadline and the daemon's wait for it. */
private const val CLOSE_TIMEOUT_MARGIN_MS = 1_000L
