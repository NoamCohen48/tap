package io.github.noamcohen48.tap.host

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A device disappears and another one, or the same one rebooted, appears at its serial. */
class ReplacedDeviceTest : DeviceSessionFixture() {
    private val first = DeviceIdentity(boot(1), "100", "HW1", "a1")

    private fun boot(n: Int) = "00000000-0000-0000-0000-00000000000$n"

    private fun answer(identity: DeviceIdentity) =
        ok("boot=${identity.bootId}\ninit=${identity.initStartedAt}\nserial=${identity.hardwareSerial.orEmpty()}\nandroid=${identity.androidId}")

    /** A device that answers as [identity], with no driver and the settings of [state]. */
    private fun device(
        identity: DeviceIdentity,
        state: FakeDeviceState = FakeDeviceState(mapOf(StateKey.FONT_SCALE to "1.0")),
    ) = FakeAdb(
        mapOf(
            "shell am force-stop $DRIVER_PACKAGE" to ok(""),
            "shell pidof $DRIVER_PACKAGE" to Adb.Result(1, ""),
            "forward --list" to ok(""),
            "shell cat /proc/sys/kernel/random/boot_id" to ok(identity.bootId),
            "shell $DEVICE_IDENTITY_COMMAND" to answer(identity),
        ),
    ).apply { responder = { _, command -> state.answer(command) } }

    private fun left(
        state: JournalState,
        identity: DeviceIdentity? = first,
    ) = SessionJournal(
        state = state,
        serial = serial,
        bootId = first.bootId,
        sessionId = "old",
        generation = 7,
        devicePort = DEVICE_PORT,
        hostPort = 41000,
        quarantineReason = "why".takeIf { state == JournalState.QUARANTINED },
        savedState = listOf(SavedState(StateKey.FONT_SCALE, "1.3")),
        deviceIdentity = identity,
    )

    @Test
    fun `only evidence that a reboot cannot explain makes it another device`() {
        val rebooted = first.copy(bootId = boot(2), initStartedAt = "200")
        assertFalse(first.isAnotherDeviceThan(first))
        assertFalse(rebooted.isAnotherDeviceThan(first))
        assertTrue(rebooted.copy(hardwareSerial = "HW2").isAnotherDeviceThan(first))
        // A factory reset, or an android_id somebody wrote: it is still this phone.
        assertFalse(rebooted.copy(androidId = "b2").isAnotherDeviceThan(first))
        // Emulators share their serial and containers have none: android_id decides.
        for (shared in listOf("EMULATOR36X6X11X0", null)) {
            val was = first.copy(hardwareSerial = shared)
            val now = rebooted.copy(hardwareSerial = shared)
            assertFalse(now.isAnotherDeviceThan(was))
            assertFalse(now.copy(androidId = null).isAnotherDeviceThan(was))
            assertTrue(now.copy(androidId = "b2").isAnotherDeviceThan(was))
            // Containers on one kernel share the boot id, and only the start of Android differs.
            assertTrue(now.copy(bootId = was.bootId, androidId = "b2").isAnotherDeviceThan(was))
            // The same running Android whose android_id was changed meanwhile.
            assertFalse(was.copy(androidId = "b2").isAnotherDeviceThan(was))
        }
    }

    @Test
    fun `identity values that are missing or not real are not compared`() {
        assertEquals(first, parseDeviceIdentity(answer(first).output))
        assertEquals(DeviceIdentity(boot(1)), parseDeviceIdentity("boot=${boot(1)}\ninit=\nserial=unknown\nandroid=null"))
        assertNull(parseDeviceIdentity("boot=\ninit=1\nserial=x\nandroid=a1"))
        assertNull(parseDeviceIdentity("cat: permission denied"))
    }

    @Test
    fun `another device at the serial is usable and gets none of the old session's settings`() =
        runBlocking<Unit> {
            val second = DeviceIdentity(boot(2), "200", "HW2", "b2")
            for (state in listOf(JournalState.QUARANTINED, JournalState.READY, JournalState.BROKEN, JournalState.CLOSED)) {
                val settings = FakeDeviceState(mapOf(StateKey.FONT_SCALE to "1.0"))
                journalStore().write(left(state))
                val adb = device(second, settings)
                val recovered = recoverJournal(adb, serial, second.bootId, journalStore())!!
                assertEquals(JournalState.CLOSED, recovered.state, "$state")
                assertEquals(7, recovered.generation)
                assertNull(recovered.quarantineReason)
                restorePriorState(adb, serial, journalStore(), recovered)
                assertEquals("1.0", settings.values[StateKey.FONT_SCALE], "$state")
            }
        }

