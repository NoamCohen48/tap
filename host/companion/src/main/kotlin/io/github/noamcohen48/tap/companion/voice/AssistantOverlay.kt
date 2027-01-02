package io.github.noamcohen48.tap.companion.voice

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.ContextThemeWrapper
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.animation.DecelerateInterpolator
import io.github.noamcohen48.tap.companion.R
import io.github.noamcohen48.tap.companion.control.PhoneControlService
import io.github.noamcohen48.tap.companion.ui.TapUi

/**
 * Tap over other apps: a card while it listens, asks or answers, and a bubble while it works. The bubble
 * takes no touches, because the driver refuses a tap under a window that does.
 *
 * Every call may come from any thread. Phone control through Accessibility may show it; otherwise Android's
 * permission to draw over apps is needed, and without both nothing is shown.
 */
internal class AssistantOverlay(context: Context, private val onCancel: () -> Unit) : Hearing {
    private val main = Handler(Looper.getMainLooper())
    private val themed = ContextThemeWrapper(
        context.createDisplayContext(context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY))
            .createWindowContext(LayoutParams.TYPE_APPLICATION_OVERLAY, null),
        R.style.TapTheme,
    )
    private val windows = themed.getSystemService(WindowManager::class.java)
    private val ui = TapUi(themed)
    private val card by lazy { AssistantCard(ui, onCancel) }
    private val bubble by lazy { WorkingBubble(ui) }
    private var shown: View? = null
    private var shownIn: WindowManager = windows

    fun listening() = onCard {
        mute(false)
        card.listening()
    }
    fun asking(question: String, options: List<String>, onChoice: (String) -> Unit) =
        onCard { card.asking(question, options, onChoice) }
    fun says(text: String) = onCard { card.says(text) }
    override fun hearing(active: Boolean) = onMain { card.hearing(active) }
    override fun muted(active: Boolean) = onMain { mute(active) }
    override fun pause() = onMain { bubble.words(null) }
    override fun partial(text: String) = onMain { if (shown === bubble.view) bubble.words(text) else card.partial(text) }
    override fun level(value: Float) = onMain { card.wave.push(value) }

    fun working(step: String) = showBubble(step, busy = true)

    /** Out of the way of the app, with the microphone still open. */
    fun waiting(hint: String) = showBubble(hint, busy = false)

    private fun showBubble(text: String, busy: Boolean) = onMain {
        bubble.label(text, busy)
        show(bubble.view, bubble::place)
    }

    private fun mute(active: Boolean) {
        card.muted(active)
        bubble.muted(active)
    }

    fun hide() = onMain { remove() }

    private fun onCard(change: () -> Unit) = onMain {
        change()
        show(card.view) { params ->
            params.width = minOf(windows.currentWindowMetrics.bounds.width(), ui.dp(480))
            params.flags = params.flags or LayoutParams.FLAG_NOT_TOUCH_MODAL
            params.setFitInsetsTypes(WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout())
        }
    }

    private fun show(view: View, place: (LayoutParams) -> Unit) {
        val service = PhoneControlService.running.value
        // Android takes down what a service showed when that is switched off.
        if (shown === view && (service != null || shownIn === windows)) return
        if (service == null && !Settings.canDrawOverlays(themed)) return
        remove()
        val manager = service?.getSystemService(WindowManager::class.java) ?: windows
        val params = LayoutParams(
            LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
            if (service != null) LayoutParams.TYPE_ACCESSIBILITY_OVERLAY else LayoutParams.TYPE_APPLICATION_OVERLAY,
            LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            title = "Ask Tap"
            place(this)
        }
        try {
            manager.addView(view, params)
        } catch (_: WindowManager.BadTokenException) {
            return // The permission was taken back a moment ago. The notification still tells the state.
        }
        shown = view
        shownIn = manager
        if (ValueAnimator.areAnimatorsEnabled()) {
            view.alpha = 0f
            view.translationY = -ui.dp(16).toFloat()
            view.animate().alpha(1f).translationY(0f).setDuration(200).setInterpolator(DecelerateInterpolator(2f)).start()
        }
    }

    private fun remove() {
        shown?.let {
            it.animate().cancel()
            it.alpha = 1f
            it.translationY = 0f
            shownIn.removeViewImmediate(it)
        }
        shown = null
    }

    private fun onMain(change: () -> Unit) {
        if (Looper.myLooper() == main.looper) change() else main.post(change)
    }
}
