package io.github.noamcohen48.tap.companion.model.chatgpt

import com.openai.client.OpenAIClientAsync
import com.openai.client.okhttp.OpenAIOkHttpClientAsync
import com.openai.core.JsonValue
import com.openai.models.responses.EasyInputMessage
import com.openai.models.responses.NamespaceTool
import com.openai.models.responses.ResponseCreateParams
import com.openai.models.responses.ResponseIncludable
import com.openai.models.responses.ResponseInputItem
import com.openai.models.responses.ResponseOutputItem
import io.github.noamcohen48.tap.companion.TapLog
import io.github.noamcohen48.tap.companion.model.LONG_RESULT
import io.github.noamcohen48.tap.companion.model.ModelCall
import io.github.noamcohen48.tap.companion.model.ModelConversation
import io.github.noamcohen48.tap.companion.model.ModelStep
import io.github.noamcohen48.tap.companion.model.ModelTool
import io.github.noamcohen48.tap.companion.model.OLD_RESULT
import io.github.noamcohen48.tap.companion.model.shorten
import org.json.JSONObject
import java.time.Duration

internal class ChatGptConversation(
    private val token: suspend () -> String,
    private val model: String,
    private val instructions: String,
    tools: List<ModelTool>,
    private val server: String = OPENAI_RESOURCE,
) : ModelConversation {
    private val tools = namespace(tools)

    /** The conversation so far. The service keeps none of it. */
    private val history = mutableListOf<ResponseInputItem>()
    private var client: OpenAIClientAsync? = null

    private class Step(text: String, calls: List<ModelCall>, val output: List<ResponseOutputItem>) : ModelStep(text, calls)

    override suspend fun <T> connected(work: suspend () -> T): T {
        val opened = OpenAIOkHttpClientAsync.builder()
            .baseUrl(server)
            .apiKey(token())
            .timeout(Duration.ofSeconds(75))
            .maxRetries(0)
            .build()
        client = opened
        try {
            return work()
        } finally {
            client = null
            opened.close()
        }
    }

    override fun hear(said: String) {
        history += ResponseInputItem.ofEasyInputMessage(
            EasyInputMessage.builder().role(EasyInputMessage.Role.USER).content(said).build(),
        )
    }

    override suspend fun next(): ModelStep {
        history.shorten(
            isRequest = { it.isEasyInputMessage() },
            isLong = { item -> item.isFunctionCallOutput() && item.asFunctionCallOutput().output().let { it.isString() && it.asString().length > LONG_RESULT } },
            emptied = { ResponseInputItem.ofFunctionCallOutput(it.asFunctionCallOutput().toBuilder().output(OLD_RESULT).build()) },
        )
        val params = ResponseCreateParams.builder()
            .model(model)
            .instructions(instructions)
            .inputOfResponse(history.toList())
            .store(false)
            .parallelToolCalls(false)
            .addInclude(ResponseIncludable.REASONING_ENCRYPTED_CONTENT)
            .addTool(tools)
            .build()
        val started = System.nanoTime()
        val output = checkNotNull(client) { "Not connected." }.stream(params).output()
        TapLog.add("chatgpt", "$model answered in ${(System.nanoTime() - started) / 1_000_000} ms")
        val text = output.flatMap { it.message().orElse(null)?.content().orEmpty() }
            .mapNotNull { it.outputText().orElse(null)?.text() }.joinToString("\n").trim()
        val calls = output.mapNotNull { it.functionCall().orElse(null) }.map {
            check(it.namespace().orElse("") == NAMESPACE) { "Tap received an unexpected tool call." }
            ModelCall(it.callId(), it.name(), it.arguments())
        }
        return Step(text, calls, output)
    }

    override fun keep(step: ModelStep) {
        for (item in (step as Step).output) {
            item.reasoning().orElse(null)?.let { history += ResponseInputItem.ofReasoning(it) }
            item.message().orElse(null)?.let { history += ResponseInputItem.ofResponseOutputMessage(it) }
            item.functionCall().orElse(null)?.let { history += ResponseInputItem.ofFunctionCall(it) }
        }
    }

    override fun answer(call: ModelCall, result: JSONObject) {
        history += ResponseInputItem.ofFunctionCallOutput(
            ResponseInputItem.FunctionCallOutput.builder().callId(call.id).output(result.toString()).build(),
        )
    }
}

private const val NAMESPACE = "tap"

private fun namespace(tools: List<ModelTool>): NamespaceTool = NamespaceTool.builder().name(NAMESPACE)
    .description("Read and control the Android apps allowed for this task, and ask the user.")
    .apply {
        for (tool in tools) addTool(
            NamespaceTool.Tool.Function.builder().name(tool.name).description(tool.description).strict(true)
                .parameters(JsonValue.from(tool.parameters)).build(),
        )
    }
    .build()
