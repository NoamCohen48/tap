package io.github.noamcohen48.tap.host

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

private val emulatorSerial = Regex("emulator-(\\d{4,5})")
internal val emulatorName = Regex("[A-Za-z0-9_.-]{1,128}")
internal val emulatorSensor = Regex("[a-z][a-z0-9-]{0,63}")

internal fun localEmulatorSerial(serial: String): Boolean =
    emulatorSerial.matchEntire(serial)?.groupValues?.get(1)?.toIntOrNull()?.let { it in 5554..5682 && it % 2 == 0 } == true

internal class EmulatorProcess(val serial: String, val identity: String) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<EmulatorProcess>

    fun verifyLive() {
        if (hostEmulatorInstance(identity.substringBefore(':').toLong()) != identity) {
            throw EmulatorUnavailableException("The emulator process on $serial changed before dispatch")
        }
    }
}

internal fun hostEmulatorInstance(pid: Long): String? {
    val process = ProcessHandle.of(pid).orElse(null) ?: return null
    val started = process.info().startInstant().orElse(null) ?: return null
    return if (process.isAlive) "$pid:$started" else null
}

class EmulatorUnavailableException(message: String) : TapHostException(message)

class EmulatorEffectUnknownException(
    val serial: String,
    cause: Throwable,
) : TapHostException("Emulator command on $serial was dispatched but its result is unknown", cause)

internal fun emulatorReply(serial: String, result: Adb.Result): String {
    val lines = result.output.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
    val refusal = lines.firstOrNull { it == "KO" || it.startsWith("KO:") }
    if (refusal != null) throw DeviceSettingException(serial, refusal)
    if (result.exitCode != 0 || lines.lastOrNull() != "OK") {
        throw EmulatorUnavailableException("No complete emulator console reply for $serial")
    }
    return lines.dropLast(1).joinToString("\n")
}

data class EmulatorNetworkState(
    val uploadBps: Long,
    val downloadBps: Long,
    val minLatencyMs: Int,
    val maxLatencyMs: Int,
) {
    internal val speed: String get() = "$uploadBps:$downloadBps"
    internal val latency: String get() = "$minLatencyMs:$maxLatencyMs"

    companion object {
        internal fun parse(serial: String, text: String): EmulatorNetworkState {
            fun field(name: String, unit: String): Long =
                Regex("(?m)^$name:\\s+(\\d+) $unit(?: |$)").find(text)?.groupValues?.get(1)?.toLongOrNull()
                    ?: throw EmulatorUnavailableException("Unreadable emulator network status on $serial")

            val minLatency = field("minimum latency", "ms")
            val maxLatency = field("maximum latency", "ms")
            if (minLatency > maxLatency || maxLatency > Int.MAX_VALUE) {
                throw EmulatorUnavailableException("Unreadable emulator network latency on $serial")
            }
            return EmulatorNetworkState(
                field("upload speed", "bits/s"),
                field("download speed", "bits/s"),
                minLatency.toInt(),
                maxLatency.toInt(),
            )
        }
    }
}

// A named preset is required when a legacy modem couples the cap to its reported radio type.
internal fun emulatorSpeedRestorePreset(baseline: String): String? =
    when (baseline) {
        "0:0|LTE", "0:0|HSPA" -> "full"
        "14400:14400|GPRS" -> "gsm"
        "14400:43200|GPRS", "14400:57600|GPRS" -> "hscsd"
        "28800:57600|GPRS", "40000:80000|GPRS" -> "gprs"
        "118400:236800|EDGE", "473600:473600|EDGE" -> "edge"
        "128000:1920000|UMTS", "384000:384000|UMTS" -> "umts"
        "348000:14400000|UMTS", "5760000:13980000|UMTS" -> "hsdpa"
        "58000000:173000000|LTE" -> "lte"
        else -> null
    }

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

private val phone = Regex("\\+?[0-9]{1,20}")

internal fun guestHasEmulatorCall(registry: String, number: String): Boolean {
    var active = false
    for (line in registry.lineSequence().map(String::trim)) {
        when {
            line.startsWith("Phone Id=") -> active = false
            line.startsWith("mCallState=") -> active = line == "mCallState=1" || line == "mCallState=2"
            active && line == "mCallIncomingNumber=$number" -> return true
        }
    }
    return false
}

internal fun emulatorPosterDirectory(id: UUID): Path =
    Path.of(System.getProperty("java.io.tmpdir"), "tap-emulator-poster-$id").toAbsolutePath()

