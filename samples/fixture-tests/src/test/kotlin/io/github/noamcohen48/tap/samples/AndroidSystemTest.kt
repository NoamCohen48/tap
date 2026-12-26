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
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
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
    }

    /** Needs a device with app standby on: images with power management off, such as redroid, exempt every app. */
    @Test
    fun standbyBucketCanBeSet(device: Device): Unit = tapTest {
        Fixture.launch(device)
        device.android.setStandbyBucket(Fixture.PACKAGE, StandbyBucket.WORKING_SET)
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
    fun fragmentStackFollowsNavigation(device: Device): Unit = tapTest {
        val app = Fixture.launch(device, ".FragmentStackActivity")
        app.await(text("Open list")).visible()
        app.element(text("Open list")).tap()
        app.await(text("Open details")).visible()
        app.element(text("Open details")).tap()
        app.await(text("Reviews")).visible()

        val activity = device.android.fragmentStack(Fixture.PACKAGE).first()
        assertEquals("${Fixture.PACKAGE}.FragmentStackActivity", activity.component.className)
        val manager = checkNotNull(activity.fragmentManager)
        assertEquals(
            listOf("StackDetailsFragment" to true, "StackListFragment" to false, "StackHomeFragment" to false),
            manager.fragments.map { it.className to it.added },
        )
        assertEquals(listOf(null, "list", "home"), manager.fragments.map { it.tag })
        assertEquals(listOf(true, false, false), manager.fragments.map { it.resumed })
        assertEquals(listOf(null, "list"), manager.backStack.map { it.name })
        assertEquals(listOf("REMOVE" to "StackListFragment", "ADD" to "StackDetailsFragment"), manager.backStack.first().operations.map { it.action to it.className })
        assertEquals("reviews", manager.fragments.first().children?.fragments?.single()?.tag)

        device.pressBack()
        app.await(text("Open details")).visible()
        val after = checkNotNull(device.android.fragmentStack(Fixture.PACKAGE).first().fragmentManager)
        assertEquals(listOf("StackListFragment", "StackHomeFragment"), after.fragments.map { it.className })
        assertEquals(listOf("list"), after.backStack.map { it.name })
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

    @Test
    fun usageReadsFollowWhatTheAppTakesAndReleases(device: Device): Unit = tapTest {
        val app = Fixture.launch(device, ".UsageActivity")
        app.grantPermission("android.permission.RECORD_AUDIO")
        app.grantPermission("android.permission.ACCESS_FINE_LOCATION")
        val system = device.android
        assertNothingUsed(device)

        app.element(text("Take everything")).tap()
        app.await(text("Usage: everything")).visible()

        val lock = system.listWakeLocks(Fixture.PACKAGE).single { it.tag == "tap:usage" }
        assertEquals("PARTIAL_WAKE_LOCK", lock.level)
        assertFalse(lock.onBehalf)
        assertFalse(lock.disabled)
        assertTrue(assertNotNull(lock.heldMs) in 0..60_000)

        device.awaitUntil("Android lists the player and recorder as running") {
            val audio = system.audioUsage(Fixture.PACKAGE)
            audio.players.any { it.state == "started" && it.usage == "USAGE_MEDIA" } &&
                audio.recorders.any { it.active && it.source == "MIC" }
        }
        // The audio server's own locks, held for the app.
        assertTrue(system.listWakeLocks(Fixture.PACKAGE).any { it.onBehalf })
        val focus = system.audioUsage(Fixture.PACKAGE).focus.single()
        assertEquals("GAIN", focus.gain)
        assertNull(focus.loss)

        val requests = system.listLocationRequests(Fixture.PACKAGE).filter { !it.onBehalf }.associateBy { it.provider }
        assertEquals(setOf("gps", "passive"), requests.keys)
        assertEquals(5_000, requests.getValue("gps").intervalMs)
        assertEquals(Fixture.PACKAGE, requests.getValue("gps").requesterPackage)
        assertNull(requests.getValue("passive").intervalMs)

        val listener = system.listSensorListeners(Fixture.PACKAGE).single()
        assertTrue(listener.listener.startsWith("${Fixture.PACKAGE}.UsageActivity"), listener.toString())

        val recording = system.listAppOps(Fixture.PACKAGE).single { it.name == "RECORD_AUDIO" }
        // API 29 does not say whether an operation runs.
        val saysRunning = device.info().apiLevel >= 30
        assertEquals(if (saysRunning) true else null, recording.running)
        assertNotNull(recording.lastAccessAgoMs)

        app.element(text("Release everything")).tap()
        app.await(text("Usage: none")).visible()
        assertNothingUsed(device)
        assertEquals(if (saysRunning) false else null, system.listAppOps(Fixture.PACKAGE).single { it.name == "RECORD_AUDIO" }.running)
    }

    /** Waits, because Android gives some of it back late: the audio server keeps its wake lock for seconds. */
    private suspend fun assertNothingUsed(device: Device) {
        val pkg = Fixture.PACKAGE
        val system = device.android
        device.awaitUntil("no wake lock") { system.listWakeLocks(pkg).isEmpty() }
        device.awaitUntil("no audio") { system.audioUsage(pkg).run { players.isEmpty() && recorders.isEmpty() && focus.isEmpty() } }
        device.awaitUntil("no location request") { system.listLocationRequests(pkg).isEmpty() }
        device.awaitUntil("no sensor listener") { system.listSensorListeners(pkg).isEmpty() }
    }
}
