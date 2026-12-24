package io.github.noamcohen48.tap.daemon.appmap

import io.github.noamcohen48.tap.daemon.core.atomicPrivateFile
import io.github.noamcohen48.tap.daemon.core.privateFile
import io.github.noamcohen48.tap.daemon.storage.StoredLearnedApp
import io.github.noamcohen48.tap.daemon.storage.StoredLearning
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** The apps that are switched on for learning (`AppMapService.SetLearning`), kept in [file]. */
internal class LearnedApps(
    private val file: Path,
    log: (String) -> Unit,
) {
    @Volatile
    private var apps: Map<String, StoredLearnedApp> =
        try {
            if (Files.exists(file, NOFOLLOW_LINKS)) {
                privateFile(file)
                Files.newInputStream(file).use(StoredLearning::parseFrom).appsList.associateBy { it.packageName }
            } else {
                emptyMap()
            }
        } catch (error: Exception) {
            log("the apps to learn could not be read, so none is learned: ${error.message}")
            emptyMap()
        }

    fun list(): List<StoredLearnedApp> = apps.values.sortedBy { it.packageName }

    fun find(packageName: String): StoredLearnedApp? = apps[packageName]

    /**
     * The apps to capture, each with whether its pictures are kept. A stopped app is not: nothing
     * would be made of it.
     */
    fun active(): Map<String, Boolean> = apps.values.filter { it.stopped.isEmpty() }.associate { it.packageName to it.pictures }

    /** Switches [app] on, or replaces how it is learned. */
    fun put(app: StoredLearnedApp) = change { it + (app.packageName to app) }

    fun remove(packageName: String) = change { it - packageName }

    /** Changes [app] unless it was switched off or on again since it was read. */
    fun update(
        app: StoredLearnedApp,
        change: StoredLearnedApp.Builder.() -> Unit,
    ) = change { apps ->
        val now = apps[app.packageName]
        if (now == null || now.sinceMs != app.sinceMs || now.mapName != app.mapName) apps else apps + (app.packageName to now.toBuilder().apply(change).build())
    }

    @Synchronized
    private fun change(to: (Map<String, StoredLearnedApp>) -> Map<String, StoredLearnedApp>) {
        val changed = to(apps)
        if (changed == apps) return
        atomicPrivateFile(file) { out ->
            StoredLearning
                .newBuilder()
                .addAllApps(changed.values)
                .build()
                .writeTo(out)
        }
        apps = changed
    }
}
