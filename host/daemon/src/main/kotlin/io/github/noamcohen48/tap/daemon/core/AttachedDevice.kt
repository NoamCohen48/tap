package io.github.noamcohen48.tap.daemon.core

import io.github.noamcohen48.tap.api.v1.AppVersion
import io.github.noamcohen48.tap.api.v1.EvidenceMoment
import io.github.noamcohen48.tap.api.v1.ScreenEvidence
import io.github.noamcohen48.tap.api.v1.WatchHierarchyResponse
import io.github.noamcohen48.tap.host.AppProfile
import io.github.noamcohen48.tap.host.AppProfileException
import io.github.noamcohen48.tap.host.LogcatCapture
import io.github.noamcohen48.tap.host.SystemTrace
import io.github.noamcohen48.tap.host.SystemTraceException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull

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

    /** A shell command may have installed or removed any app. */
    internal fun appsMayHaveChanged() {
        appVersions.clear()
    }

    /** The names of the apps that are learned from this attachment now. */
    internal fun learnedPackages(): List<String> = learned().keys.sorted()

    /** [rules] with the apps that are learned at the moment. */
    internal fun learning(rules: EvidenceRules): EvidenceRules = learned().let { if (it.isEmpty()) rules else rules.copy(learned = it) }

    /** The screen the last input led to, which no later input will show; see [EvidenceRules.readsBefore]. */
    private suspend fun captureClosing(step: String?): String? {
        val rules = learning(evidenceRules)
        return if (rules.readsBefore) evidence?.capture(this, EvidenceMoment.EVIDENCE_MOMENT_CLOSING, rules, step = step) else null
    }

    /**
     * Keeps the screen shown now while the recording goes on, and returns its evidence once history can
     * have it; null when screens are not recorded.
     */
    internal suspend fun keepScreen(step: String?): ScreenEvidence? {
        val store = evidence.takeIf { evidenceRules.beforeInput } ?: return null
        val id = captureClosing(step) ?: return null
        val kept = store.get(id).evidence
        store.catchUp(ownerConnectionId, EvidenceStore.DETACH_WAIT_MS)
        return kept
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

/** For one `dumpsys package`; what is kept without a version is still kept. */
private const val APP_VERSION_MS = 5_000L
