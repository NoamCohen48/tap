package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.AppMapServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.GetMapRequest
import io.github.noamcohen48.tap.api.v1.GetMapResponse
import io.github.noamcohen48.tap.daemon.appmap.AppMapReader
import io.github.noamcohen48.tap.daemon.core.HistoryReader
import io.github.noamcohen48.tap.daemon.core.TapDaemon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Maps of an app's screens, drawn from kept history (`app_map.proto`, `.docs/app-explorer-redesign.md`). */
class AppMapService(
    daemon: TapDaemon,
) : AppMapServiceGrpcKt.AppMapServiceCoroutineImplBase() {
    private val history = HistoryReader(daemon.retainedLogs, daemon.config.stateDir.resolve("history-logs"))
    private val reader = AppMapReader(history::read, daemon.retainedLogs::evidenceScreen)

    override suspend fun getMap(request: GetMapRequest): GetMapResponse =
        reply {
            try {
                val map = withContext(Dispatchers.IO) { reader.map(request.selection, request.packageName) }
                GetMapResponse.newBuilder().setMap(map).build()
            } catch (invalid: IllegalArgumentException) {
                throw InvalidArgumentException(invalid.message ?: "invalid history selection")
            }
        }
}
