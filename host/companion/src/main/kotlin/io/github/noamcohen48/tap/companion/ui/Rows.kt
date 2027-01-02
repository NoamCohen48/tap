package io.github.noamcohen48.tap.companion.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import io.github.noamcohen48.tap.companion.R

/** One line of a settings group. Setting [value], [detail] or [checked] redraws it. */
internal class Row(private val ui: TapUi, val icon: ImageView?, title: CharSequence, end: End, iconSize: Int = 20) {
    enum class End { NONE, CHEVRON, SWITCH, RADIO }

    private val name = ui.text(title)
    private val detailText = ui.text(size = 14, color = ui.muted).apply { visibility = View.GONE }
    private val valueText = ui.text(size = 15, color = ui.muted).apply { textAlignment = View.TEXT_ALIGNMENT_VIEW_END }
    private val toggle = if (end == End.SWITCH) SwitchMark(ui) else null
    private val radio = if (end == End.RADIO) ui.image(R.drawable.radio) else null

    val view: LinearLayout = ui.row().apply {
        minimumHeight = ui.dp(60)
        setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(10))
        radio?.let { put(it, width = ui.dp(20), height = ui.dp(20), end = ui.dp(14)) }
        icon?.let { put(it, width = ui.dp(iconSize), height = ui.dp(iconSize), end = ui.dp(14)) }
        put(ui.column().apply { put(name); put(detailText, ui.dp(1)) }, width = 0, weight = 1f)
        if (end == End.CHEVRON || end == End.NONE) put(valueText, width = -2)
        if (end == End.CHEVRON) put(ui.image(R.drawable.ic_chevron, ui.muted), width = ui.dp(18), height = ui.dp(18))
        toggle?.let { put(it, width = -2) }
    }

    init {
        valueText.setPadding(ui.dp(12), 0, ui.dp(8), 0)
        valueText.maxWidth = ui.dp(146) // Leaves both texts whole at the largest text size.
        valueText.maxLines = 2
        if (end == End.SWITCH || end == End.RADIO) view.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = if (end == End.SWITCH) "android.widget.Switch" else "android.widget.RadioButton"
                info.isCheckable = true
                info.isChecked = checked
            }
        }
    }

    var title: CharSequence
        get() = name.text
        set(value) { name.text = value }

    var value: CharSequence
        get() = valueText.text
        set(value) { valueText.text = value }

    var detail: CharSequence
        get() = detailText.text
        set(value) {
            detailText.text = value
            detailText.visibility = if (value.isEmpty()) View.GONE else View.VISIBLE
        }

    /** Shows what is wrong as the detail, or takes it away with null. */
    fun fails(reason: String?) {
        detailText.setTextColor(if (reason == null) ui.muted else ui.error)
        detail = reason.orEmpty()
    }

    var checked: Boolean = false
        set(value) {
            field = value
            toggle?.checked = value
            radio?.isSelected = value
        }

    var enabled: Boolean
        get() = view.isEnabled
        set(value) {
            view.isEnabled = value
            view.alpha = if (value) 1f else .5f
        }

    fun onClick(action: () -> Unit) = apply {
        view.background = ui.pressable(ui.shape(0, 0))
        view.setOnClickListener { action() }
    }
}

/** Takes no touches itself: the row it is in does, so the whole line toggles and says so to accessibility. */
internal class SwitchMark(private val ui: TapUi) : View(ui.context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    var checked = false
        set(value) {
            field = value
            invalidate()
        }

    override fun onMeasure(width: Int, height: Int) = setMeasuredDimension(ui.dp(50), ui.dp(30))

    override fun onDraw(canvas: Canvas) {
        val radius = height / 2f
        paint.color = if (checked) ui.accent else ui.control
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, paint)
        paint.color = if (checked) ui.onAccent else ui.muted
        canvas.drawCircle(if (checked) width - radius else radius, radius, radius - ui.dp(3), paint)
    }
}

/** A bordered card of rows with hairlines between them. */
internal class Group(private val ui: TapUi) {
    val view = ui.column().apply {
        background = ui.shape(ui.surface, 16, ui.outline)
        clipToOutline = true
        setPadding(ui.dp(1), ui.dp(1), ui.dp(1), ui.dp(1))
    }

    fun row(
        title: CharSequence,
        icon: Int? = null,
        end: Row.End = Row.End.CHEVRON,
        action: (() -> Unit)? = null,
    ): Row = add(Row(ui, icon?.let { ui.image(it, ui.muted) }, title, end).apply { action?.let(::onClick) })

    fun add(row: Row): Row = row.also { add(it.view) }

    fun add(content: View) {
        if (view.childCount > 0) view.put(View(ui.context).apply { setBackgroundColor(ui.outline) }, height = ui.dp(1))
        view.put(content)
    }
}

/** One slice of a [Group] in a long list, where only the ends are rounded. */
internal fun TapUi.edge(first: Boolean, last: Boolean) = shape(surface, 0, outline).apply {
    val top = if (first) dp(16).toFloat() else 0f
    val bottom = if (last) dp(16).toFloat() else 0f
    cornerRadii = floatArrayOf(top, top, top, top, bottom, bottom, bottom, bottom)
}

/** A provider's or an app's picture on its own tile. */
internal fun TapUi.brand(picture: Int, tile: Int, tint: Int): ImageView = image(picture, tint).apply {
    background = shape(tile, 10)
    setPadding(dp(8), dp(8), dp(8), dp(8))
}

internal fun TextView.show(message: CharSequence?) {
    text = message ?: ""
    visibility = if (message.isNullOrEmpty()) View.GONE else View.VISIBLE
}
