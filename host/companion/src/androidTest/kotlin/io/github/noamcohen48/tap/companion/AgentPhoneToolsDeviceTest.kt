package io.github.noamcohen48.tap.companion

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.companion.control.PhoneDriver
import io.github.noamcohen48.tap.host.DriverClient
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Base64

/** Needs the fixture APK. The Wireless debugging way also needs a bootstrapped Tap driver (tapPort, tapSession, tapSecret). */
@RunWith(AndroidJUnit4::class)
class AgentPhoneToolsDeviceTest {
    private val runtime = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as CompanionApplication

    @Test
    fun worksThroughPhoneControl() = runBlocking<Unit> {
        PhoneControlSwitch.on()
        runtime.phone.use { searches(FixtureApp(it)) }
    }

    @Test
    fun worksThroughTheDriver() = runBlocking<Unit> {
        val arguments = InstrumentationRegistry.getArguments()
        val session = arguments.getString("tapSession")
        assumeTrue("Requires a local Tap driver.", session != null)
        val client = DriverClient.connect(
            checkNotNull(arguments.getString("tapPort")).toInt(), checkNotNull(session), 1,
            Base64.getUrlDecoder().decode(checkNotNull(arguments.getString("tapSecret"))),
        )
        try {
            searches(FixtureApp(Connected(client)))
        } finally {
            client.close()
        }
    }

    private suspend fun searches(fixture: FixtureApp) {
        PhoneControlSwitch.shell("am force-stop ${FixtureApp.PACKAGE}") // Opening it must not return to an earlier test's page.
        val opened = fixture.open()
        assertEquals(opened.toString(), "Tap Fixture", opened.optString("opened"))
        fixture.await("Not searched")
        val query = "City Center groceries"
        val invalid = fixture.act("search_status", "set_text", JSONObject().put("text", query))
        assertTrue(invalid.toString(), invalid.has("error"))
        fixture.send("search_field", "tap")
        fixture.send("search_field", "set_text", JSONObject().put("text", query))
        assertFalse(fixture.await("Not searched").contains("Searched: $query"))
        fixture.send("search_field", "submit")
        fixture.await("Searched: $query")

        fixture.launch("GestureActivity")
        fixture.await("Double tap here")
        fixture.send("double_tap_target", "multi_tap", JSONObject().put("count", 2).put("interval_ms", 100))
        fixture.await("Double taps: 1")
    }

    private class Connected(private val client: DriverClient) : PhoneDriver {
        override suspend fun execute(command: Command, timeoutMs: Long) = client.execute(command, timeoutMs)
        override fun openApp(launcher: String) = FixtureApp(this).launch(launcher.substringAfterLast('.'))
        override fun openSettings() = error("Not part of this test.")
    }
}
