package io.github.noamcohen48.tap.companion.model.custom

import android.content.Context
import android.net.Uri
import io.github.noamcohen48.tap.companion.R
import io.github.noamcohen48.tap.companion.model.ChatModel
import io.github.noamcohen48.tap.companion.model.ModelProvider
import io.github.noamcohen48.tap.companion.model.ModelProvider.Account
import io.github.noamcohen48.tap.companion.model.ModelProvider.Field
import io.github.noamcohen48.tap.companion.model.ModelTool
import io.github.noamcohen48.tap.companion.model.ProviderFailure
import io.github.noamcohen48.tap.companion.model.Vault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Servers the person adds by address and key. An account is one server. */
internal class Custom(context: Context) : ModelProvider {
    private val vault = Vault(context, "custom-servers", "tap-custom-vault-v1")
    private val mutex = Mutex()

    override val id = "custom"
    override val brand = ModelProvider.Brand(
        context.getString(R.string.custom), context.getString(R.string.custom_company), R.string.custom_explain,
        R.drawable.ic_model, context.getColor(R.color.tap_control), context.getColor(R.color.tap_ink),
    )
    override val fields = listOf(
        Field(ADDRESS, R.string.custom_address, R.string.custom_address_hint),
        Field(KEY, R.string.custom_key, R.string.custom_key_hint, secret = true, required = false),
        Field(MODEL, R.string.custom_model, R.string.custom_model_hint, required = false),
    )

    override suspend fun account(): Account? = saved { it.active()?.let(::account) }

    override suspend fun accounts(): List<Account> = saved { data ->
        data.servers().let { servers -> servers.keys().asSequence().map { account(servers.getJSONObject(it)) }.sortedBy { it.label }.toList() }
    }

    /** Adds the server once it answered, so a typing mistake shows at once. */
    override suspend fun signIn(account: Account?, typed: Map<String, String>, openBrowser: (Uri) -> Unit) {
        if (account != null) return change { it.put("active", account.id) }
        val address = serverAddress(typed[ADDRESS].orEmpty()).toString()
        val key = typed[KEY].orEmpty().trim()
        val named = typed[MODEL].orEmpty().trim()
        check(key.all { it in '!'..'~' }) { "The API key has characters that keys do not have. Copy it again." }
        val offered = try {
            withContext(Dispatchers.IO) { CustomServer(address, key).models() }
        } catch (failure: ProviderFailure) {
            // Not every server lists its models, and a named one needs no list.
            if (named.isEmpty() || failure.cause != null) throw failure else emptyList()
        }
        check(named.isNotEmpty() || offered.isNotEmpty()) { "The server does not list its models. Enter the name of one." }
        val server = JSONObject().put("id", UUID.randomUUID().toString()).put("address", address).put("key", key)
            .put("model", named.ifEmpty { offered.first().slug }).put("named", named).put("models", encode(offered, named))
        change {
            it.servers().put(server.getString("id"), server)
            it.put("active", server.getString("id"))
        }
    }

    /** Removes the server. There is no session elsewhere to end. */
    override suspend fun signOut(): Boolean {
        change { data ->
            data.servers().remove(data.optString("active"))
            data.remove("active")
        }
        return true
    }

    override suspend fun models(): List<ChatModel> = saved { it.active()?.let(::models).orEmpty() }

    override suspend fun refreshModels(): List<ChatModel> {
        val server = saved { it.active() } ?: return emptyList()
        val offered = withContext(Dispatchers.IO) { server.open().models() }
        change { data ->
            data.servers().optJSONObject(server.getString("id"))?.put("models", encode(offered, server.getString("named")))
        }
        return models()
    }

    override suspend fun model(): ChatModel = saved { data ->
        val server = data.active()
        val slug = server?.getString("model").orEmpty()
        server?.let(::models)?.firstOrNull { it.slug == slug } ?: ChatModel(slug, slug)
    }

    override suspend fun choose(model: ChatModel) = change { it.active()?.put("model", model.slug) }

    override suspend fun converse(instructions: String, tools: List<ModelTool>): CustomConversation {
        val server = checkNotNull(saved { it.active() }) { "Set up your own provider first." }
        return CustomConversation(server.open(), server.getString("model"), instructions, tools)
    }

    private suspend fun <T> saved(read: (JSONObject) -> T): T = withContext(Dispatchers.IO) { mutex.withLock { read(load()) } }

    private suspend fun change(edit: (JSONObject) -> Unit) = saved { data ->
        edit(data)
        vault.write(data)
    }

    private fun load() = vault.read() ?: JSONObject().put("servers", JSONObject())
    private fun JSONObject.servers(): JSONObject = getJSONObject("servers")
    private fun JSONObject.active(): JSONObject? = servers().optJSONObject(optString("active"))
    private fun JSONObject.open() = CustomServer(getString("address"), getString("key"))

    private fun account(server: JSONObject): Account {
        val address = server.getString("address").toHttpUrl()
        val place = address.host + if (address.port in listOf(80, 443)) "" else ":${address.port}"
        return Account(server.getString("id"), place, place)
    }

    private fun models(server: JSONObject): List<ChatModel> =
        server.getJSONArray("models").let { all -> (0 until all.length()).map { ChatModel(all.getString(it), all.getString(it).removePrefix("models/")) } }

    private fun encode(offered: List<ChatModel>, named: String) =
        JSONArray((listOf(named).filter { it.isNotEmpty() } + offered.map { it.slug }).distinct())

    private companion object {
        const val ADDRESS = "address"
        const val KEY = "key"
        const val MODEL = "model"
    }
}
