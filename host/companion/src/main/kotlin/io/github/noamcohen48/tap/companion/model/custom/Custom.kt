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
import io.github.noamcohen48.tap.companion.model.SavedServers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Servers the person adds by address and key. */
internal class Custom(context: Context) : ModelProvider {
    private val servers = SavedServers(context, "custom-servers", "tap-custom-vault-v1")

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

    override suspend fun account(): Account? = servers.account()
    override suspend fun accounts(): List<Account> = servers.accounts()

    /** Adds the server once it answered, so a typing mistake shows at once. */
    override suspend fun signIn(account: Account?, typed: Map<String, String>, openBrowser: (Uri) -> Unit) {
        if (account != null) return servers.use(account)
        val address = serverAddress(typed[ADDRESS].orEmpty())
        val key = typed[KEY].orEmpty().trim()
        val named = typed[MODEL].orEmpty().trim()
        check(key.all { it in '!'..'~' }) { "The API key has characters that keys do not have. Copy it again." }
        val offered = try {
            withContext(Dispatchers.IO) { CustomServer(address.toString(), key).models() }
        } catch (failure: ProviderFailure) {
            // Not every server lists its models, and a named one needs no list.
            if (named.isEmpty() || failure.cause != null) throw failure else emptyList()
        }
        check(named.isNotEmpty() || offered.isNotEmpty()) { "The server does not list its models. Enter the name of one." }
        val place = address.host + if (address.port in listOf(80, 443)) "" else ":${address.port}"
        servers.add(place, withNamed(offered, named), JSONObject().put(ADDRESS, address.toString()).put(KEY, key).put(MODEL, named))
    }

    /** Removes the server. There is no session elsewhere to end. */
    override suspend fun signOut(): Boolean {
        servers.removeActive()
        return true
    }

    override suspend fun models(): List<ChatModel> = servers.active()?.models.orEmpty().map(::model)

    override suspend fun refreshModels(): List<ChatModel> {
        val server = servers.active() ?: return emptyList()
        val offered = withContext(Dispatchers.IO) { open(server).models() }
        servers.offer(server.id, withNamed(offered, server.secrets.getString(MODEL)))
        return models()
    }

    override suspend fun model(): ChatModel = model(servers.active()?.model.orEmpty())
    override suspend fun choose(model: ChatModel) = servers.choose(model)

    override suspend fun converse(instructions: String, tools: List<ModelTool>): CustomConversation {
        val server = checkNotNull(servers.active()) { "Set up your own provider first." }
        return CustomConversation(open(server), server.model, instructions, tools)
    }

    private fun open(server: SavedServers.Server) = CustomServer(server.secrets.getString(ADDRESS), server.secrets.getString(KEY))
    private fun model(slug: String) = ChatModel(slug, slug.removePrefix("models/"))
    private fun withNamed(offered: List<ChatModel>, named: String) =
        (listOf(named).filter { it.isNotEmpty() } + offered.map { it.slug }).distinct()

    private companion object {
        const val ADDRESS = "address"
        const val KEY = "key"
        const val MODEL = "model"
    }
}
