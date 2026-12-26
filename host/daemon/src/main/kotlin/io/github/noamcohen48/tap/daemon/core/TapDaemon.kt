package io.github.noamcohen48.tap.daemon.core

import io.github.noamcohen48.tap.api.v1.Activity
import io.github.noamcohen48.tap.api.v1.AppVersion
import io.github.noamcohen48.tap.api.v1.CallStarted
import io.github.noamcohen48.tap.api.v1.ConnectionClosed
import io.github.noamcohen48.tap.api.v1.ConnectionOpened
import io.github.noamcohen48.tap.api.v1.DeviceAttached
import io.github.noamcohen48.tap.api.v1.DeviceDetached
import io.github.noamcohen48.tap.api.v1.EvidenceMoment
import io.github.noamcohen48.tap.api.v1.WatchHierarchyResponse
import io.github.noamcohen48.tap.daemon.appmap.AppLearner
import io.github.noamcohen48.tap.daemon.appmap.AppMapReader
import io.github.noamcohen48.tap.daemon.appmap.LearnedApps
import io.github.noamcohen48.tap.daemon.appmap.SavedMaps
import io.github.noamcohen48.tap.host.AppProfileException
import io.github.noamcohen48.tap.host.CaptureBackendMissingException
import io.github.noamcohen48.tap.host.Adb
import io.github.noamcohen48.tap.host.AdbDeviceState
import io.github.noamcohen48.tap.host.AdbReapUncertainException
import io.github.noamcohen48.tap.host.AdbRunnerGatedException
import io.github.noamcohen48.tap.host.AndroidSystem
import io.github.noamcohen48.tap.host.AppLifecycle
import io.github.noamcohen48.tap.host.AudioSettings
import io.github.noamcohen48.tap.host.DEVICE_SESSION_CLOSE_TIMEOUT_MS
import io.github.noamcohen48.tap.host.DRIVER_PACKAGE
import io.github.noamcohen48.tap.host.DRIVER_TEST_PACKAGE
import io.github.noamcohen48.tap.host.DeviceBusyException
import io.github.noamcohen48.tap.host.DeviceConditions
import io.github.noamcohen48.tap.host.DeviceDoctor
import io.github.noamcohen48.tap.host.DeviceFiles
import io.github.noamcohen48.tap.host.DeviceWifi
import io.github.noamcohen48.tap.host.EmulatorControls
import io.github.noamcohen48.tap.host.DeviceProperties
import io.github.noamcohen48.tap.host.DeviceSession
import io.github.noamcohen48.tap.host.DeviceSessionConfig
import io.github.noamcohen48.tap.host.DriverClient
import io.github.noamcohen48.tap.host.JournalState
import io.github.noamcohen48.tap.host.LogcatCapture
import io.github.noamcohen48.tap.host.MicrophonePreset
import io.github.noamcohen48.tap.host.MicrophoneStream
import io.github.noamcohen48.tap.host.AppProfile
import io.github.noamcohen48.tap.host.AppProfileConfig
import io.github.noamcohen48.tap.host.HeapDumpFile
import io.github.noamcohen48.tap.host.SystemTrace
import io.github.noamcohen48.tap.host.SystemTraceConfig
import io.github.noamcohen48.tap.host.ScrcpyAudioSource
import io.github.noamcohen48.tap.host.ScrcpyRecorder
import io.github.noamcohen48.tap.host.ScrcpyVideoSource
import io.github.noamcohen48.tap.host.SessionJournalStore
import io.github.noamcohen48.tap.host.SystemTraceException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Path
import java.util.UUID

internal const val DEFAULT_DRIVER_IDLE_TIMEOUT_MS = 60_000L

class DaemonConfig(
    val adb: Adb,
    val stateDir: Path,
    val journalRoot: Path = stateDir.resolve("sessions"),
    /** The driver APKs attach installs (bundled in this build, or `tap serve --driver-apk`); null = none. */
    val driver: DriverApks?,
    val log: (String) -> Unit = ::println,
    /** The scrcpy executable recordings launch when no [scrcpyServer] is configured (`tap serve --scrcpy`); only run on request. */
    val scrcpy: String = "scrcpy",
    /** The scrcpy server (4.1 to 5.1) `WatchVideo` and recordings push (`tap serve --scrcpy-server`); null = no shared video, recordings use [scrcpy]. */
    val scrcpyServer: Path? = null,
    /** Perfetto's Trace Processor `AnalyzeTrace` runs (`tap serve --trace-processor`); only run on request. */
    val traceProcessor: String = "trace_processor_shell",
    /** The host simpleperf `AnalyzeCpuProfile` runs (`tap serve --simpleperf`); only run on request. */
    val simpleperf: String = "simpleperf",
    /** Keep clean instrumentation for up to one minute by default. Zero disables reuse. */
    val driverIdleTimeoutMs: Long = DEFAULT_DRIVER_IDLE_TIMEOUT_MS,
    /** Allowlisted CLI startup values and their sources; never credentials. */
    val startupOptions: Map<String, String> = emptyMap(),
    val startupOptionSources: Map<String, String> = emptyMap(),
) {
    /** Where a call keeps the files it receives or sends, for as long as it runs. */
    internal val uploads: Path get() = stateDir.resolve("uploads")
}

class UnknownClientConnectionException(
    id: String,
) : NoSuchElementException("Unknown client connection $id")

class UnknownAttachedDeviceException(
    id: String,
) : NoSuchElementException("Unknown AttachedDevice $id")

/** A call on an attached device by a connection that does not own it. Maps to PERMISSION_DENIED. */
class NotOwnerException(
    attachedDeviceId: String,
    clientConnectionId: String,
) : RuntimeException("AttachedDevice $attachedDeviceId is not owned by client connection $clientConnectionId")

/** A request the daemon cannot serve in its current state; maps to FAILED_PRECONDITION. */
open class DaemonPreconditionException(
    message: String,
) : RuntimeException(message)

/** A second Observe stream for a connection that already has one. */
class DuplicateClientObserveException(
    id: String,
) : DaemonPreconditionException("Client connection $id already has an Observe stream")

/** A new connection attempted after daemon shutdown began. */
class DaemonClosingException : DaemonPreconditionException("Daemon is shutting down")

sealed class DeviceStatus {
    object Free : DeviceStatus()

    /** Locked by a live attached device: [ownerConnectionId] when it is one of ours, null for another process. */
    data class Held(
        val ownerConnectionId: String?,
    ) : DeviceStatus()

    /**
     * Out of service. [retryOnAttach]: only saved device settings did not read back, and attach
     * writes them again first. [inspected]: a session attached it to inspect it, held by
     * [ownerConnectionId] when that is one of ours.
     */
    data class Quarantined(
        val reason: String,
        val retryOnAttach: Boolean = false,
        val inspected: Boolean = false,
        val ownerConnectionId: String? = null,
    ) : DeviceStatus()

    /** Listed by ADB but not usable: [state] OFFLINE, UNAUTHORIZED or OTHER ([raw] is adb's text). */
    data class Unavailable(
        val state: AdbDeviceState,
        val raw: String,
    ) : DeviceStatus()
}

/** One row of [TapDaemon.connections]: a live connection and the devices it has attached. */
data class ConnectionInfo(
    val id: String,
    val name: String,
    val holdIdleMs: Long?,
    val idleMs: Long,
    val attachedDevices: List<AttachedDevice>,
    val createdAtEpochMs: Long,
    val lastActivityAtEpochMs: Long,
    val inFlight: Int,
    val observing: Boolean,
)

/** A held connection's name is already taken by another held connection. */
class HeldNameTakenException(
    name: String,
) : DaemonPreconditionException("A held client connection named '$name' already exists")

/** Observe on a held connection, which has no stream by definition. */
class HeldConnectionObserveException(
    id: String,
) : DaemonPreconditionException("Client connection $id is held: it has no Observe stream")

/**
 * One row of [TapDaemon.devices]: a serial ADB lists, what the lock and journal say about it,
 * and what the device is (null while offline or unreadable).
 */
data class DeviceEntry(
    val serial: String,
    val status: DeviceStatus,
    val properties: DeviceProperties? = null,
)

/**
 * One client talking to the daemon. Every attached device belongs to it; when it ends, all owned
 * devices are detached. An observed connection ([holdIdleMs] null) ends with its Observe stream; a
 * held one ends [holdIdleMs] after the last call that named it (`.docs/agent-surface.md`).
 *
 * All mutable state is guarded by the owning [TapDaemon]'s lifecycle lock; transitions are
 * short non-suspending synchronized blocks, never held across suspension.
 */
