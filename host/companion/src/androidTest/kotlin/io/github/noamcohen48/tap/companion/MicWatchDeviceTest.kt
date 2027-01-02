package io.github.noamcohen48.tap.companion

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    @Test
    fun withPhoneControlOnTapGoesOnHearing() = runBlocking<Unit> {
        PhoneControlSwitch.on()
        try {
            allowMicrophone()
            val told = Channel<Boolean>(Channel.UNLIMITED)
            record { session ->
                val listening = launch { runtime.mic.whileRecording(session, told::send) { awaitCancellation() } }
                assertEquals(false, withTimeout(5_000) { told.receive() })
                openOtherRecorder()
                assertNull("Another app silenced Tap", withTimeoutOrNull(3_000) { told.receive() })
                listening.cancel()
            }
        } finally {
            PhoneControlSwitch.off()
        }
    }

    private fun watch(listen: suspend (Int, Channel<Boolean>) -> Unit) = runBlocking<Unit> {
        PhoneControlSwitch.off()
        allowMicrophone()
        val told = Channel<Boolean>(Channel.UNLIMITED)
        record { session ->
            val listening = launch { listen(session, told) }
            assertEquals(false, withTimeout(5_000) { told.receive() })
            openOtherRecorder()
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

    private fun allowMicrophone() = listOf(runtime.packageName, instrumentation.context.packageName)
        .forEach { PhoneControlSwitch.shell("pm grant $it ${Manifest.permission.RECORD_AUDIO}") }

    private fun openOtherRecorder() = runtime.startActivity(
        Intent().setClassName(instrumentation.context.packageName, OtherRecorder::class.java.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )

    private fun goHome() {
        PhoneControlSwitch.shell("input keyevent HOME")
    }
}
