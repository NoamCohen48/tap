package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.IntentExtra
import io.github.noamcohen48.tap.protocol.BlobFrames
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AdbTest {
    private val serial = "emulator-5554"

    @Test
    fun `two attachment reads can share a serial but a mutation waits for both`() =
        runBlocking<Unit> {
            val first = FakeProcess(exitDelayMs = FakeProcess.NEVER)
            val second = FakeProcess(exitDelayMs = FakeProcess.NEVER)
            val started = CompletableDeferred<Unit>()
            val both = CompletableDeferred<Unit>()
            val mutation = CompletableDeferred<Unit>()
            val adb = Adb("adb", ProcessStarter { command ->
                assertEquals(serial, command[2])
                when (command.last()) {
                    "--list" -> if (started.complete(Unit)) first else second.also { both.complete(Unit) }
                    else -> FakeProcess().also { mutation.complete(Unit) }
                }
            })
            withTimeout(5_000) {
                val a = async { adb.forwards(serial) }
                started.await()
                val b = async { adb.forwards(serial) }
                both.await()
                val writer = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { adb.removeForward(serial, 1234) }
                assertEquals(2, adb.admittedTokenCount())
                first.forceExit()
                a.await()
                assertEquals(1, adb.admittedTokenCount())
                assertFalse(mutation.isCompleted)
                second.forceExit()
                b.await()
                writer.await()
                assertTrue(mutation.isCompleted)
                assertEquals(0, adb.admittedTokenCount())
            }
        }

    @Test
    fun `wifi connection sends credentials through stdin of the configured serial specific adb`() =
        runBlocking<Unit> {
            val password = "secret with 'quotes'"
            val child = FakeProcess(stdout = "Connection initiated\n")
            val adb = Adb("configured-adb", ProcessStarter { command ->
                assertEquals(listOf("configured-adb", "-s", "usb-device", "shell", "-T", "sh -s"), command)
                child
            })

            assertTrue(adb.requestWifiConnection("usb-device", "Lab Wi-Fi", "wpa2", password))

            assertEquals("cmd wifi connect-network 'Lab Wi-Fi' wpa2 ${shellQuote(password)}\n", child.outputStream.toString())
            assertTrue(child.stdinClosed.get())
            val denied = scriptedAdb(
                stdout = "java.lang.SecurityException: Uid 2000 does not have access to connect-network wifi command (or such command doesn't exist)",
                exitCode = 1,
            )
            assertFalse(denied.requestWifiConnection("emulator-5554", "Lab Wi-Fi", "wpa2", password))
            val failed = scriptedAdb(stdout = "shell error: $password", exitCode = 1)
            val error = assertFailsWith<WifiConnectionIndeterminateException> {
                failed.requestWifiConnection("usb-device", "Lab Wi-Fi", "wpa2", password)
            }
            assertFalse(password in error.message.orEmpty())
        }

    /** Runs every command through a fake child answering [stdout]/[exitCode]; records argv. */
    private fun scriptedAdb(
        stdout: String,
        exitCode: Int = 0,
        commands: MutableList<List<String>> = mutableListOf(),
    ): Adb =
        testAdb(
            ProcessStarter { command ->
                commands += command
                FakeProcess(stdout = stdout, exitCode = exitCode)
            },
        )

    /** Preserve the legacy stateful fake's single-get answers; real batch parsing is tested separately. */
    private fun rotationAdb(starter: ProcessStarter): Adb =
        object : Adb("fake-adb", starter) {
            internal override suspend fun readRotationSettings(
                serial: String,
                keys: List<String>,
            ) = keys.associateWith { readState(serial, it) }
        }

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
            val failure = assertFailsWith<AdbCommandException> { adb.uninstall(serial, "com.example") }
            assertEquals(serial, failure.serial)
            assertEquals(listOf("uninstall", "com.example"), failure.command)
            assertEquals(1, failure.exitCode)
            assertEquals("Failure [DELETE_FAILED_INTERNAL_ERROR]", failure.output)
        }

    @Test
    fun `an exiting activity or an emptied task still counts until it is gone`() =
        runBlocking<Unit> {
            // API 34 after `pm clear`: the process is dead, the task and its record linger.
            val exiting =
                """
                ACTIVITY MANAGER ACTIVITIES (dumpsys activity activities)
                Display #0 (activities from top to bottom):
                  * Task{ad960a2 #794 type=standard A=10198:com.example U=0 visible=false sz=1}
                    * Hist  #0: ActivityRecord{1017c6d u0 com.example/.MainActivity t794 f} isExiting}
                  * Task{1e0bb8 #1 type=home ?? U=0 visible=true sz=1}
                    * Hist  #0: ActivityRecord{77a1d1 u0 com.example.launcher/.Home t1}
                """.trimIndent()
            assertTrue(scriptedAdb(exiting).hasTaskOrActivity(serial, "com.example"))
            // Gone: only other packages' records and non-record mentions remain.
            val gone =
                """
                * Task{1e0bb8 #1 type=home ?? U=0 visible=true sz=1}
                  * Hist  #0: ActivityRecord{77a1d1 u0 com.example.launcher/.Home t1}
                mLastFocusedRootTask=Task{ad960a2 #794 type=standard A=10198:com.example}
                  source=ActivityRecord{416ef61 u0 com.example/.MainActivity t793} SCREEN_ORIENTATION_UNSPECIFIED
                """.trimIndent()
            assertFalse(scriptedAdb(gone).hasTaskOrActivity(serial, "com.example"))

            // API 34 after `pm clear`: the records are force-removed, the emptied task waits for
            // its destroy timeout (which kills a process a launch started meanwhile).
            val emptiedTask =
                """
                * Task{d77087b #11 type=standard A=10194:com.example U=0 visible=false visibleRequested=false mode=fullscreen translucent=true sz=0}
                * Task{1e0bb8 #1 type=home ?? U=0 visible=true sz=1}
                  * Hist  #0: ActivityRecord{77a1d1 u0 com.example.launcher/.Home t1}
                """.trimIndent()
            assertTrue(scriptedAdb(emptiedTask).hasTaskOrActivity(serial, "com.example"))
            // API 29's TaskRecord with a bare affinity, and a task named by its intent instead.
            assertTrue(scriptedAdb("  * TaskRecord{a1b2c3 #12 A=com.example U=0 StackId=3 sz=0}").hasTaskOrActivity(serial, "com.example"))
            assertTrue(
                scriptedAdb(
                    "  * Task{3ec4d83 #7 type=standard I=com.example/.MainActivity U=0 sz=0}",
                ).hasTaskOrActivity(serial, "com.example"),
            )
            // Another package whose name starts with this one's is not this one's task.
            val other =
                """
                * Task{d77087b #11 type=standard A=10195:com.example.launcher U=0 visible=true sz=1}
                * TaskRecord{a1b2c3 #12 A=com.example.other U=0 StackId=3 sz=1}
                * Task{3ec4d83 #7 type=home I=com.example.launcher/.Home U=0 sz=1}
                """.trimIndent()
            assertFalse(scriptedAdb(other).hasTaskOrActivity(serial, "com.example"))

            // API 34 after force-stop with a runtime permission dialog open: the dialog stays in
            // the app's task for good, and nothing of the package is left.
            val dialog =
                """
                  * Task{214f226 #192 type=standard A=10191:com.example U=0 visible=true sz=1}
                    * Hist  #0: ActivityRecord{edeb33 u0 com.google.android.permissioncontroller/com.android.permissioncontroller.permission.ui.GrantPermissionsActivity t192}
                  * Task{1e0bb8 #1 type=home ?? U=0 visible=false sz=1}
                    * Hist  #0: ActivityRecord{77a1d1 u0 com.example.launcher/.Home t1}
                ActivityTaskSupervisor state:
                    * Task{214f226 #192 type=standard A=10191:com.example U=0 visible=true sz=1}
                    * Task{1e0bb8 #1 type=home ?? U=0 visible=false sz=1}
                """.trimIndent()
            // The hierarchy lists the task a second time without its records: still the dialog's.
            assertFalse(scriptedAdb(dialog).hasTaskOrActivity(serial, "com.example"))
            // While the app's own activity is still under the dialog, it counts.
            val under =
                dialog
                    .replace("Hist  #0: ActivityRecord{edeb33", "Hist  #1: ActivityRecord{edeb33")
                    .replace("t192}\n", "t192}\n    * Hist  #0: ActivityRecord{9c748a9 u0 com.example/.MainActivity t192}\n")
            assertTrue(scriptedAdb(under).hasTaskOrActivity(serial, "com.example"))
            // Another task of the package still counts while the dialog's does not.
            assertTrue(scriptedAdb(emptiedTask.lines().first() + "\n" + dialog).hasTaskOrActivity(serial, "com.example"))

            // The same on API 29: a `TaskRecord`, its record list and intent, and a second,
            // record-less listing under "Running activities" (no `* `, so not a task header).
            val dialog29 =
                """
                Task id #812
                mBounds=Rect(0, 0 - 0, 0)
                * TaskRecord{8e5a3d1 #812 A=com.example U=0 StackId=45 sz=1}
                  affinity=com.example
                  intent={act=android.intent.action.MAIN cat=[android.intent.category.LAUNCHER] flg=0x10000000 cmp=com.example/.MainActivity}
                  realActivity=com.example/.MainActivity
                  Activities=[ActivityRecord{c41f0e2 u0 com.google.android.permissioncontroller/com.android.packageinstaller.permission.ui.GrantPermissionsActivity t812}]
                  * Hist #0: ActivityRecord{c41f0e2 u0 com.google.android.permissioncontroller/com.android.packageinstaller.permission.ui.GrantPermissionsActivity t812}
                      packageName=com.google.android.permissioncontroller processName=com.google.android.permissioncontroller

                Running activities (most recent first):
                  TaskRecord{8e5a3d1 #812 A=com.example U=0 StackId=45 sz=1}
                    Run #0: ActivityRecord{c41f0e2 u0 com.google.android.permissioncontroller/com.android.packageinstaller.permission.ui.GrantPermissionsActivity t812}
                """.trimIndent()
            assertFalse(scriptedAdb(dialog29).hasTaskOrActivity(serial, "com.example"))
            val under29 =
                dialog29.replace("Hist #0: ActivityRecord{c41f0e2", "Hist #1: ActivityRecord{c41f0e2").replace(
                    "processName=com.google.android.permissioncontroller\n",
                    "processName=com.google.android.permissioncontroller\n      * Hist #0: ActivityRecord{5d6e7f u0 com.example/.MainActivity t812}\n",
                )
            assertTrue(scriptedAdb(under29).hasTaskOrActivity(serial, "com.example"))
        }

    @Test
    fun `shell arguments from callers are quoted`() =
        runBlocking<Unit> {
            val commands = mutableListOf<List<String>>()
            val adb = scriptedAdb("Status: ok", commands = commands)
            adb.startActivity(serial, "com.example/.Outer\$Inner", 5_000)
            adb.startActivity(serial, "com.example/.Main", 5_000, clearTask = true)
            adb.forceStop(serial, "com.example;reboot")
            adb.grantPermission(serial, "com.example", "android.permission.CAMERA && id")
            adb.clearData(serial, "com.example")
            adb.revokePermission(serial, "com.example", "android.permission.CAMERA")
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
            adb.startActivity(serial, "com.example/.Main", 5_000, extras)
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
    fun `a driver signed by another build or newer is uninstalled and reinstalled, anything else fails`() =
        runBlocking<Unit> {
            val apk = Files.createTempFile("tap-driver", ".apk")

            fun adbWith(
                commands: MutableList<List<String>>,
                firstInstall: String,
            ): Adb {
                var installs = 0
                return testAdb(
                    ProcessStarter { command ->
                        commands += command
                        if ("install" in command && installs++ == 0) {
                            FakeProcess(stdout = firstInstall, exitCode = 1)
                        } else {
                            FakeProcess(stdout = "Success", exitCode = 0)
                        }
                    },
                )
            }

            val commands = mutableListOf<List<String>>()
            installDriverPackage(
                adbWith(commands, "Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE: Package $DRIVER_PACKAGE signatures do not match]"),
                serial,
                DRIVER_PACKAGE,
                apk,
            )
            assertEquals(
                listOf("install", "uninstall", "install"),
                commands.map { it[3] },
            )
            assertEquals(listOf("uninstall", DRIVER_PACKAGE), commands[1].drop(3))

            // An older engine meeting a newer driver on the device (rollback, or a dev build).
            val downgrade = mutableListOf<List<String>>()
            installDriverPackage(adbWith(downgrade, "Failure [INSTALL_FAILED_VERSION_DOWNGRADE]"), serial, DRIVER_PACKAGE, apk)
            assertEquals(listOf("install", "uninstall", "install"), downgrade.map { it[3] })

            val other = mutableListOf<List<String>>()
            assertFailsWith<AdbCommandException> {
                installDriverPackage(adbWith(other, "Failure [INSTALL_FAILED_INSUFFICIENT_STORAGE]"), serial, DRIVER_PACKAGE, apk)
            }
            assertEquals(listOf("install"), other.map { it[3] })
        }

    @Test
    fun `rotation state captures an absent setting and restores it by deleting it`() =
        runBlocking<Unit> {
            val settings = mutableMapOf("accelerometer_rotation" to "1")
            val adb =
                testAdb(
                    ProcessStarter { command ->
                        val args = command.dropWhile { it != "settings" }
                        val out =
                            when (args.getOrNull(1)) {
                                "get" -> settings[args[3]] ?: "null"
                                "put" -> "".also { settings[args[3]] = args[4] }
                                "delete" -> "Deleted 1 rows".also { settings.remove(args[3]) }
                                else -> ""
                            }
                        FakeProcess(stdout = out)
                    },
                )
            val initial = adb.rotationState(serial)
            assertEquals(RotationState(accelerometerRotation = 1, userRotation = null), initial)

            settings["accelerometer_rotation"] = "0"
            settings["user_rotation"] = "1"
            adb.restoreRotationState(serial, initial)
            assertEquals(mapOf("accelerometer_rotation" to "1"), settings)
        }

    @Test
    fun `device state reads the shapes the devices print`(): Unit =
        runBlocking {
            suspend fun read(
                key: String,
                stdout: String,
            ) = scriptedAdb(stdout).readState(serial, key)
            assertEquals("no", read(StateKey.NightMode.id, "Night mode: no\n"))
            assertNull(read(StateKey.Density.id, "Physical density: 280\n"))
            assertEquals("320", read(StateKey.Density.id, "Physical density: 280\nOverride density: 320\n"))
            assertEquals(
                "fr-FR,en-US",
                read(StateKey.AppLocales("com.example").id, "Locales for com.example for user -2 are [fr-FR,en-US]\n"),
            )
            assertEquals("", read(StateKey.AppLocales("com.example").id, "Locales for com.example for user -2 are []\n"))
            assertNull(read(StateKey.FONT_SCALE, "null\n"))
            assertEquals("1.1", read(StateKey.FONT_SCALE, "1.1\n"))
            assertFailsWith<AdbCommandException> { read(StateKey.NightMode.id, "Unknown command: night") }
            assertFailsWith<AdbCommandException> { read(StateKey.Density.id, "Error: no display") }
            assertFailsWith<AdbCommandException> { read(StateKey.AppLocales("com.example").id, "Unknown package com.example for user -2") }
            assertFailsWith<IllegalArgumentException> { StateKey.parse("setting:system/font_scale;reboot") }
            assertFailsWith<IllegalArgumentException> { StateKey.parse("locale:") }
        }

    @Test
    fun `device state writes are quoted and null removes`() =
        runBlocking<Unit> {
            val commands = mutableListOf<List<String>>()
            val adb = scriptedAdb("", commands = commands)
            adb.writeState(serial, StateKey.FONT_SCALE, "1.3")
            adb.writeState(serial, StateKey.FONT_SCALE, null)
            adb.writeState(serial, StateKey.NightMode.id, "yes")
            adb.writeState(serial, StateKey.Density.id, "320")
            adb.writeState(serial, StateKey.Density.id, null)
            adb.writeState(serial, StateKey.AppLocales("com.example").id, "fr-FR,en")
            adb.writeState(serial, StateKey.AppLocales("com.example").id, "")
            // Deleting it alone would leave the configuration bold: neutral first, then absent.
            adb.writeState(serial, StateKey.BOLD_TEXT, null)
            assertEquals(
                listOf(
                    listOf("shell", "settings", "put", "system", "font_scale", "1.3"),
                    listOf("shell", "settings", "delete", "system", "font_scale"),
                    listOf("shell", "cmd", "uimode", "night", "yes"),
                    listOf("shell", "wm", "density", "320"),
                    listOf("shell", "wm", "density", "reset"),
                    listOf("shell", "cmd", "locale", "set-app-locales", "com.example", "--user", "current", "--locales", "fr-FR,en"),
                    listOf("shell", "cmd", "locale", "set-app-locales", "com.example", "--user", "current"),
                    listOf("shell", "settings", "put", "secure", "font_weight_adjustment", "0"),
                    listOf("shell", "settings", "delete", "secure", "font_weight_adjustment"),
                ),
                commands.map { it.drop(3) },
            )
        }

    @Test
    fun `media is scanned by its canonical path and found where a gallery looks`() =
        runBlocking<Unit> {
            val commands = mutableListOf<List<String>>()
            val adb =
                testAdb(
                    ProcessStarter { command ->
                        commands += command
                        val out =
                            when {
                                "getprop" in command -> "34"
                                "readlink" in command -> "/storage/emulated/0/Pictures/Tap/a b.png\n"
                                "query" in command -> "Row: 0 _id=12\n"
                                else -> "Result: Bundle[{}]"
                            }
                        FakeProcess(stdout = out)
                    },
                )
            adb.scanMedia(serial, "/sdcard/Pictures/Tap/a b.png")
            assertTrue(adb.mediaIndexed(serial, "Pictures/Tap", "a b.png"))
            assertTrue(adb.mediaIndexed(serial, "Movies/Tap", "a b.mp4"))
            assertEquals(
                listOf(
                    listOf("shell", "getprop", "ro.build.version.sdk"),
                    listOf("shell", "readlink", "-f", "'/sdcard/Pictures/Tap/a b.png'"),
                    listOf(
                        "shell",
                        "content",
                        "call",
                        "--uri",
                        "content://media/",
                        "--method",
                        "scan_file",
                        "--arg",
                        "'/storage/emulated/0/Pictures/Tap/a b.png'",
                    ),
                ),
                commands.take(3).map { it.drop(3) },
            )
            assertEquals(
                listOf("content://media/external/images/media", "content://media/external/video/media"),
                commands.drop(3).map { it[it.indexOf("--uri") + 1] },
            )
        }

    @Test
    fun `restored rotation that another writer changes back is written again until it holds`() =
        runBlocking<Unit> {
            val settings = mutableMapOf("accelerometer_rotation" to "0", "user_rotation" to "1")
            val writes = mutableListOf<String>()
            // A late writer (UiAutomation's snapshot, SystemUI's lock sync) locks rotation once,
            // after the restore's own writes.
            var lateLock = true
            val adb =
                rotationAdb(
                    ProcessStarter { command ->
                        val args = command.dropWhile { it != "settings" }
                        val out =
                            when (args.getOrNull(1)) {
                                "get" -> {
                                    if (lateLock && writes.isNotEmpty()) {
                                        lateLock = false
                                        settings["accelerometer_rotation"] = "0"
                                    }
                                    settings[args[3]] ?: "null"
                                }

                                "put" -> {
                                    "".also {
                                        writes += "${args[3]}=${args[4]}"
                                        settings[args[3]] = args[4]
                                    }
                                }

                                "delete" -> {
                                    "Deleted 1 rows".also {
                                        writes += "${args[3]}=null"
                                        settings.remove(args[3])
                                    }
                                }

                                else -> {
                                    ""
                                }
                            }
                        FakeProcess(stdout = out)
                    },
                )
            val saved =
                listOf(
                    SavedState(StateKey.DEVICE_STATE_ROTATION_LOCK, null),
                    SavedState(StateKey.ACCELEROMETER_ROTATION, "1"),
                    SavedState(StateKey.USER_ROTATION, "0"),
                )
            adb.restoreState(serial, saved)

            assertEquals(mapOf("accelerometer_rotation" to "1", "user_rotation" to "0"), settings)
            val once = listOf("user_rotation=0", "accelerometer_rotation=1", "device_state_rotation_lock=null")
            assertEquals(once + once, writes)
        }

    @Test
    fun `restoring rotation locked locks it before writing the numeric rotation`() =
        runBlocking<Unit> {
            val settings = mutableMapOf("accelerometer_rotation" to "1", "user_rotation" to "1")
            val writes = mutableListOf<String>()
            val adb =
                rotationAdb(
                    ProcessStarter { command ->
                        val args = command.dropWhile { it != "settings" }
                        val out =
                            when (args.getOrNull(1)) {
                                "get" -> {
                                    settings[args[3]] ?: "null"
                                }

                                "put" -> {
                                    "".also {
                                        writes += "${args[3]}=${args[4]}"
                                        settings[args[3]] = args[4]
                                    }
                                }

                                else -> {
                                    ""
                                }
                            }
                        FakeProcess(stdout = out)
                    },
                )
            adb.restoreState(serial, listOf(SavedState(StateKey.ACCELEROMETER_ROTATION, "0"), SavedState(StateKey.USER_ROTATION, "3")))
            assertEquals(listOf("accelerometer_rotation=0", "user_rotation=3", "accelerometer_rotation=0"), writes)
            assertEquals(mapOf("accelerometer_rotation" to "0", "user_rotation" to "3"), settings)
        }

    @Test
    fun `restoring state writes newest first and reads everything back`() =
        runBlocking<Unit> {
            val settings = mutableMapOf("accelerometer_rotation" to "0", "user_rotation" to "1", "font_scale" to "1.3")
            val writes = mutableListOf<String>()
            var stuck: String? = null
            // What the device writes back right after a delete.
            val reappear = mutableMapOf<String, String>()
            val adb =
                rotationAdb(
                    ProcessStarter { command ->
                        val args = command.dropWhile { it != "settings" }
                        val out =
                            when (args.getOrNull(1)) {
                                "get" -> {
                                    settings[args[3]] ?: "null"
                                }

                                "put" -> {
                                    "".also {
                                        writes += "${args[3]}=${args[4]}"
                                        if (args[3] != stuck) settings[args[3]] = args[4]
                                    }
                                }

                                "delete" -> {
                                    "Deleted 1 rows".also {
                                        writes += "${args[3]}=null"
                                        settings.remove(args[3])
                                        reappear[args[3]]?.let { settings[args[3]] = it }
                                    }
                                }

                                else -> {
                                    ""
                                }
                            }
                        FakeProcess(stdout = out)
                    },
                )
            val saved =
                listOf(
                    SavedState(StateKey.ACCELEROMETER_ROTATION, "1"),
                    SavedState(StateKey.USER_ROTATION, "0"),
                    SavedState(StateKey.FONT_SCALE, null),
                )
            adb.restoreState(serial, saved)
            // Restoring auto-rotate *on* writes no transient lock for SystemUI to mirror.
            assertEquals(listOf("font_scale=null", "user_rotation=0", "accelerometer_rotation=1"), writes)
            assertEquals(mapOf("accelerometer_rotation" to "1", "user_rotation" to "0"), settings)

            settings["font_scale"] = "1.3"
            stuck = "font_scale"
            val failure =
                assertFailsWith<DeviceSettingException> { adb.restoreState(serial, listOf(SavedState(StateKey.FONT_SCALE, "1.0"))) }
            assertTrue("system/font_scale=1.3 (expected 1.0)" in failure.message.orEmpty(), failure.message)

            // Android writes an absent font_scale back at 1.0 after the delete: that is restored.
            stuck = null
            settings["font_scale"] = "1.3"
            reappear["font_scale"] = "1.0"
            adb.restoreState(serial, listOf(SavedState(StateKey.FONT_SCALE, null)))
            assertEquals("1.0", settings["font_scale"])
            // Any other value, or another setting written back, is not.
            reappear["font_scale"] = "1.1"
            assertFailsWith<DeviceSettingException> { adb.restoreState(serial, listOf(SavedState(StateKey.FONT_SCALE, null))) }
            reappear["user_rotation"] = "1.0"
            assertFailsWith<DeviceSettingException> { adb.restoreState(serial, listOf(SavedState(StateKey.USER_ROTATION, null))) }
        }

    @Test
    fun `a driver receiver broadcast that reached no receiver is sent again, a receiver failure is not`() =
        runBlocking<Unit> {
            var locale = "de-DE"
            val answers = ArrayDeque<String>()
            var broadcasts = 0
            val adb =
                testAdb(
                    ProcessStarter { command ->
                        val out =
                            when {
                                "broadcast" in command -> {
                                    broadcasts++
                                    val answer = answers.removeFirst()
                                    if (answer == "1") locale = command.last().trim('\'')
                                    "Broadcasting: Intent { flg=0x20 }\nBroadcast completed: result=$answer"
                                }

                                "system_locales" in command -> {
                                    locale
                                }

                                else -> {
                                    ""
                                }
                            }
                        FakeProcess(stdout = out)
                    },
                )
            // The driver process the first broadcast started was being killed: no receiver answered.
            answers += listOf("0", "1")
            adb.restoreState(serial, listOf(SavedState(StateKey.SystemLocales.id, "en-US")))
            assertEquals(2, broadcasts)
            assertEquals("en-US", locale)

            // Never answered: the restore fails after the last attempt, naming it.
            broadcasts = 0
            answers += listOf("0", "0", "0")
            val unanswered =
                assertFailsWith<AdbCommandException> { adb.restoreState(serial, listOf(SavedState(StateKey.SystemLocales.id, "fr-FR"))) }
            assertEquals(3, broadcasts)
            assertTrue("result=0 (after 3 attempts)" in unanswered.message.orEmpty(), unanswered.message)

            // The receiver's own failure is its answer: not sent again.
            broadcasts = 0
            answers += listOf("2")
            val failed =
                assertFailsWith<AdbCommandException> { adb.restoreState(serial, listOf(SavedState(StateKey.SystemLocales.id, "fr-FR"))) }
            assertEquals(1, broadcasts)
            assertTrue(failed.message.orEmpty().endsWith("result=2"), failed.message)
        }

    @Test
    fun `package presence accepts only successful paths or the known empty absence`() =
        runBlocking<Unit> {
            val commands = mutableListOf<List<String>>()
            assertFalse(scriptedAdb("", exitCode = 1, commands = commands).isInstalled(serial, "com.example"))
            assertEquals(listOf("fake-adb", "-s", serial, "shell", "pm", "path", "com.example"), commands.single())
            assertFalse(scriptedAdb("", exitCode = 0).isInstalled(serial, "com.example"))
            assertTrue(scriptedAdb("package:/data/app/base.apk\npackage:/data/app/split.apk").isInstalled(serial, "com.example"))
            for ((output, code) in listOf(
                "error: device offline" to 1,
                "Permission denied" to 1,
                "" to 2,
                "package:/data/app/base.apk" to 1,
            )) {
                assertFailsWith<AdbCommandException> { scriptedAdb(output, exitCode = code).isInstalled(serial, "com.example") }
            }
        }

    @Test
    fun `the version of an updated system app is the installed one`() =
        runBlocking<Unit> {
            val commands = mutableListOf<List<String>>()
            val dumpsys =
                """
                Packages:
                  Package [com.example] (1a2b3c):
                    versionCode=815410708 minSdk=32 targetSdk=37
                    versionName=159.0.8154
                Hidden system packages:
                  Package [com.example] (4d5e6f):
                    versionCode=567263637 minSdk=24 targetSdk=34
                    versionName=113.0
                """.trimIndent()
            assertEquals("159.0.8154" to 815410708L, scriptedAdb(dumpsys, commands = commands).appVersion(serial, "com.example"))
            assertEquals(listOf("fake-adb", "-s", serial, "shell", "dumpsys", "package", "com.example"), commands.single())
            val nameless = "Packages:\n    versionCode=3 minSdk=26\n    versionName=null"
            assertEquals("" to 3L, scriptedAdb(nameless).appVersion(serial, "com.example"))
            assertEquals(null, scriptedAdb("Queries:\nUnable to find package: com.example").appVersion(serial, "com.example"))
        }

    @Test
    fun `a permission reads as granted only from its own granted line`() =
        runBlocking<Unit> {
            val dumpsys =
                """
                install permissions:
                  android.permission.INTERNET: granted=true
                User 0: ceDataInode=1 installed=true
                  runtime permissions:
                    android.permission.CAMERA: granted=false, flags=[ USER_SENSITIVE_WHEN_GRANTED ]
                    android.permission.CAMERA_EXTRA: granted=true
                """.trimIndent()
            val adb = scriptedAdb(dumpsys)
            assertTrue(adb.isPermissionGranted(serial, "com.example", "android.permission.INTERNET"))
            assertFalse(adb.isPermissionGranted(serial, "com.example", "android.permission.CAMERA"))
            assertFalse(adb.isPermissionGranted(serial, "com.example", "android.permission.RECORD_AUDIO"))
        }

    @Test
    fun `installed APK digests hash every path pm lists and are empty when not installed`() =
        runBlocking<Unit> {
            val digest = "a".repeat(64)
            val split = "b".repeat(64)
            val commands = mutableListOf<List<String>>()
            val adb =
                testAdb(
                    ProcessStarter { command ->
                        commands += command
                        FakeProcess(
                            stdout = "package:/data/app/~~x/$DRIVER_PACKAGE-y/base.apk\npackage:/data/app/~~x/$DRIVER_PACKAGE-y/split_a.apk\ntap-pm-status:0\n$digest  /data/app/~~x/$DRIVER_PACKAGE-y/base.apk\n$split  /data/app/~~x/$DRIVER_PACKAGE-y/split_a.apk\n",
                        )
                    },
                )
            assertEquals(listOf(digest, split), adb.installedApkSha256(serial, DRIVER_PACKAGE))
            assertEquals(listOf("fake-adb", "-s", serial, "shell"), commands.single().take(4))
            assertTrue("pm path $DRIVER_PACKAGE" in commands.single().last())
            assertTrue("sha256sum" in commands.single().last())

            // `pm path` of a missing package prints nothing (and exits 1 on newer builds).
            val missing = mutableListOf<List<String>>()
            assertEquals(emptyList(), scriptedAdb("\ntap-pm-status:1\n", commands = missing).installedApkSha256(serial, DRIVER_PACKAGE))
            assertEquals(1, missing.size)
        }

    @Test
    fun `without a working sha256sum the APKs are pulled and hashed on the host`() =
        runBlocking<Unit> {
            val apk = byteArrayOf(1, 2, 3)
            for ((output, code) in listOf("/system/bin/sh: sha256sum: not found" to 127, "sha256sum: base.apk: Permission denied" to 0)) {
                val commands = mutableListOf<List<String>>()
                val adb =
                    testAdb(
                        ProcessStarter { command ->
                            commands += command
                            when (command[3]) {
                                "pull" -> FakeProcess().also { Files.write(Path.of(command.last()), apk) }
                                else -> FakeProcess(stdout = "package:/data/app/base.apk\ntap-pm-status:0\n$output", exitCode = code)
                            }
                        },
                    )
                assertEquals(listOf(BlobFrames.sha256Hex(apk)), adb.installedApkSha256(serial, DRIVER_PACKAGE))
                assertEquals(listOf("pull", "/data/app/base.apk"), commands.last().drop(3).take(2))
                assertFalse(Files.exists(Path.of(commands.last().last())), "the pulled copy is deleted")
            }
        }

    @Test
    fun `a failing pm path is an error, never not installed`() =
        runBlocking<Unit> {
            for ((output, code) in listOf(
                "error: device offline" to 1, // transport failure: no framing
                "\ntap-pm-status:2\n" to 0, // blank output with an unexpected listing status
                "Permission denied\ntap-pm-status:1\n" to 0,
                "package:/data/app/base.apk\ntap-pm-status:1\n" to 0,
            )) {
                assertFailsWith<AdbCommandException> {
                    scriptedAdb(output, exitCode = code).installedApkSha256(serial, DRIVER_PACKAGE)
                }
            }
        }

    @Test
    fun `single APK fast path preserves the following split package in the same shell`() =
        runBlocking<Unit> {
            val digest = "a".repeat(64)
            val shell = """
                pm() {
                    echo "package:/data/app/~~test-42==/${'$'}2/base.apk"
                    if [ "${'$'}2" = test ]; then echo "package:/data/app/test/split.apk"; fi
                }
                sha256sum() { echo "$digest  ${'$'}1"; }
            """.trimIndent()
            val adb = testAdb(ProcessStarter { command ->
                ProcessBuilder("sh", "-c", shell + "\n" + command.last()).start()
            })
            assertEquals(
                mapOf("driver" to listOf(digest), "test" to listOf(digest, digest)),
                adb.installedApksSha256(serial, listOf("driver", "test")),
            )
        }

    @Test
    fun `combined shell preserves paths and listing status and needs one round trip`() =
        runBlocking<Unit> {
            val dir = Files.createTempDirectory("tap APK's ")
            val apk = Files.write(dir.resolve("base.apk"), byteArrayOf(1, 2, 3))
            try {
                val commands = mutableListOf<List<String>>()
                for ((listing, code) in listOf("package:$apk" to 0, "" to 0, "" to 1, "" to 2, "Permission denied" to 1)) {
                    val adb =
                        testAdb(
                            ProcessStarter { command ->
                                commands += command
                                val quoted = "'" + listing.replace("'", "'\\''") + "'"
                                ProcessBuilder("sh", "-c", "pm() { printf '%s\\n' $quoted; return $code; }; " + command.last()).start()
                            },
                        )
                    if (code == 2 || listing == "Permission denied") {
                        assertFailsWith<AdbCommandException> { adb.installedApkSha256(serial, DRIVER_PACKAGE) }
                    } else {
                        assertEquals(
                            if (listing.isEmpty()) emptyList() else listOf(BlobFrames.sha256Hex(Files.readAllBytes(apk))),
                            adb.installedApkSha256(serial, DRIVER_PACKAGE),
                        )
                    }
                }
                assertEquals(5, commands.size)
            } finally {
                Files.deleteIfExists(apk)
                Files.deleteIfExists(dir)
            }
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
    fun `launcher activity is the last resolved component of the package or null`() =
        runTest {
            val cmd = "shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER com.example"
            val adb = FakeAdb(mapOf(cmd to ok("priority=0 preferredOrder=0 match=0x108000\ncom.example/.MainActivity")))
            assertEquals("com.example/.MainActivity", adb.launcherActivity(serial, "com.example"))
            val none = FakeAdb(mapOf(cmd to ok("No activity found")))
            assertNull(none.launcherActivity(serial, "com.example"))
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
            assertTrue(adb.isInstalled(serial, "com.example"))
            assertEquals(listOf("$serial: shell pm path com.example"), adb.calls)
        }

    @Test
    @OptIn(RawAdb::class)
    fun `local timeout keeps the documented message and reaps the child`() =
        runBlocking<Unit> {
            val starter = SwitchableProcessStarter { error("no process expected yet") }
            val adbHooks = TestAdbHooks()
            val adb = testAdb(starter, adbHooks)
            val child = FakeProcess(stdout = "partial", exitDelayMs = FakeProcess.NEVER)
            starter.delegate = ProcessStarter { child }
            val failure =
                assertFailsWith<AdbTimeoutException> {
                    adb.runResult(serial, "shell", "sleep", "30", timeoutMs = 100)
                }
            assertTrue("timed out" in failure.message.orEmpty(), failure.message.orEmpty())
            assertTrue(
                child.destroyed.get() || child.destroyedForcibly.get(),
                "timed-out child must be destroyed",
            )
            withTimeout(2_000) { while (child.isAlive) delay(10) }
            assertTrue(child.stdinClosed.get(), "timed-out child stdin must close")
            assertTrue(child.stdoutClosed.get(), "timed-out child stdout must close")
            assertTrue(child.stderrClosed.get(), "timed-out child stderr must close")
        }

    @Test
    fun `enclosing timeout stays cancellation and still reaps the child`() =
        runBlocking<Unit> {
            val starter = SwitchableProcessStarter { error("no process expected yet") }
            val adbHooks = TestAdbHooks()
            val adb = testAdb(starter, adbHooks)
            val child = FakeProcess(stdout = "", exitDelayMs = FakeProcess.NEVER)
            starter.delegate = ProcessStarter { child }
            assertFailsWith<CancellationException> {
                withTimeout(200) { adb.devices(timeoutMs = 30_000) }
            }
            assertTrue(
                child.destroyed.get() || child.destroyedForcibly.get(),
                "cancelled child must be destroyed",
            )
            withTimeout(2_000) { while (child.isAlive) delay(10) }
            assertTrue(child.stdinClosed.get(), "cancelled child stdin must close")
            assertTrue(child.stdoutClosed.get(), "cancelled child stdout must close")
            assertTrue(child.stderrClosed.get(), "cancelled child stderr must close")
        }

    @Test
    fun `cancellation during process start cannot discard the created child`() =
        runBlocking<Unit> {
            val starter = SwitchableProcessStarter { error("no process expected yet") }
            val adbHooks = TestAdbHooks()
            val adb = testAdb(starter, adbHooks)
            val child = FakeProcess(exitDelayMs = FakeProcess.NEVER)
            val published = CountDownLatch(1)
            val releaseReturn = CountDownLatch(1)
            starter.delegate =
                ProcessStarter {
                    published.countDown()
                    check(releaseReturn.await(5, TimeUnit.SECONDS))
                    child
                }
            val running = async(Dispatchers.IO) { adb.devices(timeoutMs = 30_000) }
            assertTrue(published.await(2, TimeUnit.SECONDS), "starter did not publish child")
            val original = CancellationException("original cancellation")
            running.cancel(original)
            assertFalse(running.isCompleted, "ownership installation must finish before cancellation")
            releaseReturn.countDown()
            val thrown = assertFailsWith<CancellationException> { running.await() }
            assertEquals(original.message, thrown.message)
            assertTrue(child.destroyed.get() || child.destroyedForcibly.get())
            assertFalse(child.isAlive)
            assertTrue(child.stdinClosed.get())
            assertTrue(child.stdoutClosed.get())
            assertTrue(child.stderrClosed.get())
        }

    @Test
    @OptIn(RawAdb::class)
    fun `successful process returns trimmed output through the real path`() =
        runBlocking<Unit> {
            val starter = SwitchableProcessStarter { error("no process expected yet") }
            val adbHooks = TestAdbHooks()
            val adb = testAdb(starter, adbHooks)
            starter.delegate =
                ProcessStarter { FakeProcess(stdout = "  hello\n", exitCode = 0) }
            assertEquals("hello", adb.run(serial, "shell", "echo", "hello"))
        }

    @Test
    fun `cancelled call with a blocking drain returns within the aggregate reap bound as uncertain`() =
        runBlocking<Unit> {
            val starter = SwitchableProcessStarter { error("no process expected yet") }
            val adbHooks = TestAdbHooks()
            val adb = testAdb(starter, adbHooks)
            // Aggregate-bound coverage: a drain that ignores close plus a child that survives
            // destroy plus a timed wait that actually consumes its supplied timeout exercises the
            // drain join AND the process wait/destroy under the single ADB_REAP_TIMEOUT_MS
            // deadline. Separate per-step budgets would consume the timeout twice (drain budget
            // plus process budget); the upper bound below fails that old behavior while the lower
            // bound proves the reap actually shares one deadline instead of returning instantly.
            val child =
                FakeProcess(
                    stdout = "",
                    exitDelayMs = FakeProcess.NEVER,
                    survivesDestroy = true,
                    blockingStdout = true,
                    timedWaitAlwaysFalse = true,
                    timedWaitConsumesTimeout = true,
                )
            starter.delegate = ProcessStarter { child }
            try {
                val started = System.nanoTime()
                val failure =
                    assertFailsWith<AdbReapUncertainException> {
                        withTimeout(200) { adb.devices(timeoutMs = 30_000) }
                    }
                val elapsedMs = (System.nanoTime() - started) / 1_000_000L
                // Aggregate bound: one ADB_REAP_TIMEOUT_MS deadline shared by drain join plus
                // process wait/destroy, plus the 200ms outer timeout. A two-budget implementation
                // would take ~200 + 2*ADB_REAP_TIMEOUT_MS; CI scheduling slack stays in the margin.
                assertTrue(
                    elapsedMs >= 200 + ADB_REAP_TIMEOUT_MS - 1_000,
                    "cancelled call took only ${elapsedMs}ms; the shared reap deadline must be consumed",
                )
                assertTrue(
                    elapsedMs < 200 + ADB_REAP_TIMEOUT_MS + 1_500,
                    "cancelled call took ${elapsedMs}ms; the aggregate reap deadline is " +
                        "${ADB_REAP_TIMEOUT_MS}ms plus the 200ms outer timeout",
                )
                assertTrue(
                    "survived bounded reap" in failure.message.orEmpty(),
                    failure.message.orEmpty(),
                )
                // The original cancellation rides in the message: cancellation machinery may drop
                // the suppressed chain on delivery, but the report must still name it.
                assertTrue(
                    "Timed out waiting for 200 ms" in failure.message.orEmpty(),
                    failure.message.orEmpty(),
                )
                assertTrue(child.destroyed.get() || child.destroyedForcibly.get())
                assertTrue(child.stdinClosed.get())
                assertTrue(child.stdoutClosed.get())
                assertTrue(child.stderrClosed.get())
            } finally {
                child.releaseStdout()
                child.forceExit()
            }
            // The owned drain executor is shut down: the released child still answers a later call.
            // Poll for recovery: the released drain completes asynchronously, so the first admit
            // after release may still prune-and-reject before the completion lands.
            starter.delegate = ProcessStarter { FakeProcess(stdout = "List of devices attached\n", exitCode = 0) }
            val recovered =
                withTimeout(10_000) {
                    while (true) {
                        val attempt = runCatching { adb.devices(timeoutMs = 5_000) }
                        if (attempt.isSuccess) break
                        check(attempt.exceptionOrNull() is AdbRunnerGatedException)
                        delay(10)
                    }
                }
            assertEquals(emptyList(), adb.devices(timeoutMs = 30_000))
        }

    @Test
    fun `unreaped drain gates further starts until it completes then recovers`() =
        runBlocking<Unit> {
            val starter = SwitchableProcessStarter { error("no process expected yet") }
            val adbHooks = TestAdbHooks()
            val adb = testAdb(starter, adbHooks)
            val starts =
                java.util.concurrent.atomic
                    .AtomicInteger(0)
            val blocked = FakeProcess(stdout = "", exitDelayMs = FakeProcess.NEVER, blockingStdout = true)
            starter.delegate =
                ProcessStarter {
                    if (starts.incrementAndGet() == 1) {
                        blocked
                    } else {
                        FakeProcess(stdout = "List of devices attached\n", exitCode = 0)
                    }
                }

            fun drainThreads(): Int = Thread.getAllStackTraces().keys.count { it.name == "adb-output-drain" && it.isAlive }
            // First call leaves its drain blocked: typed reap uncertainty, gate installed.
            assertFailsWith<AdbReapUncertainException> {
                withTimeout(200) { adb.devices(timeoutMs = 30_000) }
            }
            assertEquals(1, starts.get())
            assertTrue(adb.isReapGated(), "unreaped drain must gate the runner")
            // Repeated calls are rejected before start: no additional processes or drains.
            // Temporary gate, never uncertainty: the gated command never started, so it must not
            // poison — it carries the attempted serial and the blocking residual for diagnostics.
            repeat(3) {
                val gated =
                    assertFailsWith<AdbRunnerGatedException> {
                        adb.devices(timeoutMs = 5_000)
                    }
                assertTrue("gated" in gated.message.orEmpty(), gated.message.orEmpty())
            }
            assertEquals(1, starts.get(), "gated calls must not start new processes")
            // Release the residual: the gate clears, the old executor terminates, reuse succeeds.
            // The released drain completes asynchronously, so the first calls after release may
            // still be gated: poll until one is admitted.
            blocked.releaseStdout()
            blocked.forceExit()
            val reused =
                withTimeout(10_000) {
                    var attempt = runCatching { adb.devices(timeoutMs = 5_000) }
                    while (attempt.isFailure) {
                        check(attempt.exceptionOrNull() is AdbRunnerGatedException)
                        delay(10)
                        attempt = runCatching { adb.devices(timeoutMs = 5_000) }
                    }
                    attempt.getOrThrow()
                }
            assertEquals(emptyList(), reused)
            assertEquals(2, starts.get())
            assertFalse(adb.isReapGated(), "gate must clear once the residual completes")
            withTimeout(5_000) {
                while (drainThreads() > 0) delay(10)
            }
        }

    @Test
    fun `concurrent starters never exceed the fixed residual cap and permits recover without ABA`() =
        runBlocking<Unit> {
            val starter = SwitchableProcessStarter { error("no process expected yet") }
            val adbHooks = TestAdbHooks()
            val adb = testAdb(starter, adbHooks)
            val starts =
                java.util.concurrent.atomic
                    .AtomicInteger(0)
            val enteredStart = java.util.concurrent.CountDownLatch(1)
            val releaseStart = java.util.concurrent.CountDownLatch(1)
            val residuals = java.util.concurrent.CopyOnWriteArrayList<FakeProcess>()
            starter.delegate =
                ProcessStarter {
                    val n = starts.incrementAndGet()
                    if (n == 1) {
                        enteredStart.countDown()
                        check(releaseStart.await(5, TimeUnit.SECONDS))
                    }
                    // Every admitted starter leaves an unreapable residual: a blocked drain plus a
                    // child that survives destroy, so admission — not cleanup — bounds the count.
                    FakeProcess(
                        stdout = "",
                        exitDelayMs = FakeProcess.NEVER,
                        survivesDestroy = true,
                        blockingStdout = true,
                        timedWaitAlwaysFalse = true,
                    ).also(residuals::add)
                }
            try {
                val callerCount = 4
                val outcomes = java.util.concurrent.CopyOnWriteArrayList<Result<List<String>>>()
                val jobs =
                    (1..callerCount).map {
                        async(Dispatchers.IO) {
                            // Short local deadline: the admitted holder times out fast and leaves its
                            // residual; waiters observe the residual and reject instead of timing out.
                            outcomes.add(runCatching { withTimeout(15_000) { adb.devices(timeoutMs = 300) } })
                        }
                    }
                assertTrue(enteredStart.await(5, TimeUnit.SECONDS), "first starter never ran")
                releaseStart.countDown()
                withTimeout(20_000) { jobs.forEach { it.join() } }
                assertEquals(callerCount, outcomes.size)
                // Fixed cap: one lane (serial-less `devices`), so process starts and residual
                // workers never exceed ADB_PERMITS_PER_SERIAL.
                assertTrue(starts.get() <= ADB_PERMITS_PER_SERIAL, "started ${starts.get()} with cap $ADB_PERMITS_PER_SERIAL")
                assertTrue(adb.admittedTokenCount() <= ADB_PERMITS_PER_SERIAL)
                val uncertain = outcomes.count { it.exceptionOrNull() is AdbReapUncertainException }
                val gated = outcomes.count { it.exceptionOrNull() is AdbRunnerGatedException }
                assertEquals(callerCount, uncertain + gated, "every caller is uncertain-started or temporarily gated: $outcomes")
                assertTrue(uncertain >= 1, "at least one starter must hold the residual")
                // Gated diagnostics: attempted serial preserved (devices has none) and the blocker named.
                outcomes.mapNotNull { it.exceptionOrNull() as? AdbRunnerGatedException }.forEach { gate ->
                    assertTrue(gate.blockingCommand.isNotEmpty())
                }
                // Release every residual: each token frees only its own permit (no ABA) and the
                // runner recovers for a proven call.
                residuals.forEach {
                    it.releaseStdout()
                    it.forceExit()
                }
                starter.delegate = ProcessStarter { FakeProcess(stdout = "List of devices attached\n", exitCode = 0) }
                withTimeout(10_000) {
                    while (true) {
                        val attempt = runCatching { adb.devices(timeoutMs = 5_000) }
                        if (attempt.isSuccess) break
                        check(attempt.exceptionOrNull() is AdbRunnerGatedException)
                        delay(10)
                    }
                }
                assertFalse(adb.isReapGated())
            } finally {
                releaseStart.countDown()
                residuals.forEach {
                    runCatching { it.releaseStdout() }
                    runCatching { it.forceExit() }
                }
            }
        }

    @Test
    fun `queued admission is cancellable before process start`() =
        runBlocking<Unit> {
            val starter = SwitchableProcessStarter { error("no process expected yet") }
            val adbHooks = TestAdbHooks()
            val adb = testAdb(starter, adbHooks)
            val starts =
                java.util.concurrent.atomic
                    .AtomicInteger(0)
            val enteredStart = java.util.concurrent.CountDownLatch(1)
            val releaseStart = java.util.concurrent.CountDownLatch(1)
            starter.delegate =
                ProcessStarter {
                    starts.incrementAndGet()
                    enteredStart.countDown()
                    check(releaseStart.await(5, TimeUnit.SECONDS))
                    FakeProcess(stdout = "List of devices attached\n", exitCode = 0)
                }
            val first = async(Dispatchers.IO) { adb.devices(timeoutMs = 30_000) }
            assertTrue(enteredStart.await(5, TimeUnit.SECONDS))
            // Explicit barrier: the probe proves the second coroutine entered the admission wait
            // before it is cancelled, so the test never races the wait loop.
            val enteredAdmissionWait = CompletableDeferred<Unit>()
            adbHooks.onAdmissionWaitCall = { enteredAdmissionWait.complete(Unit) }
            // A second caller queued on admission/Mutex never starts when cancelled first.
            val second = async(Dispatchers.IO) { adb.devices(timeoutMs = 30_000) }
            withTimeout(2_000) { enteredAdmissionWait.await() }
            second.cancel(CancellationException("queued admission cancelled"))
            assertFailsWith<CancellationException> { second.await() }
            releaseStart.countDown()
            assertEquals(emptyList(), withTimeout(5_000) { first.await() })
            assertEquals(1, starts.get(), "cancelled queued caller must never start a process")
        }

    @Test
    @OptIn(RawAdb::class)
    fun `a cancelled emulator mutation cannot dispatch after the serial lane becomes free`() =
        runBlocking<Unit> {
            val hooks = TestAdbHooks()
            val enteredAdmissionWait = CompletableDeferred<Unit>()
            val enteredStart = java.util.concurrent.CountDownLatch(1)
            val releaseStart = java.util.concurrent.CountDownLatch(1)
            val started = mutableListOf<List<String>>()
            hooks.onAdmissionWaitCall = { enteredAdmissionWait.complete(Unit) }
            val adb = testAdb(ProcessStarter { command ->
                synchronized(started) { started += command }
                enteredStart.countDown()
                check(releaseStart.await(5, TimeUnit.SECONDS))
                FakeProcess(stdout = "OK\n", exitCode = 0)
            }, hooks)
            val serial = "emulator-5554"
            val first = async(Dispatchers.IO) { adb.run(serial, "shell", "getprop") }
            try {
                assertTrue(enteredStart.await(5, TimeUnit.SECONDS))
                val sms = async(Dispatchers.IO) { adb.emulatorCommand(serial, true, "sms", "send", "5550100", "fixture") }
                withTimeout(2_000) { enteredAdmissionWait.await() }
                sms.cancel()
                releaseStart.countDown()
                assertFailsWith<CancellationException> { withTimeout(2_000) { sms.await() } }
                assertEquals("OK", withTimeout(5_000) { first.await() })
                assertEquals(1, synchronized(started) { started.size })
            } finally {
                releaseStart.countDown()
            }
        }

    @Test
    @OptIn(RawAdb::class)
    fun `a residual gates only its own serial and another serial keeps running`() =
        runBlocking<Unit> {
            val serialA = "serial-A"
            val serialB = "serial-B"
            val starter = SwitchableProcessStarter { error("no process expected yet") }
            val adbHooks = TestAdbHooks()
            val adb = testAdb(starter, adbHooks)
            val starts =
                java.util.concurrent.atomic
                    .AtomicInteger(0)
            val residual = FakeProcess(stdout = "", exitDelayMs = FakeProcess.NEVER, blockingStdout = true)
            starter.delegate =
                ProcessStarter { command ->
                    starts.incrementAndGet()
                    if (serialA in command) residual else FakeProcess(stdout = "4242\n", exitCode = 0)
                }
            try {
                // Poison A: this started command leaves an unresolved residual in A's lane.
                assertFailsWith<AdbReapUncertainException> {
                    withTimeout(5_000) { adb.run(serialA, "shell", "pidof", "com.example", timeoutMs = 30_000) }
                }
                assertEquals(1, starts.get())
                // A is gated without a process start: typed temporary rejection, never uncertainty.
                val gated =
                    assertFailsWith<AdbRunnerGatedException> {
                        adb.run(serialA, "shell", "pidof", "com.example", timeoutMs = 5_000)
                    }
                assertEquals(serialA, gated.attemptSerial)
                assertEquals(serialA, gated.blockingSerial)
                assertTrue(gated.blockingCommand.joinToString(" ").contains("pidof"))
                assertEquals(1, starts.get(), "gated serial must not start a process")
                // B's lane is independent: it runs while A's residual is unresolved.
                assertEquals("4242", adb.run(serialB, "shell", "pidof", "com.example", timeoutMs = 5_000))
                assertEquals(2, starts.get())
                // Release A: the residual's own token frees its own permit (no ABA) and A recovers.
                residual.releaseStdout()
                residual.forceExit()
                withTimeout(10_000) {
                    while (true) {
                        val attempt = runCatching { adb.run(serialA, "shell", "pidof", "com.example", timeoutMs = 5_000) }
                        if (attempt.isSuccess) break
                        check(attempt.exceptionOrNull() is AdbRunnerGatedException)
                        delay(10)
                    }
                }
                assertFalse(adb.isReapGated())
            } finally {
                runCatching { residual.releaseStdout() }
                runCatching { residual.forceExit() }
            }
        }

    @Test
    @OptIn(RawAdb::class)
    fun `different serials run concurrently while one serial stays single-flight`() =
        runBlocking<Unit> {
            val starter = SwitchableProcessStarter { error("no process expected yet") }
            val adbHooks = TestAdbHooks()
            val adb = testAdb(starter, adbHooks)
            val running = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()
            val peakPerSerial = java.util.concurrent.ConcurrentHashMap<String, Int>()
            val bothStarted = CountDownLatch(2)
            val release = CountDownLatch(1)
            starter.delegate =
                ProcessStarter { command ->
                    val serial = command[2]
                    val now =
                        running
                            .computeIfAbsent(serial) {
                                java.util.concurrent.atomic
                                    .AtomicInteger()
                            }.incrementAndGet()
                    peakPerSerial.merge(serial, now, ::maxOf)
                    bothStarted.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                    running.getValue(serial).decrementAndGet()
                    FakeProcess(stdout = "ok\n", exitCode = 0)
                }
            val calls =
                listOf("serial-A", "serial-B", "serial-A").map { serial ->
                    async(Dispatchers.IO) { adb.run(serial, "shell", "true", timeoutMs = 10_000) }
                }
            // A and B are both inside process start at once: no global serialization.
            assertTrue(bothStarted.await(5, TimeUnit.SECONDS), "two serials must run concurrently")
            release.countDown()
            calls.forEach { assertEquals("ok", withTimeout(10_000) { it.await() }) }
            assertEquals(1, peakPerSerial["serial-A"], "one serial never runs two commands at once")
            assertEquals(0, adb.admittedTokenCount())
        }

    @Test
    @OptIn(RawAdb::class)
    fun `a global cap held only by residuals rejects further serials`() =
        runBlocking<Unit> {
            val starter = SwitchableProcessStarter { error("no process expected yet") }
            val adbHooks = TestAdbHooks()
            val adb = testAdb(starter, adbHooks)
            val residuals = java.util.concurrent.CopyOnWriteArrayList<FakeProcess>()
            starter.delegate =
                ProcessStarter {
                    FakeProcess(stdout = "", exitDelayMs = FakeProcess.NEVER, blockingStdout = true).also(residuals::add)
                }
            try {
                repeat(ADB_GLOBAL_PERMITS) { index ->
                    assertFailsWith<AdbReapUncertainException> {
                        withTimeout(5_000) { adb.run("serial-$index", "shell", "true", timeoutMs = 30_000) }
                    }
                }
                assertEquals(ADB_GLOBAL_PERMITS, adb.admittedTokenCount())
                val gated =
                    assertFailsWith<AdbRunnerGatedException> {
                        adb.run("serial-fresh", "shell", "true", timeoutMs = 5_000)
                    }
                assertEquals("serial-fresh", gated.attemptSerial)
                assertEquals(ADB_GLOBAL_PERMITS, residuals.size, "a gated call must not start a process")
            } finally {
                residuals.forEach {
                    runCatching { it.releaseStdout() }
                    runCatching { it.forceExit() }
                }
            }
        }

    @Test
    fun `cancelled proven reap still releases its exact token`() =
        runBlocking<Unit> {
            val starter = SwitchableProcessStarter { error("no process expected yet") }
            val adbHooks = TestAdbHooks()
            val adb = testAdb(starter, adbHooks)
            // Suspend-friendly barriers: the test thread is the op's event loop, so nothing here
            // may block it (no latch await on this thread); the starter itself runs on Dispatchers.IO.
            val enteredStart = AtomicBoolean(false)
            val releaseStart = CountDownLatch(1)
            starter.delegate =
                ProcessStarter {
                    enteredStart.set(true)
                    check(releaseStart.await(5, TimeUnit.SECONDS))
                    FakeProcess(stdout = "List of devices attached\n", exitCode = 0)
                }
            // Deterministic barrier: the operation admits first and parks in the starter; it is
            // cancelled there, and its proven release then parks in the bookkeeping hook, so the
            // release must survive a suspension under an already-cancelled owner (a cancellable
            // bookkeeping step would leak the token and mask the cancellation). The outcome
            // travels through a separate deferred because awaiting a coroutine cancelled by the
            // test itself always rethrows the cancellation instead of the block's result.
            val holderRelease = CompletableDeferred<Unit>()
            val bookkeepingAttempted = CompletableDeferred<Unit>()
            adbHooks.onBeforeAdmissionBookkeeping = {
                bookkeepingAttempted.complete(Unit)
                holderRelease.await()
            }
            val outcome = CompletableDeferred<Result<List<String>>>()
            val op = async { outcome.complete(runCatching { adb.devices(timeoutMs = 30_000) }) }
            withTimeout(5_000) {
                while (!enteredStart.get()) delay(10)
            }
            val original = CancellationException("proven reap cancelled")
            op.cancel(original)
            releaseStart.countDown()
            withTimeout(5_000) { bookkeepingAttempted.await() }
            assertFalse(op.isCompleted, "proven release must pend on the barrier")
            holderRelease.complete(Unit)
            val result = withTimeout(5_000) { outcome.await() }
            val thrown = assertFailsWith<CancellationException> { result.getOrThrow() }
            assertEquals(original.message, thrown.message, "original cancellation must survive bookkeeping")
            assertEquals(0, adb.admittedTokenCount(), "proven token must return to zero")
            assertFalse(adb.isReapGated())
            // The runner is reusable: a later proven call succeeds with no gate.
            starter.delegate = ProcessStarter { FakeProcess(stdout = "List of devices attached\n", exitCode = 0) }
            assertEquals(emptyList(), adb.devices(timeoutMs = 5_000))
        }

    @Test
    fun `cancelled uncertain reap transfers its exact token to the residual gate`() =
        runBlocking<Unit> {
            val starter = SwitchableProcessStarter { error("no process expected yet") }
            val adbHooks = TestAdbHooks()
            val adb = testAdb(starter, adbHooks)
            val residual =
                FakeProcess(
                    stdout = "",
                    exitDelayMs = FakeProcess.NEVER,
                    survivesDestroy = true,
                    blockingStdout = true,
                    timedWaitAlwaysFalse = true,
                )
            var starts = 0
            starter.delegate =
                ProcessStarter {
                    starts++
                    residual
                }
            val holderRelease = CompletableDeferred<Unit>()
            val bookkeepingAttempted = CompletableDeferred<Unit>()
            adbHooks.onBeforeAdmissionBookkeeping = {
                bookkeepingAttempted.complete(Unit)
                holderRelease.await()
            }
            val outcome = CompletableDeferred<Result<List<String>>>()
            val op = async { outcome.complete(runCatching { adb.devices(timeoutMs = 30_000) }) }
            // The operation admitted; once cancelled, the reap's residual transfer parks in the
            // bookkeeping hook, so it must land under cancellation.
            withTimeout(2_000) {
                while (adb.admittedTokenCount() != 1) delay(10)
            }
            op.cancel(CancellationException("uncertain reap cancelled"))
            withTimeout(10_000) { bookkeepingAttempted.await() }
            assertFalse(op.isCompleted, "uncertain transfer must pend on the barrier")
            holderRelease.complete(Unit)
            val result = withTimeout(10_000) { outcome.await() }
            val failure = assertFailsWith<AdbReapUncertainException> { result.getOrThrow() }
            assertTrue("survived bounded reap" in failure.message.orEmpty(), failure.message.orEmpty())
            // The exact token stays gated until its own process/drain resolves: a second start is
            // rejected and never starts a process.
            assertTrue(adb.isReapGated(), "uncertain token must gate the runner")
            assertEquals(1, adb.admittedTokenCount())
            assertFailsWith<AdbRunnerGatedException> { adb.devices(timeoutMs = 5_000) }
            assertEquals(1, starts, "no second process starts while the residual is unresolved")
            // Resolving the exact process/drain clears the gate and the runner recovers.
            residual.releaseStdout()
            residual.forceExit()
            starter.delegate = ProcessStarter { FakeProcess(stdout = "List of devices attached\n", exitCode = 0) }
            withTimeout(10_000) {
                while (true) {
                    val attempt = runCatching { adb.devices(timeoutMs = 5_000) }
                    if (attempt.isSuccess) break
                    check(attempt.exceptionOrNull() is AdbRunnerGatedException)
                    delay(10)
                }
            }
            assertFalse(adb.isReapGated())
        }
}
