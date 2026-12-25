package io.github.noamcohen48.tap.host.validation

import io.github.noamcohen48.tap.api.v1.DisplayRotation
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.api.v1.ImageFormat
import io.github.noamcohen48.tap.host.RemoteCommandException
import io.github.noamcohen48.tap.protocol.Commands
import io.github.noamcohen48.tap.protocol.Selectors
import javax.imageio.ImageIO

/** `SCREENSHOT` streams a verified PNG blob whose metadata matches the received bytes. */
@DeviceTest
class ScreenshotTest {
    @OnEachDevice
    fun `screenshot is a PNG matching its artifact metadata`(serial: String) =
        deviceTest(serial) { device ->
            device.withSession { session ->
                device.openFixtureMain(session.client)
                val screenshot = session.client.screenshot()
                val pngSignature = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())
                check(screenshot.image.copyOf(4).contentEquals(pngSignature)) { "Screenshot is not a PNG" }
                check(screenshot.info.byteCount == screenshot.image.size.toLong() && screenshot.info.width > 0) {
                    "Screenshot metadata does not match its bytes: ${screenshot.info}"
                }
                report("screenshot", serial, "bytes" to screenshot.image.size, "size" to "${screenshot.info.width}x${screenshot.info.height}")
            }
        }

    @OnEachDevice
    fun `a JPEG screenshot shows the same screen`(serial: String) =
        deviceTest(serial) { device ->
            device.withSession { session ->
                device.openFixtureMain(session.client)
                val jpeg = session.client.screenshot(format = ImageFormat.IMAGE_FORMAT_JPEG)
                check(jpeg.format == ImageFormat.IMAGE_FORMAT_JPEG && jpeg.info.mediaType == "image/jpeg")
                val image = ImageIO.read(jpeg.image.inputStream())
                check(image.width == jpeg.info.width && image.height == jpeg.info.height)
            }
        }

    @OnEachDevice
    fun `crop matches the paired image pixels after rotation`(serial: String) =
        deviceTest(serial) { device ->
            device.withSession { session ->
                val client = session.client
                device.openFixtureMain(client)
                client.execute(Commands.setDisplayRotation(DisplayRotation.DISPLAY_ROTATION_RIGHT))
                client.execute(Commands.waitScreenStable(FIXTURE_PACKAGE))

                val selector = Selectors.text("Tap View")
                val cropped = client.screenshot(element = selector)
                val paired = client.screenshot(includeSnapshot = true)
                val frame = cropped.info.geometry
                val region = frame.region
                val full = ImageIO.read(paired.image.inputStream())
                val crop = ImageIO.read(cropped.image.inputStream())
                check(frame.rotation == 3 && frame.rotation == paired.info.geometry.rotation)
                check(frame.displayWidth == full.width && frame.displayHeight == full.height)
                check(crop.width == region.right - region.left && crop.height == region.bottom - region.top)
                val expected = full.getRGB(region.left, region.top, crop.width, crop.height, null, 0, crop.width)
                check(crop.getRGB(0, 0, crop.width, crop.height, null, 0, crop.width).contentEquals(expected))
                check("resource-id=\"$FIXTURE_PACKAGE:id/view_button\"" in paired.info.hierarchyXml)

                for ((target, code) in listOf(
                    Selectors.text("Missing screenshot target") to ErrorCode.ERR_NOT_FOUND,
                    Selectors.text("Ambiguous tap") to ErrorCode.ERR_AMBIGUOUS,
                )) {
                    val error = runCatching { client.screenshot(element = target) }.exceptionOrNull()
                    check(error is RemoteCommandException && error.code == code) { "Expected $code, got $error" }
                }
            }
        }
}
