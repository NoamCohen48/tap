package io.github.noamcohen48.tap.samples

import io.github.noamcohen48.tap.junit5.TapTest
import io.github.noamcohen48.tap.junit5.tapTest
import io.github.noamcohen48.tap.sdk.Device
import io.github.noamcohen48.tap.sdk.EvidenceMissingReason
import io.github.noamcohen48.tap.sdk.EvidenceMoment
import io.github.noamcohen48.tap.sdk.EvidencePolicy
import io.github.noamcohen48.tap.sdk.HistoryPayload
import io.github.noamcohen48.tap.sdk.HistoryQuery
import io.github.noamcohen48.tap.sdk.HistorySelection
import io.github.noamcohen48.tap.sdk.WaitTimeoutException
import io.github.noamcohen48.tap.sdk.res
import io.github.noamcohen48.tap.sdk.text
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** The screen a failed step left, read on a device. */
@TapTest
class EvidenceTest {
    @Test
    fun aTimeoutShowsTheScreenItEndedOnNotTheNextOne(device: Device): Unit {
        tapTest {
            val app = Fixture.launch(device)
            app.await(res("view_button")).visible()
            val timeout = assertFailsSuspend<WaitTimeoutException> { app.await(text("Never shown"), 1.seconds).visible() }
            // Sent at once, and still too late to change what the evidence shows.
            device.pressHome()
            val evidence = device.evidence(timeout)
            assertTrue(evidence.screen!!.nodes.any { it.text == "Fault taps: 0" })
            assertNotNull(evidence.image)
            assertEquals(0, evidence.commandsBetween)
        }
    }

    @Test
    fun aSecureWindowHasAScreenAndNoPicture(device: Device): Unit {
        tapTest {
            val app = Fixture.launch(device, ".SecureActivity")
            app.await(text("Account 12")).visible()
            val evidence = device.evidence(device.captureEvidence())
            assertNull(evidence.image)
            assertEquals(EvidenceMissingReason.SECURE_WINDOW, evidence.imagePart.reason)
            assertTrue(evidence.screen!!.nodes.any { it.text == "Account 12" })
        }
    }

    @Test
    fun everyInputIsKeptWithTheScreenItWasMadeOn(device: Device): Unit {
        tapTest {
            val app = Fixture.launch(device)
            app.await(res("view_button")).visible()
            device.setEvidencePolicy(EvidencePolicy(beforeInput = true))
            app.element(res("view_button")).tap()
            device.setEvidencePolicy(EvidencePolicy())
            val selection = HistorySelection(connectionIds = listOf(device.ownerConnection.id), serials = listOf(device.serial))
            val kept =
                device.ownerConnection.client.history
                    .read(HistoryQuery(selection, newestFirst = true)) // The connection is the whole run's.
                    .entries
                    .reversed()
                    .mapNotNull { (it.payload as? HistoryPayload.Evidence)?.value }
            assertEquals(listOf(EvidenceMoment.BEFORE_INPUT, EvidenceMoment.CLOSING), kept.map { it.moment })
            val before = device.evidence(kept.first().evidenceId)
            assertTrue(before.screen!!.nodes.any { it.text == "Fault taps: 0" })
            assertNotNull(kept.first().target?.touch)
        }
    }
}
