package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.AndroidAudioFocus
import io.github.noamcohen48.tap.api.v1.AndroidAudioPlayer
import io.github.noamcohen48.tap.api.v1.AndroidAudioRecorder
import io.github.noamcohen48.tap.api.v1.AndroidLocationRequest
import io.github.noamcohen48.tap.api.v1.AndroidAppOp
import io.github.noamcohen48.tap.api.v1.AndroidSensorListener
import io.github.noamcohen48.tap.api.v1.AndroidWakeLock

/** The audio dump holds three lists, read together. */
data class AppAudio(
    val players: List<AndroidAudioPlayer>,
    val recorders: List<AndroidAudioRecorder>,
    val focus: List<AndroidAudioFocus>,
)

/**
 * What one app uses, from the dumps of the services that hand it out. Layouts follow the AOSP
 * releases linked in .docs/system-controls.md. An entry that cannot be read fails the read, even
 * another app's: skipping it could hide something the app holds.
 */
internal object AppUsageDumps {
    private val wakeLocks = Regex("""Wake Locks: size=(\d+)""")
    private val wakeLock = Regex("""(\S+)\s+'(.*)'(.*) \(uid=(\d+)(.*)\)""")
    private val acquired = Regex(""" ACQ=(\S+)""")

    // API 29 separates the fields with " -- "; later releases with a space.
    private val player =
        Regex("""(?:\(not logged\)\s*)?(?:ID:|AudioPlaybackConfiguration piid:)-?\d+ .*?type:(.+?)(?: --)? u/pid:(\d+)/(\d+)(?: --)? state:(.+?)(?: --)? attr:(.*)""")
    private val playerUsage = Regex("""\busage=(\S+)""")
    private val recorder = Regex("""riid -?\d+; active\? (true|false)""")
    private val recording = Regex("""session:.*?source client=(.+?), dev=.*? -- uid:(\d+) .* -- silenced:(true|false) .*""")
    // The log that ends the recorders: "Audio event log" on API 29 to 31, "Events log" on 34.
    private val recordingLog = Regex("^(?:Events|Audio event) log:")
    private val focusHolder = Regex("""source:.* -- gain: (.+?) -- .*? -- loss: (.+?) -- .*?-- uid: (\d+) .*""")

    private val activeSensors = Regex("""\d+ active connections""")
    private val directSensors = Regex("""\d+ direct connections""")
    private val sensorClient = Regex("""(.*?)\s*\| WakeLockRefCount -?\d+ \| uid (\d+) \|.*""")
    private val sensor = Regex("""(.+) 0x[0-9a-f]+ \| status: .*""")

    private val provider = Regex("""(\S+) provider(?: \[mock])?:""")
    private val registration = Regex("""(\d+)/([\w.]+)(?:\[.*?])?(?:/[0-9A-F]+)?(?: \{[^}]*})?(?: \(COARSE\))? Request\[(.*)](?: \(inactive\))?""")
    private val interval = Regex("""(?:\w+ )?(?:PASSIVE|@([^\s,\]]+)).*""")
    private val record29 = Regex("""UpdateRecord\[(\S+) ([\w.]+)\((\d+) (?:foreground|background)\) Request\[(.*?)](.*)""")
    private val record30 = Regex("""UpdateRecord\[(\S+) \d+/([\w.]+)(?:\[.*?])? (?:\(background\) )?Request\[(.*?)](.*)""")
    private val legacyInterval = Regex("""\s(?:requested|interval)=(\S+)""")

    private val operation = Regex("""([^:;]+): ([^;\s]+)(.*)""")
    private val duration = Regex("""([+-]?)(?:(\d+)d)?(?:(\d+)h)?(?:(\d+)m)?(?:(\d+)s)?(?:(\d+)ms)?""")

    private const val RUNNING_OPS_API = 30

    private fun unknown(section: String): Nothing =
        throw AndroidSystemException("Unrecognized Android $section dump format")

    /** Milliseconds of a `TimeUtils.formatDuration` text, without its sign. */
    internal fun millis(text: String): Long? {
        if (text == "0") return 0
        val parts = duration.matchEntire(text)?.groupValues?.drop(2) ?: return null
        if (parts.all(String::isEmpty)) return null
        val scales = longArrayOf(86_400_000, 3_600_000, 60_000, 1_000, 1)
        return parts.withIndex().sumOf { (index, part) -> if (part.isEmpty()) 0 else part.toLong() * scales[index] }
    }

    /** Whether a `WorkSource{…}` in [text] blames [uid]: directly, or as the first node of a chain. */
    private fun blames(text: String, uid: Int): Boolean {
        val source = text.substringAfter("WorkSource{", "")
        val direct = source.substringBefore("chains=").substringBefore('}').split(',')
            .map { it.trim().substringBefore(' ') }
        val chains = source.split("WorkChain{(").drop(1).map { it.takeWhile(Char::isDigit) }
        return uid.toString() in direct || uid.toString() in chains
    }

