package io.github.noamcohen48.tap.companion

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import io.github.noamcohen48.tap.host.DRIVER_PACKAGE
import io.github.noamcohen48.tap.host.DRIVER_TEST_PACKAGE
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.net.URI

class MainActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val preferences by lazy { getSharedPreferences("drive", MODE_PRIVATE) }
    private lateinit var home: EditText
    private lateinit var stop: EditText
    private lateinit var status: TextView
    private lateinit var control: Button
    private var running = false
    private var outcome: String? = null
    private var permissionDenied = false

    private val onBinderChanged = { refreshControls() }
    private val onBinderReceived = Shizuku.OnBinderReceivedListener(onBinderChanged)
    private val onBinderDead = Shizuku.OnBinderDeadListener(onBinderChanged)
    private val onPermission = Shizuku.OnRequestPermissionResultListener { code, result ->
        if (code == PERMISSION_REQUEST) {
            permissionDenied = result != PackageManager.PERMISSION_GRANTED
            refreshControls()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val content = CompanionLayout(this)
        val page = content.page
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(page)
            setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
        }

        content.caption(R.string.app_name)
        content.heading(R.string.drive_title, 10)
        home = content.field(R.string.home_label, R.string.home_hint).apply {
            setText(savedInstanceState?.getString("home") ?: preferences.getString("home", ""))
        }
        content.button(R.string.open_waze, primary = true, action = ::openHome)
        stop = content.field(R.string.shop_label, R.string.shop_hint).apply {
            setText(savedInstanceState?.getString("stop").orEmpty())
        }
        content.button(R.string.search_web) { searchForStop() }

        content.divider()
        content.heading(R.string.tools_title)
        status = content.status()
        control = content.button(R.string.run_check) { usePhoneControls() }

        setContentView(scroll)
        Shizuku.addBinderReceivedListenerSticky(onBinderReceived)
        Shizuku.addBinderDeadListener(onBinderDead)
        Shizuku.addRequestPermissionResultListener(onPermission)
        refreshControls()
    }

    override fun onResume() {
        super.onResume()
        refreshControls()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("home", home.text.toString())
        outState.putString("stop", stop.text.toString())
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        Shizuku.removeBinderReceivedListener(onBinderReceived)
        Shizuku.removeBinderDeadListener(onBinderDead)
        Shizuku.removeRequestPermissionResultListener(onPermission)
        scope.cancel()
        super.onDestroy()
    }

    private fun openHome() {
        val address = home.text.toString().trim()
        if (address.isEmpty()) {
            home.error = getString(R.string.enter_home)
            return
        }
        scope.launch {
            val stored = withContext(Dispatchers.IO) {
                preferences.edit().putString("home", address).commit()
            }
            if (!stored) Toast.makeText(this@MainActivity, R.string.home_save_failed, Toast.LENGTH_LONG).show()
            val link = DriveLinks.waze(address)
            if (!openLink(link, "com.waze")) openLinkOrNotify(link)
        }
    }

    private fun searchForStop() {
        val place = stop.text.toString().trim()
        if (place.isEmpty()) {
            stop.error = getString(R.string.enter_shop)
            return
        }
        openLinkOrNotify(DriveLinks.search(place))
    }

    private fun openLinkOrNotify(uri: URI) {
        if (!openLink(uri)) Toast.makeText(this, R.string.no_browser, Toast.LENGTH_LONG).show()
    }

    private fun openLink(uri: URI, packageName: String? = null): Boolean =
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri.toASCIIString())).setPackage(packageName))
            true
        } catch (_: ActivityNotFoundException) {
            false
        }

    private fun refreshControls() {
        val connected = Shizuku.pingBinder()
        val authorized = connected && shizukuAllowed()
        val hasDriver = packageInstalled(DRIVER_PACKAGE) && packageInstalled(DRIVER_TEST_PACKAGE)
        control.isEnabled = !running && (!authorized || hasDriver)
        control.setText(when {
            !connected || (!authorized && permissionDenied) -> R.string.open_shizuku
            !authorized -> R.string.allow_shizuku
            else -> R.string.run_check
        })
        status.text = when {
            running -> getString(R.string.running)
            !connected -> getString(R.string.not_running)
            !authorized -> if (permissionDenied) getString(R.string.permission_denied) else getString(R.string.needs_permission)
            !hasDriver -> getString(R.string.missing_driver)
            else -> outcome ?: getString(R.string.ready)
        }
    }

    private fun usePhoneControls() {
        if (!Shizuku.pingBinder()) {
            openShizuku()
            return
        }
        if (!shizukuAllowed()) {
            runCatching {
                if (permissionDenied || Shizuku.shouldShowRequestPermissionRationale()) {
                    permissionDenied = true
                    openShizuku()
                } else {
                    Shizuku.requestPermission(PERMISSION_REQUEST)
                }
            }.onFailure { outcome = getString(R.string.failed, it.message.orEmpty()) }
            refreshControls()
            return
        }
        if (running) return
        running = true
        refreshControls()
        scope.launch {
            try {
                val error = runShizukuCheck(applicationContext)
                outcome = if (error == null) getString(R.string.passed) else getString(R.string.failed, error)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                outcome = getString(R.string.failed, error.message.orEmpty())
            } finally {
                running = false
                if (!isDestroyed) refreshControls()
            }
        }
    }

    private fun openShizuku() {
        val intent = packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
        if (intent == null) Toast.makeText(this, R.string.missing_shizuku, Toast.LENGTH_LONG).show()
        else startActivity(intent)
    }

    private fun shizukuAllowed(): Boolean =
        runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)

    @Suppress("DEPRECATION")
    private fun packageInstalled(packageName: String): Boolean =
        try {
            packageManager.getPackageInfo(packageName, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }

    private companion object {
        const val PERMISSION_REQUEST = 1
    }
}