class ConnectedClient internal constructor(
    val id: String,
    val name: String,
    /** Set for a held connection: how long it may go without a call before it is ended. */
    val holdIdleMs: Long? = null,
    /** Where this connection's logged calls are also published for watchers. */
    activity: ActivityLog? = null,
    persist: (
        io.github.noamcohen48.tap.api.v1.LoggedEvent,
        (io.github.noamcohen48.tap.api.v1.LoggedEvent) -> io.github.noamcohen48.tap.api.v1.LoggedEvent,
    ) -> Unit = { _, _ -> },
) {
    internal var closed = false
    internal val createdAtEpochMs = System.currentTimeMillis()
    internal var lastActivityAtEpochMs = createdAtEpochMs

    /** When the last call naming it started or finished ([System.nanoTime]). */
    internal var lastUsedNanos = System.nanoTime()

    /** Calls naming it that have not finished; a held connection is never idle while any run. */
    internal var inFlight = 0

    /** The timer that ends a held connection; cancelled with it, so an ended one is not retained. */
    internal var idleReaper: Job? = null

    /** Invoked once with the reason when the connection closes, so an Observe stream can complete. */
    internal val onDisconnect = HashSet<(String) -> Unit>()

    /** The single Observe stream owner; non-null while a stream is registered. */
    internal var observeOwner: Any? = null

    /** The device calls this connection made (`Events`). */
    val events =
        EventLog(
            onAppend = { event -> activity?.append(Activity.newBuilder().setClientConnectionId(id).setEvent(event)) },
            onPersist = persist,
            onStart = { call -> activity?.append(Activity.newBuilder().setClientConnectionId(id).setCallStarted(CallStarted.newBuilder().setCall(call))) },
        )
}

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

private object RealDeviceSessionOpener : DeviceSessionOpener {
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

    override suspend fun isInstalled(packageName: String): Boolean = delegate.app(packageName).isInstalled()

    override suspend fun appVersion(packageName: String): Pair<String, Long>? = delegate.app(packageName).version()