/** Host-side commands for the emulator whose serial is locked by this attachment. */
class EmulatorControls internal constructor(private val session: DeviceSession) {
    private val adb get() = session.adb
    private val serial get() = session.serial
    private val operations = Mutex()
    private val posters = mutableMapOf<EmulatorPosterSlot, UUID>()

    private suspend fun <T> operation(block: suspend () -> T): T =
        operations.withLock {
            session.guardAdb {
                val instance = session.verifyEmulatorIdentity()
                withContext(EmulatorProcess(serial, instance)) { block() }
            }
        }

    suspend fun network(): EmulatorNetworkState = operation { adb.emulator.network(serial) }

    suspend fun setSpeed(uploadBps: Long, downloadBps: Long): EmulatorNetworkState {
        require((uploadBps == 0L && downloadBps == 0L) || (uploadBps in 1..Int.MAX_VALUE && downloadBps in 1..Int.MAX_VALUE)) {
            "rates must both be positive (at most ${Int.MAX_VALUE} bits/s), or both zero"
        }
        return operation {
            val key = StateKey.Emulator("speed").id
            val baseline = checkNotNull(adb.state.read(serial, key))
            val radio = baseline.substringAfter('|')
            if (!session.hasCaptured(key) && radio.isNotEmpty() && emulatorSpeedRestorePreset(baseline) == null) {
                throw EmulatorUnavailableException("The emulator cannot independently restore the current speed and radio type")
            }
            session.change(mapOf(key to "$uploadBps:$downloadBps|$radio"))
            adb.emulator.network(serial)
        }
    }

    suspend fun setLatency(minMs: Int, maxMs: Int): EmulatorNetworkState {
        require(minMs >= 0 && maxMs in minMs..60_000) { "latency must satisfy 0 <= min_ms <= max_ms <= 60000" }
        return operation {
            session.change(mapOf(StateKey.Emulator("latency").id to "$minMs:$maxMs"))
            adb.emulator.network(serial)
        }
    }

