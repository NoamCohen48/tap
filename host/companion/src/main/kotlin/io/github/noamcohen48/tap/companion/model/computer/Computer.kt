package io.github.noamcohen48.tap.companion.model.computer

import android.content.Context
import android.net.Uri
import android.os.Build
import io.github.noamcohen48.tap.companion.R
import io.github.noamcohen48.tap.companion.model.ChatModel
import io.github.noamcohen48.tap.companion.model.ModelProvider
import io.github.noamcohen48.tap.companion.model.ModelProvider.Account
import io.github.noamcohen48.tap.companion.model.ModelProvider.Field
import io.github.noamcohen48.tap.companion.model.ModelTool
import io.github.noamcohen48.tap.companion.model.SavedServers
import io.github.noamcohen48.tap.companion.model.program
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** Codex or Claude on the person's own computer, through `tap-companion`. */
internal class Computer(context: Context) : ModelProvider {
    private val computers = SavedServers(context, "computers", "tap-computer-vault-v1")

    override val id = "computer"
    override val brand = ModelProvider.Brand(
        context.getString(R.string.tab_remote), context.getString(R.string.computer_company), R.string.computer_explain,
        R.drawable.ic_computer, context.getColor(R.color.tap_control), context.getColor(R.color.tap_ink),
    )
    override val fields = listOf(
        Field(ADDRESS, R.string.custom_address, R.string.computer_address_hint),
        Field(CODE, R.string.computer_code, R.string.computer_code_hint),
    )

    override suspend fun account(): Account? = computers.account()
    override suspend fun accounts(): List<Account> = computers.accounts()

    override suspend fun signIn(account: Account?, typed: Map<String, String>, openBrowser: (Uri) -> Unit) {
        if (account != null) return computers.use(account)
        val address = ComputerLink.address(typed[ADDRESS].orEmpty())
        withContext(Dispatchers.IO) {
            val (key, certificate) = ComputerLink.pair(address, typed[CODE].orEmpty(), Build.MODEL)
            val offer = ComputerLink(address.toString(), key, certificate).offer()
            val place = address.host + if (address.port == ComputerLink.PORT) "" else ":${address.port}"
            computers.add(place, offer.models, JSONObject().put(ADDRESS, address.toString()).put(KEY, key).put(CERTIFICATE, certificate), offer.about, same = CERTIFICATE)
        }
    }

    /** The computer forgets the phone too, if it can be reached; else `tap-companion phones remove` does it there. */
    override suspend fun signOut(): Boolean {
        val computer = computers.active()
        computers.removeActive()
        if (computer != null) withContext(Dispatchers.IO) { withTimeoutOrNull(GOODBYE) { runCatching { open(computer).leave() } } }
        return true
    }

    override suspend fun models(): List<ChatModel> = computers.active()?.run { models.map { ComputerOffer.model(it, about) } }.orEmpty()
    override suspend fun missing(): Map<String, String> = computers.active()?.let { ComputerOffer.missing(it.about) }.orEmpty()

    override suspend fun refreshModels(): List<ChatModel> {
        val computer = computers.active() ?: return emptyList()
        val offer = withContext(Dispatchers.IO) { open(computer).offer() }
        computers.offer(computer.id, offer.models, offer.about)
        return models()
    }

    override suspend fun model(): ChatModel = computers.active().let { ComputerOffer.model(it?.model.orEmpty(), it?.about ?: JSONObject()) }
    override suspend fun choose(model: ChatModel) = computers.choose(model)

    override suspend fun favorites(): List<ChatModel> {
        val computer = computers.active() ?: return emptyList()
        return models().groupBy { program(it.slug) }.map { (program, models) ->
            models.firstOrNull { it.slug == computer.model } ?: models.firstOrNull { it.slug == computer.picked.optString(program) } ?: models.first()
        }
    }

    override suspend fun converse(instructions: String, tools: List<ModelTool>): ComputerConversation {
        val computer = checkNotNull(computers.active()) { "Connect your computer first." }
        return ComputerConversation(open(computer), computer.model, instructions, tools)
    }

    private fun open(computer: SavedServers.Server) =
        computer.secrets.run { ComputerLink(getString(ADDRESS), getString(KEY), getString(CERTIFICATE)) }

    private companion object {
        const val GOODBYE = 3_000L
        const val ADDRESS = "address"
        const val CODE = "code"
        const val KEY = "key"
        const val CERTIFICATE = "certificate"
    }
}
