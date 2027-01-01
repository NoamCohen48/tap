package io.github.noamcohen48.tap.companion.ui

import android.graphics.drawable.Drawable
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import io.github.noamcohen48.tap.companion.AppAccess
import io.github.noamcohen48.tap.companion.InstalledApp
import io.github.noamcohen48.tap.companion.R
import io.github.noamcohen48.tap.companion.installedApps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Every launchable app with its own switch, and one switch for all of them. */
class AllowedAppsActivity : TapScreen() {
    private class Entry(val app: InstalledApp, val icon: Drawable)

    private var access = AppAccess.NONE
    private var entries = emptyList<Entry>()
    private var shown = emptyList<Entry>()
    private val list = Entries()
    private lateinit var all: Row
    private lateinit var status: TextView
    private lateinit var search: EditText

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        access = runtime.access.read()
        status = message()
        val top = ui.column().apply {
            setPadding(0, ui.dp(8), 0, ui.dp(14))
            put(Group(ui).apply {
                all = row(getString(R.string.apps_all), end = Row.End.SWITCH) {
                    change(if (access.allApps) AppAccess.NONE else AppAccess.ALL)
                }
            }.view)
            put(searchField(), ui.dp(14))
            put(status)
        }
        show(ListView(this).apply {
            addHeaderView(top, null, false)
            adapter = list
            divider = null
            dividerHeight = -ui.dp(1) // Neighbours share one line.
            setSelector(android.R.color.transparent)
            clipToPadding = false
            setPadding(ui.dp(20), 0, ui.dp(20), ui.dp(28))
            scrollBarStyle = View.SCROLLBARS_OUTSIDE_OVERLAY
        }, toolbar(R.string.apps_title), scrolls = false)
        change(access)
        status.say(getString(R.string.apps_loading))
        attempt(status) {
            entries = withContext(Dispatchers.IO) {
                installedApps(this@AllowedAppsActivity).map { Entry(it, packageManager.getApplicationIcon(it.packageName)) }
            }
            filter()
        }
    }

    private fun searchField() = ui.row().apply {
        background = ui.shape(ui.background, 14, ui.control)
        setPadding(ui.dp(14), 0, ui.dp(8), 0)
        put(ui.image(R.drawable.ic_search, ui.muted), width = ui.dp(20), height = ui.dp(20), end = ui.dp(8))
        search = EditText(this@AllowedAppsActivity).apply {
            id = R.id.app_search
            hint = getString(R.string.apps_search)
            background = null
            textSize = 16f
            minHeight = ui.dp(50)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setTextColor(ui.ink)
            setHintTextColor(ui.muted)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(text: CharSequence, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(text: CharSequence, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(text: Editable) = filter()
            })
        }
        put(search, width = 0, weight = 1f)
    }

    private fun filter() {
        val query = search.text.toString().trim()
        shown = entries.filter { it.app.name.contains(query, ignoreCase = true) }
        if (entries.isNotEmpty()) status.say(if (shown.isEmpty()) getString(R.string.apps_no_match, query) else null)
        list.notifyDataSetChanged()
    }

    private fun change(updated: AppAccess) {
        if (updated != access) runtime.access.save(updated)
        access = updated
        all.checked = access.allApps
        all.detail = if (access.allApps && access.excluded.isNotEmpty()) getString(R.string.apps_all_except, access.excluded.size)
            else getString(R.string.apps_all_help)
        list.notifyDataSetChanged()
    }

    private inner class Entries : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, reused: View?, parent: ViewGroup): View {
            val entry = shown[position]
            val row = reused?.tag as? Row ?: Row(ui, ui.image(0), "", Row.End.SWITCH, iconSize = 36).apply { view.tag = this }
            val name = entry.app.packageName
            row.title = entry.app.name
            row.icon?.setImageDrawable(entry.icon)
            row.checked = access.allows(name)
            row.onClick { change(access.with(name, !access.allows(name))) }
            row.view.background = ui.pressable(ui.edge(position == 0, position == shown.lastIndex))
            return row.view
        }
    }
}
