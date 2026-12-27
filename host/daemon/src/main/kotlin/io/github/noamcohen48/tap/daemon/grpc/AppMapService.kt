package io.github.noamcohen48.tap.daemon.grpc

import com.google.protobuf.ByteString
import io.github.noamcohen48.tap.api.v1.AddToMapRequest
import io.github.noamcohen48.tap.api.v1.AddToMapResponse
import io.github.noamcohen48.tap.api.v1.AppMap
import io.github.noamcohen48.tap.api.v1.AppMapServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.CompareMapsRequest
import io.github.noamcohen48.tap.api.v1.CompareMapsResponse
import io.github.noamcohen48.tap.api.v1.DeleteMapRequest
import io.github.noamcohen48.tap.api.v1.DeleteMapResponse
import io.github.noamcohen48.tap.api.v1.EditMapRequest
import io.github.noamcohen48.tap.api.v1.EditMapResponse
import io.github.noamcohen48.tap.api.v1.EvidenceScreen
import io.github.noamcohen48.tap.api.v1.EvidenceStatus
import io.github.noamcohen48.tap.api.v1.ExportMapRequest
import io.github.noamcohen48.tap.api.v1.ExportMapResponse
import io.github.noamcohen48.tap.api.v1.FindWayRequest
import io.github.noamcohen48.tap.api.v1.FindWayResponse
import io.github.noamcohen48.tap.api.v1.GetMapPictureRequest
import io.github.noamcohen48.tap.api.v1.GetMapPictureResponse
import io.github.noamcohen48.tap.api.v1.GetMapRequest
import io.github.noamcohen48.tap.api.v1.GetMapResponse
import io.github.noamcohen48.tap.api.v1.HistorySelection
import io.github.noamcohen48.tap.api.v1.ImportMapRequest
import io.github.noamcohen48.tap.api.v1.ImportMapResponse
import io.github.noamcohen48.tap.api.v1.ListLearningRequest
import io.github.noamcohen48.tap.api.v1.ListLearningResponse
import io.github.noamcohen48.tap.api.v1.ListMapsRequest
import io.github.noamcohen48.tap.api.v1.ListMapsResponse
import io.github.noamcohen48.tap.api.v1.LocateScreenRequest
import io.github.noamcohen48.tap.api.v1.LocateScreenResponse
import io.github.noamcohen48.tap.api.v1.MapSide
import io.github.noamcohen48.tap.api.v1.SetLearningRequest
import io.github.noamcohen48.tap.api.v1.SetLearningResponse
import io.github.noamcohen48.tap.api.v1.UnreadScreen
import io.github.noamcohen48.tap.daemon.appmap.AppMapReader
import io.github.noamcohen48.tap.daemon.appmap.MapComparison
import io.github.noamcohen48.tap.daemon.appmap.MapWays
import io.github.noamcohen48.tap.daemon.appmap.SavedMapException
import io.github.noamcohen48.tap.daemon.appmap.SavedMaps
import io.github.noamcohen48.tap.daemon.appmap.ScreenLook
import io.github.noamcohen48.tap.daemon.appmap.StepScreen
import io.github.noamcohen48.tap.daemon.appmap.TypedValues
import io.github.noamcohen48.tap.daemon.core.EvidenceStore
import io.github.noamcohen48.tap.daemon.core.TapDaemon
import io.github.noamcohen48.tap.host.withTempFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.file.Files

