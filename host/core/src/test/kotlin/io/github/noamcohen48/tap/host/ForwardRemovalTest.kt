package io.github.noamcohen48.tap.host

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The ADB server drops a device's forwards when its connection ends, before Tap removes its own. */
class ForwardRemovalTest : DeviceSessionFixture() {
    @Test
    @OptIn(ValidationApi::class)
    fun `a forward that adbd's restart already removed does not quarantine the device`() =
        runBlocking<Unit> {
            openWithState("forward-gone", FakeDeviceState()) { session, adb ->
                session.client.validationTransport().disconnect()
                val base = adb.responder
                adb.responder = { s, command ->
                    when {
                        command.startsWith("forward --remove ") -> Adb.Result(1, "adb: error: listener 'tcp:1' not found")
                        command == "forward --list" -> ok("")
                        else -> base?.invoke(s, command)
                    }
                }
                session.close(timeoutMs = 5_000)
            }
            // The driver connection ended with adbd, so the next attach runs the full recovery.
            assertEquals(JournalState.BROKEN, journalStore().read()?.state)
        }

    @Test
    fun `a forward that is still listed after a failed removal is a failure`() =
        runBlocking<Unit> {
            val removal = "forward --remove tcp:41000" to Adb.Result(1, "adb: error: refused")
            val listed = FakeAdb(mapOf(removal, "forward --list" to ok("$serial tcp:41000 tcp:$DEVICE_PORT")))
            assertFailsWith<AdbCommandException> { listed.removeForward(serial, 41000) }
            val unlistable = FakeAdb(mapOf(removal, "forward --list" to Adb.Result(1, "no server")))
            assertTrue("refused" in assertFailsWith<AdbCommandException> { unlistable.removeForward(serial, 41000) }.message.orEmpty())
            FakeAdb(mapOf(removal, "forward --list" to ok(""))).removeForward(serial, 41000)
        }
}
