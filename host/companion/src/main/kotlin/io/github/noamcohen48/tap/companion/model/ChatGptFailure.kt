package io.github.noamcohen48.tap.companion.model

import com.openai.errors.OpenAIServiceException
import io.github.noamcohen48.tap.companion.TapLog
import java.io.IOException
import java.util.concurrent.CompletionException
import java.util.concurrent.ExecutionException

/** ChatGPT could not be used. The message is for the person. */
internal class ChatGptFailure(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

internal fun unreachable(cause: Throwable) =
    ChatGptFailure("I couldn’t reach ChatGPT. Check your internet connection and try again.", cause)

/** The SDK reports through a future, which wraps what went wrong. */
internal fun chatGptFailure(reported: Throwable): Throwable {
    val failure = generateSequence(reported) { it.cause }
        .first { it !is CompletionException && it !is ExecutionException || it.cause == null }
    if (failure is OpenAIServiceException) {
        val status = failure.statusCode()
        val code = failure.code().orElse("")
        TapLog.add("chatgpt", "HTTP $status code=$code param=${failure.param().orElse("")} " +
            "request=${failure.headers().values("x-request-id").firstOrNull().orEmpty()}\n${failure.body().toString().take(1_000)}")
        return ChatGptFailure(refusal(status, code), failure)
    }
    val offline = generateSequence(failure) { it.cause }.any { it is IOException }
    return if (offline) unreachable(failure) else failure
}

/** [status] is null when the refusal came inside a response that had already started. */
internal fun refusal(status: Int?, code: String): String = when {
    "usage_limit" in code || status == 429 -> "Your ChatGPT plan has reached its usage limit for now."
    "not_eligible" in code -> "This ChatGPT account can’t use its plan in Ask Tap."
    status == 401 || status == 403 || "invalid_user" in code -> "ChatGPT rejected the session. Sign in again and check plan access."
    status != null && status >= 500 || "unavailable" in code -> "ChatGPT is not available right now. Try again in a moment."
    else -> "ChatGPT did not accept the request (" +
        listOfNotNull(status?.let { "HTTP $it" }, code.ifBlank { null }).joinToString().ifBlank { "no reason given" } + ")."
}
