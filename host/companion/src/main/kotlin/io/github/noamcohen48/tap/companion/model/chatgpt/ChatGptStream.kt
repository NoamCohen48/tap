package io.github.noamcohen48.tap.companion.model.chatgpt

import com.openai.client.OpenAIClientAsync
import com.openai.core.http.AsyncStreamResponse
import com.openai.models.responses.Response
import com.openai.models.responses.ResponseCreateParams
import com.openai.models.responses.ResponseStreamEvent
import io.github.noamcohen48.tap.companion.TapLog
import io.github.noamcohen48.tap.companion.model.ProviderFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.Optional
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** The finished response, or a failure that says why there is none. */
internal suspend fun OpenAIClientAsync.stream(params: ResponseCreateParams): Response =
    suspendCancellableCoroutine { continuation ->
        val stream = responses().createStreaming(params)
        // Closing writes to the connection, and the person can cancel from the main thread.
        continuation.invokeOnCancellation { Dispatchers.IO.asExecutor().execute { runCatching { stream.close() } } }
        stream.subscribe(object : AsyncStreamResponse.Handler<ResponseStreamEvent> {
            private var terminal: Response? = null
            private var failure: Throwable? = null

            override fun onNext(event: ResponseStreamEvent) {
                event.completed().orElse(null)?.let { terminal = it.response() }
                event.failed().orElse(null)?.let { failed ->
                    val error = failed.response().error().orElse(null)
                    failure = refused("failed", error?.code()?.toString().orEmpty(), error?.message().orEmpty())
                }
                event.error().orElse(null)?.let { failure = refused("error", it.code().orElse(""), it.message()) }
                event.incomplete().orElse(null)?.let {
                    val reason = it.response().incompleteDetails().flatMap { details -> details.reason() }
                    failure = refused("incomplete", reason.map { value -> value.toString() }.orElse(""), "")
                }
            }

            override fun onComplete(error: Optional<Throwable>) {
                val result = terminal
                val failed = failure
                when {
                    failed != null -> continuation.resumeWithException(failed)
                    error.isPresent -> continuation.resumeWithException(chatGptFailure(error.get()))
                    result != null -> continuation.resume(result)
                    else -> continuation.resumeWithException(ProviderFailure("ChatGPT stopped in the middle of its answer. Try again."))
                }
            }
        })
    }

private fun refused(event: String, code: String, message: String): Throwable {
    TapLog.add("chatgpt", "response.$event code=$code $message")
    return ProviderFailure(refusal(null, code))
}
