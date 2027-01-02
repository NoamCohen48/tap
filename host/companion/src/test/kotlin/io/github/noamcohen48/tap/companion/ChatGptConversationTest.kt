package io.github.noamcohen48.tap.companion

import io.github.noamcohen48.tap.companion.model.TapTools
import io.github.noamcohen48.tap.companion.model.TaskAgent
import io.github.noamcohen48.tap.companion.model.chatgpt.ChatGptConversation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

/** What the model is sent when the person goes on talking. */
class ChatGptConversationTest {
    private val server = ServerSocket(0, 9, InetAddress.getByName("127.0.0.1"))
    private val replies = LinkedBlockingQueue<String>()
    private val requests = Channel<List<JSONObject>>(Channel.UNLIMITED)
    private val agent = TaskAgent(ChatGptConversation({ "token" }, "model-a", "", TapTools.all, "http://127.0.0.1:${server.localPort}/v1"))

    init {
        thread(isDaemon = true) {
            while (true) {
                val socket = try { server.accept() } catch (_: java.io.IOException) { break }
                thread(isDaemon = true) {
                    runCatching {
                        socket.use {
                            val input = JSONObject(readRequest(it)).getJSONArray("input")
                            requests.trySend((0 until input.length()).map(input::getJSONObject))
                            val output = replies.take()
                            reply(it, 200, "event: response.completed\ndata: {\"type\":\"response.completed\",\"sequence_number\":1," +
                                "\"response\":{\"id\":\"r\",\"output\":[$output]}}\n\n", "text/event-stream")
                        }
                    }
                }
            }
        }
    }

    @After fun close() = server.close()

    @Test
    fun aLaterRequestComesWithTheEarlierOnes() = runBlocking<Unit> {
        replies += listOf(says("First"), says("Second"))
        assertEquals("First", agent.answer("one") { _, _ -> JSONObject() })
        assertEquals("Second", agent.answer("two") { _, _ -> JSONObject() })
        requests.receive()
        assertEquals(listOf("user:one", "assistant", "user:two"), requests.receive().map(::short))
    }

    @Test
    fun wordsSaidWhileTheModelThinksStartTheStepOver() = runBlocking<Unit> {
        val more = Channel<String>(Channel.UNLIMITED)
        val answer = launch(Dispatchers.IO) { assertEquals("Noa it is", agent.answer("write to dana", more) { _, _ -> JSONObject() }) }
        withTimeout(10_000) {
            assertEquals(listOf("user:write to dana"), requests.receive().map(::short)) // Not answered yet.
            more.send("no, to noa")
            assertEquals(listOf("user:write to dana", "user:no, to noa"), requests.receive().map(::short))
            replies += listOf(says("Noa it is"), says("Noa it is")) // One goes to the request that was dropped.
            answer.join()
        }
    }

    @Test
    fun wordsSaidDuringAnActionReachTheNextStep() = runBlocking<Unit> {
        val more = Channel<String>(Channel.UNLIMITED)
        replies += listOf(calls("a"), says("Done"))
        agent.answer("open it", more) { _, _ -> more.send("quickly"); JSONObject().put("ok", true) }
        requests.receive()
        assertEquals(listOf("user:open it", "call:a", "result:a", "user:quickly"), requests.receive().map(::short))
    }

    @Test
    fun aStoppedActionLeavesAConversationTheServiceAccepts() = runBlocking<Unit> {
        val acting = CompletableDeferred<Unit>()
        replies += calls("a")
        val stopped = launch(Dispatchers.IO) { agent.answer("open it") { _, _ -> acting.complete(Unit); awaitCancellation() } }
        withTimeout(10_000) { acting.await() }
        stopped.cancelAndJoin()
        replies += says("Fine")
        assertEquals("Fine", agent.answer("something else") { _, _ -> JSONObject() })
        requests.receive()
        assertEquals(listOf("user:open it", "call:a", "result:a", "user:something else"), requests.receive().map(::short))
    }

    @Test
    fun onlyTheLastScreensAreSentInFull() = runBlocking<Unit> {
        replies += (1..5).map { calls("s$it") } + says("Done")
        agent.answer("look around") { _, _ -> JSONObject().put("elements", "x".repeat(2_000)) }
        repeat(5) { requests.receive() }
        val results = requests.receive().filter { it.optString("type") == "function_call_output" }.map { it.getString("output").length > 2_000 }
        assertEquals(listOf(false, false, true, true, true), results)
        assertTrue(results.size == 5)
    }

    private fun says(text: String) = """{"type":"message","id":"m","role":"assistant","status":"completed",
        "content":[{"type":"output_text","text":"$text","annotations":[]}]}""".replace("\n", "")

    private fun calls(id: String) =
        """{"type":"function_call","id":"f$id","call_id":"$id","namespace":"tap","name":"read_screen","arguments":"{}","status":"completed"}"""

    private fun short(item: JSONObject) = when (item.optString("type")) {
        "function_call" -> "call:${item.getString("call_id")}"
        "function_call_output" -> "result:${item.getString("call_id")}"
        else -> if (item.getString("role") == "user") "user:${item.getString("content")}" else item.getString("role")
    }
}
