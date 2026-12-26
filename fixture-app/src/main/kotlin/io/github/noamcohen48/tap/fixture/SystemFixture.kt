package io.github.noamcohen48.tap.fixture

import android.app.Activity
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.io.FileNotFoundException

class SystemFixtureActivity : Activity() {
    private var counter = 0
    private lateinit var trimStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        counter = savedInstanceState?.getInt("counter") ?: 0
        setContentView(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                fitsSystemWindows = true // Android 15 draws edge to edge: keep the first line out from under the status bar
                addView(TextView(context).apply {
                    text = "Intent data: ${intent.dataString.orEmpty()}"
                })
                trimStatus = TextView(context).apply { text = "Trim level: waiting" }
                addView(trimStatus)
                if (intent.data?.scheme == "content") {
                    addView(TextView(context).apply {
                        val uri = checkNotNull(intent.data)
                        val readGrant = intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0
                        @Suppress("DEPRECATION")
                        val stream = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                        val payload = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        text = "Read grant: $readGrant, matching stream: ${stream == uri}, payload: $payload"
                    })
                }
                addView(Button(context).apply {
                    isAllCaps = false
                    text = "Saved count: $counter"
                    setOnClickListener {
                        counter++
                        text = "Saved count: $counter"
                    }
                })
                addView(Button(context).apply {
                    isAllCaps = false
                    text = "Schedule system work"
                    setOnClickListener { scheduleWork() }
                })
            },
        )
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::trimStatus.isInitialized) trimStatus.text = "Trim level: $level"
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("counter", counter)
        super.onSaveInstanceState(outState)
    }

    private fun scheduleWork() {
        val job = JobInfo.Builder(274, ComponentName(this, SystemFixtureJob::class.java))
            .setMinimumLatency(60 * 60 * 1000L)
            .setRequiresCharging(true)
            .build()
        val scheduler = getSystemService(JobScheduler::class.java)
        scheduler.schedule(job)
        if (Build.VERSION.SDK_INT >= 34) scheduler.forNamespace("system-fixture").schedule(job)
        val operation = PendingIntent.getBroadcast(
            this, 274, Intent(this, SystemFixtureReceiver::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        getSystemService(AlarmManager::class.java)
            .set(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + 60 * 60 * 1000L, operation)
    }
}

class SystemFixtureJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean = false

    override fun onStopJob(params: JobParameters): Boolean = false
}

class SystemFixtureReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (isOrderedBroadcast) resultCode = intent.getIntExtra("fixture_result", 7)
    }
}

class SystemFixtureService : Service() {
    override fun onBind(intent: Intent): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.getBooleanExtra("fixture_foreground", false) == true) {
            val channel = "system-fixture"
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(channel, "System fixture", NotificationManager.IMPORTANCE_LOW),
            )
            startForeground(
                274,
                Notification.Builder(this, channel)
                    .setContentTitle("Tap system fixture")
                    .setSmallIcon(android.R.drawable.ic_menu_info_details)
                    .build(),
            )
        }
        return START_NOT_STICKY
    }
}

/** A single read-only URI for exercising shell content intents. */
class SystemFixtureProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (uri.path != "/payload" || mode != "r") throw FileNotFoundException("Unknown fixture resource")
        val (readEnd, writeEnd) = ParcelFileDescriptor.createPipe()
        return try {
            ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use { it.write("Tap system fixture".toByteArray()) }
            readEnd
        } catch (failure: java.io.IOException) {
            readEnd.close()
            throw failure
        }
    }

    override fun getType(uri: Uri): String = "text/plain"

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
