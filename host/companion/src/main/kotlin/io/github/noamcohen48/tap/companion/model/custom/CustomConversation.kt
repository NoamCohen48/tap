package io.github.noamcohen48.tap.companion.model.custom

import io.github.noamcohen48.tap.companion.TapLog
import io.github.noamcohen48.tap.companion.model.LONG_RESULT
import io.github.noamcohen48.tap.companion.model.ModelCall
import io.github.noamcohen48.tap.companion.model.ModelConversation
import io.github.noamcohen48.tap.companion.model.ModelStep
import io.github.noamcohen48.tap.companion.model.ModelTool
import io.github.noamcohen48.tap.companion.model.OLD_RESULT
import io.github.noamcohen48.tap.companion.model.shorten
import org.json.JSONArray
import org.json.JSONObject

internal class CustomConversation(
    private val server: CustomServer,
    private val model: String,
    private val instructions: String,
    tools: List<ModelTool>,
) : ModelConversation {
    private val history = mutableListOf<JSONObject>()
    private val tools = JSONArray(tools.map {
        JSONObject().put("type", "function").put("function",
            JSONObject().put("name", it.name).put("description", it.description).put("parameters", JSONObject(it.parameters)))
    })
    private var calls = 0

    private class Step(text: String, calls: List<ModelCall>, val message: JSONObject) : ModelStep(text, calls)

    override suspend fun <T> connected(work: suspend () -> T): T = work()

    override fun hear(said: String) { history += message("user", said) }

    override suspend fun next(): ModelStep {
        history.shorten(
            isRequest = { it.getString("role") == "user" },
            isLong = { it.getString("role") == "tool" && it.getString("content").length > LONG_RESULT },
            emptied = { message("tool", OLD_RESULT).put("tool_call_id", it.getString("tool_call_id")) },
        )
        val started = System.nanoTime()
        val answer = server.complete(JSONObject().put("model", model).put("tools", tools)
            .put("messages", JSONArray(listOf(message("system", instructions)) + history)))
        TapLog.add("custom", "$model answered in ${(System.nanoTime() - started) / 1_000_000} ms")
        return step(answer)
    }

    /**
     * Not every server can be told to do one thing at a time, so only the first call counts and the model is
     * not reminded of the others. Not every server numbers its calls either. The rest of the message stays:
     * some want their reasoning or signatures back.
     */
    private fun step(answer: JSONObject): ModelStep {
        answer.put("role", "assistant")
        val call = answer.optJSONArray("tool_calls")?.optJSONObject(0)
        if (call == null) answer.remove("tool_calls") else {
            call.put("id", "tap%06d".format(++calls)).put("type", "function")
            answer.put("tool_calls", JSONArray().put(call))
        }
        val function = call?.optJSONObject("function") ?: call?.let { JSONObject() }
        val asked = function?.let { ModelCall(call!!.getString("id"), it.optString("name"), it.opt("arguments")?.toString() ?: "{}") }
        return Step(spoken(answer), listOfNotNull(asked), answer)
    }

    private fun spoken(answer: JSONObject): String {
        val content = answer.opt("content")
        val text = if (content is JSONArray) {
            (0 until content.length()).joinToString("") { content.optJSONObject(it)?.optString("text").orEmpty() }
        } else (content as? String).orEmpty()
        return text.replace(THOUGHTS, "").trim()
    }

    override fun keep(step: ModelStep) { history += (step as Step).message }

    override fun answer(call: ModelCall, result: JSONObject) {
        history += message("tool", result.toString()).put("tool_call_id", call.id)
    }

    private fun message(role: String, content: String) = JSONObject().put("role", role).put("content", content)

    private companion object {
        /** Some local models think out loud in their answer. */
        val THOUGHTS = Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL)
    }
}
