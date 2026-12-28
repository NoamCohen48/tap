package io.github.noamcohen48.tap.daemon.cli

import io.github.noamcohen48.tap.api.v1.ClientConnectionServiceGrpc
import io.github.noamcohen48.tap.api.v1.InfoRequest
import io.github.noamcohen48.tap.daemon.core.DAEMON_SHUTDOWN_TOTAL_MS
import io.github.noamcohen48.tap.daemon.core.DaemonConfig
import io.github.noamcohen48.tap.daemon.core.DriverApks
import io.github.noamcohen48.tap.daemon.core.TapDaemon
import io.github.noamcohen48.tap.daemon.grpc.AppDataService
import io.github.noamcohen48.tap.daemon.grpc.AppMapService
import io.github.noamcohen48.tap.daemon.grpc.AndroidSystemService
import io.github.noamcohen48.tap.daemon.grpc.DeviceDataService
import io.github.noamcohen48.tap.daemon.grpc.AppService
import io.github.noamcohen48.tap.daemon.grpc.ClientConnectionService
import io.github.noamcohen48.tap.daemon.grpc.DAEMON_VERSION
import io.github.noamcohen48.tap.daemon.grpc.DeviceLogService
import io.github.noamcohen48.tap.daemon.grpc.DeviceService
import io.github.noamcohen48.tap.daemon.grpc.EvidenceService
import io.github.noamcohen48.tap.daemon.grpc.HistoryService
import io.github.noamcohen48.tap.daemon.grpc.SourceInterceptor
import io.github.noamcohen48.tap.daemon.grpc.StepInterceptor
import io.github.noamcohen48.tap.daemon.grpc.TestService
import io.github.noamcohen48.tap.daemon.grpc.TokenAuthInterceptor
import io.github.noamcohen48.tap.daemon.grpc.WatchService
import io.github.noamcohen48.tap.daemon.grpc.AnalysisService
import io.github.noamcohen48.tap.host.Adb
import io.grpc.ManagedChannelBuilder
import io.grpc.Metadata
import io.grpc.Server
import io.grpc.Status
import io.grpc.StatusRuntimeException
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder
import io.grpc.stub.MetadataUtils
import kotlinx.coroutines.runBlocking
import java.io.File
import java.lang.invoke.MethodHandles
import java.lang.management.ManagementFactory
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.system.exitProcess

/** Explicit total budget for the shutdown hook before `server.awaitTermination`. */
const val DAEMON_SHUTDOWN_HOOK_TIMEOUT_MS = DAEMON_SHUTDOWN_TOTAL_MS

private const val STOP_SLACK_MS = 5_000L

/**
 * `tap start  [--port N] [--state-dir DIR] [--adb PATH] [--scrcpy PATH] [--scrcpy-server JAR] [--trace-processor PATH] [--simpleperf PATH] [--driver-apk APK --driver-test-apk APK]` — background
 * `tap serve  (same options)` — run in the foreground
 * `tap status [--state-dir DIR]`
 * `tap stop   [--state-dir DIR] [--all]`
 * `tap doctor [--state-dir DIR] [--adb PATH] [--serial SERIAL] [--fix]` — what ended sessions left behind
 * `tap unquarantine --serial SERIAL [--state-dir DIR] [--adb PATH]` — put a quarantined device back in service
 *
 * Starting the daemon is explicit: clients never spawn it. `start` is idempotent — a live
 * daemon is reported and reused, unless it is an older version without clients, which the new one
 * replaces — and like the ADB server a started daemon stays up until
 * `stop`, so every test process on the machine shares it.
 *
 * `serve` holds `daemon.lock` in its [epochDirectory] for its whole life (one daemon per API epoch
 * and state dir), binds loopback only and writes `daemon.json` there (0600: port, pid, token, version). Every RPC
 * must present that per-instance token (`authorization: Bearer <token>`), so only the owner of
 * the state dir can drive the daemon; `stop` and `status` use it to prove they reach the daemon
 * the descriptor names before trusting its pid.
 */
fun main(args: Array<String>) {
    val code = runCli(args.toList())
    if (code != 0) exitProcess(code)
}

/** `serve` exit status when another process holds the state dir's lock. */
private const val EXIT_LOCKED = 3

internal fun defaultStateDir(): String =
    System.getenv("TAP_STATE_DIR")
        ?: Path.of(System.getProperty("user.home"), ".tap").toString()

