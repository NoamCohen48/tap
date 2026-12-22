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
import java.util.ArrayDeque;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * An app_process entry point, run by ADB as shell, never by the UI instrumentation. It plays the
 * host's PCM for as long as the host keeps the pipe open, and silence whenever none is queued.
 */
public final class MicrophoneInjectionMain {
    private static final String POLICY_PACKAGE = "android.media.audiopolicy.";
    private static final int SAMPLE_RATE = 48_000;
    private static final int ROOT_UID = 0;
    private static final int SHELL_UID = 2000;
    private static final int FRAME_BYTES = 4;
    private static final int MAX_CHUNK = 32_768;
    // Pipe control values; a positive int is the byte length of the PCM that follows.
    private static final int END = 0;
    private static final int AUTHORIZE = -1;
    private static final int KEEPALIVE = -2;
    // The host writes something (PCM or KEEPALIVE) about every second for the whole call; this
    // long without a message means the host is gone or wedged. Gaps in the audio do not count.
    private static final long HOST_SILENCE_MS = 5_000;
    // From END to every real frame played: the queue and the track's buffer, a few seconds at most.
    private static final long DRAIN_MS = 10_000;
    // Chunks between the pipe and the track. A full queue stops the reader, so the pipe, ADB and
    // the host's writes stall: the device's real-time playback paces the whole path.
    private static final int QUEUE_CHUNKS = 16;
    // How often the host is told how much of its PCM played.
    private static final long PROGRESS_MS = 100;
    private static final byte[] END_MARK = new byte[0];
    private static final Class<?>[] NO_ARGS = {};
    private static final Class<?>[] INT_ARG = {int.class};
    // Registering can take seconds on a cold phone (systemMain, Binder): bounded on its own,
    // matching the host's start bound, before the host-silence bound applies.
    private static final long START_MS = 20_000;
    private static volatile long hostSeenAt;
    private static volatile long endedAt;
    private static volatile boolean ready;
    private static volatile boolean finished;

    private MicrophoneInjectionMain() {}