    override val conditions: DeviceConditions get() = delegate.conditions
    override val wifi: DeviceWifi get() = delegate.wifi
    override val emulator: EmulatorControls get() = delegate.emulator
    override val files: DeviceFiles get() = delegate.files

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

/**
 * One open driver session as the daemon sees it: the [DaemonDeviceSession] (lock, journal, driver,
 * forward, authenticated client, per-package app) plus what the daemon adds — the owning
 * [ownerConnectionId], the default command timeout and the captured driver log.
 */
class AttachedDevice internal constructor(
    val id: String,
    val ownerConnectionId: String,
    internal val deviceSession: DaemonDeviceSession,
    val defaultTimeoutMs: Long,
    val driverLog: DriverLogBuffer,
    /** The owning connection's log; calls on this device are recorded into it. */
    val events: EventLog,
    val recording: DeviceRecordings,
    /** The device clock when the attachment opened: logs for evidence start here (null: unknown). */
    val attachedAtEpochSeconds: Long? = null,
    /** Turns a command failure caused by a dead or hung app into `AUT_CRASHED` / `AUT_ANR`. */
    internal val appDeaths: AppDeaths,
    /** The device's log since the attachment opened; null when the attachment captures none. */
    internal val logs: DeviceLog? = null,
    /** Where captures around this device's commands go; null in tests that construct one alone. */
    internal val evidence: EvidenceStore? = null,
    evidenceRules: EvidenceRules = EvidenceRules.OFF,
    /** The apps that are learned from this attachment now, each with whether its pictures are. */
    private val learned: () -> Map<String, Boolean> = { emptyMap() },
    /** Whether [learned] may ever name an app: what the client asked for. */
    internal val learn: Boolean = true,
) {
    /** What the client asked to be captured around the commands from the next one on; see [changeEvidenceRules]. */
    @Volatile internal var evidenceRules: EvidenceRules = evidenceRules
        private set

    /** The test that uses the device now ([RunningTests]); its calls carry it. */
    @Volatile internal var testAttemptId: String? = null

    internal val hierarchyCapture = Mutex()
    internal var hierarchySample: WatchHierarchyResponse? = null

    private val appVersions = java.util.concurrent.ConcurrentHashMap<String, java.util.Optional<AppVersion>>()

    /** The installed version of [packageName], read once until [appChanged]; null when it cannot be read. */
    internal suspend fun appVersion(packageName: String): AppVersion? {
        appVersions[packageName]?.let { return it.orElse(null) }
        val read =
            try {
                withTimeoutOrNull(APP_VERSION_MS) { deviceSession.appVersion(packageName) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        val version = read?.let { (name, code) -> AppVersion.newBuilder().setName(name).setCode(code).build() }
        appVersions[packageName] = java.util.Optional.ofNullable(version)
        return version
    }

    /** [packageName] was installed or uninstalled. */
    internal fun appChanged(packageName: String) {
        appVersions.remove(packageName)
    }

    internal val eventRedactor = logs?.redactor ?: LogRedactor()

    /** The attachment's one performance capture; read-only, so detach just ends it. */
    internal val performance = DevicePerformance(id)

    /** The attachment's one system trace; detach ends it and drops the trace. */
    internal val systemTrace = OneCapture(id, "a system trace", SystemTrace::close, ::SystemTraceException)

    /** The attachment's one app profile; detach ends it and drops the profile. */
    internal val appProfile = OneCapture(id, "an app profile", AppProfile::close, ::AppProfileException)

    /** The names of the apps that are learned from this attachment now. */
    internal fun learnedPackages(): List<String> = learned().keys.sorted()

    /** [rules] with the apps that are learned at the moment. */
    internal fun learning(rules: EvidenceRules): EvidenceRules = learned().let { if (it.isEmpty()) rules else rules.copy(learned = it) }

    /** The screen the last input led to, which no later input will show; see [EvidenceRules.readsBefore]. */
    private suspend fun captureClosing(step: String?) {
        val rules = learning(evidenceRules)
        if (rules.readsBefore) evidence?.capture(this, EvidenceMoment.EVIDENCE_MOMENT_CLOSING, rules, step = step)
    }

    internal suspend fun changeEvidenceRules(
        rules: EvidenceRules,
        step: String?,
    ) {
        val old = evidenceRules
        val closing = old.beforeInput && !rules.beforeInput
        if (closing) captureClosing(step)
        evidenceRules = rules
        // Whoever switches a recording off reads the history next.
        if (closing || (old.afterInput && !rules.afterInput) || (old.afterWait && !rules.afterWait)) {
            evidence?.catchUp(ownerConnectionId, EvidenceStore.DETACH_WAIT_MS + if (old.afterInput) old.settleMs else 0)
        }
    }

    /** The device's evidence ends here: the closing capture, then what still runs; see [EvidenceStore.detach]. */
    internal suspend fun closeEvidence(shutdown: Boolean) {
        if (!shutdown) captureClosing(null)
        evidence?.detach(this, if (shutdown) 0 else EvidenceStore.DETACH_WAIT_MS)
    }

    /** Completed when detach (or connection loss, or shutdown) begins: live audio listeners end. */
    internal val detached = kotlinx.coroutines.CompletableDeferred<Unit>()

    /** The microphone playback `PlayMicrophone` started, if any. */
    internal val microphone = MicrophonePlayback()

    /** The logcat reader feeding [logs]; started once the attachment is registered. */
    internal var logcat: LogcatCapture? = null

    /** Stops the log capture and forgets the log; idempotent, never throws. */
    internal fun closeLogs() {
        runCatching { logcat?.close() }
        logs?.close()
    }

    /** The latest screen snapshot and its refs (`DeviceService.ScreenSnapshot` / `ResolveRef`). */
    internal val screen =
        io.github.noamcohen48.tap.daemon.snapshot
            .ScreenSnapshotState()
}

/** The last [capacity] lines of an attached device's driver output, kept for artifacts. */
class DriverLogBuffer(
    private val capacity: Int = 2_000,
) {
    private val lines = ArrayDeque<String>()

    @Synchronized
    fun append(line: String) {
        if (lines.size == capacity) lines.removeFirst()
        lines.addLast(line)
    }

    @Synchronized
    fun snapshot(): List<String> = lines.toList()
}

/** What [TapDaemon] takes from outside besides its config: production defaults, fakes in tests. */
internal class DaemonDeps(
    val opener: DeviceSessionOpener = RealDeviceSessionOpener,
    val shutdownTotalMs: Long = DAEMON_SHUTDOWN_TOTAL_MS,
    val shutdownAttachedDeviceMs: Long = DAEMON_SHUTDOWN_ATTACHED_DEVICE_MS,
    val observeGraceMs: Long = OBSERVE_GRACE_MS,
    /** Starts a recording's scrcpy child; null launches the configured executable. */
    val scrcpyLaunch: ((List<String>, Path) -> Process)? = null,
    /** Starts one shared audio capture; null launches the configured scrcpy server. */
    val audioSource: ((String, AudioSettings) -> io.github.noamcohen48.tap.host.AudioStreamSource)? = null,
    /** When sessions are added to the maps of the apps that are learned. */
    val learning: AppLearner.Timing = AppLearner.Timing(),
)

/** Total bound for [TapDaemon.close]: every connection is still attempted within it. */
const val DAEMON_SHUTDOWN_TOTAL_MS = 30_000L

/** Slack between the core close deadline and the daemon's wait for it. */
private const val CLOSE_TIMEOUT_MARGIN_MS = 1_000L

/** For one `dumpsys package`; what is kept without a version is still kept. */
private const val APP_VERSION_MS = 5_000L

/** What learning may take of [TapDaemon.close]; the next start adds the rest. */
private const val LEARN_ON_CLOSE_MS = 5_000L

/** How long a new connection may go without an Observe stream before it is reaped. */
const val OBSERVE_GRACE_MS = 30_000L

/** Per-attached-device cap inside [TapDaemon.close]. */
const val DAEMON_SHUTDOWN_ATTACHED_DEVICE_MS = 10_000L

/**
 * All daemon state: client connections and attached devices. There is no lease table
 * here: exclusive use of a device is the per-serial file lock in `:host:core` (taken by
 * [DeviceSession.open], released when the session closes or its process dies), so the device
 * list is only a view — [devices] probes that lock and the journal. The gRPC servicers are thin
 * adapters over this class so it can be exercised without a server.
 *
 * One synchronized lifecycle lock guards closed state, the single Observe owner, close-callback
 * registration, and attached-device registration and removal. Every synchronized block is short and non-suspending; suspension (device open/close,
 * ADB) always happens outside the lock.
 */
class TapDaemon internal constructor(
    val config: DaemonConfig,
    private val deps: DaemonDeps,
) {
    constructor(config: DaemonConfig) : this(config, DaemonDeps())

    /** Test convenience: the same seams as [DaemonDeps], by name. */
    internal constructor(
        config: DaemonConfig,
        opener: DeviceSessionOpener,
        shutdownTotalMs: Long = DAEMON_SHUTDOWN_TOTAL_MS,
        shutdownAttachedDeviceMs: Long = DAEMON_SHUTDOWN_ATTACHED_DEVICE_MS,
        observeGraceMs: Long = OBSERVE_GRACE_MS,
    ) : this(config, DaemonDeps(opener, shutdownTotalMs, shutdownAttachedDeviceMs, observeGraceMs))

    private val opener get() = deps.opener
    private val shutdownTotalMs get() = deps.shutdownTotalMs
    private val shutdownAttachedDeviceMs get() = deps.shutdownAttachedDeviceMs
    private val observeGraceMs get() = deps.observeGraceMs
    internal val retainedLogs = RetainedLogs(config.stateDir, warning = config.log)
    private val lifecycleLock = Any()
    private val clientConnectionsById = HashMap<String, ConnectedClient>()
    private val attachedDevicesById = HashMap<String, AttachedDevice>()

    // What each online serial is, read once; a serial that leaves the online list is forgotten
    // (it may come back as another device or rebooted into another build).
    private val deviceProperties = java.util.concurrent.ConcurrentHashMap<String, DeviceProperties>()
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val retentionMaintenance =
        cleanupScope.launch {
            while (true) {
                delay(60_000)
                runCatching { retainedLogs.maintain() }.onFailure { config.log("retained log maintenance failed: ${it.message}") }
            }
        }

    /** The screens captured around commands (`EvidenceService`). */
    internal val evidence = EvidenceStore(cleanupScope, retainedLogs)
    internal val mapReader =
        AppMapReader(HistoryReader(retainedLogs, config.stateDir.resolve("history-logs"))::read, retainedLogs::evidenceScreen)
    internal val savedMaps =
        SavedMaps(config.stateDir.resolve("app-maps"), mapReader, retainedLogs::evidenceScreen, { retainedLogs.findEvidence(it)?.jpeg })

    /** Adds to the saved maps of the apps that are learned (`AppMapService.SetLearning`). */
    internal val learner =
        AppLearner(LearnedApps(config.stateDir.resolve("learning.pb"), config.log), savedMaps, ::connectionsSince, config.log, deps.learning)
    private val learning = cleanupScope.launch { learner.run() }
    private val runtimeCache =
        config.driverIdleTimeoutMs.takeIf { it > 0 }?.let {
            io.github.noamcohen48.tap.host
                .DriverRuntimeCache(config.adb, config.journalRoot, it, config.log)
        }

    /** What every connection does, for watchers (`WatchService.Watch`). */
    val activity = ActivityLog()

    /** The tests runners reported as using devices. */
    internal val tests = RunningTests(activity)

    /** Shared screen video (`WatchService.WatchVideo`); one producer per watched serial. */
    internal val video =
        SharedVideo { serial, settings ->
            val server =
                config.scrcpyServer
                    ?: throw DaemonPreconditionException("No scrcpy server configured: start the daemon with --scrcpy-server")
            ScrcpyVideoSource(config.adb, serial, server, settings)
        }

    /** Shared device audio (`DeviceService.ListenAudio` and recordings); one capture per serial and source. */
    internal val sharedAudio =
        SharedAudio { serial, settings ->
            deps.audioSource?.let { return@SharedAudio it(serial, settings) }
            val server =
                config.scrcpyServer ?: throw CaptureBackendMissingException()
            ScrcpyAudioSource(config.adb, serial, server, settings)
        }
    private var closing = false

    /** The connections' histories with something received since [sinceMs]. */
    private fun connectionsSince(sinceMs: Long): List<String> = retainedLogs.archives("").filter { it.events && it.lastAt >= sinceMs }.map { it.id }

    // ---- connections -------------------------------------------------------------------------

    /**
     * Registers a connection. Without [holdIdleMs] it is observed: it must open its Observe stream
     * within the grace period and ends with it. With [holdIdleMs] it is held: no stream, a name
     * unique among held connections, and it ends [holdIdleMs] after the last call that named it.
     */
    fun connectClient(
        name: String,
        holdIdleMs: Long? = null,
    ): ConnectedClient {
        val id = UUID.randomUUID().toString()
        val connection = ConnectedClient(id, name, holdIdleMs, activity) { event, redact -> persistEvent(id, event, redact) }
        synchronized(lifecycleLock) {
            if (closing) throw DaemonClosingException()
            if (holdIdleMs != null && clientConnectionsById.values.any { it.holdIdleMs != null && it.name == name }) {
                throw HeldNameTakenException(name)
            }
            retainedLogs.open(connection.id, connection.id, "", events = true)
            clientConnectionsById[connection.id] = connection
            activity.append(
                Activity
                    .newBuilder()
                    .setClientConnectionId(connection.id)
                    .setConnectionOpened(ConnectionOpened.newBuilder().setName(name).setHeld(holdIdleMs != null)),
            )
        }
        if (holdIdleMs != null) {
            config.log("client connection ${connection.id} connected ($name, held, idle ${holdIdleMs}ms)")
            launchIdleReaper(connection)
            return connection
        }
        config.log("client connection ${connection.id} connected ($name)")
        // Observe is the only liveness signal, so a client that dies between Connect and Observe
        // would otherwise leak its connection (and anything it attached) until daemon shutdown.
        // The reaper holds only the id, so a connection disconnected earlier is not retained.
        cleanupScope.launch {
            delay(observeGraceMs)
            // Decided with the removal, so an Observe that arrives just now keeps the connection.
            disconnectClientWithin(
                id,
                "no Observe stream within ${observeGraceMs}ms",
                DEVICE_SESSION_CLOSE_TIMEOUT_MS,
                totalTimeoutMs = null,
                onlyIf = { it.observeOwner == null },
            )
        }
        return connection
    }

    private fun persistEvent(
        owner: String,
        event: io.github.noamcohen48.tap.api.v1.LoggedEvent,
        redact: (io.github.noamcohen48.tap.api.v1.LoggedEvent) -> io.github.noamcohen48.tap.api.v1.LoggedEvent,
    ) {
        val archive =
            try {
                retainedLogs.archive(owner, owner)
            } catch (_: Exception) {
                config.log("durable event archive unavailable; evidence is incomplete")
                return
            }
        try {
            retainedLogs.appendEvent(archive, event, redact)
        } catch (_: Exception) {
            // Capture bookkeeping must never replace an already executed device outcome.
            runCatching { retainedLogs.close(archive, "durable event capture failed; evidence is incomplete") }
        }
    }

    fun clientConnection(id: String): ConnectedClient =
        synchronized(lifecycleLock) {
            clientConnectionsById[id]?.takeUnless { it.closed } ?: throw UnknownClientConnectionException(id)
        }

    internal suspend fun emulatorConnection(id: String) {
        clientConnection(id)
        markInUse(id)
    }

    /** The event log of connection [id]; like any call naming a held connection, it renews it. */
    suspend fun eventLog(id: String): EventLog {
        val connection = clientConnection(id)
        markInUse(id)
        return connection.events
    }

    /** Start a history recording of connection [owner]: its devices now, and later ones as they attach. */
    internal suspend fun startHistoryRecording(
        owner: String,
        name: String,
    ): io.github.noamcohen48.tap.daemon.storage.StoredRecording {
        markInUse(owner)
        return synchronized(lifecycleLock) {
            clientConnectionsById[owner]?.takeUnless { it.closed } ?: throw UnknownClientConnectionException(owner)
            val devices = attachedDevicesById.values.filter { it.ownerConnectionId == owner }
            retainedLogs.start(name, owner, devices.mapNotNull { it.logs?.archive?.id } + owner)
        }
    }

    /**
     * A stop first lets each device's log capture catch up, so lines logged before it (such as
     * the driver's lines for the last call) are inside the recording, and so are its screens; a device that does not
     * catch up in time gets a gap saying so. A stop during admitted work records a gap before
     * freezing its receipt boundary.
     */
    internal suspend fun stopHistoryRecording(id: String): io.github.noamcohen48.tap.daemon.storage.StoredRecording {
        val pending = retainedLogs.get(id)
        if (!pending.hasStoppedAtMs()) {
            evidence.catchUp(pending.connectionId, EvidenceStore.DETACH_WAIT_MS)
            catchUpLogs(pending.connectionId)
        }
        return synchronized(lifecycleLock) {
            val recording = retainedLogs.get(id)
            if (!recording.hasStoppedAtMs() && (clientConnectionsById[recording.connectionId]?.inFlight ?: 0) > 0) {
                retainedLogs.interruption(
                    retainedLogs.archive(recording.connectionId, recording.connectionId),
                    "the recording stopped while calls were running; their outcomes may fall outside it",
                )
            }
            retainedLogs.stop(id)
        }
    }

    /** Waits until every device of connection [owner] delivered a barrier line logged now. */
    private suspend fun catchUpLogs(owner: String) {
        val devices = synchronized(lifecycleLock) { attachedDevicesById.values.filter { it.ownerConnectionId == owner && it.logs != null } }
        coroutineScope {
            devices
                .map { device ->
                    async {
                        val logs = device.logs!!
                        val token = java.util.UUID.randomUUID().toString()
                        val arrived = logs.barrier(token)
                        val caughtUp =
                            try {
                                config.adb.log.write(device.deviceSession.serial, BARRIER_TAG, token)
                                withTimeoutOrNull(LOG_CATCH_UP_MS) { arrived.await() } != null
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                false
                            } finally {
                                logs.forgetBarrier(token)
                            }
                        // Through the device log, which numbers its entries: a gap written to the store directly would reuse a cursor.
                        if (!caughtUp) logs.interrupted("the device log had not caught up when the recording stopped; its last lines may be missing")
                    }
                }.awaitAll()
        }
    }

    /** Every live connection with its attached devices, in no particular order. */
    fun connections(): List<ConnectionInfo> = synchronized(lifecycleLock) { connectionsLocked() }

    private fun connectionsLocked(): List<ConnectionInfo> {
        val now = System.nanoTime()
        return clientConnectionsById.values.filterNot { it.closed }.map { connection ->
            ConnectionInfo(
                id = connection.id,
                name = connection.name,
                holdIdleMs = connection.holdIdleMs,
                idleMs = idleMsLocked(connection, now),
                attachedDevices = attachedDevicesById.values.filter { it.ownerConnectionId == connection.id },
                createdAtEpochMs = connection.createdAtEpochMs,
                lastActivityAtEpochMs = connection.lastActivityAtEpochMs,
                inFlight = connection.inFlight,
                observing = connection.observeOwner != null,
            )
        }
    }

    /**
     * A watcher's start: the live connections and an [ActivityLog] subscription taken together.
     * Lifecycle activity is appended under the lifecycle lock, so the two agree: every connection
     * and attachment in the snapshot is either in the backlog or happened before it.
     */
    fun watch(afterSeq: Long): Pair<List<ConnectionInfo>, ActivityLog.Subscription> =
        synchronized(lifecycleLock) { connectionsLocked() to activity.subscribe(afterSeq) }

    /**
     * The log of attachment [id] for a watcher: no owner is named, nothing is renewed and the
     * driver need not be usable.
     */
    internal fun watchedLog(id: String): DeviceLog {
        val found = watchedAttachment(id)
        return found.logs ?: throw LogCaptureOffException(found.deviceSession.serial)
    }

    internal fun watchedAttachment(id: String): AttachedDevice =
        synchronized(lifecycleLock) { attachedDevicesById[id] } ?: throw UnknownAttachedDeviceException(id)

    /**
     * Marks a call naming held connection [id] as running until the calling coroutine's job
     * completes (the gRPC call), so the idle clock starts only when it has finished. Observed
     * and unknown connections are left alone.
     */
    private suspend fun markInUse(id: String) {
        val connection =
            synchronized(lifecycleLock) {
                clientConnectionsById[id]?.takeIf { !it.closed }?.also {
                    it.inFlight++
                    it.lastUsedNanos = System.nanoTime()
                    it.lastActivityAtEpochMs = System.currentTimeMillis()
                }
            } ?: return
        val finished = {
            synchronized(lifecycleLock) {
                connection.inFlight--
                connection.lastUsedNanos = System.nanoTime()
                connection.lastActivityAtEpochMs = System.currentTimeMillis()
            }
        }
        val job = currentCoroutineContext()[Job]
        if (job == null) finished() else job.invokeOnCompletion { finished() }
    }

    /** How long held [connection] may still go without a call; 0 once it is idle for too long. Called with [lifecycleLock] held. */
    private fun idleLeftMsLocked(connection: ConnectedClient): Long {
        val idleMs = checkNotNull(connection.holdIdleMs)
        if (connection.inFlight > 0) return idleMs
        return (idleMs - (System.nanoTime() - lastUsedNanosLocked(connection)) / 1_000_000L).coerceAtLeast(0L)
    }

    private fun idleMsLocked(
        connection: ConnectedClient,
        now: Long,
    ): Long = if (connection.inFlight > 0) 0L else ((now - lastUsedNanosLocked(connection)) / 1_000_000L).coerceAtLeast(0L)

    /**
     * When [connection] was last used. A recording that was given a duration uses it until then
     * (so possibly in the future): its caller waits for the end without calling. One without a
     * duration does not, or a forgotten recording would hold its device for good.
     */
    private fun lastUsedNanosLocked(connection: ConnectedClient): Long =
        attachedDevicesById.values
            .filter { it.ownerConnectionId == connection.id }
            .flatMap { it.recording.limits.values }
            .fold(connection.lastUsedNanos) { latest, limit -> if (limit - latest > 0) limit else latest }

    /** Ends held [connection] once it has had no call for its idle timeout; its removal cancels this. */
    private fun launchIdleReaper(connection: ConnectedClient) {
        val reaper =
            cleanupScope.launch(start = CoroutineStart.LAZY) {
                while (true) {
                    val waitMs = synchronized(lifecycleLock) { if (connection.closed) return@launch else idleLeftMsLocked(connection) }
                    if (waitMs == 0L) endIdle(connection) else delay(waitMs)
                }
            }
        synchronized(lifecycleLock) { connection.idleReaper = reaper.takeUnless { connection.closed } }
        reaper.start()
    }

    /** Ends held [connection] if it is idle for too long at the moment of its removal: a call that began just before keeps it. */
    internal suspend fun endIdle(connection: ConnectedClient) =
        disconnectClientWithin(
            connection.id,
            "idle for ${connection.holdIdleMs}ms",
            DEVICE_SESSION_CLOSE_TIMEOUT_MS,
            totalTimeoutMs = null,
            onlyIf = { idleLeftMsLocked(it) == 0L },
        )

    /**
     * Atomically claims the single Observe stream for [id]. Unknown or closed → throws
     * [UnknownClientConnectionException] (NOT_FOUND); already observed → throws
     * [DuplicateClientObserveException] (FAILED_PRECONDITION). On success [closer] is registered so
     * a concurrent disconnect cancels the stream promptly.
     */
    fun observeAcquire(
        id: String,
        token: Any,
        closer: (String) -> Unit,
    ): ConnectedClient =
        synchronized(lifecycleLock) {
            val connection =
                clientConnectionsById[id]?.takeUnless { it.closed }
                    ?: throw UnknownClientConnectionException(id)
            if (connection.holdIdleMs != null) throw HeldConnectionObserveException(id)
            if (connection.observeOwner != null) throw DuplicateClientObserveException(id)
            connection.observeOwner = token
            connection.onDisconnect.add(closer)
            connection
        }

    /**
     * Atomically disconnects the connection whose Observe stream owns [token]. A stale stream
     * cannot disconnect a connection observed by another token: ownership verification,
     * connection removal, and attached-device detachment share one lifecycle-lock transaction.
     */
    suspend fun disconnectObservedClient(
        id: String,
        token: Any,
        closer: (String) -> Unit,
        reason: String,
    ): Int =
        disconnectClientWithin(
            id = id,
            reason = reason,
            perAttachedDeviceMs = DEVICE_SESSION_CLOSE_TIMEOUT_MS,
            totalTimeoutMs = null,
            expectedObserveOwner = token,
            completedObserveCloser = closer,
        )

    /**
     * Disconnects the client and detaches every owned device. Idempotent. Returns the number
     * detached (or attempted), preserving the explicit-Disconnect contract. Each cleanup is
     * bounded by [perAttachedDeviceMs] inside NonCancellable so one stuck cleanup cannot prevent
     * the others; failures and timeouts are logged with quarantine detail and counted, not thrown.
     */
    suspend fun disconnectClient(
        id: String,
        reason: String,
        perAttachedDeviceMs: Long = DEVICE_SESSION_CLOSE_TIMEOUT_MS,
        onCleanupIssue: (serial: String, detail: String) -> Unit = { _, _ -> },
    ): Int = disconnectClientWithin(id, reason, perAttachedDeviceMs, totalTimeoutMs = null, onCleanupIssue = onCleanupIssue)

    /**
     * Internal seam for the connection-level exhaustion branch: production calls this via
     * [disconnectClient] (no total deadline) and [close] (connection share of the shutdown
     * budget). Tests drive it directly with `totalTimeoutMs = 0` for an already-exhausted
     * connection-local deadline without relying on wall-clock expiry.
     */
    internal suspend fun disconnectClientWithin(
        id: String,
        reason: String,
        perAttachedDeviceMs: Long,
        totalTimeoutMs: Long?,
        expectedObserveOwner: Any? = null,
        completedObserveCloser: ((String) -> Unit)? = null,
        onCleanupIssue: (serial: String, detail: String) -> Unit = { _, _ -> },
        onlyIf: (ConnectedClient) -> Boolean = { true },
    ): Int =
        withContext(NonCancellable) {
            val snapshot =
                synchronized(lifecycleLock) { removeConnectionLocked(id, reason, expectedObserveOwner, completedObserveCloser, onlyIf) }
                    ?: return@withContext 0
            // End Observe promptly once disconnect owns the state transition. Device cleanup may take
            // its full bound and must not keep a dead liveness stream heartbeating meanwhile.
            snapshot.endObserve(reason)
            val deadlineNanos = totalTimeoutMs?.let(::deadlineAfterMs)
            val devices = snapshot.attachedDevices
            // Once the connection's shutdown share is exhausted, the snapshot has already removed
            // every owned device from the authoritative registry. Launch every cleanup without
            // awaiting so N uncooperative devices cannot add N ms.
            if (deadlineNanos != null && remainingMs(deadlineNanos) <= 0L) {
                devices.forEach { launchDetachedCleanup(it, shutdownAttachedDeviceMs, "attached device ${it.id}") }
                endRecordings(id)
                config.log("connection $id shutdown budget exhausted; ${devices.size} attached device(s) detached with cleanup launched")
                return@withContext devices.size
            }
            // Devices are independent (one lock each), so they close concurrently: disconnect takes
            // one device's bound, not the sum.
            val timeoutMs = deadlineNanos?.let { minOf(perAttachedDeviceMs, remainingMs(it).coerceAtLeast(1L)) } ?: perAttachedDeviceMs
            coroutineScope {
                devices
                    .map { attachedDevice ->
                        async {
                            val detail = closeAttachedDevice(attachedDevice, timeoutMs, shutdown = totalTimeoutMs != null)
                            if (detail != null) onCleanupIssue(attachedDevice.deviceSession.serial, detail)
                            config.log("attached device ${attachedDevice.id} detached" + (detail?.let { " (quarantined: $it)" } ?: ""))
                        }
                    }.awaitAll()
            }
            endRecordings(id)
            config.log("connection $id disconnected ($reason): attachedDevices=${devices.size}")
            return@withContext devices.size
        }

    /** A closed connection's evidence and recordings end with it, after its devices' logs closed. */
    private fun endRecordings(id: String) {
        evidence.endConnection(id)
        runCatching { retainedLogs.endConnection(id) }.onFailure { config.log("could not end the history recordings of connection $id") }
    }

    private data class Snapshot(
        val attachedDevices: List<AttachedDevice>,
        val hooks: List<(String) -> Unit>,
    ) {
        fun endObserve(reason: String) = hooks.forEach { hook -> runCatching { hook(reason) } }
    }

    /**
     * The one connection teardown transition, called with [lifecycleLock] held: removes the
     * connection and every device it owns from the registries and takes its Observe hooks. Null
     * when the connection is gone, already closed, (with [expectedObserveOwner]) observed by
     * another stream, or no longer what a timer saw ([onlyIf]). Slow device cleanup happens after
     * the lock is released.
     */
    private fun removeConnectionLocked(
        id: String,
        reason: String,
        expectedObserveOwner: Any? = null,
        completedObserveCloser: ((String) -> Unit)? = null,
        onlyIf: (ConnectedClient) -> Boolean = { true },
    ): Snapshot? {
        val connection = clientConnectionsById[id] ?: return null
        if (connection.closed || !onlyIf(connection)) return null
        if (expectedObserveOwner != null && connection.observeOwner !== expectedObserveOwner) return null
        check(clientConnectionsById.remove(id, connection))
        connection.closed = true
        connection.idleReaper?.cancel()
        // History is evidence; failing to finish it must not keep the connection's devices leased.
        val unfinished = if (connection.inFlight > 0) "connection ended with calls in flight; outcomes may be unknown" else ""
        runCatching { retainedLogs.close(retainedLogs.archive(id, id), unfinished) }
            .onFailure { config.log("could not finish the history of connection $id: ${it.message}") }
        // AttachedDevice.ownerConnectionId is the sole ownership index.
        val owned = detachOwnedAttachedDevices(connection.id)
        tests.connectionClosed(id)
        owned.forEach { appendDetached(it, reason) }
        activity.append(
            Activity.newBuilder().setClientConnectionId(id).setConnectionClosed(ConnectionClosed.newBuilder().setReason(reason)),
        )
        completedObserveCloser?.let { connection.onDisconnect.remove(it) }
        val hooks = connection.onDisconnect.toList()
        connection.onDisconnect.clear()
        connection.observeOwner = null
        return Snapshot(owned, hooks)
    }

    /** Called with [lifecycleLock] held, like every lifecycle append, so watchers see them in order. */
    private fun appendDetached(
        device: AttachedDevice,
        reason: String,
    ) {
        activity.append(
            Activity
                .newBuilder()
                .setClientConnectionId(device.ownerConnectionId)
                .setDeviceDetached(
                    DeviceDetached
                        .newBuilder()
                        .setAttachedDeviceId(device.id)
                        .setSerial(device.deviceSession.serial)
                        .setReason(reason),
                ),
        )
    }

    /** Called with [lifecycleLock] held; scans and removes every device owned by [connectionId]. */
    private fun detachOwnedAttachedDevices(connectionId: String): List<AttachedDevice> {
        val owned = attachedDevicesById.values.filter { it.ownerConnectionId == connectionId }
        owned.forEach { attachedDevicesById.remove(it.id) }
        return owned
    }

    /**
     * Returns null on clean cleanup, otherwise the quarantine detail (failure message or timeout).
     * The close runs in an independent daemon scope because the production [DeviceSession.close]
     * is deliberately NonCancellable. Merely wrapping it in `withTimeoutOrNull` would therefore
     * not bound this caller. On a daemon-side timeout the core close keeps running under its own
     * deadline so it can still journal quarantine and release the lease, while shutdown proceeds
     * to later attached devices.
     */
    private suspend fun closeDeviceBounded(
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
                if (error != null) config.log("$label eventual cleanup failed: ${error.message}")
            }
            return timeoutDetail
        }
        return outcome.exceptionOrNull()?.let { it.message ?: it.toString() } ?: poison?.let { it.message ?: it.toString() }
    }

    /**
     * Fire-and-forget device cleanup for exhausted shutdown: state is already detached.
     * Best effort: process exit may cut it short; the next attachment recovers a non-terminal journal.
     */
    private fun launchDetachedCleanup(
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
            config.log("$label detached cleanup finished" + (detail?.let { " (quarantined: $it)" } ?: ""))
        }
    }

