package io.github.noamcohen48.tap.fixture

import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.os.Bundle
import android.widget.TextView
import androidx.activity.ComponentActivity

/**
 * Creates a second display that lives as long as the process, and shows its id. It is public, so
 * a test can start an activity on it (`am start --display`) and accessibility lists its windows;
 * the system's simulated display (`overlay_display_devices`) is hidden from accessibility.
 */
class SecondDisplayActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val display = second ?: create().also { second = it }
        setContentView(
            TextView(this).apply {
                id = R.id.second_display_id
                text = "${display.display.displayId}"
                textSize = 20f
                setPadding(24, 24, 24, 24)
            },
        )
    }

    private fun create(): VirtualDisplay {
        val reader = ImageReader.newInstance(WIDTH, HEIGHT, PixelFormat.RGBA_8888, 2)
        // Frames nobody takes would stall the display.
        reader.setOnImageAvailableListener({ it.acquireLatestImage()?.let(Image::close) }, null)
        return getSystemService(DisplayManager::class.java).createVirtualDisplay(
            "tap-second-display",
            WIDTH,
            HEIGHT,
            DENSITY_DPI,
            reader.surface,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
        )
    }

    private companion object {
        const val WIDTH = 1080
        const val HEIGHT = 1920
        const val DENSITY_DPI = 320
        var second: VirtualDisplay? = null
    }
}