/** Maps of an app's screens, from kept history or saved (`app_map.proto`, `.docs/app-explorer-redesign.md`). */
class AppMapService(
    private val daemon: TapDaemon,
) : AppMapServiceGrpcKt.AppMapServiceCoroutineImplBase() {
    private val reader get() = daemon.mapReader
    private val saved get() = daemon.savedMaps

    override suspend fun getMap(request: GetMapRequest): GetMapResponse =
        mapReply {
            GetMapResponse.newBuilder().setMap(draw(request.selection.takeIf { request.hasSelection() }, request.packageName, request.mapName)).build()
        }

    override suspend fun findWay(request: FindWayRequest): FindWayResponse =
        mapReply {
            argument(request.toScreenId.isNotEmpty()) { "to_screen_id is required" }
            val map = draw(request.selection.takeIf { request.hasSelection() }, request.packageName, request.mapName)
            withContext(Dispatchers.Default) { MapWays(map).find(request.fromScreenId, request.toScreenId) }
        }

    private suspend fun draw(
        selection: HistorySelection?,
        packageName: String,
        mapName: String,
    ): AppMap {
        if (mapName.isEmpty()) return withContext(Dispatchers.IO) { reader.map(selection ?: HistorySelection.getDefaultInstance(), packageName) }
        argument(selection == null && packageName.isEmpty()) { "give a map_name or a selection, not both" }
        return saved.map(mapName)
    }

    /** The maps [locateScreen] was last asked about, each kept up to date as its sessions go on. */
    private val followed =
        object : LinkedHashMap<Pair<HistorySelection, String>, AppMapReader.Following>(4, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<Pair<HistorySelection, String>, AppMapReader.Following>) = size > FOLLOWED
        }
    private val following = Mutex()

    override suspend fun locateScreen(request: LocateScreenRequest): LocateScreenResponse =
        mapReply {
            val device = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId)
            val snapshot =
                device.screen.latest(request.snapshotId)
                    ?: throw SavedMapException(SavedMapException.Problem.NOT_APPLICABLE, "${request.snapshotId} is not the device's latest screen snapshot")
            val screen = StepScreen("", TypedValues().read(EvidenceScreen.newBuilder().addAllNodes(snapshot.nodesList).build(), step = true).screen.nodesList, snapshot.displayWidth, snapshot.displayHeight)
            val reply = LocateScreenResponse.newBuilder()
            val located =
                if (request.mapName.isEmpty()) {
                    argument(request.packageName.isNotEmpty()) { "package_name is required with a selection" }
                    argument(request.selection != HistorySelection.getDefaultInstance()) { "selection is required: name the sessions of the map" }
                    daemon.evidence.catchUp(request.clientConnectionId, EvidenceStore.DETACH_WAIT_MS)
                    val key = request.selection to request.packageName
                    following.withLock {
                        val follow = followed.getOrPut(key) { reader.Following(key.first, key.second) }
                        val builder = withContext(Dispatchers.IO) { follow.update() }
                        builder.locate(screen)?.also { reply.setKnown(it.screenId != null).setScreenId(it.screenId ?: builder.nextScreenId) }
                    }
                } else {
                    argument(!request.hasSelection() && request.packageName.isEmpty()) { "give a map_name or a selection, not both" }
                    saved.locate(request.mapName, screen)?.also { reply.setKnown(it.screenId != null).setScreenId(it.screenId.orEmpty()) }
                }
            if (located == null) reply.otherPackage = ScreenLook.frontPackage(screen).orEmpty() else reply.look = located.look
            reply.build()
        }

    override suspend fun compareMaps(request: CompareMapsRequest): CompareMapsResponse =
        mapReply {
            val sides = listOf(request.before, request.after)
            val names = sides.map { packageOf(it) }.filter { it.isNotEmpty() }.distinct()
            argument(names.size <= 1) { "the sides are of two apps: ${names.joinToString(", ")}" }
            withContext(Dispatchers.IO) {
                val app =
                    names.firstOrNull() ?: sides.firstNotNullOfOrNull { reader.mainPackage(it.selection) }
                        ?: throw SavedMapException(SavedMapException.Problem.NOT_APPLICABLE, "The selected history kept no screen of any app")
                MapComparison.of(app) { comparison ->
                    replay(request.before, app, comparison.before)
                    replay(request.after, app, comparison.after)
                }
            }
        }

    /** The app a side names; empty when it names none. */
    private suspend fun packageOf(side: MapSide): String {
        if (side.mapName.isEmpty()) {
            argument(side.selection != HistorySelection.getDefaultInstance()) { "each side needs a map_name or a selection" }
            return side.packageName
        }
        argument(!side.hasSelection() && side.packageName.isEmpty()) { "give a side a map_name or a selection, not both" }
        return saved.packageName(side.mapName)
    }

    private suspend fun replay(
        side: MapSide,
        app: String,
        into: MapComparison.Side,
    ) = if (side.mapName.isEmpty()) {
        reader.replay(side.selection, app, side.appVersion, into)
    } else {
        saved.replay(side.mapName, side.appVersion, into)
    }

    override suspend fun addToMap(request: AddToMapRequest): AddToMapResponse =
        mapReply {
            argument(request.selection != HistorySelection.getDefaultInstance()) { "selection is required: name the sessions to add" }
            val unread = if (request.readScreens) keepScreens(request.selection.connectionIdsList) else emptyList()
            val (map, visits) = saved.add(request.mapName, request.selection, request.packageName, request.crawl.takeIf { request.hasCrawl() })
            AddToMapResponse
                .newBuilder()
                .setMap(map)
                .setAddedVisits(visits)
                .addAllUnreadScreens(unread)
                .build()
        }

    /** Keeps the screen each device of these connections shows, and tells which could not be kept. */
    private suspend fun keepScreens(connectionIds: List<String>): List<UnreadScreen> {
        val step = STEP.get()
        return coroutineScope {
            daemon.attachedDevicesOf(connectionIds).map { device -> async { device to device.keepScreen(step) } }.awaitAll()
        }.mapNotNull { (device, kept) ->
            val screen = kept?.screen?.takeIf { it.status == EvidenceStatus.EVIDENCE_STATUS_MISSING } ?: return@mapNotNull null
            UnreadScreen
                .newBuilder()
                .setSerial(device.deviceSession.serial)
                .setReason(screen.reason)
                .setDetail(screen.detail)
                .build()
        }
    }

    override suspend fun listMaps(request: ListMapsRequest): ListMapsResponse =
        mapReply { ListMapsResponse.newBuilder().addAllMaps(saved.list()).build() }

    override suspend fun editMap(request: EditMapRequest): EditMapResponse =
        mapReply { EditMapResponse.newBuilder().setMap(saved.edit(request)).build() }

    override suspend fun deleteMap(request: DeleteMapRequest): DeleteMapResponse =
        mapReply {
            // The call must not stop the learning when there is no such map.
            saved.packageName(request.mapName)
            daemon.learner.forgetMap(request.mapName)
            saved.delete(request.mapName)
            DeleteMapResponse.getDefaultInstance()
        }

    override suspend fun setLearning(request: SetLearningRequest): SetLearningResponse =
        mapReply { SetLearningResponse.newBuilder().apply { daemon.learner.set(request)?.let(::setApp) }.build() }

    override suspend fun listLearning(request: ListLearningRequest): ListLearningResponse =
        mapReply { ListLearningResponse.newBuilder().addAllApps(daemon.learner.list()).build() }

    override suspend fun getMapPicture(request: GetMapPictureRequest): GetMapPictureResponse =
        mapReply { GetMapPictureResponse.newBuilder().setJpeg(saved.picture(request.mapName, request.evidenceId)).build() }

    override fun exportMap(request: ExportMapRequest): Flow<ExportMapResponse> =
        flow {
            saved.export(request.mapName) { file ->
                Files.newInputStream(file).use { input ->
                    while (true) {
                        val chunk = ByteString.readFrom(input, CHUNK, CHUNK).takeIf { !it.isEmpty } ?: break
                        emit(ExportMapResponse.newBuilder().setChunk(chunk).build())
                    }
                }
            }
        }.catch { error -> throw if (error is IllegalArgumentException) InvalidArgumentException(error.message ?: "invalid request") else error }
            .replies()

    override suspend fun importMap(requests: Flow<ImportMapRequest>): ImportMapResponse =
        mapReply {
            withTempFile("map", ".tapmap", daemon.config.uploads) { file ->
                var name: String? = null
                var received = 0L
                withContext(Dispatchers.IO) {
                    Files.newOutputStream(file).use { out ->
                        requests.collect { part ->
                            when (part.partCase) {
                                ImportMapRequest.PartCase.MAP_NAME -> {
                                    argument(name == null) { "map_name must be sent exactly once, first" }
                                    name = part.mapName
                                }

                                ImportMapRequest.PartCase.CHUNK -> {
                                    argument(name != null) { "map_name must come before any chunk" }
                                    received += part.chunk.size()
                                    argument(received <= SavedMaps.MAX_BYTES) { "the file is larger than all saved maps may be" }
                                    part.chunk.writeTo(out)
                                }

                                ImportMapRequest.PartCase.PART_NOT_SET, null -> {
                                    throw InvalidArgumentException("ImportMapRequest.part must be set")
                                }
                            }
                        }
                    }
                }
                ImportMapResponse.newBuilder().setMap(saved.import(argumentNotNull(name) { "map_name is required" }, file)).build()
            }
        }

    private suspend fun <T> mapReply(block: suspend () -> T): T =
        reply {
            try {
                block()
            } catch (invalid: IllegalArgumentException) {
                throw InvalidArgumentException(invalid.message ?: "invalid request")
            }
        }

    private companion object {
        const val CHUNK = 256 * 1024
        const val FOLLOWED = 4
    }
}
