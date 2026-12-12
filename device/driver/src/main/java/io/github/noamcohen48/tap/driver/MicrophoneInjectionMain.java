package io.github.noamcohen48.tap.driver;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.reflect.InvocationTargetException;
import java.nio.channels.FileLock;

/** A bounded app_process entry point, run by ADB as shell, never by the UI instrumentation. */
public final class MicrophoneInjectionMain {
    private static final String POLICY_PACKAGE = "android.media.audiopolicy.";
    private static final int SAMPLE_RATE = 48_000;
    private static final int FRAME_BYTES = 4;
    private static final int MAX_CHUNK = 32_768;
    private static final int MAX_FRAMES = SAMPLE_RATE * 60;
    private static final long IDLE_MS = 5_000;
    // Start (at most 20 s on the host, mostly before main) + 60 s of real-time audio + the drain + stall allowance.
    // The host names both bounds (MicrophoneInput.STALL_MS / LIFETIME_MS) when it finds us gone.
    private static final long LIFETIME_MS = 90_000;
    private static final Class<?>[] NO_ARGS = {};
    private static final Class<?>[] INT_ARG = {int.class};
    // Registering can take seconds on a cold phone (systemMain, Binder): bounded on its own,
    // matching the host's start bound, before the idle bound applies.
    private static final long START_MS = 20_000;
    private static volatile long progressAt;
    private static volatile boolean ready;

    private MicrophoneInjectionMain() {}

    public static void main(String[] args) {
        int status = 1;
        try {
            if (Build.VERSION.SDK_INT < 33 || Process.myUid() != 2000 || args.length != 2
                    || !args[1].matches("[a-f0-9]{24}")) {
                throw new IllegalStateException("Expected Android 13 or newer and an ADB shell caller");
            }
            int preset = switch (args[0]) {
                case "mic" -> MediaRecorder.AudioSource.MIC;
                case "camcorder" -> MediaRecorder.AudioSource.CAMCORDER;
                case "voice-recognition" -> MediaRecorder.AudioSource.VOICE_RECOGNITION;
                case "voice-communication" -> MediaRecorder.AudioSource.VOICE_COMMUNICATION;
                default -> throw new IllegalArgumentException("Unsupported capture preset");
            };
            startWatchdog();
            DataInputStream input = new DataInputStream(System.in);
            String token = args[1];
            System.out.println("TAP_MIC_BOOT " + token + " " + Process.myPid());
            // No Android route until the host has seen our named process and authorized it.
            if (input.readInt() != -1) throw new IOException("Missing start authorization");
            // Do not unlink: the inode must stay the same for competing old/new host processes.
            // Death of this shell process releases both the advisory lock and Binder audio policy.
            try (RandomAccessFile file = openLock();
                    FileLock lock = file.getChannel().tryLock()) {
                if (lock == null) throw new IllegalStateException("Another Tap microphone policy is still active");
                int frames = inject(preset, token, input);
                System.out.println("TAP_MIC_FINISHED " + token + " " + frames);
            }
            status = 0;
        } catch (Exception error) {
            // An EOF without the END frame is cancellation, not a request to drain buffered audio.
            System.err.println("Tap microphone injection: " + error);
        } finally {
            // ActivityThread creates framework threads; returning from main is not sufficient.
            System.exit(status);
        }
    }

    private static RandomAccessFile openLock() throws IOException {
        String path = "/data/local/tmp/tap-microphone-injection.lock";
        try {
            return new RandomAccessFile(path, "rw");
        } catch (IOException error) {
            // For example created by root under `adb root`: the shell cannot open it.
            throw new IOException("Cannot open " + path + " as the shell; remove it with adb shell rm -f " + path, error);
        }
    }

    private static void startWatchdog() {
        final long startedAt = SystemClock.elapsedRealtime();
        progressAt = startedAt;
        Thread watchdog = new Thread(() -> {
            while (true) {
                SystemClock.sleep(200);
                long now = SystemClock.elapsedRealtime();
                boolean stalled = ready ? now - progressAt >= IDLE_MS : now - startedAt >= START_MS;
                if (now - startedAt >= LIFETIME_MS || stalled) {
                    // Do not depend on a blocked Binder, pipe read, or native AudioTrack write returning.
                    Process.killProcess(Process.myPid());
                }
            }
        }, "TapMicWatchdog");
        watchdog.setDaemon(true);
        watchdog.start();
    }

