package io.github.noamcohen48.tap.companion.ui

import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import io.github.noamcohen48.tap.companion.R
import io.github.noamcohen48.tap.companion.model.ChatModel
import io.github.noamcohen48.tap.companion.model.ModelProvider
import io.github.noamcohen48.tap.companion.model.ModelProvider.Account

/** What Tap thinks with. First how it is reached, in tabs, then which service and model. */
class ProviderActivity : TapScreen() {
    /** One provider as last read, so that drawing needs no waiting. */
    internal class State(
        val provider: ModelProvider, val account: Account?, val accounts: List<Account>,
        val models: List<ChatModel>, val model: ChatModel, val favorites: List<ChatModel>, val missing: Map<String, String>,
    )

    private class Tab(val provider: String, val name: Int, val note: Int)

    private val tabs = listOf(
        Tab("chatgpt", R.string.tab_direct, R.string.tab_direct_note),
        Tab("computer", R.string.tab_remote, R.string.tab_remote_note),
        Tab("custom", R.string.tab_custom, R.string.custom_explain),
    )
    private lateinit var choice: Segments
    private lateinit var note: TextView
    private lateinit var body: LinearLayout
    private lateinit var status: TextView
    private var states = emptyMap<String, State>()
    internal var busy = false
        private set
    private val shown get() = states[tabs[choice.selected].provider]

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        choice = Segments(ui, tabs.map { getString(it.name) }) { open() }
        choice.selected = state?.getInt(TAB) ?: tabs.indexOfFirst { it.provider == runtime.providers.current.id }.coerceAtLeast(0)
        note = ui.text(size = 15, color = ui.muted).apply { setPadding(ui.dp(4), ui.dp(16), ui.dp(4), ui.dp(4)) }
        body = ui.column()
        status = message()
        val page = page()
        page.put(choice.view, ui.dp(8))
        page.put(note)
        page.put(body)
        page.put(status)
        show(page, toolbar(R.string.home_provider))
    }

    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        state.putInt(TAB, choice.selected)
    }

    override fun onResume() {
        super.onResume()
        open()
    }

    /** Shows what is saved first, then what the service offers now. */
    private fun open() {
        status.say(null)
        draw()
        val tab = choice.selected
        attempt(status) {
            read()
            val state = shown?.takeIf { it.account != null } ?: return@attempt
            try {
                state.provider.refreshModels()
            } catch (failure: IllegalStateException) {
                if (tab == choice.selected) throw failure else return@attempt
            }
            read()
        }
    }

    private suspend fun read() {
        states = runtime.providers.all.associate {
            it.id to State(it, it.account(), it.accounts(), it.models(), it.model(), it.favorites(), it.missing())
        }
        draw()
    }

    private fun draw() {
        val tab = tabs[choice.selected]
        note.text = getString(tab.note)
        body.removeAllViews()
        val state = shown ?: return
        if (tab.provider == "computer") remote(state) else card(state)
        if (tab.provider == "chatgpt") body.put(Group(ui).apply {
            unavailable(R.string.claude, R.drawable.brand_claude, CLAUDE, R.string.claude_reason)
            unavailable(R.string.gemini, R.drawable.brand_gemini, 0xFF4A6FE0.toInt(), R.string.gemini_reason)
        }.view, ui.dp(12))
    }

    private fun Group.unavailable(name: Int, logo: Int, tile: Int, reason: Int) {
        add(Row(ui, ui.brand(logo, tile, ui.accent), getString(name), Row.End.NONE, iconSize = 36)).apply {
            detail = getString(reason)
            enabled = false
        }
    }

    /** A service or server of its own: the account, and its model. */
    private fun card(state: State) {
        val provider = state.provider
        val brand = provider.brand
        val group = Group(ui)
        val name = group.add(Row(ui, ui.brand(brand.logo, brand.tile, brand.mark), brand.name, Row.End.NONE, iconSize = 36))
        body.put(group.view, ui.dp(12))
        if (state.account == null) {
            name.detail = if (provider.fields.isEmpty()) getString(brand.note) else getString(R.string.server_none)
            val label = when {
                state.accounts.isNotEmpty() -> getString(words(provider).choose)
                provider.fields.isNotEmpty() -> getString(R.string.provider_set_up)
                else -> getString(R.string.provider_continue, brand.name)
            }
            val button = ui.button(label) { if (state.accounts.isEmpty()) connect(provider, null) else chooseAccount(state) }
            ui.enable(button, !busy)
            return body.put(button, ui.dp(12))
        }
        name.detail = state.account.label
        if (provider === runtime.providers.current) name.value = getString(R.string.provider_in_use)
        else group.row(getString(R.string.provider_use, brand.name), end = Row.End.NONE) { use(provider, state.model) }.enabled = !busy
        group.row(getString(R.string.home_model)) { chooseModel(state, "") }.apply { value = state.model.name }.enabled = !busy
        group.row(getString(words(provider).one)) { chooseAccount(state) }.enabled = !busy
    }

    /** The computer that is paired, and a card for each program it can use. */
    private fun remote(state: State) {
        if (state.accounts.isEmpty()) {
            body.put(ui.button(getString(R.string.remote_guide), filled = false) { remoteGuide() }, ui.dp(16))
            return body.put(ui.button(getString(R.string.remote_pair)) { connect(state.provider, null) }, ui.dp(10))
        }
        body.put(Group(ui).apply {
            val brand = state.provider.brand
            add(Row(ui, ui.image(brand.logo, ui.muted), state.account?.label ?: getString(R.string.choose_remote), Row.End.CHEVRON)).apply {
                detail = state.account?.email.orEmpty().takeIf { it != state.account?.label }.orEmpty()
                value = getString(R.string.remote_manage)
                onClick { chooseAccount(state) }
            }.enabled = !busy
        }.view, ui.dp(12))
        if (state.account == null) return
        val inUse = state.provider === runtime.providers.current
        for (model in state.favorites) body.put(Group(ui).apply {
            val name = model.group.ifEmpty { state.provider.brand.name }
            add(Row(ui, program(name), name, Row.End.RADIO, iconSize = 36)).apply {
                checked = inUse && model.slug == state.model.slug
                onClick { use(state.provider, model) }
            }.enabled = !busy
            row(getString(R.string.home_model)) { chooseModel(state, model.group) }.apply { value = model.name }.enabled = !busy
        }.view, ui.dp(12))
        for ((name, reason) in state.missing) body.put(Group(ui).apply {
            add(Row(ui, program(name).apply { alpha = .5f }, name, Row.End.NONE, iconSize = 36)).detail = reason
        }.view, ui.dp(12))
    }

    private fun program(name: String) = when (name) {
        "Codex" -> runtime.providers.all.first { it.id == "chatgpt" }.brand.let { ui.brand(it.logo, it.tile, it.mark) }
        "Claude" -> ui.brand(R.drawable.brand_claude, CLAUDE, ui.accent)
        else -> ui.brand(R.drawable.ic_model, ui.control, ui.ink)
    }

    private fun chooseModel(state: State, group: String) {
        val marked = state.favorites.firstOrNull { it.group == group } ?: state.model
        Sheet(this, group.ifEmpty { getString(R.string.home_model) }).apply {
            for (model in state.models.filter { it.group == group }.ifEmpty { listOf(marked) })
                choice(model.name, model.description, model.slug == marked.slug) { use(state.provider, model) }
        }.show()
    }

    private class Words(val one: Int, val title: Int, val choose: Int, val add: Int, val remove: Int)

    private fun words(provider: ModelProvider) = when (provider.id) {
        "chatgpt" -> Words(R.string.account, R.string.accounts, R.string.choose_account, R.string.add_account, R.string.sign_out_of)
        "computer" -> Words(R.string.tab_remote, R.string.remotes, R.string.choose_remote, R.string.add_remote, R.string.remove_one)
        else -> Words(R.string.server, R.string.servers, R.string.choose_server, R.string.add_server, R.string.remove_one)
    }

    /** One tap uses another account or computer. The one in use can be removed. */
    private fun chooseAccount(state: State) {
        val (provider, words) = state.provider to words(state.provider)
        Sheet(this, getString(words.title)).apply {
            for (account in state.accounts) choice(account.label, if (account.email == account.label) "" else account.email, account.id == state.account?.id) {
                if (account.id != state.account?.id) connect(provider, account)
            }
            action(getString(words.add), R.drawable.ic_add) { connect(provider, null) }
            state.account?.let { action(getString(words.remove, it.label), R.drawable.ic_close, ui.error) { signOut(provider) } }
        }.show()
    }

    private fun use(provider: ModelProvider, model: ChatModel) = change {
        provider.choose(model)
        runtime.providers.use(provider)
        read()
    }

    private fun connect(provider: ModelProvider, account: Account?) {
        if (account == null && provider.fields.isNotEmpty()) {
            startActivity(Intent(this, ConnectActivity::class.java).putExtra(ConnectActivity.PROVIDER, provider.id))
        } else change {
            signIn(provider, account, status)
            read()
            provider.refreshModels()
            read()
        }
    }

    private fun signOut(provider: ModelProvider) = change {
        val confirmed = provider.signOut()
        read()
        if (provider.fields.isEmpty()) status.say(if (confirmed) getString(R.string.provider_signed_out_of, provider.brand.name)
            else getString(R.string.provider_sign_out_unconfirmed, provider.brand.company))
    }

    private fun change(action: suspend () -> Unit) {
        busy = true
        status.say(null)
        draw()
        attempt(status, done = { busy = false; draw() }, action)
    }

    private companion object {
        const val TAB = "tab"
        const val CLAUDE = 0xFFD97757.toInt()
    }
}
