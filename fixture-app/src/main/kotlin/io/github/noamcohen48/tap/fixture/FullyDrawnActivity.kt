package io.github.noamcohen48.tap.fixture

import android.os.Bundle
import android.widget.TextView
import androidx.activity.ComponentActivity

/**
 * An activity that "loads" after its first frame: it shows "Loading", then [LOAD_MS] after
 * `onCreate` shows "Loaded" and calls `reportFullyDrawn()`, so Android logs a `Fully drawn` time
 * after `Displayed`.
 */
class FullyDrawnActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val status = TextView(this).apply { text = "Loading" }
        setContentView(status)
        status.postDelayed({
            status.text = "Loaded"
            reportFullyDrawn()
        }, LOAD_MS)
    }

    private companion object {
        const val LOAD_MS = 400L
    }
}
