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
import io.github.noamcohen48.tap.companion.voice.Hearing
import java.io.File
import java.util.zip.ZipInputStream
import kotlin.math.abs
import kotlin.math.sqrt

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

/**
 * Returns after the wake phrase, also when a request followed in the same breath, with the microphone released so the request can be heard. While the phone is
 * locked the microphone is released too: an open one keeps the processor awake.
 */
internal suspend fun awaitWakePhrase(wake: Recognizer, phoneReady: () -> Boolean, onListening: suspend () -> Unit) {
    while (true) {
        while (!phoneReady()) delay(1_000) // Stands still while the phone sleeps.
        if (readSpeech(wake, phoneReady, onReady = onListening, gate = SilenceGate()) { it.startsWith("hey tap") } != null) return
    }
}

/** The short tone that means "talk now". */
internal suspend fun playListeningCue() {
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
internal suspend fun readSpeech(
    recognizer: Recognizer,
    phoneReady: () -> Boolean,
    onReady: suspend () -> Unit,
    hearing: Hearing? = null,
    gate: SilenceGate? = null,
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
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = microphone.read(samples, 0, samples.size)
            check(count >= 0) { "Tap lost access to the microphone." }
            if (!phoneReady()) return null
            if (count == 0) continue
            hearing?.level(loudness(samples, count))
            for (chunk in gate?.pass(samples.copyOf(count)) ?: listOf(samples.copyOf(count))) {
                if (recognizer.acceptWaveForm(chunk, chunk.size)) {
                    val phrase = JSONObject(recognizer.result).optString("text")
                    if (accept(phrase)) return phrase
                } else if (hearing != null) {
                    JSONObject(recognizer.partialResult).optString("partial").takeIf { it.isNotBlank() }?.let(hearing::partial)
                }
            }
        }
    } finally {
        microphone.release()
    }
}

/** Speech at arm's length is around a tenth of full scale, so the root stretches it over the range. */
private fun loudness(samples: ShortArray, count: Int): Float {
    var peak = 0
    for (index in 0 until count) peak = maxOf(peak, abs(samples[index].toInt()))
    return sqrt(peak / 32_768f).coerceAtMost(1f)
}

internal const val WAKE_SAMPLE_RATE = 16_000
internal const val WAKE_GRAMMAR = """["hey tap", "[unk]"]"""
