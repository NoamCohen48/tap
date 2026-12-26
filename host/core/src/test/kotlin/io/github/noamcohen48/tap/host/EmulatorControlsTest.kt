package io.github.noamcohen48.tap.host

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EmulatorControlsTest {
    @TempDir lateinit var directory: Path

    @Test fun `launch selects the configured local ADB server`() {
        assertEquals(5037, requireLocalAdb { null })
        assertEquals(5301, requireLocalAdb(mapOf("ADB_SERVER_SOCKET" to "tcp:127.0.0.1:5301")::get))
        assertFailsWith<EmulatorUnavailableException> {
            requireLocalAdb(mapOf("ADB_SERVER_SOCKET" to "tcp:127.0.0.1:5301", "ANDROID_ADB_SERVER_PORT" to "5302")::get)
        }
        assertFailsWith<EmulatorUnavailableException> {
            requireLocalAdb(mapOf("ADB_SERVER_SOCKET" to "tcp:192.0.2.1:5037")::get)
        }
    }

    @Test fun `modem restore uses a named preset for paired rate and radio state`() = runBlocking<Unit> {
        val serial = "emulator-5554"
        val commands = mutableListOf<List<String>>()
        val adb = object : Adb("adb", ProcessStarter { command ->
            synchronized(commands) { commands += command.drop(3) }
            val text = when (command.drop(3)) {
                listOf("shell", "getprop", "gsm.network.type") -> "LTE"
                listOf("emu", "network", "status") -> "download speed: 173000000 bits/s\n" +
                    "upload speed: 58000000 bits/s\nminimum latency: 0 ms\nmaximum latency: 0 ms\nOK"
                else -> "OK"
            }
            FakeProcess(stdout = text, exitCode = 0)
        }) {
            override val emulator =
                object : EmulatorConsole(this) {
                    override suspend fun avdName(serial: String) = "test-avd"
                }
        }
        adb.state.restore(serial, listOf(SavedState("emulator:speed", "58000000:173000000|LTE")))
        assertEquals(listOf("emu", "network", "speed", "lte"), commands.first())
    }

    @Test fun `camera uses the running hardware configuration`() {
        val hardware = directory.resolve("hardware-qemu.ini")
        Files.writeString(directory.resolve("config.ini"), "hw.camera.back = virtualscene")
        Files.writeString(hardware, "hw.camera.back = emulated")
        assertFalse(runningCameraHasVirtualScene(hardware))
        Files.writeString(hardware, "hw.camera.back = virtualscene")
        assertTrue(runningCameraHasVirtualScene(hardware))
    }

    @Test fun `restore ends a guest ringing call when the modem list is empty`() = runBlocking<Unit> {
        val number = "2025550148"
        val ringing = java.util.concurrent.atomic.AtomicBoolean(true)
        val adb = object : Adb("adb", ProcessStarter { command ->
            val text = when (command.drop(3)) {
                listOf("shell", "dumpsys", "telephony.registry") ->
                    "Phone Id=0\n  mCallState=${if (ringing.get()) 1 else 0}\n  mCallIncomingNumber=$number"
                listOf("emu", "gsm", "cancel", number) -> {
                    ringing.set(false)
                    "OK"
                }
                else -> "OK"
            }
            FakeProcess(stdout = text)
        }) {
            override val emulator =
                object : EmulatorConsole(this) {
                    override suspend fun avdName(serial: String) = "test-avd"
                }
        }
        adb.state.restore("emulator-5554", listOf(SavedState("emulator:call/$number", null)))
        assertFalse(ringing.get())
        assertFalse(guestHasEmulatorCall("Phone Id=0\nmCallState=1\nPhone Id=1\nmCallIncomingNumber=$number", number))
    }

    @Test fun `emulator controls are restored while their process or boot lives and forgotten once both are new`() = runBlocking<Unit> {
        val serial = "emulator-5554"
        val network = SavedState("emulator:latency", "0:0", emulatorInstanceId = "old-process")
        val setting = SavedState(StateKey.FONT_SCALE, "1.0")
        val saved = inheritedState(SessionJournal(state = JournalState.QUARANTINED, serial = serial, bootId = "old-boot", sessionId = "session",
            generation = 1, devicePort = 8765, savedState = listOf(network, setting)))
        assertEquals("old-boot", saved.first().emulatorBootId)

        suspend fun restore(boot: String, process: String?): Pair<List<SavedState>, List<SavedState>> {
            val written = mutableListOf<SavedState>()
            val cleared = mutableListOf<SavedState>()
            val adb = object : Adb() {
                override suspend fun bootId(serial: String) = boot
                override val emulator =
                    object : EmulatorConsole(this) {
                        override suspend fun instance(serial: String) = process ?: throw EmulatorUnavailableException("unreadable")
                    }
                override val state =
                    object : DeviceStateCommands(this) {
                        override suspend fun restore(serial: String, entries: List<SavedState>) {
                            written += entries
                        }
                    }
            }
            if (process == null) {
                assertFailsWith<EmulatorUnavailableException> { restoreStateGroups(adb, serial, saved, boot) { cleared += it } }
            } else {
                restoreStateGroups(adb, serial, saved, boot) { cleared += it }
            }
            return written to cleared
        }

        val both = listOf(setting, saved.first())
        assertEquals(both to both, restore("old-boot", "old-process"))
        assertEquals(both to both, restore("new-boot", "old-process"), "Android rebooted; the emulator kept the control")
        assertEquals(both to both, restore("old-boot", "new-process"), "a Quick Boot snapshot can carry the control over")
        assertEquals(listOf(setting) to both, restore("new-boot", "new-process"))
        assertEquals(listOf(setting) to listOf(setting), restore("new-boot", null), "an emulator that cannot be identified stays saved")
    }

    @Test fun `terminal KO is rejected even when adb exits successfully`() {
        assertFailsWith<DeviceSettingException> {
            emulatorReply("emulator-5554", Adb.Result(0, "KO: invalid argument\r\n"))
        }
        assertFailsWith<EmulatorUnavailableException> {
            emulatorReply("emulator-5554", Adb.Result(0, "a truncated result"))
        }
        assertEquals("", emulatorReply("emulator-5554", Adb.Result(0, "OK\r\n")))
    }

    @Test fun `network readback converts the console fields without rounding`() {
        val output = emulatorReply(
            "emulator-5554",
            Adb.Result(
                0,
                "Current network status:\r\n" +
                    "  download speed:     256000 bits/s (31.2 KB/s)\r\n" +
                    "  upload speed:       14400 bits/s (1.8 KB/s)\r\n" +
                    "  minimum latency:  60 ms\r\n" +
                    "  maximum latency:  80 ms\r\nOK",
            ),
        )
        assertEquals(EmulatorNetworkState(14400, 256000, 60, 80), EmulatorNetworkState.parse("emulator-5554", output))
        assertFailsWith<EmulatorUnavailableException> {
            EmulatorNetworkState.parse("emulator-5554", output.substringBefore("maximum latency"))
        }
    }

    @Test fun `poster validation checks both structure and compressed data`() {
        val png = java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAAAAAA6fptVAAAACklEQVR4nGNgAAAAAgABSK+kcQAAAABJRU5ErkJggg==")
        validateEmulatorPng(png)
        assertFailsWith<IllegalArgumentException> { validateEmulatorPng(png.copyOf(png.size - 1)) }
        png[20] = 4
        assertFailsWith<IllegalArgumentException> { validateEmulatorPng(png) }
    }

    @Test fun `local serials and journal controls are restricted`() {
        assertTrue(localEmulatorSerial("emulator-5554"))
        assertFalse(localEmulatorSerial("emulator-5555"))
        assertFalse(localEmulatorSerial("10.0.0.2:5555"))
        assertEquals(StateKey.Emulator("sensor/light"), StateKey.parse("emulator:sensor/light"))
        assertFailsWith<IllegalArgumentException> { StateKey.parse("emulator:poster/table/../../foo") }
    }
}
