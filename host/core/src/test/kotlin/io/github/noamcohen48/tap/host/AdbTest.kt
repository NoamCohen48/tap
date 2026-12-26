package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.IntentExtra
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AdbTest {
    private val serial = "emulator-5554"

    @Test
    fun `device states keep offline unauthorized and other rows`() =
        runBlocking<Unit> {
            val adb =
                scriptedAdb(
                    """
                    * daemon not running; starting now at tcp:5037
                    * daemon started successfully
                    List of devices attached
                    emulator-5554	device
                    85e49002	unauthorized
                    192.168.1.20:5555	offline
                    R58M12ABCDE	recovery
                    0123456789ABCDEF	no permissions (missing udev rules? user is in the plugdev group); see [http://developer.android.com/tools/device.html]

                    """.trimIndent(),
                )
            assertEquals(
                listOf(
                    AdbDevice("emulator-5554", AdbDeviceState.ONLINE, "device"),
                    AdbDevice("85e49002", AdbDeviceState.UNAUTHORIZED, "unauthorized"),
                    AdbDevice("192.168.1.20:5555", AdbDeviceState.OFFLINE, "offline"),
                    AdbDevice("R58M12ABCDE", AdbDeviceState.OTHER, "recovery"),
                    AdbDevice(
                        "0123456789ABCDEF",
                        AdbDeviceState.OTHER,
                        "no permissions (missing udev rules? user is in the plugdev group); see [http://developer.android.com/tools/device.html]",
                    ),
                ),
                adb.deviceStates(),
            )
            assertEquals(listOf("emulator-5554"), adb.devices())
        }

    @Test
    fun `device properties come from one getprop dump`() {
        val emulator =
            """
            [ro.boot.qemu]: [1]
            [ro.build.version.sdk]: [34]
            [ro.product.manufacturer]: [Google]
            [ro.product.model]: [sdk_gphone64_x86_64]
            """.trimIndent()
        assertEquals(
            DeviceProperties(34, "Google", "sdk_gphone64_x86_64", emulator = true),
            parseDeviceProperties("emulator-5554", emulator),
        )
        val samsung =
            """
            [ro.build.version.sdk]: [29]
            [ro.kernel.qemu]: [0]
            [ro.product.manufacturer]: [samsung]
            [ro.product.model]: [SM-J810G]
            [ro.product.name]: [j8y18ltedx]
            """.trimIndent()
        assertEquals(DeviceProperties(29, "samsung", "SM-J810G", emulator = false), parseDeviceProperties("85e49002", samsung))
        assertFailsWith<AdbCommandException> { parseDeviceProperties("x", "[ro.product.model]: [M]") }
    }

    @Test
    fun `a failing adb devices is a typed command failure`() =
        runBlocking<Unit> {
            val failure = assertFailsWith<AdbCommandException> { scriptedAdb("error: protocol fault", exitCode = 1).deviceStates() }
            assertNull(failure.serial)
            assertEquals(1, failure.exitCode)
            assertEquals("error: protocol fault", failure.output)
        }

    @Test
    fun `a non-zero exit carries serial command exit code and output`() =
        runBlocking<Unit> {
            val adb = scriptedAdb("Failure [DELETE_FAILED_INTERNAL_ERROR]", exitCode = 1)
            val failure = assertFailsWith<AdbCommandException> { adb.packages.uninstall(serial, "com.example") }
            assertEquals(serial, failure.serial)
            assertEquals(listOf("uninstall", "com.example"), failure.command)
            assertEquals(1, failure.exitCode)
            assertEquals("Failure [DELETE_FAILED_INTERNAL_ERROR]", failure.output)
        }

    @Test
    fun `shell arguments from callers are quoted`() =
        runBlocking<Unit> {
            val commands = mutableListOf<List<String>>()
            val adb = scriptedAdb("Status: ok", commands = commands)
            adb.activities.startActivity(serial, "com.example/.Outer\$Inner", 5_000)
            adb.activities.startActivity(serial, "com.example/.Main", 5_000, clearTask = true)
            adb.activities.forceStop(serial, "com.example;reboot")
            adb.packages.grantPermission(serial, "com.example", "android.permission.CAMERA && id")
            adb.packages.clearData(serial, "com.example")
            adb.packages.revokePermission(serial, "com.example", "android.permission.CAMERA")
            val extras =
                listOf(
                    IntentExtra
                        .newBuilder()
                        .setKey("query")
                        .setStringValue("it's a test; id")
                        .build(),
                    IntentExtra
                        .newBuilder()
                        .setKey("empty")
                        .setStringValue("")
                        .build(),
                    IntentExtra
                        .newBuilder()
                        .setKey("flag")
                        .setBoolValue(true)
                        .build(),
                    IntentExtra
                        .newBuilder()
                        .setKey("count")
                        .setIntValue(-3)
                        .build(),
                    IntentExtra
                        .newBuilder()
                        .setKey("id")
                        .setLongValue(9_000_000_000)
                        .build(),
                    IntentExtra
                        .newBuilder()
                        .setKey("ratio")
                        .setFloatValue(1.5f)
                        .build(),
                )
            adb.activities.startActivity(serial, "com.example/.Main", 5_000, extras)
            assertEquals(
                listOf(
                    listOf("shell", "am", "start", "-W", "-n", "'com.example/.Outer\$Inner'"),
                    listOf("shell", "am", "start", "-W", "--activity-clear-task", "-n", "com.example/.Main"),
                    listOf("shell", "am", "force-stop", "'com.example;reboot'"),
                    listOf("shell", "pm", "grant", "com.example", "'android.permission.CAMERA && id'"),
                    listOf("shell", "pm", "clear", "com.example"),
                    listOf("shell", "pm", "revoke", "com.example", "android.permission.CAMERA"),
                    listOf(
                        "shell",
                        "am",
                        "start",
                        "-W",
                        "--es",
                        "query",
                        "'it'\\''s a test; id'",
                        "--es",
                        "empty",
                        "''",
                        "--ez",
                        "flag",
                        "true",
                        "--ei",
                        "count",
                        "-3",
                        "--el",
                        "id",
                        "9000000000",
                        "--ef",
                        "ratio",
                        "1.5",
                        "-n",
                        "com.example/.Main",
                    ),
                ),
                commands.map { it.drop(3) },
            )
        }

    @Test
    fun `shell quoting leaves safe tokens alone and single-quotes everything else`() {
        assertEquals("com.example/.Main", shellQuote("com.example/.Main"))
        assertEquals("abc-DEF_123", shellQuote("abc-DEF_123"))
        assertEquals("'a; reboot'", shellQuote("a; reboot"))
        assertEquals("'\$(id)'", shellQuote("\$(id)"))
        assertEquals("'it'\\''s'", shellQuote("it's"))
        assertEquals("''", shellQuote(""))
    }

    @Test
    fun `instrumentation arguments reach the device shell quoted`() =
        runBlocking<Unit> {
            val adb = FakeAdb()
            val captured = CompletableDeferred<List<String>>()
            val starter =
                ProcessStarter { command ->
                    captured.complete(command)
                    throw IllegalStateException("stop after capture")
                }
            assertFailsWith<IllegalStateException> {
                startDriverWithRetry(
                    adb,
                    serial,
                    "session-1",
                    1,
                    "c2VjcmV0",
                    driverArguments = mapOf("tapFault" to "x; reboot"),
                    processStarter = starter,
                    onStarting = {},
                )
            }
            val command = captured.await()
            assertEquals(listOf("fake-adb", "-s", serial, "shell", "am", "instrument"), command.take(6))
            assertTrue("'x; reboot'" in command, "unsafe value must be one quoted token: $command")
            assertEquals("c2VjcmV0", command[command.indexOf("tapSecret") + 1])
            assertTrue(command.none { it.startsWith("tapAut") || it.startsWith("tapSync") }, "the driver is bound to no app: $command")
        }

    @Test
    fun `process stat reads the start token after the parenthesised command name`() =
        runTest {
            val adb =
                FakeAdb(
                    mapOf(
                        "shell cat /proc/1234/stat" to ok("1234 (my app (x)) S 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 424242 20 21"),
                    ),
                )
            assertEquals(Adb.ProcessStat.Live("424242"), adb.processStat(serial, 1234))
        }

    @Test
    fun `process stat distinguishes a dead process from an unreadable one`() =
        runTest {
            val gone = FakeAdb(mapOf("shell cat /proc/7/stat" to Adb.Result(1, "cat: /proc/7/stat: No such file or directory")))
            assertEquals(Adb.ProcessStat.Gone, gone.processStat(serial, 7))

            val denied = FakeAdb(mapOf("shell cat /proc/7/stat" to Adb.Result(1, "cat: /proc/7/stat: Permission denied")))
            assertFailsWith<AdbCommandException> { denied.processStat(serial, 7) }

            val malformed = FakeAdb(mapOf("shell cat /proc/7/stat" to ok("7 (short) S 1 2")))
            assertFailsWith<AdbCommandException> { malformed.processStat(serial, 7) }
        }

    @Test
    fun `listening port is matched in hex against LISTEN sockets only`() =
        runTest {
            val table =
                """
                sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid
                 0: 00000000:6A2F 00000000:0000 0A 00000000:00000000 00:00000000 00000000  2000
                 1: 0100007F:6A30 0100007F:E4A2 01 00000000:00000000 00:00000000 00000000  2000
                """.trimIndent()
            val adb = FakeAdb(mapOf("shell cat /proc/net/tcp /proc/net/tcp6" to ok(table)))
            assertTrue(adb.isPortListening(serial, 27183)) // 0x6A2F, state 0A
            assertFalse(adb.isPortListening(serial, 27184)) // 0x6A30 is ESTABLISHED, not LISTEN
        }

    @Test
    fun `listening port tolerates a kernel without tcp6 but not a failed read`() =
        runTest {
            val ipv4Only =
                "sl  local_address rem_address   st\n 0: 00000000:6A2F 00000000:0000 0A\n" +
                    "cat: /proc/net/tcp6: No such file or directory"
            val noIpv6 = FakeAdb(mapOf("shell cat /proc/net/tcp /proc/net/tcp6" to Adb.Result(1, ipv4Only)))
            assertTrue(noIpv6.isPortListening(serial, 27183))

            val offline = FakeAdb(mapOf("shell cat /proc/net/tcp /proc/net/tcp6" to Adb.Result(1, "error: device offline")))
            assertFailsWith<AdbCommandException> { offline.isPortListening(serial, 27183) }
        }

    @Test
    fun `process ids treat pidof exit 1 with no output as no process`() =
        runTest {
            val adb = FakeAdb(mapOf("shell pidof com.example" to Adb.Result(1, "")))
            assertEquals(emptyList(), adb.processIds(serial, "com.example"))
            val two = FakeAdb(mapOf("shell pidof com.example" to ok("100 200")))
            assertEquals(listOf(100, 200), two.processIds(serial, "com.example"))
        }

    @Test
    fun `every device command is serial specific`() =
        runTest {
            val adb = FakeAdb(mapOf("shell pm path com.example" to ok("package:/data/app/x.apk")))
            assertTrue(adb.packages.isInstalled(serial, "com.example"))
            assertEquals(listOf("$serial: shell pm path com.example"), adb.calls)
        }

}
