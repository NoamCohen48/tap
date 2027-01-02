package io.github.noamcohen48.tap.companion

import android.app.ActivityManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import java.time.Instant

/** The state a log needs to make sense. It names no account and no app. Reads files, so not for the main thread. */
internal suspend fun phoneReport(runtime: CompanionApplication): String {
    val app = runtime.packageManager.getPackageInfo(runtime.packageName, 0)
    val driver = runtime.wirelessHost.driver.status()
    val access = runtime.access.read()
    val provider = runtime.providers.current
    return listOf(
        "Ask Tap ${app.versionName}, installed ${Instant.ofEpochMilli(app.lastUpdateTime)}",
        "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}",
        "Network: ${network(runtime)}",
        "${provider.brand.name}: ${if (provider.account() == null) "signed out" else "signed in"}, model ${provider.model().slug}",
        "Phone control: ${onOff(runtime.phone.serviceOn)}, ${if (runtime.wirelessHost.paired) "paired" else "not paired"}, driver ${driver.state} ${driver.version.orEmpty()}, " +
            "over other apps ${if (Settings.canDrawOverlays(runtime)) "on" else "off"}",
        "Debugging: wireless ${onOff(runtime.wirelessHost.debuggingOn())}, " +
            "USB ${onOff(runtime.wirelessHost.debuggingOn(WirelessHost.USB_DEBUGGING))}",
        "Apps: ${if (access.allApps) "all but ${access.excluded.size}" else "${access.packages.size} chosen"}, " +
            "speech ${runtime.voice.listener}, Hey Tap ${runtime.wakeState.value}",
    ).joinToString("\n")
}

private fun onOff(value: Boolean?) = when (value) { true -> "on"; false -> "off"; null -> "unknown" }

private fun network(runtime: CompanionApplication): String {
    val connectivity = runtime.getSystemService(ConnectivityManager::class.java)
    val now = connectivity.getNetworkCapabilities(connectivity.activeNetwork) ?: return "none"
    return listOfNotNull(
        when {
            now.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            now.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
            else -> "other"
        },
        "VPN".takeIf { now.hasTransport(NetworkCapabilities.TRANSPORT_VPN) },
        if (now.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) "internet works" else "internet not confirmed",
        "data saver on".takeIf { connectivity.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED },
        "background use restricted".takeIf { runtime.getSystemService(ActivityManager::class.java).isBackgroundRestricted },
    ).joinToString()
}