    @Test
    fun `the same device after a reboot stays quarantined with its settings`() =
        runBlocking<Unit> {
            val rebooted = first.copy(bootId = boot(2), initStartedAt = "200")
            for (state in listOf(JournalState.QUARANTINED, JournalState.READY)) {
                journalStore().replaceCorruptWith(left(state))
                assertFailsWith<DeviceQuarantinedException> { recoverJournal(device(rebooted), serial, rebooted.bootId, journalStore()) }
                val record = journalStore().read()!!
                assertEquals(JournalState.QUARANTINED, record.state)
                assertEquals(listOf(SavedState(StateKey.FONT_SCALE, "1.3")), record.savedState)
            }
        }

    @Test
    fun `an unproven identity or a process of this host that may still act keeps the quarantine`() =
        runBlocking<Unit> {
            val second = DeviceIdentity(boot(2), "200", "HW2", "b2")
            for (record in listOf(left(JournalState.QUARANTINED, identity = null), left(JournalState.QUARANTINED).copy(hostProcessUncertain = true))) {
                journalStore().replaceCorruptWith(record)
                assertFailsWith<DeviceQuarantinedException> { recoverJournal(device(second), serial, second.bootId, journalStore()) }
                assertEquals(record, journalStore().read())
            }
        }

    @Test
    fun `doctor and unquarantine do not write the old device's settings to another one`() =
        runBlocking<Unit> {
            val root = tempDir.resolve("sessions")
            val second = DeviceIdentity(boot(2), "200", "HW2", "b2")
            val settings = FakeDeviceState(mapOf(StateKey.FONT_SCALE to "1.0"))
            journalStore().write(left(JournalState.QUARANTINED))
            val report = DeviceDoctor.check(device(second, settings), root, serial, fix = false) as DeviceDoctor.Outcome.Findings
            assertTrue("another device" in report.findings.single().problem, "$report")
            assertEquals(JournalState.QUARANTINED, journalStore().read()?.state)
            val fixed = DeviceDoctor.check(device(second, settings), root, serial, fix = true) as DeviceDoctor.Outcome.Findings
            assertTrue(fixed.findings.single().fixed)
            assertEquals(JournalState.CLOSED, journalStore().read()?.state)

            journalStore().write(left(JournalState.QUARANTINED))
            val lifted = DeviceDoctor.unquarantine(device(second, settings), root, serial) as DeviceDoctor.UnquarantineOutcome.Unquarantined
            assertTrue(lifted.remaining.isEmpty(), "$lifted")
            assertEquals("1.0", settings.values[StateKey.FONT_SCALE])
        }

    @Test
    fun `a device that goes away during a session is quarantined until another one is at its serial`() =
        runBlocking<Unit> {
            openWithIdentity(FakeDeviceState()) { session, adb, _ ->
                assertEquals(first, journalStore().read()?.deviceIdentity)
                disconnect(session)
                adb.responder = { _, command ->
                    if (command == "forward --list") ok("") else Adb.Result(1, "adb: device '$serial' not found")
                }
                assertFailsWith<AdbCommandException> { session.close(timeoutMs = 5_000) }
            }
            val gone = journalStore().read()!!
            assertEquals(JournalState.QUARANTINED, gone.state)
            assertEquals(first, gone.deviceIdentity)
            assertFalse(gone.hostProcessUncertain)
            val rebooted = first.copy(bootId = boot(2), initStartedAt = "200")
            assertFailsWith<DeviceQuarantinedException> { recoverJournal(device(rebooted), serial, rebooted.bootId, journalStore()) }
            val second = rebooted.copy(hardwareSerial = "HW2")
            assertEquals(JournalState.CLOSED, recoverJournal(device(second), serial, second.bootId, journalStore())?.state)
        }

    @Test
    fun `closing after another device took the serial does not write this session's settings to it`() =
        runBlocking<Unit> {
            val settings = FakeDeviceState(mapOf(StateKey.FONT_SCALE to "1.0"))
            var now = first
            openWithIdentity(settings, { now }) { session, _, _ ->
                session.conditions.setFontScale(1.3f)
                assertEquals("1.3", settings.values[StateKey.FONT_SCALE])
                disconnect(session)
                now = DeviceIdentity(boot(1), "200", null, "b2")
                session.close(timeoutMs = 5_000)
            }
            assertEquals("1.3", settings.values[StateKey.FONT_SCALE], "the new device's own value stays")
            val record = journalStore().read()!!
            assertEquals(JournalState.BROKEN, record.state)
            assertTrue(record.savedState.isEmpty(), "$record")
        }

    @OptIn(ValidationApi::class)
    private fun disconnect(session: DeviceSession) {
        session.client.validationTransport().disconnect()
        assertTrue(session.client.isPoisoned)
    }

    private suspend fun openWithIdentity(
        state: FakeDeviceState,
        identity: () -> DeviceIdentity = { first },
        block: suspend (DeviceSession, FakeAdb, FakeDriverServer) -> Unit,
    ) = openWithDriver(
        "replaced",
        state,
        answers = { command ->
            when (command) {
                "shell $DEVICE_IDENTITY_COMMAND" -> answer(identity())
                "shell cat /proc/sys/kernel/random/boot_id" -> ok(identity().bootId)
                else -> null
            }
        },
        block = block,
    )
}
