package io.github.noamcohen48.tap.host

/**
 * The driver's microphone helper: a shell process of its own, named after its token.
 */
open class AdbMicrophone(
    adb: Adb,
) : AdbCommands(adb) {
    internal fun startInjector(
        serial: String,
        apk: String,
        preset: MicrophonePreset,
        token: String,
    ): Process {
        val name = processName(token)
        val entry = "io.github.noamcohen48.tap.driver.MicrophoneInjectionMain"
        val command = "exec env CLASSPATH=${shellQuote(apk)} app_process /system/bin --nice-name=$name $entry ${preset.argument} $token"
        return processStarter.start(listOf(executable, "-s", serial, "shell", "-T", command))
    }

    /** Kill only this journaled helper, then prove the token is no longer running. */
    internal suspend fun stopInjector(
        serial: String,
        token: String,
    ) {
        val name = processName(token)
        val command =
            "pids=\$(pidof $name); result=\$?; " +
                "case \$result in 0) ;; 1) exit 0;; *) exit 42;; esac; " +
                "for pid in \$pids; do " +
                "if [ \"\$(tr '\\000' '\\n' </proc/\$pid/cmdline 2>/dev/null | head -n 1)\" = '$name' ]; then kill -KILL \$pid; fi; done; " +
                "for i in 1 2 3 4 5 6 7 8 9 10; do pidof $name >/dev/null; " +
                "case \$? in 1) exit 0;; 0) sleep 0.1;; *) exit 42;; esac; done; exit 42"
        val result = execResult(serial, "shell", command)
        if (result.exitCode != 0) throw MicrophoneInjectionException("Could not confirm that the microphone helper stopped on $serial")
    }

    private fun processName(token: String): String {
        require(MICROPHONE_TOKEN.matches(token))
        return "tap-mic-$token"
    }
}