    /** Stop scrcpy before releasing this session's serial lock. An audio failure does not skip
     * driver cleanup; both diagnostics are preserved in the detach detail. */
    private suspend fun closeAttachedDevice(
        device: AttachedDevice,
        timeoutMs: Long,
        shutdown: Boolean,
    ): String? {
        device.appDeaths.close()
        device.detached.complete(Unit)
        // The last command may have failed: its capture is why the caller will read it.
        device.closeEvidence(shutdown)
        learner.sessionEnded()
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
            val sessionError = closeDeviceBounded(device.deviceSession, timeoutMs, "attached device ${device.id}")
            return listOfNotNull(audioError, sessionError).takeIf { it.isNotEmpty() }?.joinToString("; ")
        }
        val audioError = runCatching { device.recording.close() }.exceptionOrNull()?.message
        val elapsedMs = (System.nanoTime() - started).coerceAtLeast(0L) / 1_000_000L
        // Audio and driver cleanup share the same device budget, rather than adding two full
        // shutdown deadlines. Even an audio failure must not skip journal/driver close.
        val remainingMs = (timeoutMs - elapsedMs).coerceAtLeast(1L)
        val sessionError = closeDeviceBounded(device.deviceSession, remainingMs, "attached device ${device.id}")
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

    private fun deadlineAfterMs(timeoutMs: Long): Long {
        val timeoutNanos = timeoutMs.coerceAtLeast(0L).coerceAtMost(Long.MAX_VALUE / 1_000_000L) * 1_000_000L
        return System.nanoTime().let { now -> if (Long.MAX_VALUE - now < timeoutNanos) Long.MAX_VALUE else now + timeoutNanos }
    }