    suspend fun setCameraImage(slot: EmulatorPosterSlot, png: ByteArray, defaultBaseline: Boolean) {
        require(defaultBaseline) { "camera injection requires a caller-owned AVD with the slot at its default poster" }
        withContext(Dispatchers.IO) { validateEmulatorPng(png) }
        operation {
            val hardware = adb.emulator.hardware(serial)
            if (!withContext(Dispatchers.IO) { runningCameraHasVirtualScene(hardware) }) {
                throw EmulatorUnavailableException("Configure an app-facing camera on $serial as virtualscene")
            }
            val id = posters.getOrPut(slot) { UUID.randomUUID() }
            val directory = emulatorPosterDirectory(id)
            session.captureBeforeChange(listOf(StateKey.Emulator("poster/${slot.name.lowercase()}/$id").id))
            val target =
                withContext(Dispatchers.IO) {
                    if (!Files.exists(directory)) {
                        if ("posix" in directory.fileSystem.supportedFileAttributeViews()) {
                            Files.createDirectory(directory, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
                        } else {
                            Files.createDirectory(directory)
                        }
                    }
                    Files.createTempFile(directory, "fixture-", ".png").also { Files.write(it, png) }
                }
            adb.emulator.command(serial, true, "virtualscene-image", slot.name.lowercase(), target.toString())
            withContext(Dispatchers.IO) {
                Files.newDirectoryStream(directory).use { files ->
                    files.filter { it != target }.forEach { Files.deleteIfExists(it) }
                }
            }
        }
    }

    suspend fun clearCameraImage(slot: EmulatorPosterSlot) {
        operation {
            val id = posters[slot] ?: throw EmulatorUnavailableException("This attachment has no fixture in that poster slot")
            adb.state.write(serial, StateKey.Emulator("poster/${slot.name.lowercase()}/$id").id, null)
        }
    }

    suspend fun action(
        kind: EmulatorAction,
        sensor: String = "",
        axes: List<Double> = emptyList(),
        capacityPercent: Int? = null,
        acConnected: Boolean? = null,
        fingerprintId: Int = 0,
        phoneNumber: String = "",
        message: String = "",
        postureId: Int = 0,
    ): String =
        operation {
            suspend fun send(vararg args: String) = adb.emulator.command(serial, true, *args)
            suspend fun read(vararg args: String) = adb.emulator.command(serial, false, *args)
            when (kind) {
                EmulatorAction.FOLD -> send("fold")
                EmulatorAction.UNFOLD -> send("unfold")
                EmulatorAction.POSTURE -> {
                    require(postureId in 1..5) { "posture_id must be in 1..5" }
                    send("posture", postureId.toString())
                }
                EmulatorAction.SENSOR_LIST -> read("sensor", "status")
                EmulatorAction.SENSOR_GET -> {
                    require(emulatorSensor.matches(sensor)) { "invalid emulator sensor name" }
                    read("sensor", "get", sensor)
                }

                EmulatorAction.SENSOR_SET -> {
                    require(emulatorSensor.matches(sensor)) { "invalid emulator sensor name" }
                    require(axes.size in 1..3 && axes.all { it.isFinite() && it.toFloat().isFinite() }) { "specify one to three finite sensor values" }
                    val key = StateKey.Emulator("sensor/$sensor").id
                    session.captureBeforeChange(listOf(key))
                    adb.state.write(serial, key, axes.joinToString(":"))
                    adb.state.read(serial, key).orEmpty()
                }

                EmulatorAction.BATTERY_GET -> read("power", "display")
                EmulatorAction.BATTERY_CAPACITY -> {
                    require(capacityPercent != null && capacityPercent in 0..100) { "capacity_percent must be in 0..100" }
                    session.batteryControls.withLock {
                        if (session.hasCaptured(StateKey.AndroidBattery.id)) {
                            throw EmulatorUnavailableException("Android battery simulation already owns battery state on this attachment")
                        }
                        session.change(mapOf(StateKey.Emulator("capacity").id to capacityPercent.toString()))
                        read("power", "display")
                    }
                }

                EmulatorAction.BATTERY_AC -> {
                    require(acConnected != null) { "ac_connected is required" }
                    session.batteryControls.withLock {
                        if (session.hasCaptured(StateKey.AndroidBattery.id)) {
                            throw EmulatorUnavailableException("Android battery simulation already owns battery state on this attachment")
                        }
                        session.change(mapOf(StateKey.Emulator("ac").id to if (acConnected) "on" else "off"))
                        read("power", "display")
                    }
                }

                EmulatorAction.FINGER_TOUCH -> {
                    require(fingerprintId in 1..10) { "fingerprint_id must be in 1..10" }
                    session.requireApi(23, "Emulator fingerprint")
                    session.captureBeforeChange(listOf(StateKey.Emulator("finger").id))
                    send("finger", "touch", fingerprintId.toString())
                }

                EmulatorAction.FINGER_REMOVE -> send("finger", "remove")
                EmulatorAction.CALL_LIST -> read("gsm", "list")
                EmulatorAction.CALL_INCOMING, EmulatorAction.CALL_ACCEPT, EmulatorAction.CALL_CANCEL,
                EmulatorAction.CALL_HOLD, EmulatorAction.CALL_BUSY, EmulatorAction.SMS_INCOMING -> {
                    require(phone.matches(phoneNumber)) { "phone_number must contain 1 to 20 digits, optionally prefixed with +" }
                    when (kind) {
                        EmulatorAction.CALL_INCOMING -> {
                            val key = StateKey.Emulator("call/$phoneNumber").id
                            if (adb.state.read(serial, key) != null) {
                                throw DeviceSettingException(serial, "A call already exists for this number")
                            }
                            session.captureBeforeChange(listOf(key))
                            val response = send("gsm", "call", phoneNumber)
                            val visible = withTimeoutOrNull(3_000) {
                                while (adb.state.read(serial, key) == null) delay(125)
                                true
                            }
                            if (visible != true) {
                                throw EmulatorEffectUnknownException(serial, IOException("The submitted call was not visible in the modem or Android"))
                            }
                            response
                        }
                        EmulatorAction.CALL_ACCEPT -> send("gsm", "accept", phoneNumber)
                        EmulatorAction.CALL_CANCEL -> send("gsm", "cancel", phoneNumber)
                        EmulatorAction.CALL_HOLD -> send("gsm", "hold", phoneNumber)
                        EmulatorAction.CALL_BUSY -> send("gsm", "busy", phoneNumber)
                        else -> {
                            require(message.length in 1..320 && message.none { it.isISOControl() || it == '\\' }) {
                                "SMS must contain 1 to 320 characters without control characters or backslashes"
                            }
                            send("sms", "send", phoneNumber, message)
                        }
                    }
                }
            }
        }
}
