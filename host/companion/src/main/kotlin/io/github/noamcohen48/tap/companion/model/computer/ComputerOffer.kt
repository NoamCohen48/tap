package io.github.noamcohen48.tap.companion.model.computer

import io.github.noamcohen48.tap.companion.model.ChatModel
import org.json.JSONObject

/** What the computer said it can run: its models, a name and description for some, and programs that are off. */
internal class ComputerOffer(answer: JSONObject) {
    val models: List<String> = answer.getJSONArray("models").let { all -> (0 until all.length()).map(all::getString) }

    /** Kept with the computer, for [model] and [missing]. */
    val about: JSONObject = JSONObject()
        .put("name", answer.optString("name").take(60))
        .put("details", answer.optJSONObject("details") ?: JSONObject())
        .put("unavailable", answer.optJSONObject("unavailable") ?: JSONObject())

    companion object {
        /** `claude/some-model`, under the program that runs it. */
        fun model(slug: String, about: JSONObject): ChatModel {
            val details = about.optJSONObject("details")?.optJSONObject(slug)
            return ChatModel(
                slug, details?.optString("name").orEmpty().ifBlank { slug.substringAfter('/') }, details?.optString("description").orEmpty().take(120),
                slug.substringBefore('/', "").replaceFirstChar(Char::uppercase),
            )
        }

        fun missing(about: JSONObject): Map<String, String> =
            about.optJSONObject("unavailable")?.let { all -> all.keys().asSequence().associateWith { all.getString(it) } }.orEmpty()
    }
}