    fun wakeLocks(dump: String, uid: Int): List<AndroidWakeLock> {
        val lines = dump.lines().map(String::trim)
        val start = lines.indexOfFirst(wakeLocks::matches)
        if (start < 0) unknown("wake lock")
        val count = wakeLocks.matchEntire(lines[start])!!.groupValues[1].toInt()
        val entries = lines.drop(start + 1).takeWhile(String::isNotEmpty)
        if (entries.size != count) unknown("wake lock")
        return entries.mapNotNull { line ->
            val (_, level, tag, state, owner, rest) = wakeLock.matchEntire(line)?.groupValues ?: unknown("wake lock")
            val held = owner.toInt() == uid
            if (!held && !blames(rest, uid)) return@mapNotNull null
            AndroidWakeLock.newBuilder().setLevel(level).setTag(tag).setOnBehalf(!held)
                .setDisabled(" DISABLED" in state)
                .apply { acquired.find(state)?.let { setHeldMs(millis(it.groupValues[1]) ?: unknown("wake lock time")) } }
                .build()
        }
    }

    fun audio(dump: String, uid: Int): AppAudio {
        val lines = dump.lines().map(String::trim)
        fun section(from: (String) -> Boolean, to: (String) -> Boolean): List<String> {
            val start = lines.indexOfFirst(from)
            if (start < 0) unknown("audio")
            val length = lines.drop(start + 1).indexOfFirst(to)
            if (length < 0) unknown("audio")
            return lines.subList(start + 1, start + 1 + length).filter(String::isNotEmpty)
        }
        val playback = { line: String -> line.startsWith("PlaybackActivityMonitor dump time:") }
        val focus = section({ it.startsWith("Audio Focus stack entries") }, playback)
            .filter { it.startsWith("source:") }
            .mapNotNull { line ->
                val (_, gain, loss, owner) = focusHolder.matchEntire(line)?.groupValues ?: unknown("audio focus")
                if (owner.toInt() != uid) return@mapNotNull null
                AndroidAudioFocus.newBuilder().setGain(gain).apply { if (loss != "none") setLoss(loss) }.build()
            }
        if (lines.none(playback)) unknown("audio")
        val players = section({ it == "players:" }, { it == "ducked players piids:" }).mapNotNull { line ->
            val (_, type, owner, pid, state, attributes) = player.matchEntire(line)?.groupValues ?: unknown("audio player")
            if (owner.toInt() != uid) return@mapNotNull null
            AndroidAudioPlayer.newBuilder().setPid(pid.toInt()).setType(type).setState(state)
                .apply { playerUsage.find(attributes)?.let { setUsage(it.groupValues[1]) } }.build()
        }
        val recordings = section({ it.startsWith("RecordActivityMonitor dump time:") }, { line -> recordingLog.containsMatchIn(line) })
        val recorders = mutableListOf<AndroidAudioRecorder>()
        var active: Boolean? = null
        for (line in recordings) {
            val state = recorder.matchEntire(line)
            when {
                state != null -> active = state.groupValues[1] == "true"
                // Android knows no owner until a recorder first starts.
                line == "no config" -> active = null
                else -> {
                    val (_, source, owner, silenced) = recording.matchEntire(line)?.groupValues ?: unknown("audio recorder")
                    val running = active ?: unknown("audio recorder")
                    active = null
                    if (owner.toInt() == uid) {
                        recorders += AndroidAudioRecorder.newBuilder().setActive(running).setSource(source)
                            .setSilenced(silenced == "true").build()
                    }
                }
            }
        }
        return AppAudio(players, recorders, focus)
    }

    fun sensors(dump: String, uid: Int): List<AndroidSensorListener> {
        val lines = dump.lines().map(String::trim)
        val start = lines.indexOfFirst(activeSensors::matches)
        val end = lines.indexOfFirst(directSensors::matches)
        if (start < 0 || end < start) unknown("sensor")
        val listeners = mutableListOf<AndroidSensorListener>()
        var connections = 0
        var owner: Pair<String, Int>? = null
        for (line in lines.subList(start + 1, end)) {
            if (line.startsWith("Connection Number:")) {
                owner = null
                continue
            }
            val client = sensorClient.matchEntire(line)
            if (client != null) {
                connections++
                owner = client.groupValues[1] to client.groupValues[2].toInt()
            } else if ("| status:" in line) {
                val name = sensor.matchEntire(line)?.groupValues?.get(1) ?: unknown("sensor")
                val (listener, listenerUid) = owner ?: unknown("sensor")
                if (listenerUid == uid) listeners += AndroidSensorListener.newBuilder().setSensor(name).setListener(listener).build()
            }
        }
        if (connections != lines[start].substringBefore(' ').toInt()) unknown("sensor")
        return listeners
    }