    private fun remainingMs(deadlineNanos: Long): Long = ((deadlineNanos - System.nanoTime()).coerceAtLeast(0L) / 1_000_000L)

    // ---- devices -----------------------------------------------------------------------------

    /** Every device ADB lists with what the journal and the per-serial lock say about it. */
    suspend fun devices(): List<DeviceEntry> {
        val listed = config.adb.deviceStates()
        val live = synchronized(lifecycleLock) { attachedDevicesById.values.toList() }
        val online = listed.filter { it.state == AdbDeviceState.ONLINE }.map { it.serial }.toSet()
        deviceProperties.keys.retainAll(online)
        coroutineScope {
            online
                .filter { !deviceProperties.containsKey(it) }
                .map { serial -> async { readProperties(serial)?.let { deviceProperties[serial] = it } } }
                .awaitAll()
        }
        return listed.map { device ->
            val serial = device.serial
            if (device.state !=
                AdbDeviceState.ONLINE
            ) {
                return@map DeviceEntry(serial, DeviceStatus.Unavailable(device.state, device.rawState))
            }
            val store = SessionJournalStore(config.journalRoot, serial)
            val owner = live.firstOrNull { it.deviceSession.serial == serial }?.ownerConnectionId
            val status =
                quarantine(store)?.let { if (it.inspected) it.copy(ownerConnectionId = owner) else it }
                    ?: live.firstOrNull { it.deviceSession.serial == serial }?.let { DeviceStatus.Held(it.ownerConnectionId) }
                    ?: if (store.isLeased()) DeviceStatus.Held(null) else DeviceStatus.Free
            DeviceEntry(serial, status, deviceProperties[serial])
        }
    }

