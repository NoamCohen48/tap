package io.github.noamcohen48.tap.host

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Full packet receipt on the host, not device capture time. Compare only within [clockId]. */
data class VideoSample(
    val packet: VideoPacket,
    val receivedMonotonicNs: Long,
    val receivedEpochMs: Long,
    val clockId: String,
)

/** A passive, closeable producer. [interrupt] must unblock even an unchanged-screen socket read. */
interface VideoSource {
    suspend fun run(receive: suspend (VideoSample) -> Unit)

    fun interrupt()
}

/**
 * Optional scrcpy server (4.1 wire, see [SCRCPY_SERVER_VERSIONS]), video only, on a private
 * socket/file namespace. No driver command, attachment, audio, controls, screen wake or AUT
 * lifecycle. Never uses scrcpy's shared JAR path. The caller serializes producer lifetimes;
 * cleanup finishes before another producer can start.
 */
class ScrcpyVideoSource(
    adb: Adb,
    serial: String,
    server: Path,
    settings: VideoSettings = VideoSettings(),
) : VideoSource {
    private val session = ScrcpyServerSession(adb, serial, server, settings)

    override fun interrupt() = session.interrupt()

    override suspend fun run(receive: suspend (VideoSample) -> Unit) {
        session.run { input, ready ->
            val protocol = ScrcpyVideoProtocol(input)
            var started = false
            while (true) {
                currentCoroutineContext().ensureActive()
                val packet = protocol.next()
                val sample = VideoSample(packet, MediaClock.nowNs(), System.currentTimeMillis(), MediaClock.id)
                if (!started && packet is VideoPacket.Data && !packet.configuration && packet.key) {
                    started = true
                    ready() // a still screen sends nothing: idle is normal from here on
                }
                receive(sample)
            }
        }
    }
}

/**
 * One scrcpy server launch at a time for one stream ([ScrcpyCapture]): push, forward, start,
 * connect, then cleanup of exactly what it started (its reported PID, forward and JAR). [run]
 * may be called again after it returns; [interrupt] ends the current and every later run.
 */
