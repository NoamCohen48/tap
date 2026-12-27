package io.github.noamcohen48.tap.driver

import android.app.Instrumentation
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.EvidenceMissingReason
import io.github.noamcohen48.tap.api.v1.EvidenceStatus
import io.github.noamcohen48.tap.driver.engine.CommandContext
import io.github.noamcohen48.tap.driver.engine.ToastEventBuffer
import io.github.noamcohen48.tap.protocol.CommandFailure
import io.github.noamcohen48.tap.protocol.MAX_EVIDENCE_IMAGE_BYTES
import io.github.noamcohen48.tap.wire.v1.CaptureEvidence
import io.github.noamcohen48.tap.wire.v1.CapturedEvidence
import io.github.noamcohen48.tap.wire.v1.CapturedPart
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeoutException
import kotlin.math.max

/**
 * The screen as evidence of a command that ended (`.docs/step-evidence.md`): a picture and the
 * hierarchy, in the order the request asks for, each read once by [ScreenReads] within the request's own budget. It never fails: a
 * part that could not be read says why.
 */
internal class EvidenceCommands(
    private val instrumentation: Instrumentation,
    private val artifacts: ArtifactCommands,
    private val ends: CommandEnds,
    private val toasts: ToastEventBuffer,
) {
    private var reads: ScreenReads? = null

    val idle: Boolean get() = reads?.idle ?: true

    private class Shot(
        val bitmap: Bitmap,
        val secureWindows: List<String>,
    )

    fun capture(
        context: CommandContext,
        command: CaptureEvidence,
    ): CapturedEvidence {
        val reads = reads ?: ScreenReads(context::nowMs).also { reads = it }
        val settled = if (command.settleMs > 0) settle(command.settleMs) else null
        val until = context.nowMs() + command.budgetMs
        val (picture, hierarchy) = read(reads, command)
        val result = CapturedEvidence.newBuilder().setCommandsBetween(ends.since(command.afterRequestId))
        settled?.let(result::setSettled)
        conditions(result)
        // Read first, the picture is compressed here while the hierarchy is still being read.
        val image = picture?.await(until)
        val encoded = (image as? Read.Done)?.value?.let { encode(it, sizes(command.maxImageEdge)) }
        val screen = hierarchy.await(until)
        if (screen is Read.Done) {
            result.hierarchyXml = screen.value
            // Last: a toast shows a moment after the input that caused it. Without a screen to go with, they wait for the next.
            result.addAllToasts(toasts.take(command.keepToasts).takeLast(MAX_TOASTS))
        }
        ((screen as? Read.Failed)?.error as? OtherAppInFront)?.let { result.packageName = it.packageName }
        encoded?.let { result.setJpeg(ByteString.copyFrom(it.bytes)).setImageWidth(it.width).setImageHeight(it.height) }
        val secure = (image as? Read.Done)?.value?.secureWindows.orEmpty()
        return result
            .setScreen(part(context, command, screen))
            .setImage(
                when {
                    image == null -> CapturedPart.newBuilder().setStatus(EvidenceStatus.EVIDENCE_STATUS_OFF).build()
                    secure.isNotEmpty() ->
                        missing(EvidenceMissingReason.EVIDENCE_MISSING_REASON_SECURE_WINDOW, "FLAG_SECURE: ${secure.first()}")
                    image is Read.Done && encoded == null ->
                        missing(EvidenceMissingReason.EVIDENCE_MISSING_REASON_TOO_LARGE, "The picture does not fit $MAX_EVIDENCE_IMAGE_BYTES bytes")
                    else -> part(context, command, image)
                },
            ).build()
    }

    private fun read(
        reads: ScreenReads,
        command: CaptureEvidence,
    ): Pair<ScreenReads.Pending<Shot>?, ScreenReads.Pending<String>> {
        // Asked on the thread of the reads: an app that hangs does not answer this either.
        val front = FrontApp(command.packagesList) { instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() }
        val dump = front.guard { artifacts.dumpHierarchy() }
        val shoot = front.guardPicture(::shoot)
        if (command.image && command.imageLast) {
            val (hierarchy, picture) = reads.start(dump, shoot)
            return picture to requireNotNull(hierarchy)
        }
        return reads.start(shoot.takeIf { command.image }, dump)
    }

    /** Whether the accessibility events paused for [SETTLE_PAUSE_MS] within [timeoutMs]. */
    private fun settle(timeoutMs: Long): Boolean =
        try {
            instrumentation.uiAutomation.waitForIdle(SETTLE_PAUSE_MS, timeoutMs)
            true
        } catch (_: TimeoutException) {
            false
        }

    private fun conditions(result: CapturedEvidence.Builder) {
        val configuration = Resources.getSystem().configuration
        result
            .setFontScale(configuration.fontScale)
            .setNightMode(configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES)
            .setLocales(configuration.locales.toLanguageTags())
    }

    private fun part(
        context: CommandContext,
        command: CaptureEvidence,
        read: Read<*>,
    ): CapturedPart =
        when (read) {
            is Read.Done -> {
                CapturedPart
                    .newBuilder()
                    .setStatus(EvidenceStatus.EVIDENCE_STATUS_CAPTURED)
                    .setAgeMs(context.nowMs() - read.atMs)
                    .apply { ends.endOf(command.afterRequestId)?.let { afterCommandMs = read.atMs - it } }
                    .build()
            }

            is Read.Failed -> {
                val error = read.error
                if (error is OtherAppInFront) {
                    missing(EvidenceMissingReason.EVIDENCE_MISSING_REASON_OTHER_APP, error.message.orEmpty())
                } else {
                    val tooLarge = (error as? CommandFailure)?.code == ErrorCode.ERR_PAYLOAD_TOO_LARGE
                    missing(
                        if (tooLarge) {
                            EvidenceMissingReason.EVIDENCE_MISSING_REASON_TOO_LARGE
                        } else {
                            EvidenceMissingReason.EVIDENCE_MISSING_REASON_CAPTURE_FAILED
                        },
                        (error as? CommandFailure)?.remoteMessage ?: error.toString(),
                    )
                }
            }

            Read.TimedOut -> {
                missing(EvidenceMissingReason.EVIDENCE_MISSING_REASON_TIMED_OUT, "Not read within ${command.budgetMs} ms")
            }

            Read.Busy -> {
                missing(EvidenceMissingReason.EVIDENCE_MISSING_REASON_DRIVER_BUSY, "An earlier capture has not finished")
            }
        }

    private fun missing(
        reason: EvidenceMissingReason,
        detail: String,
    ): CapturedPart =
        CapturedPart
            .newBuilder()
            .setStatus(EvidenceStatus.EVIDENCE_STATUS_MISSING)
            .setReason(reason)
            .setDetail(detail.take(MAX_DETAIL_CHARS))
            .build()

    /**
     * Android draws a FLAG_SECURE window black (or takes no picture at all) and does not say so.
     * Only then are the window flags read, so an ordinary picture costs nothing more.
     */
    private fun shoot(): Shot {
        val bitmap = artifacts.bitmap()
        if (bitmap != null && !hasBlackWindow(bitmap)) return Shot(bitmap, emptyList())
        val secure = runCatching { SecureWindows.onScreen(shell("dumpsys window windows")) }.getOrDefault(emptyList())
        if (bitmap == null && secure.isEmpty()) error("Android took no picture")
        return Shot(bitmap ?: Bitmap.createBitmap(1, 1, Bitmap.Config.RGB_565), secure)
    }

    private fun hasBlackWindow(bitmap: Bitmap): Boolean {
        val screen = Rect(0, 0, bitmap.width, bitmap.height)
        val windows =
            instrumentation.uiAutomation.windows.mapNotNull { window ->
                Rect().also(window::getBoundsInScreen).takeIf { it.intersect(screen) && it.width() * it.height() >= bitmap.width * bitmap.height / 50 }
            }
        return (windows + screen).any { area -> isBlack(bitmap, area) }
    }

    private fun isBlack(
        bitmap: Bitmap,
        area: Rect,
    ): Boolean {
        var black = 0
        for (row in 0 until SAMPLES) {
            for (column in 0 until SAMPLES) {
                val x = area.left + (area.width() * (2 * column + 1)) / (2 * SAMPLES)
                val y = area.top + (area.height() * (2 * row + 1)) / (2 * SAMPLES)
                if (bitmap.getPixel(x, y) or ALPHA == Color.BLACK) black++
            }
        }
        return black * 10 >= SAMPLES * SAMPLES * 9
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use {
            it.readBytes().toString(Charsets.UTF_8)
        }

    private class Encoded(
        val bytes: ByteArray,
        val width: Int,
        val height: Int,
    )

    private fun encode(
        shot: Shot,
        sizes: List<Pair<Int, Int>>,
    ): Encoded? {
        val source = shot.bitmap
        try {
            if (shot.secureWindows.isNotEmpty()) return null
            for ((longest, quality) in sizes) {
                val scale = (longest.toFloat() / max(source.width, source.height)).coerceAtMost(1f)
                val width = (source.width * scale).toInt().coerceAtLeast(1)
                val height = (source.height * scale).toInt().coerceAtLeast(1)
                val scaled = if (scale == 1f) source else Bitmap.createScaledBitmap(source, width, height, true)
                try {
                    val out = ByteArrayOutputStream()
                    if (scaled.compress(Bitmap.CompressFormat.JPEG, quality, out) && out.size() <= MAX_EVIDENCE_IMAGE_BYTES) {
                        return Encoded(out.toByteArray(), width, height)
                    }
                } finally {
                    if (scaled !== source) scaled.recycle()
                }
            }
            return null
        } finally {
            source.recycle()
        }
    }

    private companion object {
        const val SAMPLES = 24
        const val ALPHA = 0xFF shl 24
        const val MAX_DETAIL_CHARS = 300
        const val MAX_TOASTS = 10

        const val SETTLE_PAUSE_MS = 100L

        /** Long edge and JPEG quality, tried in order until the picture fits. */
        fun sizes(maxEdge: Int): List<Pair<Int, Int>> =
            if (maxEdge > 0) listOf(maxEdge to 70, maxEdge to 40) else listOf(1280 to 80, 1280 to 55, 640 to 70)
    }
}
