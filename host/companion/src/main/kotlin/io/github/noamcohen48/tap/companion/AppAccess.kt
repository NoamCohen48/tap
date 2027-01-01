package io.github.noamcohen48.tap.companion

import android.content.Context

internal data class AppAccess(val allApps: Boolean, val packages: Set<String>) {
    val granted: Boolean get() = allApps || packages.isNotEmpty()
}

/** App access is explicit and shared by typed and hands-free requests. */
internal class AppAccessSettings(context: Context) {
    private val preferences = context.getSharedPreferences("assistant_access", Context.MODE_PRIVATE)

    fun read() = AppAccess(
        preferences.getBoolean("all_apps", false),
        preferences.getStringSet("packages", emptySet()).orEmpty().toSet(),
    )

    fun save(access: AppAccess) {
        preferences.edit().putBoolean("all_apps", access.allApps)
            .putStringSet("packages", access.packages).apply()
    }
}
