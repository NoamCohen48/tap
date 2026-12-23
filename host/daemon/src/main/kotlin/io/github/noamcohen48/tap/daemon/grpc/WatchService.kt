package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.HierarchyNode
import io.github.noamcohen48.tap.api.v1.WatchHierarchyResponse
import io.github.noamcohen48.tap.api.v1.WatchHierarchyRequest
import io.github.noamcohen48.tap.api.v1.WatchLogRequest
import io.github.noamcohen48.tap.api.v1.WatchLogResponse
import io.github.noamcohen48.tap.api.v1.WatchPerformanceRequest
import io.github.noamcohen48.tap.api.v1.WatchPerformanceResponse
import io.github.noamcohen48.tap.api.v1.WatchRequest
import io.github.noamcohen48.tap.api.v1.WatchResponse
import io.github.noamcohen48.tap.api.v1.WatchServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.WatchVideoRequest
import io.github.noamcohen48.tap.api.v1.WatchVideoResponse
import io.github.noamcohen48.tap.daemon.core.DaemonPreconditionException
import io.github.noamcohen48.tap.daemon.core.DeviceStatus
import io.github.noamcohen48.tap.daemon.core.LOG_BATCH_ENTRIES
import io.github.noamcohen48.tap.daemon.core.LogStart
import io.github.noamcohen48.tap.daemon.core.TapDaemon
import io.github.noamcohen48.tap.daemon.snapshot.HierarchyParser
import io.github.noamcohen48.tap.host.MediaClock
import io.github.noamcohen48.tap.protocol.Commands
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val HIERARCHY_INTERVAL_MS = 500L
private const val HIERARCHY_TIMEOUT_MS = 2_000L

/**
 * Read-only watching (`watch.proto`). No RPC names a client connection: nothing here
 * renews, claims or ends one, and a watcher leaving changes nothing for what it watched.
 */
class WatchService(
    private val daemon: TapDaemon,
) : WatchServiceGrpcKt.WatchServiceCoroutineImplBase() {
    override fun watch(request: WatchRequest): Flow<WatchResponse> =
        flow {
            argument(request.afterSeq >= 0) { "after_seq must be >= 0" }
            val (connections, subscription) = daemon.watch(request.afterSeq)
            // The reader is registered already; a client gone before the live entries must release it.
            try {
                emit(
                    WatchResponse
                        .newBuilder()
                        .addAllConnections(connections.sortedBy { it.name }.map { it.toEntry() })
                        .addAllActivities(subscription.backlog)
                        .setDropped(subscription.dropped)
                        .build(),
                )
                daemon.activity.live(subscription).collect { batch ->
                    emit(WatchResponse.newBuilder().addAllActivities(batch).build())
                }
            } finally {
                daemon.activity.release(subscription)
            }
        }.mapErrors()

    override fun watchVideo(request: WatchVideoRequest): Flow<WatchVideoResponse> =
        flow {
            argument(request.serial.isNotBlank()) { "serial is required" }
            if (daemon.config.scrcpyServer == null) {
                throw DaemonPreconditionException("No scrcpy server configured: start the daemon with --scrcpy-server")
            }
            val device = daemon.devices().firstOrNull { it.serial == request.serial }
            argument(device != null) { "${request.serial} is not in the device inventory" }
            argument(device!!.status !is DeviceStatus.Unavailable) { "${request.serial} is not online" }
            emitAll(daemon.video.watch(request.serial))
        }.mapErrors()

    override fun watchHierarchy(request: WatchHierarchyRequest): Flow<WatchHierarchyResponse> =
        flow {
            argument(request.attachedDeviceId.isNotBlank()) { "attached_device_id is required" }
            while (true) {
                val attached = daemon.watchedAttachment(request.attachedDeviceId)
                val sample =
                    attached.hierarchyCapture.withLock {
                        val cached = attached.hierarchySample
                        if (cached != null && MediaClock.nowNs() - cached.hostMonotonicNs < HIERARCHY_INTERVAL_MS * 1_000_000) {
                            return@withLock cached
                        }
                        val started = MediaClock.nowNs()
                        val xml =
                            attached.deviceSession.client
                                .execute(Commands.dumpHierarchy(), HIERARCHY_TIMEOUT_MS)
                                .text
                        val finished = MediaClock.nowNs()
                        withContext(Dispatchers.Default) {
                            val tree = HierarchyParser.parse(xml)
                            WatchHierarchyResponse
                                .newBuilder()
                                .setClockId(MediaClock.id)
                                .setHostMonotonicNs(finished)
                                .setDumpDurationNs(finished - started)
                                .setWidth(tree.displayWidth)
                                .setHeight(tree.displayHeight)
                                .setRotation(tree.rotation)
                                .addAllNodes(
                                    tree.nodes.map { node ->
                                        HierarchyNode
                                            .newBuilder()
                                            .setParent(node.parent)
                                            .addAllBounds(node.bounds?.asList().orEmpty())
                                            .build()
                                    },
                                ).build()
                        }.also { attached.hierarchySample = it }
                    }
                emit(sample)
                delay(HIERARCHY_INTERVAL_MS)
            }
        }.mapErrors()

    override fun watchLog(request: WatchLogRequest): Flow<WatchLogResponse> =
        flow {
            argument(request.attachedDeviceId.isNotBlank()) { "attached_device_id is required" }
            argument(request.afterCursor >= 0) { "after_cursor must be >= 0" }
            val log = daemon.watchedLog(request.attachedDeviceId)
            val subscription = log.read(LogStart.After(request.afterCursor), follow = true)
            // The reader is registered already; a client gone before the live entries must release it.
            try {
                val batches = subscription.backlog.chunked(LOG_BATCH_ENTRIES)
                // Always a first response, so a watcher learns the clock and what it missed.
                emit(
                    WatchLogResponse
                        .newBuilder()
                        .addAllEntries(batches.firstOrNull().orEmpty())
                        .setDropped(subscription.dropped)
                        .setClockId(MediaClock.id)
                        .build(),
                )
                batches.drop(1).forEach { emit(WatchLogResponse.newBuilder().addAllEntries(it).build()) }
                log.live(subscription).collect { emit(WatchLogResponse.newBuilder().addAllEntries(it).build()) }
            } finally {
                log.release(subscription)
            }
        }.mapErrors()

    override fun watchPerformance(request: WatchPerformanceRequest): Flow<WatchPerformanceResponse> =
        flow {
            argument(request.attachedDeviceId.isNotBlank()) { "attached_device_id is required" }
            emitAll(daemon.watchedAttachment(request.attachedDeviceId).performance.watch())
        }.mapErrors()

    private fun <T> Flow<T>.mapErrors(): Flow<T> =
        catch { error ->
            throw if (error is CancellationException) error else error.toStatus()
        }
}