    /**
     * [DeviceDoctor.unquarantine] on [serial]; a device another session (of any process) holds is
     * [DeviceBusyException]. Attaches never race it: both take the per-serial lock.
     */
    suspend fun unquarantine(serial: String): DeviceDoctor.UnquarantineOutcome.Unquarantined? =
        when (val outcome = DeviceDoctor.unquarantine(config.adb, config.journalRoot, serial)) {
            DeviceDoctor.UnquarantineOutcome.InUse -> throw DeviceBusyException(serial, 0)
            DeviceDoctor.UnquarantineOutcome.NotQuarantined -> null
            is DeviceDoctor.UnquarantineOutcome.Unquarantined -> outcome.also { config.log("$serial unquarantined (was: ${it.reason})") }
        }

    /** [Adb.deviceEpochSeconds], or null when unreadable: evidence then falls back to whole buffers. */
    private suspend fun deviceClock(serial: String): Long? =
        try {
            config.adb.deviceEpochSeconds(serial)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            config.log("device clock of $serial unreadable: ${error.message}")
            null
        }

    /** [Adb.deviceProperties], or null when the device does not answer: listing never fails on one device. */
    private suspend fun readProperties(serial: String): DeviceProperties? =
        try {
            config.adb.deviceProperties(serial)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            config.log("device properties of $serial unreadable: ${error.message}")
            null
        }

    /** The quarantine, or null when usable. An unreadable journal is not "free": attach would fail on it. */
    private fun quarantine(store: SessionJournalStore): DeviceStatus.Quarantined? =
        runCatching {
            store
                .read()
                ?.let { record ->
                    when {
                        record.state == JournalState.QUARANTINED -> {
                            DeviceStatus.Quarantined(record.quarantineReason ?: "QUARANTINED", retryOnAttach = record.restoreRetryable)
                        }

                        // Inspected while a session holds it; a crashed inspection is plainly quarantined.
                        record.inspectedQuarantine != null -> {
                            DeviceStatus.Quarantined(checkNotNull(record.inspectedQuarantine), inspected = store.isLeased())
                        }

                        else -> {
                            null
                        }
                    }
                }
        }.getOrElse { DeviceStatus.Quarantined("journal unreadable: ${it.message ?: it}") }

    // ---- attached devices --------------------------------------------------------------------

    data class AttachDeviceOptions(
        val skipDriverInstall: Boolean,
        val defaultTimeoutMs: Long,
        /** How long [attachDevice] may wait for another DeviceSession's lock on the serial. */
        val leaseTimeoutMs: Long,
        /** [DeviceSessionConfig.inspectQuarantined]. */
        val inspectQuarantined: Boolean = false,
        /** Read the device's logcat for the whole attachment ([AttachedDevice.logs]). */
        val captureLogs: Boolean = false,
        val driverStart: io.github.noamcohen48.tap.host.DriverStart = io.github.noamcohen48.tap.host.DriverStart.AUTO,
        /** What to capture around the attachment's commands; the service defaults it to on. */
        val evidence: EvidenceRules = EvidenceRules.OFF,
        /** Whether what is done here may go into the maps of the apps that are learned. */
        val learn: Boolean = true,
    )

