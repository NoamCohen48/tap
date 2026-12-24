package io.github.noamcohen48.tap.driver

import android.os.Build

/**
 * The message of a toast, from the [texts] of its accessibility event.
 *
 * Since Android 12 SystemUI draws a text toast with the app's icon next to it, and the icon is
 * described with the app's name. The event then carries `[message, app name]`, and both are the
 * toast's text only in the sense that a screen reader says both. The name is there only when the
 * app has a launcher entry and takes its label from a resource, so a test could not rely on it.
 *
 * The driver cannot compare with the app's name: other packages are not visible to it. Exactly two
 * texts are taken for that shape, so a toast with a custom view of exactly two texts (deprecated
 * since Android 11) loses its second one.
 */
internal fun toastText(
    texts: List<CharSequence>,
    sdk: Int = Build.VERSION.SDK_INT,
): String =
    if (sdk >= Build.VERSION_CODES.S && texts.size == 2) texts.first().toString() else texts.joinToString("")
