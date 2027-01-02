package io.github.noamcohen48.tap.companion.model.computer

import io.github.noamcohen48.tap.companion.TapLog
import io.github.noamcohen48.tap.companion.model.ModelCall
import io.github.noamcohen48.tap.companion.model.ModelConversation
import io.github.noamcohen48.tap.companion.model.ModelStep
import io.github.noamcohen48.tap.companion.model.ModelTool
import io.github.noamcohen48.tap.companion.model.ProviderFailure
import org.json.JSONArray
import org.json.JSONObject

/** The conversation itself is on the computer. This side sends what is new and asks for the next step. */
internal class ComputerConversation(
    private val link: ComputerLink,
    private val model: String,
    private val instructions: String,
    private val tools: List<ModelTool>,
) : ModelConversation {
    private var id: String? = null

    /** Words the computer has not confirmed, and how many it did: a repeated request must not say them twice. */
    private val words = mutableListOf<String>()
    private var confirmed = 0
    private var result: JSONObject? = null

    override suspend fun <T> connected(work: suspend () -> T): T = work()

    override fun hear(said: String) { words += said }

    override suspend fun next(): ModelStep {
        val started = System.nanoTime()
        while (true) {
            val step = ask()
            val call = step.optJSONObject("call")
            if (call == null && !step.has("text") && !step.has("error")) continue // Still thinking.
            TapLog.add("computer", "$model answered in ${(System.nanoTime() - started) / 1_000_000} ms")
            if (step.has("error")) throw ProviderFailure(step.getString("error"))
            return ModelStep(step.optString("text").trim(), listOfNotNull(call?.let {
                ModelCall(it.getString("id"), it.getString("name"), it.getJSONObject("arguments").toString())
            }))
        }
    }

    private suspend fun ask(): JSONObject {
        val known = id
        val sent = words.size
        val body = JSONObject().put("said", JSONArray(words)).put("first", confirmed).put("result", result)
        val answer = try {
            link.send("POST", "v1/conversations/${known ?: start()}", body)
        } catch (lost: ConversationLost) {
            val unfinished = result != null || sent == 0
            id = null
            confirmed = 0
            result = null
            // Between two requests it is no loss: the computer was restarted, or ended it after a long silence.
            if (known == null || unfinished) throw lost
            return JSONObject()
        }
        words.subList(0, sent).clear()
        confirmed += sent
        result = null
        return answer
    }

    private suspend fun start(): String {
        val offered = JSONArray(tools.map {
            JSONObject().put("name", it.name).put("description", it.description).put("parameters", JSONObject(it.parameters))
        })
        return link.send("POST", "v1/conversations", JSONObject().put("model", model).put("instructions", instructions).put("tools", offered))
            .getString("id").also { id = it }
    }

    /** The computer remembers its own steps. */
    override fun keep(step: ModelStep) = Unit

    override fun answer(call: ModelCall, result: JSONObject) {
        this.result = JSONObject().put("id", call.id).put("output", result.toString())
    }
}
