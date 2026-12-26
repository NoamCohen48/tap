package io.github.noamcohen48.tap.daemon.grpc

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.DeviceEventBatch
import io.github.noamcohen48.tap.api.v1.DeviceEventType
import io.github.noamcohen48.tap.api.v1.GetForegroundActivityRequest
import io.github.noamcohen48.tap.api.v1.GetForegroundActivityResponse
import io.github.noamcohen48.tap.api.v1.ImageFormat
import io.github.noamcohen48.tap.api.v1.ResolveRefRequest
import io.github.noamcohen48.tap.api.v1.ResolveRefResponse
import io.github.noamcohen48.tap.api.v1.ScreenSnapshotRequest
import io.github.noamcohen48.tap.api.v1.ScreenSnapshotResponse
import io.github.noamcohen48.tap.api.v1.ScreenshotRequest
import io.github.noamcohen48.tap.api.v1.ScreenshotResponse
import io.github.noamcohen48.tap.api.v1.WatchDeviceEventsRequest
import io.github.noamcohen48.tap.api.v1.WatchDeviceEventsResponse
import io.github.noamcohen48.tap.daemon.core.DaemonPreconditionException
import io.github.noamcohen48.tap.daemon.core.TapDaemon
import io.github.noamcohen48.tap.daemon.snapshot.ScreenSnapshots
import io.github.noamcohen48.tap.host.DeviceEventOverflowException
import io.github.noamcohen48.tap.protocol.Commands
import io.github.noamcohen48.tap.protocol.selectors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext

/** The RPCs that read what the device shows: images, snapshots, the top activity and live events. */
internal class ScreenHandlers(
    private val daemon: TapDaemon,
) {
    /**
     * Live accessibility events (`device_event.proto`). The first response is `ready`, sent once
     * the driver was told to forward the types; batches follow, each what had arrived when the
     * previous one was sent (at most [EVENT_STREAM_BATCH] events).
     */
    fun watchDeviceEvents(request: WatchDeviceEventsRequest): Flow<WatchDeviceEventsResponse> =
        flow {
            val types = request.typesList.toSet()
            argument(types.isNotEmpty()) { "types must name at least one event type" }
            argument(types.none { it == DeviceEventType.UNRECOGNIZED || it == DeviceEventType.DEVICE_EVENT_TYPE_UNSPECIFIED }) {
                "types must be known event types"
            }
            argument(!request.hasPackageName() || request.packageName.isNotBlank()) { "package_name must not be blank" }
            val attached = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId)
            val subscription =
                attached.deviceSession.client.events
                    .subscribe(types, if (request.hasPackageName()) request.packageName else null)
            try {
                emit(WatchDeviceEventsResponse.newBuilder().setReady(true).build())
                while (true) {
                    val received = subscription.events.receiveCatching()
                    val first =
                        received.getOrNull() ?: run {
                            val cause = received.exceptionOrNull() ?: return@flow
                            // A transport loss reads as the session's own SESSION_UNUSABLE.
                            if (cause !is DeviceEventOverflowException) attached.deviceSession.checkUsable()
                            throw cause
                        }
                    val batch = DeviceEventBatch.newBuilder().addEvents(first)
                    while (batch.eventsCount < EVENT_STREAM_BATCH) {
                        batch.addEvents(subscription.events.tryReceive().getOrNull() ?: break)
                    }
                    emit(WatchDeviceEventsResponse.newBuilder().setBatch(batch).build())
                }
            } finally {
                subscription.close()
            }
        }.catch { error ->
            throw if (error is CancellationException) error else error.toStatus()
        }

    suspend fun screenshot(request: ScreenshotRequest): ScreenshotResponse =
        reply {
            val attachedDevice = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId)
            val timeout = if (request.hasTimeoutMs()) driverTimeout(request.timeoutMs, "timeout_ms") else Defaults.LIFECYCLE_TIMEOUT_MS
            argument(!request.hasElement() || !request.includeSnapshot) { "element and include_snapshot are mutually exclusive" }
            argument(request.format != ImageFormat.UNRECOGNIZED) { "unknown image format ${request.formatValue}" }
            val shot = attachedDevice.deviceSession.client.screenshot(
                timeout, request.element.takeIf { request.hasElement() }, request.includeSnapshot, request.format,
            )
            val frame = shot.info.geometry
            val snapshot =
                if (request.includeSnapshot) {
                    if (!shot.info.hasGeometry() || shot.info.hierarchyXml.isEmpty()) {
                        throw DaemonPreconditionException("Invalid screenshot frame: paired hierarchy metadata is missing")
                    }
                    val screen = withContext(Dispatchers.Default) { ScreenSnapshots.screen(shot.info.hierarchyXml) }
                    if (screen.displayWidth != frame.displayWidth || screen.displayHeight != frame.displayHeight ||
                        screen.rotation != frame.rotation
                    ) {
                        throw DaemonPreconditionException(
                            "Invalid screenshot frame: hierarchy and image geometry disagree",
                        )
                    }
                    attachedDevice.screen.record(screen)
                } else {
                    null
                }
            ScreenshotResponse
                .newBuilder()
                .setImage(ByteString.copyFrom(shot.image))
                .setFormat(shot.format)
                .setSha256(shot.info.sha256)
                .apply {
                    if (shot.info.hasWidth()) width = shot.info.width
                    if (shot.info.hasHeight()) height = shot.info.height
                    if (shot.info.hasGeometry()) geometry = frame
                    snapshot?.let(::setSnapshot)
                }.build()
        }

    /**
     * Runs the diagnostic hierarchy dump and turns it into ref-addressed nodes with synthesised
     * selectors, aligned with the device's previous snapshot. Nothing on the action path reads
     * it: a ref only names a selector, which the driver resolves afresh (`.docs/agent-surface.md`).
     */
    suspend fun screenSnapshot(request: ScreenSnapshotRequest): ScreenSnapshotResponse =
        reply {
            val attachedDevice = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId)
            val timeoutMs = if (request.hasTimeoutMs()) driverTimeout(request.timeoutMs, "timeout_ms") else attachedDevice.defaultTimeoutMs
            val xml =
                attachedDevice.deviceSession.client
                    .execute(Commands.dumpHierarchy().toBuilder().setResponsiveUi(request.responsiveUi).build(), timeoutMs)
                    .text
            val screen = withContext(Dispatchers.Default) { ScreenSnapshots.screen(xml, request.selectorCandidates) }
            if (request.peek) attachedDevice.screen.peek(screen) else attachedDevice.screen.record(screen)
        }

    suspend fun resolveRef(request: ResolveRefRequest): ResolveRefResponse =
        reply {
            argument(request.ref.removePrefix("@").isNotBlank()) { "ref is required" }
            daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId).screen.resolve(request.ref)
        }

    suspend fun getForegroundActivity(request: GetForegroundActivityRequest): GetForegroundActivityResponse =
        reply {
            val attachedDevice = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId)
            val top = attachedDevice.deviceSession.foregroundActivity()
            GetForegroundActivityResponse
                .newBuilder()
                .apply {
                    top?.let { (pkg, activity) ->
                        packageName = pkg
                        this.activity = activity
                    }
                }.build()
        }
}

/** Most events one WatchDeviceEvents response carries. */
const val EVENT_STREAM_BATCH = 128
