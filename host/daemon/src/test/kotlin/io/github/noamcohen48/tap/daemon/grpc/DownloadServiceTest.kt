package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.CallOutcome
import io.github.noamcohen48.tap.api.v1.DumpHeapRequest
import io.github.noamcohen48.tap.api.v1.DumpHeapResponse
import io.github.noamcohen48.tap.host.Adb
import io.github.noamcohen48.tap.host.HeapDumpException
import io.github.noamcohen48.tap.host.HeapDumpFile
import io.grpc.Status
import io.grpc.StatusException
import java.nio.file.Files
import kotlin.io.path.listDirectoryEntries
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking

/** A file the daemon takes from the device and streams to the client; a heap dump stands for all of them. */
class DownloadServiceTest {
    private val stateDir = Files.createTempDirectory("tap-download")

    private suspend fun AttachedHarness.dump(): List<DumpHeapResponse> =
        devices
            .dumpHeap(
                DumpHeapRequest
                    .newBuilder()
                    .setClientConnectionId(connectionId)
                    .setAttachedDeviceId(attached.id)
                    .setPackageName("com.shop")
                    .build(),
            ).toList()

    @Test
    fun `a file arrives whole, in parts, and leaves nothing behind`() =
        runBlocking<Unit> {
            val bytes = Random(1).nextBytes(PULL_CHUNK_BYTES * 2 + 7)
            AttachedHarness.with(Adb("fake-adb"), stateDir = stateDir, heap = { target ->
                Files.write(target, bytes)
                HeapDumpFile(pid = 7, startedNs = 1, finishedNs = 2, sizeBytes = bytes.size.toLong())
            }) {
                val parts = dump()
                assertContentEquals(bytes, parts.dropLast(1).fold(ByteArray(0)) { all, part -> all + part.chunk.toByteArray() })
                assertEquals(bytes.size.toLong(), parts.last().result.sizeBytes)
                assertTrue(stateDir.resolve("uploads").listDirectoryEntries().isEmpty())
            }
        }

    @Test
    fun `a failure before the first part is a status that says what it did`() =
        runBlocking<Unit> {
            AttachedHarness.with(Adb("fake-adb"), stateDir = stateDir, heap = { throw HeapDumpException("not debuggable") }) {
                val failed = assertFailsWith<StatusException> { dump() }
                assertEquals(Status.Code.FAILED_PRECONDITION, failed.status.code, failed.message)
                assertEquals(CallOutcome.CALL_OUTCOME_UNKNOWN, failed.trailers!!.get(FAILURE_TRAILER)!!.outcome)
                assertTrue(stateDir.resolve("uploads").listDirectoryEntries().isEmpty())
            }
        }
}
