package io.github.noamcohen48.tap.companion

import org.json.JSONArray
import org.json.JSONObject
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.StringReader
import javax.xml.parsers.SAXParserFactory

/** What the model is told about a screen: labels and selectors of one app, and no value typed into a field. */
internal object ScreenText {
    private const val MAX_ELEMENTS = 80

    /** [xml] is the driver's dump of the whole screen, which is one read instead of one per element. */
    fun of(packageName: String, xml: String): JSONObject {
        val elements = mutableListOf<JSONObject>()
        var hidden = 0
        SAXParserFactory.newInstance().newSAXParser().parse(InputSource(StringReader(xml)), object : DefaultHandler() {
            override fun startElement(uri: String?, local: String?, name: String?, node: Attributes) {
                if (hidden > 0 || node.getValue("visible-to-user") == "false") hidden++
                else if (node.getValue("package") == packageName) element(node)?.let(elements::add)
            }

            override fun endElement(uri: String?, local: String?, name: String?) { if (hidden > 0) hidden-- }
        })
        return JSONObject().put("app", packageName)
            .put("elements", JSONArray(elements.take(MAX_ELEMENTS))).put("truncated", elements.size > MAX_ELEMENTS)
    }

    private fun element(node: Attributes): JSONObject? {
        fun text(name: String, limit: Int) = node.getValue(name)?.takeIf { it.isNotBlank() }?.take(limit)
        fun on(name: String) = node.getValue(name) == "true"
        val editable = on("editable") || on("password")
        val item = JSONObject()
        text("resource-id", 160)?.let { item.put("resource_id", it) }
        if (!editable) {
            text("text", 180)?.let { item.put("text", it) }
            text("content-desc", 180)?.let { item.put("description", it) }
        }
        text("hint", 100)?.let { item.put("hint", it) }
        // Layouts with only an ID would push out what can be read or pressed.
        val useful = item.has("text") || item.has("description") || item.has("hint") || editable || on("clickable") || on("scrollable")
        if (item.length() == 0 || !useful) return null
        if (on("clickable")) item.put("clickable", true)
        if (on("scrollable")) item.put("scrollable", true)
        if (node.getValue("enabled") == "false") item.put("enabled", false)
        if (editable) item.put("editable", true).put("focused", on("focused"))
        if (on("checkable")) item.put("checked", on("checked"))
        return item
    }
}
