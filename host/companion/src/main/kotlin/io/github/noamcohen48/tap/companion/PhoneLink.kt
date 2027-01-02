package io.github.noamcohen48.tap.companion

import io.github.noamcohen48.tap.companion.control.PhoneControl
import io.github.noamcohen48.tap.host.CommandTransportException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import org.json.JSONObject

/** One driver for a whole conversation: starting it takes longer than most steps. It ends with [scope]. */
internal class PhoneLink(
    private val phone: PhoneControl,
    private val scope: CoroutineScope,
    private val apps: () -> List<InstalledApp>,
) {
    private var session: Job? = null
    private var tools = CompletableDeferred<AgentPhoneTools>()

    @OptIn(ExperimentalCoroutinesApi::class)
    val ready: Boolean get() = tools.isCompleted && tools.getCompletionExceptionOrNull() == null

    /** Starts the driver unless it is running or on its way. A failure is thrown by [awaitReady] and the next [execute]. */
    @Synchronized
    fun prepare() {
        if (session?.isActive == true) return
        val next = CompletableDeferred<AgentPhoneTools>()
        tools = next
        session = scope.launch(Dispatchers.IO) {
            val started = System.nanoTime()
            try {
                phone.use(wait = true) { driver ->
                    TapLog.add("phone", "Driver ready after ${(System.nanoTime() - started) / 1_000_000} ms")
                    next.complete(AgentPhoneTools(apps(), driver))
                    awaitCancellation()
                }
            } catch (cancelled: CancellationException) {
                next.cancel()
                throw cancelled
            } catch (failure: Exception) {
                next.completeExceptionally(failure)
            }
        }
    }

    /** Fails with what keeps the driver from starting, before a request needs it. */
    suspend fun awaitReady() { tools.await() }

    suspend fun execute(name: String, args: JSONObject): JSONObject {
        if (name == "list_apps") return listApps(apps())
        prepare()
        return try {
            tools.await().execute(name, args)
        } catch (lost: CommandTransportException) {
            TapLog.fail("phone", "Driver connection", lost)
            session?.cancelAndJoin()
            prepare()
            if (lost.mayHaveMutated) error("Tap lost the result of an action. It stopped without repeating it.")
            JSONObject().put("error", "The connection to the phone was lost and is back. Nothing was sent. Try again.")
        }
    }
}
