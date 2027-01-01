package io.github.noamcohen48.tap.companion

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioManager
import android.media.MediaRecorder
import android.media.ToneGenerator
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import org.json.JSONObject
import org.vosk.Recognizer
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.zip.ZipInputStream

internal const val WAKE_MODEL_ASSET = "vosk-model-small-en-us-0.15.zip"
private const val MODEL_DIRECTORY = "vosk-model-small-en-us-0.15"

internal fun installWakeModel(context: Context): File {
    val home = File(context.noBackupFilesDir, "wake-voice")
    val model = File(home, MODEL_DIRECTORY)
    if (model.isDirectory) return model

    home.mkdirs()
    val staging = java.nio.file.Files.createTempDirectory(home.toPath(), "unpack-").toFile()
    try {
        val root = staging.canonicalFile.toPath()
        ZipInputStream(context.assets.open(WAKE_MODEL_ASSET)).use { archive ->
            while (true) {
                val entry = archive.nextEntry ?: break
                val path = root.resolve(entry.name).normalize()
                check(path.startsWith(root)) { "Invalid wake model entry." }
                val file = path.toFile()
                if (entry.isDirectory) file.mkdirs() else {
                    file.parentFile?.mkdirs()
                    file.outputStream().use { archive.copyTo(it) }
                }
            }
        }
        val unpacked = File(staging, MODEL_DIRECTORY)
        check(unpacked.renameTo(model) || model.isDirectory) { "Tap could not install its speech model." }
        return model
    } finally {
        staging.deleteRecursively()
    }
}

/** Releases the mic between the wake phrase, the listening cue, and the task itself. */
internal suspend fun listenForTask(
    wake: Recognizer,
    dictation: Recognizer,
    phoneReady: () -> Boolean,
    onListening: suspend (capturingRequest: Boolean) -> Unit,
): String {
    while (true) {
        readSpeech(wake, phoneReady, waitWhileLocked = true, onReady = { onListening(false) }) {
            it == "hey tap"
        }
        if (!phoneReady()) continue
        onListening(true)
        playWakeCue()
        val command = withTimeoutOrNull(8_000) {
            readSpeech(dictation, phoneReady, waitWhileLocked = false, onReady = {}) { it.isNotBlank() }
        }
        if (command != null && phoneReady()) return command.take(1200)
    }
}

private suspend fun playWakeCue() {
    val tone = try {
        ToneGenerator(AudioManager.STREAM_MUSIC, 65)
    } catch (_: RuntimeException) {
        return
    }
    try {
        if (tone.startTone(ToneGenerator.TONE_PROP_BEEP, 120)) delay(160)
    } finally {
        tone.release()
    }
}

@SuppressLint("MissingPermission") // WakeService requires Android's microphone permission.
private suspend fun readSpeech(
    recognizer: Recognizer,
    phoneReady: () -> Boolean,
    waitWhileLocked: Boolean,
    onReady: suspend () -> Unit,
    accept: (String) -> Boolean,
): String? {
    recognizer.reset()
    val samples = ShortArray(1600)
    val channel = AudioFormat.CHANNEL_IN_MONO
    val encoding = AudioFormat.ENCODING_PCM_16BIT
    val minimum = AudioRecord.getMinBufferSize(WAKE_SAMPLE_RATE, channel, encoding)
    check(minimum > 0) { "Tap could not configure the microphone." }
    val microphone = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, WAKE_SAMPLE_RATE,
        channel, encoding, maxOf(minimum, samples.size * 4))
    try {
        check(microphone.state == AudioRecord.STATE_INITIALIZED) { "Tap could not open the microphone." }
        microphone.startRecording()
        check(microphone.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Tap could not start recording." }
        onReady()
        var previouslyReady = true
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = microphone.read(samples, 0, samples.size)
            check(count >= 0) { "Tap lost access to the microphone." }
            val ready = phoneReady()
            if (!ready) {
                if (!waitWhileLocked) return null
                if (previouslyReady) recognizer.reset()
            } else if (count > 0 && recognizer.acceptWaveForm(samples, count)) {
                val phrase = JSONObject(recognizer.result).optString("text")
                if (accept(phrase)) return phrase
            }
            previouslyReady = ready
        }
    } finally {
        microphone.release()
    }
}

internal const val WAKE_SAMPLE_RATE = 16_000
internal const val WAKE_GRAMMAR = """["hey tap", "[unk]"]"""
