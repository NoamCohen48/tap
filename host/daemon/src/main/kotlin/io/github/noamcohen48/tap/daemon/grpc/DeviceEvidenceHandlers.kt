package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.AcknowledgeAppDeathsRequest
import io.github.noamcohen48.tap.api.v1.AcknowledgeAppDeathsResponse
import io.github.noamcohen48.tap.api.v1.DeviceLogsRequest
import io.github.noamcohen48.tap.api.v1.DeviceLogsResponse
import io.github.noamcohen48.tap.api.v1.DriverLogRequest
import io.github.noamcohen48.tap.api.v1.DriverLogResponse
import io.github.noamcohen48.tap.api.v1.ListAppDeathsRequest
import io.github.noamcohen48.tap.api.v1.ListAppDeathsResponse
import io.github.noamcohen48.tap.daemon.core.AppDeaths
import io.github.noamcohen48.tap.daemon.core.DeviceEvidence
import io.github.noamcohen48.tap.daemon.core.TapDaemon
import io.grpc.Context
import java.util.concurrent.TimeUnit

/** The RPCs that read what the driver and Android logged, app deaths included. None needs a usable driver. */
internal class DeviceEvidenceHandlers(
    private val daemon: TapDaemon,
) {
    suspend fun driverLog(request: DriverLogRequest): DriverLogResponse =
        reply {
            DriverLogResponse
                .newBuilder()
                .addAllLines(daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId, requireDriver = false).driverLog.snapshot())
                .build()
        }

    /** The attachment's record of crashes and ANRs ([AppDeaths]); readable without a usable driver. */
    suspend fun listAppDeaths(request: ListAppDeathsRequest): ListAppDeathsResponse =
        reply {
            argument(request.afterSequence >= 0) { "after_sequence must not be negative" }
            argument(request.settleMs in 0..MAX_SETTLE_MS) { "settle_ms must be 0 to $MAX_SETTLE_MS" }
            argument(request.waitMs in 0..MAX_DEATH_WAIT_MS) { "wait_ms must be 0 to $MAX_DEATH_WAIT_MS" }
            val attachedDevice =
                daemon.attachedDevice(
                    request.attachedDeviceId,
                    request.clientConnectionId,
                    requireDriver = false,
                    inUse =
                        request.waitMs == 0L,
                )
            val deaths = attachedDevice.appDeaths
            deaths.settle(request.settleMs)
            if (request.waitMs > 0 && !deaths.awaitRecordAfter(request.afterSequence, request.waitMs)) {
                // The attachment ended while waiting: answer as for any device no longer attached.
                daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId, requireDriver = false, inUse = false)
            }
            // A sequence-only call still catches up first, so its sequence counts what is logged.
            val listed =
                deaths.list(
                    if (request.sequenceOnly) Long.MAX_VALUE else request.afterSequence,
                    request.packageName.takeIf {
                        request.hasPackageName()
                    },
                )
            ListAppDeathsResponse
                .newBuilder()
                .addAllDeaths(listed.deaths)
                .setLastSequence(listed.lastSequence)
                .build()
        }

    suspend fun acknowledgeAppDeaths(request: AcknowledgeAppDeathsRequest): AcknowledgeAppDeathsResponse =
        reply {
            val attachedDevice = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId, requireDriver = false)
            attachedDevice.appDeaths.acknowledge(request.sequencesList)
            AcknowledgeAppDeathsResponse.getDefaultInstance()
        }

    suspend fun deviceLogs(request: DeviceLogsRequest): DeviceLogsResponse =
        reply {
            // Asked for most when the driver is gone, and read without it.
            val attachedDevice = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId, requireDriver = false)
            val remainingMs = Context.current().deadline?.timeRemaining(TimeUnit.MILLISECONDS)
            val evidence =
                DeviceEvidence.collect(
                    daemon.config.adb,
                    attachedDevice.deviceSession.serial,
                    attachedDevice.attachedAtEpochSeconds,
                    attachedDevice.eventRedactor,
                    DeviceEvidence.partTimeoutMs(remainingMs),
                    attachedDevice.logs,
                )
            DeviceLogsResponse
                .newBuilder()
                .setLogcat(evidence.logcat)
                .setLogcatTruncated(evidence.logcatTruncated)
                .setCrashes(evidence.crashes)
                .setActivities(evidence.activities)
                .setWindows(evidence.windows)
                .build()
        }
}

/** The longest `ListAppDeathsRequest.settle_ms`. */
private const val MAX_SETTLE_MS = 5_000L

/** The longest `ListAppDeathsRequest.wait_ms`; a client waiting longer asks again. */
private const val MAX_DEATH_WAIT_MS = 600_000L
