package io.github.noamcohen48.tap.companion.model

import com.openai.core.JsonValue
import com.openai.models.responses.NamespaceTool

internal object TapToolSchema {
    private val packageName = mapOf("type" to "string", "description" to "Package name from list_apps.")
    private val selector = mapOf("type" to "string", "enum" to listOf("text", "description", "resource_id"))
    private val value = mapOf("type" to "string", "description" to "Exact selector from a fresh read_screen result.")
    private val target = mapOf("package_name" to packageName, "selector" to selector, "value" to value)

    val namespace: NamespaceTool = NamespaceTool.builder().name("tap")
        .description("Read and control the Android apps allowed for this task.")
        .addTool(function("list_apps", "List installed apps the user selected for this task.", emptyMap()))
        .addTool(function("open_app", "Open an approved app by package name.", mapOf("package_name" to packageName)))
        .addTool(function("read_screen", "Read current visible selectors and labels in the focused app.", mapOf("package_name" to packageName)))
        .addTool(function("tap_selector", "Tap one exact selector in the focused app. Ambiguous matches receive no input.", target))
        .addTool(function("swipe_selector", "Swipe within one exact element. Direction is the movement of the finger.", target +
            ("direction" to mapOf("type" to "string", "enum" to listOf("up", "down", "left", "right")))))
        .build()

    private fun function(name: String, description: String, fields: Map<String, Any>): NamespaceTool.Tool.Function =
        NamespaceTool.Tool.Function.builder().name(name).description(description).strict(true)
            .parameters(JsonValue.from(mapOf(
                "type" to "object", "properties" to fields, "required" to fields.keys.toList(),
                "additionalProperties" to false,
            ))).build()
}
