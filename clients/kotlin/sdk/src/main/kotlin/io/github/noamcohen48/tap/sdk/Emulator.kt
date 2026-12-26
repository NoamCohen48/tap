package io.github.noamcohen48.tap.sdk

/** The ID and anticipated serial of a process started on the daemon host. */
data class EmulatorLaunch(val id: String, val serial: String)

/** QEMU Ethernet/cellular shaping. Zero rates mean unlimited. */
data class EmulatorNetwork(
    val uploadBps: Long,
    val downloadBps: Long,
    val minLatencyMs: Int,
    val maxLatencyMs: Int,
)

enum class EmulatorPosterSlot {
    WALL,
    TABLE,
}

enum class EmulatorAction {
    FOLD,
    UNFOLD,
    SENSOR_GET,
    SENSOR_SET,
    BATTERY_GET,
    BATTERY_CAPACITY,
    BATTERY_AC,
    FINGER_TOUCH,
    FINGER_REMOVE,
    CALL_INCOMING,
    CALL_ACCEPT,
    CALL_CANCEL,
    CALL_LIST,
    SMS_INCOMING,
    POSTURE,
    SENSOR_LIST,
    CALL_HOLD,
    CALL_BUSY,
}

internal fun io.github.noamcohen48.tap.api.v1.EmulatorNetwork.toNetwork(): EmulatorNetwork =
    EmulatorNetwork(uploadBps, downloadBps, minLatencyMs, maxLatencyMs)

internal fun EmulatorPosterSlot.toProto(): io.github.noamcohen48.tap.api.v1.EmulatorPosterSlot =
    io.github.noamcohen48.tap.api.v1.EmulatorPosterSlot.valueOf("EMULATOR_POSTER_SLOT_$name")