    public static void main(String[] args) {
        int status = 1;
        try {
            // Registering the policy needs MODIFY_AUDIO_ROUTING: the ADB shell holds it from
            // Android 13; on Android 10 to 12 only root (`adb root`) passes the check.
            int uid = Process.myUid();
            boolean allowed = (uid == SHELL_UID && Build.VERSION.SDK_INT >= 33)
                    || (uid == ROOT_UID && Build.VERSION.SDK_INT >= 29);
            if (!allowed || args.length != 2 || !args[1].matches("[a-f0-9]{24}")) {
                throw new IllegalStateException(
                        "Expected an ADB shell caller on Android 13 or newer, or a root ADB shell on Android 10 or newer");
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
            if (input.readInt() != AUTHORIZE) throw new IOException("Missing start authorization");
            // Do not unlink: the inode must stay the same for competing old/new host processes.
            // Death of this shell process releases both the advisory lock and Binder audio policy.
            try (RandomAccessFile file = openLock();
                    FileLock lock = file.getChannel().tryLock()) {
                if (lock == null) throw new IllegalStateException("Another Tap microphone policy is still active");
                long frames = inject(preset, token, input);
                finished = true;
                System.out.println("TAP_MIC_FINISHED " + token + " " + frames);
            }
            status = 0;
        } catch (Exception error) {
            System.err.println("Tap microphone injection: " + error);
        } finally {
            // ActivityThread creates framework threads; returning from main is not sufficient.
            System.exit(status);
        }
    }

    private static RandomAccessFile openLock() throws IOException {
        String path = "/data/local/tmp/tap-microphone-injection.lock";
        try {
            RandomAccessFile file = new RandomAccessFile(path, "rw");
            // Created by root (`adb root`, Android 10 to 12): a later shell helper must open it too.
            if (Process.myUid() == ROOT_UID) {
                java.io.File created = new java.io.File(path);
                created.setReadable(true, false);
                created.setWritable(true, false);
            }
            return file;
        } catch (IOException error) {
            // For example created by root under `adb root`: the shell cannot open it.
            throw new IOException("Cannot open " + path + " as the shell; remove it with adb shell rm -f " + path, error);
        }
    }

    private static void startWatchdog() {
        final long startedAt = SystemClock.elapsedRealtime();
        Thread watchdog = new Thread(() -> {
            while (true) {
                SystemClock.sleep(200);
                long now = SystemClock.elapsedRealtime();
                long ended = endedAt;
                boolean stalled = !ready ? now - startedAt >= START_MS
                        : now - hostSeenAt >= HOST_SILENCE_MS || (ended != 0 && now - ended >= DRAIN_MS);
                if (stalled) {
                    // Do not depend on a blocked Binder, pipe read, or native AudioTrack write returning.
                    Process.killProcess(Process.myPid());
                }
            }
        }, "TapMicWatchdog");
        watchdog.setDaemon(true);
        watchdog.start();
    }

    private static long inject(int preset, String token, DataInputStream input) throws Exception {
        Looper.prepareMainLooper();
        Object thread = Class.forName("android.app.ActivityThread").getMethod("systemMain").invoke(null);
        Context context = (Context) invoke(thread, "getSystemContext", NO_ARGS);
        AudioManager manager = context.getSystemService(AudioManager.class);
        Class<?> ruleType = Class.forName(POLICY_PACKAGE + "AudioMixingRule");
        Class<?> mixType = Class.forName(POLICY_PACKAGE + "AudioMix");
        Class<?> policyType = Class.forName(POLICY_PACKAGE + "AudioPolicy");
        Object ruleBuilder = Class.forName(POLICY_PACKAGE + "AudioMixingRule$Builder").getConstructor().newInstance();
        // Android 13 added an explicit role; before it, a capture-preset rule makes the mix a
        // recorders (injector) mix by itself (AudioMixingRule.Builder.addRuleInternal).
        if (Build.VERSION.SDK_INT >= 33) {
            invoke(ruleBuilder, "setTargetMixRole", INT_ARG, ruleType.getField("MIX_ROLE_INJECTOR").getInt(null));
        }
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
            BlockingQueue<byte[]> queue = new ArrayBlockingQueue<>(QUEUE_CHUNKS);
            hostSeenAt = SystemClock.elapsedRealtime();
            ready = true;
            startReader(input, queue);
            System.out.println("TAP_MIC_READY " + token);
            return transfer(track, queue, token);
        } finally {
            try {
                if (track != null) track.release();
            } finally {
                invoke(manager, "unregisterAudioPolicy", new Class<?>[] {policyType}, policy);
            }
        }
    }

    /**
     * Reads the host's messages into [queue] on its own thread, so the track keeps getting silence
     * while the host sends nothing. A closed pipe before FINISHED is cancellation (or a dead host):
     * the process ends at once and drops whatever is buffered.
     */
    private static void startReader(DataInputStream input, BlockingQueue<byte[]> queue) {
        Thread reader = new Thread(() -> {
            try {
                boolean ended = false;
                while (true) {
                    int length = input.readInt();
                    hostSeenAt = SystemClock.elapsedRealtime();
                    if (length == KEEPALIVE) continue;
                    if (ended) throw new IOException("PCM after the end of input");
                    if (length == END) {
                        ended = true;
                        endedAt = SystemClock.elapsedRealtime();
                        queue.put(END_MARK);
                        continue;
                    }
                    if (length < FRAME_BYTES || length > MAX_CHUNK || length % FRAME_BYTES != 0) {
                        throw new IOException("Invalid PCM frame length " + length);
                    }
                    byte[] data = new byte[length];
                    input.readFully(data);
                    hostSeenAt = SystemClock.elapsedRealtime();
                    queue.put(data);
                }
            } catch (Exception error) {
                if (finished) return;
                if (!(error instanceof EOFException)) System.err.println("Tap microphone injection: " + error);
                Process.killProcess(Process.myPid());
            }
        }, "TapMicReader");
        reader.setDaemon(true);
        reader.start();
    }

