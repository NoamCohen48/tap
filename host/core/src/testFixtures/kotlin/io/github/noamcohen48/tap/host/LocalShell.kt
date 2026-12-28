package io.github.noamcohen48.tap.host

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/**
 * An `adb` executable in [directory] whose device is this machine: `adb -s SERIAL shell LINE` runs
 * LINE with `sh`, as `adbd` does. So the real command lines, processes and signals are tested.
 * Every line it is given is kept in [lines].
 */
class LocalShell(
    directory: Path,
) {
    private val log = directory.resolve("adb-lines")
    val executable: String =
        directory
            .resolve("adb")
            .also {
                // Use the Linux executable for Android's kill arguments. Dash's builtin rejects --.
                Files.writeString(
                    it,
                    """
                    #!/bin/sh
                    shift 3
                    printf '%s\n' "${'$'}*" >> '$log'
                    if [ "${'$'}1" = kill ]; then exec env "${'$'}@"; fi
                    exec sh -c "${'$'}*"
                    """.trimIndent() + "\n",
                )
                check(it.toFile().setExecutable(true))
            }.toString()

    val lines: List<String> get() = if (Files.exists(log)) Files.readAllLines(log) else emptyList()

    /** Lines that started a command, not the ones that killed one. */
    val started: List<String> get() = lines.filter { "setsid" in it }

    companion object {
        /** macOS has no `setsid`, which every Android has. */
        val available: Boolean =
            runCatching { ProcessBuilder("setsid", "true").start().run { waitFor(5, TimeUnit.SECONDS) && exitValue() == 0 } }.getOrDefault(false)

        fun host(
            adb: Adb,
            serial: String,
        ) = object : ShellHost {
            override val adb = adb
            override val serial = serial

            override suspend fun <T> guard(block: suspend () -> T): T = block()

            override fun noteReapUncertain(error: AdbReapUncertainException) = Unit
        }
    }
}
