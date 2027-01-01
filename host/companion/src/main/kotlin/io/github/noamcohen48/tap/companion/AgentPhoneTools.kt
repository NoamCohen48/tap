package io.github.noamcohen48.tap.companion

import io.github.noamcohen48.tap.api.v1.Direction
import io.github.noamcohen48.tap.host.CommandException
import io.github.noamcohen48.tap.host.DriverClient
import io.github.noamcohen48.tap.protocol.Commands
import io.github.noamcohen48.tap.protocol.Nodes
import io.github.noamcohen48.tap.protocol.Selectors
import org.json.JSONArray
import org.json.JSONObject

/** The model only sees the apps granted to this task and receives fresh values from Tap. */
internal class AgentPhoneTools(
    apps: List<InstalledApp>,
    private val bridge: ShellBridge,
    private val driver: DriverClient,
) {
    private val allowed = apps.associateBy { it.packageName }

    suspend fun execute(name: String, args: JSONObject): JSONObject = try {
        if (name == "list_apps") {
            JSONObject().put("apps", JSONArray(allowed.values.map {
                JSONObject().put("name", it.name).put("package_name", it.packageName)
            }))
        } else {
            val packageName = args.getString("package_name")
            val app = allowed[packageName] ?: throw IllegalArgumentException("The user did not allow this app.")
            when (name) {
                "open_app" -> {
                    bridge.openApp(app.launcher)
                    focus(app, 5_000)
                    JSONObject().put("opened", app.name)
                }
                "read_screen" -> {
                    focus(app)
                    read(app)
                }
                "tap_selector", "swipe_selector" -> {
                    focus(app)
                    val selector = selector(app, args)
                    val command = if (name == "tap_selector") Commands.tap(selector) else {
                        val direction = Direction.valueOf("DIR_" + args.getString("direction").uppercase())
                        require(direction != Direction.DIR_UNSPECIFIED && direction != Direction.UNRECOGNIZED)
                        Commands.swipe(selector, direction, 60)
                    }
                    driver.execute(command, 3_000)
                    JSONObject().put("action_sent", true)
                }
                else -> throw IllegalArgumentException("Unknown Tap tool.")
            }
        }
    } catch (failure: CommandException) {
        if (failure.mayHaveMutated) error("Tap lost the result of an action. The task stopped without retrying it.")
        JSONObject().put("error", failure.code.name).put("message", failure.message?.take(300))
    } catch (failure: IllegalArgumentException) {
        JSONObject().put("error", failure.message ?: "Invalid tool arguments.")
    } catch (_: org.json.JSONException) {
        JSONObject().put("error", "Missing or invalid tool arguments.")
    }

    private suspend fun focus(app: InstalledApp, timeoutMs: Long = 1_500) {
        driver.execute(Commands.waitAppVisible(app.packageName), timeoutMs)
    }

    private suspend fun read(app: InstalledApp): JSONObject {
        val scope = Selectors.of(Nodes.packageName(app.packageName))
        val snapshot = driver.execute(Commands.snapshots(scope), 3_000).snapshots
        val nodes = snapshot.elementsList.mapNotNull { node ->
            val item = JSONObject()
            if (node.resourceName.isNotBlank()) item.put("resource_id", node.resourceName.take(160))
            if (!node.editable && node.text.isNotBlank()) item.put("text", node.text.take(180))
            if (!node.editable && node.contentDescription.isNotBlank()) {
                item.put("description", node.contentDescription.take(180))
            }
            if (node.hint.isNotBlank()) item.put("hint", node.hint.take(100))
            if (item.length() == 0) return@mapNotNull null
            item.put("clickable", node.clickable).put("scrollable", node.scrollable).put("enabled", node.enabled)
            if (node.checkable) item.put("checked", node.checked)
            item
        }
        return JSONObject().put("app", app.packageName)
            .put("elements", JSONArray(nodes.take(48))).put("truncated", nodes.size > 48)
    }

    private fun selector(app: InstalledApp, args: JSONObject): io.github.noamcohen48.tap.api.v1.Selector {
        val type = args.getString("selector")
        val value = args.getString("value").also { require(it.isNotBlank() && it.length <= 180) }
        val wanted = when (type) {
            "text" -> Nodes.text(value)
            "description" -> Nodes.contentDescription(value)
            "resource_id" -> {
                val owned = "${app.packageName}:id/"
                require(':' !in value || value.startsWith(owned)) { "Resource ID belongs to another app." }
                if (value.startsWith(owned)) Nodes.androidResource(app.packageName, value.removePrefix(owned))
                else Nodes.resource(value)
            }
            else -> throw IllegalArgumentException("Use text, description, or resource_id.")
        }
        return Selectors.of(Nodes.allOf(Nodes.packageName(app.packageName), wanted))
    }
}
