package io.github.noamcohen48.tap.host

import kotlinx.coroutines.awaitCancellation

/**
 * A fake device: canned results keyed by the command line after `-s <serial>`. Every call is
 * recorded in [calls]. Commands in [hangOn] suspend until cancelled, which lets teardown tests
 * prove bounded cleanup without touching a real device.
 */
class FakeAdb(
    private val replies: Map<String, Adb.Result> = emptyMap(),
    executable: String = "fake-adb",
) : Adb(executable) {
    private val recorded = mutableListOf<String>()

    /** Every recorded call; tests poll it from other threads, so it is a snapshot copy. */
    val calls: List<String> get() = synchronized(recorded) { recorded.toList() }
    val hangOn = mutableSetOf<String>()

    /** Stateful override consulted before [replies]; lets a test change answers over time. */
    var responder: ((serial: String, command: String) -> Adb.Result?)? = null

    /** Answers a Wi-Fi shell join: true when Android accepted the command, false when it refused shell access. */
    var wifiJoin: ((serial: String, ssid: String, security: String, password: String?) -> Boolean)? = null

    override val wifi =
        object : AdbWifi(this) {
            internal override suspend fun requestConnection(
                serial: String,
                ssid: String,
                security: String,
                password: String?,
            ): Boolean {
                synchronized(recorded) { recorded += "$serial: wifi connect-network $ssid $security" }
                return wifiJoin?.invoke(serial, ssid, security, password) ?: error("unexpected Wi-Fi join on $serial")
            }
        }

    internal override suspend fun systemShell(
        serial: String,
        arguments: List<String>,
        mutation: Boolean,
    ): Result = execResult(serial, "shell", *arguments.map(::shellQuote).toTypedArray(), timeoutMs = 30_000)

    override val state =
        object : DeviceStateCommands(this) {
            internal override suspend fun readRotationSettings(
                serial: String,
                keys: List<String>,
            ): Map<String, String?> = keys.associateWith { read(serial, it) }
        }

    internal override suspend fun runtimeObservation(
        serial: String,
        pid: Int,
        rotationKeys: List<String>,
    ) = RuntimeObservation(rotationKeys.map { SavedState(it, state.read(serial, it)) }, processStat(serial, pid))

    internal override suspend fun processObservation(
        serial: String,
        packageName: String,
        expectedPid: Int,
    ) = AttachmentProcessObservation(processIds(serial, packageName), processStat(serial, expectedPid))

    override suspend fun execResult(
        serial: String,
        vararg arguments: String,
        timeoutMs: Long,
    ): Result {
        val command = arguments.joinToString(" ")
        synchronized(recorded) { recorded += "$serial: $command" }
        if (command in hangOn) awaitCancellation()
        responder?.invoke(serial, command)?.let { return it }
        // Every driver force-stop first looks for a bound notification listener: none, by default.
        if (command == "shell dumpsys notification" && command !in replies) return ok("")
        // Unknown power state keeps the traditional wake path unless a test supplies evidence.
        if (command == "shell dumpsys -t 1 power" && command !in replies) return ok("")
        return replies[command] ?: error("unexpected adb -s $serial $command")
    }
}

fun ok(output: String) = Adb.Result(0, output)
