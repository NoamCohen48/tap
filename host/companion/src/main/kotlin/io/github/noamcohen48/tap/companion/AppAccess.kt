package io.github.noamcohen48.tap.companion

import android.content.Context

/**
 * The apps Tap may control. With [allApps], every launchable app except [excluded], so an app
 * installed later is included; otherwise only [packages].
 */
internal data class AppAccess(
    val allApps: Boolean,
    val packages: Set<String> = emptySet(),
    val excluded: Set<String> = emptySet(),
) {
    val granted: Boolean get() = allApps || packages.isNotEmpty()

    fun allows(packageName: String): Boolean = if (allApps) packageName !in excluded else packageName in packages

    fun with(packageName: String, allowed: Boolean): AppAccess = when {
        allApps -> copy(excluded = if (allowed) excluded - packageName else excluded + packageName)
        else -> copy(packages = if (allowed) packages + packageName else packages - packageName)
    }

    companion object {
        val ALL = AppAccess(allApps = true)
        val NONE = AppAccess(allApps = false)
    }
}

internal class AppAccessSettings(context: Context) {
    private val preferences = context.getSharedPreferences("assistant_access", Context.MODE_PRIVATE)

    fun read() = AppAccess(
        preferences.getBoolean("all_apps", false),
        preferences.getStringSet("packages", emptySet()).orEmpty().toSet(),
        preferences.getStringSet("excluded", emptySet()).orEmpty().toSet(),
    )

    fun save(access: AppAccess) {
        preferences.edit().putBoolean("all_apps", access.allApps)
            .putStringSet("packages", access.packages)
            .putStringSet("excluded", access.excluded).apply()
    }
}
