package io.github.noamcohen48.tap.companion

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

internal class CompanionLayout(private val context: Context) {
    val page = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(24), dp(32), dp(24), dp(28))
    }

    fun caption(label: Int) {
        append(text(label, 15).apply { setTextColor(blue) })
    }

    fun heading(label: Int, top: Int = 0) {
        append(text(label, if (top > 0) 34 else 24).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            isAccessibilityHeading = true
        }, top)
    }

    fun field(label: Int, hint: Int): EditText {
        val field = EditText(context).apply {
            id = View.generateViewId()
            setHint(hint)
            setHintTextColor(secondary)
            setTextColor(ink)
            textSize = 16f
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            filters = arrayOf(InputFilter.LengthFilter(240))
            minHeight = dp(52)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = shape(Color.WHITE, outline)
        }
        append(text(label, 16).apply { labelFor = field.id }, 24)
        append(field, 8)
        return field
    }

    fun button(label: Int, primary: Boolean = false, action: () -> Unit): Button =
        Button(context, null, android.R.attr.borderlessButtonStyle).apply {
            setText(label)
            setTextColor(ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                intArrayOf(secondary, if (primary) Color.WHITE else blue),
            ))
            textSize = 15f
            isAllCaps = false
            minHeight = dp(52)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            val surface = shape(if (primary) blue else Color.WHITE, if (primary) blue else outline)
            background = RippleDrawable(ColorStateList.valueOf(0x332847AC), surface, null)
            setOnClickListener { action() }
            append(this, 10)
        }

    fun status(): TextView = text(null, 16).apply {
        setTextColor(secondary)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        append(this, 10)
    }

    fun divider() {
        page.addView(View(context).apply { setBackgroundColor(outline) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
                topMargin = dp(30)
                bottomMargin = dp(24)
            })
    }

    private fun text(label: Int?, size: Int) = TextView(context).apply {
        label?.let(::setText)
        textSize = size.toFloat()
        setTextColor(ink)
    }

    private fun append(view: View, top: Int = 0) {
        page.addView(view, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(top) })
    }

    private fun shape(fill: Int, border: Int) = GradientDrawable().apply {
        setColor(fill)
        setStroke(dp(1), border)
        cornerRadius = dp(12).toFloat()
    }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()

    private companion object {
        val ink = Color.rgb(24, 32, 58)
        val secondary = Color.rgb(73, 84, 114)
        val blue = Color.rgb(40, 71, 172)
        val outline = Color.rgb(199, 207, 227)
    }
}
