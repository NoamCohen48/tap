package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.IntentExtra

/**
 * The activity manager: starting an app's activities, what it shows, and stopping it.
 */
open class AdbActivities(
    adb: Adb,
) : AdbCommands(adb) {
    /** `am force-stop`; proves nothing by itself — callers poll [processIds]. */
    open suspend fun forceStop(
        serial: String,
        packageName: String,
    ) {
        exec(serial, "shell", "am", "force-stop", shellQuote(packageName))
    }

    /**
     * `am wait-for-broadcast-barrier` (API 34+): returns once every broadcast Android had queued
     * before this call is delivered, or after [seconds] on the device, whichever comes first. Best
     * effort: giving up is not a failure, so the exit code is not read.
     */
    open suspend fun awaitBroadcastBarrier(
        serial: String,
        seconds: Long,
    ) {
        execResult(serial, "shell", "timeout", "$seconds", "am", "wait-for-broadcast-barrier", timeoutMs = (seconds + 10) * 1_000)
    }

    /**
     * `am start -W -n component`, with [extras] as `--es/--ez/--ei/--el/--ef` arguments; returns
     * the raw output (`AmStartOutput` reads its `Status:`/`Error:` lines). [clearTask] finishes
     * whatever the app's task still holds first: a force-stopped app's task survives, on top, when
     * another package's activity is in it.
     */
    open suspend fun startActivity(
        serial: String,
        component: String,
        timeoutMs: Long,
        extras: List<IntentExtra> = emptyList(),
        clearTask: Boolean = false,
    ): String {
        val clear = if (clearTask) listOf("--activity-clear-task") else emptyList()
        val args = listOf("shell", "am", "start", "-W") + clear + extras.flatMap(::extraArguments).map(::shellQuote) + listOf("-n", shellQuote(component))
        return amStart(serial, *args.toTypedArray(), timeoutMs = timeoutMs)
    }

    /**
     * `am start -W` of [component]'s launcher intent (MAIN/LAUNCHER, `NEW_TASK |
     * RESET_TASK_IF_NEEDED`), exactly what a home screen sends; returns the raw output.
     */
    open suspend fun startLauncherIntent(
        serial: String,
        component: String,
        timeoutMs: Long,
    ): String =
        amStart(
            serial,
            "shell",
            "am",
            "start",
            "-W",
            "-a",
            "android.intent.action.MAIN",
            "-c",
            "android.intent.category.LAUNCHER",
            "-f",
            "0x10200000",
            "-n",
            shellQuote(component),
            timeoutMs = timeoutMs,
        )

    /** `am start -W` of a VIEW intent for [uri], limited to [packageName] when given; returns the raw output. */
    open suspend fun startView(
        serial: String,
        uri: String,
        packageName: String?,
        timeoutMs: Long,
    ): String {
        val target = packageName?.let { listOf("-p", shellQuote(it)) } ?: emptyList()
        val args = listOf("shell", "am", "start", "-W", "-a", "android.intent.action.VIEW", "-d", shellQuote(uri)) + target
        return amStart(serial, *args.toTypedArray(), timeoutMs = timeoutMs)
    }

    /**
     * Runs an `am start` and returns its output, also when it says the start failed: from Android 15 on
     * `am` exits with 1 then, before it with 0. The caller reads both with [AmStartOutput.failure].
     */
    internal suspend fun amStart(
        serial: String,
        vararg arguments: String,
        timeoutMs: Long,
    ): String {
        val result = execResult(serial, *arguments, timeoutMs = timeoutMs)
        if (result.exitCode != 0 && AmStartOutput.failure(result.output) == null) {
            throw AdbCommandException(serial, arguments.toList(), result.exitCode, result.output)
        }
        return result.output
    }

    /** The package's MAIN/LAUNCHER activity as `package/activity`, or null when it has none. */
    open suspend fun launcherActivity(
        serial: String,
        packageName: String,
    ): String? =
        exec(
            serial,
            "shell",
            "cmd",
            "package",
            "resolve-activity",
            "--brief",
            "-a",
            "android.intent.action.MAIN",
            "-c",
            "android.intent.category.LAUNCHER",
            shellQuote(packageName),
        ).lineSequence().map(String::trim).lastOrNull { it.startsWith("$packageName/") }

    /**
     * The resumed activity on top as package and fully qualified class name, from `dumpsys
     * activity activities`: `topResumedActivity=` on API 29+ (several can be resumed in
     * multi-window; this is the focused one), `mResumedActivity:` before. Null when none is resumed.
     */
    open suspend fun foregroundActivity(serial: String): Pair<String, String>? {
        val output = exec(serial, "shell", "dumpsys", "activity", "activities")
        val match = TOP_RESUMED.find(output) ?: RESUMED.find(output) ?: return null
        val (packageName, activity) = match.destructured
        return packageName to if (activity.startsWith(".")) packageName + activity else activity
    }

    /**
     * Whether a task or an activity of [packageName] is still in the activity manager's hierarchy
     * (`dumpsys activity activities`): a `* Hist #n: ActivityRecord{… u0 <package>/…}` line,
     * including one that is only exiting, or a `* Task{… A=<uid>:<package> …}` header (`TaskRecord`,
     * `A=<package>` before API 29; `I=<package>/…` without an affinity). The process can be gone
     * while either still is. A task under a custom `taskAffinity` is not recognised by its header.
     * A task of the package that holds only other packages' records is not counted: force-stop
     * never finishes those (a runtime permission dialog the app opened stays in the app's task
     * after the app is gone), so waiting on it would never end. An empty answer does not mean
     * Android is done with the app: `pm clear` on a running app leaves a deferred kill of its
     * processes that outlives the task's entry here, which is why [AppLifecycle.clearData]
     * force-stops first.
     */
    open suspend fun hasTaskOrActivity(
        serial: String,
        packageName: String,
    ): Boolean {
        val name = Regex.escape(packageName)
        val record = Regex("""^\s*\* Hist\s+#\d+: ActivityRecord\{\S+ u\d+ $name/""")
        val task = Regex("""^\s*\* (?:Task|TaskRecord)\{\S+ #\d+ .*?\b(?:A=(?:\d+:)?$name(?=[\s}])|I=$name/)""")
        val taskId = Regex("""#(\d+)""")
        // Other packages' records (this one's returned above) name their task (`t192`). A task
        // is listed more than once (with its records, then in the hierarchy without them), so
        // tasks are told apart by id.
        val foreignRecord = Regex("""^\s*\* Hist\s+#\d+: ActivityRecord\{\S+ u\d+ \S+/\S+ t(\d+)\b""")
        val ownTasks = mutableSetOf<String>()
        val foreignTasks = mutableSetOf<String>()
        for (line in exec(serial, "shell", "dumpsys", "activity", "activities").lineSequence()) {
            if (record.containsMatchIn(line)) return true
            if (task.containsMatchIn(line)) {
                taskId.find(line)?.let { ownTasks += it.groupValues[1] }
            } else {
                foreignRecord.find(line)?.let { foreignTasks += it.groupValues[1] }
            }
        }
        return (ownTasks - foreignTasks).isNotEmpty()
    }
}

