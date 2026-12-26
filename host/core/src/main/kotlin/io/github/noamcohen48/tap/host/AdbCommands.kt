package io.github.noamcohen48.tap.host

/**
 * One family of an [Adb]'s device commands. Each goes through the [Adb]'s own command path, so a
 * test that substitutes that path substitutes it for every family.
 *
 * `adb shell` joins its arguments into one command line that the device `sh` re-parses, so every
 * caller-supplied value (package, component, permission) goes through [shellQuote].
 */
abstract class AdbCommands(
    protected val adb: Adb,
) {
    protected val executable: String get() = adb.executable

    internal val processStarter: ProcessStarter get() = adb.processStarter

    /** Runs the command and returns its output; a non-zero exit is an [AdbCommandException]. */
    protected suspend fun exec(
        serial: String,
        vararg arguments: String,
        timeoutMs: Long = 30_000,
    ): String = adb.familyOutput(serial, arguments, timeoutMs)

    protected suspend fun execResult(
        serial: String,
        vararg arguments: String,
        timeoutMs: Long = 30_000,
    ): Adb.Result = adb.familyResult(serial, arguments, timeoutMs)
}
