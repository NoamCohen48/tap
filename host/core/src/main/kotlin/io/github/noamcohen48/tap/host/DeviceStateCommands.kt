package io.github.noamcohen48.tap.host

import kotlinx.coroutines.delay

/**
 * Device state by [StateKey]: reads a value, writes it, and puts a session's saved values back.
 * What only the driver app can change goes through [DriverAppState].
 */
open class DeviceStateCommands(
    adb: Adb,
) : AdbCommands(adb) {
    private val driverApp = DriverAppState(adb)

    /**
     * Captures the two system settings Android uses for default-display sensor rotation. A
     * setting the device has never written reads as `null` and is captured as absent.
     */
    open suspend fun rotation(serial: String): RotationState {
        suspend fun read(
            name: String,
            range: IntRange,
        ): Int? {
            val output = exec(serial, "shell", "settings", "get", "system", name).trim()
            if (output == "null") return null
            return output.toIntOrNull()?.takeIf { it in range }
                ?: throw AdbCommandException(
                    serial,
                    listOf("shell", "settings", "get", "system", name),
                    null,
                    output,
                    "Invalid $name value on $serial: $output",
                )
        }
        return RotationState(
            accelerometerRotation = read("accelerometer_rotation", 0..1),
            userRotation = read("user_rotation", 0..3),
        )
    }

    /**
     * Restores a captured rotation state and reads it back. The numeric rotation is written while
     * the sensor is locked, then the original lock; an absent setting is deleted again.
     */
    open suspend fun restoreRotation(
        serial: String,
        state: RotationState,
    ) {
        suspend fun write(
            name: String,
            value: Int?,
        ) {
            if (value == null) {
                exec(serial, "shell", "settings", "delete", "system", name)
            } else {
                exec(serial, "shell", "settings", "put", "system", name, value.toString())
            }
        }
        exec(serial, "shell", "settings", "put", "system", "accelerometer_rotation", "0")
        write("user_rotation", state.userRotation)
        write("accelerometer_rotation", state.accelerometerRotation)
        val observed = rotation(serial)
        if (observed != state) {
            throw AdbCommandException(
                serial,
                listOf("shell", "settings", "put", "system", "accelerometer_rotation/user_rotation"),
                null,
                "observed=$observed expected=$state",
                "Rotation state restoration did not take effect on $serial",
            )
        }
    }

    /**
     * Reads one piece of device state by its [StateKey] id: a `settings` value (null when the
     * device never wrote it), the night mode, the display density override (null = none) or an
     * app's own locales (comma-separated BCP-47 tags, empty = it follows the system), the
     * device's locales (comma-separated BCP-47 tags), or a
     * radio switch as `1`/`0` (null when the device has no such setting, e.g. no telephony).
     */
    open suspend fun read(
        serial: String,
        key: String,
    ): String? =
        when (val parsed = StateKey.parse(key)) {
            is StateKey.Emulator -> adb.emulator.readState(serial, parsed.control)
            StateKey.AndroidBattery ->
                if (AndroidBatteryState.parse(adb.androidRead(serial, "dumpsys", "battery")).simulated) "simulated" else "live"
            StateKey.ForcedDoze ->
                when (adb.androidRead(serial, "cmd", "deviceidle", "get", "force")) {
                    "false" -> "automatic"
                    "true" -> when (adb.androidRead(serial, "cmd", "deviceidle", "get", "deep")) {
                        "IDLE", "IDLE_MAINTENANCE" -> "deep"
                        else -> "other"
                    }
                    else -> throw AndroidSystemException("Android did not report its Doze force state")
                }
            is StateKey.AppStandby -> adb.androidRead(
                serial, "am", "get-standby-bucket", "--user", parsed.user.toString(), parsed.packageName,
            ).toIntOrNull()?.takeIf { it in 0..50 }?.toString()
                ?: throw AndroidSystemException("Android did not report a standby bucket")

            is StateKey.Setting -> {
                exec(serial, "shell", "settings", "get", parsed.namespace, parsed.name).trim().takeUnless { it == "null" }
            }

            StateKey.NightMode -> {
                val output = exec(serial, "shell", "cmd", "uimode", "night").trim()
                output.removePrefix("Night mode: ").takeIf { it != output && it.isNotBlank() }
                    ?: throw AdbCommandException(
                        serial,
                        listOf("shell", "cmd", "uimode", "night"),
                        null,
                        output,
                        "Unreadable night mode on $serial: $output",
                    )
            }

            StateKey.Density -> {
                val output = exec(serial, "shell", "wm", "density")
                if (!output.contains("Physical density:")) {
                    throw AdbCommandException(
                        serial,
                        listOf("shell", "wm", "density"),
                        null,
                        output,
                        "Unreadable density on $serial: $output",
                    )
                }
                output.lineSequence().firstNotNullOfOrNull { line ->
                    line
                        .trim()
                        .removePrefix("Override density:")
                        .takeIf { it != line.trim() }
                        ?.trim()
                }
            }

            is StateKey.Network -> {
                val raw = exec(serial, "shell", "settings", "get", "global", parsed.setting).trim().takeUnless { it == "null" }
                when (parsed) {
                    // wifi_on: 1 on, 2 on while airplane mode is on, 3 off by airplane mode (back on with it), 0 off.
                    StateKey.Network.WIFI -> raw?.let { if (it == "1" || it == "2") "1" else "0" } ?: "0"

                    StateKey.Network.AIRPLANE -> if (raw == "1") "1" else "0"

                    StateKey.Network.MOBILE_DATA -> raw
                }
            }

            StateKey.SystemLocales -> {
                // A device whose locale was never changed has no system_locales: the property
                // the system persists, then the build's default.
                exec(serial, "shell", "settings", "get", "system", "system_locales").trim().takeUnless { it == "null" || it.isEmpty() }
                    ?: exec(serial, "shell", "getprop", "persist.sys.locale").trim().takeUnless { it.isEmpty() }
                    ?: exec(serial, "shell", "getprop", "ro.product.locale").trim().takeUnless { it.isEmpty() }
                    ?: throw AdbCommandException(
                        serial,
                        listOf("shell", "getprop", "ro.product.locale"),
                        null,
                        "",
                        "No readable locale on $serial",
                    )
            }

            is StateKey.DeviceFile -> {
                adb.files.fileInfo(serial, parsed.path)?.let { "present" }
            }

            is StateKey.DeviceData -> adb.readDeviceData(serial, listOf(parsed)).getValue(parsed.id)

            is StateKey.Property -> {
                exec(serial, "shell", "getprop", parsed.name).trim().takeUnless { it.isEmpty() }
            }

            StateKey.MockLocationProviders -> {
                driverApp.mockLocationProviders(serial).sorted().joinToString(",")
            }

            StateKey.DriverNotificationListener -> {
                if (DRIVER_NOTIFICATION_LISTENER in
                    driverApp.approvedNotificationListeners(serial)
                ) {
                    "allowed"
                } else {
                    "disallowed"
                }
            }

            is StateKey.AppOp -> {
                val command = listOf("shell", "appops", "get", shellQuote(parsed.packageName), shellQuote(parsed.op))
                val output = exec(serial, *command.toTypedArray()).trim()
                // "MOCK_LOCATION: allow; time=…", or "No operations." when the op is at its default.
                if (output.startsWith("No operations")) {
                    "default"
                } else {
                    output.lineSequence().firstNotNullOfOrNull { line ->
                        Regex("^[A-Za-z_:]+: (\\w+)").find(line.trim())?.groupValues?.get(1)
                    }
                        ?: throw AdbCommandException(
                            serial,
                            command,
                            null,
                            output,
                            "Unreadable app-op ${parsed.op} of ${parsed.packageName} on $serial: $output",
                        )
                }
            }

            is StateKey.AppLocales -> {
                val command = listOf("shell", "cmd", "locale", "get-app-locales", shellQuote(parsed.packageName), "--user", "current")
                val output = exec(serial, *command.toTypedArray()).trim()
                // "Locales for <pkg> for user -2 are [fr-FR,en-US]"; an unknown package prints another line.
                val list = output.substringAfterLast(" are [", "").takeIf { output.endsWith("]") }?.removeSuffix("]")
                list
                    ?: throw AdbCommandException(
                        serial,
                        command,
                        null,
                        output,
                        "Unreadable locales of ${parsed.packageName} on $serial: $output",
                    )
            }
        }

    /**
     * Whether the device locks the day/night mode (`dumpsys uimode`: `mNightModeLocked=true`,
     * as Samsung's One UI does): `cmd uimode night` is then accepted and ignored.
     */
    open suspend fun nightModeLocked(serial: String): Boolean = "mNightModeLocked=true" in exec(serial, "shell", "dumpsys", "uimode")

    /**
     * Writes one piece of device state read by [read]; null removes it (`settings delete`,
     * `wm density reset`). Radio switches are flipped through their services, never by writing
     * the setting, which would not move the radio.
     */
    open suspend fun write(
        serial: String,
        key: String,
        value: String?,
    ) {
        when (val parsed = StateKey.parse(key)) {
            is StateKey.Emulator -> adb.emulator.writeState(serial, parsed.control, value)
            StateKey.AndroidBattery -> {
                require(value == "live")
                adb.androidMutation(serial, "battery reset", listOf("cmd", "battery", "reset"))
            }
            StateKey.ForcedDoze -> {
                val action = when (value) {
                    "automatic" -> listOf("unforce")
                    "deep" -> listOf("force-idle", "deep")
                    else -> throw AndroidSystemException("Unsupported saved Doze force mode")
                }
                val output = adb.androidMutation(serial, "Doze", listOf("cmd", "deviceidle") + action)
                if (value == "deep" && output != "Now forced in to deep idle mode") {
                    throw AndroidSystemException("Android refused to force deep Doze")
                }
            }
            is StateKey.AppStandby -> {
                require(value?.toIntOrNull() in 0..50)
                adb.androidMutation(
                    serial, "standby bucket",
                    listOf("am", "set-standby-bucket", "--user", parsed.user.toString(), parsed.packageName, checkNotNull(value)),
                )
            }

            is StateKey.Setting -> {
                if (value == null) {
                    StateKey.NEUTRAL_BEFORE_DELETE[key]?.let {
                        exec(
                            serial,
                            "shell",
                            "settings",
                            "put",
                            parsed.namespace,
                            parsed.name,
                            shellQuote(it),
                        )
                    }
                    exec(serial, "shell", "settings", "delete", parsed.namespace, parsed.name)
                } else {
                    exec(serial, "shell", "settings", "put", parsed.namespace, parsed.name, shellQuote(value))
                }
            }

            StateKey.NightMode -> {
                exec(serial, "shell", "cmd", "uimode", "night", shellQuote(requireNotNull(value) { "night mode needs a value" }))
            }

            StateKey.Density -> {
                exec(serial, "shell", "wm", "density", value?.let(::shellQuote) ?: "reset")
            }

            // Null: the device had no such switch to put back.
            is StateKey.Network -> {
                if (value != null) {
                    val verb = if (value == "1") "enable" else "disable"
                    when (parsed) {
                        StateKey.Network.AIRPLANE -> exec(serial, "shell", "cmd", "connectivity", "airplane-mode", verb)
                        StateKey.Network.WIFI -> exec(serial, "shell", "svc", "wifi", verb)
                        StateKey.Network.MOBILE_DATA -> exec(serial, "shell", "svc", "data", verb)
                    }
                }
            }

            StateKey.MockLocationProviders -> {
                val keep =
                    value
                        .orEmpty()
                        .split(',')
                        .filter(String::isNotEmpty)
                        .toSet()
                val remove = driverApp.mockLocationProviders(serial) - keep
                if (remove.isNotEmpty()) driverApp.removeTestProviders(serial, remove.sorted())
            }

            is StateKey.DeviceFile -> {
                // Only ever captured as absent: restoring removes what the session created.
                check(value == null) { "a device file can only be restored as absent, not $value" }
                exec(serial, "shell", "rm", "-f", shellQuote(parsed.path))
                if (parsed.media) {
                    adb.files.scanMedia(serial, parsed.path)
                    // The Tap folder the media went into, when nothing else is left in it.
                    execResult(serial, "shell", "rmdir", shellQuote(parsed.path.substringBeforeLast('/')))
                }
            }

            is StateKey.DeviceData -> {
                check(value == null) { "added device data can only be restored as absent, not $value" }
                adb.removeDeviceData(serial, listOf(parsed))
            }

            is StateKey.Property -> {
                // An empty value is how getprop reports a property that was never set.
                exec(serial, "shell", "setprop", parsed.name, shellQuote(value ?: ""))
            }

            StateKey.DriverNotificationListener -> {
                val allow = value == "allowed"
                exec(
                    serial,
                    "shell",
                    "cmd",
                    "notification",
                    if (allow) "allow_listener" else "disallow_listener",
                    DRIVER_NOTIFICATION_LISTENER,
                )
                if (!allow) driverApp.awaitDriverListenerUnbound(serial)
            }

            is StateKey.AppOp -> {
                exec(
                    serial,
                    "shell",
                    "appops",
                    "set",
                    shellQuote(parsed.packageName),
                    shellQuote(parsed.op),
                    shellQuote(value ?: "default"),
                )
            }

            StateKey.SystemLocales -> {
                driverApp.writeSystemLocales(serial, requireNotNull(value) { "system locales need a value" })
            }

            is StateKey.AppLocales -> {
                val locales = if (value.isNullOrEmpty()) emptyList() else listOf("--locales", shellQuote(value))
                exec(
                    serial,
                    "shell",
                    "cmd",
                    "locale",
                    "set-app-locales",
                    shellQuote(parsed.packageName),
                    "--user",
                    "current",
                    *locales.toTypedArray(),
                )
            }
        }
    }

    /**
     * Unbinds the driver's notification listener when Android holds it bound, so the driver's
     * process can end for good: before the driver instrumentation finishes (Android force-stops
     * the package then) and before a force-stop. Android 10 (seen on the SM-J810G) binds a
     * listener whose process was killed while bound again about 10 s later without checking its
     * access, so a driver killed with its listener bound comes back as a bare listener process,
     * and again after every later kill. Taking the access back while the listener is connected
     * unbinds it; when the access is already gone (a listener bound that way), it is given and
     * taken back. Leaves the access taken back: a session's saved value is restored after this.
     */
    open suspend fun releaseDriverNotificationListener(serial: String) {
        if (!driverApp.driverListenerBound(serial)) return
        val key = StateKey.DriverNotificationListener.id
        if (read(serial, key) != "allowed") write(serial, key, "allowed")
        write(serial, key, "disallowed")
    }

    /**
     * Writes [entries] back, newest first, and reads every one back; a value that did not take is
     * a [DeviceSettingException].
     *
     * Rotation entries ([StateKey.ROTATION]) have more than one writer: Android's UiAutomation
     * puts back its own snapshot when the driver's instrumentation ends, and SystemUI mirrors the
     * lock into [StateKey.DEVICE_STATE_ROTATION_LOCK] and back, late, on its main thread. So when
     * the lock is restored *locked*, it is locked first, so the numeric rotation is written while
     * the sensor cannot move it; restoring it *unlocked* never writes a transient lock, which
     * SystemUI would mirror and could re-apply after the restore. Then the rotation entries must
     * hold for [ROTATION_SETTLE_STABLE_MS] in a row; one that another writer changes back is
     * written again (settings writes are idempotent; no input is replayed), until
     * [ROTATION_SETTLE_TIMEOUT_MS]. What still does not hold fails the restore.
     */
    open suspend fun restore(
        serial: String,
        entries: List<SavedState>,
    ) {
        val rotation = entries.filter { it.key in StateKey.ROTATION }
        if (rotation.any { it.key == StateKey.ACCELEROMETER_ROTATION && it.value == "0" }) {
            write(serial, StateKey.ACCELEROMETER_ROTATION, "0")
        }
        if (entries.any { it.key.startsWith("emulator:") }) adb.emulator.avdName(serial)
        val data = entries.mapNotNull { StateKey.parse(it.key) as? StateKey.DeviceData }
        // Before the rest: removing messages needs the mode that is restored after it.
        adb.removeDeviceData(serial, data)
        for (entry in entries.filter { StateKey.parse(it.key) !is StateKey.DeviceData }.asReversed()) {
            if (entry.key == "emulator:speed") {
                adb.emulator.writeState(serial, "speed", entry.value, restoring = true)
            } else {
                write(serial, entry.key, entry.value)
            }
        }
        if (rotation.isNotEmpty()) settleRotation(serial, rotation)
        // Final verification is fresh, not the last settle observation. Non-rotation reads stay typed.
        val restoredRotation = readRotationSettings(serial, rotation.map { it.key })
        val leftData = adb.readDeviceData(serial, data)
        val wrong =
            entries.mapNotNull { entry ->
                when (entry.key) {
                    in StateKey.ROTATION -> restoredRotation.getValue(entry.key)
                    in leftData -> leftData.getValue(entry.key)
                    else -> read(serial, entry.key)
                }.let { actual ->
                    "${entry.key}=$actual (expected ${entry.value})".takeUnless { StateKey.holds(entry.key, entry.value, actual) }
                }
            }
        if (wrong.isNotEmpty()) {
            throw DeviceSettingException(
                serial,
                "Restoring device state on $serial did not take effect: ${wrong.joinToString()}",
            )
        }
    }

    /**
     * Waits until every [rotation] entry has held for [ROTATION_SETTLE_STABLE_MS] in a row, writing
     * all of them again (newest first) whenever one reads back changed. Returns at
     * [ROTATION_SETTLE_TIMEOUT_MS] either way; [restore]'s read-back then decides.
     */
    private suspend fun settleRotation(
        serial: String,
        rotation: List<SavedState>,
    ) {
        val deadline = System.nanoTime() + ROTATION_SETTLE_TIMEOUT_MS * 1_000_000
        var stableSince = System.nanoTime()
        while (System.nanoTime() < deadline) {
            delay(ROTATION_SETTLE_POLL_MS)
            val holds = rotationSettingsHold(serial, rotation)
            if (!holds) {
                for (entry in rotation.asReversed()) write(serial, entry.key, entry.value)
                stableSince = System.nanoTime()
            } else if (System.nanoTime() - stableSince >= ROTATION_SETTLE_STABLE_MS * 1_000_000) {
                return
            }
        }
    }

    /** One fresh shell observation of rotation settings; no writes, cached values or shortened settle window. */
    internal open suspend fun readRotationSettings(
        serial: String,
        keys: List<String>,
    ): Map<String, String?> {
        require(keys.distinct().size == keys.size && keys.all { it in StateKey.ROTATION })
        if (keys.isEmpty()) return emptyMap()
        val commands =
            keys.map { key ->
                val setting = StateKey.parse(key) as StateKey.Setting
                listOf("settings", "get", setting.namespace, setting.name)
            }
        val results = adb.attachmentProbeResults(serial, commands)
        return keys
            .mapIndexed { index, key ->
                val result = results[index]
                if (result.exitCode !=
                    0
                ) {
                    throw AdbCommandException(serial, listOf("shell") + commands[index], result.exitCode, result.output)
                }
                key to result.output.trim().takeUnless { it == "null" }
            }.toMap()
    }

    internal suspend fun rotationSettingsHold(
        serial: String,
        entries: List<SavedState>,
    ): Boolean {
        val observed = readRotationSettings(serial, entries.map { it.key })
        return entries.all { StateKey.holds(it.key, it.value, observed.getValue(it.key)) }
    }
}

/**
 * How long restored rotation settings must read back unchanged before the restore counts:
 * SystemUI syncs the rotation lock late, from its main thread, which a rotation keeps busy.
 */
const val ROTATION_SETTLE_STABLE_MS = 1_000L

/** Interval between rotation read-backs while settling. */
const val ROTATION_SETTLE_POLL_MS = 200L

/** Bound on settling restored rotation; past it the read-back fails the restore (quarantine). */
const val ROTATION_SETTLE_TIMEOUT_MS = 5_000L

/** Default-display rotation settings; null = the setting is absent on the device. */
data class RotationState(
    val accelerometerRotation: Int?,
    val userRotation: Int?,
)
