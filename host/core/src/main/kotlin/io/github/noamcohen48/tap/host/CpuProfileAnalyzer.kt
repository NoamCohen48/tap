package io.github.noamcohen48.tap.host

import com.google.protobuf.CodedInputStream
import com.google.protobuf.WireFormat
import io.github.noamcohen48.tap.api.v1.AnalyzeCpuProfileResponse
import io.github.noamcohen48.tap.api.v1.CpuProfileFunction
import io.github.noamcohen48.tap.api.v1.CpuProfileHeader
import io.github.noamcohen48.tap.api.v1.CpuProfileStack
import io.github.noamcohen48.tap.api.v1.CpuProfileThread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/**
 * Reports on simpleperf profiles (`perf.data`): a host simpleperf ([binary],
 * `tap start --simpleperf`) symbolises the uploaded file into its sample report, which is summed
 * per function, thread and call stack here. [convert] is replaced in tests.
 */
class CpuProfileAnalyzer(
    private val binary: String,
    private val convert: (binary: String, profile: Path, mapping: Path?, report: Path) -> Unit = Simpleperf::reportSample,
    private val versionOf: (binary: String) -> String = Simpleperf::version,
) {
    @Volatile private var version: String? = null

    /** The version `simpleperf --version` names, read once per server. */
    fun version(): String = version ?: versionOf(binary).also { version = it }

    suspend fun analyze(
        profile: Path,
        header: CpuProfileHeader,
        timeoutMs: Long,
        mapping: Path? = null,
    ): AnalyzeCpuProfileResponse =
        try {
            withTimeout(timeoutMs) {
                runInterruptible(Dispatchers.IO) {
                    val version = version()
                    val report = Files.createTempFile(profile.toAbsolutePath().parent, "simpleperf", ".report")
                    try {
                        convert(binary, profile, mapping, report)
                        val samples = Files.newInputStream(report).buffered(1 shl 16).use(SimpleperfReport::read)
                        summarise(samples, header).setSimpleperfVersion(version).build()
                    } finally {
                        Files.deleteIfExists(report)
                    }
                }
            }
        } catch (e: TimeoutCancellationException) {
            throw AnalysisTimeoutException("The CPU profile analysis did not finish within $timeoutMs ms", timeoutMs)
        }.also { response ->
            if (response.serializedSize > AnalysisLimits.MAX_RESPONSE_BYTES) {
                throw AnalysisResultTooLargeException(
                    "The report is ${response.serializedSize} bytes, more than ${AnalysisLimits.MAX_RESPONSE_BYTES}: " +
                        "ask for the main thread only, or without stacks",
                )
            }
        }

    /** Sums the samples of one event over functions, threads and, when asked for, stacks. */
    private fun summarise(
        report: SimpleperfReport,
        header: CpuProfileHeader,
    ): AnalyzeCpuProfileResponse.Builder {
        val event =
            if (header.event.isEmpty()) {
                0
            } else {
                report.eventTypes.indexOf(header.event).also {
                    if (it < 0) throw AnalysisInputException("The profile has no event ${header.event}; it recorded ${report.eventTypes.joinToString()}")
                }
            }
        val threads = mutableMapOf<Int, Sum>()
        val functions = LinkedHashMap<Function, FunctionSum>()
        val stacks = LinkedHashMap<Pair<Int, List<Function>>, Sum>()
        val total = Sum()
        for ((key, sum) in report.stacks) {
            val thread = report.threads[key.threadId]
            if (key.event != event || (header.mainThreadOnly && thread?.processId != key.threadId)) continue
            // Frames of one file without a symbol are one function with an empty name.
            val frames =
                key.frames.map { (file, symbol) ->
                    val found = report.files[file]
                    Function(found?.symbols?.getOrNull(symbol).orEmpty(), found?.path.orEmpty())
                }
            total.add(sum)
            threads.getOrPut(key.threadId, ::Sum).add(sum)
            frames.firstOrNull()?.let { functions.getOrPut(it, ::FunctionSum).self.add(sum) }
            // A recursive function is on the stack once.
            frames.toSet().forEach { functions.getOrPut(it, ::FunctionSum).total.add(sum) }
            if (header.stacks) stacks.getOrPut(key.threadId to frames, ::Sum).add(sum)
        }
        val ordered =
            functions.entries.sortedWith(
                compareByDescending<Map.Entry<Function, FunctionSum>> { it.value.self.events }
                    .thenByDescending { it.value.total.events }
                    .thenBy { it.key.name },
            )
        val response = AnalyzeCpuProfileResponse.newBuilder()
        ordered.forEach { (function, sum) ->
            response.addFunctions(
                CpuProfileFunction
                    .newBuilder()
                    .setName(function.name)
                    .setFile(function.file)
                    .setSelfSamples(sum.self.samples)
                    .setSelfEventCount(sum.self.events)
                    .setTotalSamples(sum.total.samples)
                    .setTotalEventCount(sum.total.events),
            )
        }
        threads.entries.sortedByDescending { it.value.events }.forEach { (id, sum) ->
            val thread = report.threads[id]
            response.addThreads(
                CpuProfileThread
                    .newBuilder()
                    .setThreadId(id)
                    .setProcessId(thread?.processId ?: 0)
                    .setName(thread?.name.orEmpty())
                    .setSamples(sum.samples)
                    .setEventCount(sum.events),
            )
        }
        val index = ordered.withIndex().associate { (i, entry) -> entry.key to i }
        stacks.entries.sortedByDescending { it.value.events }.forEach { (key, sum) ->
            response.addStacks(
                CpuProfileStack
                    .newBuilder()
                    .setThreadId(key.first)
                    .addAllFunctions(key.second.map(index::getValue))
                    .setSamples(sum.samples)
                    .setEventCount(sum.events),
            )
        }
        return response
            .addAllEvents(report.eventTypes)
            .setEvent(report.eventTypes.getOrElse(event) { "" })
            .setSamples(total.samples)
            .setEventCount(total.events)
            .setLostSamples(report.lostSamples)
            .setPackageName(report.packageName)
            .apply { report.androidSdkVersion.toIntOrNull()?.let(::setAndroidApi) }
    }

    private data class Function(
        val name: String,
        val file: String,
    )

    private class FunctionSum {
        val self = Sum()
        val total = Sum()
    }
}

