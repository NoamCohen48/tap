package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.DeviceClockMapping

/**
 * Readings of the device's CLOCK_MONOTONIC ([deviceClock], the driver's `DeviceInfo.monotonic_ns`)
 * against the host's [now], taken at the start and the stop of a capture. Each reading's offset is
 * device − midpoint(host before, host after), right to within half the round trip; [mapping]
 * keeps the reading with the smallest round trip and reports how far the offset moved between the
 * start's and the stop's best readings. A [deviceClock] that answers null (no driver, an older
 * one) adds no reading.
 */
internal class DeviceClockReadings(
    private val deviceClock: suspend () -> Long?,
    private val now: () -> Long,
) {
    private data class Reading(
        val deviceMinusHostNs: Long,
        val uncertaintyNs: Long,
    )

    private val readings = mutableListOf<Reading>()
    private var startReadings = 0

    /** Takes [count] readings that count as the start's. */
    suspend fun readStart(count: Int = START_READINGS) {
        repeat(count) { read() }
        synchronized(readings) { startReadings = readings.size }
    }

    /** Takes one reading; the ones after [readStart] count as the stop's. */
    suspend fun read() {
        val before = now()
        val device = deviceClock() ?: return
        val after = now()
        synchronized(readings) { readings += Reading(device - (before + after) / 2, (after - before + 1) / 2) }
    }

    /** The best mapping, or null without any reading. */
    fun mapping(): DeviceClockMapping? {
        val all = synchronized(readings) { readings.toList() }
        val best = all.minByOrNull { it.uncertaintyNs } ?: return null
        val start = all.take(startReadings).minByOrNull { it.uncertaintyNs }
        val stop = all.drop(startReadings).minByOrNull { it.uncertaintyNs }
        return DeviceClockMapping
            .newBuilder()
            .setDeviceMinusHostNs(best.deviceMinusHostNs)
            .setUncertaintyNs(best.uncertaintyNs)
            .apply { if (start != null && stop != null) driftNs = stop.deviceMinusHostNs - start.deviceMinusHostNs }
            .build()
    }

    companion object {
        const val START_READINGS = 3
    }
}
