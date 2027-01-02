package io.github.noamcohen48.tap.companion

import io.github.noamcohen48.tap.companion.model.TapTools
import io.github.noamcohen48.tap.companion.model.TaskAgent
import io.github.noamcohen48.tap.companion.model.computer.ComputerConversation
import io.github.noamcohen48.tap.companion.model.computer.ComputerLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

/** What the computer is sent. Its own side is tested in `clients/companion/tests/test_companion.py`. */
class ComputerConversationTest {
    private val socket = ServerSocket(0, 9, InetAddress.getByName("127.0.0.1"))
    private val replies = LinkedBlockingQueue<Pair<Int, String>>()
    private val requests = Channel<String>(Channel.UNLIMITED)
    private val agent = TaskAgent(ComputerConversation(
        ComputerLink("http://127.0.0.1:${socket.localPort}/", "key", "unused"), "codex/m", "Be Tap.", TapTools.all))

    init {
        thread(isDaemon = true) {
            var started = 0
            while (true) {
                val client = try { socket.accept() } catch (_: java.io.IOException) { break }
                thread(isDaemon = true) {
                    runCatching {
                        client.use {
                            val body = JSONObject(readRequest(it))
                            if (body.has("tools")) {
                                requests.trySend("start ${body.getString("model")} ${body.getJSONArray("tools").length()}")
                                return@use reply(it, 200, """{"id":"c${++started}"}""", "application/json")
                            }
                            val result = body.optJSONObject("result")?.let { one -> " ${one.getString("id")}=${one.getString("output")}" }.orEmpty()
                            requests.trySend("${body.getInt("first")} ${body.getJSONArray("said")}$result")
                            val (status, answer) = replies.take()
                            reply(it, status, answer, "application/json")
                        }
                    }
                }
            }
        }
    }

    @After fun close() = socket.close()

    @Test
    fun onlyWhatIsNewIsSent() = runBlocking<Unit> {
        replies += listOf(200 to "{}", 200 to """{"call":{"id":"a","name":"open_app","arguments":{"package_name":"x"}}}""", 200 to """{"text":"Done"}""", 200 to """{"text":"Bye"}""")
        assertEquals("Done", agent.answer("open x") { name, args -> JSONObject().put("did", "$name ${args.getString("package_name")}") })
        assertEquals("Bye", agent.answer("thanks") { _, _ -> JSONObject() })
        assertEquals(listOf("start codex/m ${TapTools.all.size}", """0 ["open x"]""", "1 []", """1 [] a={"did":"open_app x"}""", """1 ["thanks"]"""), sent(5))
    }

    @Test
    fun wordsTheComputerMayHaveHeardKeepTheirNumber() = runBlocking<Unit> {
        val more = Channel<String>(Channel.UNLIMITED)
        val answer = launch(Dispatchers.IO) { assertEquals("Noa it is", agent.answer("to dana", more) { _, _ -> JSONObject() }) }
        sent(2)
        more.send("no, to noa")
        assertEquals(listOf("""0 ["to dana","no, to noa"]"""), sent(1))
        replies += listOf(200 to """{"text":"Noa it is"}""", 200 to """{"text":"Noa it is"}""") // One goes to the dropped request.
        withTimeout(10_000) { answer.join() }
    }

    @Test
    fun aRestartedComputerGetsTheRequestAgain() = runBlocking<Unit> {
        replies += listOf(200 to """{"text":"One"}""", 410 to """{"error":"over"}""", 200 to """{"text":"Two"}""")
        agent.answer("one") { _, _ -> JSONObject() }
        assertEquals("Two", agent.answer("two") { _, _ -> JSONObject() })
        assertEquals(listOf("""1 ["two"]""", "start codex/m ${TapTools.all.size}", """0 ["two"]"""), sent(5).drop(2))
    }

    @Test
    fun whatWentWrongOnTheComputerIsSaid() = runBlocking<Unit> {
        replies += 200 to """{"error":"Codex: run codex login"}"""
        assertEquals("Codex: run codex login", runCatching { agent.answer("one") { _, _ -> JSONObject() } }.exceptionOrNull()?.message)
    }

    private suspend fun sent(count: Int) = withTimeout(10_000) { List(count) { requests.receive() } }
}
