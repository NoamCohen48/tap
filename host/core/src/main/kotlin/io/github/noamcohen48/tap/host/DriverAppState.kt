package io.github.noamcohen48.tap.host

import kotlinx.coroutines.delay

/**
 * Device state that belongs to the driver app or that Android lets only an app change: its
 * notification listener, the mock location providers and the system locales.
 */
internal class DriverAppState(
    adb: Adb,
) : AdbCommands(adb) {
    /**
     * The location providers that are test providers, from `dumpsys location`: `gps provider
     * [mock]:` on API 29+, and on API 26-28 the "Mock Providers" section, where each provider's
     * name is followed by its `mHasLocation=` line.
     */
    suspend fun mockLocationProviders(serial: String): Set<String> {
        val lines = exec(serial, "shell", "dumpsys", "location").lines().map(String::trim)
        val current = lines.mapNotNull { MOCK_PROVIDER.matchEntire(it)?.groupValues?.get(1) }
        val legacy =
            lines
                .zipWithNext()
                .filter { (name, next) ->
                    next.startsWith("mHasLocation=") && PROVIDER_NAME.matches(name)
                }.map { it.first }
        return (current + legacy).toSet()
    }

    /**
     * The components with notification access, from `dumpsys notification`'s "Allowed notification
     * listeners:" section (colon-separated per user, `pkg/.Name` short forms expanded).
     */
    suspend fun approvedNotificationListeners(serial: String): Set<String> {
        val output = exec(serial, "shell", "dumpsys", "notification")
        val lines = output.lines()
        val header = lines.indexOfFirst { it.trim() == "Allowed notification listeners:" }
        if (header < 0) {
            throw AdbCommandException(
                serial,
                listOf("shell", "dumpsys", "notification"),
                null,
                output.take(2_000),
                "No notification listener list in dumpsys notification on $serial",
            )
        }
        val indent = lines[header].indexOfFirst { !it.isWhitespace() }
        return lines
            .drop(header + 1)
            .takeWhile { line -> line.isNotBlank() && line.indexOfFirst { !it.isWhitespace() } > indent }
            .flatMap { line -> line.trim().substringBefore(" (").split(':') }
            .filter { '/' in it }
            .map { component ->
                val (pkg, cls) = component.split('/', limit = 2)
                if (cls.startsWith(".")) "$pkg/$pkg$cls" else component
            }.toSet()
    }

    /** Whether the driver's listener is among `dumpsys notification`'s "Live notification listeners". */
    suspend fun driverListenerBound(serial: String): Boolean {
        val lines = exec(serial, "shell", "dumpsys", "notification").lines()
        val header = lines.indexOfFirst { it.trim().startsWith("Live notification listeners") }
        if (header < 0) return false
        val indent = lines[header].indexOfFirst { !it.isWhitespace() }
        return lines
            .drop(header + 1)
            .takeWhile { line -> line.isNotBlank() && line.indexOfFirst { !it.isWhitespace() } > indent }
            .any { "ComponentInfo{$DRIVER_NOTIFICATION_LISTENER}" in it }
    }

    /** Waits up to 5 s for Android to unbind the driver's listener after its access was taken back. */
    suspend fun awaitDriverListenerUnbound(serial: String) {
        val deadline = System.nanoTime() + LISTENER_UNBIND_TIMEOUT_MS * 1_000_000
        while (driverListenerBound(serial)) {
            if (System.nanoTime() >=
                deadline
            ) {
                throw DeviceSettingException(
                    serial,
                    "The driver's notification listener on $serial stayed bound after its access was taken back",
                )
            }
            delay(LISTENER_UNBIND_POLL_MS)
        }
    }

    /**
     * Removes the test providers [names] through the driver app's `MockLocationReceiver`, which
     * needs the mock-location app-op (LocationManager ignores the call silently without it): the
     * op is allowed first, and restoring goes newest first, so the op's own saved mode is
     * written back after this.
     */
    suspend fun removeTestProviders(
        serial: String,
        names: List<String>,
    ) {
        exec(serial, "shell", "appops", "set", DRIVER_PACKAGE, "android:mock_location", "allow")
        driverBroadcast(serial, "MockLocationReceiver", "remove", names.joinToString(","), "Removing the mock location providers")
    }

    /**
     * Sets the device's locale list through the driver app's `SystemLocaleReceiver` (Android
     * has no shell command for it), after granting the driver the two permissions Android checks
     * for it. The broadcast's result is the receiver's: anything but `result=1` is its failure.
     */
    suspend fun writeSystemLocales(
        serial: String,
        tags: String,
    ) {
        exec(serial, "shell", "pm", "grant", DRIVER_PACKAGE, "android.permission.CHANGE_CONFIGURATION")
        exec(serial, "shell", "appops", "set", DRIVER_PACKAGE, "WRITE_SETTINGS", "allow")
        driverBroadcast(serial, "SystemLocaleReceiver", "locales", tags, "Setting the device locale")
    }

    /**
     * Sends one of the driver app's receivers [extra]=[value] and requires its `result=1`.
     *
     * The driver's receivers always answer 1 (done) or 2 (failed, with the reason as data), so a
     * `result=0` is `am broadcast`'s own initial code: the broadcast reached no live receiver,
     * because the driver process it started was being killed (Android force-stops the package as
     * an instrumentation ends, and the detach that restores state follows one). The receivers'
     * work is idempotent, so that answer is sent again, up to [DRIVER_BROADCAST_ATTEMPTS] times;
     * a receiver's own failure is not.
     */
    private suspend fun driverBroadcast(
        serial: String,
        receiver: String,
        extra: String,
        value: String,
        what: String,
    ) {
        // -f 0x20 (FLAG_INCLUDE_STOPPED_PACKAGES): the driver app may never have run on its own.
        val command = listOf("shell", "am", "broadcast", "-f", "32", "-n", "$DRIVER_PACKAGE/.$receiver", "--es", extra, shellQuote(value))
        var attempt = 1
        while (true) {
            val output = exec(serial, *command.toTypedArray())
            if (output.contains("Broadcast completed: result=1")) return
            val reason = output.lineSequence().firstOrNull { "Broadcast completed" in it }?.trim() ?: output.trim()
            if (!output.contains("Broadcast completed: result=0") || attempt >= DRIVER_BROADCAST_ATTEMPTS) {
                val tries = if (attempt > 1) " (after $attempt attempts)" else ""
                throw AdbCommandException(serial, command, null, output, "$what on $serial failed: $reason$tries")
            }
            delay(DRIVER_BROADCAST_RETRY_MS * attempt)
            attempt++
        }
    }
}

private const val LISTENER_UNBIND_TIMEOUT_MS = 5_000L

private const val LISTENER_UNBIND_POLL_MS = 100L

/** How many times a driver receiver broadcast that reached no receiver (`result=0`) is sent. */
private const val DRIVER_BROADCAST_ATTEMPTS = 3

/** The pause before a resent receiver broadcast, times the attempt number. */
private const val DRIVER_BROADCAST_RETRY_MS = 500L

private val MOCK_PROVIDER = Regex("([A-Za-z0-9_]+) provider \\[mock\\]:")
private val PROVIDER_NAME = Regex("[A-Za-z0-9_]+")
