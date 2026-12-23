package io.github.noamcohen48.tap.fixture

import android.annotation.SuppressLint
import android.app.Activity
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Bundle
import android.os.PowerManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Takes one of everything the app usage reads report, and gives it all back. */
class UsageActivity : Activity() {
    private val releases = mutableListOf<() -> Unit>()
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                status = TextView(context).apply { text = "Usage: none" }
                addView(status)
                addView(button("Take everything") { take() })
                addView(button("Release everything") { release() })
            },
        )
    }

    private fun button(label: String, action: () -> Unit) =
        Button(this).apply {
            isAllCaps = false
            text = label
            setOnClickListener { action() }
        }

    override fun onDestroy() {
        release()
        super.onDestroy()
    }

    private fun release() {
        releases.asReversed().forEach { it() }
        releases.clear()
        status.text = "Usage: none"
    }

    private fun take() {
        release()
        holdWakeLock()
        play()
        record()
        locate()
        sense()
        status.text = "Usage: everything"
    }

    @SuppressLint("WakelockTimeout")
    private fun holdWakeLock() {
        val lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tap:usage")
        lock.acquire()
        releases += lock::release
    }

    /** One second of silence, looped, while holding audio focus. */
    private fun play() {
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
        val audio = getSystemService(AudioManager::class.java)
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener { }.build()
        check(audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        releases += { audio.abandonAudioFocusRequest(focus) }
        val format = AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
        val track = AudioTrack.Builder().setAudioAttributes(attributes).setAudioFormat(format)
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(RATE * 2).build()
        track.write(ShortArray(RATE), 0, RATE)
        track.setLoopPoints(0, RATE, -1)
        track.play()
        releases += track::release
    }

    @SuppressLint("MissingPermission") // The test grants it first.
    private fun record() {
        val size = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size,
        )
        recorder.startRecording()
        releases += recorder::release
    }

    @SuppressLint("MissingPermission")
    private fun locate() {
        val manager = getSystemService(LocationManager::class.java)
        // An object, not a lambda: below API 30 the other callbacks have no default bodies.
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) = Unit
            @Deprecated("Called below API 29")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) = Unit
        }
        manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 5_000L, 0f, listener)
        manager.requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, 0L, 0f, listener)
        releases += { manager.removeUpdates(listener) }
    }

    private fun sense() {
        val manager = getSystemService(SensorManager::class.java)
        val sensor = checkNotNull(manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER))
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) = Unit
            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
        }
        manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
        releases += { manager.unregisterListener(listener) }
    }

    private companion object {
        const val RATE = 16_000
    }
}
