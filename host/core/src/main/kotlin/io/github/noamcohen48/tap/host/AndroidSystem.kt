package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.AndroidComponent
import io.github.noamcohen48.tap.api.v1.AndroidIntent
import io.github.noamcohen48.tap.api.v1.StartIntentActivityResponse
import io.github.noamcohen48.tap.api.v1.AndroidActivityFragments
import io.github.noamcohen48.tap.api.v1.AndroidAlarm
import io.github.noamcohen48.tap.api.v1.AndroidExitReason
import io.github.noamcohen48.tap.api.v1.AndroidJob
import io.github.noamcohen48.tap.api.v1.AndroidService
import io.github.noamcohen48.tap.api.v1.AndroidTask
import io.github.noamcohen48.tap.api.v1.AndroidAppOp
import io.github.noamcohen48.tap.api.v1.AndroidLocationRequest
import io.github.noamcohen48.tap.api.v1.AndroidSensorListener
import io.github.noamcohen48.tap.api.v1.AndroidWakeLock
import io.github.noamcohen48.tap.api.v1.KillBackgroundAppResponse
import io.github.noamcohen48.tap.api.v1.ProcessIdentity
import io.github.noamcohen48.tap.api.v1.StandbyBucket
import io.github.noamcohen48.tap.api.v1.TrimMemoryLevel
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val SYSTEM_DUMP_API = 29
internal const val EXIT_HISTORY_API = 30

