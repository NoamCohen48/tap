package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.ConnectWifiRequest
import io.github.noamcohen48.tap.api.v1.ConnectWifiResponse
import io.github.noamcohen48.tap.api.v1.DeviceCall
import io.github.noamcohen48.tap.api.v1.ListSavedWifiNetworksRequest
import io.github.noamcohen48.tap.api.v1.ListSavedWifiNetworksResponse
import io.github.noamcohen48.tap.api.v1.ListWifiAccessPointsRequest
import io.github.noamcohen48.tap.api.v1.ListWifiAccessPointsResponse
import io.github.noamcohen48.tap.api.v1.ScanWifiRequest
import io.github.noamcohen48.tap.api.v1.ScanWifiResponse
import io.github.noamcohen48.tap.api.v1.SetAccessibilityDisplayRequest
import io.github.noamcohen48.tap.api.v1.SetAccessibilityDisplayResponse
import io.github.noamcohen48.tap.api.v1.SetAnimationsRequest
import io.github.noamcohen48.tap.api.v1.SetAnimationsResponse
import io.github.noamcohen48.tap.api.v1.SetDarkModeRequest
import io.github.noamcohen48.tap.api.v1.SetDarkModeResponse
import io.github.noamcohen48.tap.api.v1.SetDensityRequest
import io.github.noamcohen48.tap.api.v1.SetDensityResponse
import io.github.noamcohen48.tap.api.v1.SetFontScaleRequest
import io.github.noamcohen48.tap.api.v1.SetFontScaleResponse
import io.github.noamcohen48.tap.api.v1.SetLocationRequest
import io.github.noamcohen48.tap.api.v1.SetLocationResponse
import io.github.noamcohen48.tap.api.v1.SetNetworkRequest
import io.github.noamcohen48.tap.api.v1.SetNetworkResponse
import io.github.noamcohen48.tap.api.v1.SetShowImeWithHardKeyboardRequest
import io.github.noamcohen48.tap.api.v1.SetShowImeWithHardKeyboardResponse
import io.github.noamcohen48.tap.api.v1.SetStayAwakeRequest
import io.github.noamcohen48.tap.api.v1.SetStayAwakeResponse
import io.github.noamcohen48.tap.api.v1.SetSystemLocalesRequest
import io.github.noamcohen48.tap.api.v1.SetSystemLocalesResponse
import io.github.noamcohen48.tap.daemon.core.AttachedDevice
import io.github.noamcohen48.tap.daemon.core.TapDaemon
import io.github.noamcohen48.tap.host.DeviceConditions
import io.github.noamcohen48.tap.host.DeviceWifi
import io.github.noamcohen48.tap.host.canonicalLocales
import kotlinx.coroutines.flow.catch

