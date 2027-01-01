package io.github.noamcohen48.tap.companion

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.text.InputFilter
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import io.github.noamcohen48.tap.companion.model.SavedChatGptAccount
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AssistantActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val runtime get() = application as CompanionApplication
    private var apps = emptyList<InstalledApp>()
    private val selected = mutableSetOf<String>()
    private var allApps = false
    private var visible = false
    private val dictation by lazy { TaskDictation(this, ::finishDictation) }
    private var activeAccount: SavedChatGptAccount? = null
    private var accounts = emptyList<SavedChatGptAccount>()
    private var accountBusy = true
    private var task: Job? = null
    private lateinit var accountButton: Button
    private lateinit var appsButton: Button
    private lateinit var goal: EditText
    private lateinit var micButton: Button
    private lateinit var wakeButton: Button
    private lateinit var wakeStatus: TextView
    private lateinit var runButton: Button
    private lateinit var stopButton: Button
    private lateinit var result: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selected.addAll(savedInstanceState?.getStringArrayList("task_apps").orEmpty())
        allApps = savedInstanceState?.getBoolean("task_all_apps") ?: false
        val content = CompanionLayout(this)
        content.heading(R.string.open_assistant)
        content.status().setText(R.string.assistant_notice)
        accountButton = content.button(R.string.continue_chatgpt, action = ::changeAccount)
        appsButton = content.button(R.string.choose_task_apps, action = ::chooseApps)
        goal = content.field(R.string.assistant_task, R.string.assistant_task_hint).apply {
            filters = arrayOf(InputFilter.LengthFilter(1_200))
            setText(savedInstanceState?.getString("task_goal").orEmpty())
        }
        micButton = content.button(R.string.task_speak, action = ::toggleDictation)
        runButton = content.button(R.string.run_task, primary = true, action = ::runTask)
        stopButton = content.button(R.string.stop_task, action = ::stopTask)
        result = content.status()
        wakeButton = content.button(R.string.wake_enable, action = ::toggleWake)
        wakeStatus = content.status()

        setContentView(ScrollView(this).apply {
            isFillViewport = true
            addView(content.page)
            setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
        })
        refresh()
        scope.launch { runtime.wakeState.collect { refresh() } }
        scope.launch {
            val available = withContext(Dispatchers.IO) { installedApps(this@AssistantActivity) }
            apps = available
            selected.retainAll(available.map { it.packageName }.toSet())
            try {
                readAccounts()
            } catch (_: Exception) {
                result.setText(R.string.task_connection_error)
            } finally {
                accountBusy = false
                refresh()
            }
        }
    }

    override fun onSaveInstanceState(state: Bundle) {
        state.putString("task_goal", goal.text.toString())
        state.putStringArrayList("task_apps", ArrayList(selected))
        state.putBoolean("task_all_apps", allApps)
        super.onSaveInstanceState(state)
    }

    override fun onStart() {
        super.onStart()
        visible = true
    }

    override fun onStop() {
        visible = false
        if (dictation.active) cancelDictation()
        super.onStop()
    }

    @Deprecated("Called by Android to deliver the microphone permission result.")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (!visible || task != null) return
        val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        when (requestCode) {
            MICROPHONE_REQUEST -> if (granted) startDictation() else result.setText(R.string.task_voice_permission)
            WAKE_MICROPHONE_REQUEST -> if (granted) enableWake() else result.setText(R.string.task_voice_permission)
            WAKE_NOTIFICATION_REQUEST -> if (granted) enableWake() else result.setText(R.string.wake_notifications)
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
            !allApps && selected.isEmpty() -> R.string.task_choose_app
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
                    startForegroundService(WakeService.startIntent(this, allApps, selected))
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

    private fun toggleDictation() {
        if (dictation.active) {
            cancelDictation()
        } else if (!dictation.available) {
            result.setText(R.string.task_voice_unavailable)
        } else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MICROPHONE_REQUEST)
        } else {
            startDictation()
        }
    }

    private fun startDictation() {
        goal.windowInsetsController?.hide(WindowInsets.Type.ime())
        result.setText(R.string.task_listening)
        dictation.start()
        refresh()
    }

    private fun cancelDictation() {
        dictation.cancel()
        result.text = ""
        refresh()
    }

    private fun finishDictation(transcript: String?, status: Int?) {
        if (transcript != null) {
            goal.setText(transcript)
            goal.setSelection(goal.length())
        }
        result.text = status?.let(::getString).orEmpty()
        refresh()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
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

    private fun chooseApps() {
        val chosen = selected.toMutableSet()
        AlertDialog.Builder(this).setTitle(R.string.task_apps_title)
            .setMultiChoiceItems(apps.map { "${it.name}\n${it.packageName}" }.toTypedArray(),
                apps.map { it.packageName in chosen }.toBooleanArray()) { dialog, position, checked ->
                val name = apps[position].packageName
                if (!checked) {
                    chosen.remove(name)
                } else if (chosen.size < 8) {
                    chosen.add(name)
                } else {
                    (dialog as AlertDialog).listView.setItemChecked(position, false)
                    result.setText(R.string.task_limit_apps)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.task_use_all_apps) { _, _ ->
                allApps = true
                refresh()
            }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                allApps = false
                selected.clear()
                selected.addAll(chosen)
                refresh()
            }.show()
    }

    private fun runTask() {
        val instruction = goal.text.toString().trim()
        if (instruction.isBlank()) {
            goal.error = getString(R.string.task_enter_goal)
            return
        }
        if (!allApps && selected.isEmpty()) {
            result.setText(R.string.task_choose_app)
            return
        }
        val host = runtime.wirelessHost
        if (!host.supported || !host.paired) {
            result.setText(if (!host.supported) R.string.phone_controls_unsupported else R.string.task_pair_first)
            return
        }
        val useAllApps = allApps
        val chosen = selected.toSet()
        task = scope.launch(start = CoroutineStart.LAZY) {
            result.setText(R.string.task_started)
            try {
                val answer = runAssistantTask(runtime, instruction, chosen, useAllApps) { name ->
                    withContext(Dispatchers.Main.immediate) {
                        result.text = getString(R.string.task_step, name.replace('_', ' '))
                    }
                }
                result.text = answer
            } catch (_: TimeoutCancellationException) {
                result.setText(R.string.task_timeout)
            } catch (cancelled: CancellationException) {
                if (!isDestroyed) result.setText(R.string.task_stopped)
                throw cancelled
            } catch (failure: Exception) {
                showFailure(failure)
            } finally {
                task = null
                refresh()
            }
        }
        refresh()
        task?.start()
    }

    private fun stopTask() {
        stopButton.isEnabled = false
        result.setText(R.string.task_stopping)
        task?.cancel()
    }

    private fun showFailure(failure: Exception) {
        val detail = (failure as? IllegalStateException)?.message ?: getString(R.string.task_connection_error)
        result.text = getString(R.string.task_failed, detail)
    }

    private fun refresh() {
        val running = task != null
        val wake = runtime.wakeState.value
        val listening = dictation.active
        val unavailable = running || listening || wake.active
        accountButton.isEnabled = !unavailable && !accountBusy
        accountButton.text = activeAccount?.label ?: getString(R.string.continue_chatgpt)
        appsButton.isEnabled = !unavailable && apps.isNotEmpty()
        appsButton.text = if (allApps) getString(R.string.task_all_apps) else {
            apps.filter { it.packageName in selected }.joinToString(", ") { it.name }.ifEmpty {
                getString(R.string.choose_task_apps)
            }
        }
        goal.isEnabled = !unavailable
        micButton.isEnabled = !running && !wake.active
        micButton.setText(if (listening) R.string.task_cancel_dictation else R.string.task_speak)
        runButton.isEnabled = activeAccount != null && !unavailable && !accountBusy
        stopButton.visibility = if (running) View.VISIBLE else View.GONE
        stopButton.isEnabled = running
        wakeButton.isEnabled = !running && !listening && !accountBusy
        wakeButton.setText(if (wake.active) R.string.wake_stop else R.string.wake_enable)
        wakeStatus.visibility = if (wake.label == 0) View.GONE else View.VISIBLE
        if (wake.label != 0) wakeStatus.setText(wake.label)
    }

    private companion object {
        const val MICROPHONE_REQUEST = 1
        const val WAKE_MICROPHONE_REQUEST = 2
        const val WAKE_NOTIFICATION_REQUEST = 3
    }
}
