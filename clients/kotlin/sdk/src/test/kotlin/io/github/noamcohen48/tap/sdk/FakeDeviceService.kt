package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.AttachRequest
import io.github.noamcohen48.tap.api.v1.AttachResponse
import io.github.noamcohen48.tap.api.v1.CommandResult
import io.github.noamcohen48.tap.api.v1.DetachRequest
import io.github.noamcohen48.tap.api.v1.DetachResponse
import io.github.noamcohen48.tap.api.v1.DeviceServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.ExecuteRequest
import io.github.noamcohen48.tap.api.v1.ExecuteResponse
import io.github.noamcohen48.tap.api.v1.FailureReason
import io.github.noamcohen48.tap.api.v1.ListDevicesRequest
import io.github.noamcohen48.tap.api.v1.ListDevicesResponse
import io.grpc.Status
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout

internal class FakeDeviceService : DeviceServiceGrpcKt.DeviceServiceCoroutineImplBase() {
    @Volatile var listed: List<io.github.noamcohen48.tap.api.v1.DeviceEntry> = emptyList()

    override suspend fun listDevices(request: ListDevicesRequest): ListDevicesResponse =
        ListDevicesResponse.newBuilder().addAllDevices(listed).build()

    val capabilityRequests = CopyOnWriteArrayList<io.github.noamcohen48.tap.api.v1.GetDeviceCapabilitiesRequest>()

    override suspend fun getDeviceCapabilities(
        request: io.github.noamcohen48.tap.api.v1.GetDeviceCapabilitiesRequest,
    ): io.github.noamcohen48.tap.api.v1.GetDeviceCapabilitiesResponse {
        capabilityRequests.add(request)
        return io.github.noamcohen48.tap.api.v1.GetDeviceCapabilitiesResponse
            .getDefaultInstance()
    }

    val shells = CopyOnWriteArrayList<io.github.noamcohen48.tap.api.v1.ShellRequest>()
    var shellAnswer: () -> io.github.noamcohen48.tap.api.v1.ShellResponse = {
        io.github.noamcohen48.tap.api.v1.ShellResponse
            .getDefaultInstance()
    }

    override suspend fun shell(request: io.github.noamcohen48.tap.api.v1.ShellRequest): io.github.noamcohen48.tap.api.v1.ShellResponse {
        shells.add(request)
        return shellAnswer()
    }

    val unquarantined = CopyOnWriteArrayList<String>()

    override suspend fun unquarantine(
        request: io.github.noamcohen48.tap.api.v1.UnquarantineRequest,
    ): io.github.noamcohen48.tap.api.v1.UnquarantineResponse {
        unquarantined.add(request.serial)
        return io.github.noamcohen48.tap.api.v1.UnquarantineResponse
            .newBuilder()
            .setWasQuarantined(true)
            .setQuarantineReason("BOOT_CHANGED: rebooted")
            .addCleaned("stopped the driver")
            .addRemaining("device settings a session changed were not restored")
            .build()
    }

    val enteredExecute = CompletableDeferred<Unit>()
    val cancelledExecute = CompletableDeferred<Unit>()
    val hangExecute = CompletableDeferred<Unit>()
    val hangExecuteResult = CompletableDeferred<CommandResult>()
    var quarantineNextClose: String? = null
    var closeError: Throwable? = null
    var closeEntered = CompletableDeferred<Unit>()
    var closeRelease: CompletableDeferred<Unit> = CompletableDeferred<Unit>().also { it.complete(Unit) }
    val opens = CopyOnWriteArrayList<String>()
    val closes = CopyOnWriteArrayList<String>()
    val order = CopyOnWriteArrayList<String>()
    val executeCalls = AtomicInteger(0)
    val closeCalls = AtomicInteger(0)

    // AttachDevice gate for the invalidation/open race test: the test parks the response
    // to prove the AttachDevice RPC was admitted before the terminal invalidation lands.
    var openEntered = CompletableDeferred<Unit>()
    var openRelease: CompletableDeferred<Unit> = CompletableDeferred<Unit>().also { it.complete(Unit) }

    val attachRequests = CopyOnWriteArrayList<AttachRequest>()
    var reusedReply: Boolean? = null