internal fun serve(
    options: Map<String, String>,
    root: Path,
) {
    val stateDir = epochDirectory(root)
    createPrivateDirectories(stateDir)
    val lock = DaemonLock.tryAcquire(stateDir)
    if (lock == null) {
        System.err.println("another tap daemon holds ${stateDir.resolve(DaemonLock.FILE_NAME)}; use `tap status`")
        exitProcess(EXIT_LOCKED)
    }
    val port = options["--port"]?.toInt() ?: 0
    val startup = startupConfiguration(options, root)
    val adb = Adb(startup.values.getValue("--adb"))
    val log: (String) -> Unit = { line -> println("[tap] $line") }

    // The override replaces the bundled driver for every attach this daemon serves.
    val driver =
        options["--driver-apk"]?.let { apk ->
            try {
                DriverApks.override(Path.of(apk), Path.of(options.getValue("--driver-test-apk")))
            } catch (error: IllegalArgumentException) {
                System.err.println(error.message)
                exitProcess(2)
            }
        } ?: DriverApks.extractBundled(root)
    if (driver == null) log("no driver in this build and no --driver-apk; attach needs skip_driver_install")

    runCatching { carryOver(root, stateDir, log) }
        .onFailure { log("saved maps and settings of the previous version were not copied: ${it.message ?: it}") }

    val token = DaemonDescriptor.newToken()
    val scrcpy = startup.values.getValue("--scrcpy")
    // The scrcpy server JAR (4.1 to 5.1) WatchVideo and video recordings push; without it the daemon
    // serves no video and recordings use the scrcpy executable.
    val scrcpyServer = startup.values["--scrcpy-server"]?.let(Path::of)
    val daemon =
        TapDaemon(
            DaemonConfig(
                adb,
                stateDir,
                sharedDir = root,
                driver = driver,
                log = log,
                scrcpy = scrcpy,
                scrcpyServer = scrcpyServer,
                traceProcessor = startup.values.getValue("--trace-processor"),
                simpleperf = startup.values.getValue("--simpleperf"),
                driverIdleTimeoutMs = startup.values.getValue("--driver-idle-timeout-ms").toLong(),
                startupOptions = startup.values,
                startupOptionSources = startup.sources,
            ),
        )
    val server: Server =
        NettyServerBuilder
            .forAddress(InetSocketAddress("127.0.0.1", port))
            .addService(ClientConnectionService(daemon, stop = { Thread { exitProcess(0) }.start() }))
            .addService(DeviceService(daemon))
            .addService(AppService(daemon))
            .addService(AndroidSystemService(daemon))
            .addService(DeviceDataService(daemon))
            .addService(AppDataService(daemon))
            .addService(DeviceLogService(daemon))
            .addService(HistoryService(daemon))
            .addService(EvidenceService(daemon))
            .addService(AppMapService(daemon))
            .addService(WatchService(daemon))
            .addService(TestService(daemon))
            .addService(AnalysisService(daemon))
            .intercept(StepInterceptor())
            .intercept(SourceInterceptor())
            .intercept(TokenAuthInterceptor(token))
            .maxInboundMessageSize(8 * 1024 * 1024)
            .build()
            .start()

    DaemonDescriptor(server.port, ProcessHandle.current().pid(), token, DAEMON_VERSION, adb.executable)
        .write(stateDir.resolve(DaemonDescriptor.FILE_NAME))
    log("listening on 127.0.0.1:${server.port} (state $stateDir, adb ${adb.executable}, driver ${driver?.driverApk ?: "none"})")

    Runtime.getRuntime().addShutdownHook(
        Thread {
            log("shutting down")
            server.shutdown()
            // One deadline covers both device cleanup and gRPC termination, so the two cannot add up
            // past the advertised hook budget: TapDaemon.close receives only the remaining budget and
            // itself returns within it (on exhaustion it detaches all remaining state and launches
            // every remaining cleanup fire-and-forget on its own scope, without serially awaiting),
            // then awaitTermination receives only what is still remaining. Detached cleanups are best
            // effort and may be cut short by process exit; next open recovers a non-terminal journal.
            val shutdownDeadlineNanos = System.nanoTime() + DAEMON_SHUTDOWN_HOOK_TIMEOUT_MS * 1_000_000L
            runBlocking {
                runCatching { daemon.close(remainingShutdownMs(shutdownDeadlineNanos)) }
                    .onFailure { log("shutdown cleanup failed: ${it.message}") }
            }
            val grpcTerminationMs = remainingShutdownMs(shutdownDeadlineNanos)
            if (grpcTerminationMs > 0L) server.awaitTermination(grpcTerminationMs, TimeUnit.MILLISECONDS)
            if (!server.isTerminated) {
                server.shutdownNow()
                log("shutdown budget ${DAEMON_SHUTDOWN_HOOK_TIMEOUT_MS}ms exceeded; forcing process exit")
            }
            runCatching { DaemonDescriptor.deleteIfOwned(stateDir, token) }
            lock.close()
        },
    )
    server.awaitTermination()
}

