package io.github.noamcohen48.tap.host

import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * What one call has sent to a device so far, so that its failure can say whether the device may
 * have changed. Installed in the call's coroutine context; the ADB runner and the driver client
 * count every command that is not known to be a read. A command nobody recognises counts as a change.
 */
class DeviceEffect : AbstractCoroutineContextElement(DeviceEffect) {
    companion object Key : CoroutineContext.Key<DeviceEffect>

    enum class Outcome {
        /** Nothing that could change the device was sent. */
        NOT_STARTED,

        /** The device answered at least one change, and none is unanswered: the call failed after it. */
        FAILED_AFTER_START,

        /** A change was sent and its answer never came. */
        UNKNOWN,
    }

    private val sent = AtomicInteger()
    private val answered = AtomicInteger()

    val outcome: Outcome
        get() {
            // `answered` first: a command that ends between the two reads must not look unanswered twice.
            val done = answered.get()
            val all = sent.get()
            return when {
                all == 0 -> Outcome.NOT_STARTED
                done < all -> Outcome.UNKNOWN
                else -> Outcome.FAILED_AFTER_START
            }
        }

    internal fun sent() {
        sent.incrementAndGet()
    }

    internal fun answered() {
        answered.incrementAndGet()
    }
}

/**
 * Whether an adb command that ended with [exitCode] and [output] brought the device's answer. adb's own
 * `error:` (the device went away, also after some output) does not, and neither does an adb that was
 * killed by a signal or failed without a word: the device may be carrying out the command all the same.
 */
internal fun isDeviceAnswer(
    exitCode: Int,
    output: String,
): Boolean =
    exitCode == 0 ||
        (exitCode !in KILLED_BY_SIGNAL && output.isNotBlank() && output.lineSequence().none { ADB_ERROR.containsMatchIn(it) })

/** 128 and the signal's number, as Java and shells report it. */
private val KILLED_BY_SIGNAL = 129..192

/** Case matters: a device's shell commands write `Error:`. */
private val ADB_ERROR = Regex("""^\s*(?:adb: )?error:|^adb: device """)

/**
 * Whether [command] (`adb -s SERIAL …`) only reads the device. Knows the reads a call makes around its
 * changes; whatever else it is given, a shell script included, is taken for a change.
 */
internal fun isDeviceRead(command: List<String>): Boolean {
    val arguments = if (command.getOrNull(1) == "-s") command.drop(3) else command.drop(1)
    if (arguments.firstOrNull() in setOf("devices", "forward", "pull")) return true
    if (arguments.firstOrNull() != "shell") return false
    val line = arguments.drop(1).joinToString(" ")
    if (line.any { it in SHELL_CONTROL }) return false
    val words = line.split(' ').filter(String::isNotEmpty)
    return when (words.firstOrNull()) {
        "cat", "getprop", "id", "ls", "pidof", "readlink", "sha256sum", "stat", "test" -> true
        "date" -> words.drop(1).all { it.startsWith("+") }
        "dumpsys" -> words.none { it in DUMPSYS_THAT_CHANGE }
        "settings" -> words.getOrNull(1) in setOf("get", "list")
        "pm" -> words.getOrNull(1) in setOf("path", "list")
        "am" -> words.getOrNull(1) in setOf("wait-for-broadcast-barrier", "get-standby-bucket")
        "cmd" -> words.drop(1).take(2) in CMD_READS
        else -> false
    }
}

private const val SHELL_CONTROL = ";|&<>$`\n"

/** These `dumpsys` services also take commands. */
private val DUMPSYS_THAT_CHANGE = setOf("battery", "deviceidle")

private val CMD_READS =
    setOf(
        listOf("package", "resolve-activity"),
        listOf("package", "path"),
        listOf("package", "list"),
        listOf("locale", "get-app-locales"),
    )