    override suspend fun attach(request: AttachRequest): AttachResponse {
        opens.add(request.serial)
        attachRequests.add(request)
        if (!openEntered.isCompleted) openEntered.complete(Unit)
        withTimeout(30_000) { openRelease.await() }
        return AttachResponse
            .newBuilder()
            .setAttachedDeviceId("attached-${request.serial}")
            .setSerial(request.serial)
            .setGeneration(1)
            .apply {
                if (request.inspectQuarantined) setQuarantineReason("BOOT_CHANGED: rebooted")
                if (!request.hasLearn() || request.learn) addLearnedPackages("com.shop")
                reusedReply?.let { setDriverReused(it) }
            }.build()
    }

    /** When set, answers Execute with its result (null falls through to the default). */
    @Volatile var executeResponder: ((ExecuteRequest) -> CommandResult?)? = null
    val executeRequests = CopyOnWriteArrayList<ExecuteRequest>()

    override suspend fun execute(request: ExecuteRequest): ExecuteResponse =
        ExecuteResponse.newBuilder().setResult(result(request)).build()

    private suspend fun result(request: ExecuteRequest): CommandResult {
        executeCalls.incrementAndGet()
        executeRequests.add(request)
        executeResponder?.invoke(request)?.let { return it }
        if (hangExecute.isCompleted) {
            if (!enteredExecute.isCompleted) enteredExecute.complete(Unit)
            order.add("execute-enter")
            try {
                // Park until the test releases; client cancel must interrupt this.
                withTimeout(30_000) { hangExecuteResult.await() }
                order.add("execute-exit")
                return hangExecuteResult.await()
            } catch (cancelled: CancellationException) {
                if (!cancelledExecute.isCompleted) cancelledExecute.complete(Unit)
                order.add("execute-cancelled")
                throw cancelled
            }
        }
        return CommandResult.getDefaultInstance()
    }

    override suspend fun detach(request: DetachRequest): DetachResponse {
        closeCalls.incrementAndGet()
        closes.add(request.attachedDeviceId)
        if (!closeEntered.isCompleted) closeEntered.complete(Unit)
        withTimeout(30_000) { closeRelease.await() }
        closeError?.let { throw it }
        order.add("device-detach")
        val detail = quarantineNextClose?.also { quarantineNextClose = null }
        return DetachResponse
            .newBuilder()
            .setClean(detail == null)
            .apply { detail?.let { setDetail(it) } }
            .build()
    }

    override suspend fun screenshot(
        request: io.github.noamcohen48.tap.api.v1.ScreenshotRequest,
    ): io.github.noamcohen48.tap.api.v1.ScreenshotResponse =
        io.github.noamcohen48.tap.api.v1.ScreenshotResponse
            .getDefaultInstance()

    override suspend fun driverLog(
        request: io.github.noamcohen48.tap.api.v1.DriverLogRequest,
    ): io.github.noamcohen48.tap.api.v1.DriverLogResponse =
        io.github.noamcohen48.tap.api.v1.DriverLogResponse
            .getDefaultInstance()

    @Volatile var deviceLogs: io.github.noamcohen48.tap.api.v1.DeviceLogsResponse =
        io.github.noamcohen48.tap.api.v1.DeviceLogsResponse
            .newBuilder()
            .setLogcat("I ActivityManager: Start proc\n")
            .setActivities("ACTIVITIES")
            .setWindows("WINDOWS")
            .build()

    override suspend fun deviceLogs(
        request: io.github.noamcohen48.tap.api.v1.DeviceLogsRequest,
    ): io.github.noamcohen48.tap.api.v1.DeviceLogsResponse = deviceLogs

    /** The server's death record, as the test writes it; ListAppDeaths filters it like the daemon. */
    val deaths = CopyOnWriteArrayList<io.github.noamcohen48.tap.api.v1.AppDeath>()
    val deathRequests = CopyOnWriteArrayList<io.github.noamcohen48.tap.api.v1.ListAppDeathsRequest>()

    val acknowledged = CopyOnWriteArrayList<Long>()