/** One `am start` extra: the flag of its type, its key and its value, as separate, unquoted tokens. */
internal fun extraArguments(extra: IntentExtra): List<String> {
    val (flag, value) =
        when (extra.valueCase) {
            IntentExtra.ValueCase.STRING_VALUE -> "--es" to extra.stringValue
            IntentExtra.ValueCase.BOOL_VALUE -> "--ez" to extra.boolValue.toString()
            IntentExtra.ValueCase.INT_VALUE -> "--ei" to extra.intValue.toString()
            IntentExtra.ValueCase.LONG_VALUE -> "--el" to extra.longValue.toString()
            IntentExtra.ValueCase.FLOAT_VALUE -> "--ef" to extra.floatValue.toString()
            IntentExtra.ValueCase.URI_VALUE -> "--eu" to extra.uriValue
            else -> throw IllegalArgumentException("Intent extra ${extra.key} has no value")
        }
    return listOf(flag, extra.key, value)
}

private val TOP_RESUMED = Regex("topResumedActivity=ActivityRecord\\{\\S+ u\\d+ ([^/\\s]+)/([^\\s}]+)")
private val RESUMED = Regex("mResumedActivity: ActivityRecord\\{\\S+ u\\d+ ([^/\\s]+)/([^\\s}]+)")
