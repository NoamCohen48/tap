package io.github.noamcohen48.tap.companion.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import io.github.noamcohen48.tap.companion.R
import kotlin.math.roundToInt

/** Type, colour and the few controls every Ask Tap screen and the card over other apps are made of. */
internal class TapUi(val context: Context) {
    val ink = context.getColor(R.color.tap_ink)
    val muted = context.getColor(R.color.tap_muted)
    val background = context.getColor(R.color.tap_background)
    val surface = context.getColor(R.color.tap_surface)
    val outline = context.getColor(R.color.tap_outline)
    val control = context.getColor(R.color.tap_control)
    val accent = context.getColor(R.color.tap_accent)
    val onAccent = context.getColor(R.color.tap_on_accent)
    val error = context.getColor(R.color.tap_error)
    private val geist: Typeface = context.resources.getFont(R.font.geist)

    fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()

    fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    fun row() = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }

    fun text(value: CharSequence = "", size: Int = 16, color: Int = ink, weight: Int = 400) = TextView(context).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
        typeface = Typeface.create(geist, weight, false)
        setLineSpacing(0f, if (size >= 22) 1.02f else 1.12f)
        if (size >= 20) letterSpacing = -.02f
    }

    fun title(value: CharSequence, size: Int = 30) = text(value, size, weight = 600).apply { isAccessibilityHeading = true }

    fun image(resource: Int, color: Int? = null) = ImageView(context).apply {
        setImageResource(resource)
        color?.let { imageTintList = ColorStateList.valueOf(it) }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun iconButton(resource: Int, label: Int, action: () -> Unit) = ImageButton(context).apply {
        setImageResource(resource)
        imageTintList = ColorStateList.valueOf(ink)
        contentDescription = context.getString(label)
        background = RippleDrawable(ColorStateList.valueOf(context.getColor(R.color.tap_ripple)), null, null)
        setOnClickListener { action() }
    }

    fun button(label: CharSequence, filled: Boolean = true, action: () -> Unit) =
        Button(context, null, android.R.attr.borderlessButtonStyle).apply {
            text = label
            isAllCaps = false
            textSize = 16f
            letterSpacing = 0f
            typeface = Typeface.create(geist, if (filled) 600 else 500, false)
            minHeight = dp(52)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            val color = if (filled) onAccent else ink
            setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()), intArrayOf(muted, color)))
            background = pressable(shape(if (filled) accent else this@TapUi.background, 14, if (filled) null else control))
            setOnClickListener { action() }
        }

    fun field(hint: CharSequence) = EditText(context).apply {
        this.hint = hint
        background = shape(surface, 14, control)
        textSize = 16f
        minHeight = dp(52)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        typeface = Typeface.create(geist, 400, false)
        setTextColor(ink)
        setHintTextColor(muted)
    }

    /** A filled button looks unavailable while disabled, which its text colour alone would not show. */
    fun enable(button: Button, enabled: Boolean) {
        button.isEnabled = enabled
        button.alpha = if (enabled) 1f else .45f
    }

    fun shape(color: Int, radius: Int, border: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        border?.let { setStroke(dp(1), it) }
    }

    fun pressable(shape: GradientDrawable) =
        RippleDrawable(ColorStateList.valueOf(context.getColor(R.color.tap_ripple)), shape, shape(-1, 14))
}

internal fun LinearLayout.put(view: View, top: Int = 0, width: Int = -1, height: Int = -2, weight: Float = 0f, end: Int = 0) {
    addView(view, LinearLayout.LayoutParams(width, height, weight).apply { topMargin = top; marginEnd = end })
}
