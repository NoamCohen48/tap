package io.github.noamcohen48.tap.bounds

import android.app.Activity
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ApplicationInfo
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import java.io.File

/** Registers the recorder in debuggable builds through the library manifest. */
class BoundsInitializer : ContentProvider() {
    override fun onCreate(): Boolean {
        val app = context?.applicationContext as? Application ?: return false
        if (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            app.registerActivityLifecycleCallbacks(BoundsProbe(File(app.filesDir, "tap-bounds")))
        }
        return true
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
}

private val SESSION_ID = Regex("[a-f0-9]{32}")

private class BoundsProbe(private val directory: File) : Application.ActivityLifecycleCallbacks {
    private val marker = File(directory, "capture")
    private val main = Handler(Looper.getMainLooper())
    private var activity: Activity? = null
    private var session: BoundsSession? = null
    private var capture: ViewCapture? = null

    @Suppress("DEPRECATION") // The File constructor requires API 29.
    private val observer =
        object : FileObserver(directory.path, CLOSE_WRITE or MOVED_TO or DELETE or MOVED_FROM) {
            override fun onEvent(event: Int, path: String?) {
                if (path == marker.name) main.post { updateSession() }
            }
        }

    init {
        directory.mkdirs()
        observer.startWatching()
        updateSession()
    }

    private fun updateSession() {
        val id = runCatching {
            marker.inputStream().use { input ->
                val bytes = ByteArray(33)
                val count = input.read(bytes)
                if (count == 32) String(bytes, 0, count, Charsets.US_ASCII) else null
            }
        }.getOrNull()?.takeIf { it.matches(SESSION_ID) }
        if (session?.id == id) return
        capture?.close()
        capture = null
        session?.close()
        session = id?.let { BoundsSession(directory, it) }
        attach()
    }

    private fun attach() {
        val root = activity?.window?.decorView ?: return
        val target = session ?: return
        capture = ViewCapture(root, target)
    }

    override fun onActivityResumed(activity: Activity) {
        capture?.close()
        capture = null
        this.activity = activity
        attach()
    }

    override fun onActivityPaused(activity: Activity) {
        if (this.activity === activity) {
            capture?.close()
            capture = null
            this.activity = null
        }
    }

    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
