package io.github.noamcohen48.tap.companion

import io.github.noamcohen48.tap.companion.model.TaskAgent
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** What the user is told, and what the log keeps, when ChatGPT does not do as asked. */
class TaskAgentTest {
    @get:Rule val folder = TemporaryFolder()
    private val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))

    @Before fun openLog() = TapLog.open(folder.newFile())

    @After fun close() = server.close()

    @Test
    fun aRefusalNamesItsReason() {
        answer(403, """{"error":{"code":"subscription_sharing_user_not_eligible","message":"No plan usage."}}""")
        assertEquals("This ChatGPT account can’t use its plan in Ask Tap.", failure())
        assertLogged("HTTP 403", "subscription_sharing_user_not_eligible", "No plan usage.")
    }

    @Test
    fun anUnsupportedRequestIsNotCalledAConnectionProblem() {
        answer(400, """{"error":{"code":"subscription_sharing_unsupported_capability","param":"tools","message":"Nope"}}""")
        assertEquals("ChatGPT did not accept the request (HTTP 400, subscription_sharing_unsupported_capability).", failure())
        assertLogged("param=tools")
    }

    @Test
    fun aReasonWithoutACodeIsKept() {
        answer(401, """{"detail":"Could not validate the token."}""")
        assertEquals("ChatGPT rejected the session. Sign in again and check plan access.", failure())
        assertLogged("HTTP 401", "Could not validate the token.")
    }

    @Test
    fun aFailureInsideTheStreamIsRead() {
        answer(200, "event: response.failed\ndata: " + """{"type":"response.failed","sequence_number":1,"response":{"id":"r",
            "error":{"code":"subscription_sharing_usage_limit_exceeded","message":"Limit"}}}""".replace("\n", "") + "\n\n", "text/event-stream")
        assertEquals("Your ChatGPT plan has reached its usage limit for now.", failure())
        assertLogged("subscription_sharing_usage_limit_exceeded")
    }

    @Test
    fun aDroppedConnectionIsAConnectionProblem() {
        server.close()
        assertEquals("I couldn’t reach ChatGPT. Check your internet connection and try again.", failure())
    }

    private fun failure(): String = runBlocking {
        val agent = TaskAgent({ "secret-token" }, "model-a", "http://127.0.0.1:${server.localPort}/v1")
        val result = runCatching { agent.run("private request", {}) { _, _ -> JSONObject() } }
        result.exceptionOrNull()?.message ?: "no failure"
    }

    private fun assertLogged(vararg parts: String) {
        val log = TapLog.text()
        for (part in parts) assertTrue("$part is missing in:\n$log", part in log)
        assertFalse(log, "secret-token" in log || "private request" in log)
    }

    private fun answer(status: Int, body: String, type: String = "application/json") {
        thread(isDaemon = true) { server.accept().use { respond(it, status, body, type) } }
    }

    private fun respond(socket: Socket, status: Int, body: String, type: String) {
        val input = socket.getInputStream().buffered()
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) head.append(input.read().toChar())
        val length = Regex("(?i)content-length: (\\d+)").find(head)?.groupValues?.get(1)?.toInt()
        if (length != null) repeat(length) { input.read() }
        else { val sent = StringBuilder(); while (!sent.endsWith("0\r\n\r\n")) sent.append(input.read().toChar()) }
        val bytes = body.encodeToByteArray()
        socket.getOutputStream().apply {
            write("HTTP/1.1 $status X\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".encodeToByteArray())
            write(bytes)
            flush()
        }
    }
}
