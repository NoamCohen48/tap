package io.github.noamcohen48.tap.driver

import android.os.Build
import android.os.Process
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import io.github.noamcohen48.tap.api.v1.Bounds
import io.github.noamcohen48.tap.api.v1.DeviceInfo
import io.github.noamcohen48.tap.api.v1.ElementSnapshot
import io.github.noamcohen48.tap.api.v1.ElementSnapshotList
import io.github.noamcohen48.tap.api.v1.ErrorCode
import io.github.noamcohen48.tap.protocol.CommandFailure
import io.github.noamcohen48.tap.protocol.MAX_SNAPSHOT_MATCHES
import io.github.noamcohen48.tap.driver.engine.CommandContext

/** Read-only element and device queries (`exists`, `count`, `reachable`, `snapshot`, `snapshots`, `device_info`). */
internal class QueryCommands(
    private val device: UiDevice,
    private val objects: UiObjectAccess,
    private val visibleBounds: VisibleBounds,
    private val screen: ScreenCommands,
    private val keyboard: KeyboardCommands,
    private val rotation: RotationCommands,
    private val conditions: DeviceConditionsReader,
    private val metadata: DeviceMetadataReader,
) {
    fun exists(
        context: CommandContext,
        target: CompiledSelector,
    ): Boolean = retryWhileStale(context) { objects.presence(target) }

    fun count(
        context: CommandContext,
        target: CompiledSelector,
    ): Int = retryWhileStale(context) { objects.count(target) }

    /** Whether a tap would land on [probe]'s node now; false when it is covered or absent. */
    fun reachable(
        context: CommandContext,
        probe: ReachabilityProbe<UiObject2>,
    ): Boolean =
        when (retryWhileStale(context, probe::read)) {
            Reach.Reachable -> true
            is Reach.Covered, Reach.Missing -> false
            Reach.Ambiguous -> throw CommandFailure(ErrorCode.ERR_AMBIGUOUS)
        }

    /**
     * Reads one element's state at this instant; the object is recycled before returning.
     * `text` is the raw accessibility text (the hint, while one is shown on API 26+), with
     * `showing_hint` saying so, so the snapshot agrees with what text selectors match.
     */
    fun snapshot(target: CompiledSelector): ElementSnapshot {
        val element = objects.resolveTarget(target)
        return try {
            snapshotOf(element)
        } finally {
            element.recycle()
        }
    }

    /** One fresh match set; no stale retries or partial results. */
    fun snapshots(context: CommandContext, target: CompiledSelector): ElementSnapshotList {
        context.checkpoint()
        return bulkSnapshots(
            objects.matches(target, MAX_SNAPSHOT_MATCHES + 1),
            ::snapshotOf,
            ::recycleQuietly,
            context::checkpoint,
        )
    }

    /** [snapshot] of an element the caller already resolved and recycles. */
    fun snapshotOf(element: UiObject2): ElementSnapshot =
        run {
            val node = element.accessibilityNodeInfo
            val bounds = visibleBounds.of(node)
            ElementSnapshot
                .newBuilder()
                .apply {
                    element.className?.let(::setClassName)
                    element.applicationPackage?.let(::setPackageName)
                    element.resourceName?.let(::setResourceName)
                    node.text?.toString()?.let(::setText)
                    element.contentDescription?.let(::setContentDescription)
                    element.hint?.let(::setHint)
                }.setBounds(
                    Bounds
                        .newBuilder()
                        .setLeft(bounds.left)
                        .setTop(bounds.top)
                        .setRight(bounds.right)
                        .setBottom(bounds.bottom),
                ).setCheckable(element.isCheckable)
                .setChecked(element.isChecked)
                .setClickable(element.isClickable)
                .setEnabled(element.isEnabled)
                .setFocusable(element.isFocusable)
                .setFocused(element.isFocused)
                .setLongClickable(element.isLongClickable)
                .setScrollable(element.isScrollable)
                .setSelected(element.isSelected)
                .setChildCount(element.childCount)
                .setShowingHint(node.isShowingHintText)
                .setEditable(node.isEditable)
                .setWeb(WebNodes.isWeb(node))
                .apply {
                    val (standard, custom) = AccessibilityActionCommands.offered(node)
                    addAllActions(standard)
                    addAllCustomActions(custom)
                    AccessibilityActionCommands.range(node)?.let(::setRange)
                }.build()
        }

    fun deviceInfo(): DeviceInfo =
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

    /**
     * A one-shot query whose read was stale (null) is read again rather than answered as
     * absent; the command's own deadline (or a cancel) bounds the retries.
     */
    private inline fun <T : Any> retryWhileStale(
        context: CommandContext,
        read: () -> T?,
    ): T {
        while (true) {
            context.checkpoint()
            read()?.let { return it }
            context.sleep(STALE_RETRY_MS)
        }
    }

    private companion object {
        const val STALE_RETRY_MS = 25L
    }
}