/** Samples and the events they stand for (for `cpu-clock`, nanoseconds on a CPU). */
internal class Sum {
    var samples = 0L
        private set
    var events = 0L
        private set

    fun add(
        samples: Long,
        events: Long,
    ) {
        this.samples += samples
        this.events += events
    }

    fun add(other: Sum) = add(other.samples, other.events)
}

/**
 * What `simpleperf report-sample --protobuf --show-callchain` wrote, with equal call stacks
 * summed while reading. The file is `SIMPLEPERF`, a little-endian 16-bit version (1), then
 * `Record` messages, each after its little-endian 32-bit size, ended by size 0. The messages
 * (`cmd_report_sample.proto` in AOSP `system/extras/simpleperf`) are read with protobuf's wire
 * codec; the field numbers were checked against that file and a report of build 13464643.
 */
internal class SimpleperfReport private constructor() {
    class Thread(
        val processId: Int,
        val name: String,
    )

    class SymbolFile(
        val path: String,
        val symbols: List<String>,
    )

    /** [frames] are (file id, symbol id) pairs from the innermost; symbol -1 is unknown. */
    data class StackKey(
        val threadId: Int,
        val event: Int,
        val frames: List<Pair<Int, Int>>,
    )

    val stacks = LinkedHashMap<StackKey, Sum>()
    val files = mutableMapOf<Int, SymbolFile>()
    val threads = mutableMapOf<Int, Thread>()
    val eventTypes = mutableListOf<String>()
    var packageName = ""
        private set
    var androidSdkVersion = ""
        private set
    var lostSamples = 0L
        private set

    private fun record(bytes: ByteArray) =
        bytes.fields { field, tag, input ->
            when (field) {
                RECORD_SAMPLE -> sample(input.readByteArray())
                RECORD_LOST -> input.readByteArray().fields { f, t, i -> if (f == 2) lostSamples = i.readInt64() else i.skipField(t) }
                RECORD_FILE -> file(input.readByteArray())
                RECORD_THREAD -> thread(input.readByteArray())
                RECORD_META -> meta(input.readByteArray())
                else -> input.skipField(tag)
            }
        }

    private fun sample(bytes: ByteArray) {
        var thread = 0
        var events = 0L
        var type = 0
        val frames = mutableListOf<Pair<Int, Int>>()
        bytes.fields { field, tag, input ->
            when (field) {
                2 -> thread = input.readInt32()
                3 -> {
                    var file = 0
                    var symbol = -1
                    input.readByteArray().fields { f, t, i ->
                        when (f) {
                            2 -> file = i.readUInt32()
                            3 -> symbol = i.readInt32()
                            else -> i.skipField(t)
                        }
                    }
                    frames += file to symbol
                }
                4 -> events = input.readUInt64()
                5 -> type = input.readUInt32()
                else -> input.skipField(tag)
            }
        }
        stacks.getOrPut(StackKey(thread, type, frames), ::Sum).add(1, events)
    }

    private fun file(bytes: ByteArray) {
        var id = 0
        var path = ""
        val symbols = mutableListOf<String>()
        bytes.fields { field, tag, input ->
            when (field) {
                1 -> id = input.readUInt32()
                2 -> path = input.readString()
                3 -> symbols += input.readString()
                else -> input.skipField(tag)
            }
        }
        files[id] = SymbolFile(path, symbols)
    }