    override suspend fun acknowledgeAppDeaths(
        request: io.github.noamcohen48.tap.api.v1.AcknowledgeAppDeathsRequest,
    ): io.github.noamcohen48.tap.api.v1.AcknowledgeAppDeathsResponse {
        acknowledged += request.sequencesList
        deaths.replaceAll { if (it.sequence in request.sequencesList) it.toBuilder().setHandled(true).build() else it }
        return io.github.noamcohen48.tap.api.v1.AcknowledgeAppDeathsResponse.getDefaultInstance()
    }

    override suspend fun listAppDeaths(
        request: io.github.noamcohen48.tap.api.v1.ListAppDeathsRequest,
    ): io.github.noamcohen48.tap.api.v1.ListAppDeathsResponse {
        deathRequests += request
        // wait_ms: as the server, wait for any app's death after after_sequence.
        val until = System.nanoTime() + request.waitMs * 1_000_000
        while (request.waitMs > 0 && deaths.none { it.sequence > request.afterSequence } && System.nanoTime() < until) delay(20)
        val listed =
            if (request.sequenceOnly) {
                emptyList()
            } else {
                deaths.filter { it.sequence > request.afterSequence && (!request.hasPackageName() || it.packageName == request.packageName) }
            }
        return io.github.noamcohen48.tap.api.v1.ListAppDeathsResponse
            .newBuilder()
            .addAllDeaths(listed)
            .setLastSequence(deaths.maxOfOrNull { it.sequence } ?: 0)
            .build()
    }

    val conditions = CopyOnWriteArrayList<Any>()

    override suspend fun setAnimations(
        request: io.github.noamcohen48.tap.api.v1.SetAnimationsRequest,
    ): io.github.noamcohen48.tap.api.v1.SetAnimationsResponse =
        io.github.noamcohen48.tap.api.v1.SetAnimationsResponse
            .getDefaultInstance()
            .also { conditions += request }

    override suspend fun setDarkMode(
        request: io.github.noamcohen48.tap.api.v1.SetDarkModeRequest,
    ): io.github.noamcohen48.tap.api.v1.SetDarkModeResponse {
        conditions += request
        throw daemonFailure(
            Status.FAILED_PRECONDITION,
            FailureReason.FAILURE_REASON_UNSUPPORTED_API,
            "dark mode needs API 29",
            "emulator-5554",
        )
    }

    override suspend fun setFontScale(
        request: io.github.noamcohen48.tap.api.v1.SetFontScaleRequest,
    ): io.github.noamcohen48.tap.api.v1.SetFontScaleResponse =
        io.github.noamcohen48.tap.api.v1.SetFontScaleResponse
            .getDefaultInstance()
            .also { conditions += request }

    override suspend fun setDensity(
        request: io.github.noamcohen48.tap.api.v1.SetDensityRequest,
    ): io.github.noamcohen48.tap.api.v1.SetDensityResponse {
        conditions += request
        if (request.dpi == 999) {
            throw daemonFailure(
                Status.FAILED_PRECONDITION,
                FailureReason.FAILURE_REASON_DEVICE_SETTING,
                "density read back 420",
                "emulator-5554",
            )
        }
        return io.github.noamcohen48.tap.api.v1.SetDensityResponse
            .getDefaultInstance()
    }

    var foreground: Pair<String, String>? = "io.example" to "io.example.MainActivity"

    override suspend fun setStayAwake(
        request: io.github.noamcohen48.tap.api.v1.SetStayAwakeRequest,
    ): io.github.noamcohen48.tap.api.v1.SetStayAwakeResponse =
        io.github.noamcohen48.tap.api.v1.SetStayAwakeResponse
            .getDefaultInstance()
            .also { conditions += request }

    override suspend fun setShowImeWithHardKeyboard(
        request: io.github.noamcohen48.tap.api.v1.SetShowImeWithHardKeyboardRequest,
    ): io.github.noamcohen48.tap.api.v1.SetShowImeWithHardKeyboardResponse =
        io.github.noamcohen48.tap.api.v1.SetShowImeWithHardKeyboardResponse
            .getDefaultInstance()
            .also { conditions += request }

