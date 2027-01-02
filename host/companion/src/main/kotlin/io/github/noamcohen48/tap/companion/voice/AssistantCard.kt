package io.github.noamcohen48.tap.companion.voice

import android.text.TextUtils
import android.view.View
import android.widget.LinearLayout
import io.github.noamcohen48.tap.companion.R
import io.github.noamcohen48.tap.companion.ui.TapUi
import io.github.noamcohen48.tap.companion.ui.put

/** What Tap hears, asks and answers. */
internal class AssistantCard(private val ui: TapUi, onCancel: () -> Unit) {
    val wave = WaveView(ui.context, ui.ink)
    private val status = ui.text(size = 15, color = ui.muted)
    private val message = ui.text(size = 21, weight = 500).apply {
        maxLines = 7
        ellipsize = TextUtils.TruncateAt.END
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val choices = ui.column()
    private val notice = ui.text(ui.context.getString(R.string.card_muted), 15).apply {
        visibility = View.GONE
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val hint = ui.text(ui.context.getString(R.string.card_answer_hint), 15, ui.muted)

    val view: View = ui.column().apply {
        // Room for the shadow, which a window would otherwise cut off.
        setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(28))
        clipToPadding = false
        put(ui.column().apply {
            background = ui.shape(ui.background, 28, ui.outline)
            elevation = ui.dp(12).toFloat()
            setPadding(ui.dp(20), ui.dp(10), ui.dp(10), ui.dp(20))
            put(ui.row().apply {
                put(ui.image(R.drawable.ic_tap_mark), width = ui.dp(30), height = ui.dp(30), end = ui.dp(12))
                put(status, width = 0, weight = 1f)
                put(wave, width = ui.dp(56), height = ui.dp(28), end = ui.dp(4))
                put(ui.iconButton(R.drawable.ic_close, R.string.card_stop, onCancel), width = ui.dp(48), height = ui.dp(48))
            })
            put(ui.column().apply {
                setPadding(0, 0, ui.dp(10), 0)
                put(message, ui.dp(6))
                put(notice, ui.dp(10))
                put(choices)
                put(hint, ui.dp(14))
            })
        })
    }

    fun listening() = set(R.string.card_listening, ui.context.getString(R.string.card_say_it), emptyList()) {}

    fun asking(question: String, options: List<String>, onChoice: (String) -> Unit) =
        set(R.string.card_asking, question, options, onChoice)

    fun says(text: String) = set(R.string.app_name, text, emptyList()) {}

    /** Shows whether the microphone is open. */
    fun hearing(active: Boolean) {
        wave.clear()
        wave.visibility = if (active) View.VISIBLE else View.INVISIBLE
        hint.visibility = if (active && choices.childCount > 0) View.VISIBLE else View.GONE
    }

    /** Says that Android gives the sound to another app. Buttons still work. */
    fun muted(active: Boolean) { notice.visibility = if (active) View.VISIBLE else View.GONE }

    /** The words so far. While a question is open they go under it, so the question stays readable. */
    fun partial(text: String) {
        if (choices.tag == null) message.show(text, ui.ink) else status.text = text
    }

    private fun set(state: Int, text: String, options: List<String>, onChoice: (String) -> Unit) {
        status.setText(state)
        message.show(text, if (state == R.string.card_listening) ui.muted else ui.ink)
        choices.tag = if (state == R.string.card_asking) true else null
        choices.removeAllViews()
        // Short pairs fit side by side; anything longer gets a line each.
        val line = options.size == 2 && options.all { it.length <= 14 }
        choices.orientation = if (line) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        options.forEachIndexed { index, option ->
            val button = ui.button(option, filled = false) { onChoice(option) }
            if (line) choices.put(button, ui.dp(16), width = 0, weight = 1f, end = if (index == 0) ui.dp(8) else 0)
            else choices.put(button, ui.dp(if (index == 0) 16 else 8))
        }
        hearing(false)
    }

    private fun android.widget.TextView.show(value: String, color: Int) {
        text = value
        setTextColor(color)
    }
}
