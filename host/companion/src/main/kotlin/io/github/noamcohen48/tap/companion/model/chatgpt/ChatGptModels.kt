package io.github.noamcohen48.tap.companion.model.chatgpt

import android.content.Context
import io.github.noamcohen48.tap.companion.model.ChatModel
import io.github.noamcohen48.tap.companion.model.smallText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/** The models the signed-in plan offers, and the one chosen. Both are kept per account. */
internal class ChatGptModels(context: Context, private val account: ChatGptAccount) {
    private val preferences = context.getSharedPreferences("chatgpt_models", Context.MODE_PRIVATE)

    suspend fun saved(): List<ChatModel> = account.activeAccount()?.let { saved(it.id) }.orEmpty()

    suspend fun selected(): ChatModel {
        val client = account.activeAccount()?.id ?: return DEFAULT
        return choose(saved(client), preferences.getString("choice_$client", null))
    }

    suspend fun select(model: ChatModel) {
        val client = account.activeAccount()?.id ?: return
        preferences.edit().putString("choice_$client", model.slug).apply()
    }

    suspend fun refresh(): List<ChatModel> = withContext(Dispatchers.IO) {
        val client = account.activeAccount()?.id ?: return@withContext emptyList()
        val request = Request.Builder().url("$OPENAI_RESOURCE/models")
            .header("Authorization", "Bearer ${account.accessToken()}").build()
        val models = chatGptHttp.request(request) { response ->
            check(response.isSuccessful) { "ChatGPT did not return its models (HTTP ${response.code})." }
            parse(JSONObject(requireNotNull(response.body).smallText(CATALOG_LIMIT)))
        }
        check(models.isNotEmpty()) { "ChatGPT offers no models to this account." }
        preferences.edit().putString("models_$client", encode(models)).apply()
        models
    }

    private fun saved(client: String): List<ChatModel> =
        preferences.getString("models_$client", null)?.let { parse(JSONObject(it)) }.orEmpty()

    companion object {
        /** Used until the account's own list has been read. */
        val DEFAULT = ChatModel("gpt-6.2-sol", "GPT-6.2 Sol")
        private const val CATALOG_LIMIT = 4L * 1024 * 1024

        /** The chosen model while the account still offers it, else the default or the first offered. */
        fun choose(offered: List<ChatModel>, slug: String?): ChatModel =
            offered.firstOrNull { it.slug == slug } ?: offered.firstOrNull { it.slug == DEFAULT.slug }
                ?: offered.firstOrNull() ?: DEFAULT

        /** Keeps the server's order and drops what it marks as not for a model picker. */
        fun parse(response: JSONObject): List<ChatModel> {
            val models = response.optJSONArray("models") ?: return emptyList()
            return (0 until models.length()).mapNotNull { index ->
                val model = models.optJSONObject(index) ?: return@mapNotNull null
                val slug = model.optString("slug")
                if (model.optString("visibility") != "list" || slug.isBlank()) return@mapNotNull null
                val description = if (model.isNull("description")) "" else model.optString("description")
                ChatModel(slug, model.optString("display_name").ifBlank { slug }, description.take(120))
            }
        }

        private fun encode(models: List<ChatModel>): String = JSONObject().put("models", JSONArray(models.map {
            JSONObject().put("slug", it.slug).put("display_name", it.name)
                .put("description", it.description).put("visibility", "list")
        })).toString()
    }
}
