package io.github.noamcohen48.tap.companion

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

/** Shared typography, color roles, touch targets and insets for the app's native views. */
internal class CompanionLayout(private val activity: Activity) {
    val ink = activity.getColor(R.color.tap_ink)
    val muted = activity.getColor(R.color.tap_muted)
    val background = activity.getColor(R.color.tap_background)
    val tint = activity.getColor(R.color.tap_tint)
    val outline = activity.getColor(R.color.tap_outline)
    val surface = activity.getColor(R.color.tap_surface)
    val primary = activity.getColor(R.color.tap_primary)
    val onPrimary = activity.getColor(R.color.tap_on_primary)

    val page = column().apply {
        setPadding(dp(24), dp(8), dp(24), dp(16))
        isFocusableInTouchMode = true
    }

    fun mount(content: View = scroll(page)) {
        activity.setContentView(FrameLayout(activity).apply {
            setBackgroundColor(this@CompanionLayout.background)
            addView(content, FrameLayout.LayoutParams(-1, -1))
            setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
        })
    }

    fun scroll(content: View) = ScrollView(activity).apply {
        isFillViewport = true
        clipToPadding = false
        addView(content, FrameLayout.LayoutParams(-1, -2))
    }

    fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

    fun row() = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }

    fun toolbar(title: Int, back: (() -> Unit)? = null, settings: (() -> Unit)? = null) {
        val bar = row()
        if (back != null) bar.addView(iconButton(R.drawable.ic_back, R.string.go_back, back),
            LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(8) })
        else bar.addView(ImageView(activity).apply {
            setImageResource(R.drawable.ic_tap_mark)
            imageTintList = ColorStateList.valueOf(primary)
            scaleType = ImageView.ScaleType.CENTER
            background = shape(tint, 12)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) })
        bar.addView(text(title, 21, strong = true).apply { isAccessibilityHeading = true },
            LinearLayout.LayoutParams(0, -2, 1f))
        if (settings != null) bar.addView(iconButton(R.drawable.ic_settings, R.string.settings_title, settings),
            LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(8) })
        append(bar, parent = page)
    }

    fun heading(label: Int, top: Int = 0, display: Boolean = false, parent: LinearLayout = page): TextView =
        append(text(label, if (display) 39 else 21, strong = true).apply {
            isAccessibilityHeading = true
            letterSpacing = if (display) -.035f else -.01f
            includeFontPadding = false
        }, top, parent)

    fun body(label: Int, top: Int = 0, parent: LinearLayout = page): TextView =
        append(text(label, 16, color = muted).apply { setLineSpacing(dp(4).toFloat(), 1f) }, top, parent)

    fun status(top: Int = 12, parent: LinearLayout = page): TextView =
        append(text(0, 15, color = muted).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setLineSpacing(dp(4).toFloat(), 1f)
        }, top, parent)

    fun button(label: Int, filled: Boolean = false, action: () -> Unit): Button =
        append(makeButton(label, filled, action), 8)

    fun makeButton(label: Int, filled: Boolean = false, action: () -> Unit): Button =
        Button(activity, null, android.R.attr.borderlessButtonStyle).apply {
            setText(label)
            isAllCaps = false
            textSize = 15f
            minHeight = dp(50)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setTextColor(buttonText(if (filled) onPrimary else primary))
            background = ripple(if (filled) primary else surface, 14, if (filled) null else outline)
            setOnClickListener { action() }
        }

    fun iconButton(icon: Int, label: Int, action: () -> Unit) = ImageButton(activity).apply {
        setImageResource(icon)
        imageTintList = buttonText(ink)
        contentDescription = activity.getString(label)
        scaleType = ImageView.ScaleType.CENTER
        background = ripple(tint, 16)
        setOnClickListener { action() }
    }

    fun divider(top: Int = 24) {
        page.addView(View(activity).apply { setBackgroundColor(outline) },
            LinearLayout.LayoutParams(-1, dp(1)).apply { topMargin = dp(top) })
    }

    fun text(label: Int, size: Int, color: Int = ink, strong: Boolean = false) = TextView(activity).apply {
        if (label != 0) setText(label)
        textSize = size.toFloat()
        setTextColor(color)
        if (strong) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    fun <T : View> append(view: T, top: Int = 0, parent: LinearLayout = page): T = view.apply {
        parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) })
    }

    fun shape(color: Int, radius: Int, border: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        border?.let { setStroke(dp(1), it) }
    }

    private fun ripple(color: Int, radius: Int, border: Int? = null) = RippleDrawable(
        ColorStateList.valueOf(activity.getColor(R.color.tap_ripple)), shape(color, radius, border), null,
    )

    private fun buttonText(color: Int) = ColorStateList(
        arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()), intArrayOf(muted, color),
    )

    fun dp(value: Int) = (value * activity.resources.displayMetrics.density).roundToInt()
}
