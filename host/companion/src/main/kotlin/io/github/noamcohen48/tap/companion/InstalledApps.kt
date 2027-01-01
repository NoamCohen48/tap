package io.github.noamcohen48.tap.companion

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import io.github.noamcohen48.tap.host.DRIVER_PACKAGE
import io.github.noamcohen48.tap.host.DRIVER_TEST_PACKAGE

internal data class InstalledApp(val name: String, val packageName: String, val launcher: String)

@Suppress("DEPRECATION")
internal fun installedApps(context: Context): List<InstalledApp> {
    val packages = context.packageManager
    val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val excluded = setOf(context.packageName, DRIVER_PACKAGE, DRIVER_TEST_PACKAGE)
    return packages.queryIntentActivities(launcher, 0).mapNotNull { result ->
        val activity = result.activityInfo ?: return@mapNotNull null
        if (activity.packageName in excluded || !activity.exported || !activity.enabled) return@mapNotNull null
        InstalledApp(
            result.loadLabel(packages).toString(), activity.packageName,
            ComponentName(activity.packageName, activity.name).flattenToString(),
        )
    }.distinctBy { it.packageName }.sortedBy { it.name.lowercase() }
}
