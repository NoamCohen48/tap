package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.AndroidActivity
import io.github.noamcohen48.tap.api.v1.AndroidAlarm
import io.github.noamcohen48.tap.api.v1.AndroidAlarmType
import io.github.noamcohen48.tap.api.v1.AndroidComponent
import io.github.noamcohen48.tap.api.v1.AndroidExitReason
import io.github.noamcohen48.tap.api.v1.AndroidJob
import io.github.noamcohen48.tap.api.v1.AndroidJobState
import io.github.noamcohen48.tap.api.v1.AndroidService
import io.github.noamcohen48.tap.api.v1.AndroidTask

/** A bounded system-server read was refused or did not match a known Android format. */
class AndroidSystemException(message: String) : TapHostException(message)

internal val androidPackage = Regex("""[A-Za-z_][A-Za-z0-9_]*(?:\.[A-Za-z_][A-Za-z0-9_]*)*""")
internal val androidClass = Regex("""\.?[A-Za-z_$][A-Za-z0-9_$]*(?:\.[A-Za-z_$][A-Za-z0-9_$]*)*""")

internal fun androidComponent(flattened: String): AndroidComponent? {
    val pkg = flattened.substringBefore('/')
    val cls = flattened.substringAfter('/', "")
    if (!androidPackage.matches(pkg) || !androidClass.matches(cls)) return null
    return AndroidComponent.newBuilder()
        .setPackageName(pkg)
        .setClassName(if (cls.startsWith(".")) pkg + cls else cls)
        .build()
}

/** Structure follows the AOSP releases linked in .docs/system-controls.md. */
internal object AndroidSystemDumps {
    private val display = Regex("""Display #(\d+) \(activities from top to bottom\):""")
    private val task = Regex("""(?:Task id #|\* Task\{\S+ #)(\d+).*""")
    private val activity = Regex("""\*?\s*Hist\s*#\d+: ActivityRecord\{\S+ u(\d+) (\S+) t(\d+)(?:\s[^}]*)?}.*""")
    private val service = Regex("""\* ServiceRecord\{\S+ u(\d+) (\S+?)(?:\s[^}]*)?}.*""")
    private val activeServices = Regex("""User \d+ active services:""")
    private val jobHeader = Regex("""Registered (\d+) jobs:""")
    private val job = Regex("""JOB (#|(.+):)(\S+?)/(\d+): .*""")
    private val alarm = Regex("""\S+ #\d+: Alarm\{(\S+) type (\d+) (?:when |origWhen )(-?\d+)(?: whenElapsed (-?\d+))? (\S+)}.*""")
    private val alarmRow = Regex("""(?:RTC(?:_WAKEUP)?|ELAPSED(?:_REALTIME)?(?:_WAKEUP)?|UNKNOWN) #\d+:.*""")
    private val timestamp = Regex("""(?:^|\s)timestamp=(\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\.\d{3})(?:\s|$)""")
    private val reason = Regex("""(?:^|\s)reason=(\d+) \(([^)]*)\)""")
    private val exit = Regex("""ApplicationExitInfo #?\d+:""")

    private fun unknown(section: String): Nothing =
        throw AndroidSystemException("Unrecognized Android $section dump format")

    private fun field(lines: List<String>, name: String): String? {
        val pattern = Regex("""(?:^|\s)${Regex.escape(name)}=(\S+)""")
        return lines.firstNotNullOfOrNull { pattern.find(it)?.groupValues?.get(1) }
    }