    private fun thread(bytes: ByteArray) {
        var id = 0
        var process = 0
        var name = ""
        bytes.fields { field, tag, input ->
            when (field) {
                1 -> id = input.readUInt32()
                2 -> process = input.readUInt32()
                3 -> name = input.readString()
                else -> input.skipField(tag)
            }
        }
        threads[id] = Thread(process, name)
    }

    private fun meta(bytes: ByteArray) =
        bytes.fields { field, tag, input ->
            when (field) {
                1 -> eventTypes += input.readString()
                2 -> packageName = input.readString()
                4 -> androidSdkVersion = input.readString()
                else -> input.skipField(tag)
            }
        }

    companion object {
        private const val MAGIC = "SIMPLEPERF"
        private const val VERSION = 1

        private const val RECORD_SAMPLE = 1
        private const val RECORD_LOST = 2
        private const val RECORD_FILE = 3
        private const val RECORD_THREAD = 4
        private const val RECORD_META = 5

        fun read(input: InputStream): SimpleperfReport {
            val data = DataInputStream(input)
            val report = SimpleperfReport()
            try {
                val magic = ByteArray(MAGIC.length).also(data::readFully).toString(Charsets.US_ASCII)
                val version = java.lang.Short.reverseBytes(data.readShort()).toInt()
                if (magic != MAGIC || version != VERSION) {
                    throw AnalysisException("simpleperf wrote a report this Tap does not read (magic $magic, version $version)")
                }
                while (true) {
                    val size = Integer.reverseBytes(data.readInt())
                    if (size == 0) return report
                    if (java.lang.Thread.interrupted()) throw InterruptedException()
                    report.record(ByteArray(size).also(data::readFully))
                }
            } catch (e: EOFException) {
                throw AnalysisException("simpleperf's report is cut short", e)
            }
        }

        /** Hands each field to [read], which reads it or skips its tag. */
        private inline fun ByteArray.fields(read: (field: Int, tag: Int, input: CodedInputStream) -> Unit) {
            val input = CodedInputStream.newInstance(this)
            while (true) {
                val tag = input.readTag()
                if (tag == 0) return
                read(WireFormat.getTagFieldNumber(tag), tag, input)
            }
        }
    }
}

/** The host `simpleperf` of the Android NDK, or the copy inside Android Studio. */
object Simpleperf {
    private const val VERSION_TIMEOUT_SECONDS = 30L

    /** What `simpleperf --version` prints after "Simpleperf version". */
    fun version(binary: String): String {
        val said =
            try {
                run(listOf(binary, "--version"), VERSION_TIMEOUT_SECONDS)
            } catch (e: IOException) {
                throw AnalysisException(
                    "Cannot run simpleperf ($binary): start the server with --simpleperf PATH or TAP_SIMPLEPERF, " +
                        "or put simpleperf on its PATH; the Android NDK has it in simpleperf/bin/<platform>/x86_64 (${e.message})",
                    e,
                )
            }
        if (said.exit != 0) throw AnalysisException("$binary --version exited ${said.exit}: ${said.output.takeLast(2000)}")
        return said.output.substringAfter("Simpleperf version", said.output).trim().lineSequence().firstOrNull().orEmpty().trim()
    }

    fun reportSample(
        binary: String,
        profile: Path,
        mapping: Path?,
        report: Path,
    ) {
        val command =
            listOf(binary, "report-sample", "--protobuf", "--show-callchain", "-i", profile.toString(), "-o", report.toString()) +
                mapping?.let { listOf("--proguard-mapping-file", it.toString()) }.orEmpty()
        val said =
            try {
                run(command, null)
            } catch (e: IOException) {
                throw AnalysisException("Cannot run simpleperf ($binary): ${e.message}", e)
            }
        // simpleperf logs why it refused a file on stderr.
        if (said.exit != 0) throw AnalysisInputException("simpleperf could not read the profile (exit ${said.exit}): ${said.output.takeLast(2000).trim()}")
    }

    private class Said(
        val exit: Int,
        val output: String,
    )

    /** Runs to the end, or until interrupted (the caller's timeout or a cancelled call), which kills it. */
    private fun run(
        command: List<String>,
        timeoutSeconds: Long?,
    ): Said {
        val output = File.createTempFile("tap-simpleperf", ".log")
        try {
            val process = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output).start()
            process.outputStream.close()
            try {
                if (timeoutSeconds == null) {
                    process.waitFor()
                } else if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                    throw AnalysisException("${command.take(2).joinToString(" ")} did not finish within $timeoutSeconds s")
                }
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
            return Said(process.exitValue(), output.readText())
        } finally {
            output.delete()
        }
    }
}
