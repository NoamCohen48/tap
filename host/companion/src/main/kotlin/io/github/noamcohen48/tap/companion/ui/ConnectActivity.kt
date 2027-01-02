package io.github.noamcohen48.tap.companion.ui

import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import io.github.noamcohen48.tap.companion.R
import io.github.noamcohen48.tap.companion.model.ModelProvider.Field

/** Asks for what a provider needs typed, such as an address and a key. */
class ConnectActivity : TapScreen() {
    private val provider by lazy { runtime.providers.all.first { it.id == intent.getStringExtra(PROVIDER) } }
    private val inputs = mutableMapOf<String, EditText>()
    private lateinit var status: TextView
    private lateinit var button: Button

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val page = page()
        page.put(ui.title(provider.brand.name), ui.dp(12))
        page.put(ui.text(getString(provider.brand.note), color = ui.muted), ui.dp(8))
        for (field in provider.fields) page.put(input(field), ui.dp(20))
        status = message()
        page.put(status)
        button = ui.button(getString(R.string.provider_connect)) { connect() }
        show(page, toolbar(R.string.home_provider), footer(button))
    }

    private fun input(field: Field) = ui.column().apply {
        val name = ui.text(getString(field.label), 15, weight = 500)
        put(name)
        val edit = EditText(context).apply {
            id = View.generateViewId()
            hint = getString(field.hint)
            background = ui.shape(ui.surface, 14, ui.control)
            textSize = 16f
            minHeight = ui.dp(52)
            setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                if (field.secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_VARIATION_URI
            typeface = name.typeface // A password field brings its own.
            isSaveEnabled = !field.secret
            setTextColor(ui.ink)
            setHintTextColor(ui.muted)
        }
        name.labelFor = edit.id
        inputs[field.id] = edit
        put(edit, ui.dp(8))
    }

    private fun connect() {
        val empty = provider.fields.firstOrNull { it.required && inputs.getValue(it.id).text.isBlank() }
        if (empty != null) {
            inputs.getValue(empty.id).requestFocus()
            return status.fail(getString(R.string.provider_field_empty, getString(empty.label)))
        }
        ui.enable(button, false)
        status.say(getString(R.string.provider_checking))
        attempt(status, done = { ui.enable(button, true) }) {
            provider.signIn(null, inputs.mapValues { it.value.text.toString() }) {}
            runtime.providers.use(provider)
            finish()
        }
    }

    internal companion object {
        const val PROVIDER = "provider"
    }
}
