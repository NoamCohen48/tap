package io.github.noamcohen48.tap.companion

import io.github.noamcohen48.tap.companion.model.TapTools
import io.github.noamcohen48.tap.companion.model.TaskAgent
import io.github.noamcohen48.tap.companion.model.custom.CustomConversation
import io.github.noamcohen48.tap.companion.model.custom.CustomServer
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

class CustomConversationTest {
    private val socket = ServerSocket(0, 9, InetAddress.getByName("127.0.0.1"))
    private val replies = LinkedBlockingQueue<Pair<Int, String>>()
    private val requests = LinkedBlockingQueue<String>()
    private val server = CustomServer("http://127.0.0.1:${socket.localPort}/v1", "secret-key")
    private val agent = TaskAgent(CustomConversation(server, "m", "Be Tap.", TapTools.all))

    init {
        thread(isDaemon = true) {
            while (true) {
                val client = try { socket.accept() } catch (_: java.io.IOException) { break }
                client.use {
                    requests += readRequest(it)
                    val (status, body) = replies.take()
                    reply(it, status, body, "application/json")
                }
            }
        }
    }

    @After fun close() = socket.close()

    @Test
    fun aCallAndItsResultGoBackToTheServer() = runBlocking<Unit> {
        says("""{"content":null,"reasoning_content":"hm","tool_calls":[
            {"id":"","function":{"name":"open_app","arguments":"{\"package_name\":\"x\"}"}},
            {"id":"","function":{"name":"act","arguments":"{}"}}]}""")
        says("""{"role":"assistant","content":"<think>It is\nopen.</think> Done"}""")
        val done = mutableListOf<String>()
        assertEquals("Done", agent.answer("open x") { name, args -> done += "$name $args"; JSONObject().put("ok", true) })
        assertEquals(listOf("""open_app {"package_name":"x"}"""), done)

        val first = JSONObject(requests.take())
        assertEquals("m", first.getString("model"))
        assertEquals(TapTools.all.size, first.getJSONArray("tools").length())
        val sent = JSONObject(requests.take()).getJSONArray("messages")
        assertEquals(listOf("system", "user", "assistant", "tool"), (0 until sent.length()).map { sent.getJSONObject(it).getString("role") })
        val call = sent.getJSONObject(2)
        assertEquals("hm", call.getString("reasoning_content"))
        assertEquals(1, call.getJSONArray("tool_calls").length())
        assertEquals(call.getJSONArray("tool_calls").getJSONObject(0).getString("id"), sent.getJSONObject(3).getString("tool_call_id"))
    }

    @Test
    fun aRefusedKeyIsSaidAndStaysOutOfTheLog() = runBlocking<Unit> {
        replies += 401 to """{"error":"no"}"""
        val failure = runCatching { agent.answer("private request") { _, _ -> JSONObject() } }.exceptionOrNull()
        assertEquals("The server did not accept the API key.", failure?.message)
        assertFalse("secret-key" in TapLog.text() || "private request" in TapLog.text())
    }

    @Test
    fun aPageThatIsNoChatServerIsSaid() = runBlocking<Unit> {
        replies += 200 to "<html>Router login</html>"
        val failure = runCatching { server.models() }.exceptionOrNull()
        assertTrue(failure?.message, "not a chat answer" in failure?.message.orEmpty())
    }

    private fun says(message: String) { replies += 200 to """{"choices":[{"message":$message}]}""" }
}
