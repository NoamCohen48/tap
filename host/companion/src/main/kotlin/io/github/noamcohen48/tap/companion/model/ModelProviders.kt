package io.github.noamcohen48.tap.companion.model

import android.content.SharedPreferences

/** The services Tap can think with, and the one in use. */
internal class ModelProviders(val all: List<ModelProvider>, private val preferences: SharedPreferences) {
    /** The first one until another is chosen, and when the chosen one is gone. */
    val current: ModelProvider
        get() = preferences.getString(KEY, null).let { id -> all.firstOrNull { it.id == id } } ?: all.first()

    fun use(provider: ModelProvider) = preferences.edit().putString(KEY, provider.id).apply()

    private companion object {
        const val KEY = "provider"
    }
}
