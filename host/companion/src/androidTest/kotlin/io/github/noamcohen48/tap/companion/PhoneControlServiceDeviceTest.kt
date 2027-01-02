package io.github.noamcohen48.tap.companion

import android.provider.Settings
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.noamcohen48.tap.companion.voice.AssistantOverlay
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Ask Tap controls the phone through its accessibility service alone. Needs the fixture APK. */
@RunWith(AndroidJUnit4::class)
class PhoneControlServiceDeviceTest {
    private val runtime = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as CompanionApplication

    @Before
    fun setUp() = runBlocking<Unit> { PhoneControlSwitch.on() }

    @Test
    fun everyGestureIsTheGestureTheAppExpects() = onFixture("GestureActivity", "Double tap here") {
        send("double_tap_target", "double_tap")
        await("Double taps: 1")
        send("drag_source", "drag", JSONObject().put("destination", id("drop_target")))
        await("Dropped Card")
        send("pinch_target", "pinch", JSONObject().put("direction", "open"))
        await("Zoomed in")
        send("pinch_target", "pinch", JSONObject().put("direction", "close"))
        await("Zoomed out")
    }

    @Test
    fun aHoldLastsAsLongAsAskedAndEveryTapArrives() = onFixture("TimedTouchActivity", "Taps: 0") {
        send("timed_touch_target", "multi_tap", JSONObject().put("count", 5).put("interval_ms", 120))
        await("Taps: 5")
        send("timed_touch_target", "hold", JSONObject().put("duration_ms", 1_200))
        val held = Regex("Held: (\\d+) ms").find(await("Taps: 6"))!!.groupValues[1].toInt()
        assertTrue("Held $held ms", held in 1_100..1_600)
        send("timed_touch_target", "long_tap")
        await("Taps: 7")
    }

    @Test
    fun aListScrollsBothWays() = onFixture("ViewListActivity", "View item 1\"") {
        send("view_list", "scroll", JSONObject().put("direction", "down"))
        await("a list without its first item") { "View item" in it && "View item 1\"" !in it }
        send("view_list", "fling", JSONObject().put("direction", "down"))
        await("items further down") { screen -> firstItem(screen) > 20 }
        repeat(8) { send("view_list", "fling", JSONObject().put("direction", "up")) }
        await("View item 1\"")
        send("view_list", "swipe", JSONObject().put("direction", "up"))
        await("a list moved by a swipe") { firstItem(it) > 1 }
    }

    @Test
    fun theBubbleShowsWithoutItsOwnPermissionAndLetsTouchesThrough() {
        PhoneControlSwitch.shell("appops set ${runtime.packageName} SYSTEM_ALERT_WINDOW deny")
        val overlay = AssistantOverlay(runtime) {}
        try {
            onFixture("GestureActivity", "Double tap here") {
                withTimeout(5_000) { while (Settings.canDrawOverlays(runtime)) delay(50) }
                overlay.working("Opening Messages")
                delay(500)
                val windows = PhoneControlSwitch.shell("dumpsys window windows")
                assertTrue("No Ask Tap window", Regex("Window\\{\\S+ \\S+ Ask Tap\\}").containsMatchIn(windows))
                send("double_tap_target", "double_tap")
                await("Double taps: 1")
                assertFalse("Opening Messages" in read())
            }
        } finally {
            overlay.hide()
            PhoneControlSwitch.shell("appops set ${runtime.packageName} SYSTEM_ALERT_WINDOW allow")
        }
    }

    @Test
    fun switchedOffItSaysWhatToDoAndOnAgainItWorks() = runBlocking<Unit> {
        assertNull(withTimeout(5_000) { runtime.phone.problem.first { it == null } })
        PhoneControlSwitch.off()
        val off = runtime.getString(R.string.control_off)
        assertEquals(off, withTimeout(5_000) { runtime.phone.problem.first { it != null } })
        val failure = assertThrows(IllegalStateException::class.java) { runBlocking { runtime.phone.use { } } }
        assertEquals(off, failure.message)
        PhoneControlSwitch.on()
        runSettingsCheck(runtime.phone)
    }

    private fun onFixture(activity: String, ready: String, block: suspend FixtureApp.() -> Unit) = runBlocking<Unit> {
        runtime.phone.use { driver ->
            FixtureApp(driver).run {
                launch(activity)
                await(ready)
                block()
            }
        }
    }

    private fun firstItem(screen: String): Int = Regex("View item (\\d+)").find(screen)?.groupValues?.get(1)?.toInt() ?: 0
}
