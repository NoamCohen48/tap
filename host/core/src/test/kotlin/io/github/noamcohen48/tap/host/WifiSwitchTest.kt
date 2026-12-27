package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.WifiSecurity
import io.github.noamcohen48.tap.protocol.Responses
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class WifiSwitchTest : DeviceSessionFixture() {
    @Test
    fun `wifi scan and inventory use the attachment while switching refuses network adb`() =
        runBlocking<Unit> {
            val deviceSerial = "192.0.2.14:5555"
            openWithDriver("session-wifi-scan", FakeDeviceState(apiLevel = 34), deviceSerial) { session, adb, _ ->
                val responder = adb.responder
                adb.responder = { requestSerial, command ->
                    assertEquals(deviceSerial, requestSerial)
                    when (command) {
                        "shell cmd wifi list-networks" -> ok("Network Id      SSID                         Security type\n4            Lab Wi-Fi                        wpa2-psk/wpa3-sae^")
                        "shell cmd wifi start-scan" -> ok("")
                        "shell cmd wifi list-scan-results" -> ok("No scan results")
                        else -> responder?.invoke(requestSerial, command)
                    }
                }
                assertEquals("Lab Wi-Fi", session.wifi.savedNetworks().single().ssid)
                assertEquals(emptyList(), session.wifi.accessPoints())
                assertNull(session.wifi.scan(waitTimeoutMs = null))
                assertFailsWith<DeviceSettingException> { session.wifi.scan(waitTimeoutMs = 10) }
                val refused = assertFailsWith<DeviceSettingException> { session.wifi.connect("Lab Wi-Fi", null, null, 5_000) }
                assertTrue("USB ADB" in refused.message.orEmpty())
                assertFalse(adb.calls.any { "wifi status" in it })
                session.close(timeoutMs = 5_000)
            }
        }

    @Test
    fun `saved wifi on an emulator enables the radio temporarily and taps a unique settings row`() =
        runBlocking<Unit> {
            val state = FakeDeviceState(mapOf(FakeDeviceState.AIRPLANE to "0", FakeDeviceState.WIFI to "0", FakeDeviceState.DATA to "1"), apiLevel = 34)
            openWithDriver("session-wifi-saved", state) { session, adb, fake ->
                val responder = adb.responder
                val connected = AtomicBoolean(false)
                adb.responder = { requestSerial, command ->
                    when (command) {
                        "shell cmd wifi status" -> when {
                            state.values[FakeDeviceState.WIFI] == "0" -> ok("Wifi is disabled")
                            connected.get() -> ok("Wifi is enabled\nWifi is connected to \"Lab Wi-Fi\"")
                            else -> ok("Wifi is enabled\nWifi is not connected")
                        }
                        "shell cmd wifi list-networks" -> ok("Network Id SSID Security type\n4            Lab Wi-Fi                        WPA2")
                        "shell cmd package resolve-activity --brief -a android.settings.WIFI_SETTINGS" -> ok("com.android.settings/.WifiSettings")
                        "shell am start -a android.settings.WIFI_SETTINGS -n com.android.settings/.WifiSettings" -> ok("Status: ok")
                        else -> responder?.invoke(requestSerial, command)
                    }
                }
                val switching = async(Dispatchers.IO) { session.wifi.connect("Lab Wi-Fi", null, null, 5_000) }
                val (waitFrame, wait) = fake.nextRequest(timeoutMs = 5_000)
                assertTrue(wait.command.waitVisible.exactlyOne)
                val selection = wait.command.waitVisible.selector
                assertTrue(selection.node.allOf.nodesList.any { it.match.value == "Lab Wi-Fi" })
                assertTrue(selection.node.allOf.nodesList.any { it.match.value == "com.android.settings" })
                fake.respond(waitFrame.requestId, Responses.done(1))
                val (tapFrame, tap) = fake.nextRequest(timeoutMs = 5_000)
                assertEquals(selection, tap.command.tap.selector)
                connected.set(true)
                fake.respond(tapFrame.requestId, Responses.done(1))
                withTimeout(5_000) { switching.await() }
                assertEquals("1", state.values[FakeDeviceState.WIFI])
                session.close(timeoutMs = 5_000)
                assertEquals("0", state.values[FakeDeviceState.WIFI])
            }
        }

    @Test
    fun `an emulator that denies the shell join enters the password in settings`() =
        runBlocking<Unit> {
            val state = FakeDeviceState(mapOf(FakeDeviceState.AIRPLANE to "0", FakeDeviceState.WIFI to "1", FakeDeviceState.DATA to "1"), apiLevel = 34)
            openWithDriver("session-wifi-join-settings", state) { session, adb, fake ->
                val responder = adb.responder
                val connected = AtomicBoolean(false)
                adb.wifiJoin = { _, ssid, security, password ->
                    assertEquals(listOf("Lab Wi-Fi", "wpa2", "secret pass"), listOf(ssid, security, password))
                    false
                }
                adb.responder = { requestSerial, command ->
                    when (command) {
                        "shell cmd wifi status" ->
                            if (connected.get()) ok("Wifi is enabled\nWifi is connected to \"Lab Wi-Fi\"") else ok("Wifi is enabled\nWifi is not connected")
                        "shell cmd package resolve-activity --brief -a android.settings.WIFI_SETTINGS" -> ok("com.android.settings/.WifiSettings")
                        "shell am start -a android.settings.WIFI_SETTINGS -n com.android.settings/.WifiSettings" -> ok("Status: ok")
                        else -> responder?.invoke(requestSerial, command)
                    }
                }
                val switching = async(Dispatchers.IO) { session.wifi.connect("Lab Wi-Fi", WifiSecurity.WIFI_SECURITY_WPA2_PERSONAL, "secret pass", 5_000) }
                val (rowWaitFrame, rowWait) = fake.nextRequest(timeoutMs = 5_000)
                val row = rowWait.command.waitVisible.selector
                assertTrue(row.node.allOf.nodesList.any { it.match.value == "Lab Wi-Fi" })
                fake.respond(rowWaitFrame.requestId, Responses.done(1))
                val (rowTapFrame, rowTap) = fake.nextRequest(timeoutMs = 5_000)
                assertEquals(row, rowTap.command.tap.selector)
                fake.respond(rowTapFrame.requestId, Responses.done(1))
                val (fieldWaitFrame, fieldWait) = fake.nextRequest(timeoutMs = 5_000)
                val field = fieldWait.command.waitVisible.selector
                assertTrue(fieldWait.command.waitVisible.exactlyOne)
                assertTrue(field.node.allOf.nodesList.any { it.resource.name == "password" && it.resource.packageName == "com.android.settings" })
                fake.respond(fieldWaitFrame.requestId, Responses.done(1))
                val (typeFrame, type) = fake.nextRequest(timeoutMs = 5_000)
                assertEquals(field, type.command.setText.selector)
                assertEquals("secret pass", type.command.setText.text)
                assertTrue(type.command.setText.sensitive)
                fake.respond(typeFrame.requestId, Responses.done(1))
                val (enabledFrame, enabled) = fake.nextRequest(timeoutMs = 5_000)
                val button = enabled.command.waitState.selector
                assertTrue(button.node.allOf.nodesList.any { it.resource.name == "button1" && it.resource.packageName == "android" })
                fake.respond(enabledFrame.requestId, Responses.done(1))
                val (connectFrame, connect) = fake.nextRequest(timeoutMs = 5_000)
                assertEquals(button, connect.command.tap.selector)
                connected.set(true)
                fake.respond(connectFrame.requestId, Responses.done(1))
                withTimeout(5_000) { switching.await() }
                assertTrue(adb.calls.none { "secret pass" in it }, "${adb.calls}")
                session.close(timeoutMs = 5_000)
            }
        }

    @Test
    fun `a usb device that denies the shell join is refused without touching settings`() =
        runBlocking<Unit> {
            val state = FakeDeviceState(mapOf(FakeDeviceState.AIRPLANE to "0", FakeDeviceState.WIFI to "1", FakeDeviceState.DATA to "1"), apiLevel = 34)
            openWithDriver("session-wifi-join-denied", state, "usb-device") { session, adb, _ ->
                val responder = adb.responder
                adb.wifiJoin = { _, _, _, _ -> false }
                adb.responder = { requestSerial, command ->
                    if (command == "shell cmd wifi status") ok("Wifi is enabled\nWifi is not connected") else responder?.invoke(requestSerial, command)
                }
                val refused = assertFailsWith<DeviceSettingException> { session.wifi.connect("Lab Wi-Fi", WifiSecurity.WIFI_SECURITY_OPEN, null, 5_000) }
                assertTrue("did not permit" in refused.message.orEmpty())
                assertTrue(adb.calls.none { "WIFI_SETTINGS" in it }, "${adb.calls}")
                session.close(timeoutMs = 5_000)
            }
        }
}
