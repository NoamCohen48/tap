package io.github.noamcohen48.tap.companion.model

import android.content.Context
import io.github.noamcohen48.tap.companion.model.ModelProvider.Account
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** The servers a provider was connected to, with their keys, and the one in use. An account is one server. */
internal class SavedServers(context: Context, file: String, alias: String) {
    private val vault = Vault(context, file, alias)
    private val mutex = Mutex()

    /** [secrets] is what the provider itself needs later, such as the key, and [about] what it last said of its models. */
    class Server(
        val id: String, val place: String, val model: String, val models: List<String>,
        val secrets: JSONObject, val about: JSONObject, val picked: JSONObject,
    )

    suspend fun active(): Server? = saved { data -> data.servers().optJSONObject(data.optString("active"))?.let(::server) }

    suspend fun account(): Account? = active()?.let(::account)

    suspend fun accounts(): List<Account> = saved { data ->
        val servers = data.servers()
        servers.keys().asSequence().map { account(server(servers.getJSONObject(it))) }.sortedBy { it.label }.toList()
    }

    /** Adds a server and puts it in use. [place] is its name on the screen. It replaces those with the same secret named [same]. */
    suspend fun add(place: String, models: List<String>, secrets: JSONObject, about: JSONObject = JSONObject(), same: String? = null) = change {
        val all = it.servers()
        if (same != null) for (old in all.keys().asSequence().toList())
            if (all.getJSONObject(old).getJSONObject("secrets").optString(same) == secrets.getString(same)) all.remove(old)
        val id = UUID.randomUUID().toString()
        it.servers().put(id, JSONObject().put("id", id).put("place", place).put("model", models.first())
            .put("models", JSONArray(models)).put("secrets", secrets).put("about", about))
        it.put("active", id)
    }

    suspend fun use(account: Account) = change { it.put("active", account.id) }

    suspend fun removeActive() = change {
        it.servers().remove(it.optString("active"))
        it.remove("active")
    }

    /** Each program keeps its own model for when it is used again. */
    suspend fun choose(model: ChatModel) = change {
        val server = it.servers().optJSONObject(it.optString("active")) ?: return@change
        server.put("model", model.slug)
        server.put("picked", (server.optJSONObject("picked") ?: JSONObject()).put(program(model.slug), model.slug))
    }

    /** The server's models now. If the chosen one is gone, the first like it is used: see [replacement]. */
    suspend fun offer(id: String, models: List<String>, about: JSONObject = JSONObject()) = change {
        val server = it.servers().optJSONObject(id) ?: return@change
        server.put("models", JSONArray(models)).put("about", about)
        server.put("model", replacement(server.getString("model"), models))
    }

    private suspend fun <T> saved(read: (JSONObject) -> T): T = withContext(Dispatchers.IO) {
        mutex.withLock { read(vault.read() ?: JSONObject().put("servers", JSONObject())) }
    }

    private suspend fun change(edit: (JSONObject) -> Unit) = saved { data ->
        edit(data)
        vault.write(data)
    }

    private fun JSONObject.servers(): JSONObject = getJSONObject("servers")
    private fun account(server: Server) = Account(server.id, server.about.optString("name").ifBlank { server.place }, server.place)

    private fun server(data: JSONObject): Server {
        val models = data.getJSONArray("models")
        return Server(data.getString("id"), data.getString("place"), data.getString("model"),
            (0 until models.length()).map(models::getString), data.getJSONObject("secrets"), data.optJSONObject("about") ?: JSONObject(),
            data.optJSONObject("picked") ?: JSONObject())
    }
}

/** [chosen], or if it is gone from [models], the first of the same program, such as `claude/…`. */
internal fun replacement(chosen: String, models: List<String>): String =
    if (chosen in models || models.isEmpty()) chosen
    else models.firstOrNull { program(it) == program(chosen) } ?: models.first()

/** What runs a model on a computer: `claude` for `claude/some-model`. */
internal fun program(slug: String) = slug.substringBefore('/', "")
