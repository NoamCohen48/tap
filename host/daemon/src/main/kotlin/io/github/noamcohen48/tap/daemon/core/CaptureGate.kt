package io.github.noamcohen48.tap.daemon.core

import io.github.noamcohen48.tap.host.VideoCleanupException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * Devices on which an earlier capture may have left something behind. No capture starts there
 * until that is cleaned up: [pass] repeats the failed cleanup and opens the gate once it is proven,
 * so a device that was only too slow recovers by itself and one that is really stuck keeps saying why.
 */
internal class CaptureGate {
    private val failures = ConcurrentHashMap<String, List<VideoCleanupException>>()
    private val cleaning = Mutex()

    fun close(
        serial: String,
        failure: VideoCleanupException,
    ) {
        failures.merge(serial, listOf(failure)) { before, added -> before + added }
    }

    fun isClosed(serial: String): Boolean = failures.containsKey(serial)

    /** Returns when [serial] has nothing left to clean up; throws the [VideoCleanupException] otherwise. */
    suspend fun pass(serial: String) {
        if (!isClosed(serial)) return
        cleaning.withLock {
            for (failure in failures[serial].orEmpty()) {
                try {
                    failure.retry()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    throw VideoCleanupException(
                        "An earlier capture on $serial is still not cleaned up: ${error.message}",
                        error,
                        failure.retry,
                    )
                }
                failures.computeIfPresent(serial) { _, left -> (left - failure).ifEmpty { null } }
            }
        }
    }
}
