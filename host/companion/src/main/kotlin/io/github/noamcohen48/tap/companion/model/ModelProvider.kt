package io.github.noamcohen48.tap.companion.model

import android.net.Uri
import org.json.JSONObject

/**
 * A service Tap can think with: an account, the models it offers, and conversations with them.
 *
 * To add one, implement this and [ModelConversation], and list it in [ModelProviders].
 * Failures are [ProviderFailure]s, whose message is shown and read out.
 */
internal interface ModelProvider {
    /** Kept in settings and the log, so it never changes. */
    val id: String
    val brand: Brand

    /** The account in use, or null while signed out. */
    suspend fun account(): Account?

    /** All accounts ever signed in here, including those that are signed out. */
    suspend fun accounts(): List<Account>

    /** What the person types to add an account. Empty when the browser is enough. */
    val fields: List<Field> get() = emptyList()

    /**
     * Puts [account] in use, or a new one when null, from what was [typed] into [fields] by their id.
     * Opens the browser only when the person has to approve.
     */
    suspend fun signIn(account: Account?, typed: Map<String, String> = emptyMap(), openBrowser: (Uri) -> Unit)

    /** Forgets the session on this phone. False when the service did not confirm that it ended too. */
    suspend fun signOut(): Boolean

    /** The account's models as last read, without the network. */
    suspend fun models(): List<ChatModel>

    suspend fun refreshModels(): List<ChatModel>

    /** Groups of models that cannot be used now, each with the reason and what to do. As last read. */
    suspend fun missing(): Map<String, String> = emptyMap()

    /** The model in use. There is always one. */
    suspend fun model(): ChatModel

    suspend fun choose(model: ChatModel)

    /** The model to use for each group of [models]: the last one chosen there, or its first. */
    suspend fun favorites(): List<ChatModel> = listOf(model())

    /** Starts an empty conversation with the account and model in use. */
    suspend fun converse(instructions: String, tools: List<ModelTool>): ModelConversation

    /** [company] is who receives the requests. [note] says what it runs on. [tile] and [mark] are the colors of the [logo]. */
    data class Brand(val name: String, val company: String, val note: Int, val logo: Int, val tile: Int, val mark: Int)

    data class Field(val id: String, val label: Int, val hint: Int, val secret: Boolean = false, val required: Boolean = true)

    data class Account(val id: String, val label: String, val email: String)
}

/** One conversation in the service's own format. What a service needs back, such as its reasoning, stays in here. */
internal interface ModelConversation {
    fun hear(said: String)

    /** Keeps the connection open during [work]. */
    suspend fun <T> connected(work: suspend () -> T): T

    /** Asks for the next step. Adds nothing, so it can be cancelled and asked again. */
    suspend fun next(): ModelStep

    /** Makes a step from [next] part of the conversation. Each of its calls then needs an [answer]. */
    fun keep(step: ModelStep)

    fun answer(call: ModelCall, result: JSONObject)
}

/** What the model said and wants done. Services add what they need to keep it. */
internal open class ModelStep(val text: String, val calls: List<ModelCall>)

/** [arguments] is JSON as the model wrote it, so it may not parse. */
internal data class ModelCall(val id: String, val name: String, val arguments: String)

/** [parameters] is a JSON Schema in which every field is required and no others are allowed. */
internal data class ModelTool(val name: String, val description: String, val parameters: Map<String, Any>)

/** [group] is a heading over models that belong together. */
internal data class ChatModel(val slug: String, val name: String, val description: String = "", val group: String = "")

/** The service could not be used. The message is for the person. */
internal class ProviderFailure(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)