    fun activities(dump: String): List<AndroidTask> {
        if (dump.lineSequence().none { it.trim() == "ACTIVITY MANAGER ACTIVITIES (dumpsys activity activities)" }) {
            unknown("activity")
        }
        val tasks = linkedMapOf<Pair<Int, Int>, AndroidTask.Builder>()
        var displayId: Int? = null
        var sawDisplay = false
        var current: AndroidActivity.Builder? = null
        var currentTask: AndroidTask.Builder? = null
        fun finishActivity() {
            current?.let {
                if (it.state.isEmpty()) unknown("activity")
                currentTask?.addActivities(it)
            }
            current = null
        }
        for (raw in dump.lineSequence()) {
            val line = raw.trim()
            display.matchEntire(line)?.let {
                finishActivity()
                displayId = it.groupValues[1].toInt()
                sawDisplay = true
            }
            if (line.startsWith("Activities waiting to ") || line.startsWith("Resumed activities") ||
                line.startsWith("topDisplayFocused")
            ) {
                finishActivity()
                displayId = null
            }
            val screen = displayId ?: continue
            task.matchEntire(line)?.let {
                finishActivity()
                val id = it.groupValues[1].toInt()
                tasks.getOrPut(screen to id) { AndroidTask.newBuilder().setDisplayId(screen).setTaskId(id) }
            }
            if (line.startsWith("* Hist") || line.startsWith("Hist")) {
                finishActivity()
                val (_, user, flattened, id) = activity.matchEntire(line)?.groupValues ?: unknown("activity")
                val component = androidComponent(flattened) ?: unknown("activity")
                val parent = tasks[screen to id.toInt()] ?: unknown("activity task")
                currentTask = parent
                current = AndroidActivity.newBuilder().setComponent(component).setUserId(user.toInt())
            } else if (line.startsWith('*') && "ActivityRecord{" in line) {
                unknown("activity")
            } else if (line.startsWith("state=")) {
                current?.state = line.substringAfter('=').substringBefore(' ')
            }
        }
        finishActivity()
        if (!sawDisplay && dump.lineSequence().none { it.trim() == "(nothing)" }) unknown("activity")
        return tasks.values.map { it.build() }
    }

    fun services(dump: String, pkg: String): List<AndroidService> {
        val lines = dump.lines().map(String::trim)
        if ("ACTIVITY MANAGER SERVICES (dumpsys activity services)" !in lines) unknown("services")
        if (lines.none { activeServices.matches(it) || it == "(nothing)" ||
                it in setOf("Pending services:", "Restarting services:", "Destroying services:", "Connection bindings to services:") ||
                (it.startsWith("User ") && (it.endsWith(" delayed start services:") || it.endsWith(" starting in background:")))
            }
        ) unknown("services")
        val records = mutableListOf<AndroidService.Builder>()
        var active = false
        for (raw in dump.lineSequence()) {
            val line = raw.trim()
            if (activeServices.matches(line)) active = true
            else if (active && raw.length - raw.trimStart().length <= 2 && !line.startsWith("* ") && line.isNotEmpty()) active = false
            if (active && line.startsWith("* ")) {
                val (_, user, flattened) = service.matchEntire(line)?.groupValues ?: unknown("services")
                val component = androidComponent(flattened) ?: unknown("services")
                records += AndroidService.newBuilder().setComponent(component).setUserId(user.toInt())
            }
            if (active && line.startsWith("isForeground=")) {
                records.lastOrNull()?.foreground = field(listOf(line), "isForeground")?.toBooleanStrictOrNull()
                    ?: unknown("service foreground")
            }
        }
        return records.filter { it.component.packageName == pkg }.map { it.build() }
    }

    fun jobs(dump: String, pkg: String): List<AndroidJob> {
        val lines = dump.lines().map(String::trim)
        val start = lines.indexOfFirst(jobHeader::matches)
        if (start < 0 || "Pending queue:" !in lines) unknown("jobs")
        val count = jobHeader.matchEntire(lines[start])!!.groupValues[1].toInt()
        val first = lines.getOrNull(start + 1)
        if (count > 0 && first?.startsWith("JOB ") != true && first !in setOf("None", "None.")) unknown("jobs")
        val jobs = mutableListOf<AndroidJob>()
        var index = start + 1
        while (index < lines.size && (lines[index].isBlank() || lines[index].startsWith("JOB ") ||
                lines[index] in setOf("None", "None."))) {
            if (!lines[index].startsWith("JOB ")) {
                index++
                continue
            }
            val (_, _, namespace, _, id) = job.matchEntire(lines[index])?.groupValues ?: unknown("job")
            val end = (index + 1 until lines.size).firstOrNull {
                lines[it].startsWith("JOB ") || lines[it].isBlank()
            } ?: unknown("jobs")
            val body = lines.subList(index + 1, end)
            index = end
            // API 29 prints the identities of filtered-out jobs without their bodies.
            if (body.isEmpty()) continue
            val source = body.firstOrNull { it.startsWith("Source:") } ?: unknown("job source")
            val component = body.firstOrNull { it.startsWith("Service: ") }
                ?.substringAfter("Service: ")?.removePrefix("ComponentInfo{")?.removeSuffix("}")
                ?.let(::androidComponent) ?: unknown("job service")
            if (field(listOf(source), "pkg") != pkg && component.packageName != pkg) continue
            val ready = body.firstOrNull { it.startsWith("Ready: ") } ?: unknown("job state")
            val state = when {
                "!active=false" in ready -> AndroidJobState.ANDROID_JOB_STATE_RUNNING
                "!pending=false" in ready -> AndroidJobState.ANDROID_JOB_STATE_PENDING
                ready.startsWith("Ready: true ") -> AndroidJobState.ANDROID_JOB_STATE_READY
                ready.startsWith("Ready: false ") -> AndroidJobState.ANDROID_JOB_STATE_WAITING
                else -> unknown("job state")
            }
            fun constraints(name: String): List<String> =
                (body.firstOrNull { it.startsWith("$name constraints:") } ?: unknown("job constraints"))
                    .substringAfter(':').substringBefore('[').trim().split(' ').filter(String::isNotEmpty)
            jobs += AndroidJob.newBuilder().setJobId(id.toInt()).setService(component)
                .setSourceUserId(field(listOf(source), "user")?.toIntOrNull() ?: unknown("job source"))
                .setState(state).addAllRequiredConstraints(constraints("Required"))
                .addAllSatisfiedConstraints(constraints("Satisfied"))
                .apply { if (namespace.isNotEmpty()) setNamespace(namespace) }.build()
        }
        return jobs
    }

