package io.github.noamcohen48.tap.companion

import io.github.noamcohen48.tap.host.CommandException
import io.github.noamcohen48.tap.host.CommandTransportException
import io.github.noamcohen48.tap.host.DriverClient
import io.github.noamcohen48.tap.protocol.Commands
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** The model only sees the apps granted to this task and receives fresh values from Tap. */
internal class AgentPhoneTools(
    apps: List<InstalledApp>,
    private val openApp: (String) -> Unit,
    private val driver: DriverClient,
) {
    private val allowed = apps.associateBy { it.packageName }

    suspend fun execute(name: String, args: JSONObject): JSONObject = try {
        if (name == "list_apps") {
            listApps(allowed.values)
        } else {
            val packageName = args.getString("package_name")
            val app = allowed[packageName] ?: throw IllegalArgumentException("The user did not allow this app.")
            when (name) {
                "open_app" -> {
                    openApp(app.launcher)
                    focus(app, 8_000)
                    JSONObject().put("opened", app.name)
                }
                "read_screen" -> {
                    focus(app)
                    read(app)
                }
                "act" -> {
                    val action = PhoneAction.parse(app, args)
                    focus(app)
                    driver.execute(action.command, action.timeoutMs)
                    JSONObject().put("action_sent", true)
                }
                else -> throw IllegalArgumentException("Unknown Tap tool.")
            }
        }
    } catch (lost: CommandTransportException) {
        throw lost // The driver has to be started again.
    } catch (failure: CommandException) {
        if (failure.mayHaveMutated) error("Tap lost the result of an action. The task stopped without retrying it.")
        JSONObject().put("error", failure.code.name).put("message", failure.message?.take(300))
    } catch (failure: IllegalArgumentException) {
        JSONObject().put("error", failure.message ?: "Invalid tool arguments.")
    } catch (_: JSONException) {
        JSONObject().put("error", "Missing or invalid tool arguments.")
    }

    private suspend fun focus(app: InstalledApp, timeoutMs: Long = 3_000) {
        driver.execute(Commands.waitAppVisible(app.packageName).toBuilder().setResponsiveUi(true).build(), timeoutMs)
    }

    /**
     * Does not wait for the app to go quiet: one that keeps moving, like a map, never does. Instead it reads
     * until two reads agree, and takes what is there when they do not in time.
     */
    private suspend fun read(app: InstalledApp): JSONObject {
        val deadline = System.nanoTime() + SETTLE_MS * 1_000_000
        delay(PAUSE_MS)
        var seen = look(app)
        while (System.nanoTime() < deadline) {
            delay(PAUSE_MS)
            val next = look(app)
            val still = next.toString() == seen.toString()
            seen = next
            if (still && next.getJSONArray("elements").length() > 0) break
        }
        return seen
    }

    private suspend fun look(app: InstalledApp): JSONObject {
        val dump = Commands.dumpHierarchy().toBuilder().setResponsiveUi(true).build()
        return ScreenText.of(app.packageName, driver.execute(dump, READ_TIMEOUT_MS).text)
    }

    private companion object {
        const val PAUSE_MS = 250L
        const val SETTLE_MS = 1_500L
        const val READ_TIMEOUT_MS = 10_000L
    }
}

internal fun listApps(apps: Collection<InstalledApp>): JSONObject = JSONObject().put("apps", JSONArray(apps.map {
    JSONObject().put("name", it.name).put("package_name", it.packageName)
}))
