package io.github.noamcohen48.tap.companion

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import io.github.noamcohen48.tap.companion.model.SavedChatGptAccount
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class TapSettingsActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val runtime get() = application as CompanionApplication
    private val access by lazy { AppAccessSettings(this) }
    private var apps = emptyList<InstalledApp>()
    private var activeAccount: SavedChatGptAccount? = null
    private var accounts = emptyList<SavedChatGptAccount>()
    private var accountBusy = true
    private lateinit var connection: Button
    private lateinit var accountButton: Button
    private lateinit var appsButton: Button
    private lateinit var wakeButton: Button
    private lateinit var wakeStatus: TextView
    private lateinit var result: TextView

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val ui = CompanionLayout(this)
        ui.toolbar(R.string.settings_title, back = ::finish)
        ui.heading(R.string.settings_connection, 28)
        connection = ui.button(R.string.pair_phone) { startActivity(Intent(this, PhoneSetupActivity::class.java)) }
        accountButton = ui.button(R.string.continue_chatgpt, action = ::changeAccount)
        ui.divider()
        ui.heading(R.string.settings_access, 22)
        ui.body(R.string.settings_access_help, 6)
        appsButton = ui.button(R.string.choose_task_apps, action = ::chooseApps)
        ui.divider()
        ui.heading(R.string.wake_title, 22)
        ui.body(R.string.settings_voice_help, 6)
        wakeButton = ui.button(R.string.wake_enable, action = ::toggleWake)
        wakeStatus = ui.status()
        result = ui.status()
        ui.mount()
        refresh()
        scope.launch { runtime.wakeState.collect { refresh() } }
        scope.launch {
            try {
                apps = withContext(Dispatchers.IO) { installedApps(this@TapSettingsActivity) }
                readAccounts()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                showFailure(failure)
            } finally {
                accountBusy = false
                refresh()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    @Deprecated("Called by Android to deliver the permission result.")
    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, permissions, grants)
        val granted = grants.firstOrNull() == PackageManager.PERMISSION_GRANTED
        when (code) {
            WAKE_MICROPHONE_REQUEST -> if (granted) enableWake() else result.setText(R.string.task_voice_permission)
            WAKE_NOTIFICATION_REQUEST -> if (granted) enableWake() else result.setText(R.string.wake_notifications)
        }
    }

    private suspend fun readAccounts() {
        activeAccount = runtime.chatGpt.activeAccount()
        accounts = runtime.chatGpt.savedAccounts()
    }

    private fun changeAccount() {
        if (accounts.isEmpty()) {
            connectAccount(null)
            return
        }
        val options = accounts.map { it.label } + listOf(getString(R.string.add_chatgpt_account)) +
            listOfNotNull(if (activeAccount != null) getString(R.string.disconnect_chatgpt) else null)
        AlertDialog.Builder(this).setTitle(R.string.chatgpt_accounts)
            .setItems(options.toTypedArray()) { _, index ->
                when {
                    index < accounts.size -> connectAccount(accounts[index].client)
                    index == accounts.size -> connectAccount(null)
                    else -> accountAction {
                        val revoked = runtime.chatGpt.signOut()
                        readAccounts()
                        result.setText(if (revoked) R.string.chatgpt_signed_out else R.string.chatgpt_revocation_unconfirmed)
                    }
                }
            }.show()
    }

    private fun connectAccount(client: String?) = accountAction {
        result.setText(R.string.chatgpt_connecting)
        runtime.chatGpt.signIn(client) { url -> startActivity(Intent(Intent.ACTION_VIEW, url)) }
        readAccounts()
        result.setText(R.string.chatgpt_connected)
    }

    private fun accountAction(action: suspend () -> Unit) {
        accountBusy = true
        refresh()
        scope.launch {
            try {
                action()
            } catch (_: TimeoutCancellationException) {
                result.setText(R.string.task_connection_error)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                showFailure(failure)
            } finally {
                accountBusy = false
                refresh()
            }
        }
    }

    private fun toggleWake() {
        if (runtime.wakeState.value.active) {
            stopService(Intent(this, WakeService::class.java))
            return
        }
        if (!wakePrerequisites()) return
        AlertDialog.Builder(this).setTitle(R.string.wake_enable).setMessage(R.string.wake_intro)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.wake_enable) { _, _ -> enableWake() }
            .show()
    }

    private fun wakePrerequisites(): Boolean {
        val error = when {
            activeAccount == null -> R.string.wake_account
            !access.read().granted -> R.string.task_choose_app
            !runtime.wirelessHost.supported -> R.string.phone_controls_unsupported
            !runtime.wirelessHost.paired -> R.string.task_pair_first
            else -> return true
        }
        result.setText(error)
        return false
    }

    private fun enableWake() {
        if (!wakePrerequisites()) return
        when {
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), WAKE_MICROPHONE_REQUEST)
            Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED ->
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), WAKE_NOTIFICATION_REQUEST)
            !getSystemService(NotificationManager::class.java).areNotificationsEnabled() ->
                result.setText(R.string.wake_notifications)
            else -> {
                try {
                    val granted = access.read()
                    startForegroundService(WakeService.startIntent(this, granted.allApps, granted.packages))
                    runtime.wakeState.value = WakeState.PREPARING
                    result.text = ""
                } catch (_: SecurityException) {
                    result.setText(R.string.wake_failed)
                } catch (_: IllegalStateException) {
                    result.setText(R.string.wake_failed)
                }
            }
        }
    }

    private fun chooseApps() {
        val chosen = access.read().packages.toMutableSet()
        AlertDialog.Builder(this).setTitle(R.string.task_apps_title)
            .setMultiChoiceItems(
                apps.map { "${it.name}\n${it.packageName}" }.toTypedArray(),
                apps.map { it.packageName in chosen }.toBooleanArray(),
            ) { _, position, checked ->
                val name = apps[position].packageName
                if (checked) chosen.add(name) else chosen.remove(name)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.task_use_all_apps) { _, _ ->
                access.save(AppAccess(true, chosen))
                refresh()
            }
            .setPositiveButton(R.string.save_settings) { _, _ ->
                access.save(AppAccess(false, chosen))
                refresh()
            }.show()
    }

    private fun showFailure(failure: Exception) {
        val detail = (failure as? IllegalStateException)?.message ?: getString(R.string.task_connection_error)
        result.text = getString(R.string.task_failed, detail)
    }

    private fun refresh() {
        val wake = runtime.wakeState.value
        val granted = access.read()
        connection.setText(if (runtime.wirelessHost.paired) R.string.phone_connected else R.string.pair_phone)
        connection.isEnabled = !wake.active
        accountButton.isEnabled = !wake.active && !accountBusy
        accountButton.text = activeAccount?.let { getString(R.string.connected_chatgpt_account, it.label) }
            ?: getString(R.string.continue_chatgpt)
        appsButton.isEnabled = !wake.active && apps.isNotEmpty()
        val selectedCount = apps.count { it.packageName in granted.packages }
        appsButton.text = when {
            granted.allApps -> getString(R.string.task_all_apps)
            selectedCount > 0 -> resources.getQuantityString(R.plurals.apps_selected, selectedCount, selectedCount)
            else -> getString(R.string.choose_task_apps)
        }
        wakeButton.isEnabled = !accountBusy
        wakeButton.setText(if (wake.active) R.string.wake_stop else R.string.wake_enable)
        wakeStatus.visibility = if (wake.label == 0) View.GONE else View.VISIBLE
        if (wake.label != 0) wakeStatus.setText(wake.label)
    }

    private companion object {
        const val WAKE_MICROPHONE_REQUEST = 2
        const val WAKE_NOTIFICATION_REQUEST = 3
    }
}
