package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.LaunchReport
import io.github.noamcohen48.tap.api.v1.LaunchReportKind
import io.github.noamcohen48.tap.api.v1.LaunchReportsResponse
import kotlinx.coroutines.delay

/** A launch report the caller asked for cannot be read (no device clock to apply `since` with). */
class LaunchReportsException(
    message: String,
) : TapHostException(message)

/**
 * Android's own launch times from logcat: the activity manager's `Displayed <pkg>/<activity>:
 * +<time>` line (the first frame of a started activity) and its `Fully drawn ...` line (the app
 * called `Activity.reportFullyDrawn()`). ActivityManager logs them up to Android 9,
 * ActivityTaskManager from 10; Android 13+ adds `for user N`, and older releases may append
 * `(total +<time>)`.
 */
object LaunchReportParser {
    /** One line of `logcat -v monotonic`, with the time it was logged on the device's CLOCK_MONOTONIC. */
    data class Parsed(
        val kind: LaunchReportKind,
        val packageName: String,
        val activity: String,
        val durationMs: Long,
        val deviceMonotonicNs: Long,
    )

    private val LINE =
        Regex(
            """^\s*(\d+)\.(\d{3})\s+\d+\s+\d+\s+[VDIWEF]\s+(?:ActivityTaskManager|ActivityManager)\s*:\s+""" +
                """(Displayed|Fully drawn) ([^\s/]+)/(\S+?)(?: for user \d+)?: \+(\S+?)(?: \(total \S+\))?\s*$""",
        )
    private val PART = Regex("""(\d+)(ms|d|h|m|s)""")

    fun parse(line: String): Parsed? {
        val match = LINE.matchEntire(line) ?: return null
        val (seconds, millis, kind, packageName, activity, time) = match.destructured
        val duration = duration(time) ?: return null
        return Parsed(
            if (kind == "Displayed") LaunchReportKind.LAUNCH_REPORT_KIND_DISPLAYED else LaunchReportKind.LAUNCH_REPORT_KIND_FULLY_DRAWN,
            packageName,
            activity,
            duration,
            (seconds.toLong() * 1_000 + millis.toLong()) * 1_000_000,
        )
    }

    /** `TimeUtils.formatDuration` output such as `1s234ms`, `808ms` or `1m2s3ms`, in ms. */
    fun duration(text: String): Long? {
        var rest = text
        var total = 0L
        while (rest.isNotEmpty()) {
            val part = PART.matchAt(rest, 0) ?: return null
            val value = part.groupValues[1].toLong()
            total +=
                when (part.groupValues[2]) {
                    "d" -> value * 86_400_000
                    "h" -> value * 3_600_000
                    "m" -> value * 60_000
                    "s" -> value * 1_000
                    else -> value
                }
            rest = rest.substring(part.value.length)
        }
        return total.takeIf { text.isNotEmpty() }
    }
}

/**
 * Reads [LaunchReportParser] reports of a package from logcat, filtered to those logged at or
 * after a time on the host clock. The device clock is read through [deviceClock] (the driver's
 * `monotonic_ns`, the same CLOCK_MONOTONIC as `logcat -v monotonic`) to map device times onto [now].
 */
class LaunchReports(
    private val adb: Adb,
    private val serial: String,
    private val deviceClock: suspend () -> Long?,
    private val now: () -> Long = MediaClock::nowNs,
    private val pollMs: Long = POLL_MS,
) {
    suspend fun read(
        packageName: String,
        sinceMonotonicNs: Long,
        awaitFullyDrawnMs: Long,
    ): LaunchReportsResponse {
        require(ANDROID_PACKAGE_NAME.matches(packageName)) { "$packageName is not a package name" }
        require(sinceMonotonicNs >= 0) { "since_monotonic_ns must not be negative" }
        require(awaitFullyDrawnMs in 0..MAX_AWAIT_MS) { "await_fully_drawn_ms must be 0 to $MAX_AWAIT_MS" }
        val clock = DeviceClockReadings(deviceClock, now)
        clock.readStart()
        val mapping = clock.mapping()
        if (sinceMonotonicNs > 0 && mapping == null) {
            throw LaunchReportsException("The device clock of $serial cannot be read, so launch reports cannot be limited to a time")
        }
        val deadline = now() + awaitFullyDrawnMs * 1_000_000
        var reports: List<LaunchReportParser.Parsed>
        while (true) {
            reports =
                adb
                    .log.launchLog(serial)
                    .lineSequence()
                    .mapNotNull(LaunchReportParser::parse)
                    .filter { it.packageName == packageName }
                    .filter { mapping == null || sinceMonotonicNs == 0L || it.deviceMonotonicNs - mapping.deviceMinusHostNs >= sinceMonotonicNs }
                    .toList()
            val waiting = awaitFullyDrawnMs > 0 && reports.none { it.kind == LaunchReportKind.LAUNCH_REPORT_KIND_FULLY_DRAWN }
            if (!waiting || now() >= deadline) break
            delay(minOf(pollMs, (deadline - now()) / 1_000_000 + 1))
        }
        return LaunchReportsResponse
            .newBuilder()
            .setClockId(MediaClock.id)
            .addAllReports(
                reports.sortedBy { it.deviceMonotonicNs }.map { report ->
                    LaunchReport
                        .newBuilder()
                        .setKind(report.kind)
                        .setPackageName(report.packageName)
                        .setActivity(report.activity)
                        .setDurationMs(report.durationMs)
                        .setDeviceMonotonicNs(report.deviceMonotonicNs)
                        .apply { mapping?.let { hostMonotonicNs = report.deviceMonotonicNs - it.deviceMinusHostNs } }
                        .build()
                },
            ).apply { mapping?.let { deviceClock = it } }
            .build()
    }

    companion object {
        const val MAX_AWAIT_MS = 120_000L
        const val POLL_MS = 250L
    }
}