/** Typed Android operations for one attached device. */
class AndroidSystem internal constructor(
    private val session: DeviceSession,
    private val adb: Adb,
) {
    private val serial get() = session.serial

    suspend fun activityStack(): List<AndroidTask> =
        dump(SYSTEM_DUMP_API, "activity stack", "activity", "-a", "activities", parse = AndroidSystemDumps::activities)

    /** The AndroidX fragments of [pkg]'s activities, top activity first. */
    suspend fun fragmentStack(pkg: String): List<AndroidActivityFragments> {
        // Android runs a name that matches no activity as an `am` command (`restart`, `kill`). The
        // trailing slash keeps it from ever being one, and leaves out packages that extend this name.
        val component = packageArgument(pkg) + "/"
        return dump(SYSTEM_DUMP_API, "fragment stack", "activity", component) {
            AndroidFragmentDump.activities(it, pkg, apiLevel = session.apiLevel())
        }
    }

    suspend fun services(pkg: String): List<AndroidService> =
        dump(SYSTEM_DUMP_API, "services", "activity", "-a", "services", packageArgument(pkg)) {
            AndroidSystemDumps.services(it, pkg)
        }

    suspend fun jobs(pkg: String): List<AndroidJob> =
        dump(SYSTEM_DUMP_API, "jobs", "jobscheduler", packageArgument(pkg)) {
            AndroidSystemDumps.jobs(it, pkg)
        }

    suspend fun alarms(pkg: String): List<AndroidAlarm> {
        packageArgument(pkg)
        return dump(SYSTEM_DUMP_API, "alarms", "alarm") { AndroidSystemDumps.alarms(it, pkg) }
    }

    suspend fun exitReasons(pkg: String): List<AndroidExitReason> =
        dump(EXIT_HISTORY_API, "exit history", "activity", "exit-info", packageArgument(pkg), parse = AndroidSystemDumps::exits)

    suspend fun listWakeLocks(pkg: String): List<AndroidWakeLock> = appDump(pkg, "wake lock", "power", AppUsageDumps::wakeLocks)

    suspend fun audioUsage(pkg: String): AppAudio = appDump(pkg, "audio", "audio", AppUsageDumps::audio)

    suspend fun listLocationRequests(pkg: String): List<AndroidLocationRequest> =
        appDump(pkg, "location", "location") { dump, uid -> AppUsageDumps.locations(dump, pkg, uid) }

    suspend fun listSensorListeners(pkg: String): List<AndroidSensorListener> =
        appDump(pkg, "sensor", "sensorservice", AppUsageDumps::sensors)

    suspend fun listAppOps(pkg: String): List<AndroidAppOp> {
        packageArgument(pkg)
        session.requireApi(SYSTEM_DUMP_API, "app operations")
        val user = session.guardAdb { adb.privateData.currentUser(serial) }
        packageUid(pkg, user) // A missing package fails the same way as in the other reads.
        val api = session.apiLevel()
        return read(SYSTEM_DUMP_API, "app operations", listOf("cmd", "appops", "get", "--user", user.toString(), pkg)) {
            AppUsageDumps.operations(it, api)
        }
    }

    /** One system dump, read for the uid [pkg] has under the current user. */
    private suspend fun <T> appDump(pkg: String, name: String, service: String, parse: (String, Int) -> T): T {
        packageArgument(pkg)
        session.requireApi(SYSTEM_DUMP_API, name)
        val uid = packageUid(pkg, session.guardAdb { adb.privateData.currentUser(serial) })
        return dump(SYSTEM_DUMP_API, name, service) { parse(it, uid) }
    }

    private val packageUid = Regex("package:(\\S+) uid:(\\d+).*")

    private suspend fun packageUid(pkg: String, user: Int): Int =
        read(SYSTEM_DUMP_API, "package", listOf("pm", "list", "packages", "-U", "--user", user.toString(), pkg)) { output ->
            // The argument filters by substring.
            val uid = output.lineSequence().mapNotNull { packageUid.matchEntire(it.trim()) }
                .firstOrNull { it.groupValues[1] == pkg }?.groupValues?.get(2)?.toInt()
                ?: throw AndroidSystemException("The package is not installed for the current Android user")
            user * 100_000 + uid % 100_000
        }

    private val conditions = Mutex()
    private val processSuffixPattern = Regex("[A-Za-z_][A-Za-z0-9_.]{0,127}")
    private val whitespace = Regex("\\s+")

    suspend fun killBackgroundApp(pkg: String): KillBackgroundAppResponse = mutate {
        val packageName = mutationPackage(pkg)
        val user = adb.privateData.currentUser(serial)
        val before = packageProcesses(user, packageName)
        adb.androidMutation(serial, "background kill", listOf("am", "kill", "--user", user.toString(), packageName))
        var surviving = before
        // ActivityManager requests the kill before the proc entries disappear.
        repeat(10) {
            surviving = surviving.filter { identity ->
                try {
                    adb.processStat(serial, identity.pid, timeoutMs = 500) == Adb.ProcessStat.Live(identity.startToken)
                } catch (_: AdbCommandException) {
                    throw AndroidSystemIndeterminateException(serial)
                } catch (_: AdbTimeoutException) {
                    throw AndroidSystemIndeterminateException(serial)
                }
            }
            if (surviving.isEmpty()) return@mutate killResult(before, surviving)
            delay(100)
        }
        killResult(before, surviving)
    }

    private fun killResult(before: List<ProcessIdentity>, surviving: List<ProcessIdentity>): KillBackgroundAppResponse =
        KillBackgroundAppResponse.newBuilder().addAllObservedBefore(before).addAllStillRunning(surviving).build()

    private suspend fun packageProcesses(user: Int, pkg: String): List<ProcessIdentity> {
        val lines = adb.androidRead(serial, "ps", "-A", "-n", "-o", "UID,PID,NAME").lines()
        if (lines.firstOrNull()?.trim()?.split(whitespace) != listOf("UID", "PID", "NAME")) {
            throw AndroidSystemException("Android did not report package process names")
        }
        return lines.drop(1).filter(String::isNotBlank).mapNotNull {
            val parts = it.trim().split(whitespace, limit = 3)
            val uid = parts.getOrNull(0)?.toIntOrNull() ?: throw AndroidSystemException("Unrecognized Android process table")
            val pid = parts.getOrNull(1)?.toIntOrNull() ?: throw AndroidSystemException("Unrecognized Android process table")
            val name = parts.getOrNull(2) ?: throw AndroidSystemException("Unrecognized Android process table")
            if (uid / 100_000 != user || (name != pkg && !name.startsWith("$pkg:"))) return@mapNotNull null
            val process = adb.processStat(serial, pid, timeoutMs = 500) as? Adb.ProcessStat.Live ?: return@mapNotNull null
            ProcessIdentity.newBuilder().setPid(pid).setStartToken(process.startToken).build()
        }
    }

    suspend fun runJob(pkg: String, id: Int, namespace: String?, force: Boolean): Unit = mutate {
        val packageName = mutationPackage(pkg)
        require(id >= 0) { "job_id must be nonnegative" }
        if (namespace != null) {
            require(namespace.length in 1..128 && namespace.none(Char::isISOControl)) { "Invalid job namespace" }
            session.requireApi(JOB_NAMESPACE_API, "Job namespace")
        }
        val user = adb.privateData.currentUser(serial)
        val args = buildList {
            addAll(listOf("cmd", "jobscheduler", "run", "--user", user.toString()))
            if (force) add("--force")
            if (namespace != null) addAll(listOf("--namespace", namespace))
            add(packageName)
            add(id.toString())
        }
        val result = adb.androidMutation(serial, "job start", args)
        if (result != if (force) "Running job [FORCED]" else "Running job") {
            throw AndroidSystemException("Android did not accept the job start")
        }
    }

    suspend fun setDoze(enabled: Boolean): Unit = mutate {
        conditions.withLock {
            val key = StateKey.ForcedDoze.id
            session.captureBeforeChange(listOf(key)) {
                if (it.value == "other") throw AndroidSystemException("Android already has a forced idle mode that Tap cannot restore")
            }
            session.change(mapOf(key to if (enabled) "deep" else "automatic"))
        }
    }

    suspend fun setStandbyBucket(pkg: String, bucket: StandbyBucket): Unit = mutate {
        val packageName = mutationPackage(pkg)
        session.requireApi(STANDBY_BUCKET_API, "App standby bucket")
        val value = when (bucket) {
            StandbyBucket.STANDBY_BUCKET_ACTIVE -> 10
            StandbyBucket.STANDBY_BUCKET_WORKING_SET -> 20
            StandbyBucket.STANDBY_BUCKET_FREQUENT -> 30
            StandbyBucket.STANDBY_BUCKET_RARE -> 40
            StandbyBucket.STANDBY_BUCKET_RESTRICTED -> {
                session.requireApi(RESTRICTED_BUCKET_API, "Restricted app standby bucket")
                45
            }
            else -> throw IllegalArgumentException("A known standby bucket is required")
        }
        val key = StateKey.AppStandby(adb.privateData.currentUser(serial), packageName).id
        conditions.withLock {
            session.captureBeforeChange(listOf(key)) {
                // Android rejects writes to some system-owned buckets, including EXEMPTED.
                if (it.value !in setOf("10", "20", "30", "40", "45", "50")) {
                    throw AndroidSystemException("Android reported a system-owned standby bucket")
                }
            }
            session.change(mapOf(key to value.toString()))
        }
    }

    suspend fun unplugBattery() = batteryChange(listOf("unplug")) { !it.plugged }

    suspend fun setBatteryLevel(percent: Int) {
        require(percent in 0..100) { "Battery percent must be in 0..100" }
        batteryChange(listOf("set", "level", percent.toString())) { it.percent == percent }
    }

    private suspend fun batteryChange(args: List<String>, holds: (AndroidBatteryState) -> Boolean): Unit = mutate {
        session.batteryControls.withLock {
            if (session.hasCaptured(StateKey.Emulator("capacity").id) || session.hasCaptured(StateKey.Emulator("ac").id)) {
                throw AndroidSystemException("Emulator battery controls already own battery state on this attachment")
            }
            session.captureBeforeChange(listOf(StateKey.AndroidBattery.id)) {
                if (it.value != "live") throw AndroidSystemException("Android battery simulation is already active")
            }
            adb.androidMutation(serial, "battery change", listOf("cmd", "battery") + args)
            val actual = AndroidBatteryState.parse(adb.androidRead(serial, "dumpsys", "battery"))
            if (!actual.simulated || !holds(actual)) throw AndroidSystemException("Android did not apply battery simulation")
        }
    }

    suspend fun sendTrimMemory(pkg: String, suffix: String?, level: TrimMemoryLevel): Unit = mutate {
        val packageName = mutationPackage(pkg)
        require(suffix == null || processSuffixPattern.matches(suffix)) { "Invalid private process suffix" }
        require(level != TrimMemoryLevel.UNRECOGNIZED && level != TrimMemoryLevel.TRIM_MEMORY_LEVEL_UNSPECIFIED) {
            "A known memory trim level is required"
        }
        val name = if (suffix == null) packageName else "$packageName:$suffix"
        adb.androidMutation(
            serial, "memory trim", listOf("am", "send-trim-memory", "--user", "current", name, level.name.removePrefix("TRIM_MEMORY_LEVEL_")),
        )
    }

    suspend fun startActivity(intent: AndroidIntent): StartIntentActivityResponse =
        intentCommand(intent, AndroidIntentCommand.ACTIVITY) { AndroidIntentReplies.activity(it, serial) }

    suspend fun broadcast(intent: AndroidIntent): Int =
        intentCommand(intent, AndroidIntentCommand.BROADCAST, AndroidIntentReplies::broadcast)

    suspend fun startService(intent: AndroidIntent, foreground: Boolean): AndroidComponent =
        intentCommand(intent, if (foreground) AndroidIntentCommand.FOREGROUND_SERVICE else AndroidIntentCommand.SERVICE) {
            AndroidIntentReplies.startService(it, intent.component)
        }

    suspend fun stopService(intent: AndroidIntent): Boolean =
        intentCommand(intent, AndroidIntentCommand.STOP_SERVICE, AndroidIntentReplies::stopService)

    private suspend fun <T> intentCommand(intent: AndroidIntent, operation: AndroidIntentCommand, parse: (Adb.Result) -> T): T {
        val arguments = intent.checkedArguments(operation)
        return mutate { parse(adb.systemShell(serial, arguments, mutation = true)) }
    }

    private suspend fun <T> mutate(action: suspend () -> T): T =
        try {
            session.guardAdb { action() }
        } catch (_: AdbReapUncertainException) {
            // The session already recorded the sticky reap uncertainty.
            throw AndroidSystemIndeterminateException(serial)
        }

    private suspend fun <T> dump(api: Int, name: String, vararg arguments: String, parse: suspend (String) -> T): T =
        read(api, name, listOf("dumpsys") + arguments, parse)

    private suspend fun <T> read(api: Int, name: String, command: List<String>, parse: suspend (String) -> T): T {
        session.requireApi(api, name)
        val result = session.guardAdb { adb.systemShell(serial, command, mutation = false) }
        if (result.exitCode != 0) throw AndroidSystemException("Android refused the $name dump")
        return try {
            parse(result.output)
        } catch (_: NumberFormatException) {
            throw AndroidSystemException("Unrecognized Android $name dump format")
        }
    }
}

internal fun packageArgument(pkg: String): String {
    require(pkg.length in 1..255 && androidPackage.matches(pkg)) { "Invalid Android package name" }
    return pkg
}

private fun mutationPackage(pkg: String): String = packageArgument(pkg).also {
    require(!isDriverPackage(it)) { "This operation cannot target the Tap driver" }
}
