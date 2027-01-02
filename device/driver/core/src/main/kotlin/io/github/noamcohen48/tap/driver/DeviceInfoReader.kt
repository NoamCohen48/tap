package io.github.noamcohen48.tap.driver

import android.os.Build
import android.os.Process
import androidx.test.uiautomator.UiDevice
import io.github.noamcohen48.tap.api.v1.DeviceInfo

/** The state of the device as a whole (`device_info`). */
internal class DeviceInfoReader(
    private val device: UiDevice,
    private val screen: ScreenCommands,
    private val keyboard: KeyboardCommands,
    private val rotation: RotationCommands,
    private val conditions: DeviceConditionsReader,
    private val metadata: DeviceMetadataReader,
) {
    fun read(): DeviceInfo =
        DeviceInfo
            .newBuilder()
            .setApiLevel(Build.VERSION.SDK_INT)
            .setManufacturer(Build.MANUFACTURER)
            .setModel(Build.MODEL)
            .setProduct(Build.PRODUCT)
            .setDisplayWidth(device.displayWidth)
            .setDisplayHeight(device.displayHeight)
            .setDisplayRotation(metadata.displayRotation)
            .apply { metadata.currentPackage?.let(::setCurrentPackage) }
            .setScreenOn(screen.screenOn)
            .setKeyguardLocked(screen.keyguardLocked)
            .setKeyguardSecure(screen.keyguardSecure)
            .setKeyboardShown(keyboard.shown)
            .setAutoRotate(rotation.autoRotate)
            .setAnimationsEnabled(conditions.animationsEnabled)
            .setDarkMode(conditions.darkMode)
            .setFontScale(conditions.fontScale)
            .setDensityDpi(conditions.densityDpi)
            .setAirplaneMode(conditions.airplaneMode)
            .setWifiEnabled(conditions.wifiEnabled)
            .setMobileDataEnabled(conditions.mobileDataEnabled)
            .addAllSystemLocales(conditions.systemLocales)
            .setStayAwake(conditions.stayAwake)
            .apply {
                conditions.highContrastText?.let(::setHighContrastText)
                conditions.colorInversion?.let(::setColorInversion)
                conditions.showImeWithHardKeyboard?.let(::setShowImeWithHardKeyboard)
            }.setBoldText(conditions.boldText)
            .setDriverUid(Process.myUid())
            .setMonotonicNs(System.nanoTime())
            .build()
}
