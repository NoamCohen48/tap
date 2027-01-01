package io.github.noamcohen48.tap.companion.model

import com.openai.core.JsonValue
import com.openai.models.responses.NamespaceTool

internal object TapToolSchema {
    private val packageName = mapOf("type" to "string", "description" to "Package name from list_apps.")
    private val app = mapOf("package_name" to packageName)
    private val target = objectSchema(mapOf(
        "selector" to choices("text", "description", "resource_id", "hint"),
        "value" to mapOf("type" to "string", "description" to "Exact value from a fresh read_screen result."),
    ))
    private val direction = choices("up", "down", "left", "right")
    private val percent = optionalInteger("Distance as a percent (1–100), or null for the Tap default.")
    private val action = mapOf("anyOf" to listOf(
        action("tap"),
        action("double_tap"),
        action("multi_tap", mapOf(
            "count" to integer("Number of taps (1–100) at one fixed point."),
            "interval_ms" to optionalInteger("Pause between taps (40–1000 ms), or null for the default."),
        )),
        action("long_tap"),
        action("hold", mapOf("duration_ms" to integer("How long to hold the finger down (1–30000 ms)."))),
        action("swipe", mapOf("direction" to direction + ("description" to "Direction the finger moves."), "percent" to percent)),
        action("scroll", mapOf("direction" to direction + ("description" to "Direction toward the content to reveal."), "percent" to percent)),
        action("fling", mapOf("direction" to direction + ("description" to "Direction toward the content to reveal."))),
        action("drag", mapOf("destination" to target)),
        action("pinch", mapOf("direction" to choices("open", "close"), "percent" to percent)),
        action("set_text", mapOf("text" to mapOf(
            "type" to "string", "description" to "Replacement field text (up to 256 characters). No keyboard action is sent.",
        ))),
        action("submit"),
    ))

    val namespace: NamespaceTool = NamespaceTool.builder().name("tap")
        .description("Read and control the Android apps allowed for this task, and ask the user.")
        .addTool(function("list_apps", "List installed apps the user selected for this task.", emptyMap()))
        .addTool(function("open_app", "Open an approved app by package name.", app))
        .addTool(function("read_screen", "Read current visible selectors and labels in the focused app.", app))
        .addTool(function(
            "act",
            "Send one Tap action to an exact selector in the focused app. Ambiguous selectors receive no input. " +
                "submit invokes the focused editable field’s configured keyboard action such as Search, Go, or Done.",
            app + mapOf("target" to target, "action" to action),
        ))
        .addTool(function(
            "ask_user",
            "Ask the user one question out loud and wait for the spoken answer.",
            mapOf(
                "question" to mapOf("type" to "string", "description" to "One short question, as it should be spoken."),
                "options" to mapOf(
                    "type" to "array", "items" to mapOf("type" to "string"),
                    "description" to "Up to three short answers to also show as buttons, or an empty list.",
                ),
            ),
        ))
        .build()

    private fun action(type: String, fields: Map<String, Any> = emptyMap()) =
        objectSchema(mapOf("type" to choices(type)) + fields)

    private fun choices(vararg values: String) = mapOf("type" to "string", "enum" to values.toList())

    private fun integer(description: String) = mapOf("type" to "integer", "description" to description)

    private fun optionalInteger(description: String) = mapOf("type" to listOf("integer", "null"), "description" to description)

    private fun objectSchema(fields: Map<String, Any>) = mapOf(
        "type" to "object", "properties" to fields, "required" to fields.keys.toList(), "additionalProperties" to false,
    )

    private fun function(name: String, description: String, fields: Map<String, Any>): NamespaceTool.Tool.Function =
        NamespaceTool.Tool.Function.builder().name(name).description(description).strict(true)
            .parameters(JsonValue.from(objectSchema(fields))).build()
}