    /**
     * Why [serial]'s installed driver is not byte for byte [driver] (missing, another build, a
     * split install, a digest that cannot be read), or null when it is.
     */
    private suspend fun driverMismatch(
        serial: String,
        driver: DriverApks,
    ): String? =
        try {
            val (driverSha256, testSha256) = withContext(Dispatchers.IO) { driver.sha256() }
            val installedDigests = config.adb.packages.installedApksSha256(serial, listOf(DRIVER_PACKAGE, DRIVER_TEST_PACKAGE))
            listOf(DRIVER_PACKAGE to driverSha256, DRIVER_TEST_PACKAGE to testSha256).firstNotNullOfOrNull { (packageName, expected) ->
                val installed = installedDigests.getValue(packageName)
                when {
                    installed.isEmpty() -> "$packageName is not installed"

                    installed !=
                        listOf(
                            expected,
                        )
                    -> "$packageName is another build (${installed.joinToString { it.take(12) }}, expected ${expected.take(12)})"

                    else -> null
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (uncertain: AdbReapUncertainException) {
            // Startup must quarantine an unreaped child, not attempt an install beside it.
            throw uncertain
        } catch (gated: AdbRunnerGatedException) {
            // No command started; preserve the temporary admission failure, without reinstalling.
            throw gated
        } catch (error: Exception) {
            "its digest could not be read: ${error.message ?: error}"
        }

    internal suspend fun <T> measureAttachmentStage(
        serial: String,
        stage: String,
        block: suspend () -> T,
    ): T = AttachmentTimings(serial, config.log).measure(stage, block)

    suspend fun attachDevice(
        ownerConnectionId: String,
        serial: String,
        options: AttachDeviceOptions,
    ): AttachedDevice {
        synchronized(lifecycleLock) {
            clientConnectionsById[ownerConnectionId]?.takeUnless { it.closed }
                ?: throw UnknownClientConnectionException(ownerConnectionId)
        }
        markInUse(ownerConnectionId)
        val driver = config.driver?.takeUnless { options.skipDriverInstall }
        val log = DriverLogBuffer()
        val deviceConfig =
            DeviceSessionConfig(
                serial = serial,
                driverApk = driver?.driverApk,
                driverTestApk = driver?.driverTestApk,
                // Decided under the serial lock, so no other open can install between the check
                // and this session's driver start. A device whose driver APKs are not byte for
                // byte this daemon's (another daemon's build, an emulator snapshot restored with
                // an older driver of the same version, a manual reinstall) is reinstalled now.
                installDriver = {
                    driver != null &&
                        driverMismatch(serial, driver)?.also { config.log("installing the driver on $serial: $it") } != null
                },
                journalRoot = config.journalRoot,
                adb = config.adb,
                driverLog = log::append,
                lifecycleLog = config.log,
                runtimeCache = runtimeCache,
                driverStart = options.driverStart,
                leaseTimeoutMs = options.leaseTimeoutMs,
                inspectQuarantined = options.inspectQuarantined,
            )
        val device: DaemonDeviceSession = opener.open(deviceConfig)
        val attachedAt: Long?
        // Registration is one lifecycle transaction. If disconnect wins while attachment is
        // suspended, the DeviceSession is closed before exposure: no orphan lease.
        val registered: AttachedDevice? =
            try {
                // Include the clock probe in the guard: we already own the serial lease.
                // One second earlier because `date +%s` truncates; keep the logs of open itself.
                attachedAt = (device.observedEpochSeconds ?: measureAttachmentStage(serial, "daemon_attach_clock") {
                    deviceClock(serial)
                })?.minus(1)
                measureAttachmentStage(serial, "daemon_attach_register") {
                    synchronized(lifecycleLock) {
                        val owner = clientConnectionsById[ownerConnectionId]?.takeUnless { it.closed }
                        if (owner == null) {
                            null
                        } else {
                            val attachedId = UUID.randomUUID().toString()
                            val logArchive = if (options.captureLogs) retainedLogs.open(attachedId, ownerConnectionId, serial) else null
                            val attachedDevice =
                                AttachedDevice(
                                    attachedId,
                                    ownerConnectionId,
                                    device,
                                    options.defaultTimeoutMs,
                                    log,
                                    owner.events,
                                    DeviceRecordings(serial) {
                                        DeviceRecording(
                                            serial,
                                            config.stateDir,
                                            deps.scrcpyLaunch?.let {
                                                ScrcpyRecorder(serial, config.stateDir, config.scrcpy, config.adb.executable, it)
                                            } ?: ScrcpyRecorder(serial, config.stateDir, config.scrcpy, config.adb.executable),
                                            video.takeIf { config.scrcpyServer != null },
                                            config.scrcpyServer?.let {
                                                { settings: AudioSettings -> sharedAudio.recordingSource(serial, settings) }
                                            },
                                            config.log,
                                            scrcpyServer = config.scrcpyServer,
                                        )
                                    },
                                    attachedAt,
                                    AppDeaths(config.adb, serial, attachedAt, config.log),
                                    if (options.captureLogs) {
                                        DeviceLog(installedPackages = {
                                            config.adb.packages.packageUids(serial)
                                        }, retained = retainedLogs, archive = logArchive)
                                    } else {
                                        null
                                    },
                                    evidence,
                                    options.evidence,
                                    if (options.learn) learner.apps::active else ({ emptyMap() }),
                                    options.learn,
                                )
                            val redactor = attachedDevice.eventRedactor
                            val deathArchive = retainedLogs.archive(ownerConnectionId, ownerConnectionId)
                            attachedDevice.appDeaths.onGap = { reason ->
                                runCatching { retainedLogs.interruption(deathArchive, "$serial: $reason") }
                            }
                            attachedDevice.appDeaths.onRecord = { death ->
                                try {
                                    val receipt =
                                        io.github.noamcohen48.tap.api.v1.HistoryDeath
                                            .newBuilder()
                                            .setAttachedDeviceId(attachedId)
                                            .setSerial(serial)
                                            .setDeath(death)
                                            .build()
                                    retainedLogs.appendDeath(deathArchive, receipt) { durableDeath(it, redactor) }
                                } catch (_: Exception) {
                                    runCatching {
                                        retainedLogs.close(
                                            deathArchive,
                                            "durable app-death capture failed; evidence is incomplete",
                                        )
                                    }
                                }
                            }
                            val previousRedaction = redactor.changed
                            redactor.changed = {
                                try {
                                    previousRedaction()
                                } finally {
                                    // One archive that failed must not leave the other with the secret.
                                    val connectionArchive = retainedLogs.archive(ownerConnectionId, ownerConnectionId)
                                    retainedLogs.redact(connectionArchive) { entry ->
                                        if (entry.hasEvent() &&
                                            entry.event.attachedDeviceId == attachedId
                                        ) {
                                            entry.toBuilder().setEvent(durableEvent(entry.event, redactor)).build()
                                        } else if (entry.hasDeath() && entry.death.attachedDeviceId == attachedId) {
                                            entry.toBuilder().setDeath(durableDeath(entry.death, redactor)).build()
                                        } else if (entry.hasEvidence() && entry.evidence.evidence.attachedDeviceId == attachedId) {
                                            entry.toBuilder().setEvidence(retainedLogs.redactEvidence(connectionArchive, entry.evidence, redactor::redact)).build()
                                        } else {
                                            entry
                                        }
                                    }
                                }
                            }
                            attachedDevicesById[attachedDevice.id] = attachedDevice
                            activity.append(
                                Activity
                                    .newBuilder()
                                    .setClientConnectionId(ownerConnectionId)
                                    .setDeviceAttached(
                                        DeviceAttached
                                            .newBuilder()
                                            .setAttachedDeviceId(attachedDevice.id)
                                            .setSerial(serial)
                                            .setGeneration(device.generation),
                                    ),
                            )
                            attachedDevice
                        }
                    }
                }
            } catch (error: Throwable) {
                withContext(NonCancellable) {
                    closeDeviceBounded(device, DEVICE_SESSION_CLOSE_TIMEOUT_MS, "failed attachment registration on $serial")
                }
                throw error
            }
        if (registered == null) {
            withContext(NonCancellable) {
                val detail = closeDeviceBounded(device, DEVICE_SESSION_CLOSE_TIMEOUT_MS, "orphaned attachment on $serial")
                config.log("orphaned attachment on $serial cleaned before exposure" + (detail?.let { " (quarantined: $it)" } ?: ""))
            }
            throw UnknownClientConnectionException(ownerConnectionId)
        }
        // Nobody knows the attachment's id yet, so a failed or cancelled setup must detach it here:
        // otherwise the device stays leased until its connection ends.
        try {
            measureAttachmentStage(serial, "daemon_attach_log_capture") {
                registered.logs?.let { logs ->
                    logs.refreshPackageOwnership(force = true)
                    logs.startPackageRefresh()
                    // Started only now: an attachment that lost to a disconnect never had a child to reap.
                    // A detach that already won closes the log, and the capture's lines then go nowhere.
                    val capture = LogcatCapture(config.adb, serial, attachedAt, logs)
                    registered.logcat = capture
                    capture.start()
                    if (synchronized(lifecycleLock) { attachedDevicesById[registered.id] } == null) registered.closeLogs()
                }
            }
            registered.appDeaths.start()
        } catch (error: Throwable) {
            runCatching { detachDevice(registered.id, ownerConnectionId) }
            throw error
        }
        config.log(
            "attached device ${registered.id} attached on $serial (generation ${device.generation}) for client connection $ownerConnectionId",
        )
        return registered
    }

    /**
     * Returns the attached device, rejecting use after sticky reap quarantine so a poisoned device
     * cannot be driven through a direct command path that bypasses [AppLifecycle].
     * [requireDriver] false: the call works without the driver, so a broken one does not refuse it.
     * [inUse] false: the call does not count as use of a held connection (a long wait that must not keep it alive).
     */
    suspend fun attachedDevice(
        id: String,
        clientConnectionId: String,
        requireDriver: Boolean = true,
        inUse: Boolean = true,
    ): AttachedDevice {
        val found = synchronized(lifecycleLock) { attachedDevicesById[id] } ?: throw UnknownAttachedDeviceException(id)
        if (found.ownerConnectionId != clientConnectionId) throw NotOwnerException(id, clientConnectionId)
        // Audio lives outside the driver. Its owner may still collect a recording after TAP1
        // transport loss; only driver-dependent calls require a usable driver connection.
        if (requireDriver) found.deviceSession.checkUsable()
        if (inUse) markInUse(clientConnectionId)
        return found
    }

    /**
     * Returns null when cleanup was clean, otherwise the quarantine detail. Removal from the
     * registry is one transaction, so cleanup happens exactly once even when explicit Detach
     * races connection teardown; the device close itself is bounded inside NonCancellable.
     */
    suspend fun detachDevice(
        id: String,
        clientConnectionId: String,
        timeoutMs: Long = DEVICE_SESSION_CLOSE_TIMEOUT_MS,
    ): String? =
        withContext(NonCancellable) {
            val attachedDevice =
                synchronized(lifecycleLock) {
                    val found = attachedDevicesById[id] ?: throw UnknownAttachedDeviceException(id)
                    if (found.ownerConnectionId != clientConnectionId) throw NotOwnerException(id, clientConnectionId)
                    attachedDevicesById.remove(id)?.also { appendDetached(it, "detached") }
                } ?: throw UnknownAttachedDeviceException(id)
            markInUse(clientConnectionId)
            val detail = closeAttachedDevice(attachedDevice, timeoutMs, shutdown = false)
            config.log("attached device $id detached" + (detail?.let { " (quarantined: $it)" } ?: ""))
            return@withContext detail
        }

    /**
     * Bounded shutdown: every connection is attempted within [timeoutMs]. Remaining time is
     * propagated to each connection disconnect and attached-device detach as effective-timeout children inside
     * NonCancellable boundaries; a stuck cleanup is quarantined and the next one is still
     * attempted. Once the shared deadline is exhausted, all remaining connections and attached devices
     * are atomically detached, every remaining device cleanup is launched on the owned cleanup
     * scope without serially awaiting any of them, and this function returns immediately — so
     * `close(timeoutMs)` plus the server's `awaitTermination` on the remaining hook budget (see
     * `TapDaemonMain`) cannot exceed the advertised hook budget beyond scheduling overhead. Detached
     * cleanups are best effort with their own core deadline and may be cut short by process exit;
     * the next attachment recovers a non-terminal journal. Never throws. Connections or attachments
     * attempted during shutdown fail (`DaemonClosingException` / `UnknownClientConnectionException`)
     * and never escape teardown: `closing` is set before the first close, and registration loses to
     * the detached state so orphans are closed before exposure.
     */
    suspend fun close(timeoutMs: Long = shutdownTotalMs) {
        retentionMaintenance.cancel()
        learning.cancel()
        withContext(NonCancellable) {
            val deadlineNanos = deadlineAfterMs(timeoutMs)
            runtimeCache?.stopAccepting()
            val idleCleanup =
                runtimeCache?.let { cache ->
                    cleanupScope.async { runCatching { cache.close(minOf(timeoutMs, 5_000).coerceAtLeast(1)) } }
                }
            video.stop()
            val ids =
                synchronized(lifecycleLock) {
                    closing = true
                    clientConnectionsById.keys.toList()
                }
            ids.forEachIndexed { index, id ->
                val remainingConnections = ids.size - index
                val remainingMs = remainingMs(deadlineNanos)
                if (remainingMs <= 0L) {
                    // Strict bound: detach everything still registered in one transaction, launch
                    // every remaining cleanup without awaiting, and return immediately. The old code
                    // logged "may remain" here and left later connections registered.
                    val detached =
                        synchronized(
                            lifecycleLock,
                        ) { ids.subList(index, ids.size).mapNotNull { removeConnectionLocked(it, "daemon shutdown") } }
                    detached.forEach { it.endObserve("daemon shutdown") }
                    val detachedDevices = detached.flatMap { it.attachedDevices }
                    detachedDevices.forEach { attachedDevice ->
                        launchDetachedCleanup(
                            attachedDevice,
                            shutdownAttachedDeviceMs,
                            "attached device ${attachedDevice.id}",
                        )
                    }
                    config.log(
                        "daemon shutdown budget ${timeoutMs}ms exhausted; " +
                            "${detached.size} connection(s), ${detachedDevices.size} attached device(s) " +
                            "detached with cleanup launched",
                    )
                    activity.close()
                    video.awaitStop(0)
                    sharedAudio.stop()
                    sharedAudio.awaitStop(0)
                    return@withContext
                }
                // Reserve a share for every later connection. disconnectClient applies the same
                // rule to its attached devices, so one stuck cleanup never consumes all remaining time.
                val connectionBudgetMs = (remainingMs / remainingConnections).coerceAtLeast(1L)
                runCatching {
                    disconnectClientWithin(
                        id,
                        "daemon shutdown",
                        perAttachedDeviceMs = minOf(shutdownAttachedDeviceMs, connectionBudgetMs),
                        totalTimeoutMs = connectionBudgetMs,
                    )
                }.onFailure { config.log("connection $id shutdown failed: ${it.message}") }
            }
            if (idleCleanup != null) withTimeoutOrNull(remainingMs(deadlineNanos).coerceAtLeast(1)) { idleCleanup.await() }
            activity.close()
            video.awaitStop(remainingMs(deadlineNanos))
            // After the connections: their recordings left the captures they shared on detach.
            sharedAudio.stop()
            sharedAudio.awaitStop(remainingMs(deadlineNanos))
            if (learner.apps.list().isNotEmpty()) {
                withTimeoutOrNull(minOf(LEARN_ON_CLOSE_MS, remainingMs(deadlineNanos))) { cleanupScope.async { learner.pass() }.await() }
            }
        }
    }

    // ---- test hooks --------------------------------------------------------------------------

    internal fun attachedDeviceIds(): Set<String> = synchronized(lifecycleLock) { attachedDevicesById.keys.toSet() }

    internal fun attachedDeviceIdsForConnection(id: String): Set<String>? =
        synchronized(lifecycleLock) {
            clientConnectionsById[id]?.let {
                attachedDevicesById.values
                    .filter { device -> device.ownerConnectionId == id }
                    .mapTo(mutableSetOf()) { it.id }
            }
        }

    internal fun clientConnectionExists(id: String): Boolean = synchronized(lifecycleLock) { clientConnectionsById.containsKey(id) }

    internal fun observeOwnerPresent(id: String): Boolean = synchronized(lifecycleLock) { clientConnectionsById[id]?.observeOwner != null }

    internal fun onDisconnectCount(id: String): Int = synchronized(lifecycleLock) { clientConnectionsById[id]?.onDisconnect?.size ?: 0 }
}
