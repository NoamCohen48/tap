package io.github.noamcohen48.tap.companion

import io.github.noamcohen48.tap.companion.model.TapTools
import io.github.noamcohen48.tap.companion.model.TaskAgent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** What the assistant needs from the person while it works. */
internal interface AssistantTalk {
    /** What Tap is about to do, in a few words. */
    suspend fun step(text: String)

    /** Asks out loud and returns the answer, or null when none came. */
    suspend fun ask(question: String, options: List<String>): String?
}

internal fun interface Assistant {
    /** Returns once Tap can use the phone, and fails when it cannot. */
    suspend fun ready() = Unit

    /** Does what was [said]. What the person adds meanwhile comes through [more]. */
    suspend fun answer(said: String, more: ReceiveChannel<String>, talk: AssistantTalk): String

    companion object {
        /** Answers that are not for the person's ears. The model is told to use them. */
        const val GOODBYE = "[bye]"
        const val NOT_FOR_TAP = "[ignore]"
    }
}

/** One conversation: the model remembers it, and works through Tap in the apps allowed when it began. */
internal class PhoneAssistant(private val runtime: CompanionApplication, scope: CoroutineScope) : Assistant {
    private val apps by lazy { runtime.access.read().let { access -> installedApps(runtime).filter { access.allows(it.packageName) } } }
    private val phone = PhoneLink(runtime.wirelessHost, scope) { apps }.also { it.prepare() }
    private var agent: TaskAgent? = null

    override suspend fun ready() = phone.awaitReady()

    override suspend fun answer(said: String, more: ReceiveChannel<String>, talk: AssistantTalk): String = withContext(Dispatchers.IO) {
        if (apps.isEmpty()) error(runtime.getString(R.string.task_choose_app))
        val agent = agent ?: TaskAgent(runtime.providers.current.converse(TaskAgent.INSTRUCTIONS, TapTools.all)).also { agent = it }
        agent.answer(said, more, onThinking = { talk.step(runtime.getString(R.string.step_thinking)) }) { name, args ->
            if (name == "ask_user") askUser(talk, args) else {
                talk.step(label(name, args))
                phone.execute(name, args).also { log(name, args, it) }
            }
        }
    }

    private fun label(name: String, args: JSONObject): String {
        if (!phone.ready && name != "list_apps") return runtime.getString(R.string.step_preparing)
        val app = apps.firstOrNull { it.packageName == args.optString("package_name") }
        return if (name == "open_app" && app != null) runtime.getString(R.string.step_opening, app.name)
            else runtime.getString(stepLabel(name, args))
    }

    /** Neither the arguments nor the message: they can repeat what is on the screen. */
    private fun log(name: String, args: JSONObject, result: JSONObject) {
        val action = args.optJSONObject("action")?.optString("type").orEmpty()
        val outcome = if (!result.has("error")) "done" else
            result.getString("error").takeIf { it.matches(Regex("[A-Z_]+")) } ?: "refused"
        TapLog.add("phone", "$name $action $outcome")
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

internal const val MAX_OPTIONS = 3
