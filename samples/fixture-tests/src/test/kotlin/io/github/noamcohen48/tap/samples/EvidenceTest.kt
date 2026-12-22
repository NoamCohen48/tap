package io.github.noamcohen48.tap.samples

import io.github.noamcohen48.tap.junit5.TapTest
import io.github.noamcohen48.tap.junit5.tapTest
import io.github.noamcohen48.tap.sdk.Device
import io.github.noamcohen48.tap.sdk.EvidenceMissingReason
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
}