/** The RPCs that change a device condition (settings, radios, location) until the device is detached. */
internal class ConditionHandlers(
    private val daemon: TapDaemon,
) {
    suspend fun setAnimations(request: SetAnimationsRequest): SetAnimationsResponse =
        reply {
            condition(request.clientConnectionId, request.attachedDeviceId, "set_animations", { enabled = request.enabled }) {
                it.setAnimations(request.enabled)
            }
            SetAnimationsResponse.getDefaultInstance()
        }

    suspend fun setDarkMode(request: SetDarkModeRequest): SetDarkModeResponse =
        reply {
            condition(request.clientConnectionId, request.attachedDeviceId, "set_dark_mode", { enabled = request.enabled }) {
                it.setDarkMode(request.enabled)
            }
            SetDarkModeResponse.getDefaultInstance()
        }

    suspend fun setFontScale(request: SetFontScaleRequest): SetFontScaleResponse =
        reply {
            val scale = request.scale
            argument(scale.isFinite() && scale in DeviceConditions.MIN_FONT_SCALE..DeviceConditions.MAX_FONT_SCALE) {
                "scale must be ${DeviceConditions.MIN_FONT_SCALE} to ${DeviceConditions.MAX_FONT_SCALE}, not $scale"
            }
            condition(request.clientConnectionId, request.attachedDeviceId, "set_font_scale", { fontScale = scale }) {
                it.setFontScale(scale)
            }
            SetFontScaleResponse.getDefaultInstance()
        }

    suspend fun setDensity(request: SetDensityRequest): SetDensityResponse =
        reply {
            val dpi = if (request.hasDpi()) request.dpi else null
            argument(dpi == null || dpi in DeviceConditions.MIN_DENSITY..DeviceConditions.MAX_DENSITY) {
                "dpi must be ${DeviceConditions.MIN_DENSITY} to ${DeviceConditions.MAX_DENSITY}, not $dpi"
            }
            condition(request.clientConnectionId, request.attachedDeviceId, "set_density", { dpi?.let { densityDpi = it } }) {
                it.setDensity(dpi)
            }
            SetDensityResponse.getDefaultInstance()
        }

    suspend fun setNetwork(request: SetNetworkRequest): SetNetworkResponse =
        reply {
            val airplane = if (request.hasAirplaneMode()) request.airplaneMode else null
            val wifi = if (request.hasWifi()) request.wifi else null
            val data = if (request.hasMobileData()) request.mobileData else null
            argument(airplane != null || wifi != null || data != null) { "set at least one of airplane_mode, wifi or mobile_data" }
            val logged: DeviceCall.Builder.() -> Unit = {
                airplane?.let { airplaneMode = it }
                wifi?.let { this.wifi = it }
                data?.let { mobileData = it }
            }
            condition(request.clientConnectionId, request.attachedDeviceId, "set_network", logged) {
                it.setNetwork(airplane, wifi, data)
            }
            SetNetworkResponse.getDefaultInstance()
        }

    suspend fun setSystemLocales(request: SetSystemLocalesRequest): SetSystemLocalesResponse =
        reply {
            argument(request.localesCount > 0) { "set at least one locale" }
            val locales =
                try {
                    canonicalLocales(request.localesList)
                } catch (bad: IllegalArgumentException) {
                    throw InvalidArgumentException(bad.message ?: "invalid locales")
                }
            condition(request.clientConnectionId, request.attachedDeviceId, "set_system_locales", { addAllLocales(request.localesList) }) {
                it.setSystemLocales(locales)
            }
            SetSystemLocalesResponse.getDefaultInstance()
        }

    suspend fun setLocation(request: SetLocationRequest): SetLocationResponse =
        reply {
            val accuracy = if (request.hasAccuracyM()) request.accuracyM else null
            val altitude = if (request.hasAltitudeM()) request.altitudeM else null
            argument(request.latitude in -90.0..90.0) { "latitude must be -90 to 90, not ${request.latitude}" }
            argument(request.longitude in -180.0..180.0) { "longitude must be -180 to 180, not ${request.longitude}" }
            argument(
                accuracy == null || (accuracy.isFinite() && accuracy > 0f),
            ) { "accuracy_m must be a positive number of meters, not $accuracy" }
            argument(altitude == null || altitude.isFinite()) { "altitude_m must be finite, not $altitude" }
            val logged: DeviceCall.Builder.() -> Unit = {
                latitude = request.latitude
                longitude = request.longitude
                accuracy?.let { accuracyM = it }
                altitude?.let { altitudeM = it }
            }
            condition(request.clientConnectionId, request.attachedDeviceId, "set_location", logged) {
                it.setLocation(request.latitude, request.longitude, accuracy, altitude)
            }
            SetLocationResponse.getDefaultInstance()
        }

    suspend fun setStayAwake(request: SetStayAwakeRequest): SetStayAwakeResponse =
        reply {
            condition(request.clientConnectionId, request.attachedDeviceId, "set_stay_awake", { enabled = request.enabled }) {
                it.setStayAwake(request.enabled)
            }
            SetStayAwakeResponse.getDefaultInstance()
        }

    suspend fun setShowImeWithHardKeyboard(request: SetShowImeWithHardKeyboardRequest): SetShowImeWithHardKeyboardResponse =
        reply {
            condition(request.clientConnectionId, request.attachedDeviceId, "set_show_ime_with_hard_keyboard", { enabled = request.enabled }) {
                it.setShowImeWithHardKeyboard(request.enabled)
            }
            SetShowImeWithHardKeyboardResponse.getDefaultInstance()
        }

    suspend fun setAccessibilityDisplay(request: SetAccessibilityDisplayRequest): SetAccessibilityDisplayResponse =
        reply {
            val contrast = if (request.hasHighContrastText()) request.highContrastText else null
            val inversion = if (request.hasColorInversion()) request.colorInversion else null
            val bold = if (request.hasBoldText()) request.boldText else null
            argument(
                contrast != null || inversion != null || bold != null,
            ) { "set at least one of high_contrast_text, color_inversion or bold_text" }
            val logged: DeviceCall.Builder.() -> Unit = {
                contrast?.let { highContrastText = it }
                inversion?.let { colorInversion = it }
                bold?.let { boldText = it }
            }
            condition(request.clientConnectionId, request.attachedDeviceId, "set_accessibility_display", logged) {
                it.setAccessibilityDisplay(contrast, inversion, bold)
            }
            SetAccessibilityDisplayResponse.getDefaultInstance()
        }

    /** Runs a device-condition change on the attached device and logs it as [operation]. */
    private suspend fun condition(
        clientConnectionId: String,
        attachedDeviceId: String,
        operation: String,
        call: DeviceCall.Builder.() -> Unit,
        block: suspend (DeviceConditions) -> Unit,
    ) {
        val attachedDevice: AttachedDevice = daemon.attachedDevice(attachedDeviceId, clientConnectionId)
        val logged =
            DeviceCall
                .newBuilder()
                .setOperation(operation)
                .apply(call)
                .build()
        attachedDevice.recorded({ setDevice(logged) }) { block(attachedDevice.deviceSession.conditions) }
    }

    suspend fun listWifiAccessPoints(request: ListWifiAccessPointsRequest): ListWifiAccessPointsResponse =
        reply {
            val found = wifi(request.clientConnectionId, request.attachedDeviceId, "list_wifi_access_points") { it.accessPoints() }
            ListWifiAccessPointsResponse.newBuilder().addAllAccessPoints(found).build()
        }

    suspend fun listSavedWifiNetworks(request: ListSavedWifiNetworksRequest): ListSavedWifiNetworksResponse =
        reply {
            val saved = wifi(request.clientConnectionId, request.attachedDeviceId, "list_saved_wifi_networks") { it.savedNetworks() }
            ListSavedWifiNetworksResponse.newBuilder().addAllNetworks(saved).build()
        }

    suspend fun scanWifi(request: ScanWifiRequest): ScanWifiResponse =
        reply {
            val timeout = if (request.hasWaitTimeoutMs()) request.waitTimeoutMs else null
            val found = wifi(request.clientConnectionId, request.attachedDeviceId, "scan_wifi") { it.scan(timeout) }
            ScanWifiResponse.newBuilder().addAllAccessPoints(found.orEmpty()).build()
        }

    suspend fun connectWifi(request: ConnectWifiRequest): ConnectWifiResponse =
        reply {
            wifi(request.clientConnectionId, request.attachedDeviceId, "connect_wifi") {
                it.connect(
                    request.ssid,
                    if (request.hasSecurity()) request.security else null,
                    if (request.hasPassword()) request.password else null,
                    request.verificationTimeoutMs,
                )
            }
            ConnectWifiResponse.getDefaultInstance()
        }

    /** Log the operation only. Wi-Fi scan data and credentials are excluded from call history. */
    private suspend fun <T> wifi(
        clientConnectionId: String,
        attachedDeviceId: String,
        operation: String,
        block: suspend (DeviceWifi) -> T,
    ): T {
        val attached = daemon.attachedDevice(attachedDeviceId, clientConnectionId)
        val logged = DeviceCall.newBuilder().setOperation(operation).build()
        return attached.recorded({ setDevice(logged) }) {
            try {
                block(attached.deviceSession.wifi)
            } catch (bad: IllegalArgumentException) {
                throw InvalidArgumentException(bad.message ?: "invalid Wi-Fi request")
            }
        }
    }
}
