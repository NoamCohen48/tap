package io.github.noamcohen48.tap.companion

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.widget.EditText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PhoneSetupActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val wireless get() = (application as CompanionApplication).wirelessHost
    private var pairing = false
    private var checking = false
    private var status: String? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        pairing = state?.getBoolean("pairing") ?: !wireless.paired
        status = state?.getString("status")
        scope.launch {
            PairingReply.status.collect {
                if (wireless.paired && it == getString(R.string.paired)) pairing = false
                render()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    override fun onSaveInstanceState(state: Bundle) {
        state.putBoolean("pairing", pairing)
        state.putString("status", status)
        super.onSaveInstanceState(state)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun render() {
        if (isFinishing || isDestroyed) return
        val ui = CompanionLayout(this)
        ui.toolbar(R.string.settings_connection, back = ::finish)
        when {
            !wireless.supported -> {
                ui.heading(R.string.pair_phone, 40, display = true)
                ui.body(R.string.phone_controls_unsupported, 14)
            }
            pairing -> showPairing(ui)
            else -> showConnected(ui)
        }
        ui.mount()
    }

    private fun showPairing(ui: CompanionLayout) {
        ui.heading(R.string.setup_title, 38, display = true)
        ui.body(R.string.setup_intro, 12)

        val steps = ui.column().apply {
            setPadding(ui.dp(18), ui.dp(3), ui.dp(18), ui.dp(18))
            background = ui.shape(ui.tint, 22)
        }
        ui.append(steps, 22)
        ui.heading(R.string.setup_step_one, 15, parent = steps)
        ui.body(R.string.setup_step_one_help, 4, parent = steps)
        ui.heading(R.string.setup_step_two, 16, parent = steps)
        ui.body(R.string.setup_step_two_help, 4, parent = steps)
        ui.heading(R.string.setup_step_three, 16, parent = steps)
        ui.body(R.string.setup_step_three_help, 4, parent = steps)

        ui.button(R.string.android_debug_settings, filled = true, action = ::startPairing)
        (status ?: PairingReply.status.value)?.let { ui.status().text = it }
    }

    private fun showConnected(ui: CompanionLayout) {
        ui.heading(R.string.setup_connected, 38, display = true)
        ui.body(R.string.setup_connected_help, 12)
        ui.button(R.string.setup_done, filled = true, action = ::finish)
        ui.divider()
        ui.heading(R.string.connection_help, 24)
        ui.button(R.string.run_check, action = ::checkConnection).isEnabled = !checking
        ui.button(R.string.set_debugging_port, action = ::editDebuggingPort).isEnabled = !checking
        ui.button(R.string.pair_again) {
            pairing = true
            status = null
            render()
        }.isEnabled = !checking
        status?.let { ui.status().text = it }
    }

    private fun startPairing() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), PAIRING_NOTIFICATION)
            return
        }
        if (!getSystemService(NotificationManager::class.java).areNotificationsEnabled()) {
            showNotificationHelp()
            return
        }
        status = null
        PairingReply.prepare(this)
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    @Deprecated("Called by Android to deliver the permission result.")
    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, permissions, grants)
        if (code != PAIRING_NOTIFICATION) return
        if (grants.firstOrNull() == PackageManager.PERMISSION_GRANTED) startPairing()
        else showNotificationHelp()
    }

    private fun showNotificationHelp() {
        status = getString(R.string.enable_pairing_notifications)
        render()
    }

    private fun checkConnection() {
        checking = true
        status = getString(R.string.running)
        render()
        scope.launch {
            try {
                withContext(Dispatchers.IO) { runSettingsCheck(wireless) }
                status = getString(R.string.passed)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                status = getString(R.string.failed, failure.message ?: getString(R.string.check_retry))
            } finally {
                checking = false
                render()
            }
        }
    }

    private fun editDebuggingPort() {
        val field = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            if (wireless.manualPort != 0) setText(wireless.manualPort.toString())
        }
        val dialog = AlertDialog.Builder(this).setTitle(R.string.set_debugging_port)
            .setMessage(R.string.debugging_port_help).setView(field)
            .setNegativeButton(android.R.string.cancel, null).setPositiveButton(R.string.save_settings, null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val value = field.text.toString().trim()
            val port = if (value.isEmpty()) 0 else value.toIntOrNull()
            if (port == null || (value.isNotEmpty() && port !in 1..65535)) {
                field.error = getString(R.string.invalid_debugging_port)
            } else {
                wireless.manualPort = port
                status = null
                dialog.dismiss()
                render()
            }
        }
    }

    private companion object {
        const val PAIRING_NOTIFICATION = 1
    }
}