    fun alarms(dump: String, pkg: String): List<AndroidAlarm> {
        val lines = dump.lines().map(String::trim)
        if ("Current Alarm Manager state:" !in lines || lines.none { it.startsWith("Pending alarms per uid:") }) {
            unknown("alarm")
        }
        val pending = lines.singleOrNull { it.startsWith("Pending alarms per uid:") } ?: unknown("alarm")
        if (!pending.startsWith("Pending alarms per uid: [") || !pending.endsWith(']')) unknown("alarm")
        val result = linkedMapOf<String, AndroidAlarm>()
        var recognized = 0
        for ((i, line) in lines.withIndex()) {
            if (!alarmRow.matches(line)) continue
            val (_, token, type, trigger, elapsed) = alarm.matchEntire(line)?.groupValues ?: unknown("alarm")
            recognized++
            val owner = line.substringBeforeLast('}').substringAfterLast(' ')
            if (owner != pkg) continue
            val details = lines.subList(i + 1, minOf(i + 12, lines.size)).takeWhile { !alarmRow.matches(it) && it.isNotBlank() }
            val repeat = field(details, "repeatInterval")?.toLongOrNull() ?: unknown("alarm interval")
            val alarmType = AndroidAlarmType.forNumber(type.toInt() + 1) ?: unknown("alarm type")
            result[token] = AndroidAlarm.newBuilder().setType(alarmType).setOriginalTriggerMs(trigger.toLong())
                .setRepeatIntervalMs(repeat).apply { elapsed.toLongOrNull()?.let { setTriggerElapsedMs(it) } }.build()
        }
        if (recognized == 0 && pending != "Pending alarms per uid: []") unknown("alarm")
        return result.values.toList()
    }

    fun exits(dump: String): List<AndroidExitReason> {
        val lines = dump.lines().map(String::trim)
        if ("ACTIVITY MANAGER PROCESS EXIT INFO (dumpsys activity exit-info)" !in lines ||
            lines.none { it.startsWith("Last Timestamp of Persistence Into Persistent Storage:") }
        ) unknown("exit history")
        val indices = lines.indices.filter { lines[it].startsWith("ApplicationExitInfo") }
        if (indices.isEmpty() && lines.drop(2).any {
                it.isNotBlank() && !it.startsWith("package: ") && !it.startsWith("Historical Process Exit for ")
            }
        ) unknown("exit history")
        return indices.mapIndexed { position, start ->
            if (!exit.matches(lines[start])) unknown("exit record")
            val body = lines.subList(start + 1, indices.getOrNull(position + 1) ?: lines.size)
                .takeWhile { !it.startsWith("Historical Process Exit") && !it.startsWith("description=") }
            val date = body.firstNotNullOfOrNull { timestamp.find(it)?.groupValues?.get(1) } ?: unknown("exit timestamp")
            val (_, code, description) = body.firstNotNullOfOrNull(reason::find)?.groupValues ?: unknown("exit reason")
            fun number(name: String): Int = field(body, name)?.toIntOrNull() ?: unknown("exit $name")
            AndroidExitReason.newBuilder().setTimestamp(date).setReasonCode(code.toInt()).setReason(description)
                .setPid(number("pid")).setUserId(number("user")).setStatus(number("status"))
                .setProcessName(field(body, "process") ?: unknown("exit process"))
                .apply { field(body, "subreason")?.toIntOrNull()?.let { setSubreasonCode(it) } }.build()
        }
    }
}
