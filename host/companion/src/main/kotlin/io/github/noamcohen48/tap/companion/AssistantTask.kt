package io.github.noamcohen48.tap.companion

import io.github.noamcohen48.tap.companion.model.TaskAgent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

/** What the assistant needs from the person while it works. */
internal interface AssistantTalk {
    /** What Tap is about to do, in a few words. */
    suspend fun step(text: String)

    /** Asks out loud and returns the answer, or null when none came. */
    suspend fun ask(question: String, options: List<String>): String?
}

/** One spoken request: the model works through Tap in the apps allowed right now. */
internal suspend fun runAssistantTask(
    runtime: CompanionApplication,
    instruction: String,
    talk: AssistantTalk,
): String = withTimeout(TASK_TIMEOUT_MS) {
    withContext(Dispatchers.IO) {
        val access = runtime.access.read()
        val allowed = installedApps(runtime).filter { access.allows(it.packageName) }
        if (allowed.isEmpty()) error(runtime.getString(R.string.task_choose_app))
        val model = runtime.models.selected().slug
        TapLog.add("task", "Starting with $model and ${allowed.size} apps")
        runtime.wirelessHost.withDriver { bridge, driver ->
            TapLog.add("phone", "Driver connected")
            val phone = AgentPhoneTools(allowed, bridge::openApp, driver)
            TaskAgent(runtime.chatGpt::accessToken, model).run(instruction, onThinking = { talk.step(runtime.getString(R.string.step_thinking)) }) { name, args ->
                if (name == "ask_user") {
                    askUser(talk, args)
                } else {
                    val app = allowed.firstOrNull { it.packageName == args.optString("package_name") }?.name.orEmpty()
                    talk.step(if (name == "open_app" && app.isNotEmpty()) runtime.getString(R.string.step_opening, app)
                        else runtime.getString(stepLabel(name, args)))
                    phone.execute(name, args).also { result ->
                        // Neither the arguments nor the message: they can repeat what is on the screen.
                        val action = args.optJSONObject("action")?.optString("type").orEmpty()
                        val outcome = if (!result.has("error")) "done" else
                            result.getString("error").takeIf { it.matches(Regex("[A-Z_]+")) } ?: "refused"
                        TapLog.add("phone", "$name $action $outcome")
                    }
                }
            }
        }
    }
}

private suspend fun askUser(talk: AssistantTalk, args: JSONObject): JSONObject {
    val question = args.optString("question").trim().take(300)
    if (question.isEmpty()) return JSONObject().put("error", "Ask a question.")
    val choices = args.optJSONArray("options") ?: JSONArray()
    val options = (0 until choices.length()).map { choices.optString(it).trim().take(60) }
        .filter { it.isNotEmpty() }.distinct().take(MAX_OPTIONS)
    val answer = talk.ask(question, options)
        ?: return JSONObject().put("error", "The user did not answer. Stop and say what you still need.")
    return JSONObject().put("answer", answer)
}

private fun stepLabel(name: String, args: JSONObject): Int = when (name) {
    "list_apps", "open_app" -> R.string.step_apps
    "read_screen" -> R.string.step_reading
    else -> when (args.optJSONObject("action")?.optString("type")) {
        "set_text" -> R.string.step_typing
        "scroll", "swipe", "fling" -> R.string.step_scrolling
        else -> R.string.step_tapping
    }
}

private const val TASK_TIMEOUT_MS = 300_000L
internal const val MAX_OPTIONS = 3