    /**
     * Plays queued PCM, and silence whenever the queue is empty, until END: the policy stays
     * registered through any gap, so an app keeps hearing this input (silence) instead of the
     * real microphone. Silence only tops the track's buffer up, so a gap delays the next chunk by
     * at most one buffer. Returns the real frames played (0 when the host sent none), confirmed by
     * the playback head; on the way the host is told how many of them played.
     */
    private static long transfer(AudioTrack track, BlockingQueue<byte[]> queue, String token) throws Exception {
        int buffer = Math.max(SAMPLE_RATE / 100, track.getBufferSizeInFrames());
        byte[] silence = new byte[SAMPLE_RATE / 100 * FRAME_BYTES]; // 10 ms
        PlaybackHead head = new PlaybackHead(track);
        long written = 0; // every frame given to the track, silence included
        long frames = 0; // the host's frames
        long lastReal = 0; // the track position just after the host's last frame
        Progress progress = new Progress(token);
        track.play();
        while (true) {
            byte[] chunk = queue.poll(5, TimeUnit.MILLISECONDS);
            if (chunk == END_MARK) break;
            if (chunk != null) {
                progress.queued(written, chunk.length / FRAME_BYTES);
                write(track, chunk, chunk.length);
                written += chunk.length / FRAME_BYTES;
                frames += chunk.length / FRAME_BYTES;
                lastReal = written;
            } else {
                written += topUp(track, silence, buffer - (written - head.position()));
            }
            progress.report(head.position());
        }
        // Wait for the host's frames to reach the virtual track, not for a target app to consume
        // them. Silence keeps the track above its start threshold, so a short clip or a tail after
        // an underrun is pushed through too. The watchdog bounds this wait (DRAIN_MS).
        while (head.position() < lastReal) {
            written += topUp(track, silence, buffer - (written - head.position()));
            progress.report(head.position());
            SystemClock.sleep(5);
        }
        track.stop();
        return frames;
    }

    /** Writes up to [missing] frames of silence (at most 10 ms) and returns how many. */
    private static int topUp(AudioTrack track, byte[] silence, long missing) throws IOException {
        if (missing <= 0) return 0;
        int bytes = (int) Math.min(silence.length, missing * FRAME_BYTES);
        write(track, silence, bytes);
        return bytes / FRAME_BYTES;
    }

    private static void write(AudioTrack track, byte[] data, int length) throws IOException {
        for (int offset = 0; offset < length;) {
            int written = track.write(data, offset, length - offset, AudioTrack.WRITE_BLOCKING);
            if (written <= 0) throw new IOException("AudioTrack write failed (" + written + ")");
            offset += written;
        }
    }

    /**
     * Turns the track position, which counts silence too, into the host's frames played: each
     * chunk remembers where on the track it starts. Printed at most every PROGRESS_MS.
     */
    private static final class Progress {
        private final String token;
        /** {track position, frames} of each chunk not yet fully played, in order. */
        private final ArrayDeque<long[]> chunks = new ArrayDeque<>();
        private long played;
        private long reported;
        private long reportedAt;

        Progress(String token) {
            this.token = token;
        }

        void queued(long position, long frames) {
            chunks.add(new long[] {position, frames});
        }

        void report(long position) {
            long partial = 0;
            for (long[] chunk = chunks.peek(); chunk != null && position > chunk[0]; chunk = chunks.peek()) {
                if (position < chunk[0] + chunk[1]) {
                    partial = position - chunk[0];
                    break;
                }
                played += chunk[1];
                chunks.remove();
            }
            long now = SystemClock.elapsedRealtime();
            long total = played + partial;
            if (total == reported || now - reportedAt < PROGRESS_MS) return;
            reported = total;
            reportedAt = now;
            System.out.println("TAP_MIC_PLAYED " + token + " " + total);
        }
    }

    /** The track's playback head as a 64-bit count: the framework's is an unsigned int that wraps after about a day. */
    private static final class PlaybackHead {
        private final AudioTrack track;
        private long base;
        private long last;

        PlaybackHead(AudioTrack track) {
            this.track = track;
        }

        long position() {
            long now = Integer.toUnsignedLong(track.getPlaybackHeadPosition());
            if (now < last) base += 1L << 32;
            last = now;
            return base + now;
        }
    }

    private static Object invoke(Object receiver, String method, Class<?>[] types, Object... values) throws Exception {
        try {
            return receiver.getClass().getMethod(method, types).invoke(receiver, values);
        } catch (InvocationTargetException e) {
            throw new IllegalStateException(method, e.getCause());
        }
    }
}
