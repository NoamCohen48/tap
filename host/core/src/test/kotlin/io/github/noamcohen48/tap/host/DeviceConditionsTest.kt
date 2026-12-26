package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.protocol.Responses
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class DeviceConditionsTest : DeviceSessionFixture() {
    @Test
    fun `Android battery captures live baseline before changing and resets on close`() = runBlocking<Unit> {
        openWithState("android-battery", FakeDeviceState(emptyMap())) { session, adb ->
            var simulated = false
            var level = 87
            val base = adb.responder
            adb.responder = { serial, command ->
                when (command) {
                    "shell dumpsys battery" -> ok(androidBatteryDump(simulated, level))
                    "shell cmd battery set level 42" -> {
                        assertEquals(listOf(SavedState(StateKey.AndroidBattery.id, "live")), journalStore().read()?.savedState)
                        simulated = true
                        level = 42
                        ok("")
                    }
                    "shell cmd battery reset" -> {
                        simulated = false
                        level = 87
                        ok("")
                    }
                    else -> base?.invoke(serial, command)
                }
            }
            session.androidSystem.setBatteryLevel(42)
            assertTrue(simulated)
            session.close()
            assertFalse(simulated)
            assertEquals(87, level)
        }
    }

    @Test
    fun `conditions capture the first value, journal it and close restores it`() =
        runBlocking<Unit> {
            val animations = StateKey.ANIMATIONS
            val state =
                FakeDeviceState(
                    mapOf(animations[0] to "1.0", animations[1] to "1.0", StateKey.FONT_SCALE to "1.1", StateKey.NightMode.id to "no"),
                )
            openWithState("session-conditions", state) { session, _ ->
                session.conditions.setAnimations(false)
                session.conditions.setFontScale(1.3f)
                session.conditions.setFontScale(1.5f)
                session.conditions.setDarkMode(true)
                session.conditions.setDensity(320)
                session.app("com.example").setLocales(listOf("fr-fr", "en"))
                assertEquals(listOf("fr-FR", "en"), session.app("com.example").locales())
                assertEquals("0", state.values[animations[2]])
                assertEquals("1.5", state.values[StateKey.FONT_SCALE])
                assertEquals("yes", state.values[StateKey.NightMode.id])
                assertEquals("320", state.values[StateKey.Density.id])

                val journaled = journalStore().read()?.savedState.orEmpty()
                assertEquals(
                    animations.zip(listOf("1.0", "1.0", null)).map { SavedState(it.first, it.second) } +
                        listOf(
                            SavedState(StateKey.FONT_SCALE, "1.1"),
                            SavedState(StateKey.NightMode.id, "no"),
                            SavedState(StateKey.Density.id, null),
                            SavedState(StateKey.AppLocales("com.example").id, ""),
                        ),
                    journaled,
                )

                session.close(timeoutMs = 5_000)
                assertEquals(
                    mapOf(
                        animations[0] to "1.0",
                        animations[1] to "1.0",
                        animations[2] to null,
                        StateKey.FONT_SCALE to "1.1",
                        StateKey.NightMode.id to "no",
                        StateKey.Density.id to null,
                        StateKey.AppLocales("com.example").id to "",
                    ),
                    state.values,
                )
                val closed = journalStore().read()
                assertEquals(JournalState.CLOSED, closed?.state)
                assertEquals(emptyList(), closed?.savedState)
                val file =
                    java.util.Base64
                        .getUrlEncoder()
                        .withoutPadding()
                        .encodeToString(serial.encodeToByteArray()) + ".json"
                assertFalse("savedState" in Files.readString(tempDir.resolve("sessions").resolve(file)))
            }
        }

    @Test
    fun `network switches capture all three, airplane mode goes first and comes back first`() =
        runBlocking<Unit> {
            val state = FakeDeviceState(mapOf(FakeDeviceState.AIRPLANE to "0", FakeDeviceState.WIFI to "1", FakeDeviceState.DATA to "1"))
            openWithState("session-network", state) { session, adb ->
                session.conditions.setNetwork(airplaneMode = true, wifi = true, mobileData = false)
                assertEquals(
                    listOf("1", "2", "0"),
                    listOf(FakeDeviceState.AIRPLANE, FakeDeviceState.WIFI, FakeDeviceState.DATA).map { state.values[it] },
                )
                val writes = adb.calls.filter { "airplane-mode" in it || "svc" in it }
                assertTrue(writes.first().endsWith("airplane-mode enable"), "$writes")
                assertEquals(
                    listOf(
                        SavedState(StateKey.Network.WIFI.id, "1"),
                        SavedState(StateKey.Network.MOBILE_DATA.id, "1"),
                        SavedState(StateKey.Network.AIRPLANE.id, "0"),
                    ),
                    journalStore().read()?.savedState,
                )
                session.conditions.setNetwork(wifi = false, airplaneMode = null, mobileData = null)
                assertEquals("0", state.values[FakeDeviceState.WIFI])

                val before = adb.calls.size
                session.close(timeoutMs = 5_000)
                val restores = adb.calls.drop(before).filter { "airplane-mode" in it || "svc" in it }
                assertTrue(restores.first().endsWith("airplane-mode disable"), "$restores")
                assertEquals(
                    listOf("0", "1", "1"),
                    listOf(FakeDeviceState.AIRPLANE, FakeDeviceState.WIFI, FakeDeviceState.DATA).map { state.values[it] },
                )
                assertEquals(JournalState.CLOSED, journalStore().read()?.state)
            }
        }

    @Test
    fun `the device locale goes through the driver receiver, is read back and comes back on detach`() =
        runBlocking<Unit> {
            val state = FakeDeviceState(productLocale = "en-GB")
            openWithState("session-system-locale", state) { session, adb ->
                session.conditions.setSystemLocales(listOf("fr-fr", "en-US"))
                assertEquals("fr-FR,en-US", state.values[FakeDeviceState.SYSTEM_LOCALES])
                assertTrue(adb.calls.any { "pm grant $DRIVER_PACKAGE android.permission.CHANGE_CONFIGURATION" in it }, "${adb.calls}")
                assertTrue(adb.calls.any { "appops set $DRIVER_PACKAGE WRITE_SETTINGS allow" in it }, "${adb.calls}")
                // Never set before: the build's locale is what was there.
                assertEquals(listOf(SavedState(StateKey.SystemLocales.id, "en-GB")), journalStore().read()?.savedState)
                session.conditions.setSystemLocales(listOf("de-DE"))

                session.close(timeoutMs = 5_000)
                assertEquals("en-GB", state.values[FakeDeviceState.SYSTEM_LOCALES])
                assertEquals(JournalState.CLOSED, journalStore().read()?.state)
            }
        }

    @Test
    fun `a locale the receiver refuses is a failure, and nothing changed stays captured`() =
        runBlocking<Unit> {
            val state = FakeDeviceState(mapOf(FakeDeviceState.SYSTEM_LOCALES to "en-US"), localeReceiverFails = true)
            openWithState("session-system-locale-refused", state) { session, _ ->
                val error = assertFailsWith<AdbCommandException> { session.conditions.setSystemLocales(listOf("fr-FR")) }
                assertTrue("result=2" in error.message.orEmpty(), error.message)
                assertFailsWith<IllegalArgumentException> { session.conditions.setSystemLocales(emptyList()) }
                assertFailsWith<IllegalArgumentException> { session.conditions.setSystemLocales(listOf("not a tag")) }
                assertEquals("en-US", state.values[FakeDeviceState.SYSTEM_LOCALES])
            }
        }

    @Test
    fun `mock providers read from both dumpsys layouts and keep the ones the device already had`() =
        runBlocking<Unit> {
            for (legacy in listOf(false, true)) {
                val state = FakeDeviceState(mapOf(StateKey.DRIVER_MOCK_LOCATION to "allow")).apply { legacyLocationDump = legacy }
                val adb = FakeAdb().apply { responder = { _, command -> state.answer(command) } }
                state.mockProviders += setOf("network")
                assertEquals("network", adb.state.read("serial", StateKey.MockLocationProviders.id))
                state.mockProviders += setOf("gps", "fused")
                assertEquals("fused,gps,network", adb.state.read("serial", StateKey.MockLocationProviders.id))
                // Another tool's test provider from before the session stays.
                adb.state.restore("serial", listOf(SavedState(StateKey.MockLocationProviders.id, "network")))
                assertEquals(setOf("network"), state.mockProviders)
            }
        }

    @Test
    fun `a mock location makes the driver the mock app, turns location on and both come back on detach`() =
        runBlocking<Unit> {
            val state = FakeDeviceState(mapOf(StateKey.LOCATION_MODE to "0"))
            openWithDriver("session-location", state) { session, _, fake ->
                val setting = async(Dispatchers.IO) { session.conditions.setLocation(48.8584, 2.2945, 3.5f, null) }
                val (frame, request) = withTimeout(5_000) { fake.nextRequest() }
                assertEquals(48.8584, request.command.setLocation.latitude)
                assertTrue(request.command.setLocation.hasAccuracyM() && !request.command.setLocation.hasAltitudeM())
                // The app-op and location are on before the driver is asked.
                assertEquals("allow", state.values[StateKey.DRIVER_MOCK_LOCATION])
                assertEquals("3", state.values[StateKey.LOCATION_MODE])
                // As the driver does: gps and network become test providers, which outlive it.
                state.mockProviders += setOf("gps", "network")
                fake.respond(frame.requestId, Responses.done())
                setting.await()
                assertEquals(
                    listOf(
                        SavedState(StateKey.LOCATION_MODE, "0"),
                        SavedState(StateKey.DRIVER_MOCK_LOCATION, "default"),
                        SavedState(StateKey.MockLocationProviders.id, ""),
                    ),
                    journalStore().read()?.savedState,
                )

                session.close(timeoutMs = 5_000)
                assertEquals(emptySet(), state.mockProviders)
                // Removed while the driver still had the app-op, which is restored after.
                val removed = state.writes.indexOf("mock-providers-removed=gps,network")
                assertTrue(
                    removed >= 0 && removed < state.writes.lastIndexOf("${StateKey.DRIVER_MOCK_LOCATION}=default"),
                    "${state.writes}",
                )
                assertEquals("0", state.values[StateKey.LOCATION_MODE])
                assertEquals("default", state.values[StateKey.DRIVER_MOCK_LOCATION])
                assertEquals(JournalState.CLOSED, journalStore().read()?.state)
            }
        }

    @Test
    fun `the soft keyboard setting is read back and restored`() =
        runBlocking<Unit> {
            val state = FakeDeviceState(mapOf(StateKey.SHOW_IME_WITH_HARD_KEYBOARD to "0"))
            openWithState("session-ime-with-hard-keyboard", state) { session, _ ->
                session.conditions.setShowImeWithHardKeyboard(true)
                assertEquals("1", state.values[StateKey.SHOW_IME_WITH_HARD_KEYBOARD])
                state.stuck += StateKey.SHOW_IME_WITH_HARD_KEYBOARD
                assertFailsWith<DeviceSettingException> { session.conditions.setShowImeWithHardKeyboard(false) }
                state.stuck.clear()
                session.close(timeoutMs = 5_000)
                assertEquals("0", state.values[StateKey.SHOW_IME_WITH_HARD_KEYBOARD])
            }
        }

    @Test
    fun `stay awake and the accessibility display settings are read back and restored`() =
        runBlocking<Unit> {
            val state = FakeDeviceState(mapOf(StateKey.STAY_AWAKE to "3"))
            openWithState("session-a11y-display", state) { session, _ ->
                session.conditions.setStayAwake(false)
                session.conditions.setAccessibilityDisplay(highContrastText = true, colorInversion = null, boldText = true)
                assertEquals("0", state.values[StateKey.STAY_AWAKE])
                assertEquals("1", state.values[StateKey.HIGH_CONTRAST_TEXT])
                assertEquals("300", state.values[StateKey.BOLD_TEXT])
                assertFalse(StateKey.COLOR_INVERSION in state.values)
                assertFailsWith<IllegalArgumentException> { session.conditions.setAccessibilityDisplay(null, null, null) }
                state.stuck += StateKey.COLOR_INVERSION
                // Never set on this device and the write ignored: absent is a mismatch, not a pass.
                assertFailsWith<DeviceSettingException> {
                    session.conditions.setAccessibilityDisplay(
                        null,
                        colorInversion = true,
                        boldText = null,
                    )
                }
                state.stuck.clear()

                session.close(timeoutMs = 5_000)
                // Never set before: removed again rather than written as off.
                assertEquals("3", state.values[StateKey.STAY_AWAKE])
                assertEquals(null, state.values[StateKey.HIGH_CONTRAST_TEXT])
                assertEquals(null, state.values[StateKey.BOLD_TEXT])
                // Off before it is removed: a deleted weight alone leaves the configuration bold.
                assertEquals(
                    listOf("300", "0", "null"),
                    state.writes.filter { it.startsWith("${StateKey.BOLD_TEXT}=") }.map { it.substringAfter('=') },
                )
                assertEquals(JournalState.CLOSED, journalStore().read()?.state)
            }
        }

    @Test
    fun `notification access is given once and taken back on detach`() =
        runBlocking<Unit> {
            val state = FakeDeviceState()
            openWithState("session-notification-listener", state) { session, _ ->
                session.conditions.allowNotificationListener()
                session.conditions.allowNotificationListener()
                assertEquals("allowed", state.values[StateKey.DriverNotificationListener.id])
                assertEquals(1, state.writes.count { it.startsWith(StateKey.DriverNotificationListener.id) })
                assertEquals(listOf(SavedState(StateKey.DriverNotificationListener.id, "disallowed")), journalStore().read()?.savedState)

                session.close(timeoutMs = 5_000)
                assertEquals("disallowed", state.values[StateKey.DriverNotificationListener.id])
                assertEquals(JournalState.CLOSED, journalStore().read()?.state)
            }
        }

    @Test
    fun `notification access a device does not take is refused, and asked for again`() =
        runBlocking<Unit> {
            val state = FakeDeviceState()
            state.stuck += StateKey.DriverNotificationListener.id
            openWithState("session-notification-listener-stuck", state) { session, _ ->
                assertFailsWith<DeviceSettingException> { session.conditions.allowNotificationListener() }
                state.stuck.clear()
                session.conditions.allowNotificationListener()
                assertEquals("allowed", state.values[StateKey.DriverNotificationListener.id])
                session.close(timeoutMs = 5_000)
                assertEquals("disallowed", state.values[StateKey.DriverNotificationListener.id])
            }
        }

    @Test
    fun `bold text below API 31 is refused before anything changes`() =
        runBlocking<Unit> {
            val state = FakeDeviceState(apiLevel = 30)
            openWithState("session-bold-api", state) { session, _ ->
                val refused =
                    assertFailsWith<UnsupportedApiException> { session.conditions.setAccessibilityDisplay(true, null, boldText = true) }
                assertEquals(31, refused.requiredApi)
                assertEquals(emptyList(), journalStore().read()?.savedState)
                session.close(timeoutMs = 5_000)
            }
        }

    @Test
    fun `wifi turned on under airplane mode is restored off under it`() =
        runBlocking<Unit> {
            val state = FakeDeviceState(mapOf(FakeDeviceState.AIRPLANE to "1", FakeDeviceState.WIFI to "0", FakeDeviceState.DATA to "0"))
            openWithState("session-network-airplane", state) { session, _ ->
                session.conditions.setNetwork(airplaneMode = null, wifi = true, mobileData = null)
                assertEquals("2", state.values[FakeDeviceState.WIFI])
                session.close(timeoutMs = 5_000)
                assertEquals(listOf("1", "0"), listOf(FakeDeviceState.AIRPLANE, FakeDeviceState.WIFI).map { state.values[it] })
                assertEquals(JournalState.CLOSED, journalStore().read()?.state)
            }
        }

    @Test
    fun `a device on adb over the network refuses to cut it`() {
        assertTrue(overNetwork("192.168.1.20:5555"))
        assertTrue(overNetwork("adb-R58M123-AbCdEf._adb-tls-connect._tcp"))
        assertFalse(overNetwork("emulator-5554"))
        assertFalse(overNetwork("85e49002"))
    }

    @Test
    fun `a condition below its API level is refused before anything is captured`() =
        runBlocking<Unit> {
            val state = FakeDeviceState(apiLevel = 28)
            openWithState("session-conditions-api", state) { session, adb ->
                val refused = assertFailsWith<UnsupportedApiException> { session.conditions.setDarkMode(true) }
                assertEquals(29, refused.requiredApi)
                assertFailsWith<UnsupportedApiException> { session.app("com.example").setLocales(listOf("fr-FR")) }
                assertFailsWith<IllegalArgumentException> { session.app("com.example").setLocales(listOf("not a tag")) }
                assertTrue(adb.calls.none { "uimode" in it || "locale" in it }, "${adb.calls}")
                assertEquals(1, adb.calls.count { it.endsWith("getprop ro.build.version.sdk") })
                assertEquals(emptyList(), journalStore().read()?.savedState)
                session.close(timeoutMs = 5_000)
            }
        }

    @Test
    fun `dark mode on a device that locks it is refused and says so`() =
        runBlocking<Unit> {
            val state = FakeDeviceState(mapOf(StateKey.NightMode.id to "no"), nightModeLocked = true)
            openWithState("session-conditions-night-locked", state) { session, _ ->
                val refused = assertFailsWith<DeviceSettingException> { session.conditions.setDarkMode(true) }
                assertTrue("locks the day/night mode" in refused.message.orEmpty(), refused.message)
                session.close(timeoutMs = 5_000)
                assertEquals(JournalState.CLOSED, journalStore().read()?.state)
            }
        }

    @Test
    fun `a value the device does not take is reported and the original still comes back`() =
        runBlocking<Unit> {
            val state = FakeDeviceState(mapOf(StateKey.FONT_SCALE to "1.0"))
            openWithState("session-conditions-stuck", state) { session, _ ->
                state.stuck += StateKey.FONT_SCALE
                state.values[StateKey.FONT_SCALE] = "1.15"
                val failure = assertFailsWith<DeviceSettingException> { session.conditions.setFontScale(1.3f) }
                assertTrue("font_scale=1.15 (expected 1.3)" in failure.message.orEmpty(), failure.message)
                state.stuck.clear()
                session.close(timeoutMs = 5_000)
                assertEquals("1.15", state.values[StateKey.FONT_SCALE])
                assertEquals(JournalState.CLOSED, journalStore().read()?.state)
            }
        }
}

internal fun androidBatteryDump(simulated: Boolean, level: Int): String =
    buildString {
        appendLine("Current Battery Service state:")
        if (simulated) appendLine("  (UPDATES STOPPED -- use 'reset' to restart)")
        appendLine("  AC powered: true")
        appendLine("  USB powered: false")
        appendLine("  Wireless powered: false")
        appendLine("  level: $level")
    }
