package io.github.noamcohen48.tap.daemon.core

import io.github.noamcohen48.tap.api.v1.MicrophonePreset
import io.github.noamcohen48.tap.api.v1.MicrophoneState
import io.github.noamcohen48.tap.api.v1.MicrophoneStatus
import io.github.noamcohen48.tap.host.MediaClock
import io.github.noamcohen48.tap.host.MicrophoneInjectionException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** How long detach waits for a stopped playback; the session then stops the helper itself. */
private const val PLAYBACK_CLOSE_MS = 5_000L

/** An attachment's microphone playback that outlives the call that started it (`PlayMicrophone`). */
internal class MicrophonePlayback {
    /** What the running playback reports as it goes. */
    interface Progress {
        /** Apps hear it from now on. */
        fun live(startedNs: Long)

        fun played(frames: Long)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val lock = Any()

    /** Guarded by [lock]. */
    private var current = MicrophoneStatus.newBuilder().setState(MicrophoneState.MICROPHONE_STATE_IDLE).build()
    @Volatile private var job: Job? = null

    @Volatile private var stop = CompletableDeferred<Unit>()

    @Volatile private var closed = false

    fun status(): MicrophoneStatus = synchronized(lock) { current }

    private fun update(change: MicrophoneStatus.Builder.() -> Unit) = synchronized(lock) { current = current.toBuilder().apply(change).build() }

    /**
     * Runs [play] in the background and returns once it is live, or throws why it did not get
     * there. [play] starts on the caller's thread, so it still sees the call's gRPC context (its
     * step) until it first suspends. [cleanup] runs when it ended, however it ended.
     *
     * [play] gets a runner for the part [stop] may end: that returns null when it was stopped.
     */
    suspend fun start(
        preset: MicrophonePreset,
        frames: Long,
        cleanup: () -> Unit,
        play: suspend (Progress, suspend (suspend () -> Long) -> Long?) -> Long?,
    ): MicrophoneStatus {
        var started = false
        try {
            return mutex.withLock {
                if (closed) throw MicrophoneInjectionException("The device is being detached")
                if (job?.isActive == true) throw MicrophoneInjectionException("The microphone is already playing; stop it first")
                val stopping = CompletableDeferred<Unit>().also { stop = it }
                val live = CompletableDeferred<Unit>()
                val progress =
                    object : Progress {
                        override fun live(startedNs: Long) {
                            synchronized(lock) {
                                current =
                                    MicrophoneStatus
                                        .newBuilder()
                                        .setState(MicrophoneState.MICROPHONE_STATE_PLAYING)
                                        .setPreset(preset)
                                        .setFramesTotal(frames)
                                        .setClockId(MediaClock.id)
                                        .setStartedMonotonicNs(startedNs)
                                        .build()
                            }
                            live.complete(Unit)
                        }

                        override fun played(frames: Long) = update { framesPlayed = frames }
                    }
                val running =
                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        // A playback that never went live leaves the status of the one before it.
                        try {
                            val played = play(progress) { block -> unlessStopped(stopping, block) }
                            when {
                                !live.isCompleted -> Unit
                                played == null -> end(MicrophoneState.MICROPHONE_STATE_STOPPED)
                                else -> end(MicrophoneState.MICROPHONE_STATE_FINISHED, played)
                            }
                            live.completeExceptionally(MicrophoneInjectionException("The microphone was stopped before it started"))
                        } catch (failure: Throwable) {
                            if (live.isCompleted) end(MicrophoneState.MICROPHONE_STATE_FAILED, error = failure.message ?: failure.toString())
                            live.completeExceptionally(failure)
                        }
                    }
                started = true
                running.invokeOnCompletion { cleanup() }
                job = running
                try {
                    live.await()
                } catch (cancelled: CancellationException) {
                    stopping.complete(Unit)
                    withContext(NonCancellable) { running.join() }
                    throw cancelled
                }
                status()
            }
        } finally {
            if (!started) cleanup()
        }
    }

    /** Runs [block] until it returns or [stopping] completes (then null), its cleanup included. */
    private suspend fun unlessStopped(
        stopping: CompletableDeferred<Unit>,
        block: suspend () -> Long,
    ): Long? =
        coroutineScope {
            val work = async { block() }
            val watcher =
                launch {
                    stopping.await()
                    work.cancel()
                }
            try {
                work.await()
            } catch (cancelled: CancellationException) {
                if (stopping.isCompleted) null else throw cancelled
            } finally {
                watcher.cancel()
            }
        }

    private fun end(
        state: MicrophoneState,
        played: Long? = null,
        error: String = "",
    ) = update {
        this.state = state
        played?.let { framesPlayed = it }
        endedMonotonicNs = MediaClock.nowNs()
        this.error = error
    }

    /** Stops the running playback, if any, and returns how the last one ended. */
    suspend fun stop(): MicrophoneStatus {
        stop.complete(Unit)
        job?.join()
        return status()
    }

    /** Idempotent teardown on detach: stops the playback, waiting at most [PLAYBACK_CLOSE_MS]. */
    suspend fun close() {
        closed = true
        stop.complete(Unit)
        withTimeoutOrNull(PLAYBACK_CLOSE_MS) { job?.join() }
        scope.cancel()
    }
}
