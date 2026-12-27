package io.github.noamcohen48.tap.host

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class DeviceEffectTest {
    @Test
    fun `only commands known to read are not counted as a change`() {
        fun isRead(vararg arguments: String) = isDeviceRead(listOf("adb", "-s", "serial") + arguments)
        for (read in listOf(
            "getprop ro.build.version.sdk", "pidof com.example", "pm path com.example", "pm list packages", "date +%s",
            "settings get global airplane_mode_on", "dumpsys activity activities", "cmd package resolve-activity com.example",
        )) {
            assertEquals(true, isRead("shell", *read.split(" ").toTypedArray()), read)
            assertEquals(true, isRead("shell", read), read)
        }
        for (change in listOf(
            "pm clear com.example", "am force-stop com.example", "settings put global x 1", "input tap 1 2", "date 010203042026",
            "dumpsys battery unplug", "dumpsys deviceidle force-idle", "getprop x; rm /sdcard/a", "cat a > b", "pidof x && kill 3",
            "cmd locale set-app-locales x", "some new command", "",
        )) {
            assertEquals(false, isRead("shell", change), change)
        }
        assertEquals(false, isRead("install", "a.apk"))
        assertEquals(false, isRead("push", "a", "b"))
        assertEquals(true, isRead("pull", "a", "b"))
    }

    @Test
    fun `a change is unanswered until its command ends`() =
        runBlocking<Unit> {
            suspend fun after(process: FakeProcess): DeviceEffect.Outcome {
                val effect = DeviceEffect()
                val adb = testAdb(ProcessStarter { process })
                withContext(effect) { runCatching { adb.activities.forceStop("serial", "com.example") } }
                return effect.outcome
            }
            assertEquals(DeviceEffect.Outcome.NOT_STARTED, DeviceEffect().outcome)
            assertEquals(DeviceEffect.Outcome.FAILED_AFTER_START, after(FakeProcess()))
            assertEquals(DeviceEffect.Outcome.FAILED_AFTER_START, after(FakeProcess("Error: no such user", exitCode = 255)))
            assertEquals(DeviceEffect.Outcome.UNKNOWN, after(FakeProcess("error: closed", exitCode = 1)))
            // The adb process ended, and nothing says that the device did what it was told.
            assertEquals(DeviceEffect.Outcome.UNKNOWN, after(FakeProcess("", exitCode = 1)))
            assertEquals(DeviceEffect.Outcome.UNKNOWN, after(FakeProcess("Stopping", exitCode = 137)))
            assertEquals(DeviceEffect.Outcome.UNKNOWN, after(FakeProcess("Stopping\nadb: error: closed", exitCode = 1)))
            assertEquals(DeviceEffect.Outcome.UNKNOWN, after(FakeProcess("Stopping\nerror: device offline", exitCode = 1)))

            // Given up on before it ended.
            val hung = DeviceEffect()
            withContext(hung) {
                val adb = testAdb(ProcessStarter { FakeProcess(exitDelayMs = FakeProcess.NEVER) })
                assertNull(withTimeoutOrNull(100) { adb.activities.forceStop("serial", "com.example") })
            }
            assertEquals(DeviceEffect.Outcome.UNKNOWN, hung.outcome)

            val unstarted = DeviceEffect()
            withContext(unstarted) {
                runCatching { testAdb(ProcessStarter { throw java.io.IOException("no adb") }).activities.forceStop("serial", "com.example") }
            }
            assertEquals(DeviceEffect.Outcome.NOT_STARTED, unstarted.outcome)
        }
}
