package io.github.noamcohen48.tap.sdk

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Per-device defaults. Every call also accepts an explicit timeout. */
data class Timeouts(
    /** Deadline for a single action or query (tap, setText, exists...). */
    val action: Duration = 10.seconds,
    /** Default for `await(...)` conditions. */
    val wait: Duration = 10.seconds,
    /** Default for app launches and screenshots. */
    val lifecycle: Duration = 30.seconds,
    val pollInterval: Duration = 100.milliseconds,
) {
    companion object {
        /** Default quiet period for `App.awaitIdle`. */
        val IDLE_STABLE_FOR: Duration = 200.milliseconds

        /** Default wait for a device another session holds (the JUnit `tap.acquireTimeoutSeconds`). */
        val ACQUIRE: Duration = 300.seconds
    }
}

/** Whether an attachment may reuse clean instrumentation; every session is still fresh. */
enum class DriverStart {
    /** Reuse only when the daemon enables it and verifies a clean runtime; otherwise start cold. */
    AUTO,

    /** Start fresh instrumentation and stop it on detach, independently of APK installation. */
    COLD,
}

/**
 * Device-attachment options. The driver is always the daemon's (bundled, or the APKs given to
 * `tap serve --driver-apk X --driver-test-apk Y`); [skipDriverInstall] only skips reinstalling it.
 */
data class DeviceOptions(
    /** Skip installing the daemon's driver: the device already has the right one. */
    val skipDriverInstall: Boolean = false,
    /** How long to wait for a device another session holds before failing; zero fails at once. */
    val waitForDevice: Duration = Duration.ZERO,
    /**
     * Attach a quarantined device to inspect and fix it before [TapClient.unquarantine] (a person
     * or an agent deciding whether it can go back into service). It works as usual; after
     * [Device.detach] it is still quarantined, for the same reason ([Device.quarantineReason]).
     * Not for tests: a test should never run on a quarantined device.
     */
    val inspectQuarantined: Boolean = false,
    /**
     * Capture the device log for this attachment ([Device.logs]). False runs no `logcat` on the
     * server; failure artifacts then hold what the device's own ring buffers still have.
     */
    val captureLogs: Boolean = true,
    /** Instrumentation startup policy, independent of [skipDriverInstall]. */
    val driverStart: DriverStart = DriverStart.AUTO,
    /** What the server captures when a command of this device fails; [withEvidencePolicy] overrides it for a block. */
    val evidence: EvidencePolicy = EvidencePolicy(),
    /**
     * Whether what is done here may go into the saved maps of the apps the server learns
     * ([Device.learnedPackages]). False for a run that would only bring junk into them.
     */
    val learn: Boolean = true,
)
