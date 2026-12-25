package io.github.noamcohen48.tap.driver

import android.app.Instrumentation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import io.github.noamcohen48.tap.api.v1.Bounds
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.ImageFormat
import io.github.noamcohen48.tap.api.v1.ScreenshotGeometry
import io.github.noamcohen48.tap.driver.engine.BlobTransfer
import io.github.noamcohen48.tap.driver.engine.CommandContext
import io.github.noamcohen48.tap.protocol.CommandFailure
import io.github.noamcohen48.tap.protocol.ErrorDetail
import io.github.noamcohen48.tap.protocol.JPEG_MEDIA_TYPE
import io.github.noamcohen48.tap.protocol.MAX_ARTIFACT_BYTES
import io.github.noamcohen48.tap.protocol.MAX_CONTROL_PAYLOAD
import io.github.noamcohen48.tap.wire.v1.ArtifactInfo
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream

/** Diagnostic artifacts: the screenshot blob and the (diagnostic-only) hierarchy dump. */
internal class ArtifactCommands(
    private val instrumentation: Instrumentation,
    private val device: UiDevice,
    private val objects: UiObjectAccess,
    private val visibleBounds: VisibleBounds,
) {
    fun bitmap(): Bitmap? = instrumentation.uiAutomation.takeScreenshot()

    fun dumpHierarchy(forScreenshot: Boolean = false): String =
        try {
            LimitedOutputStream(MAX_HIERARCHY_BYTES).use { output ->
                HierarchyDump.write(device, output, instrumentation.context.resources.displayMetrics.densityDpi, forScreenshot)
                output.content()
            }
        } catch (_: OutputLimitExceeded) {
            throw CommandFailure(ErrorCode.ERR_PAYLOAD_TOO_LARGE, message = "Hierarchy exceeded $MAX_HIERARCHY_BYTES bytes")
        }

    /**
     * Screenshot streamed as a blob ahead of the response. Pure query: an aborted transfer
     * reports `CANCELLED`/`DEADLINE_EXCEEDED`, never a partial artifact.
     */
    fun screenshot(context: CommandContext, target: CompiledSelector?, includeSnapshot: Boolean, format: ImageFormat): ArtifactInfo {
        context.checkpoint()
        val display = if (target != null || includeSnapshot) displayFrame() else null
        val hierarchy = if (includeSnapshot) dumpHierarchy(forScreenshot = true) else null
        val crop = target?.let { readCrop(it, requireNotNull(display).region) }
        var bitmap: Bitmap? = null
        var image: Bitmap? = null
        val width: Int
        val height: Int
        val encoded =
            try {
                context.checkpoint()
                val captured = bitmap()
                    ?: throw CommandFailure(ErrorCode.ERR_ARTIFACT_TRANSFER_FAILED, detail = ErrorDetail.CAPTURE_FAILED)
                bitmap = captured
                if (display != null) {
                    // Like Studio, both the bitmap and bounds are already in current display orientation.
                    // Check on both sides of the capture, including rotations that preserve dimensions.
                    if (captured.width != display.width || captured.height != display.height || displayFrame() != display) {
                        invalidFrame("Display geometry changed while taking the screenshot")
                    }
                    context.checkpoint()
                    if (crop != null) {
                        val after = readCropAfterCapture(target, display.region)
                        try {
                            if (after != crop) invalidFrame("Target changed while taking the screenshot")
                        } finally {
                            after.recycle()
                        }
                    }
                    if (hierarchy != null && dumpHierarchy(forScreenshot = true) != hierarchy) {
                        invalidFrame("Screen hierarchy changed while taking the screenshot")
                    }
                    if (displayFrame() != display) invalidFrame("Display geometry changed while taking the screenshot")
                }
                val output = crop?.region?.let { Bitmap.createBitmap(captured, it.left, it.top, it.width(), it.height()) } ?: captured
                image = output
                width = output.width
                height = output.height
                ByteArrayOutputStream().also {
                    val written =
                        if (format == ImageFormat.IMAGE_FORMAT_JPEG) {
                            output.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it)
                        } else {
                            output.compress(Bitmap.CompressFormat.PNG, 100, it)
                        }
                    if (!written) {
                        throw CommandFailure(ErrorCode.ERR_ARTIFACT_TRANSFER_FAILED, detail = ErrorDetail.CAPTURE_FAILED)
                    }
                }.toByteArray()
            } finally {
                if (image !== bitmap) image?.recycle()
                bitmap?.recycle()
                crop?.recycle()
            }
        if (encoded.size > MAX_ARTIFACT_BYTES) {
            throw CommandFailure(ErrorCode.ERR_ARTIFACT_TRANSFER_FAILED, detail = ErrorDetail.ARTIFACT_TOO_LARGE)
        }
        context.checkpoint()
        val (blob, outcome) = context.transferBlob(if (format == ImageFormat.IMAGE_FORMAT_JPEG) JPEG_MEDIA_TYPE else "image/png", encoded)
        return when (outcome) {
            BlobTransfer.Outcome.COMPLETED -> blob.artifactInfo(width, height).toBuilder().apply {
                if (display != null) {
                    geometry = ScreenshotGeometry.newBuilder()
                        .setDisplayWidth(display.width)
                        .setDisplayHeight(display.height)
                        .setRotation(display.rotation)
                        .setRegion((crop?.region ?: display.region).toBounds())
                        .apply { crop?.let { targetBounds = it.raw.toBounds() } }
                        .build()
                }
                hierarchy?.let { hierarchyXml = it }
            }.build()
            BlobTransfer.Outcome.CANCELLED -> throw CommandFailure(ErrorCode.ERR_CANCELLED)
            BlobTransfer.Outcome.DEADLINE_EXCEEDED -> throw CommandFailure(ErrorCode.ERR_DEADLINE_EXCEEDED)
            BlobTransfer.Outcome.WRITE_FAILED ->
                throw CommandFailure(ErrorCode.ERR_ARTIFACT_TRANSFER_FAILED, detail = ErrorDetail.BLOB_INCOMPLETE)
        }
    }

    private data class DisplayFrame(val width: Int, val height: Int, val rotation: Int) {
        val region get() = Rect(0, 0, width, height)
    }

    private fun displayFrame(): DisplayFrame {
        val displays = instrumentation.context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val display = displays.getDisplay(Display.DEFAULT_DISPLAY) ?: invalidFrame("Default display is unavailable")
        val size = Point()
        @Suppress("DEPRECATION")
        display.getRealSize(size)
        return DisplayFrame(size.x, size.y, display.rotation)
    }

    private data class Crop(val node: AccessibilityNodeInfo, val raw: Rect, val region: Rect) {
        @Suppress("DEPRECATION")
        fun recycle() = node.recycle()
    }

    private fun readCrop(target: CompiledSelector, display: Rect): Crop {
        val element = objects.resolveTarget(target)
        try {
            val node = element.accessibilityNodeInfo
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                (node.window?.displayId ?: Display.DEFAULT_DISPLAY) != Display.DEFAULT_DISPLAY
            ) invalidFrame("Target is on a different display")
            val raw = Rect().also(node::getBoundsInScreen)
            val region = visibleBounds.forScreenshot(node, display)
            if (!node.isVisibleToUser || region.isEmpty) invalidFrame("Target has no visible area in the screenshot")
            // Copy the identity before recycling the UiObject2 and its node.
            @Suppress("DEPRECATION")
            return Crop(AccessibilityNodeInfo.obtain(node), raw, region)
        } finally {
            element.recycle()
        }
    }

    private fun readCropAfterCapture(target: CompiledSelector, display: Rect): Crop =
        try {
            readCrop(target, display)
        } catch (error: CommandFailure) {
            if (error.code != ErrorCode.ERR_NOT_FOUND && error.code != ErrorCode.ERR_AMBIGUOUS) throw error
            invalidFrame("Target changed while taking the screenshot")
        } catch (_: StaleObjectException) {
            invalidFrame("Target changed while taking the screenshot")
        }

    private fun Rect.toBounds(): Bounds =
        Bounds.newBuilder().setLeft(left).setTop(top).setRight(right).setBottom(bottom).build()

    private fun invalidFrame(message: String): Nothing =
        throw CommandFailure(ErrorCode.ERR_ARTIFACT_TRANSFER_FAILED, detail = ErrorDetail.INVALID_SCREENSHOT_FRAME, message = message)

    private companion object {
        /** Small text stays readable; see `docs/guide/artifacts.md`. */
        const val JPEG_QUALITY = 90

        /** The dump travels as a UTF-8 string inside one control frame, with headroom for the envelope. */
        const val MAX_HIERARCHY_BYTES = (MAX_CONTROL_PAYLOAD - 1_024) / 2
    }
}

/** An in-memory stream that refuses to grow past [limit] bytes ([OutputLimitExceeded]). */
internal class LimitedOutputStream(
    private val limit: Int,
) : OutputStream() {
    private val output = ByteArrayOutputStream()

    override fun write(value: Int) {
        ensureCapacity(1)
        output.write(value)
    }

    override fun write(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ) {
        ensureCapacity(length)
        output.write(bytes, offset, length)
    }

    fun content(): String = output.toString(Charsets.UTF_8.name())

    private fun ensureCapacity(additionalBytes: Int) {
        if (additionalBytes < 0 || output.size() > limit - additionalBytes) {
            throw OutputLimitExceeded()
        }
    }
}

internal class OutputLimitExceeded : IOException()
