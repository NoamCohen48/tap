package io.github.noamcohen48.tap.daemon.core

import io.github.noamcohen48.tap.host.AppProfile
import io.github.noamcohen48.tap.host.AppProfileException
import io.github.noamcohen48.tap.host.AppProfileFile
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.nio.file.Path

/**
 * An attached device's one app profile at a time (`StartAppProfile` / `StopAppProfile`).
 * Detaching ends an unfinished profile and drops it ([close]); its device file is journaled by
 * the session and removed with the rest.
 */
class DeviceAppProfile internal constructor(
    private val attachedDeviceId: String,
) {
    private val mutex = Mutex()

    @Volatile private var running: AppProfile? = null

    @Volatile private var closed = false

    /** Starts the profile [start] returns; one already running is an [AppProfileException]. */
    suspend fun start(start: suspend () -> AppProfile): AppProfile =
        mutex.withLock {
            if (closed) throw AppProfileException("attached device $attachedDeviceId is detaching")
            if (running != null) throw AppProfileException("an app profile is already running on attached device $attachedDeviceId; stop it first")
            val profile = start()
            if (closed) {
                // Detach raced the start: nothing may outlive the attachment.
                profile.close()
                throw AppProfileException("attached device $attachedDeviceId is detaching")
            }
            running = profile
            profile
        }

    /** Ends the running profile and copies it to [target]. */
    suspend fun stop(target: Path): Pair<AppProfile, AppProfileFile> =
        mutex.withLock {
            val profile = running ?: throw AppProfileException("no app profile is running on attached device $attachedDeviceId")
            running = null
            try {
                profile to profile.stop(target)
            } finally {
                profile.close()
            }
        }

    /** Ends any running profile without keeping it; idempotent, never throws. */
    suspend fun close() {
        val profile =
            synchronized(this) {
                closed = true
                running.also { running = null }
            }
        runCatching { profile?.close() }
    }
}
