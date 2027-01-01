package io.github.noamcohen48.tap.companion.ui

import android.app.AlertDialog
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import io.github.noamcohen48.tap.companion.R
import io.github.noamcohen48.tap.companion.model.ChatModel
import io.github.noamcohen48.tap.companion.model.SavedChatGptAccount

/** The account and model Tap thinks with. */
class ProviderActivity : TapScreen() {
    private lateinit var current: LinearLayout
    private lateinit var status: TextView
    private var accounts = emptyList<SavedChatGptAccount>()
    private var account: SavedChatGptAccount? = null
    private var models = emptyList<ChatModel>()
    private var selected: ChatModel? = null
    private var busy = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        current = ui.column()
        status = message()
        val page = page()
        page.put(current, ui.dp(8))
        page.put(status)
        page.put(section(R.string.provider_unavailable))
        page.put(Group(ui).apply {
            unavailable(R.string.claude, R.drawable.brand_claude, 0xFFD97757.toInt(), R.string.claude_reason)
            unavailable(R.string.gemini, R.drawable.brand_gemini, 0xFF4A6FE0.toInt(), R.string.gemini_reason)
        }.view)
        show(page, toolbar(R.string.home_provider))
        attempt(status) { read(refresh = true) }
    }

    private fun Group.unavailable(name: Int, logo: Int, tile: Int, reason: Int) {
        val picture = ui.brand(logo, tile, ui.accent).apply { alpha = .75f }
        add(Row(ui, picture, getString(name), Row.End.NONE, iconSize = 36)).detail = getString(reason)
    }

    /** Shows what is saved first, then the account's current models. */
    private suspend fun read(refresh: Boolean) {
        account = runtime.chatGpt.activeAccount()
        accounts = runtime.chatGpt.savedAccounts()
        models = runtime.models.saved()
        selected = runtime.models.selected()
        draw()
        if (!refresh || account == null) return
        models = runtime.models.refresh()
        selected = runtime.models.selected()
        draw()
    }

    private fun draw() {
        current.removeAllViews()
        val group = Group(ui)
        val picture = ui.brand(R.drawable.brand_openai, ui.accent, ui.onAccent)
        val name = group.add(Row(ui, picture, getString(R.string.chatgpt), Row.End.NONE, iconSize = 36))
        val active = account
        current.put(group.view)
        if (active == null) {
            name.detail = getString(R.string.chatgpt_explain)
            val label = if (accounts.isEmpty()) R.string.continue_chatgpt else R.string.choose_account
            val button = ui.button(getString(label)) { if (accounts.isEmpty()) connect(null) else chooseAccount() }
            ui.enable(button, !busy)
            current.put(button, ui.dp(12))
            return
        }
        name.detail = active.email
        name.value = getString(R.string.provider_in_use)
        group.add(modelList())
        group.row(getString(R.string.switch_account)) { chooseAccount() }.enabled = !busy
        group.row(getString(R.string.disconnect_chatgpt), end = Row.End.NONE) { signOut() }.enabled = !busy
    }

    private fun modelList() = ui.column().apply {
        setPadding(0, ui.dp(10), 0, ui.dp(4))
        put(ui.text(getString(R.string.home_model), 14, ui.muted).apply { setPadding(ui.dp(16), 0, ui.dp(16), 0) })
        for (model in models.ifEmpty { listOfNotNull(selected) }) {
            put(Row(ui, null, model.name, Row.End.RADIO).apply {
                detail = model.description
                checked = model.slug == selected?.slug
                onClick { choose(model) }
            }.view)
        }
    }

    private fun choose(model: ChatModel) = attempt(status) {
        runtime.models.select(model)
        selected = model
        draw()
    }

    private fun chooseAccount() {
        val labels = accounts.map { it.label } + getString(R.string.add_chatgpt_account)
        AlertDialog.Builder(this).setTitle(R.string.chatgpt_accounts)
            .setItems(labels.toTypedArray()) { _, index -> connect(accounts.getOrNull(index)?.client) }.show()
    }

    private fun connect(client: String?) = change {
        signIn(client, status)
        read(refresh = true)
    }

    private fun signOut() = change {
        val revoked = runtime.chatGpt.signOut()
        read(refresh = false)
        status.say(getString(if (revoked) R.string.chatgpt_signed_out else R.string.chatgpt_revocation_unconfirmed))
    }

    private fun change(action: suspend () -> Unit) {
        busy = true
        status.say(null)
        draw()
        attempt(status, done = { busy = false; draw() }, action)
    }
}
