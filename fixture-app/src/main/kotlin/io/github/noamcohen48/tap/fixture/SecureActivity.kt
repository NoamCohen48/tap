package io.github.noamcohen48.tap.fixture

import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import android.widget.TextView
import androidx.activity.ComponentActivity

/** A window that forbids screen capture, on a light background: a black picture of it is Android's, not the app's. */
class SecureActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(
            TextView(this).apply {
                text = "Account 12"
                setBackgroundColor(Color.WHITE)
            },
        )
    }
}
