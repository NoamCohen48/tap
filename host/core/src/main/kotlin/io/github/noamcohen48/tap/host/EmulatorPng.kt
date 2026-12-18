package io.github.noamcohen48.tap.host

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.InflaterInputStream

private val pngSignature = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
private const val MAX_POSTER_BYTES = 2 * 1024 * 1024
private const val IHDR = 0x49484452
private const val PLTE = 0x504C5445
private const val IDAT = 0x49444154
private const val IEND = 0x49454E44

private data class PngPass(val x: Int, val y: Int, val dx: Int, val dy: Int)

private val plain = listOf(PngPass(0, 0, 1, 1))
private val adam7 =
    listOf(
        PngPass(0, 0, 8, 8), PngPass(4, 0, 8, 8), PngPass(0, 4, 4, 8),
        PngPass(2, 0, 4, 4), PngPass(0, 2, 2, 4), PngPass(1, 0, 2, 2), PngPass(0, 1, 1, 2),
    )

/** Validate the bounded stream without loading the desktop toolkit in the native daemon. */
internal fun validateEmulatorPng(png: ByteArray) {
    require(png.size in 33..MAX_POSTER_BYTES && png.copyOfRange(0, 8).contentEquals(pngSignature)) {
        "camera image must be a PNG of at most 2 MiB"
    }

    val input = ByteBuffer.wrap(png).position(8)
    require(input.int == 13 && input.int == IHDR) { "invalid camera PNG header" }
    val width = input.int
    val height = input.int
    require(width in 1..4096 && height in 1..4096) { "camera PNG dimensions must be in 1..4096" }
    val depth = input.get().toInt()
    val color = input.get().toInt()
    val channels =
        when (color) {
            0, 3 -> 1
            2 -> 3
            4 -> 2
            6 -> 4
            else -> throw IllegalArgumentException("invalid camera PNG color type")
        }
    val supportedDepth =
        when (color) {
            0 -> depth in setOf(1, 2, 4, 8, 16)
            3 -> depth in setOf(1, 2, 4, 8)
            else -> depth in setOf(8, 16)
        }
    require(supportedDepth && input.get().toInt() == 0 && input.get().toInt() == 0) { "invalid camera PNG format" }
    val passes =
        when (input.get().toInt()) {
            0 -> plain
            1 -> adam7
            else -> throw IllegalArgumentException("invalid camera PNG interlace")
        }

    val checksum = CRC32()
    checksum.update(png, 12, 17)
    require(input.int == checksum.value.toInt()) { "invalid camera PNG header checksum" }
    val compressed = ByteArrayOutputStream()
    var palette = false
    var complete = false
    var dataEnded = false
    while (input.remaining() >= 12 && !complete) {
        val length = input.int
        require(length in 0..input.remaining() - 8) { "invalid camera PNG chunk length" }
        val type = input.int
        val start = input.position()
        checksum.reset()
        checksum.update(png, start - 4, length + 4)
        input.position(start + length)
        require(input.int == checksum.value.toInt()) { "invalid camera PNG chunk checksum" }

        if (type != IDAT && compressed.size() > 0) dataEnded = true
        when (type) {
            PLTE -> {
                require(!palette && !dataEnded && length in 3..768 && length % 3 == 0) { "invalid camera PNG palette" }
                palette = true
            }
            IDAT -> {
                require(!dataEnded && (color != 3 || palette)) { "invalid camera PNG data order" }
                compressed.write(png, start, length)
            }
            IEND -> {
                require(length == 0 && !input.hasRemaining()) { "invalid camera PNG ending" }
                complete = true
            }
            else -> require(type and 0x20000000 != 0) { "unsupported camera PNG critical chunk" }
        }
    }
    require(complete && compressed.size() > 0) { "incomplete camera PNG" }

    try {
        InflaterInputStream(ByteArrayInputStream(compressed.toByteArray())).use { pixels ->
            val row = ByteArray((width * channels * depth + 7) / 8)
            for (pass in passes) {
                if (pass.x >= width || pass.y >= height) continue
                val columns = (width - pass.x + pass.dx - 1) / pass.dx
                val rows = (height - pass.y + pass.dy - 1) / pass.dy
                val bytes = (columns * channels * depth + 7) / 8
                repeat(rows) {
                    require(pixels.read() in 0..4 && pixels.readNBytes(row, 0, bytes) == bytes) { "invalid camera PNG scanline" }
                }
            }
            require(pixels.read() == -1) { "camera PNG contains excess pixel data" }
        }
    } catch (error: IOException) {
        throw IllegalArgumentException("invalid camera PNG pixel data", error)
    }
}