internal class ScrcpyServerSession(
    private val adb: Adb,
    private val serial: String,
    private val server: Path,
    private val capture: ScrcpyCapture,
) {
    private val scid = "%08x".format(SecureRandom().nextInt() and Int.MAX_VALUE)
    private val interrupted = AtomicBoolean(false)
    private val socketLock = Any()
    private var socket: Socket? = null
    private var pid = AtomicInteger()
    private var reportedPid = CompletableDeferred<Int>()
    private var log = StringBuilder()
    private val kind = if (capture is AudioSettings) "Audio" else "Video"

    fun interrupt() {
        interrupted.set(true)
        closeSocket()
    }

    private fun closeSocket() {
        synchronized(socketLock) { runCatching { socket?.close() } }
    }

    private fun alive() {
        if (interrupted.get()) throw VideoException("$kind reader closed")
    }

    /**
     * Launches the version this server file was last seen to be (4.1 first). A server of another
     * compatible version refuses the client and names its own: relaunch once with that one.
     * [read] gets the stream after the handshake and device name; it calls `ready` once the
     * stream is flowing, which lifts the startup read timeout.
     */
    suspend fun run(read: suspend (DataInputStream, ready: () -> Unit) -> Unit): Nothing {
        if (!Files.isRegularFile(server)) throw VideoException("scrcpy server not found: $server (tap start --scrcpy-server)")
        val key = serverKey()
        val first = learnedVersions[key] ?: SCRCPY_SERVER_VERSION
        val mismatch =
            try {
                runOnce(first, read)
            } catch (error: VersionMismatchException) {
                error
            }
        if (mismatch.found !in SCRCPY_SERVER_VERSIONS || mismatch.found == first) throw mismatch.unsupported()
        learnedVersions[key] = mismatch.found
        runOnce(mismatch.found, read)
    }

    private fun serverKey(): String = "${server.toAbsolutePath()}|${Files.size(server)}|${Files.getLastModifiedTime(server).toMillis()}"

    private inner class VersionMismatchException(
        val found: String,
    ) : VideoException("scrcpy server at $server is version $found") {
        fun unsupported() =
            VideoException(
                "scrcpy server at $server is version $found; Tap speaks ${SCRCPY_SERVER_VERSIONS.joinToString()} (tap start --scrcpy-server)",
            )
    }

    private suspend fun runOnce(
        version: String,
        read: suspend (DataInputStream, ready: () -> Unit) -> Unit,
    ): Nothing = withContext(Dispatchers.IO) {
            val pid = AtomicInteger().also { this@ScrcpyServerSession.pid = it }
            val reportedPid = CompletableDeferred<Int>().also { this@ScrcpyServerSession.reportedPid = it }
            val log = StringBuilder().also { this@ScrcpyServerSession.log = it }
            var port: Int? = null
            var process: Process? = null
            val drains = ArrayList<Thread>()
            var primaryFailure: Throwable? = null
            try {
                alive()
                adb.video.pushServer(serial, server, scid)
                withContext(NonCancellable) {
                    alive()
                    port = adb.video.forwardSocket(serial, scid)
                    alive()
                    process = adb.video.startServer(serial, scid, version, capture)
                    val child = process
                    listOf(child.inputStream, child.errorStream).forEach { stream ->
                        drains +=
                            thread(isDaemon = true, name = "tap-${kind.lowercase()}-log-$scid") {
                                try {
                                    stream.use {
                                        val bytes = ByteArray(1024)
                                        while (true) {
                                            val n = it.read(bytes)
                                            if (n < 0) break
                                            synchronized(log) {
                                                log.append(String(bytes, 0, n, Charsets.UTF_8))
                                                Regex("(?m)^TAP_VIDEO_PID=([0-9]+)\\r?\\n")
                                                    .find(log)
                                                    ?.groupValues
                                                    ?.get(1)
                                                    ?.toIntOrNull()
                                                    ?.takeIf { value -> value > 0 }
                                                    ?.let { value ->
                                                        if (pid.compareAndSet(0, value)) reportedPid.complete(value)
                                                    }
                                                if (log.length > 4096) log.delete(0, log.length - 4096)
                                            }
                                        }
                                    }
                                } catch (_: java.io.IOException) {
                                    // closing the child closes its drains
                                }
                            }
                    }
                }
                // A fast socket must not race the PID drain: never publish before we can target cleanup.
                // Not `withTimeout`, whose exception would end the caller as if it had been cancelled.
                withTimeoutOrNull(5000) {
                    while (!reportedPid.isCompleted && process?.isAlive == true) delay(10)
                    if (!reportedPid.isCompleted) drains.forEach { it.join(500) } // it exited: read all it said
                }
                if (!reportedPid.isCompleted) {
                    if (process?.isAlive != true) throw exitedException(log)
                    throw VideoException("$kind capture did not report its process on $serial: ${logTail(log)}")
                }
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
                var connected: Socket? = null
                while (connected == null && System.nanoTime() < deadline) {
                    currentCoroutineContext().ensureActive()
                    alive()
                    if (process?.isAlive != true) throw exitedException(log)
                    val candidate = Socket()
                    synchronized(socketLock) {
                        alive()
                        socket = candidate
                    }
                    try {
                        candidate.connect(InetSocketAddress("127.0.0.1", port!!), 500)
                        candidate.soTimeout = 500
                        if (candidate.getInputStream().read() == 0) connected = candidate
                    } catch (_: java.io.IOException) {
                        // adb forward may be ready before the device listener
                    }
                    if (connected == null) {
                        candidate.close()
                        delay(50)
                    }
                }
                val transport = connected ?: throw VideoException("$kind capture startup timed out on $serial: ${logTail(log)}")
                transport.soTimeout = 10_000
                val input = DataInputStream(transport.getInputStream())
                input.readFully(ByteArray(64)) // device-name metadata, not an app identity
                // interrupt() closes the socket, which ends even an untimed read on cancellation
                read(input) { transport.soTimeout = 0 }
                throw VideoException("$kind stream of $serial ended")
            } catch (error: Throwable) {
                primaryFailure = error
                throw error
            } finally {
                closeSocket() // not interrupt(): a version relaunch follows this cleanup
                val cleanup = Cleanup(process, drains, port, pid, reportedPid)
                try {
                    withContext(NonCancellable) { cleanup.run() }
                } catch (error: Throwable) {
                    throw VideoCleanupException(
                        "$kind capture of $serial could not be cleaned up ($scid): ${error.message}",
                        error,
                        retry = { withContext(NonCancellable + Dispatchers.IO) { cleanup.run() } },
                    ).also { failure -> primaryFailure?.let(failure::addSuppressed) }
                }
            }
        }

    /** Removes exactly what one launch left; [run] again after a failure repeats only what is not done. */
    private inner class Cleanup(
        private val process: Process?,
        private val drains: List<Thread>,
        private var port: Int?,
        private val pid: AtomicInteger,
        private val reportedPid: CompletableDeferred<Int>,
    ) {
        private var stopped = process == null

        suspend fun run() {
            try {
                // The host adb child alone is not proof its remote process exited.
                if (!stopped) {
                    val remotePid = pid.get().takeIf { it > 0 } ?: withTimeoutOrNull(1000) { reportedPid.await() }
                    // Without its JAR, a server the device has yet to start ends by itself.
                    if (remotePid == null) adb.video.deleteServer(serial, scid)
                    adb.video.stopServer(serial, scid, remotePid)
                    stopped = true
                }
            } finally {
                process?.let(::reap)
                try {
                    port?.let { adb.removeForward(serial, it) }
                    port = null
                } finally {
                    adb.video.deleteServer(serial, scid)
                }
            }
        }

        private fun reap(child: Process) {
            child.destroy()
            if (!child.waitFor(2, TimeUnit.SECONDS)) {
                child.destroyForcibly()
                if (!child.waitFor(2, TimeUnit.SECONDS)) throw VideoException("$kind ADB child could not be reaped on $serial")
            }
            child.inputStream.close()
            child.errorStream.close()
            drains.forEach { it.join(1000) }
        }
    }

    /** Why the server exited: a version mismatch is named, anything else carries the log tail. */
    private fun exitedException(log: StringBuilder): VideoException {
        val tail = logTail(log)
        val found = Regex("server version \\(([^)]+)\\) does not match").find(tail)?.groupValues?.get(1)
        return if (found != null) VersionMismatchException(found) else VideoException("$kind capture exited on $serial: $tail")
    }

    private fun logTail(log: StringBuilder): String = synchronized(log) { log.toString().takeLast(1024).replace('\n', ' ') }

    private companion object {
        /** The version each server file (path, size, mtime) answered with, so later launches start right. */
        val learnedVersions = ConcurrentHashMap<String, String>()
    }
}