private fun remainingShutdownMs(deadlineNanos: Long): Long = ((deadlineNanos - System.nanoTime()).coerceAtLeast(0L) / 1_000_000L)

/**
 * Starts `serve` in the background and waits until it answers `Info`. Readiness is the health
 * RPC itself (no output parsing): a port is reserved and handed to the child with `--port`, and
 * the child's descriptor (for its token) is polled until the daemon answers or the child exits.
 * Prints `running 127.0.0.1:PORT pid=PID` when a live daemon already exists (nothing started),
 * or `started 127.0.0.1:PORT pid=PID`; exits non-zero when the child died or never became ready.
 * A concurrent `start` that loses the lock waits for the winner instead of failing.
 *
 * An older daemon of this epoch that no client uses is replaced, with its options where [options]
 * has none, and still reported as `running`: whoever started it expects it to stay. One in use is an error.
 */
internal fun start(
    options: Map<String, String>,
    root: Path,
    inheritVideoEnvironment: Boolean = true,
) {
    val stateDir = epochDirectory(root)
    createPrivateDirectories(stateDir)
    val live = liveDaemon(stateDir)
    if (live != null && isOlder(live.daemonVersion)) {
        val inherited = takeOver(live)
        println("replaced tap ${live.daemonVersion} (pid ${live.pid}), which no client was using")
        // As with `tap restart`, only explicit options change what the daemon ran with.
        launch(inherited + options, root, stateDir, inheritVideoEnvironment = false, replacing = true)
        return
    }
    if (live != null) {
        println("running 127.0.0.1:${live.port} pid=${live.pid}")
        return
    }
    launch(options, root, stateDir, inheritVideoEnvironment, replacing = false)
    otherDaemons(root).forEach { println("also running: $it") }
}

private fun launch(
    options: Map<String, String>,
    root: Path,
    stateDir: Path,
    inheritVideoEnvironment: Boolean,
    replacing: Boolean,
) {
    val port = options["--port"]?.toInt()?.takeIf { it > 0 } ?: freePort()
    val log = stateDir.resolve("daemon.log")
    if (!Files.exists(log)) Files.createFile(log)
    restrictToOwner(log)
    val command =
        relaunchCommand() + listOf("serve", "--port", port.toString(), "--state-dir", root.toString()) +
            options.filterKeys { it != "--port" && it != "--state-dir" }.flatMap { (key, value) -> listOf(key, value) }
    val process =
        ProcessBuilder(command)
            .apply { if (!inheritVideoEnvironment) environment().remove("TAP_SCRCPY_SERVER") }
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()))
            .redirectInput(ProcessBuilder.Redirect.from(File(if (File.separatorChar == '\\') "NUL" else "/dev/null")))
            .start()
    val deadline = System.nanoTime() + START_TIMEOUT_MS * 1_000_000
    var lostLock = false
    while (System.nanoTime() < deadline) {
        if (!lostLock && !process.isAlive) {
            if (process.exitValue() != EXIT_LOCKED) {
                System.err.println("tap serve exited with ${process.exitValue()} before becoming ready (see $log)")
                exitProcess(1)
            }
            lostLock = true
        }
        val live = liveDaemon(stateDir)
        // Another `start` won: its daemon is as good as ours, unless it is older.
        if (live != null && lostLock) return start(options, root, inheritVideoEnvironment)
        if (live != null && live.pid == process.pid()) {
            println("${if (replacing) "running" else "started"} 127.0.0.1:${live.port} pid=${live.pid}")
            return
        }
        Thread.sleep(100)
    }
    if (process.isAlive) process.destroyForcibly()
    System.err.println("tap serve did not become ready within ${START_TIMEOUT_MS / 1000}s (see $log)")
    exitProcess(1)
}

private const val START_TIMEOUT_MS = 30_000L

private enum class Probe { OK, REJECTED, DOWN }

/** The descriptor in [stateDir], if the daemon it names answers `Info` with its token. */
internal fun liveDaemon(stateDir: Path): DaemonDescriptor? = DaemonDescriptor.read(stateDir)?.takeIf { probe(it) == Probe.OK }

/**
 * `Info` against the descriptor's port with its token. [Probe.REJECTED] means something else
 * (another daemon, or an unrelated gRPC server) now owns the port.
 */
