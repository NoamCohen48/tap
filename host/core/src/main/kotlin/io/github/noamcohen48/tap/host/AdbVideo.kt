package io.github.noamcohen48.tap.host

import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * The scrcpy server of one passive capture: staging, starting and stopping it, and its socket.
 */
open class AdbVideo(
    adb: Adb,
) : AdbCommands(adb) {
    /** Stage only this producer's server artifact; never the shared scrcpy-server.jar pathname. */
    open suspend fun pushServer(
        serial: String,
        server: Path,
        scid: String,
    ) {
        exec(serial, "push", server.toAbsolutePath().toString(), videoServerPath(scid))
    }

    open suspend fun deleteServer(
        serial: String,
        scid: String,
    ) {
        exec(serial, "shell", "rm", "-f", videoServerPath(scid))
    }

    /** Allocate a private serial-specific forward without ever replacing an existing one. */
    open suspend fun forwardSocket(
        serial: String,
        scid: String,
    ): Int {
        videoServerArguments(scid)
        val output = exec(serial, "forward", "--no-rebind", "tcp:0", "localabstract:scrcpy_$scid")
        return output.toIntOrNull()?.takeIf { it in 1..65535 }
            ?: throw VideoException("ADB did not allocate a video port on $serial: $output")
    }

    /** Long-lived, one-stream (video or audio) shell child; its caller must drain and reap it before removing its forward. */
    open suspend fun startServer(
        serial: String,
        scid: String,
        version: String = SCRCPY_SERVER_VERSION,
        capture: ScrcpyCapture = VideoSettings(),
    ): Process =
        withContext(NonCancellable + Dispatchers.IO) {
            val arguments = videoServerArguments(scid, version, capture)
            val command =
                "printf 'TAP_VIDEO_PID=%s\\n' \$\$; exec env CLASSPATH=${videoServerPath(scid)} " +
                    arguments.joinToString(" ") { shellQuote(it) }
            processStarter.start(listOf(executable, "-s", serial, "shell", command))
        }

    /**
     * Ends the server [startServer] started for [scid] and proves it gone: SIGTERM, then
     * SIGKILL for one that ignores it. [pid] is what it reported; null (it never did) looks for it
     * by its private name. Only a process that carries that name is signalled, in any phase of its
     * start: the launching shell and `app_process` before its rename carry it as an argument.
     */
    open suspend fun stopServer(
        serial: String,
        scid: String,
        pid: Int?,
    ) {
        videoServerArguments(scid)
        require(pid == null || pid > 0)
        // The name is split where this script mentions it, so that it never matches itself.
        val found = pid?.toString() ?: "\$(pgrep -f 'tapv[-]$scid')"
        val command =
            "ours() { case \"\$(cat /proc/\$1/cmdline 2>/dev/null)\" in *tapv-\"\"$scid*) return 0;; esac; return 1; }; " +
                "left() { for p in \$pids; do ours \$p && return 0; done; return 1; }; " +
                "pids=\"$found\"; " +
                "for signal in TERM KILL; do " +
                "for p in \$pids; do ours \$p && kill -\$signal \$p; done; " +
                "for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15; do left || exit 0; sleep 0.1; done; " +
                "done; exit 42"
        val result = execResult(serial, "shell", command)
        if (result.exitCode != 0) {
            throw VideoException("scrcpy server ${pid ?: scid} could not be stopped on $serial (exit ${result.exitCode}: ${result.output.trim()})")
        }
    }
}
