package io.github.noamcohen48.tap.companion

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.text.InputFilter
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import io.github.noamcohen48.tap.companion.model.SavedChatGptAccount
import io.github.noamcohen48.tap.companion.model.TaskAgent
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
import kotlinx.coroutines.withTimeout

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
        if (requestCode != MICROPHONE_REQUEST || !visible || task != null) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) startDictation()
        else result.setText(R.string.task_voice_permission)
    }

    private fun toggleDictation() {
        if (dictation.active) {
            cancelDictation()
        } else if (!dictation.available) {
            result.setText(R.string.task_voice_unavailable)
        } else if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), MICROPHONE_REQUEST)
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
                val answer = withTimeout(180_000) {
                    withContext(Dispatchers.IO) {
                        val allowed = installedApps(this@AssistantActivity).filter { useAllApps || it.packageName in chosen }
                        if (allowed.isEmpty()) error(getString(R.string.task_choose_app))
                        host.withDriver { bridge, driver ->
                            TaskAgent(runtime.chatGpt).run(instruction, onTool = { name ->
                                withContext(Dispatchers.Main.immediate) {
                                    result.text = getString(R.string.task_step, name.replace('_', ' '))
                                }
                            }, execute = AgentPhoneTools(allowed, bridge::openApp, driver)::execute)
                        }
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
        val listening = dictation.active
        accountButton.isEnabled = !running && !accountBusy && !listening
        accountButton.text = activeAccount?.label ?: getString(R.string.continue_chatgpt)
        appsButton.isEnabled = !running && !listening && apps.isNotEmpty()
        appsButton.text = if (allApps) getString(R.string.task_all_apps) else {
            apps.filter { it.packageName in selected }.joinToString(", ") { it.name }.ifEmpty {
                getString(R.string.choose_task_apps)
            }
        }
        goal.isEnabled = !running && !listening
        micButton.isEnabled = !running
        micButton.setText(if (listening) R.string.task_cancel_dictation else R.string.task_speak)
        runButton.isEnabled = activeAccount != null && !running && !listening && !accountBusy
        stopButton.visibility = if (running) View.VISIBLE else View.GONE
        stopButton.isEnabled = running
    }

    private companion object {
        const val MICROPHONE_REQUEST = 1
    }
}
