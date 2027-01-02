package io.github.noamcohen48.tap.companion

import io.github.noamcohen48.tap.companion.model.ModelCall
import io.github.noamcohen48.tap.companion.model.ModelConversation
import io.github.noamcohen48.tap.companion.model.ModelStep
import io.github.noamcohen48.tap.companion.model.TaskAgent
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** What the agent asks of any provider. */
class TaskAgentTest {
    private val events = mutableListOf<String>()
    private val steps = ArrayDeque<ModelStep>()
    private val agent = TaskAgent(object : ModelConversation {
        override fun hear(said: String) { events += "hear $said" }
        override suspend fun <T> connected(work: suspend () -> T): T = work().also { events += "closed" }
        override suspend fun next() = steps.removeFirst()
        override fun keep(step: ModelStep) { events += "keep" }
        override fun answer(call: ModelCall, result: JSONObject) { events += "answer ${call.id} $result" }
    })

    @Test
    fun everyKeptCallGetsItsResult() = runBlocking<Unit> {
        steps += listOf(step(ModelCall("a", "open_app", """{"package_name":"x"}""")), step(ModelCall("b", "act", "not json")), ModelStep("Done", emptyList()))
        val answer = agent.answer("go") { name, args -> JSONObject().put("did", "$name ${args.getString("package_name")}") }
        assertEquals("Done", answer)
        assertEquals(listOf("hear go", "keep", """answer a {"did":"open_app x"}""", "keep",
            """answer b {"error":"Tool arguments must be a JSON object."}""", "keep", "closed"), events)
    }

    @Test
    fun severalActionsAtOnceAreRefusedBeforeAnyIsDone() = runBlocking<Unit> {
        steps += step(ModelCall("a", "act", "{}"), ModelCall("b", "act", "{}"))
        val failure = runCatching { agent.answer("go") { _, _ -> error("Nothing may be done.") } }.exceptionOrNull()
        assertEquals("Tap stopped because the model requested more than one action at once.", failure?.message)
        assertEquals(listOf("hear go"), events)
    }

    private fun step(vararg calls: ModelCall) = ModelStep("", calls.toList())
}