    override suspend fun setAccessibilityDisplay(
        request: io.github.noamcohen48.tap.api.v1.SetAccessibilityDisplayRequest,
    ): io.github.noamcohen48.tap.api.v1.SetAccessibilityDisplayResponse =
        io.github.noamcohen48.tap.api.v1.SetAccessibilityDisplayResponse
            .getDefaultInstance()
            .also { conditions += request }

    override suspend fun getForegroundActivity(
        request: io.github.noamcohen48.tap.api.v1.GetForegroundActivityRequest,
    ): io.github.noamcohen48.tap.api.v1.GetForegroundActivityResponse =
        io.github.noamcohen48.tap.api.v1.GetForegroundActivityResponse
            .newBuilder()
            .apply { foreground?.let { (pkg, activity) -> setPackageName(pkg).setActivity(activity) } }
            .build()

    override suspend fun setNetwork(
        request: io.github.noamcohen48.tap.api.v1.SetNetworkRequest,
    ): io.github.noamcohen48.tap.api.v1.SetNetworkResponse =
        io.github.noamcohen48.tap.api.v1.SetNetworkResponse
            .getDefaultInstance()
            .also { conditions += request }

    override suspend fun setSystemLocales(
        request: io.github.noamcohen48.tap.api.v1.SetSystemLocalesRequest,
    ): io.github.noamcohen48.tap.api.v1.SetSystemLocalesResponse =
        io.github.noamcohen48.tap.api.v1.SetSystemLocalesResponse
            .getDefaultInstance()
            .also { conditions += request }

    override suspend fun setLocation(
        request: io.github.noamcohen48.tap.api.v1.SetLocationRequest,
    ): io.github.noamcohen48.tap.api.v1.SetLocationResponse =
        io.github.noamcohen48.tap.api.v1.SetLocationResponse
            .getDefaultInstance()
            .also { conditions += request }

    /** Device files by path, and the headers and chunk sizes the uploads carried. */
    val files = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
    val fileHeaders = CopyOnWriteArrayList<Any>()
    val fileChunks = CopyOnWriteArrayList<Int>()

    /** Microphone injections: the preset and chunk sizes each carried. */
    val microphone = CopyOnWriteArrayList<Pair<io.github.noamcohen48.tap.api.v1.MicrophonePreset, List<Int>>>()

    /** Completed once an injection call reached the server; each chunk waits on the gate. */
    val microphoneStarted = CompletableDeferred<Unit>()
    var microphoneGate: CompletableDeferred<Unit> = CompletableDeferred(Unit)

    /** Completed once an injection was cancelled before it finished. */
    @Volatile var microphoneCancelled = CompletableDeferred<Unit>()

