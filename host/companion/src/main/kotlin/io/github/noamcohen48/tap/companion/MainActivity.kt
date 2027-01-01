package io.github.noamcohen48.tap.companion

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URI

class MainActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val preferences by lazy { getSharedPreferences("drive", MODE_PRIVATE) }
    private lateinit var home: EditText
    private lateinit var stop: EditText
    private lateinit var status: TextView
    private lateinit var control: Button
    private lateinit var pairAgain: Button
    private lateinit var debugSettings: Button
    private lateinit var debugPort: Button
    private var running = false
    private var outcome: String? = null
    private val wireless by lazy { (application as CompanionApplication).wirelessHost }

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
        content.button(R.string.open_assistant, primary = true) {
            startActivity(Intent(this, AssistantActivity::class.java))
        }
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
        pairAgain = content.button(R.string.pair_again) { startPairing() }
        debugSettings = content.button(R.string.android_debug_settings) { openDebugSettings() }
        debugPort = content.button(R.string.set_debugging_port) { editDebuggingPort() }

        setContentView(scroll)
        scope.launch { PairingReply.status.collect { refreshControls() } }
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
        val paired = wireless.paired
        control.isEnabled = !running && wireless.supported
        debugSettings.visibility = if (wireless.supported) View.VISIBLE else View.GONE
        debugPort.visibility = if (wireless.supported) View.VISIBLE else View.GONE
        pairAgain.visibility = if (paired && !running) View.VISIBLE else View.GONE
        control.setText(if (paired) R.string.run_check else R.string.pair_phone)
        status.text = when {
            !wireless.supported -> getString(R.string.phone_controls_unsupported)
            running -> getString(R.string.running)
            outcome != null -> outcome
            !paired -> PairingReply.status.value ?: getString(R.string.needs_pairing)
            else -> getString(R.string.ready)
        }
    }

    private fun usePhoneControls() {
        if (!wireless.paired) {
            startPairing()
            return
        }
        if (running) return
        running = true
        refreshControls()
        scope.launch {
            try {
                withContext(Dispatchers.IO) { runSettingsCheck(wireless) }
                outcome = getString(R.string.passed)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                outcome = getString(R.string.failed, failure.message ?: getString(R.string.check_retry))
            } finally {
                running = false
                if (!isDestroyed) refreshControls()
            }
        }
    }

    private fun startPairing() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), PAIRING_NOTIFICATION)
            return
        }
        if (!getSystemService(NotificationManager::class.java).areNotificationsEnabled()) {
            Toast.makeText(this, R.string.enable_pairing_notifications, Toast.LENGTH_LONG).show()
            return
        }
        outcome = null
        PairingReply.show(this, getString(R.string.pairing_instructions), allowReply = true)
        openDebugSettings()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, permissions, grants)
        if (code != PAIRING_NOTIFICATION) return
        if (grants.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            startPairing()
        } else {
            Toast.makeText(this, R.string.enable_pairing_notifications, Toast.LENGTH_LONG).show()
        }
    }

    private fun openDebugSettings() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun editDebuggingPort() {
        val field = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            val saved = wireless.manualPort
            if (saved != 0) setText(saved.toString())
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.set_debugging_port)
            .setMessage(R.string.debugging_port_help)
            .setView(field)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val value = field.text.toString().trim()
            val port = if (value.isEmpty()) 0 else value.toIntOrNull()
            if (port == null || (value.isNotEmpty() && port !in 1..65535)) {
                field.error = getString(R.string.invalid_debugging_port)
            } else {
                wireless.manualPort = port
                outcome = null
                refreshControls()
                dialog.dismiss()
            }
        }
    }

    private companion object {
        const val PAIRING_NOTIFICATION = 1
    }
}
