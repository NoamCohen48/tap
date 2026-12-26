package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.IntentExtra
import io.github.noamcohen48.tap.protocol.ErrorDetail
import io.github.noamcohen48.tap.protocol.Responses
import java.security.SecureRandom
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class AppLifecycleTest : DeviceSessionFixture() {
    @Test fun `app usage reads one dump for the exact package`() = runBlocking<Unit> {
        openWithDriver("usage", FakeDeviceState()) { session, adb, _ ->
            val base = adb.responder
            adb.responder = { serial, command ->
                when {
                    command == "shell am get-current-user" -> ok("0")
                    // The package filter is a substring match, so a longer name comes back too.
                    "pm list packages -U" in command -> ok("package:test.app.other uid:10300\npackage:test.app uid:10201\n")
                    "dumpsys sensorservice" in command -> ok(
                        "1 active connections\nConnection Number: 0\n\t test.app.L | WakeLockRefCount 0 | uid 10201 | cache size 0\n" +
                            "\t Light 0x00000001 | status: active | pending flush events 0\n0 direct connections\n",
                    )
                    "cmd appops get --user 0 test.app" in command -> ok("CAMERA: allow\n")
                    else -> base?.invoke(serial, command)
                }
            }
            val before = adb.calls.size
            assertEquals("Light", session.androidSystem.listSensorListeners("test.app").single().sensor)
            assertEquals(1, adb.calls.drop(before).count { "dumpsys" in it })
            assertEquals("CAMERA", session.androidSystem.listAppOps("test.app").single().name)

            assertFailsWith<AndroidSystemException> { session.androidSystem.listSensorListeners("test.missing") }
            assertFailsWith<AndroidSystemException> { session.androidSystem.listAppOps("test.missing") }
            assertFailsWith<IllegalArgumentException> { session.androidSystem.listWakeLocks("not a package") }
            session.close()
        }
    }

    @Test
    fun `fragment stack asks for a component prefix that Android cannot run as a command`() = runBlocking<Unit> {
        openWithState("fragment-stack", FakeDeviceState(emptyMap())) { session, adb ->
            val base = adb.responder
            adb.responder = { serial, command ->
                // Without the slash Android would restart its framework: no activity matches this name.
                if (command == "shell dumpsys activity restart/") {
                    Adb.Result(0, "Bad activity command, or no activities match: restart/")
                } else {
                    base?.invoke(serial, command)
                }
            }
            assertEquals(emptyList(), session.androidSystem.fragmentStack("restart"))
            assertFailsWith<IllegalArgumentException> { session.androidSystem.fragmentStack("test.app; reboot") }
            assertEquals(1, adb.calls.count { "dumpsys activity restart" in it })
        }
    }

    @Test
    fun `the foreground activity reads both dumpsys layouts and expands a short class name`() =
        runBlocking<Unit> {
            val state = FakeDeviceState()
            val adb = FakeAdb().apply { responder = { _, command -> state.answer(command) } }
            assertEquals(null, adb.activities.foregroundActivity("serial"))
            for (legacy in listOf(false, true)) {
                state.legacyActivityDump = legacy
                state.resumedActivity = "io.example/.ui.MainActivity"
                assertEquals("io.example" to "io.example.ui.MainActivity", adb.activities.foregroundActivity("serial"))
                state.resumedActivity = "com.android.settings/com.android.settings.SubSettings"
                assertEquals("com.android.settings" to "com.android.settings.SubSettings", adb.activities.foregroundActivity("serial"))
            }
        }

    @Test
    fun `am start output is judged by line prefix, not by substring`() {
        val ok =
            """
            Starting: Intent { cmp=com.x.exceptions/.ErrorActivity }
            Status: ok
            LaunchState: COLD
            Activity: com.x.exceptions/.ErrorActivity
            TotalTime: 412
            Complete
            """.trimIndent()
        assertNull(AmStartOutput.failure(ok))
        assertNull(AmStartOutput.failure("Starting: Intent { cmp=a/.B }\nStatus: timeout\nComplete"))
        assertNull(
            AmStartOutput.failure(
                "Warning: Activity not started, its current task has been brought to the front\nStatus: ok",
            ),
        )
        assertEquals(
            "Error: Activity class {com.example/.Missing} does not exist.",
            AmStartOutput.failure(
                "Starting: Intent { cmp=com.example/.Missing }\nError: Activity class {com.example/.Missing} does not exist.",
            ),
        )
        assertEquals("Error type 3", AmStartOutput.failure("Starting: x\nError type 3\nError: nope"))
        assertEquals(
            "java.lang.SecurityException: Permission Denial: starting Intent",
            AmStartOutput.failure("Starting: x\njava.lang.SecurityException: Permission Denial: starting Intent"),
        )
        assertEquals("Status: error", AmStartOutput.failure("Starting: x\nStatus: error"))
        assertEquals("com.x.exceptions/.ErrorActivity", AmStartOutput.activity(ok))
        assertNull(AmStartOutput.activity("Starting: Intent { cmp=a/.B }\nStatus: ok\nComplete"))
        assertNull(AmStartOutput.activity("Status: ok\nActivity: unknown\nComplete"))
    }

    @Test
    fun `clearData stops the app first and returns only once its activity is destroyed too`() =
        runBlocking<Unit> {
            val secret = ByteArray(32).also(SecureRandom()::nextBytes)
            val fake = FakeDriverServer("session-clear-data", 1, secret, acceptAnySession = true)
            try {
                val adb = openAdb(fake.port)
                val session = openSession(adb, fake)
                val exiting = "    * Hist  #0: ActivityRecord{1017c6d u0 com.example/.Main t794 f} isExiting}"
                val priorResponder = adb.responder
                adb.responder = { serial, command ->
                    when (command) {
                        "shell am force-stop com.example" -> {
                            ok("")
                        }

                        "shell pm clear com.example" -> {
                            ok("Success")
                        }

                        "shell getprop ro.build.version.sdk" -> {
                            ok("34")
                        }

                        // The device gave up waiting (exit 124): the clear still succeeded.
                        "shell timeout 1 am wait-for-broadcast-barrier" -> {
                            Adb.Result(124, "")
                        }

                        "shell pidof com.example" -> {
                            Adb.Result(1, "")
                        }

                        // The process is gone at once; the record outlives it for two polls.
                        "shell dumpsys activity activities" -> {
                            ok(if (adb.calls.count { "dumpsys activity" in it } <= 2) exiting else "")
                        }

                        else -> {
                            priorResponder?.invoke(serial, command)
                        }
                    }
                }
                withTimeout(5_000) { session.app("com.example").clearData(timeoutMs = 2_000) }
                // Force-stopped and gone before `pm clear`, so it removes no finishing activity.
                val lifecycle =
                    adb.calls.filter {
                        "force-stop com.example" in it || "pm clear" in it || "dumpsys activity activities" in it ||
                            "broadcast-barrier" in it
                    }
                // Last, Android's own notice of it is delivered: a late one cancels the next launch's notifications.
                assertEquals(
                    listOf("force-stop", "dumpsys", "dumpsys", "dumpsys", "pm clear", "dumpsys", "broadcast-barrier"),
                    lifecycle.map { call -> listOf("force-stop", "pm clear", "dumpsys", "broadcast-barrier").first { it in call } },
                )

                // A record that never goes is a timeout naming it, not a silent return.
                adb.responder = { serial, command ->
                    when (command) {
                        "shell am force-stop com.example" -> ok("")
                        "shell pidof com.example" -> Adb.Result(1, "")
                        "shell dumpsys activity activities" -> ok(exiting)
                        else -> priorResponder?.invoke(serial, command)
                    }
                }
                val timeout = assertFailsWith<HostWaitTimeoutException> { session.app("com.example").forceStop(timeoutMs = 300) }
                assertTrue("a task or activity still being removed" in timeout.message.orEmpty(), timeout.message)
                session.close(timeoutMs = 5_000)
            } finally {
                fake.close()
            }
        }

    @Test
    fun `forceStop does not wait for broadcasts below API 34`() =
        runBlocking<Unit> {
            val secret = ByteArray(32).also(SecureRandom()::nextBytes)
            val fake = FakeDriverServer("session-stop-api33", 1, secret, acceptAnySession = true)
            try {
                val adb = openAdb(fake.port)
                val priorResponder = adb.responder
                adb.responder = { serial, command ->
                    when (command) {
                        "shell getprop ro.build.version.sdk" -> ok("33")
                        "shell am force-stop com.example" -> ok("")
                        "shell pidof com.example" -> Adb.Result(1, "")
                        "shell dumpsys activity activities" -> ok("")
                        else -> priorResponder?.invoke(serial, command)
                    }
                }
                val session = openSession(adb, fake)
                withTimeout(5_000) { session.app("com.example").forceStop(timeoutMs = 2_000) }
                assertTrue(adb.calls.none { "broadcast-barrier" in it }, adb.calls.toString())
                session.close(timeoutMs = 5_000)
            } finally {
                fake.close()
            }
        }

    @Test
    fun `launch returns after am start without waiting on the driver`() =
        runBlocking<Unit> {
            val secret = ByteArray(32).also(SecureRandom()::nextBytes)
            val fake = FakeDriverServer("session-launch-deadline", 1, secret, acceptAnySession = true)
            try {
                val adb = openAdb(fake.port)
                val session = openSession(adb, fake)
                val priorResponder = adb.responder
                adb.responder = { serial, command ->
                    if (command == "shell am start -W -n com.example/.Main") {
                        Thread.sleep(400)
                        ok("Starting: Intent { cmp=com.example/.ErrorActivity }\nStatus: ok\nComplete")
                    } else {
                        priorResponder?.invoke(serial, command)
                    }
                }
                // Nothing answers driver frames here: a visibility wait would time out and fail the launch.
                withTimeout(5_000) { session.app("com.example").launch(".Main", timeoutMs = 2_000) }
                session.close(timeoutMs = 5_000)
            } finally {
                fake.close()
            }
        }

    @Test
    fun `foreground sends the launcher intent, openLink reports the started activity, the driver is no app`() =
        runBlocking<Unit> {
            val secret = ByteArray(32).also(SecureRandom()::nextBytes)
            val fake = FakeDriverServer("session-foreground-link", 1, secret, acceptAnySession = true)
            try {
                val adb = openAdb(fake.port)
                val session = openSession(adb, fake)
                val priorResponder = adb.responder
                val starts = java.util.concurrent.CopyOnWriteArrayList<String>()
                adb.responder = { serial, command ->
                    when {
                        command.startsWith("shell cmd package resolve-activity") -> {
                            ok("priority=0\ncom.example/.Main")
                        }

                        command.startsWith("shell am start") -> {
                            starts += command
                            when {
                                "missing://" in command -> {
                                    // Android 15 exits with 1 here, older versions with 0.
                                    Adb.Result(
                                        1,
                                        "Starting: Intent { act=android.intent.action.VIEW }\nError: Activity not started, unable to resolve Intent",
                                    )
                                }

                                "-p com.example" in command -> {
                                    ok(
                                        "Starting: Intent { dat=test://orders/42 }\nStatus: ok\nActivity: com.example/.Orders\nComplete",
                                    )
                                }

                                else -> {
                                    ok("Starting: Intent { cmp=com.example/.Main }\nStatus: ok\nComplete")
                                }
                            }
                        }

                        else -> {
                            priorResponder?.invoke(serial, command)
                        }
                    }
                }
                val app = session.app("com.example")
                app.foreground(timeoutMs = 2_000)
                assertEquals("com.example/.Orders", app.openLink("test://orders/42", anyApp = false, timeoutMs = 2_000))
                assertNull(app.openLink("https://example.com/a?b=1&c=2", anyApp = true, timeoutMs = 2_000))
                val failure = assertFailsWith<AppLifecycleException> { app.openLink("missing://x", anyApp = false, timeoutMs = 2_000) }
                assertTrue("unable to resolve Intent" in failure.message.orEmpty(), failure.message)
                assertEquals(
                    listOf(
                        "shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000 -n com.example/.Main",
                        "shell am start -W -a android.intent.action.VIEW -d test://orders/42 -p com.example",
                        "shell am start -W -a android.intent.action.VIEW -d 'https://example.com/a?b=1&c=2'",
                        "shell am start -W -a android.intent.action.VIEW -d missing://x -p com.example",
                    ),
                    starts,
                )
                for (driver in listOf(DRIVER_PACKAGE, DRIVER_TEST_PACKAGE)) {
                    assertFailsWith<IllegalArgumentException> { session.app(driver) }
                }
                session.close(timeoutMs = 5_000)
            } finally {
                fake.close()
            }
        }

    @Test
    fun `launch carries its extras, revokePermission is proven by dumpsys`() =
        runBlocking<Unit> {
            val secret = ByteArray(32).also(SecureRandom()::nextBytes)
            val fake = FakeDriverServer("session-extras-revoke", 1, secret, acceptAnySession = true)
            try {
                val adb = openAdb(fake.port)
                val session = openSession(adb, fake)
                val priorResponder = adb.responder
                val starts = java.util.concurrent.CopyOnWriteArrayList<String>()
                var granted = "granted=true"
                adb.responder = { serial, command ->
                    when {
                        command.startsWith("shell am start") -> {
                            starts += command
                            ok("Starting: Intent { cmp=com.example/.Main }\nStatus: ok\nComplete")
                        }

                        command.startsWith("shell pm revoke") -> {
                            ok("")
                        }

                        command == "shell dumpsys package com.example" -> {
                            ok("    android.permission.CAMERA: $granted, flags=[ USER_SET ]")
                        }

                        else -> {
                            priorResponder?.invoke(serial, command)
                        }
                    }
                }
                val app = session.app("com.example")
                val extras =
                    listOf(
                        IntentExtra
                            .newBuilder()
                            .setKey("query")
                            .setStringValue("shoes red")
                            .build(),
                        IntentExtra
                            .newBuilder()
                            .setKey("id")
                            .setLongValue(42)
                            .build(),
                    )
                app.launch(".Main", timeoutMs = 2_000, extras = extras)
                assertEquals(listOf("shell am start -W --es query 'shoes red' --el id 42 -n com.example/.Main"), starts)
                val stillGranted = assertFailsWith<AppLifecycleException> { app.revokePermission("android.permission.CAMERA") }
                assertTrue("still granted" in stillGranted.message.orEmpty(), stillGranted.message)
                granted = "granted=false"
                app.revokePermission("android.permission.CAMERA")
                session.close(timeoutMs = 5_000)
            } finally {
                fake.close()
            }
        }

    @Test
    fun `awaitAppVisible converts only WAIT_TIMEOUT to a host timeout`() =
        runBlocking<Unit> {
            val secret = ByteArray(32).also(SecureRandom()::nextBytes)
            val fake = FakeDriverServer("session-app-visible", 1, secret, acceptAnySession = true)
            try {
                val adb = openAdb(fake.port)
                val session = openSession(adb, fake)
                val app = session.app("com.example")

                val timingOut = async(Dispatchers.IO) { runCatching { app.awaitAppVisible(1_000) } }
                fake.respond(
                    withTimeout(5_000) { fake.nextFrame() }.requestId,
                    Responses.failure(ErrorCode.ERR_WAIT_TIMEOUT, detail = ErrorDetail.APP_NOT_VISIBLE, durationMs = 1_000),
                )
                // The diagnostic device-info lookup fails; the timeout must still win.
                fake.respond(withTimeout(5_000) { fake.nextFrame() }.requestId, Responses.failure(ErrorCode.ERR_INTERNAL, durationMs = 1))
                val timeout = withTimeout(5_000) { timingOut.await() }.exceptionOrNull()
                assertTrue(timeout is HostWaitTimeoutException, "got $timeout")
                assertTrue("currentPackage=null" in timeout.message.orEmpty())

                val unhealthy = async(Dispatchers.IO) { runCatching { app.awaitAppVisible(1_000) } }
                fake.respond(
                    withTimeout(5_000) { fake.nextFrame() }.requestId,
                    Responses.failure(ErrorCode.ERR_DRIVER_UNHEALTHY, detail = ErrorDetail.WATCHDOG, durationMs = 1),
                )
                val failure = withTimeout(5_000) { unhealthy.await() }.exceptionOrNull()
                assertTrue(failure is RemoteCommandException && failure.code == ErrorCode.ERR_DRIVER_UNHEALTHY, "got $failure")
                session.close(timeoutMs = 5_000)
            } finally {
                fake.close()
            }
        }
}
