package io.github.noamcohen48.tap.host

/**
 * A debuggable app's private data, reached as the app through `run-as`.
 */
open class AdbPrivateData(
    adb: Adb,
) : AdbCommands(adb) {
    /** Current Android user for run-as; never silently substitute user zero on a failed read. */
    open suspend fun currentUser(serial: String): Int =
        exec(serial, "shell", "am", "get-current-user").trim().toIntOrNull()?.takeIf { it >= 0 }
            ?: throw AppDataException("Android did not report a usable current user", serial = serial)

    /** Processes under this app UID, including secondary/native and shared-UID processes. */
    open suspend fun processes(
        serial: String,
        uid: Int,
    ): List<Int> {
        val lines = exec(serial, "shell", "ps", "-A", "-n", "-o", "UID,PID").trim().lines()
        if (lines.firstOrNull()?.trim()?.split(Regex("\\s+")) != listOf("UID", "PID")) {
            throw AppDataException("Android cannot verify stopped app UID", "UNSUPPORTED_PROCESS_SCAN", serial)
        }
        return lines.drop(1).filter { it.isNotBlank() }.mapNotNull { line ->
            val fields = line.trim().split(Regex("\\s+"))
            val owner = fields.getOrNull(0)?.toIntOrNull()
            val pid = fields.getOrNull(1)?.toIntOrNull()
            if (fields.size != 2 || owner == null || pid == null || pid <= 0) {
                throw AppDataException("Android returned an unreadable process table", "UNSUPPORTED_PROCESS_SCAN", serial)
            }
            pid.takeIf { owner == uid }
        }
    }

    /**
     * Runs a host-owned private-data script as this app, not as shell/root. Binary bytes go
     * through shell-only staging files, never through the text output collector or argv.
     * Scripts and redirects are framework-controlled; a caller's own command goes through [AdbShell].
     */
    open suspend fun runAs(
        serial: String,
        packageName: String,
        userId: Int,
        script: String,
        arguments: List<String> = emptyList(),
        inputFile: String? = null,
        outputFile: String? = null,
    ): Adb.Result {
        require(userId >= 0)
        inputFile?.let(::checkTransfer)
        outputFile?.let(::checkTransfer)
        val command = listOf("run-as", packageName, "--user", userId.toString(), "sh", "-c", script, "tap-private-data") + arguments
        val shell =
            buildString {
                append("umask 077; set -C; exec ")
                append(command.joinToString(" ", transform = ::shellQuote))
                inputFile?.let { append(" < ").append(shellQuote(it)) }
                outputFile?.let { append(" > ").append(shellQuote(it)) }
            }
        return execResult(serial, "shell", "sh", "-c", shellQuote(shell))
    }

    /** Exclusively creates a mode-0600 shell staging file before adb push opens it. */
    open suspend fun createTransfer(
        serial: String,
        path: String,
    ) {
        checkTransfer(path)
        exec(serial, "shell", "sh", "-c", shellQuote("umask 077; set -C; : > ${shellQuote(path)}"))
    }

    /** Deletes only a framework-named private-data staging file. */
    open suspend fun removeTransfer(
        serial: String,
        path: String,
    ) {
        checkTransfer(path)
        exec(serial, "shell", "rm", "-f", shellQuote(path))
    }

    private fun checkTransfer(path: String) {
        require(Regex("/data/local/tmp/tap-private-[0-9a-f-]{36}\\.bin").matches(path)) { "Invalid private-data staging path" }
    }
}
