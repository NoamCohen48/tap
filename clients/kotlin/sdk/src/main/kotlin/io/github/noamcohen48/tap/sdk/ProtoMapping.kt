package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.ConnectionEntry as ConnectionEntryProto
import io.github.noamcohen48.tap.api.v1.Defaults as DefaultsProto
import io.github.noamcohen48.tap.api.v1.DeviceEntry as DeviceEntryProto
import io.github.noamcohen48.tap.api.v1.DeviceInfo as DeviceInfoProto
import io.github.noamcohen48.tap.api.v1.DeviceNotification as DeviceNotificationProto
import io.github.noamcohen48.tap.api.v1.DeviceState as DeviceStateProto
import io.github.noamcohen48.tap.api.v1.Direction as DirectionProto
import io.github.noamcohen48.tap.api.v1.DisplayRotation as DisplayRotationProto
import io.github.noamcohen48.tap.api.v1.ElementSnapshot as ElementSnapshotProto
import io.github.noamcohen48.tap.api.v1.ErrorCode as ErrorCodeProto
import io.github.noamcohen48.tap.api.v1.FailureReason as FailureReasonProto
import io.github.noamcohen48.tap.api.v1.InfoResponse
import io.github.noamcohen48.tap.api.v1.IntentExtra as IntentExtraProto
import io.github.noamcohen48.tap.api.v1.LocationAccuracy as LocationAccuracyProto
import io.github.noamcohen48.tap.api.v1.MatchMode as MatchModeProto
import io.github.noamcohen48.tap.api.v1.NotificationMatch
import io.github.noamcohen48.tap.api.v1.Orientation as OrientationProto
import io.github.noamcohen48.tap.api.v1.PermissionChoice as PermissionChoiceProto
import io.github.noamcohen48.tap.api.v1.PermissionPrompt as PermissionPromptProto
import io.github.noamcohen48.tap.api.v1.ProcessIdentity
import io.github.noamcohen48.tap.api.v1.StabilitySignal as StabilitySignalProto
import io.github.noamcohen48.tap.api.v1.StandardAction as StandardActionProto
import io.github.noamcohen48.tap.api.v1.Toast as ToastProto
import java.time.Instant
import kotlin.time.Duration.Companion.milliseconds

/*
 * Proto <-> SDK model mapping. Enums map by name after the proto prefix, so a value added to the
 * schema needs a matching SDK constant; until then it maps to the SDK's "unknown" constant.
 */

internal fun MatchMode.toProto(): MatchModeProto = MatchModeProto.valueOf("MATCH_$name")

internal fun Direction.toProto(): DirectionProto = DirectionProto.valueOf("DIR_$name")

internal fun StabilitySignal.toProto(): StabilitySignalProto = StabilitySignalProto.valueOf("STABILITY_$name")

internal fun Orientation.toProto(): OrientationProto = OrientationProto.valueOf("ORIENTATION_$name")

internal fun DisplayRotation.toProto(): DisplayRotationProto = DisplayRotationProto.valueOf("DISPLAY_ROTATION_$name")

internal fun PermissionChoice.toProto(): PermissionChoiceProto = PermissionChoiceProto.valueOf("PERMISSION_$name")

internal fun PermissionPromptProto.toModel(): PermissionPrompt =
    PermissionPrompt(
        packageName = packageName,
        // A choice this client does not know yet is left out rather than guessed.
        choices = choicesList.mapNotNull { choice -> PermissionChoice.entries.find { "PERMISSION_${it.name}" == choice.name } },
        accuracies = accuraciesList.mapNotNull { accuracy -> LocationAccuracy.entries.find { "LOCATION_${it.name}" == accuracy.name } },
    )

internal fun LocationAccuracy.toProto(): LocationAccuracyProto = LocationAccuracyProto.valueOf("LOCATION_$name")

internal fun StandardAction.toProto(): StandardActionProto = StandardActionProto.valueOf("A11Y_$name")

internal fun ErrorCodeProto.toModel(): ErrorCode =
    ErrorCode.entries.firstOrNull { "ERR_${it.name}" == name } ?: ErrorCode.UNKNOWN

internal fun FailureReasonProto.toModel(): FailureReason =
    FailureReason.entries.firstOrNull { "FAILURE_REASON_${it.name}" == name } ?: FailureReason.UNSPECIFIED

internal fun DeviceStateProto.toModel(): DeviceState =
    DeviceState.entries.firstOrNull { "DEVICE_${it.name}" == name } ?: DeviceState.UNKNOWN

internal fun ElementSnapshotProto.toModel(): ElementSnapshot =
    ElementSnapshot(
        className = if (hasClassName()) className else null,
        packageName = if (hasPackageName()) packageName else null,
        resourceName = if (hasResourceName()) resourceName else null,
        text = if (hasText()) text else null,
        contentDescription = if (hasContentDescription()) contentDescription else null,
        hint = if (hasHint()) hint else null,
        bounds = Bounds(bounds.left, bounds.top, bounds.right, bounds.bottom),
        checkable = checkable,
        checked = checked,
        clickable = clickable,
        enabled = enabled,
        focusable = focusable,
        focused = focused,
        longClickable = longClickable,
        scrollable = scrollable,
        selected = selected,
        childCount = childCount,
        showingHint = showingHint,
        // An action this client does not know yet is left out rather than guessed.
        actions = actionsList.mapNotNull { action -> StandardAction.entries.find { "A11Y_${it.name}" == action.name } },
        customActions = customActionsList,
        editable = editable,
        web = web,
        range =
            if (hasRange()) {
                Range(RangeType.entries.find { "RANGE_${it.name}" == range.type.name } ?: RangeType.UNKNOWN, range.min, range.max, range.current)
            } else {
                null
            },
    )

