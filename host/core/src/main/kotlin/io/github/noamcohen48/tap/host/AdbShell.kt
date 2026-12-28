package io.github.noamcohen48.tap.host

/**
 * A caller's own shell command. The only family that runs text Tap did not write; [DeviceShell]
 * is its one user. The daemon checks that the caller owns the device attachment.
 */
open class AdbShell(
    adb: Adb,
) : AdbCommands(adb) {
    /**
     * Starts [script] with the device's `sh`, stdout and stderr apart and unchanged. It leads a
     * process group of its own, whose id is the first line of stderr after [marker], so [killGroup]
     * reaches everything it started: `adbd` hangs up only on its own child when a client goes away.
     * The last thing on stderr is [marker], `exit:` and the exit code; adb's own exit status cannot
     * tell a command's 1 or 255 from a lost device. Stdin is empty, so a command that reads it ends.
     * Outside ADB admission, like logcat: it may run for minutes, and other calls go on.
     */
    open fun start(
        serial: String,
        script: String,
        marker: String,
    ): Process {
        val leader = "printf '$marker%s\\n' \"\$\$\" >&2; exec sh -c \"\$1\""
        val line = "setsid sh -c ${shellQuote(leader)} sh ${shellQuote(script)} </dev/null; printf '${marker}exit:%s' \"\$?\" >&2"
        return processStarter.startSeparated(listOf(executable, "-s", serial, "shell", line))
    }

    /** Kills the process group [group]; true when none of it is left. */
    open suspend fun killGroup(
        serial: String,
        group: Int,
    ): Boolean {
        require(group > 1) { "Bad process group $group" }
        val result = execResult(serial, "shell", "kill", "-KILL", "--", "-$group", timeoutMs = 5_000)
        return result.exitCode == 0 || "No such process" in result.output
    }
}
