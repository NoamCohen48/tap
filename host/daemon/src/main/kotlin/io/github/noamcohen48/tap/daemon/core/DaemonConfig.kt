package io.github.noamcohen48.tap.daemon.core

import io.github.noamcohen48.tap.host.Adb
import java.nio.file.Path
import kotlinx.coroutines.launch

class DaemonConfig(
    val adb: Adb,
    /** This daemon's own files: history, saved maps, learned apps, uploads. */
    val stateDir: Path,
    /** `--state-dir`: what daemons of every API epoch share. */
    val sharedDir: Path = stateDir,
    /** Device locks and journals. Shared, so that two daemons never use one device. */
    val journalRoot: Path = sharedDir.resolve("sessions"),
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

internal const val DEFAULT_DRIVER_IDLE_TIMEOUT_MS = 60_000L