internal fun DeviceInfoProto.toModel(): DeviceInfo =
    DeviceInfo(
        apiLevel = apiLevel,
        manufacturer = manufacturer,
        model = model,
        product = product,
        displayWidth = displayWidth,
        displayHeight = displayHeight,
        displayRotation = DisplayRotation.entries[displayRotation and 3],
        currentPackage = if (hasCurrentPackage()) currentPackage else null,
        screenOn = screenOn,
        keyguardLocked = keyguardLocked,
        keyguardSecure = keyguardSecure,
        keyboardShown = keyboardShown,
        autoRotate = autoRotate,
        animationsEnabled = animationsEnabled,
        darkMode = darkMode,
        fontScale = fontScale,
        densityDpi = densityDpi,
        airplaneMode = airplaneMode,
        wifiEnabled = wifiEnabled,
        mobileDataEnabled = mobileDataEnabled,
        systemLocales = systemLocalesList.toList(),
        stayAwake = stayAwake,
        highContrastText = if (hasHighContrastText()) highContrastText else null,
        colorInversion = if (hasColorInversion()) colorInversion else null,
        boldText = boldText,
        showImeWithHardKeyboard = if (hasShowImeWithHardKeyboard()) showImeWithHardKeyboard else null,
    )

internal fun ToastProto.toModel(): Toast = Toast(text = text, packageName = packageName)

internal fun DeviceNotificationProto.toModel(): Notification =
    Notification(
        packageName = packageName,
        title = if (hasTitle()) title else null,
        text = if (hasText()) text else null,
        actions = actionsList.toList(),
        clearable = clearable,
        postedAt = Instant.ofEpochMilli(postedAtMs),
    )

/** `am start` extras from [App.launch]'s map; an unsupported value type fails before the call. */
internal fun intentExtras(extras: Map<String, Any>): List<IntentExtraProto> =
    extras.map { (key, value) ->
        IntentExtraProto.newBuilder().setKey(key).apply {
            when (value) {
                is String -> stringValue = value
                is Boolean -> boolValue = value
                is Int -> intValue = value
                is Long -> longValue = value
                is Float -> floatValue = value
                is IntentUri -> uriValue = value.value
                else -> throw IllegalArgumentException(
                    "Intent extra '$key' is a ${value::class.simpleName}; use String, Boolean, Int, Long, Float or IntentUri",
                )
            }
        }.build()
    }

internal fun DeviceEntryProto.toModel(): DeviceEntry =
    DeviceEntry(
        serial = serial,
        state = state.toModel(),
        clientConnectionId = if (hasClientConnectionId()) clientConnectionId else null,
        quarantineReason = if (hasQuarantineReason()) quarantineReason else null,
        properties =
            if (hasProperties()) {
                DeviceProperties(properties.apiLevel, properties.manufacturer, properties.model, properties.emulator)
            } else {
                null
            },
        retryOnAttach = retryOnAttach,
        underInspection = underInspection,
    )

internal fun ProcessIdentity.toModel(): AppProcess = AppProcess(pid, startToken)

internal fun ConnectionEntryProto.toModel(): ConnectionEntry =
    ConnectionEntry(
        id = clientConnectionId,
        name = name,
        hold = if (hasHold()) hold.idleTimeoutMs.milliseconds else null,
        idle = idleMs.milliseconds,
        attachedDevices =
            attachedDevicesList.map {
                AttachedDeviceEntry(
                    it.attachedDeviceId,
                    it.serial,
                    it.generation,
                    if (it.hasEvidence()) it.evidence.toModel() else null,
                    it.learnedPackagesList.toList(),
                    it.learn,
                )
            },
    )

internal fun InfoResponse.toModel(): ServerInfo =
    ServerInfo(
        daemonVersion = daemonVersion,
        hostBuildId = hostBuildId,
        protocolVersion = protocolVersion,
        adbExecutable = adbExecutable,
        stateDir = stateDir,
        driverAvailable = driverAvailable,
        pid = pid,
        defaults = defaults.toModel(),
        apiCompatibility = apiCompatibility,
    )

private fun DefaultsProto.toModel(): ServerDefaults =
    ServerDefaults(
        action = actionTimeoutMs.milliseconds,
        wait = waitTimeoutMs.milliseconds,
        lifecycle = lifecycleTimeoutMs.milliseconds,
        idleStable = idleStableMs.milliseconds,
        acquire = acquireTimeoutMs.milliseconds,
    )

internal fun notificationMatch(
    title: String?,
    text: String?,
    mode: MatchMode,
    packageName: String?,
    ignoreCase: Boolean,
): NotificationMatch =
    NotificationMatch
        .newBuilder()
        .apply {
            title?.let(::setTitle)
            text?.let(::setText)
            if (title != null || text != null) setMode(mode.toProto()).setIgnoreCase(ignoreCase)
            packageName?.let(::setPackageName)
        }.build()
