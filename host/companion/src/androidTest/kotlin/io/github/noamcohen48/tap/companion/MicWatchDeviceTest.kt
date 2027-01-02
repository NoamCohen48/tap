package io.github.noamcohen48.tap.companion

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** With [OtherRecorder] as the app that takes the microphone. */
@RunWith(AndroidJUnit4::class)
class MicWatchDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val runtime = instrumentation.targetContext.applicationContext as CompanionApplication

    @After
    fun tearDown() = goHome()

    @Test
    fun aRecordingLearnsWhenItIsSilencedAndWhenItIsBack() = watch { session, told ->
        runtime.mic.whileRecording(session, told::send) { awaitCancellation() }
    }

    @Test
    fun aRecordingOfUnknownSessionDoesToo() = watch { _, told ->
        runtime.mic.whileRecognizing(told::send) {
            record { awaitCancellation() }
        }
    }

    private fun watch(listen: suspend (Int, Channel<Boolean>) -> Unit) = runBlocking<Unit> {
        for (app in listOf(runtime.packageName, instrumentation.context.packageName)) {
            instrumentation.uiAutomation.grantRuntimePermission(app, Manifest.permission.RECORD_AUDIO)
        }
        val told = Channel<Boolean>(Channel.UNLIMITED)
        record { session ->
            val listening = launch { listen(session, told) }
            assertEquals(false, withTimeout(5_000) { told.receive() })
            runtime.startActivity(Intent().setClassName(instrumentation.context.packageName, OtherRecorder::class.java.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            assertEquals(true, withTimeout(5_000) { told.receive() })
            goHome()
            assertEquals(false, withTimeout(5_000) { told.receive() })
            listening.cancel()
        }
    }

    @SuppressLint("MissingPermission") // Granted above.
    private suspend fun record(block: suspend (Int) -> Unit) {
        val microphone = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, WAKE_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, 16_000)
        try {
            microphone.startRecording()
            block(microphone.audioSessionId)
        } finally {
            microphone.release()
        }
    }

    private fun goHome() {
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("input keyevent HOME")).use { it.readBytes() }
    }
}
