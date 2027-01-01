package io.github.noamcohen48.tap.companion

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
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

class MainActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val runtime get() = application as CompanionApplication
    private val access by lazy { AppAccessSettings(this) }
    private val dictation by lazy { TaskDictation(this, ::finishDictation) }
    private var visible = false
    private var authorized: Boolean? = null
    private var accountLoad: Job? = null
    private var task: Job? = null
    private lateinit var goal: EditText
    private lateinit var mic: ImageButton
    private lateinit var send: ImageButton
    private lateinit var setup: Button
    private lateinit var gate: TextView
    private lateinit var result: TextView
    private lateinit var hero: LinearLayout

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val ui = CompanionLayout(this)
        ui.toolbar(R.string.app_name, settings = ::openSettings)

        val content = ui.column()
        hero = ui.column().apply {
            setPadding(0, ui.dp(42), 0, ui.dp(20))
            gravity = Gravity.CENTER_VERTICAL
        }
        ui.append(hero, parent = content)
        ui.heading(R.string.assistant_task, display = true, parent = hero)
        ui.body(R.string.assistant_intro, 14, parent = hero)
        gate = ui.body(R.string.setup_needed, 18, parent = hero)
        setup = ui.append(ui.makeButton(R.string.open_settings, action = ::openSettings), 10, hero)

        result = ui.status(20, content).apply {
            text = state?.getString("task_result").orEmpty()
            textSize = 17f
            setTextColor(ui.ink)
            setTextIsSelectable(true)
            setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14))
            background = ui.shape(ui.surface, 18, ui.outline)
        }
        ui.page.addView(ui.scroll(content), LinearLayout.LayoutParams(-1, 0, 1f))
        addComposer(ui, state)
        ui.mount(ui.page)
        ui.page.requestFocus()
        refresh()
        scope.launch { runtime.wakeState.collect { refresh() } }
    }

    private fun addComposer(ui: CompanionLayout, state: Bundle?) {
        val composer = ui.column().apply {
            background = ui.shape(ui.surface, 22, ui.outline)
            setPadding(ui.dp(12), ui.dp(10), ui.dp(10), ui.dp(10))
        }
        goal = EditText(this).apply {
            hint = getString(R.string.assistant_task_hint)
            setTextColor(ui.ink)
            setHintTextColor(ui.muted)
            textSize = 17f
            background = null
            setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(6))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 2
            maxLines = 5
            filters = arrayOf(InputFilter.LengthFilter(1_200))
            setText(state?.getString("task_goal").orEmpty())
        }
        ui.append(goal, parent = composer)
        val controls = ui.row().apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        mic = ui.iconButton(R.drawable.ic_mic, R.string.task_speak, ::toggleDictation)
        send = ui.iconButton(R.drawable.ic_send, R.string.run_task, ::runOrStop).apply {
            backgroundTintList = android.content.res.ColorStateList.valueOf(ui.primary)
            imageTintList = android.content.res.ColorStateList.valueOf(ui.onPrimary)
        }
        controls.addView(mic, LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)))
        controls.addView(send, LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)).apply { marginStart = ui.dp(8) })
        ui.append(controls, 6, composer)
        ui.append(composer, 12)
    }

    override fun onResume() {
        super.onResume()
        visible = true
        accountLoad?.cancel()
        accountLoad = scope.launch {
            authorized = try {
                runtime.chatGpt.activeAccount() != null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            refresh()
        }
        refresh()
    }

    override fun onSaveInstanceState(state: Bundle) {
        state.putString("task_goal", goal.text.toString())
        state.putString("task_result", result.text.toString())
        super.onSaveInstanceState(state)
    }

    override fun onStop() {
        visible = false
        if (dictation.active) cancelDictation()
        super.onStop()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    @Deprecated("Called by Android to deliver the microphone permission result.")
    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, permissions, grants)
        if (code != MICROPHONE_REQUEST || task != null || !visible) return
        if (grants.firstOrNull() == PackageManager.PERMISSION_GRANTED) startDictation()
        else showResult(getString(R.string.task_voice_permission))
    }

    private fun openSettings() {
        if (task == null) startActivity(Intent(this, TapSettingsActivity::class.java))
    }

    private fun toggleDictation() {
        if (dictation.active) {
            cancelDictation()
        } else if (!dictation.available) {
            showResult(getString(R.string.task_voice_unavailable))
        } else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MICROPHONE_REQUEST)
        } else {
            startDictation()
        }
    }

    private fun startDictation() {
        goal.windowInsetsController?.hide(WindowInsets.Type.ime())
        showResult(getString(R.string.task_listening))
        dictation.start()
        refresh()
    }

    private fun cancelDictation() {
        dictation.cancel()
        showResult("")
    }

    private fun finishDictation(transcript: String?, status: Int?) {
        if (transcript != null) {
            goal.setText(transcript)
            goal.setSelection(goal.length())
        }
        showResult(status?.let(::getString).orEmpty())
    }

    private fun nextSetupStep(): Int? = when {
        !runtime.wirelessHost.supported -> R.string.phone_controls_unsupported
        !runtime.wirelessHost.paired -> R.string.setup_needed
        authorized == false -> R.string.account_needed
        !access.read().granted -> R.string.apps_needed
        else -> null
    }

    private fun runOrStop() {
        task?.let {
            if (it.isActive) {
                showResult(getString(R.string.task_stopping))
                it.cancel()
                refresh()
            }
            return
        }
        if (nextSetupStep() != null) {
            openSettings()
            return
        }
        if (authorized != true) return
        val instruction = goal.text.toString().trim()
        if (instruction.isBlank()) {
            goal.error = getString(R.string.task_enter_goal)
            goal.requestFocus()
            return
        }
        val granted = access.read()
        goal.windowInsetsController?.hide(WindowInsets.Type.ime())
        task = scope.launch(start = CoroutineStart.LAZY) {
            showResult(getString(R.string.task_started))
            try {
                val answer = runAssistantTask(runtime, instruction, granted.packages, granted.allApps) { name ->
                    withContext(Dispatchers.Main.immediate) {
                        showResult(getString(R.string.task_step, name.replace('_', ' ')))
                    }
                }
                showResult(answer)
            } catch (_: TimeoutCancellationException) {
                showResult(getString(R.string.task_timeout))
            } catch (cancelled: CancellationException) {
                if (!isDestroyed) showResult(getString(R.string.task_stopped))
                throw cancelled
            } catch (failure: Exception) {
                val detail = (failure as? IllegalStateException)?.message ?: getString(R.string.task_connection_error)
                showResult(getString(R.string.task_failed, detail))
            } finally {
                task = null
                refresh()
            }
        }
        task?.start()
        refresh()
    }

    private fun showResult(message: String) {
        result.text = message
        refresh()
    }

    private fun refresh() {
        val running = task != null
        val wake = runtime.wakeState.value
        val listening = dictation.active
        val blocker = nextSetupStep()
        val ready = !running && !wake.active
        val hasResult = result.text.isNotEmpty()

        hero.visibility = if (hasResult) View.GONE else View.VISIBLE
        result.visibility = if (hasResult) View.VISIBLE else View.GONE
        val notice = if (wake.active) wake.label else blocker
        gate.visibility = if (notice == null) View.GONE else View.VISIBLE
        notice?.let(gate::setText)
        setup.visibility = if (blocker != null || wake.active) View.VISIBLE else View.GONE
        goal.isEnabled = ready && !listening
        mic.isEnabled = ready
        mic.setImageResource(if (listening) R.drawable.ic_stop else R.drawable.ic_mic)
        mic.contentDescription = getString(if (listening) R.string.task_cancel_dictation else R.string.task_speak)
        send.isEnabled = !listening && !wake.active && (!running || task?.isActive == true)
        send.setImageResource(if (running) R.drawable.ic_stop else R.drawable.ic_send)
        send.contentDescription = getString(if (running) R.string.stop_task else R.string.run_task)
    }

    private companion object {
        const val MICROPHONE_REQUEST = 1
    }
}
