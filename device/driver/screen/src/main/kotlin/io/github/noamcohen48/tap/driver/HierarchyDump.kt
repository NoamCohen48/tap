package io.github.noamcohen48.tap.driver

import android.annotation.SuppressLint
import android.graphics.Rect
import android.os.Build
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.protocol.CommandFailure
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.Writer

/**
 * The diagnostic hierarchy dump: the XML `UiDevice.dumpWindowHierarchy` writes (uiautomator
 * 2.4 `AccessibilityNodeInfoDumper`: same elements, attributes, visible-children rule and
 * clipped bounds), plus the field state that dump leaves out: `showing-hint`,
 * `content-invalid`, `error`, `window-type`, `editable`, `web` (part of a web page) and what the node accepts: `actions` (the
 * standard actions Tap can perform on it, by their `StandardAction` names, space-separated) and
 * `custom-actions` (its custom action labels, one per line). Written independently, not copied, so
 * the extra attributes need no fork of UiAutomator. Diagnostic only: never on the selector or
 * mutation path.
 */
object HierarchyDump {
    private val NAF_EXCLUDED_CLASSES =
        listOf("android.widget.GridView", "android.widget.GridLayout", "android.widget.ListView", "android.widget.TableLayout")

    /**
     * `<hierarchy>` carries the rotation and the display's `width`, `height` (pixels, as rotated)
     * and `density` (dpi), so a reader can tell what a window's size means on this screen.
     */
    fun write(
        screen: Screen,
        out: OutputStream,
        densityDpi: Int,
        forScreenshot: Boolean = false,
    ) {
        // First, because it waits for a screen that is still changing.
        val roots = screen.roots()
        val geometry = DisplayGeometry.of(screen.context) ?: throw CommandFailure(ErrorCode.ERR_INTERNAL, message = "Android reports no default display")
        val width = geometry.width
        val height = geometry.height
        val xml = HierarchyXmlWriter(OutputStreamWriter(out, Charsets.UTF_8))
        xml.startHierarchy(geometry.rotation, width, height, densityDpi)
        for (root in roots) {
            // Keep all windows for selector synthesis. Other displays have no area in this PNG.
            val otherDisplay = forScreenshot && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                (root.window?.displayId ?: Display.DEFAULT_DISPLAY) != Display.DEFAULT_DISPLAY
            val display = if (otherDisplay) Rect() else Rect(0, 0, width, height)
            // Every node of a root is in the root's window: one frame for all of them.
            val window = root.window?.let { Rect().also(it::getBoundsInScreen) }
            val rootBounds = Rect().also(root::getBoundsInScreen)
            val frame = window?.let { WindowFrames.frame(it, rootBounds) }
            val beyond = window?.let { WindowFrames.pastDisplay(it.toBox(), rootBounds.toBox(), display.toBox()) }
            dumpNode(root, xml, 0, display, frame, forScreenshot, beyond)
        }
        xml.endHierarchy()
    }

