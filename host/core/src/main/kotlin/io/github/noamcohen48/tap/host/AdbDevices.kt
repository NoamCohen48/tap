package io.github.noamcohen48.tap.host

/** One row of `adb devices`: [rawState] is the tool's own word (`device`, `offline`,
 * `unauthorized`, `recovery`, `no permissions (...)`, ...), [state] its classification. */
data class AdbDevice(
    val serial: String,
    val state: AdbDeviceState,
    val rawState: String,
)

enum class AdbDeviceState {
    /** `device`: connected, authorized and usable. */
    ONLINE,

    /** `offline`: known to adb but not responding (booting, cable, adbd restart). */
    OFFLINE,

    /** `unauthorized`: the device has not accepted this host's USB debugging key. */
    UNAUTHORIZED,

    /** Anything else (`recovery`, `sideload`, `bootloader`, `authorizing`, `no permissions`, ...). */
    OTHER,
}

/** Parses `adb devices` output. Status lines from a starting adb server (`* daemon ...`) and the
 * header are skipped; the state is everything after the serial, since some (`no permissions
 * (...)`) contain spaces. */
internal fun parseAdbDevices(text: String): List<AdbDevice> =
    text
        .lineSequence()
        .map(String::trim)
        .filter { it.isNotEmpty() && !it.startsWith("*") && !it.startsWith("List of devices") }
        .mapNotNull { line ->
            val fields = line.split(Regex("\\s+"), limit = 2)
            if (fields.size < 2) return@mapNotNull null
            val raw = fields[1].trim()
            val state =
                when (raw) {
                    "device" -> AdbDeviceState.ONLINE
                    "offline" -> AdbDeviceState.OFFLINE
                    "unauthorized" -> AdbDeviceState.UNAUTHORIZED
                    else -> AdbDeviceState.OTHER
                }
            AdbDevice(fields[0], state, raw)
        }.toList()

/** What a device is ([Adb.deviceProperties]). */
data class DeviceProperties(
    val apiLevel: Int,
    val manufacturer: String,
    val model: String,
    val emulator: Boolean,
)

/** [DeviceProperties] from a `getprop` dump (`[key]: [value]` lines). */
internal fun parseDeviceProperties(
    serial: String,
    output: String,
): DeviceProperties {
    val properties =
        output
            .lineSequence()
            .mapNotNull { GETPROP_LINE.matchEntire(it.trim())?.destructured }
            .associate { (key, value) -> key to value }
    val api =
        properties["ro.build.version.sdk"]?.toIntOrNull()
            ?: throw AdbCommandException(serial, listOf("shell", "getprop"), null, output.take(200), "Unreadable API level on $serial")
    return DeviceProperties(
        apiLevel = api,
        manufacturer = properties["ro.product.manufacturer"].orEmpty(),
        model = properties["ro.product.model"].orEmpty(),
        emulator = properties["ro.kernel.qemu"] == "1" || properties["ro.boot.qemu"] == "1",
    )
}

private val GETPROP_LINE = Regex("""^\[([^\]]+)]: \[(.*)]$""")
