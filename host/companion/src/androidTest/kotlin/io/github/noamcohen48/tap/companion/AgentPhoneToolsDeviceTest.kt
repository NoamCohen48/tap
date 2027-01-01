package io.github.noamcohen48.tap.companion

import android.content.ComponentName
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.noamcohen48.tap.host.DriverClient
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Base64

/** Run with the fixture APK and a bootstrapped local Tap driver (tapPort, tapSession, tapSecret). */
@RunWith(AndroidJUnit4::class)
class AgentPhoneToolsDeviceTest {
    @Test
    fun sendsTextKeyboardActionAndMultiTapThroughTheDriver() = runBlocking<Unit> {
        val arguments = InstrumentationRegistry.getArguments()
        val session = arguments.getString("tapSession")
        assumeTrue("Requires a local Tap driver and the fixture APK.", session != null)
        val driver = DriverClient.connect(
            checkNotNull(arguments.getString("tapPort")).toInt(), checkNotNull(session), 1,
            Base64.getUrlDecoder().decode(checkNotNull(arguments.getString("tapSecret"))),
        )
        try {
            val tools = AgentPhoneTools(
                listOf(InstalledApp("Tap Fixture", FIXTURE, "$FIXTURE/.FormActivity")),
                ::launch,
                driver,
            )
            val opened = tools.execute("open_app", appArgs())
            assertEquals(opened.toString(), "Tap Fixture", opened.optString("opened"))
            awaitText(tools, "Not searched")
            val query = "City Center groceries"
            val invalid = act(tools, "search_status", "set_text", JSONObject().put("text", query))
            assertTrue(invalid.toString(), invalid.has("error"))
            sent(act(tools, "search_field", "tap"))
            sent(act(tools, "search_field", "set_text", JSONObject().put("text", query)))
            val beforeSubmit = awaitText(tools, "Not searched")
            assertFalse(beforeSubmit.contains(query))
            sent(act(tools, "search_field", "submit"))
            awaitText(tools, "Searched: $query")

            launch("$FIXTURE/.GestureActivity")
            awaitText(tools, "Double tap here")
            sent(act(tools, "double_tap_target", "multi_tap", JSONObject().put("count", 2).put("interval_ms", 100)))
            awaitText(tools, "Double taps: 1")
        } finally {
            driver.close()
        }
    }

    private fun launch(component: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val target = checkNotNull(ComponentName.unflattenFromString(component))
        context.startActivity(Intent(Intent.ACTION_MAIN).setComponent(target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private suspend fun act(tools: AgentPhoneTools, target: String, type: String, action: JSONObject = JSONObject()) =
        tools.execute("act", appArgs()
            .put("target", JSONObject().put("selector", "resource_id").put("value", "$FIXTURE:id/$target"))
            .put("action", action.put("type", type)))

    private fun sent(result: JSONObject) = assertTrue(result.toString(), result.optBoolean("action_sent"))

    private suspend fun awaitText(tools: AgentPhoneTools, text: String): String = withTimeout(5_000) {
        var screen = tools.execute("read_screen", appArgs()).toString()
        while (!screen.contains(text)) {
            delay(100)
            screen = tools.execute("read_screen", appArgs()).toString()
        }
        screen
    }

    private fun appArgs() = JSONObject().put("package_name", FIXTURE)

    private companion object {
        const val FIXTURE = "io.github.noamcohen48.tap.fixture"
    }
}
