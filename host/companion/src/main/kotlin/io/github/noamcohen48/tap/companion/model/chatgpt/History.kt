package io.github.noamcohen48.tap.companion.model.chatgpt

import com.openai.models.responses.ResponseInputItem

private const val SCREENS = 3
private const val MAX_ITEMS = 160
private const val LONG = 600

/** Keeps a long conversation quick: only the last screens in full, and only the last requests. */
internal fun shorten(history: MutableList<ResponseInputItem>) {
    if (history.size > MAX_ITEMS) {
        // From a request on, so no result is left without its call.
        val start = (history.size - MAX_ITEMS until history.size).firstOrNull { history[it].isEasyInputMessage() }
        if (start != null) history.subList(0, start).clear()
    }
    history.indices.filter { history[it].isLongResult() }.dropLast(SCREENS).forEach { index ->
        val old = history[index].asFunctionCallOutput()
        history[index] = ResponseInputItem.ofFunctionCallOutput(
            old.toBuilder().output("{\"note\":\"Left out because it is old. Call the tool again if you need it.\"}").build(),
        )
    }
}

private fun ResponseInputItem.isLongResult() =
    isFunctionCallOutput() && asFunctionCallOutput().output().let { it.isString() && it.asString().length > LONG }
