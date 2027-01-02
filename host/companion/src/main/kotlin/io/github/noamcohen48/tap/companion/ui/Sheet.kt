package io.github.noamcohen48.tap.companion.ui

import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView

/** A card that comes up from the bottom for one choice or one value. Back, or a tap beside it, leaves it. */
internal class Sheet(private val screen: TapScreen, title: CharSequence) {
    private val ui = screen.ui
    private val dialog = Dialog(screen, android.R.style.Theme_Material_NoActionBar)

    /** What is under the title. Replace its views to redraw it. */
    val content: LinearLayout = ui.column()

    init {
        val card = ui.column().apply {
            background = ui.shape(ui.surface, 24, ui.outline)
            clipToOutline = true
            isClickable = true // Else a tap on it would count as beside it.
            setPadding(ui.dp(4), ui.dp(20), ui.dp(4), ui.dp(12))
            put(ui.title(title, 20).apply { setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(8)) })
            put(ScrollView(screen).apply { addView(content, FrameLayout.LayoutParams(-1, -2)) }, height = -2, weight = 1f)
        }
        val around = FrameLayout(screen).apply {
            addView(card, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
            setOnClickListener { dialog.dismiss() }
            setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                view.setPadding(safe.left + ui.dp(8), safe.top + ui.dp(24), safe.right + ui.dp(8), safe.bottom + ui.dp(8))
                insets
            }
        }
        dialog.setContentView(around)
        dialog.setTitle(title) // Read out when it opens.
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setDimAmount(.6f)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDecorFitsSystemWindows(false)
            statusBarColor = Color.TRANSPARENT
            navigationBarColor = Color.TRANSPARENT
            setWindowAnimations(android.R.style.Animation_InputMethod)
        }
    }

    val open get() = dialog.isShowing

    fun show() = apply { dialog.show() }

    /** With the keyboard, for a sheet with a text field. */
    fun showTyping() = apply {
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
    }

    fun close() = dialog.dismiss()

    fun heading(text: CharSequence) = content.put(ui.text(text, 14, ui.muted, 500).apply {
        setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(4))
        isAccessibilityHeading = true
    })

    fun note(text: CharSequence) = content.put(ui.text(text, 14, ui.muted).apply { setPadding(ui.dp(16), ui.dp(4), ui.dp(16), ui.dp(10)) })

    fun choice(title: CharSequence, detail: CharSequence, chosen: Boolean, action: () -> Unit) =
        content.put(Row(ui, null, title, Row.End.RADIO).apply {
            this.detail = detail
            checked = chosen
            onClick { close(); action() }
        }.view)

    fun action(title: CharSequence, icon: Int, color: Int = ui.muted, action: () -> Unit) =
        content.put(Row(ui, ui.image(icon, color), title, Row.End.NONE).onClick { close(); action() }.view)
}
