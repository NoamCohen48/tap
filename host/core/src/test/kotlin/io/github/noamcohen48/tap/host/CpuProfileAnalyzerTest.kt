package io.github.noamcohen48.tap.host

import com.google.protobuf.CodedOutputStream
import io.github.noamcohen48.tap.api.v1.CpuProfileHeader
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.listDirectoryEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CpuProfileAnalyzerTest {
    @TempDir lateinit var dir: Path

    private fun message(write: CodedOutputStream.() -> Unit): ByteArray {
        val bytes = ByteArrayOutputStream()
        CodedOutputStream.newInstance(bytes).apply(write).flush()
        return bytes.toByteArray()
    }

    /** simpleperf's framing around one `Record` per (field, message) pair. */
    private fun report(vararg records: Pair<Int, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()

        fun little(
            size: Int,
            put: ByteBuffer.() -> Unit,
        ) = out.write(ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(put).array())
        out.write("SIMPLEPERF".toByteArray())
        little(2) { putShort(1) }
        for ((field, bytes) in records) {
            val record = message { writeByteArray(field, bytes) }
            little(4) { putInt(record.size) }
            out.write(record)
        }
        little(4) { putInt(0) }
        return out.toByteArray()
    }

    private fun sample(
        thread: Int,
        events: Long,
        type: Int = 0,
        vararg frames: Pair<Int, Int>,
    ) = 1 to
        message {
            writeUInt64(1, 99)
            writeInt32(2, thread)
            for ((file, symbol) in frames) {
                writeByteArray(
                    3,
                    message {
                        writeUInt64(1, 0x1234)
                        writeUInt32(2, file)
                        writeInt32(3, symbol)
                        writeEnum(4, 1)
                    },
                )
            }
            writeUInt64(4, events)
            writeUInt32(5, type)
        }

    private val recorded =
        report(
            5 to
                message {
                    writeString(1, "cpu-clock")
                    writeString(1, "page-faults")
                    writeString(2, "com.shop")
                    writeString(4, "34")
                    writeBool(6, false)
                },
            // main thread 10: total() called by run(), twice, and once with run() recursing
            sample(10, 100, 0, 1 to 0, 1 to 1),
            sample(10, 100, 0, 1 to 0, 1 to 1),
            sample(10, 50, 0, 1 to 1, 1 to 1),
            // worker 11: no symbol
            sample(11, 40, 0, 2 to -1, 1 to 1),
            sample(10, 7, 1, 1 to 0),
            2 to
                message {
                    writeUInt64(1, 5)
                    writeUInt64(2, 3)
                },
            3 to
                message {
                    writeUInt32(1, 1)
                    writeString(2, "base.apk")
                    writeString(3, "com.shop.Cart.total")
                    writeString(3, "com.shop.Cart.run")
                    writeString(4, "mangled")
                },
            3 to
                message {
                    writeUInt32(1, 2)
                    writeString(2, "libx.so")
                },
            4 to
                message {
                    writeUInt32(1, 10)
                    writeUInt32(2, 10)
                    writeString(3, "com.shop")
                },
            4 to
                message {
                    writeUInt32(1, 11)
                    writeUInt32(2, 10)
                    writeString(3, "worker")
                },
        )

    private fun analyzer(report: ByteArray = recorded) =
        CpuProfileAnalyzer("sp", convert = { _, _, _, to -> Files.write(to, report) }, versionOf = { "1.build.7" })

    private fun profile(): Path = Files.write(dir.resolve("perf.data"), byteArrayOf(1))

    private fun header(build: CpuProfileHeader.Builder.() -> Unit = {}) = CpuProfileHeader.newBuilder().apply(build).build()

    @Test
    fun `samples are summed per function, thread and stack`() =
        runBlocking<Unit> {
            val response = analyzer().analyze(profile(), header { stacks = true }, 10_000)
            assertEquals(
                listOf(
                    listOf("com.shop.Cart.total", "base.apk", 2L, 2L, 200L, 200L),
                    listOf("com.shop.Cart.run", "base.apk", 1L, 4L, 50L, 290L),
                    listOf("", "libx.so", 1L, 1L, 40L, 40L),
                ),
                response.functionsList.map { listOf(it.name, it.file, it.selfSamples, it.totalSamples, it.selfEventCount, it.totalEventCount) },
            )
            assertEquals(listOf("com.shop" to 250L, "worker" to 40L), response.threadsList.map { it.name to it.eventCount })
            assertEquals(listOf(listOf(0, 1), listOf(1, 1), listOf(2, 1)), response.stacksList.map { it.functionsList })
            assertEquals(2L, response.stacksList[0].samples)
            assertEquals("cpu-clock" to listOf("cpu-clock", "page-faults"), response.event to response.eventsList.toList())
            assertEquals(listOf(4L, 290L, 3L), listOf(response.samples, response.eventCount, response.lostSamples))
            assertEquals(listOf("com.shop", 34, "1.build.7"), listOf(response.packageName, response.androidApi, response.simpleperfVersion))
            // Only the profile is left: the intermediate report is deleted.
            assertEquals(listOf("perf.data"), dir.listDirectoryEntries().map { it.fileName.toString() })
        }

    @Test
    fun `an API level the profile lacks is absent, not zero`(): Unit =
        runBlocking {
            val unsaid = report(5 to message { writeString(1, "cpu-clock") }, sample(10, 1, 0, 1 to 0), 3 to message { writeUInt32(1, 1) })
            assertEquals(false, analyzer(unsaid).analyze(profile(), header(), 10_000).hasAndroidApi())
        }

    @Test
    fun `the header picks the event and the main thread`() =
        runBlocking<Unit> {
            val main = analyzer().analyze(profile(), header { mainThreadOnly = true }, 10_000)
            assertEquals(listOf(10), main.threadsList.map { it.threadId })
            assertEquals(250L, main.eventCount)
            assertEquals(0, main.stacksCount)
            val faults = analyzer().analyze(profile(), header { event = "page-faults" }, 10_000)
            assertEquals(listOf("page-faults", 7L), listOf(faults.event, faults.eventCount))
            val error = assertFailsWith<AnalysisInputException> { analyzer().analyze(profile(), header { event = "nope" }, 10_000) }
            assertTrue(error.message!!.contains("cpu-clock, page-faults"))
        }

    @Test
    fun `a report cut short or of another format is not guessed at`() =
        runBlocking<Unit> {
            assertFailsWith<AnalysisException> { analyzer(recorded.copyOf(recorded.size - 9)).analyze(profile(), header(), 10_000) }
            val other = recorded.copyOf().also { it[10] = 2 }
            assertTrue(assertFailsWith<AnalysisException> { analyzer(other).analyze(profile(), header(), 10_000) }.message!!.contains("version 2"))
        }

    private fun script(body: String): String =
        Files
            .writeString(dir.resolve("simpleperf"), "#!/bin/sh\n$body\n")
            .also { Files.setPosixFilePermissions(it, PosixFilePermissions.fromString("rwx------")) }
            .toString()

    @Test
    fun `simpleperf's refusal, a missing binary and a timeout are told apart`() =
        runBlocking<Unit> {
            val refuses =
                script(
                    """[ "${'$'}1" = --version ] && { echo "simpleperf I command.cpp:262] Simpleperf version 1.build.7" >&2; exit 0; }
                    |echo "simpleperf E record_file_reader.cpp:428] not a perf file: ${'$'}*" >&2; exit 1
                    """.trimMargin(),
                )
            assertEquals("1.build.7", Simpleperf.version(refuses))
            val mapping = Files.writeString(dir.resolve("mapping.txt"), "a -> b:")
            val refused = assertFailsWith<AnalysisInputException> { CpuProfileAnalyzer(refuses).analyze(profile(), header(), 10_000, mapping) }
            assertTrue(refused.message!!.contains("not a perf file") && refused.message!!.contains("--proguard-mapping-file $mapping"), refused.message)

            val missing = assertFailsWith<AnalysisException> { CpuProfileAnalyzer("/nonexistent/simpleperf").analyze(profile(), header(), 10_000) }
            assertTrue(missing.message!!.contains("--simpleperf"))

            val hangs = CpuProfileAnalyzer(script("exec sleep 30"), versionOf = { "v" })
            val started = System.nanoTime()
            assertFailsWith<AnalysisTimeoutException> { hangs.analyze(profile(), header(), 300) }
            assertTrue(System.nanoTime() - started < 10_000_000_000)
        }
}
