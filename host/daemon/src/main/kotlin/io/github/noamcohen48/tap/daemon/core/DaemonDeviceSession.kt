package io.github.noamcohen48.tap.daemon.core

import io.github.noamcohen48.tap.host.AndroidSystem
import io.github.noamcohen48.tap.host.AppLifecycle
import io.github.noamcohen48.tap.host.AppProfile
import io.github.noamcohen48.tap.host.AppProfileConfig
import io.github.noamcohen48.tap.host.DeviceConditions
import io.github.noamcohen48.tap.host.DeviceFiles
import io.github.noamcohen48.tap.host.DeviceData
import io.github.noamcohen48.tap.host.DeviceSession
import io.github.noamcohen48.tap.host.DeviceSessionConfig
import io.github.noamcohen48.tap.host.DeviceShell
import io.github.noamcohen48.tap.host.DeviceWifi
import io.github.noamcohen48.tap.host.DriverClient
import io.github.noamcohen48.tap.host.EmulatorControls
import io.github.noamcohen48.tap.host.HeapDumpFile
import io.github.noamcohen48.tap.host.MicrophonePreset
import io.github.noamcohen48.tap.host.MicrophoneStream
import io.github.noamcohen48.tap.host.SystemTrace
import io.github.noamcohen48.tap.host.SystemTraceConfig
import java.nio.file.Path

/**
 * The daemon's view of one open driver session: lifecycle metadata plus how to close it.
 * Production wraps `:host:core` [DeviceSession]; tests substitute a fake through [DeviceSessionOpener].
 */
internal interface DaemonDeviceSession {
    val serial: String
    val generation: Long
    val driverReused: Boolean get() = false
    val observedEpochSeconds: Long? get() = null
    val client: DriverClient

    fun app(packageName: String): AppLifecycle

    val androidSystem: AndroidSystem get() = throw UnsupportedOperationException("no Android system operations in this session")

    /** Contacts, calendar, call log and text messages. */
    val data: DeviceData get() = throw UnsupportedOperationException("no device data in this session")

    /** Whether [packageName] is installed now; fakes without a device leave the default. */
    suspend fun isInstalled(packageName: String): Boolean = throw UnsupportedOperationException("no packages in this session")

    /** The installed version's name and code, null when [packageName] is not installed; fakes know none. */
    suspend fun appVersion(packageName: String): Pair<String, Long>? = null

    /** Device-wide conditions; fakes without a device leave the default. */
    val conditions: DeviceConditions get() = throw UnsupportedOperationException("no device conditions in this session")

    val wifi: DeviceWifi get() = throw UnsupportedOperationException("no Wi-Fi controls in this session")

    val emulator: EmulatorControls get() = throw UnsupportedOperationException("no emulator controls in this session")

    /** Device files; fakes without a device leave the default. */
    val files: DeviceFiles get() = throw UnsupportedOperationException("no device files in this session")

    /** The caller's own shell commands; fakes without a device leave the default. */
    val shell: DeviceShell get() = throw UnsupportedOperationException("no shell in this session")

    /** The resumed activity on top; fakes without a device leave the default. */
    suspend fun foregroundActivity(): Pair<String, String>? = throw UnsupportedOperationException("no foreground activity in this session")

    /** [DeviceSession.startSystemTrace]; fakes without a device leave the default. */
    suspend fun startSystemTrace(
        config: SystemTraceConfig,
        deviceClock: suspend () -> Long?,
        log: (String) -> Unit,
    ): SystemTrace = throw UnsupportedOperationException("no system tracing in this session")

    /** [DeviceSession.startAppProfile]; fakes without a device leave the default. */
    suspend fun startAppProfile(
        packageName: String,
        config: AppProfileConfig,
        log: (String) -> Unit,
    ): AppProfile = throw UnsupportedOperationException("no app profiles in this session")

    /** [DeviceSession.dumpHeap]; fakes without a device leave the default. */
    suspend fun dumpHeap(
        packageName: String,
        collectGarbage: Boolean,
        target: Path,
    ): HeapDumpFile = throw UnsupportedOperationException("no heap dumps in this session")

    /** [DeviceSession.startMicrophoneInjection]; fakes without a device leave the default. */
    suspend fun startMicrophoneInjection(preset: MicrophonePreset): MicrophoneStream =
        throw UnsupportedOperationException("no microphone injection in this session")

    /** Rejects use after sticky reap quarantine; cleanup still runs via [close]. */
    fun checkUsable()

    /** [DeviceSession.inspectedQuarantine]; fakes inspect nothing. */
    val inspectedQuarantine: String? get() = null

    suspend fun close(timeoutMs: Long)
}

/** Opens one [DaemonDeviceSession]; production delegates to [DeviceSession.open]. */
internal interface DeviceSessionOpener {
    suspend fun open(config: DeviceSessionConfig): DaemonDeviceSession
}

internal object RealDeviceSessionOpener : DeviceSessionOpener {
    override suspend fun open(config: DeviceSessionConfig): DaemonDeviceSession = CoreDeviceSessionAdapter(DeviceSession.open(config))
}

/** Production [DaemonDeviceSession]: a live `:host:core` session. */
private class CoreDeviceSessionAdapter(
    val delegate: DeviceSession,
) : DaemonDeviceSession {
    override val serial: String get() = delegate.serial
    override val generation: Long get() = delegate.generation
    override val driverReused: Boolean get() = delegate.driverReused
    override val observedEpochSeconds: Long? get() = delegate.observedEpochSeconds
    override val client: DriverClient get() = delegate.client

    override fun app(packageName: String): AppLifecycle = delegate.app(packageName)

    override val androidSystem: AndroidSystem get() = delegate.androidSystem
    override val data: DeviceData get() = delegate.data

    override suspend fun isInstalled(packageName: String): Boolean = delegate.app(packageName).isInstalled()

    override suspend fun appVersion(packageName: String): Pair<String, Long>? = delegate.app(packageName).version()

    override val conditions: DeviceConditions get() = delegate.conditions
    override val wifi: DeviceWifi get() = delegate.wifi
    override val emulator: EmulatorControls get() = delegate.emulator
    override val files: DeviceFiles get() = delegate.files
    override val shell: DeviceShell get() = delegate.shell

    override suspend fun foregroundActivity(): Pair<String, String>? = delegate.foregroundActivity()

    override suspend fun startSystemTrace(
        config: SystemTraceConfig,
        deviceClock: suspend () -> Long?,
        log: (String) -> Unit,
    ): SystemTrace = delegate.startSystemTrace(config, deviceClock, log)

    override suspend fun dumpHeap(
        packageName: String,
        collectGarbage: Boolean,
        target: Path,
    ): HeapDumpFile = delegate.dumpHeap(packageName, collectGarbage, target)

    override suspend fun startAppProfile(
        packageName: String,
        config: AppProfileConfig,
        log: (String) -> Unit,
    ): AppProfile = delegate.startAppProfile(packageName, config, log)

    override suspend fun startMicrophoneInjection(preset: MicrophonePreset): MicrophoneStream = delegate.startMicrophoneInjection(preset)

    override fun checkUsable() = delegate.checkUsable()

    override val inspectedQuarantine: String? get() = delegate.inspectedQuarantine

    override suspend fun close(timeoutMs: Long) = delegate.close(timeoutMs)
}
