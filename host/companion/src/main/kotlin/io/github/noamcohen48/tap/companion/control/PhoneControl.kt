package io.github.noamcohen48.tap.companion.control

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import io.github.noamcohen48.tap.companion.R
import io.github.noamcohen48.tap.companion.WirelessHost
import io.github.noamcohen48.tap.companion.withDriver
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.withTimeoutOrNull

/**
 * How Tap controls this phone: through its accessibility service when that is on, and otherwise through
 * Wireless debugging when this phone was paired.
 */
internal class PhoneControl(private val context: Context, private val wireless: WirelessHost) {
    val serviceOn: Boolean get() = PhoneControlService.running.value != null
    val setUp: Boolean get() = serviceOn || switchedOn() || wireless.paired

    /** Why Tap can't control the phone, as far as it knows, or null. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val problem: Flow<String?> = combine(PhoneControlService.running, wireless.problem) { service, _ -> service }
        .mapLatest {
            if (it == null && switchedOn()) delay(START_MS)
            currentProblem
        }
        .distinctUntilChanged()

    val currentProblem: String?
        get() = when {
            serviceOn -> null
            wireless.paired -> wireless.problem.value
            switchedOn() -> context.getString(R.string.control_stopped)
            else -> context.getString(R.string.control_off)
        }

    /** With [wait], after whoever is using Wireless debugging; the service has no such limit. */
    suspend fun <T> use(wait: Boolean = false, block: suspend (PhoneDriver) -> T): T {
        service()?.let { return block(it.driver) }
        check(wireless.paired) { currentProblem ?: context.getString(R.string.control_off) }
        return wireless.withDriver(wait, block)
    }

    /** Android starts the service a moment after Ask Tap itself starts. */
    private suspend fun service(): PhoneControlService? = PhoneControlService.running.value
        ?: if (switchedOn()) withTimeoutOrNull(START_MS) { PhoneControlService.running.filterNotNull().first() } else null

    /** Whether the person has it on. After a crash Android starts it again, first in ten seconds and later each time. */
    private fun switchedOn(): Boolean {
        val name = ComponentName(context, PhoneControlService::class.java)
        return Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty().split(':').any { ComponentName.unflattenFromString(it) == name }
    }

    private companion object {
        const val START_MS = 3_000L
    }
}
