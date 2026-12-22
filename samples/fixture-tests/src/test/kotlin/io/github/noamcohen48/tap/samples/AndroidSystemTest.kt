package io.github.noamcohen48.tap.samples

import io.github.noamcohen48.tap.sdk.AndroidComponent
import io.github.noamcohen48.tap.sdk.AndroidIntent
import io.github.noamcohen48.tap.sdk.AndroidIntentFlag
import io.github.noamcohen48.tap.sdk.Capability
import io.github.noamcohen48.tap.sdk.CapabilityStatus
import io.github.noamcohen48.tap.sdk.TrimMemoryLevel
import io.github.noamcohen48.tap.sdk.StandbyBucket
import io.github.noamcohen48.tap.junit5.TapTest
import io.github.noamcohen48.tap.junit5.tapTest
import io.github.noamcohen48.tap.sdk.Device
import io.github.noamcohen48.tap.sdk.IntentUri
import io.github.noamcohen48.tap.sdk.text
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

@TapTest
class AndroidSystemTest {
    private fun component(name: String): AndroidComponent = AndroidComponent(Fixture.PACKAGE, ".SystemFixture$name")

    @Test
    fun intentEntryPointsAndSystemObservations(device: Device): Unit = tapTest {
        val app = Fixture.launch(device)
        val system = device.android
        val data = "tap-system://fixture/example"
        val opened = system.startIntentActivity(
            AndroidIntent(action = "android.intent.action.VIEW", dataUri = data, mimeType = "text/plain", packageName = Fixture.PACKAGE),
        )
        assertEquals("${Fixture.PACKAGE}.SystemFixtureActivity", opened.activity?.className)
        app.await(text("Intent data: $data")).visible()
        assertTrue(system.activityStack().any { task ->
            task.activities.any { it.component == opened.activity }
        })

        app.element(text("Schedule system work")).tap()
        device.awaitUntil("fixture job is registered") { system.listJobs(Fixture.PACKAGE).any { it.jobId == 274 } }
        device.awaitUntil("fixture alarm is scheduled") { system.listAlarms(Fixture.PACKAGE).isNotEmpty() }
        system.runJob(Fixture.PACKAGE, 274, force = true)
        if (device.info().apiLevel >= 34) {
            device.awaitUntil("fixture job is registered in its namespace") {
                system.listJobs(Fixture.PACKAGE).any { it.jobId == 274 && it.namespace == "system-fixture" }
            }
            system.runJob(Fixture.PACKAGE, 274, namespace = "system-fixture", force = true)
        }

        val receiver = AndroidIntent(
            action = "io.github.noamcohen48.tap.fixture.REFRESH",
            component = component("Receiver"),
            extras = mapOf("fixture_result" to 19),
        )
        assertEquals(19, system.sendBroadcast(receiver))

        val regularService = AndroidIntent(component = component("Service"))
        system.startIntentService(regularService)
        device.awaitUntil("regular fixture service") {
            system.listServices(Fixture.PACKAGE).any {
                it.component.className.endsWith(".SystemFixtureService") && !it.foreground
            }
        }
        assertTrue(system.stopIntentService(regularService))

        val service = AndroidIntent(component = component("Service"), extras = mapOf("fixture_foreground" to true))
        system.startIntentService(service, foreground = true)
        device.awaitUntil("foreground fixture service") {
            system.listServices(Fixture.PACKAGE).any {
                it.component.className.endsWith(".SystemFixtureService") && it.foreground
            }
        }
        assertTrue(system.stopIntentService(service))

        system.setStandbyBucket(Fixture.PACKAGE, StandbyBucket.WORKING_SET)
    }

    @Test
    fun backgroundKillRestoresSavedActivityState(device: Device): Unit = tapTest {
        val app = Fixture.launch(device, ".SystemFixtureActivity")
        app.element(text("Saved count: 0")).tap()
        app.await(text("Saved count: 1")).visible()

        app.background()
        device.awaitUntil("fixture activity saved and stopped") {
            device.android.activityStack().any { task ->
                task.activities.any {
                    it.component.className == "${Fixture.PACKAGE}.SystemFixtureActivity" && it.state == "STOPPED"
                }
            }
        }
        val killed = device.android.killBackgroundApp(Fixture.PACKAGE)
        assertTrue(killed.observedBefore.isNotEmpty())
        assertTrue(killed.stillRunning.isEmpty())
        if (device.capabilities()[Capability.LIST_EXIT_REASONS].status != CapabilityStatus.UNSUPPORTED) {
            val killedPids = killed.observedBefore.map { it.pid }.toSet()
            device.awaitUntil("Android records the fixture process exit") {
                device.android.listExitReasons(Fixture.PACKAGE).any { it.pid in killedPids }
            }
        }
        app.launch(".SystemFixtureActivity")
        app.await(text("Saved count: 1")).visible()
    }

    @Test
    fun trimAndContentIntentReachFixture(device: Device): Unit = tapTest {
        val app = Fixture.launch(device)
        val uri = "content://${Fixture.PACKAGE}.system/payload"
        val launched = device.android.startIntentActivity(
            AndroidIntent(
                action = "android.intent.action.VIEW",
                dataUri = uri,
                mimeType = "text/plain",
                component = component("Activity"),
                extras = mapOf("android.intent.extra.STREAM" to IntentUri(uri)),
                flags = setOf(AndroidIntentFlag.GRANT_READ_URI_PERMISSION),
            ),
        )
        assertEquals("${Fixture.PACKAGE}.SystemFixtureActivity", launched.activity?.className)
        app.await(text("Read grant: true, matching stream: true, payload: Tap system fixture")).visible()
        device.android.sendTrimMemory(Fixture.PACKAGE, TrimMemoryLevel.RUNNING_MODERATE)
        app.await(text("Trim level: 5")).visible()
    }

    @Test
    fun dozeAndBatterySimulation(device: Device): Unit = tapTest {
        device.android.unplugBattery()
        device.android.setBatteryLevel(42)
        device.android.setDoze(true)
        device.android.setDoze(false)
    }
}
