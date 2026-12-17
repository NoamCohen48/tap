package io.github.noamcohen48.tap.driver

import android.graphics.Bitmap
import android.graphics.Point
import android.graphics.Rect
import android.view.Display
import androidx.test.uiautomator.UiObject2
import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.Bounds
import io.github.noamcohen48.tap.api.v1.CheckpointStatus
import io.github.noamcohen48.tap.api.v1.VisualCheckpoint
import java.io.ByteArrayOutputStream
import kotlin.math.max

/** Captures one frame and keeps coordinates from the actual gesture's lookup and injection. */
internal class TapVisualCheckpoint : AutoCloseable {
    private var bitmap: Bitmap? = null
    private var captureAttempted = false
    private val evidence = VisualCheckpoint.newBuilder()

    fun capture(artifacts: ArtifactCommands) {
        captureAttempted = true
        bitmap = runCatching { artifacts.visualBitmap() }.getOrNull()
    }

    fun target(element: UiObject2, bounds: () -> Rect) {
        if (bitmap == null) return
        runCatching {
            if (element.displayId == Display.DEFAULT_DISPLAY) {
                val rect = bounds()
                evidence.addTargets(
                    Bounds.newBuilder().setLeft(rect.left).setTop(rect.top).setRight(rect.right).setBottom(rect.bottom),
                )
            }
        }
    }

    fun observed(element: UiObject2) {
        runCatching {
            if (!element.accessibilityNodeInfo.isPassword) {
                element.text?.take(256)?.let(evidence::setObservedText)
            }
        }
    }

    fun touched(point: Point) {
        evidence.setTouchX(point.x).setTouchY(point.y)
    }

    fun build(): VisualCheckpoint {
        val source = bitmap ?: return evidence.setStatus(
            if (captureAttempted) CheckpointStatus.CHECKPOINT_STATUS_UNAVAILABLE else CheckpointStatus.CHECKPOINT_STATUS_SKIPPED,
        ).build()
        return runCatching {
            val longest = max(source.width, source.height)
            val scaled = if (longest <= 640) source else Bitmap.createScaledBitmap(
                source,
                (source.width * 640 / longest).coerceAtLeast(1),
                (source.height * 640 / longest).coerceAtLeast(1),
                true,
            )
            try {
                val out = ByteArrayOutputStream()
                if (!scaled.compress(Bitmap.CompressFormat.JPEG, 70, out) || out.size() > 128 * 1024) null else
                    evidence.setScreenWidth(source.width).setScreenHeight(source.height)
                        .setJpeg(ByteString.copyFrom(out.toByteArray()))
                        .setStatus(CheckpointStatus.CHECKPOINT_STATUS_CAPTURED).build()
            } finally {
                if (scaled !== source) scaled.recycle()
            }
        }.getOrNull() ?: evidence.clearTargets().clearTouchX().clearTouchY()
            .setStatus(CheckpointStatus.CHECKPOINT_STATUS_UNAVAILABLE).build()
    }

    override fun close() {
        bitmap?.recycle()
        bitmap = null
    }
}
