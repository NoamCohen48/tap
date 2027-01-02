package io.github.noamcohen48.tap.daemon.core

import io.github.noamcohen48.tap.host.Adb
import io.github.noamcohen48.tap.host.AdbDeviceState
import io.github.noamcohen48.tap.host.AdbReapUncertainException
import io.github.noamcohen48.tap.host.DeviceBusyException
import io.github.noamcohen48.tap.host.DeviceDoctor
import io.github.noamcohen48.tap.host.DeviceProperties
import io.github.noamcohen48.tap.host.ForeignJournalException
import io.github.noamcohen48.tap.host.JournalState
import io.github.noamcohen48.tap.host.SessionJournal
import io.github.noamcohen48.tap.host.SessionJournalStore
import io.github.noamcohen48.tap.host.isOfAnotherDevice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

sealed class DeviceStatus {
    object Free : DeviceStatus()

    /** Locked by a live attached device: [ownerConnectionId] when it is one of ours, null for another process. */
    data class Held(
        val ownerConnectionId: String?,
    ) : DeviceStatus()

    /**
     * Out of service. [retryOnAttach]: only saved device settings did not read back, and attach
     * writes them again first. [inspected]: a session attached it to inspect it, held by
     * [ownerConnectionId] when that is one of ours.
     */
    data class Quarantined(
        val reason: String,
        val retryOnAttach: Boolean = false,
        val inspected: Boolean = false,
        val ownerConnectionId: String? = null,
    ) : DeviceStatus()

    /** Listed by ADB but not usable: [state] OFFLINE, UNAUTHORIZED or OTHER ([raw] is adb's text). */
    data class Unavailable(
        val state: AdbDeviceState,
        val raw: String,
    ) : DeviceStatus()
}

/**
 * One row of [TapDaemon.devices]: a serial ADB lists, what the lock and journal say about it,
 * and what the device is (null while offline or unreadable).
 */
data class DeviceEntry(
    val serial: String,
    val status: DeviceStatus,
    val properties: DeviceProperties? = null,
)

/** What ADB lists, with what the journal, the per-serial lock and the device itself say about each. */
internal class DeviceDirectory(
    private val config: DaemonConfig,
    /** The devices attached through this daemon at the moment. */
    private val attached: () -> List<AttachedDevice>,
) {
    // What each online serial is, read once; a serial that leaves the online list is forgotten
    // (it may come back as another device or rebooted into another build).
    private val deviceProperties = java.util.concurrent.ConcurrentHashMap<String, DeviceProperties>()

    /** Every device ADB lists with what the journal and the per-serial lock say about it. */
    suspend fun devices(): List<DeviceEntry> {
        val listed = config.adb.deviceStates()
        val live = attached()
        val online = listed.filter { it.state == AdbDeviceState.ONLINE }.map { it.serial }.toSet()
        deviceProperties.keys.retainAll(online)
        coroutineScope {
            online
                .filter { !deviceProperties.containsKey(it) }
                .map { serial -> async { readProperties(serial)?.let { deviceProperties[serial] = it } } }
                .awaitAll()
        }
        return listed.map { device ->
            val serial = device.serial
            if (device.state !=
                AdbDeviceState.ONLINE
            ) {
                return@map DeviceEntry(serial, DeviceStatus.Unavailable(device.state, device.rawState))
            }
            val store = SessionJournalStore(config.journalRoot, serial)
            val owner = live.firstOrNull { it.deviceSession.serial == serial }?.ownerConnectionId
            val status =
                quarantine(store)?.let { if (it.inspected) it.copy(ownerConnectionId = owner) else it }
                    ?: live.firstOrNull { it.deviceSession.serial == serial }?.let { DeviceStatus.Held(it.ownerConnectionId) }
                    ?: if (store.isLeased()) DeviceStatus.Held(null) else DeviceStatus.Free
            DeviceEntry(serial, status, deviceProperties[serial])
        }
    }

    /**
     * [DeviceDoctor.unquarantine] on [serial]; a device another session (of any process) holds is
     * [DeviceBusyException]. Attaches never race it: both take the per-serial lock.
     */
    suspend fun unquarantine(serial: String): DeviceDoctor.UnquarantineOutcome.Unquarantined? =
        when (val outcome = DeviceDoctor.unquarantine(config.adb, config.journalRoot, serial)) {
            DeviceDoctor.UnquarantineOutcome.InUse -> throw DeviceBusyException(serial, 0)
            DeviceDoctor.UnquarantineOutcome.NotQuarantined -> null
            is DeviceDoctor.UnquarantineOutcome.Unquarantined -> outcome.also { config.log("$serial unquarantined (was: ${it.reason})") }
        }

    /** [Adb.deviceProperties], or null when the device does not answer: listing never fails on one device. */
    private suspend fun readProperties(serial: String): DeviceProperties? =
        try {
            config.adb.deviceProperties(serial)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            config.log("device properties of $serial unreadable: ${error.message}")
            null
        }

    /** Whether attach lifts the quarantine in [record], because another device is at the serial now. */
    private suspend fun isOfAnotherDevice(record: SessionJournal): Boolean =
        try {
            record.isOfAnotherDevice(config.adb)
        } catch (uncertain: AdbReapUncertainException) {
            config.log("device identity of ${record.serial} unreadable: ${uncertain.message}")
            false
        }

    /** The quarantine, or null when usable. An unreadable journal is not "free": attach would fail on it. */
    private suspend fun quarantine(store: SessionJournalStore): DeviceStatus.Quarantined? =
        runCatching {
            store
                .read()
                ?.takeUnless { it.state == JournalState.QUARANTINED && isOfAnotherDevice(it) }
                ?.let { record ->
                    when {
                        record.state == JournalState.QUARANTINED -> {
                            DeviceStatus.Quarantined(record.quarantineReason ?: "QUARANTINED", retryOnAttach = record.restoreRetryable)
                        }

                        // Inspected while a session holds it; a crashed inspection is plainly quarantined.
                        record.inspectedQuarantine != null -> {
                            DeviceStatus.Quarantined(checkNotNull(record.inspectedQuarantine), inspected = store.isLeased())
                        }

                        else -> {
                            null
                        }
                    }
                }
        }.getOrElse {
            if (it is CancellationException) throw it
            // The open session of a newer daemon, whose record this one cannot read: in use, not broken.
            if (it is ForeignJournalException && store.isLeased()) return null
            DeviceStatus.Quarantined("journal unreadable: ${it.message ?: it}")
        }
}
