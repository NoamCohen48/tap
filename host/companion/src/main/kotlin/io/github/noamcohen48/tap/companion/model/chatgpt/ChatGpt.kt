package io.github.noamcohen48.tap.companion.model.chatgpt

import android.content.Context
import android.net.Uri
import io.github.noamcohen48.tap.companion.R
import io.github.noamcohen48.tap.companion.model.ChatModel
import io.github.noamcohen48.tap.companion.model.ModelProvider
import io.github.noamcohen48.tap.companion.model.ModelProvider.Account
import io.github.noamcohen48.tap.companion.model.ModelTool

/** ChatGPT on the person's own plan, through OpenAI's sign-in for other apps. */
internal class ChatGpt(context: Context) : ModelProvider {
    private val session = ChatGptAccount(context)
    private val catalog = ChatGptModels(context, session)

    override val id = "chatgpt"
    override val brand = ModelProvider.Brand("ChatGPT", "OpenAI", R.string.chatgpt_explain, R.drawable.brand_openai, 0xFFFFFFFF.toInt(), 0xFF000000.toInt())

    override suspend fun account(): Account? = session.activeAccount()
    override suspend fun accounts(): List<Account> = session.savedAccounts()
    override suspend fun signIn(account: Account?, typed: Map<String, String>, openBrowser: (Uri) -> Unit) = session.signIn(account?.id, openBrowser)
    override suspend fun signOut(): Boolean = session.signOut()

    override suspend fun models(): List<ChatModel> = catalog.saved()
    override suspend fun refreshModels(): List<ChatModel> = catalog.refresh()
    override suspend fun model(): ChatModel = catalog.selected()
    override suspend fun choose(model: ChatModel) = catalog.select(model)

    override suspend fun converse(instructions: String, tools: List<ModelTool>) =
        ChatGptConversation(session::accessToken, model().slug, instructions, tools)
}
