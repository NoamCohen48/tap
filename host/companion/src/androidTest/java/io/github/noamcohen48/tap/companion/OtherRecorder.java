package io.github.noamcohen48.tap.companion;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;

/**
 * Another app to Android: it runs in the test package's own process, and records while it is on the screen.
 * In Java, because that process has only the classes of the test APK, without Kotlin's.
 */
public class OtherRecorder extends Activity {
    private AudioRecord microphone;

    @Override
    @SuppressLint("MissingPermission") // The test grants it.
    protected void onResume() {
        super.onResume();
        microphone = new AudioRecord(MediaRecorder.AudioSource.MIC, 16_000,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, 16_000);
        microphone.startRecording();
    }

    @Override
    protected void onPause() {
        microphone.release();
        super.onPause();
    }
}
