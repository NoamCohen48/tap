package io.github.noamcohen48.tap.companion

import android.content.ComponentName
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import io.github.noamcohen48.tap.companion.control.PhoneDriver
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertTrue

/** The fixture app, used with the tools a model gets. */
internal class FixtureApp(driver: PhoneDriver) {
    private val tools = AgentPhoneTools(listOf(InstalledApp("Tap Fixture", PACKAGE, "$PACKAGE/.FormActivity")), driver)

    suspend fun open(): JSONObject = tools.execute("open_app", args())

    fun launch(activity: String) {
        val target = ComponentName(PACKAGE, "$PACKAGE.$activity")
        InstrumentationRegistry.getInstrumentation().targetContext.startActivity(
            Intent(Intent.ACTION_MAIN).setComponent(target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
    }

    suspend fun act(target: String, type: String, action: JSONObject = JSONObject()): JSONObject =
        tools.execute("act", args().put("target", id(target)).put("action", action.put("type", type)))

    suspend fun send(target: String, type: String, action: JSONObject = JSONObject()) {
        val result = act(target, type, action)
        assertTrue("$type: $result", result.optBoolean("action_sent"))
    }

    suspend fun read(): String = tools.execute("read_screen", args()).toString()

    suspend fun await(what: String, accept: (String) -> Boolean = { what in it }): String {
        var screen = ""
        try {
            return withTimeout(8_000) {
                while (true) {
                    screen = read()
                    if (accept(screen)) break
                    delay(100)
                }
                screen
            }
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            throw AssertionError("No \"$what\" in $screen")
        }
    }

    fun id(name: String): JSONObject = JSONObject().put("selector", "resource_id").put("value", "$PACKAGE:id/$name")

    private fun args() = JSONObject().put("package_name", PACKAGE)

    companion object {
        const val PACKAGE = "io.github.noamcohen48.tap.fixture"
    }
}