    private static int inject(int preset, String token, DataInputStream input) throws Exception {
        Looper.prepareMainLooper();
        Object thread = Class.forName("android.app.ActivityThread").getMethod("systemMain").invoke(null);
        Context context = (Context) invoke(thread, "getSystemContext", NO_ARGS);
        AudioManager manager = context.getSystemService(AudioManager.class);
        Class<?> ruleType = Class.forName(POLICY_PACKAGE + "AudioMixingRule");
        Class<?> mixType = Class.forName(POLICY_PACKAGE + "AudioMix");
        Class<?> policyType = Class.forName(POLICY_PACKAGE + "AudioPolicy");
        Object ruleBuilder = Class.forName(POLICY_PACKAGE + "AudioMixingRule$Builder").getConstructor().newInstance();
        invoke(ruleBuilder, "setTargetMixRole", INT_ARG, ruleType.getField("MIX_ROLE_INJECTOR").getInt(null));
        AudioAttributes.Builder attributes = new AudioAttributes.Builder();
        invoke(attributes, "setCapturePreset", INT_ARG, preset);
        invoke(ruleBuilder, "addMixRule", new Class<?>[] {int.class, Object.class},
                ruleType.getField("RULE_MATCH_ATTRIBUTE_CAPTURE_PRESET").getInt(null), attributes.build());
        Object rule = invoke(ruleBuilder, "build", NO_ARGS);
        Object mixBuilder = Class.forName(POLICY_PACKAGE + "AudioMix$Builder").getConstructor(ruleType).newInstance(rule);
        AudioFormat format = new AudioFormat.Builder().setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build();
        invoke(mixBuilder, "setFormat", new Class<?>[] {AudioFormat.class}, format);
        invoke(mixBuilder, "setRouteFlags", INT_ARG, mixType.getField("ROUTE_FLAG_LOOP_BACK").getInt(null));
        Object mix = invoke(mixBuilder, "build", NO_ARGS);
        Object builder = Class.forName(POLICY_PACKAGE + "AudioPolicy$Builder").getConstructor(Context.class).newInstance(context);
        invoke(builder, "addMix", new Class<?>[] {mixType}, mix);
        Object policy = invoke(builder, "build", NO_ARGS);
        int registered = (int) invoke(manager, "registerAudioPolicy", new Class<?>[] {policyType}, policy);
        if (registered != 0) throw new IllegalStateException("Android refused the audio policy (" + registered + ")");

        AudioTrack track = null;
        try {
            track = (AudioTrack) invoke(policy, "createAudioTrackSource", new Class<?>[] {mixType}, mix);
            if (track == null || track.getState() != AudioTrack.STATE_INITIALIZED) {
                throw new IllegalStateException("Android did not initialize the audio source track");
            }
            progressAt = SystemClock.elapsedRealtime();
            ready = true;
            System.out.println("TAP_MIC_READY " + token);
            return transfer(track, input);
        } finally {
            try {
                if (track != null) track.release();
            } finally {
                invoke(manager, "unregisterAudioPolicy", new Class<?>[] {policyType}, policy);
            }
        }
    }

    private static int transfer(AudioTrack track, DataInputStream source) throws IOException {
        byte[] data = new byte[MAX_CHUNK];
        int frames = 0;
        while (true) {
            int length = source.readInt();
            if (length == 0) break;
            if (length < FRAME_BYTES || length > data.length || length % FRAME_BYTES != 0
                    || frames + length / FRAME_BYTES > MAX_FRAMES) {
                throw new IOException("Invalid PCM frame length or stream limit exceeded");
            }
            source.readFully(data, 0, length);
            if (frames == 0) track.play();
            for (int offset = 0; offset < length;) {
                int written = track.write(data, offset, length - offset, AudioTrack.WRITE_BLOCKING);
                if (written <= 0) throw new IOException("AudioTrack write failed (" + written + ")");
                offset += written;
                progressAt = SystemClock.elapsedRealtime();
            }
            frames += length / FRAME_BYTES;
        }
        if (frames == 0) throw new EOFException("No PCM frames were supplied");
        // A stream track starts consuming only once its start threshold (its buffer) is filled, so
        // a clip shorter than that, or a tail after an underrun, would never play: a buffer of
        // silence behind the last frame pushes every real frame through.
        byte[] silence = new byte[Math.max(1, track.getBufferSizeInFrames()) * FRAME_BYTES];
        for (int offset = 0; offset < silence.length;) {
            int written = track.write(silence, offset, silence.length - offset, AudioTrack.WRITE_BLOCKING);
            if (written <= 0) throw new IOException("AudioTrack write failed (" + written + ")");
            offset += written;
            progressAt = SystemClock.elapsedRealtime();
        }
        // Wait for submitted frames to reach the virtual track, not for a target app to consume them.
        // The independent watchdog bounds this wait if Android never advances the playback head.
        while (Integer.toUnsignedLong(track.getPlaybackHeadPosition()) < frames) SystemClock.sleep(10);
        track.stop();
        return frames;
    }

    private static Object invoke(Object receiver, String method, Class<?>[] types, Object... values) throws Exception {
        try {
            return receiver.getClass().getMethod(method, types).invoke(receiver, values);
        } catch (InvocationTargetException e) {
            throw new IllegalStateException(method, e.getCause());
        }
    }
}
