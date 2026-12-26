package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.FailureReason
import io.grpc.Status
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

class AppPrivateDataTest : TapClientFixture() {
    private suspend fun withPrivateApp(block: suspend (App) -> Unit) {
        val connection = client().connect("private-data")
        try {
            tapScope {
                val device = connection.attachDevice("emulator-5554")
                try {
                    block(device.app("com.example.fixture"))
                } finally {
                    device.detach()
                }
            }
        } finally {
            connection.close()
        }
    }

    @Test
    fun `private bytes and WAL bundles stream with owner and overwrite policy`() =
        runBlocking<Unit> {
            withPrivateApp { app ->
                val payload = ByteArray((2 shl 20) + 7) { it.toByte() }
                assertTrue(app.data.capabilities().available)
                fakeAppData.files["files/a"] = payload
                assertContentEquals(payload, app.data.read("files/a"))
                app.data.write("files/a", payload)
                val parts = fakeAppData.uploads.single()
                assertEquals(4, parts.size)
                assertEquals("files/a", parts.first().header.path)
                assertEquals(
                    "conn-1",
                    parts
                        .first()
                        .header.app.clientConnectionId,
                )
                assertFalse(parts.first().header.overwrite)
                assertContentEquals(payload, parts.drop(1).flatMap { it.chunk.toByteArray().toList() }.toByteArray())
                fakeAppData.files["databases/state.db"] = byteArrayOf(1)
                fakeAppData.files["databases/state.db-wal"] = byteArrayOf(2)
                fakeAppData.files["databases/state.db-journal"] = byteArrayOf(3)
                val bundle = app.data.exportDatabase("state.db")
                assertContentEquals(byteArrayOf(2), bundle.wal)
                assertContentEquals(byteArrayOf(3), bundle.journal)
                app.data.importDatabase(bundle, name = "restored.db", overwrite = true)
                val headers =
                    fakeAppData.uploads
                        .last()
                        .filter { it.hasHeader() }
                        .map { it.header }
                assertEquals(
                    listOf("databases/restored.db", "databases/restored.db-wal", "databases/restored.db-journal"),
                    headers.map { it.path },
                )
                assertTrue(headers.all { it.overwrite && it.app.clientConnectionId == "conn-1" })
            }
        }

    @Test
    fun `private downloads reject chunks without a header and incomplete responses`() =
        runBlocking<Unit> {
            withPrivateApp { app ->
                fakeAppData.response = emptyList()
                assertFailsWith<IllegalStateException> { app.data.read("files/a") }
                fakeAppData.response =
                    listOf(
                        io.github.noamcohen48.tap.api.v1.AppDataPart
                            .newBuilder()
                            .setChunk(
                                com.google.protobuf.ByteString
                                    .copyFromUtf8("secret"),
                            ).build(),
                    )
                assertFailsWith<IllegalStateException> { app.data.read("files/a") }
                assertFailsWith<IllegalArgumentException> { app.data.importDatabase(DatabaseBundle("state.db", byteArrayOf())) }
                assertTrue(fakeAppData.uploads.isEmpty())
            }
        }

    @Test
    fun `private data failure maps its stable detail and serial`() {
        val trailers = io.grpc.Metadata()
        trailers.put(
            FAILURE_TRAILER,
            io.github.noamcohen48.tap.api.v1.Failure
                .newBuilder()
                .setReason(
                    FailureReason.FAILURE_REASON_APP_DATA,
                ).setDetail("APP_RUNNING")
                .setSerial("serial")
                .build(),
        )
        val status = Status.FAILED_PRECONDITION.withDescription("private access refused")
        val failure = assertIs<AppDataException>(mapStatus(status, null, status.asRuntimeException(trailers)))
        assertEquals("APP_RUNNING", failure.detail)
        assertEquals("serial", failure.serial)
    }
}
