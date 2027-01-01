package io.github.noamcohen48.tap.companion

import io.github.noamcohen48.tap.companion.model.TaskAgent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** The same bounded model and Tap session for typed, dictated, and wake-phrase requests. */
internal suspend fun runAssistantTask(
    runtime: CompanionApplication,
    instruction: String,
    chosen: Set<String>,
    allApps: Boolean,
    onTool: suspend (String) -> Unit = {},
): String = withTimeout(180_000) {
    withContext(Dispatchers.IO) {
        val allowed = installedApps(runtime).filter { allApps || it.packageName in chosen }
        if (allowed.isEmpty()) error(runtime.getString(R.string.task_choose_app))
        runtime.wirelessHost.withDriver { bridge, driver ->
            TaskAgent(runtime.chatGpt).run(instruction, onTool, AgentPhoneTools(allowed, bridge::openApp, driver)::execute)
        }
    }
}
