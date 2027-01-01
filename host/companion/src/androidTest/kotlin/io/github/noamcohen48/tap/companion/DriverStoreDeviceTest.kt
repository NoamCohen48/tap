package io.github.noamcohen48.tap.companion

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The shell helper as the phone runs it, started by the test instead of by Wireless debugging. Install a
 * driver signed with another key first to also cover replacing one that Android refuses to update.
 */
@RunWith(AndroidJUnit4::class)
class DriverStoreDeviceTest {
    private val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = DriverStore(context)

    @Test
    fun replacesAndRemovesTheDriver() {
        var helper: ParcelFileDescriptor? = null
        ShellBridge.start(context.applicationInfo.sourceDir) { command ->
            // No shell parses this, so the variable is set by env.
            helper = automation.executeShellCommand("env ${command.replace("'", "")}")
        }.use { shell ->
            store.install(shell)
            assertEquals(DriverState.CURRENT, store.status().state)
            shell.removeDriver()
            assertEquals(DriverState.MISSING, store.status().state)
            store.install(shell, force = true)
            assertEquals(DriverState.CURRENT, store.status().state)
        }
        helper?.close()
    }
}
