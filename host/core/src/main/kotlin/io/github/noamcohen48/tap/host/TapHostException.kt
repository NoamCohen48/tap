package io.github.noamcohen48.tap.host

/**
 * Root of every operational failure host core reports on purpose: a device that is busy,
 * quarantined or offline, a session that can no longer be used, a driver that would not start,
 * an ADB command that failed. A server maps these subtypes to its status codes; an
 * [IllegalArgumentException] is invalid caller input, and any other exception (including a bare
 * [IllegalStateException] from a `check`) is a host-core bug.
 */
open class TapHostException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/**
 * The device's session journal keeps it out of service: a recorded quarantine, a recovery that
 * could not prove the previous driver/boot state, or a session whose ADB cleanup left sticky reap
 * uncertainty. Only an explicit reset (or a reboot, where the journal allows it) clears it.
 */
open class DeviceQuarantinedException(
    val serial: String,
    message: String,
    cause: Throwable? = null,
) : TapHostException(message, cause)

/** The session journal could not be read; recovery preserves it and replaces it by a quarantine record. */
open class CorruptJournalException(
    serial: String,
    message: String,
    cause: Throwable? = null,
) : DeviceQuarantinedException(serial, message, cause)

/**
 * The session journal is an open session's record written by another Tap engine (a newer release
 * or another build): it has [fields] this engine does not know. They may hold something that
 * session still owes the device, such as settings to put back, so recovery leaves the file as it
 * is instead of quarantining it: the engine that wrote it can still recover the device, `doctor`
 * reports it as quarantined, and `tap unquarantine` keeps a copy and closes it as it would an
 * unreadable journal.
 */
class ForeignJournalException(
    serial: String,
    val fields: List<String>,
    /** The version of that engine, when it recorded one. */
    val engine: String? = null,
    cause: Throwable? = null,
) : CorruptJournalException(
        serial,
        "The session journal of $serial was written by ${engine?.let { "Tap $it" } ?: "another Tap engine"} " +
            "(fields this one does not know: ${fields.joinToString().ifEmpty { "nested" }}); " +
            "attach the device through the server of that version (`tap start` of its installation) to recover it, or run `tap unquarantine $serial`",
        cause,
    )

/**
 * This [DeviceSession] can no longer run operations (its driver connection was lost or poisoned).
 * Nothing is repaired in place: close the session and open a new one.
 */
open class SessionUnusableException(
    val serial: String,
    message: String,
    cause: Throwable? = null,
) : TapHostException(message, cause)

/** The session started closing; operations admitted from now on are rejected. */
class SessionClosingException(
    serial: String,
) : SessionUnusableException(serial, "Session on $serial is closing; new operations are rejected")

/**
 * The driver could not be brought up: instrumentation never reported ready, no reserved port
 * could be bound, the old driver would not die, or the connection never authenticated.
 */
open class DriverStartException(
    message: String,
    cause: Throwable? = null,
) : TapHostException(message, cause)

/**
 * An ADB command exited non-zero or answered with output that cannot mean success. [serial] is
 * null for server-level commands (`adb devices`); [exitCode] is null when the process exited 0
 * but its output was unusable.
 */
class AdbCommandException(
    val serial: String?,
    val command: List<String>,
    val exitCode: Int?,
    val output: String,
    message: String = "ADB command failed${exitCode?.let { " (exit $it)" } ?: ""}" +
        "${serial?.let { " on $it" } ?: ""}: ${command.joinToString(" ")}: $output",
) : TapHostException(message)

/** An ADB command did not finish within its own timeout; the process was killed and reaped. */
class AdbTimeoutException(
    val serial: String?,
    val command: List<String>,
    message: String,
) : TapHostException(message)

/** The device's API level is below [requiredApi], which the operation needs. */
class UnsupportedApiException(
    val serial: String,
    val requiredApi: Int,
    val apiLevel: Int,
    what: String,
) : TapHostException("$what needs API $requiredApi; $serial runs API $apiLevel")

/** The daemon has no scrcpy server (`tap serve --scrcpy-server`), which the operation needs. */
class CaptureBackendMissingException : TapHostException("No scrcpy server configured: start the daemon with --scrcpy-server")

/** The device's audio capture did not start or ended; the device and its connections are untouched. */
class AudioCaptureException(
    message: String,
    cause: Throwable? = null,
) : TapHostException(message, cause)

/**
 * A device file Tap cannot write, read or remove as asked: it exists and is not this session's,
 * its directory is missing, it is not a regular file, or it did not read back as pushed.
 */
class DeviceFileException(
    val serial: String,
    message: String,
) : TapHostException(message)

/**
 * Contacts, calendar, call log or text messages: Android refused a read or a change, what was added
 * did not read back, or the record to remove is not one this session added. Never holds the data.
 */
class DeviceDataException(
    val serial: String,
    message: String,
) : TapHostException(message)

/** A device or app setting did not read back as written: the device did not take it. */
class DeviceSettingException(
    val serial: String,
    message: String,
) : TapHostException(message)

/** The connection request may have reached Android before ADB returned a terminal result. */
class WifiConnectionIndeterminateException(
    val serial: String,
) : TapHostException("Wi-Fi connection outcome is unknown on $serial after the ADB request failed; check the connected network before retrying")