    private fun dumpNode(
        node: AccessibilityNodeInfo,
        xml: HierarchyXmlWriter,
        index: Int,
        display: Rect,
        frame: Rect?,
        strict: Boolean,
        pastDisplay: WindowFrames.Box? = null,
    ) {
        val extra = pastDisplay?.let { listOf("full-bounds" to Rect(it.left, it.top, it.right, it.bottom).toShortString()) }.orEmpty()
        xml.startNode(attributes(node, index, display, frame, strict) + extra)
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            if (isShown(child)) dumpNode(child, xml, i, display, frame, strict)
            @Suppress("DEPRECATION")
            child.recycle()
        }
        xml.endNode()
    }

    /**
     * Selectors do not match an element that is scrolled out of its container in a web page ([WebNodes]), so the
     * dump leaves it out too, unless something in it still shows.
     */
    private fun isShown(node: AccessibilityNodeInfo): Boolean {
        if (!node.isVisibleToUser) return false
        return !WebNodes.scrolledOut(node) || (0 until node.childCount).any { i -> node.getChild(i)?.let(::isShown) == true }
    }

    private fun attributes(
        node: AccessibilityNodeInfo,
        index: Int,
        display: Rect,
        frame: Rect?,
        strict: Boolean,
    ): List<Pair<String, String>> =
        buildList {
            if (!nafExcluded(node) && isNaf(node)) add("NAF" to "true")
            add("index" to index.toString())
            add("text" to node.text?.toString().orEmpty())
            add("resource-id" to node.viewIdResourceName.orEmpty())
            add("class" to node.className?.toString().orEmpty())
            add("package" to node.packageName?.toString().orEmpty())
            add("content-desc" to node.contentDescription?.toString().orEmpty())
            add("checkable" to node.isCheckable.toString())
            add("checked" to node.isChecked.toString())
            add("clickable" to node.isClickable.toString())
            add("enabled" to node.isEnabled.toString())
            add("focusable" to node.isFocusable.toString())
            add("focused" to node.isFocused.toString())
            add("scrollable" to node.isScrollable.toString())
            add("long-clickable" to node.isLongClickable.toString())
            add("password" to node.isPassword.toString())
            add("selected" to node.isSelected.toString())
            add("visible-to-user" to node.isVisibleToUser.toString())
            add("bounds" to visibleBounds(node, display, frame, strict).toShortString())
            add("drawing-order" to node.drawingOrder.toString())
            add("hint" to node.hintText?.toString().orEmpty())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                add("display-id" to (node.window?.displayId ?: Display.DEFAULT_DISPLAY).toString())
            }
            add("window-type" to (node.window?.type ?: 0).toString())
            add("showing-hint" to node.isShowingHintText.toString())
            add("content-invalid" to node.isContentInvalid.toString())
            add("error" to node.error?.toString().orEmpty())
            add("editable" to node.isEditable.toString())
            add("web" to WebNodes.isWeb(node).toString())
            val (standard, custom) = AccessibilityActionCommands.offered(node)
            add("actions" to standard.joinToString(" ") { it.name })
            add("custom-actions" to custom.joinToString("\n"))
        }

    /**
     * Screen bounds clipped to the display and then to the node's window [frame], as UiAutomator
     * dumps them, except that the frame is the window's real one ([WindowFrames]), not bounds a
     * device reports moved. In the diagnostic dump a clip with no overlap leaves the bounds
     * unchanged, as UiAutomator does. A paired screenshot uses empty bounds for those nodes.
     */
    @SuppressLint("CheckResult")
    private fun visibleBounds(
        node: AccessibilityNodeInfo,
        display: Rect,
        frame: Rect?,
        strict: Boolean,
    ): Rect {
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        if (!bounds.intersect(display) && strict) bounds.setEmpty()
        if (frame != null && !bounds.intersect(frame) && strict) bounds.setEmpty()
        return bounds
    }

    private fun nafExcluded(node: AccessibilityNodeInfo): Boolean {
        val className = node.className?.toString().orEmpty()
        return NAF_EXCLUDED_CLASSES.any { className.endsWith(it) }
    }

    /** Enabled and clickable with no text or description on it or anywhere below it. */
    private fun isNaf(node: AccessibilityNodeInfo): Boolean =
        node.isClickable && node.isEnabled && node.contentDescription.isNullOrEmpty() && node.text.isNullOrEmpty() &&
            !hasLabelledDescendant(node)

    private fun hasLabelledDescendant(node: AccessibilityNodeInfo): Boolean {
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            if (!child.contentDescription.isNullOrEmpty() || !child.text.isNullOrEmpty() || hasLabelledDescendant(child)) return true
        }
        return false
    }
}

/**
 * Writes the dump's XML: `<?xml?>`, `<hierarchy rotation>` and nested `<node>`s with their
 * attributes in the given order, indented like the platform serializer. Characters XML cannot
 * carry become `.` (as UiAutomator does); markup and line breaks are escaped.
 */
class HierarchyXmlWriter(
    private val out: Writer,
) {
    private var depth = 0

    /** The innermost `<node>` has been opened but its start tag not yet closed with `>`. */
    private var pending = false

    fun startHierarchy(
        rotation: Int,
        width: Int? = null,
        height: Int? = null,
        densityDpi: Int? = null,
    ) {
        out.write("<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>")
        out.write("\n<hierarchy rotation=\"$rotation\"")
        width?.let { out.write(" width=\"$it\"") }
        height?.let { out.write(" height=\"$it\"") }
        densityDpi?.let { out.write(" density=\"$it\"") }
        out.write(">")
        depth = 1
    }

    fun startNode(attributes: List<Pair<String, String>>) {
        closePending()
        out.write("\n")
        repeat(depth) { out.write("  ") }
        out.write("<node")
        for ((name, value) in attributes) {
            out.write(" $name=\"")
            writeEscaped(value)
            out.write("\"")
        }
        pending = true
        depth++
    }

    fun endNode() {
        depth--
        if (pending) {
            out.write(" />")
            pending = false
        } else {
            out.write("\n")
            repeat(depth) { out.write("  ") }
            out.write("</node>")
        }
    }

    fun endHierarchy() {
        closePending()
        out.write("\n</hierarchy>")
        out.flush()
    }

    private fun closePending() {
        if (pending) {
            out.write(">")
            pending = false
        }
    }

    private fun writeEscaped(value: String) {
        for (ch in value) {
            when {
                ch == '&' -> out.write("&amp;")
                ch == '<' -> out.write("&lt;")
                ch == '>' -> out.write("&gt;")
                ch == '"' -> out.write("&quot;")
                ch == '\n' -> out.write("&#10;")
                ch == '\r' -> out.write("&#13;")
                ch == '\t' -> out.write("&#9;")
                invalidXmlChar(ch) -> out.write(".")
                else -> out.write(ch.code)
            }
        }
    }

    private companion object {
        /** The ranges UiAutomator's dumper replaces (XML 1.1 restricted and non-characters). */
        fun invalidXmlChar(ch: Char): Boolean =
            ch == '\u0000' || ch in '\u0001'..'\u0008' || ch in '\u000B'..'\u000C' || ch in '\u000E'..'\u001F' ||
                ch in '\u007F'..'\u0084' || ch in '\u0086'..'\u009F' || ch in '﷐'..'﷟'
    }
}
