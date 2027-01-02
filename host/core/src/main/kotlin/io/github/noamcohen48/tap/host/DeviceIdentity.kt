package io.github.noamcohen48.tap.host

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable

/**
 * Which device a session ran on. A serial such as `127.0.0.1:5555` or `emulator-5554` is an address,
 * and another device can appear at it. Unreadable values are null and prove nothing.
 */
@Serializable
data class DeviceIdentity(
    val bootId: String,
    /** When Android's init started (`ro.boottime.init`). Containers on one kernel share [bootId], not this. */
    val initStartedAt: String? = null,
    /** `ro.serialno`. All emulators of one release report the same, and containers none. */
    val hardwareSerial: String? = null,
    /** `android_id` of the device owner (user 0): made on first boot, kept by a reboot, new after a factory reset. */
    val androidId: String? = null,
) {
    /**
     * Whether this is provably not the device [earlier] describes, so nothing done there can be on it.
     * A reboot alone is never proof, and a phone's equal hardware serial outweighs a changed `android_id`.
     */
    fun isAnotherDeviceThan(earlier: DeviceIdentity): Boolean {
        val startedAgain = bootId != earlier.bootId || differ(initStartedAt, earlier.initStartedAt)
        if (!startedAgain) return false
        if (differ(hardwareSerial, earlier.hardwareSerial)) return true
        if (hardwareSerial != null && hardwareSerial == earlier.hardwareSerial && !hardwareSerial.startsWith("EMULATOR")) return false
        return differ(androidId, earlier.androidId)
    }

    // The journal is the only place these belong in.
    override fun toString(): String = "DeviceIdentity(boot=$bootId)"

    private fun differ(
        one: String?,
        other: String?,
    ): Boolean = one != null && other != null && one != other
}

internal const val DEVICE_IDENTITY_COMMAND =
    "echo boot=\$(cat /proc/sys/kernel/random/boot_id); echo init=\$(getprop ro.boottime.init); " +
        "echo serial=\$(getprop ro.serialno); echo android=\$(settings --user 0 get secure android_id)"

/** Null when the boot identity is missing from [output]. */
internal fun parseDeviceIdentity(output: String): DeviceIdentity? {
    val values =
        output
            .lineSequence()
            .map(String::trim)
            .filter { '=' in it }
            .associate { it.substringBefore('=') to it.substringAfter('=').trim() }
    return DeviceIdentity(
        bootId = values["boot"]?.takeIf(BOOT_ID::matches) ?: return null,
        initStartedAt = values["init"]?.takeIf { it.toLongOrNull() != null },
        hardwareSerial = values["serial"]?.takeUnless { it.isEmpty() || it.equals("unknown", ignoreCase = true) },
        androidId = values["android"]?.takeIf(ANDROID_ID::matches),
    )
}

private val BOOT_ID = Regex("[0-9a-f-]{36}")
private val ANDROID_ID = Regex("[0-9a-f]{1,16}")

/** The identity of the device at [serial] now, or null when it does not answer: that proves nothing. */
internal suspend fun readDeviceIdentity(
    adb: Adb,
    serial: String,
): DeviceIdentity? =
    try {
        adb.deviceIdentity(serial)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (uncertain: AdbReapUncertainException) {
        throw uncertain
    } catch (_: Exception) {
        null
    }

/**
 * Whether the device at this record's serial is provably not the one the record was written for, so that
 * nothing the session left can be on it. False while a process of this host may still act on the serial:
 * that could reach the new device.
 */
suspend fun SessionJournal.isOfAnotherDevice(adb: Adb): Boolean {
    val recorded = deviceIdentity ?: return false
    if (hostProcessUncertain) return false
    return readDeviceIdentity(adb, serial)?.isAnotherDeviceThan(recorded) == true
}

/** The saved state that outlives the device: controls of an emulator process, which may run the new one too. */
internal fun stateBeyondDevice(record: SessionJournal): List<SavedState> = inheritedState(record).filter(SavedState::isEmulator)

/** An `am instrument` child of this host, or its output drain, outlived its cleanup. */
internal class HostProcessSurvivedException(
    serial: String,
    message: String,
) : DeviceQuarantinedException(serial, message)

/** Whether [error] leaves a process of this host that may still act on the device's serial. */
internal fun leavesHostProcess(error: Throwable): Boolean =
    failureChain(error).any { it is AdbReapUncertainException || it is HostProcessSurvivedException }

/** This failure with [next] kept as suppressed, or [next] when it is the first. */
internal fun Throwable?.and(next: Throwable): Throwable = this?.also { if (it !== next) it.addSuppressed(next) } ?: next
