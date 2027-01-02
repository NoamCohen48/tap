package io.github.noamcohen48.tap.companion.ui

import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView

/** A few choices beside each other, of which one is shown. */
internal class Segments(private val ui: TapUi, labels: List<CharSequence>, private val changed: (Int) -> Unit) {
    private val parts: List<TextView> = labels.mapIndexed { index, label ->
        ui.text(label, 15, weight = 500).apply {
            gravity = Gravity.CENTER
            minHeight = ui.dp(48)
            setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6))
            setOnClickListener { if (index != selected) { selected = index; changed(index) } }
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = "android.widget.RadioButton"
                    info.isCheckable = true
                    info.isChecked = index == selected
                }
            }
        }
    }

    val view: LinearLayout = ui.row().apply {
        background = ui.shape(ui.surface, 16, ui.outline)
        setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4))
        for (part in parts) put(part, width = 0, weight = 1f)
    }

    var selected = 0
        set(value) {
            field = value
            parts.forEachIndexed { index, part ->
                part.background = if (index == value) ui.shape(ui.accent, 12) else ui.pressable(ui.shape(0, 12))
                part.setTextColor(if (index == value) ui.onAccent else ui.muted)
            }
        }

    init { selected = 0 }
}
