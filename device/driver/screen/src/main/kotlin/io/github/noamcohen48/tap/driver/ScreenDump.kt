package io.github.noamcohen48.tap.driver

import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.protocol.CommandFailure
import io.github.noamcohen48.tap.protocol.MAX_CONTROL_PAYLOAD
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream

/** The (diagnostic-only) hierarchy dump of [HierarchyDump] as text that fits one answer. */
class ScreenDump(
    private val screen: Screen,
) {
    fun read(forScreenshot: Boolean = false): String =
        try {
            LimitedOutputStream(MAX_HIERARCHY_BYTES).use { output ->
                HierarchyDump.write(screen, output, screen.context.resources.displayMetrics.densityDpi, forScreenshot)
                output.content()
            }
        } catch (_: OutputLimitExceeded) {
            throw CommandFailure(ErrorCode.ERR_PAYLOAD_TOO_LARGE, message = "Hierarchy exceeded $MAX_HIERARCHY_BYTES bytes")
        }

    private companion object {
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