    override fun injectMicrophone(
        requests: kotlinx.coroutines.flow.Flow<io.github.noamcohen48.tap.api.v1.InjectMicrophoneRequest>,
    ): kotlinx.coroutines.flow.Flow<io.github.noamcohen48.tap.api.v1.InjectMicrophoneResponse> =
        kotlinx.coroutines.flow.flow {
            fun response() = io.github.noamcohen48.tap.api.v1.InjectMicrophoneResponse.newBuilder()

            fun played(frames: Long) =
                io.github.noamcohen48.tap.api.v1.MicrophonePlayed.newBuilder().setFrames(frames).setMonotonicNs(1_000 + frames * 1_000_000 / 48)
            var preset = io.github.noamcohen48.tap.api.v1.MicrophonePreset.MICROPHONE_PRESET_UNSPECIFIED
            val chunks = mutableListOf<Int>()
            var frames = 0L
            try {
                requests.collect {
                    if (it.hasHeader()) {
                        preset = it.header.preset
                        // Stands in for firmware that refuses the shell's audio policy.
                        if (preset == io.github.noamcohen48.tap.api.v1.MicrophonePreset.MICROPHONE_PRESET_VOICE_COMMUNICATION) {
                            throw daemonFailure(Status.FAILED_PRECONDITION, FailureReason.FAILURE_REASON_MICROPHONE_INJECTION, "policy refused", "emulator-5554")
                        }
                        emit(
                            response().setStarted(
                                io.github.noamcohen48.tap.api.v1.MicrophoneStarted.newBuilder().setClockId("clock-1").setStartedMonotonicNs(1_000),
                            ).build(),
                        )
                        microphoneStarted.complete(Unit)
                    } else {
                        microphoneGate.await()
                        chunks += it.pcm.size()
                        frames += it.pcm.size() / 4
                        emit(response().setPlayed(played(frames)).build())
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                microphoneCancelled.complete(Unit)
                throw cancelled
            }
            microphone += preset to chunks
            emit(response().setFinished(played(frames)).build())
        }

    private var playback: io.github.noamcohen48.tap.api.v1.MicrophoneStatus? = null

    override suspend fun playMicrophone(
        requests: kotlinx.coroutines.flow.Flow<io.github.noamcohen48.tap.api.v1.PlayMicrophoneRequest>,
    ): io.github.noamcohen48.tap.api.v1.PlayMicrophoneResponse {
        val status =
            io.github.noamcohen48.tap.api.v1.MicrophoneStatus.newBuilder().setClockId("clock-1").setStartedMonotonicNs(1_000)
                .setState(io.github.noamcohen48.tap.api.v1.MicrophoneState.MICROPHONE_STATE_PLAYING)
        requests.collect {
            if (it.hasHeader()) status.setPreset(it.header.preset) else status.setFramesTotal(status.framesTotal + it.pcm.size() / 4)
        }
        return io.github.noamcohen48.tap.api.v1.PlayMicrophoneResponse.newBuilder().setStatus(status.build().also { playback = it }).build()
    }

    override suspend fun stopMicrophone(
        request: io.github.noamcohen48.tap.api.v1.StopMicrophoneRequest,
    ): io.github.noamcohen48.tap.api.v1.StopMicrophoneResponse =
        io.github.noamcohen48.tap.api.v1.StopMicrophoneResponse.newBuilder().setStatus(
            playback!!.toBuilder().setFramesPlayed(24_000).setEndedMonotonicNs(2_000)
                .setState(io.github.noamcohen48.tap.api.v1.MicrophoneState.MICROPHONE_STATE_STOPPED),
        ).build()

    override suspend fun getMicrophoneStatus(
        request: io.github.noamcohen48.tap.api.v1.GetMicrophoneStatusRequest,
    ): io.github.noamcohen48.tap.api.v1.GetMicrophoneStatusResponse =
        io.github.noamcohen48.tap.api.v1.GetMicrophoneStatusResponse.newBuilder().setStatus(
            playback?.toBuilder() ?: io.github.noamcohen48.tap.api.v1.MicrophoneStatus.newBuilder()
                .setState(io.github.noamcohen48.tap.api.v1.MicrophoneState.MICROPHONE_STATE_IDLE),
        ).build()

    /** Each ListenAudio call: a header, six packets (two lost before the fifth), then it waits until its limit. */
    val listens = CopyOnWriteArrayList<io.github.noamcohen48.tap.api.v1.ListenAudioRequest>()
    val listenEnded = CompletableDeferred<Unit>()

    override fun listenAudio(
        request: io.github.noamcohen48.tap.api.v1.ListenAudioRequest,
    ): kotlinx.coroutines.flow.Flow<io.github.noamcohen48.tap.api.v1.ListenAudioResponse> =
        kotlinx.coroutines.flow.flow {
            listens += request
            val auto = request.source == io.github.noamcohen48.tap.api.v1.AudioSource.AUDIO_SOURCE_AUTO
            val header =
                io.github.noamcohen48.tap.api.v1.AudioStreamHeader.newBuilder().setStreamId("stream-1").setClockId("clock-1")
                    .setSource(if (auto) io.github.noamcohen48.tap.api.v1.AudioSource.AUDIO_SOURCE_PLAYBACK else request.source)
                    .setStartedMonotonicNs(5_000)
            if (request.hasPcm()) {
                header.setSampleRate(request.pcm.sampleRate).setChannels(request.pcm.channels)
            } else {
                header.setSampleRate(48_000).setChannels(2)
                    .setOpusHead(com.google.protobuf.ByteString.copyFrom("OpusHead".toByteArray() + ByteArray(11)))
            }
            // Half of full scale, both signs.
            val tone = java.nio.ByteBuffer.allocate(header.sampleRate / 50 * 2 * header.channels).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            while (tone.hasRemaining()) tone.putShort(if (tone.position() % 8 < 4) 16_384 else -16_384)
            try {
                emit(io.github.noamcohen48.tap.api.v1.ListenAudioResponse.newBuilder().setHeader(header).build())
                var pts = 0L
                for (seq in 1..6L) {
                    val dropped = if (seq == 5L) 2L else 0L
                    pts += dropped * 20_000
                    val data = if (request.hasPcm()) tone.array() else byteArrayOf(0xFC.toByte(), seq.toByte())
                    emit(
                        io.github.noamcohen48.tap.api.v1.ListenAudioResponse.newBuilder().setPacket(
                            io.github.noamcohen48.tap.api.v1.AudioStreamPacket.newBuilder()
                                .setSeq(if (seq >= 5) seq + 2 else seq).setPtsUs(pts)
                                .setData(com.google.protobuf.ByteString.copyFrom(data))
                                .setReceivedMonotonicNs(5_000 + seq)
                                .setDurationUs(20_000).setReceivedEpochMs(1_000 + seq).setDroppedBefore(dropped),
                        ).build(),
                    )
                    pts += 20_000
                }
                if (request.maxDurationMs > 0) delay(request.maxDurationMs) else kotlinx.coroutines.awaitCancellation()
            } finally {
                listenEnded.complete(Unit)
            }
        }

    override suspend fun pushFile(
        requests: kotlinx.coroutines.flow.Flow<io.github.noamcohen48.tap.api.v1.PushFileRequest>,
    ): io.github.noamcohen48.tap.api.v1.PushFileResponse {
        var path = ""
        val bytes = java.io.ByteArrayOutputStream()
        requests.collect {
            if (it.hasHeader()) {
                fileHeaders += it.header
                path = it.header.devicePath
            } else {
                fileChunks += it.chunk.size()
                it.chunk.writeTo(bytes)
            }
        }
        if (files.containsKey(path)) {
            throw daemonFailure(
                Status.FAILED_PRECONDITION,
                FailureReason.FAILURE_REASON_DEVICE_FILE,
                "$path already exists",
                "emulator-5554",
            )
        }
        files[path] = bytes.toByteArray()
        return io.github.noamcohen48.tap.api.v1.PushFileResponse
            .getDefaultInstance()
    }

    override fun pullFile(
        request: io.github.noamcohen48.tap.api.v1.PullFileRequest,
    ): kotlinx.coroutines.flow.Flow<io.github.noamcohen48.tap.api.v1.PullFileResponse> =
        kotlinx.coroutines.flow.flow {
            fileHeaders += request
            val bytes = files[request.devicePath] ?: throw Status.NOT_FOUND.asException()
            emit(
                io.github.noamcohen48.tap.api.v1.PullFileResponse
                    .newBuilder()
                    .setSizeBytes(bytes.size.toLong())
                    .build(),
            )
            // Two chunks, so the client stitches them.
            for (part in listOf(bytes.copyOfRange(0, bytes.size / 2), bytes.copyOfRange(bytes.size / 2, bytes.size))) {
                emit(
                    io.github.noamcohen48.tap.api.v1.PullFileResponse
                        .newBuilder()
                        .setChunk(
                            com.google.protobuf.ByteString
                                .copyFrom(part),
                        ).build(),
                )
            }
        }

    override suspend fun addMedia(
        requests: kotlinx.coroutines.flow.Flow<io.github.noamcohen48.tap.api.v1.AddMediaRequest>,
    ): io.github.noamcohen48.tap.api.v1.AddMediaResponse {
        var name = ""
        val bytes = java.io.ByteArrayOutputStream()
        requests.collect {
            if (it.hasHeader()) {
                fileHeaders += it.header
                name = it.header.fileName
            } else {
                it.chunk.writeTo(bytes)
            }
        }
        val path = "/sdcard/Pictures/Tap/$name"
        files[path] = bytes.toByteArray()
        return io.github.noamcohen48.tap.api.v1.AddMediaResponse
            .newBuilder()
            .setDevicePath(path)
            .build()
    }
}