private fun probe(descriptor: DaemonDescriptor): Probe {
    val channel = ManagedChannelBuilder.forTarget("127.0.0.1:${descriptor.port}").usePlaintext().build()
    return try {
        val headers = Metadata().apply { put(TokenAuthInterceptor.AUTHORIZATION, "Bearer ${descriptor.token}") }
        val info =
            ClientConnectionServiceGrpc
                .newBlockingStub(channel)
                .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers))
                .withDeadlineAfter(2, TimeUnit.SECONDS)
                .info(InfoRequest.getDefaultInstance())
        if (info.pid == descriptor.pid) Probe.OK else Probe.REJECTED
    } catch (error: StatusRuntimeException) {
        when (error.status.code) {
            Status.Code.UNAVAILABLE, Status.Code.DEADLINE_EXCEEDED -> Probe.DOWN
            else -> Probe.REJECTED
        }
    } finally {
        channel.shutdownNow()
    }
}

/** A port that was free a moment ago; `serve` fails fast if something else takes it first. */
private fun freePort(): Int = ServerSocket(0).use { it.localPort }

/**
 * How to run this same program again: the native executable itself, or the current JVM with
 * the current JVM flags, class path and main class (the JVM dist's launcher script is not re-entered).
 */
private fun relaunchCommand(): List<String> {
    val command =
        ProcessHandle
            .current()
            .info()
            .command()
            .orElse(null)
    if (System.getProperty("org.graalvm.nativeimage.imagecode") != null && command != null) return listOf(command)
    val java = Path.of(System.getProperty("java.home"), "bin", if (File.separatorChar == '\\') "java.exe" else "java")
    // Keep the launcher's JVM flags (heap, JAVA_OPTS such as the native-image tracing agent).
    val jvmFlags = ManagementFactory.getRuntimeMXBean().inputArguments
    // This file's own class, so a package move cannot leave the relaunch pointing at nothing.
    val mainClass = MethodHandles.lookup().lookupClass().name
    return listOf(java.toString()) + jvmFlags + listOf("-cp", System.getProperty("java.class.path"), mainClass)
}

/** Prints the live daemon (never its token); the exit status is 1 when none answers. */
internal fun status(
    root: Path,
    out: (String) -> Unit = ::println,
): Int {
    val report = statusReport(root)
    out(terminalSafe(report.text))
    return report.code
}

/** `tap stop`: this version's daemon; with [all] also those of other versions in [root], which are otherwise named. */
internal fun stopCommand(
    root: Path,
    all: Boolean,
    out: (String) -> Unit,
): Int {
    val own = stop(epochDirectory(root), out)
    val others = otherDaemons(root)
    if (!all) {
        others.forEach { out("still running: $it; `tap stop --all` stops it too") }
        return own
    }
    return maxOf(own, others.maxOfOrNull { stop(it.directory.path, out) } ?: 0)
}

/** Waits for a daemon that was told to end; false when it is still there after its shutdown budget. */
internal fun awaitExit(process: ProcessHandle): Boolean =
    try {
        process.onExit().get(DAEMON_SHUTDOWN_HOOK_TIMEOUT_MS + STOP_SLACK_MS, TimeUnit.MILLISECONDS)
        true
    } catch (_: TimeoutException) {
        false
    }

/**
 * Stops the daemon whose own directory is [stateDir]. Signals it only after it proved (by answering
 * `Info` with the descriptor's token) that it is the process that wrote the descriptor, so a recycled
 * pid is never killed.
 */
internal fun stop(
    stateDir: Path,
    out: (String) -> Unit = ::println,
): Int {
    val descriptor = DaemonDescriptor.read(stateDir)
    if (descriptor == null) {
        out("no daemon running (no readable ${stateDir.resolve(DaemonDescriptor.FILE_NAME)})")
        return 0
    }
    val handle = ProcessHandle.of(descriptor.pid).orElse(null)
    val probe = probe(descriptor)
    if (probe != Probe.OK || handle == null) {
        val why =
            if (probe ==
                Probe.REJECTED
            ) {
                "port ${descriptor.port} rejects its token"
            } else {
                "daemon pid ${descriptor.pid} does not answer"
            }
        // `serve` holds the lock for its whole life: a server that is only stopped, stuck or slow keeps
        // its descriptor, without which nobody could find it again.
        val lock = DaemonLock.tryAcquire(stateDir)
        if (lock == null) {
            out(
                "a daemon is still running in $stateDir, but $why; it was not stopped. " +
                    "Try again, look at `tap logs`, or end the `tap serve` process yourself",
            )
            return 1
        }
        lock.use {
            out("stale descriptor ($why); removing it, signalling nothing")
            DaemonDescriptor.deleteIfOwned(stateDir, descriptor.token)
        }
        return 0
    }
    handle.destroy()
    if (!awaitExit(handle)) {
        System.err.println("daemon pid ${descriptor.pid} still shutting down after ${DAEMON_SHUTDOWN_HOOK_TIMEOUT_MS}ms")
        return 1
    }
    DaemonDescriptor.deleteIfOwned(stateDir, descriptor.token)
    out("stopped daemon pid ${descriptor.pid}")
    return 0
}
