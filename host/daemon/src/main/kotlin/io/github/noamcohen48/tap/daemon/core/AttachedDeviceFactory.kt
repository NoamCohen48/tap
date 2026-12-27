package io.github.noamcohen48.tap.daemon.core

import io.github.noamcohen48.tap.daemon.appmap.AppLearner
import io.github.noamcohen48.tap.host.AudioSettings
import io.github.noamcohen48.tap.host.ScrcpyRecorder

/** Builds an [AttachedDevice] with its recordings and logs, and what of them is kept in the history. */
internal class AttachedDeviceFactory(
    private val config: DaemonConfig,
    private val deps: DaemonDeps,
    private val retainedLogs: RetainedLogs,
    private val evidence: EvidenceStore,
    private val learner: AppLearner,
    private val video: SharedVideo,
    private val sharedAudio: SharedAudio,
) {
    /** The attachment [attachedId] of [device] to [owner]; [logArchive] keeps its log when it captures one. */
    fun create(
        attachedId: String,
        owner: ConnectedClient,
        serial: String,
        device: DaemonDeviceSession,
        options: TapDaemon.AttachDeviceOptions,
        log: DriverLogBuffer,
        attachedAt: Long?,
        logArchive: RetainedLogs.Archive?,
    ): AttachedDevice {
        val attachedDevice =
            AttachedDevice(
                attachedId,
                owner.id,
                device,
                options.defaultTimeoutMs,
                log,
                owner.events,
                DeviceRecordings(serial) {
                    DeviceRecording(
                        serial,
                        config.stateDir,
                        deps.scrcpyLaunch?.let {
                            ScrcpyRecorder(serial, config.stateDir, config.scrcpy, config.adb.executable, it)
                        } ?: ScrcpyRecorder(serial, config.stateDir, config.scrcpy, config.adb.executable),
                        video.takeIf { config.scrcpyServer != null },
                        config.scrcpyServer?.let {
                            { settings: AudioSettings -> sharedAudio.recordingSource(serial, settings) }
                        },
                        config.log,
                        scrcpyServer = config.scrcpyServer,
                    )
                },
                attachedAt,
                AppDeaths(config.adb, serial, attachedAt, config.log),
                if (options.captureLogs) {
                    DeviceLog(installedPackages = {
                        config.adb.packages.packageUids(serial)
                    }, retained = retainedLogs, archive = logArchive)
                } else {
                    null
                },
                evidence,
                options.evidence,
                if (options.learn) learner.apps::active else ({ emptyMap() }),
                options.learn,
            )
        val redactor = attachedDevice.eventRedactor
        val deathArchive = retainedLogs.archive(owner.id, owner.id)
        attachedDevice.appDeaths.onGap = { reason ->
            runCatching { retainedLogs.interruption(deathArchive, "$serial: $reason") }
        }
        attachedDevice.appDeaths.onRecord = { death ->
            try {
                val receipt =
                    io.github.noamcohen48.tap.api.v1.HistoryDeath
                        .newBuilder()
                        .setAttachedDeviceId(attachedId)
                        .setSerial(serial)
                        .setDeath(death)
                        .build()
                retainedLogs.appendDeath(deathArchive, receipt) { durableDeath(it, redactor) }
            } catch (_: Exception) {
                runCatching {
                    retainedLogs.close(
                        deathArchive,
                        "durable app-death capture failed; evidence is incomplete",
                    )
                }
            }
        }
        val previousRedaction = redactor.changed
        redactor.changed = {
            val connectionArchive = retainedLogs.archive(owner.id, owner.id)
            // Before the other archive is rewritten, so that a daemon that ends in between leaves this one withheld.
            runCatching { retainedLogs.beginRedaction(connectionArchive) }
            try {
                previousRedaction()
            } finally {
                // One archive that failed must not leave the other with the secret.
                retainedLogs.redact(connectionArchive) { entry ->
                    if (entry.hasEvent() &&
                        entry.event.attachedDeviceId == attachedId
                    ) {
                        entry.toBuilder().setEvent(durableEvent(entry.event, redactor)).build()
                    } else if (entry.hasDeath() && entry.death.attachedDeviceId == attachedId) {
                        entry.toBuilder().setDeath(durableDeath(entry.death, redactor)).build()
                    } else if (entry.hasEvidence() && entry.evidence.evidence.attachedDeviceId == attachedId) {
                        entry.toBuilder().setEvidence(retainedLogs.redactEvidence(connectionArchive, entry.evidence, redactor::redact)).build()
                    } else {
                        entry
                    }
                }
            }
        }
        return attachedDevice
    }
}
