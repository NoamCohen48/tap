package io.github.noamcohen48.tap.companion.voice

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.hardware.input.InputManager
import android.os.Build
import android.os.SystemClock
import android.text.TextUtils
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager.LayoutParams
import io.github.noamcohen48.tap.companion.R
import io.github.noamcohen48.tap.companion.ui.TapUi
import io.github.noamcohen48.tap.companion.ui.put
import kotlin.math.PI
import kotlin.math.sin

/**
 * Says that Tap is thinking, or what it is doing. It is drawn over the app Tap is working in, so touches
 * have to pass through it, the driver's among them.
 */
internal class WorkingBubble(private val ui: TapUi) {
    private val text = ui.text(size = 16, weight = 500).apply {
        maxLines = 1
        maxWidth = ui.dp(230)
        ellipsize = TextUtils.TruncateAt.START // The newest words matter most.
    }

    private val mark = ThinkingMark(ui)
    private var label = ""
    private var waiting = false
    private var muted = false

    val view: View = ui.row().apply {
        background = ui.shape(ui.background, 30, ui.control)
        setPadding(ui.dp(12), ui.dp(10), ui.dp(20), ui.dp(10))
        put(mark, width = ui.dp(36), height = ui.dp(36), end = ui.dp(12))
        put(text, width = -2)
    }

    fun label(value: String, busy: Boolean) {
        label = value
        waiting = !busy
        words(null)
        mark.busy = busy
    }

    /** What Tap is doing matters more, so this shows only while it waits. */
    fun muted(active: Boolean) {
        muted = active
        words(null)
    }

    /** What the person is saying, in place of the label until they pause. */
    fun words(value: String?) { text.text = value?.let { "“$it”" } ?: if (muted && waiting) ui.context.getString(R.string.bubble_muted) else label }

    fun place(params: LayoutParams) {
        params.y = ui.dp(8)
        params.flags = params.flags or LayoutParams.FLAG_NOT_TOUCHABLE
        params.setFitInsetsTypes(WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout())
        // Android drops touches that pass through a window of another app that is less see-through than this.
        if (Build.VERSION.SDK_INT >= 31) {
            params.alpha = ui.context.getSystemService(InputManager::class.java).maximumObscuringOpacityForTouch
        }
    }
}

/** Tap's mark with a turning ring and a breathing dot. It stands still when animations are off. */
private class ThinkingMark(private val ui: TapUi) : View(ui.context) {
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ui.accent }
    private val animated = ValueAnimator.areAnimatorsEnabled()
    private val moves get() = busy && animated
    var busy = true
        set(value) {
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val time = if (moves) SystemClock.uptimeMillis() else 0L
        val stroke = width * .09f
        ring.strokeWidth = stroke
        ring.color = ui.control
        canvas.drawCircle(width / 2f, height / 2f, (width - stroke) / 2, ring)
        ring.color = ui.accent
        if (busy) canvas.drawArc(stroke / 2, stroke / 2, width - stroke / 2, height - stroke / 2, time % TURN_MS * 360f / TURN_MS, 110f, false, ring)
        val breath = sin(time % BREATH_MS * 2 * PI / BREATH_MS).toFloat()
        canvas.drawCircle(width / 2f, height / 2f, width * (.17f + .03f * breath), dot)
        if (moves) postInvalidateOnAnimation()
    }

    private companion object {
        const val TURN_MS = 1_100L
        const val BREATH_MS = 1_600L
    }
}
