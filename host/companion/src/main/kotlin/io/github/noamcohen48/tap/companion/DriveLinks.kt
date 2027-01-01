package io.github.noamcohen48.tap.companion

import java.net.URI
import java.net.URLEncoder

/** A destination preview and a separate browser lookup for picking a stop. */
internal object DriveLinks {
    fun waze(destination: String): URI =
        URI.create("https://waze.com/ul?q=${query(destination)}&utm_source=tap_companion")

    fun search(place: String): URI = URI.create("https://www.google.com/search?q=${query(place)}")

    private fun query(value: String): String =
        URLEncoder.encode(value.trim().also { require(it.isNotBlank()) }, Charsets.UTF_8.name()).replace("+", "%20")
}
