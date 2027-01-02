package io.github.noamcohen48.tap.companion

import io.github.noamcohen48.tap.api.v1.Command
import io.github.noamcohen48.tap.api.v1.Direction
import io.github.noamcohen48.tap.api.v1.NodeFlag
import io.github.noamcohen48.tap.api.v1.PinchDirection
import io.github.noamcohen48.tap.api.v1.Selector
import io.github.noamcohen48.tap.protocol.Commands
import io.github.noamcohen48.tap.protocol.Nodes
import io.github.noamcohen48.tap.protocol.Selectors
import org.json.JSONObject

/** One Tap input command. All selectors are restricted to the approved app. */
internal data class PhoneAction(val command: Command, val timeoutMs: Long) {
    companion object {
        fun parse(app: InstalledApp, args: JSONObject): PhoneAction {
            val action = args.getJSONObject("action")
            val type = action.getString("type")
            val target = selector(app, args.getJSONObject("target"), editable = type == "set_text" || type == "submit")
            val command = when (type) {
                "tap" -> Commands.tap(target)
                "double_tap" -> Commands.doubleTap(target)
                "multi_tap" -> Commands.multiTap(target, action.getInt("count"), action.optionalInt("interval_ms")?.toLong())
                "long_tap" -> Commands.longTap(target)
                "hold" -> Commands.hold(target, action.getLong("duration_ms"))
                "swipe" -> Commands.swipe(target, action.direction(), action.optionalInt("percent"))
                "scroll" -> Commands.scroll(target, action.direction(), action.optionalInt("percent"))
                "fling" -> Commands.fling(target, action.direction())
                "drag" -> Commands.drag(target, selector(app, action.getJSONObject("destination")))
                "pinch" -> Commands.pinch(target, action.pinchDirection(), action.optionalInt("percent"))
                "set_text" -> Commands.setText(target, action.getString("text"))
                "submit" -> Commands.performImeAction(target)
                else -> throw IllegalArgumentException("Unknown Tap action.")
            }
            val timeoutMs = when (type) {
                "multi_tap", "hold" -> 35_000L
                "fling", "scroll" -> 12_000L
                else -> 10_000L
            }
            return PhoneAction(command, timeoutMs)
        }

        private fun selector(app: InstalledApp, args: JSONObject, editable: Boolean = false): Selector {
            val value = args.getString("value").also { require(it.isNotBlank() && it.length <= 180) }
            val wanted = when (args.getString("selector")) {
                "text" -> Nodes.text(value)
                "description" -> Nodes.contentDescription(value)
                "hint" -> Nodes.hint(value)
                "resource_id" -> {
                    val owned = "${app.packageName}:id/"
                    require(':' !in value || value.startsWith(owned)) { "Resource ID belongs to another app." }
                    if (value.startsWith(owned)) Nodes.androidResource(app.packageName, value.removePrefix(owned))
                    else Nodes.resource(value)
                }
                else -> throw IllegalArgumentException("Use text, description, hint, or resource_id.")
            }
            val owner = Nodes.packageName(app.packageName)
            val scope = if (editable) Nodes.allOf(owner, wanted, Nodes.flag(NodeFlag.FLAG_EDITABLE))
                else Nodes.allOf(owner, wanted)
            return Selectors.of(scope)
        }

        private fun JSONObject.optionalInt(key: String): Int? = if (isNull(key)) null else getInt(key)

        private fun JSONObject.direction(): Direction = when (getString("direction")) {
            "up" -> Direction.DIR_UP
            "down" -> Direction.DIR_DOWN
            "left" -> Direction.DIR_LEFT
            "right" -> Direction.DIR_RIGHT
            else -> throw IllegalArgumentException("Use up, down, left, or right.")
        }

        private fun JSONObject.pinchDirection(): PinchDirection = when (getString("direction")) {
            "open" -> PinchDirection.PINCH_OPEN
            "close" -> PinchDirection.PINCH_CLOSE
            else -> throw IllegalArgumentException("Use open or close.")
        }
    }
}
