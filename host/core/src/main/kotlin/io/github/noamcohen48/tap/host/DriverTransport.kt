package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.DeviceEventBatch
import io.github.noamcohen48.tap.api.v1.DeviceEventType
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.protocol.Frame
import io.github.noamcohen48.tap.protocol.FrameCodec
import io.github.noamcohen48.tap.protocol.FrameType
import io.github.noamcohen48.tap.protocol.ProtocolException
import io.github.noamcohen48.tap.protocol.op
import io.github.noamcohen48.tap.protocol.parsePayload
import io.github.noamcohen48.tap.protocol.render
import io.github.noamcohen48.tap.protocol.targetSelector
import io.github.noamcohen48.tap.wire.v1.BlobEnd
import io.github.noamcohen48.tap.wire.v1.BlobStart
import io.github.noamcohen48.tap.wire.v1.DeviceEventFilter
import io.github.noamcohen48.tap.wire.v1.Request
import io.github.noamcohen48.tap.wire.v1.Response
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/**
 * Owns request admission, request-ID allocation, serialized frame writes, pending-call routing,
 * heartbeat frames and terminal transport failure. No caller writes to the socket outside this
 * object after authentication.
 */
internal class DriverTransport(
    private val socket: Socket,
    private val scope: CoroutineScope,
    private val generation: Long,
    private val serial: String?,
    private val timeoutProvider: (Int) -> Int,
    private val hooks: TransportHooks,
    private val pendingFactory: (Long, Request, Long) -> DriverClient.PendingCommand,
) {
    private val mutex = Mutex()
    private val pingMutex = Mutex()
    private val poisonLock = Any()
    private val pending = ConcurrentHashMap<Long, DriverClient.PendingCommand>()
    private val pongs = Channel<Long>(Channel.UNLIMITED)
    private var nextRequestId = 1L
    private val parked = kotlinx.coroutines.CompletableDeferred<io.github.noamcohen48.tap.wire.v1.RuntimeParked>()

    @Volatile private var parking = false

    /** The connection's accessibility event fanout; it ends with the transport. */
    val events = DeviceEvents(::sendEventFilter)

    @Volatile private var poisoned = false

    @Volatile private var closed = false

    /** When the last frame finished writing; the heartbeat pings only after an idle interval. */
    @Volatile var lastWriteNanos: Long = System.nanoTime()
        private set

    val isPoisoned: Boolean get() = poisoned

    /** What poisoned the transport first; null while healthy. */
    @Volatile var poisonCause: Throwable? = null
        private set

    /**
     * Transmits [request], which already carries its session envelope, under the next request ID.
     * [onWritten] sees every request that was sent whole, also when its caller was cancelled during
     * the write and gets the cancellation instead of the command.
     */
    suspend fun submit(
        request: Request,
        onWritten: (DriverClient.PendingCommand) -> Unit = {},
        admission: () -> Unit,
    ): DriverClient.PendingCommand =
        mutex.withLock {
            admission()
            ensureUsable(request)
            transmit(nextRequestId++, request, request.timeoutMs, request.toByteArray(), onWritten)
        }

    /**
     * Validation only ([ValidationTransport]): transmits [payload] under the caller's [requestId]
     * instead of the next allocated one. [request] only classifies the pending entry.
     */
    suspend fun submitWithExplicitId(
        requestId: Long,
        request: Request,
        timeoutMs: Long,
        payload: ByteArray,
        admission: () -> Unit,
    ): DriverClient.PendingCommand =
        mutex.withLock {
            admission()
            check(!poisoned && !closed) { "Driver connection is closed or poisoned" }
            transmit(requestId, request, timeoutMs, payload)
        }

    private fun ensureUsable(request: Request) {
        if (!poisoned && !closed && !parking) return
        throw CommandTransportException(
            ErrorCode.ERR_TRANSPORT_LOST,
            request.op,
            -1,
            generation,
            TransmissionState.NOT_WRITTEN,
            IllegalStateException("Driver connection is closed or poisoned"),
            serial,
            request.targetSelector?.render(),
            request.timeoutMs,
        )
    }

    private suspend fun transmit(
        requestId: Long,
        request: Request,
        timeoutMs: Long,
        payload: ByteArray,
        onWritten: (DriverClient.PendingCommand) -> Unit = {},
    ): DriverClient.PendingCommand {
        val pendingCommand = pendingFactory(requestId, request, timeoutMs)
        check(pending.putIfAbsent(requestId, pendingCommand) == null) { "Request $requestId is already pending" }
        nextRequestId = maxOf(nextRequestId, Math.addExact(requestId, 1L))
        pendingCommand.beginWriting()
        val progress = AtomicReference(WriteProgress.NOT_STARTED)
        try {
            writeFrame(Frame(FrameType.REQUEST, requestId, payload), remainingTimeoutMs(10_000), progress)
            pendingCommand.markWritten()
        } catch (cancelled: CancellationException) {
            if (!progress.get().mayHaveSent) {
                pending.remove(requestId, pendingCommand)
                pendingCommand.resetNotWritten()
                throw cancelled
            }
            poison(cancelled)
            throw pendingCommand.transportFailure(cancelled)
        } catch (error: Throwable) {
            if (!progress.get().mayHaveSent) {
                pending.remove(requestId, pendingCommand)
                pendingCommand.resetNotWritten()
            }
            poison(error)
            throw pendingCommand.transportFailure(error)
        }
        onWritten(pendingCommand)
        try {
            currentCoroutineContext().ensureActive()
        } catch (cancelled: CancellationException) {
            // Sent whole, but the caller never gets the command to await or cancel it.
            pendingCommand.abandon()
            throw cancelled
        }
        return pendingCommand
    }

    fun queueCancel(command: DriverClient.PendingCommand) {
        scope.launch {
            mutex.withLock {
                if (poisoned || closed || command.isDone || command.transmissionState != TransmissionState.WRITTEN) {
                    return@withLock
                }
                try {
                    writeFrame(Frame(FrameType.CANCEL, command.requestId, byteArrayOf()), remainingTimeoutMs(5_000))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    poison(error)
                }
            }
        }
    }

    suspend fun ping(
        timeoutMs: Long,
        admission: () -> Unit,
    ): Long =
        pingMutex.withLock {
            val started = System.nanoTime()
            val pingBudgetMs = timeoutMs.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
            while (pongs.tryReceive().isSuccess) Unit
            mutex.withLock {
                admission()
                if (poisoned || closed) {
                    throw CommandTransportException(
                        ErrorCode.ERR_TRANSPORT_LOST,
                        "ping",
                        0,
                        generation,
                        TransmissionState.NOT_WRITTEN,
                        IllegalStateException("Driver connection is closed or poisoned"),
                        serial,
                    )
                }
                writeControl(Frame(FrameType.PING, 0, byteArrayOf()), remainingTimeoutMs(pingBudgetMs))
            }
            val pong = withTimeoutOrNull(remainingTimeoutMs(pingBudgetMs).toLong()) { pongs.receive() }
            if (pong == null) {
                val timeout = SocketTimeoutException("No PONG within $timeoutMs ms")
                poison(timeout)
                throw timeout
            }
            (System.nanoTime() - started) / 1_000_000L
        }

    /** Reads until close or poison. A frame the protocol does not allow here is a
     * [ProtocolException] and poisons the connection like any transport failure. */
    fun readFrames() {
        try {
            while (!poisoned && !closed) {
                val frame = FrameCodec.read(socket.getInputStream())
                when (frame.type) {
                    FrameType.RESPONSE -> {
                        val command = pendingFor(frame)
                        // Read first: a command removed before a bad payload would hear of neither.
                        val response = parsePayload("RESPONSE", frame.payload, Response::parseFrom)
                        pending.remove(frame.requestId)
                        command.complete(response)
                    }

                    FrameType.PONG -> {
                        if (frame.requestId != 0L) throw ProtocolException("PONG must use request ID 0")
                        pongs.trySend(System.nanoTime())
                    }

                    FrameType.BLOB_START -> {
                        val command = pendingFor(frame)
                        val start = parsePayload("BLOB_START", frame.payload, BlobStart::parseFrom)
                        if (command.blob != null) throw ProtocolException("Second BLOB_START for request ${frame.requestId}")
                        command.blob = BlobReceiver(start)
                    }

                    FrameType.BLOB_CHUNK -> {
                        pendingFor(frame).blob?.chunk(frame.payload)
                            ?: throw ProtocolException("BLOB_CHUNK before BLOB_START for request ${frame.requestId}")
                    }

                    FrameType.BLOB_END -> {
                        pendingFor(frame).blob?.end(parsePayload("BLOB_END", frame.payload, BlobEnd::parseFrom))
                            ?: throw ProtocolException("BLOB_END before BLOB_START for request ${frame.requestId}")
                    }

                    FrameType.RUNTIME_PARKED -> {
                        if (!parking || frame.requestId != 0L ||
                            pending.isNotEmpty()
                        ) {
                            throw ProtocolException("Unexpected runtime handoff acknowledgement")
                        }
                        val result =
                            parsePayload("RUNTIME_PARKED", frame.payload, io.github.noamcohen48.tap.wire.v1.RuntimeParked::parseFrom)
                        closed = true
                        runCatching { socket.close() }
                        events.end(null)
                        parked.complete(result)
                    }

                    FrameType.DEVICE_EVENTS -> {
                        if (frame.requestId != 0L) throw ProtocolException("DEVICE_EVENTS must use request ID 0")
                        events.publish(parsePayload("DEVICE_EVENTS", frame.payload, DeviceEventBatch::parseFrom))
                    }

                    FrameType.CLOSE -> {
                        // The driver ends the connection after a protocol violation; the reason
                        // becomes the poison cause so in-flight commands report why.
                        val reason = frame.payload.decodeToString().ifEmpty { "no reason given" }
                        throw ProtocolException("Driver closed the connection: $reason")
                    }

                    else -> {
                        throw ProtocolException("Unexpected ${frame.type} frame from driver")
                    }
                }
            }
        } catch (error: Throwable) {
            if (!closed) poison(error)
        }
    }

    private fun pendingFor(frame: Frame): DriverClient.PendingCommand =
        pending[frame.requestId] ?: throw ProtocolException("${frame.type} for unknown request ${frame.requestId}")

    /** End this generation permanently; a new client must authenticate with the fresh secret. */
    suspend fun park(next: io.github.noamcohen48.tap.wire.v1.ParkRuntime) =
        pingMutex.withLock {
            mutex.withLock {
                check(!closed && !poisoned && !parking && pending.isEmpty()) { "Only a healthy drained transport may park" }
                parking = true
                writeFrame(Frame(FrameType.PARK_RUNTIME, 0, next.toByteArray()), remainingTimeoutMs(5_000))
            }
            val result =
                withTimeoutOrNull(5_000) { parked.await() }
                    ?: throw SocketTimeoutException("Runtime handoff did not complete within 5000 ms")
            check(
                result.nextGeneration == next.nextGeneration && result.nextSessionId == next.nextSessionId,
            ) { "Runtime handoff identity mismatch" }
        }

    suspend fun close() {
        if (closed) return
        withContext(NonCancellable) {
            mutex.withLock {
                if (closed) return@withLock
                closed = true
                if (!poisoned) {
                    runCatching { writeFrame(Frame(FrameType.CLOSE, 0, byteArrayOf()), remainingTimeoutMs(5_000)) }
                }
                runCatching { socket.close() }
            }
            failPending(IllegalStateException("Driver connection closed"))
            events.end(null)
        }
    }

    /** Writes an `EVENT_FILTER` frame. */
    private suspend fun sendEventFilter(types: Set<DeviceEventType>) {
        val payload = DeviceEventFilter.newBuilder().addAllTypes(types.sortedBy { it.number }).build().toByteArray()
        mutex.withLock {
            check(!poisoned && !closed) { "Driver connection is closed or poisoned" }
            writeControl(Frame(FrameType.EVENT_FILTER, 0, payload), remainingTimeoutMs(5_000))
        }
    }

    /**
     * Writes a frame no command waits for. A failed write poisons the transport like any other; a
     * caller cancelled before the write started sent nothing, so the transport stays good.
     */
    private suspend fun writeControl(
        frame: Frame,
        timeoutMs: Int,
    ) {
        val progress = AtomicReference(WriteProgress.NOT_STARTED)
        try {
            writeFrame(frame, timeoutMs, progress)
        } catch (error: Throwable) {
            if (error !is CancellationException || progress.get().mayHaveSent) poison(error)
            throw error
        }
    }

    /** Validation only ([ValidationTransport]): poisons a healthy transport as if it had failed. */
    fun disconnectForValidation() {
        synchronized(poisonLock) {
            check(!poisoned && !closed) { "Driver connection is closed or poisoned" }
        }
        poison(IllegalStateException("Disconnected for validation"))
    }

    /** [poison], except on a client that was already closed deliberately. */
    fun poisonUnlessClosed(cause: Throwable) {
        if (!closed) poison(cause)
    }

    fun poison(cause: Throwable) {
        synchronized(poisonLock) {
            if (poisoned) return
            poisonCause = cause
            poisoned = true
            runCatching { socket.close() }
        }
        parked.completeExceptionally(cause)
        failPending(cause)
        events.end(cause)
    }

    private fun failPending(cause: Throwable) {
        val commands = pending.values.toList()
        pending.clear()
        commands.forEach { it.fail(cause) }
    }

    fun isPending(command: DriverClient.PendingCommand): Boolean = pending[command.requestId] === command

    fun remainingTimeoutMs(maximumMs: Int): Int = timeoutProvider(maximumMs)

    /**
     * Writes [frame] whole or fails. Returning means that every byte was handed to the socket, even
     * when the caller was cancelled meanwhile: its cancellation then shows at its next suspension
     * point. A caller cancelled before the write started gets its cancellation at once and nothing
     * is sent. One cancelled later waits up to [CANCELLED_WRITE_GRACE_MS] for the write to finish;
     * past that the frame may be half sent, so the socket is closed before the cancellation is
     * thrown. [progress] tells the caller which of these it was.
     */
    suspend fun writeFrame(
        frame: Frame,
        timeoutMs: Int,
        progress: AtomicReference<WriteProgress> = AtomicReference(WriteProgress.NOT_STARTED),
    ) {
        val writer =
            scope.async(Dispatchers.IO) {
                hooks.beforePhysicalWrite()
                if (!progress.compareAndSet(WriteProgress.NOT_STARTED, WriteProgress.STARTED)) return@async
                try {
                    hooks.physicalWrite(frame) { FrameCodec.write(socket.getOutputStream(), it) }
                    progress.set(WriteProgress.WRITTEN)
                } finally {
                    hooks.afterPhysicalWrite()
                }
            }
        try {
            val completed =
                withTimeoutOrNull(timeoutMs.toLong()) {
                    writer.await()
                    true
                }
            if (completed != true) {
                unblockAndReap(writer)
                throw SocketTimeoutException("Socket write exceeded $timeoutMs ms")
            }
        } catch (cancelled: CancellationException) {
            if (progress.compareAndSet(WriteProgress.NOT_STARTED, WriteProgress.ABANDONED)) {
                writer.cancel()
                throw cancelled
            }
            withContext(NonCancellable) {
                withTimeoutOrNull(CANCELLED_WRITE_GRACE_MS) { writer.join() }
            }
            if (progress.get() != WriteProgress.WRITTEN) {
                unblockAndReap(writer)
                throw cancelled
            }
        }
        lastWriteNanos = System.nanoTime()
    }

    private suspend fun unblockAndReap(writer: Deferred<Unit>) {
        writer.cancel()
        runCatching { socket.close() }
        withContext(NonCancellable) {
            withTimeoutOrNull(WRITE_REAP_TIMEOUT_MS) { writer.join() }
        }
        writer.cancel()
    }
}

/** How far one frame's physical write got; [DriverTransport.writeFrame]'s writer and its cancelled caller race on it. */
internal enum class WriteProgress {
    NOT_STARTED,

    /** The caller was cancelled first: the writer must not touch the socket. */
    ABANDONED,

    /** Bytes may be on the socket, perhaps not all. */
    STARTED,
    WRITTEN,
    ;

    val mayHaveSent: Boolean get() = this == STARTED || this == WRITTEN
}

/** How long a cancelled caller waits for a write that already started, before the connection is given up. */
const val CANCELLED_WRITE_GRACE_MS = 500L

/** Bound for reaping a writer child after its socket was closed. */
const val WRITE_REAP_TIMEOUT_MS = 2_000L
