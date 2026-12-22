package io.github.noamcohen48.tap.fixture

import android.os.Bundle
import android.widget.TextView
import androidx.activity.ComponentActivity

/**
 * An activity that leaks itself on purpose, for heap analysis tests: it keeps itself in a static
 * list, then finishes after its first frame. Once Android has destroyed it, the list still holds
 * it, which is the leak Shark reports (`LeakingActivity.leaked`).
 */
class LeakingActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        leaked += this
        val status = TextView(this).apply { text = "Leaking" }
        setContentView(status)
        status.post { finish() }
    }

    companion object {
        @JvmStatic
        val leaked = mutableListOf<LeakingActivity>()
    }
}