    fun locations(dump: String, pkg: String, uid: Int): List<AndroidLocationRequest> {
        val lines = dump.lines()
        val legacy = lines.indexOfFirst { it.trim() == "Active Records by Provider:" }
        if (legacy >= 0) return legacyLocations(nested(lines, legacy), pkg, uid)
        val start = lines.indexOfFirst { it.trim() == "Location Providers:" }
        if (start < 0 || lines.none { it.trim() == "Location Manager State:" }) unknown("location")
        val section = nested(lines, start)
        if (section.none { provider.matches(it.trim()) }) unknown("location")
        val requests = mutableListOf<AndroidLocationRequest>()
        var current: String? = null
        for ((index, raw) in section.withIndex()) {
            provider.matchEntire(raw.trim())?.let { current = it.groupValues[1] }
            if (raw.trim() != "listeners:") continue
            for (line in nested(section, index).map(String::trim).filter(String::isNotEmpty)) {
                val (_, owner, requester, request) = registration.matchEntire(line)?.groupValues ?: unknown("location request")
                val own = owner.toInt() == uid && requester == pkg
                if (!own && !blames(request, uid)) continue
                val every = interval.matchEntire(request)?.groupValues?.get(1) ?: unknown("location request")
                requests += AndroidLocationRequest.newBuilder().setProvider(current ?: unknown("location"))
                    .setActive(!line.endsWith(" (inactive)")).setOnBehalf(!own).setRequesterPackage(requester)
                    .apply { if (every.isNotEmpty()) setIntervalMs(millis(every) ?: unknown("location interval")) }
                    .build()
            }
        }
        return requests
    }

    /** API 29 and 30. The second prints the caller's pid, so only its package names it. */
    private fun legacyLocations(section: List<String>, pkg: String, uid: Int): List<AndroidLocationRequest> =
        section.map(String::trim).filter { it.isNotEmpty() && !it.endsWith(':') }.mapNotNull { line ->
            val api29 = record29.matchEntire(line)?.groupValues
            val api30 = if (api29 == null) record30.matchEntire(line)?.groupValues ?: unknown("location request") else null
            val name = (api29 ?: api30!!)[1]
            val requester = (api29 ?: api30!!)[2]
            val (request, source) = (api29 ?: api30!!).takeLast(2)
            val own = requester == pkg && (api29 == null || api29[3].toInt() == uid)
            if (!own && !blames(source, uid)) return@mapNotNull null
            val every = legacyInterval.find(request)?.groupValues?.get(1)
            AndroidLocationRequest.newBuilder().setProvider(name).setOnBehalf(!own).setRequesterPackage(requester)
                .apply { if (every != null && name != "passive") setIntervalMs(millis(every) ?: unknown("location interval")) }
                .build()
        }

    /** The lines under [header] that are indented further than it. */
    private fun nested(lines: List<String>, header: Int): List<String> {
        fun indent(line: String) = line.length - line.trimStart().length
        return lines.drop(header + 1).takeWhile { it.isBlank() || indent(it) > indent(lines[header]) }
    }

    /**
     * `appops get`: the uid's modes, then the package's own entries. A uid mode overrides the
     * package's, and only package entries carry a history, so one operation is one record.
     * API 29 prints a running operation like a finished one, so there [api] leaves it unsaid.
     */
    fun operations(output: String, api: Int): List<AndroidAppOp> {
        val lines = output.lines().map(String::trim).filter(String::isNotEmpty)
        if (lines.isEmpty()) unknown("app operation")
        if (lines.first() == "No operations.") return emptyList()
        val operations = linkedMapOf<String, AndroidAppOp.Builder>()
        for (line in lines) {
            val (_, name, mode, history) = operation.matchEntire(line.removePrefix("Uid mode: "))?.groupValues
                ?: unknown("app operation")
            val entry = operations.getOrPut(name) { AndroidAppOp.newBuilder().setName(name).setMode(mode).apply { if (api >= RUNNING_OPS_API) running = false } }
            if (" (running)" in history) entry.running = true
            fun time(field: String): Long? =
                Regex("""; $field=([^;\s]+)""").find(history)?.let { millis(it.groupValues[1]) ?: unknown("app operation time") }
            time("time")?.let(entry::setLastAccessAgoMs)
            time("rejectTime")?.let(entry::setLastRejectAgoMs)
            time("duration")?.let(entry::setLastDurationMs)
        }
        return operations.values.map { it.build() }
    }
}

private operator fun <T> List<T>.component6(): T = get(5)
