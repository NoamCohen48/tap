package io.github.noamcohen48.tap.companion.voice

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View

/** Bars that follow the last moments of loudness, newest at the end. */
internal class WaveView(context: Context, color: Int) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    private val levels = FloatArray(BARS)

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun push(level: Float) {
        System.arraycopy(levels, 1, levels, 0, BARS - 1)
        levels[BARS - 1] = level
        invalidate()
    }

    fun clear() {
        levels.fill(0f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val step = width / (BARS * 2f - 1)
        for (index in levels.indices) {
            val bar = step + (height - step) * levels[index]
            val left = index * step * 2
            canvas.drawRoundRect(left, (height - bar) / 2, left + step, (height + bar) / 2, step / 2, step / 2, paint)
        }
    }

    private companion object { const val BARS = 9 }
}
