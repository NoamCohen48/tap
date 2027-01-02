package io.github.noamcohen48.tap.companion.ui

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import io.github.noamcohen48.tap.companion.R
import io.github.noamcohen48.tap.companion.model.ChatModel
import io.github.noamcohen48.tap.companion.model.ModelProvider
import io.github.noamcohen48.tap.companion.model.ModelProvider.Account

/** The provider, account and model Tap thinks with. */
class ProviderActivity : TapScreen() {
    private class State(
        val provider: ModelProvider, val account: Account?, val accounts: List<Account>,
        val models: List<ChatModel>, val model: ChatModel,
    )

    private lateinit var available: LinearLayout
    private lateinit var status: TextView
    private var states = emptyList<State>()
    private var busy = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        available = ui.column()
        status = message()
        val page = page()
        page.put(available)
        page.put(status)
        page.put(section(R.string.provider_unavailable))
        page.put(Group(ui).apply {
            unavailable(R.string.claude, R.drawable.brand_claude, 0xFFD97757.toInt(), R.string.claude_reason)
            unavailable(R.string.gemini, R.drawable.brand_gemini, 0xFF4A6FE0.toInt(), R.string.gemini_reason)
        }.view)
        show(page, toolbar(R.string.home_provider))
    }

    override fun onResume() {
        super.onResume()
        attempt(status) { read(refresh = true) }
    }

    private fun Group.unavailable(name: Int, logo: Int, tile: Int, reason: Int) {
        val picture = ui.brand(logo, tile, ui.accent).apply { alpha = .75f }
        add(Row(ui, picture, getString(name), Row.End.NONE, iconSize = 36)).detail = getString(reason)
    }

    /** Shows what is saved first, then the current models of the account in use. */
    private suspend fun read(refresh: Boolean) {
        states = runtime.providers.all.map { State(it, it.account(), it.accounts(), it.models(), it.model()) }
        draw()
        val current = runtime.providers.current
        if (!refresh || current.account() == null) return
        current.refreshModels()
        read(refresh = false)
    }

    private fun draw() {
        available.removeAllViews()
        for (state in states) draw(state)
    }

    private fun draw(state: State) {
        val provider = state.provider
        val brand = provider.brand
        val group = Group(ui)
        val picture = ui.brand(brand.logo, brand.tile, brand.mark)
        val name = group.add(Row(ui, picture, brand.name, Row.End.NONE, iconSize = 36))
        available.put(group.view, ui.dp(8))
        if (state.account == null) {
            name.detail = getString(brand.note)
            val label = when {
                state.accounts.isNotEmpty() -> getString(if (provider.fields.isEmpty()) R.string.choose_account else R.string.choose_server)
                provider.fields.isNotEmpty() -> getString(R.string.provider_set_up)
                else -> getString(R.string.provider_continue, brand.name)
            }
            val button = ui.button(label, filled = provider.fields.isEmpty()) { if (state.accounts.isEmpty()) connect(provider, null) else chooseAccount(state) }
            ui.enable(button, !busy)
            available.put(button, ui.dp(12))
            return
        }
        name.detail = state.account.email
        if (provider === runtime.providers.current) {
            name.value = getString(R.string.provider_in_use)
            group.add(modelList(state))
        } else group.row(getString(R.string.provider_use, brand.name), end = Row.End.NONE) { use(provider) }.enabled = !busy
        group.row(getString(if (provider.fields.isEmpty()) R.string.switch_account else R.string.switch_server)) { chooseAccount(state) }.enabled = !busy
        group.row(getString(if (provider.fields.isEmpty()) R.string.provider_sign_out else R.string.provider_remove), end = Row.End.NONE) { signOut(provider) }.enabled = !busy
    }

    private fun modelList(state: State) = ui.column().apply {
        setPadding(0, ui.dp(10), 0, ui.dp(4))
        put(ui.text(getString(R.string.home_model), 14, ui.muted).apply { setPadding(ui.dp(16), 0, ui.dp(16), 0) })
        for (model in state.models.ifEmpty { listOf(state.model) }) {
            put(Row(ui, null, model.name, Row.End.RADIO).apply {
                detail = model.description
                checked = model.slug == state.model.slug
                onClick { choose(state.provider, model) }
            }.view)
        }
    }

    private fun choose(provider: ModelProvider, model: ChatModel) = attempt(status) {
        provider.choose(model)
        read(refresh = false)
    }

    private fun chooseAccount(state: State) {
        val labels = state.accounts.map { it.label } + getString(if (state.provider.fields.isEmpty()) R.string.add_account else R.string.add_server)
        AlertDialog.Builder(this).setTitle(state.provider.brand.name)
            .setItems(labels.toTypedArray()) { _, index -> connect(state.provider, state.accounts.getOrNull(index)) }.show()
    }

    private fun use(provider: ModelProvider) = change {
        runtime.providers.use(provider)
        read(refresh = true)
    }

    private fun connect(provider: ModelProvider, account: Account?) {
        if (account == null && provider.fields.isNotEmpty()) {
            startActivity(Intent(this, ConnectActivity::class.java).putExtra(ConnectActivity.PROVIDER, provider.id))
        } else change {
            signIn(provider, account, status)
            read(refresh = true)
        }
    }

    private fun signOut(provider: ModelProvider) = change {
        val confirmed = provider.signOut()
        read(refresh = false)
        if (provider.fields.isEmpty()) status.say(if (confirmed) getString(R.string.provider_signed_out_of, provider.brand.name)
            else getString(R.string.provider_sign_out_unconfirmed, provider.brand.company))
    }

    private fun change(action: suspend () -> Unit) {
        busy = true
        status.say(null)
        draw()
        attempt(status, done = { busy = false; draw() }, action)
    }
}
