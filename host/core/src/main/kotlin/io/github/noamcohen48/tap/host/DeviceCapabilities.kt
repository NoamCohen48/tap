package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.CapabilityId
import io.github.noamcohen48.tap.api.v1.CapabilityId.*
import io.github.noamcohen48.tap.api.v1.CapabilityReason.*
import io.github.noamcohen48.tap.api.v1.CapabilityRequirement
import io.github.noamcohen48.tap.api.v1.CapabilityRequirement.*
import io.github.noamcohen48.tap.api.v1.CapabilityStatus.*
import io.github.noamcohen48.tap.api.v1.DeviceCapability
import io.github.noamcohen48.tap.protocol.OperationRequirements
import java.nio.file.Files
import java.nio.file.Path

/** Read-only facts for discovery; null means inspection could not establish the fact. */
data class CapabilityFacts(
    val apiLevel: Int?,
    val serial: String,
    val negotiatedCapabilities: Set<String>,
    val scrcpyAvailable: Boolean?,
    /** Whether the daemon has a scrcpy server to launch, which live listening needs; null: unknown. */
    val scrcpyServerAvailable: Boolean? = null,
    /** Whether the ADB shell is root (`adb root`); only asked where microphone injection needs it; null: unknown. */
    val rootShell: Boolean? = null,
)

/**
 * Canonical operation catalog. The maps also classify every device/app RPC and command for the
 * coverage test. Composites in clients are built from these primitives, never a second catalog.
 */
object DeviceCapabilities {
    val commands: Map<String, CapabilityId> =
        mapOf(
            "device_info" to CAPABILITY_DEVICE_INFO,
            "press_key" to CAPABILITY_PRESS_KEY,
            "dump_hierarchy" to CAPABILITY_DUMP_HIERARCHY,
            "exists" to CAPABILITY_EXISTS,
            "count" to CAPABILITY_COUNT,
            "snapshot" to CAPABILITY_SNAPSHOT,
            "snapshots" to CAPABILITY_SNAPSHOTS,
            "reachable" to CAPABILITY_REACHABLE,
            "wait_reachable" to CAPABILITY_WAIT_REACHABLE,
            "wait_visible" to CAPABILITY_WAIT_VISIBLE,
            "wait_gone" to CAPABILITY_WAIT_GONE,
            "wait_app_visible" to CAPABILITY_WAIT_APP_VISIBLE,
            "wait_screen_stable" to CAPABILITY_WAIT_SCREEN_STABLE,
            "tap" to CAPABILITY_TAP,
            "long_tap" to CAPABILITY_LONG_TAP,
            "set_text" to CAPABILITY_SET_TEXT,
            "type_text" to CAPABILITY_TYPE_TEXT,
            "clear_text" to CAPABILITY_CLEAR_TEXT,
            "swipe" to CAPABILITY_SWIPE,
            "scroll" to CAPABILITY_SCROLL,
            "open_system_panel" to CAPABILITY_OPEN_SYSTEM_PANEL,
            "set_orientation" to CAPABILITY_SET_ORIENTATION,
            "set_display_rotation" to CAPABILITY_SET_DISPLAY_ROTATION,
            "unfreeze_rotation" to CAPABILITY_UNFREEZE_ROTATION,
            "dismiss_keyguard" to CAPABILITY_DISMISS_KEYGUARD,
            "double_tap" to CAPABILITY_DOUBLE_TAP,
            "drag" to CAPABILITY_DRAG,
            "pinch" to CAPABILITY_PINCH,
            "fling" to CAPABILITY_FLING,
            "wait_permission_prompt" to CAPABILITY_WAIT_PERMISSION_PROMPT,
            "choose_permission" to CAPABILITY_CHOOSE_PERMISSION,
            "hide_keyboard" to CAPABILITY_HIDE_KEYBOARD,
            "perform_ime_action" to CAPABILITY_KEYBOARD_IME_ACTION,
            "set_clipboard" to CAPABILITY_CLIPBOARD_WRITE,
            "get_clipboard" to CAPABILITY_CLIPBOARD_READ,
            "await_toast" to CAPABILITY_AWAIT_TOAST,
            "read_toast_history" to CAPABILITY_READ_TOAST_HISTORY,
            "perform_accessibility_action" to CAPABILITY_ACCESSIBILITY_ACTION,
            "set_progress" to CAPABILITY_SET_PROGRESS,
            "set_location" to CAPABILITY_SET_LOCATION,
            "await_notification" to CAPABILITY_AWAIT_NOTIFICATION,
            "list_notifications" to CAPABILITY_LIST_NOTIFICATIONS,
            "open_notification" to CAPABILITY_OPEN_NOTIFICATION,
            "dismiss_notification" to CAPABILITY_DISMISS_NOTIFICATION,
            "multi_tap" to CAPABILITY_MULTI_TAP,
            "hold" to CAPABILITY_TIMED_PRESS,
            "wait_state" to CAPABILITY_WAIT_STATE,
            "wait_stable" to CAPABILITY_WAIT_STABLE,
            "wait_count" to CAPABILITY_WAIT_COUNT,
            "tap_outside_panel" to CAPABILITY_TAP_OUTSIDE_PANEL,
        )

    /** Empty sets explicitly exclude attachment/control-plane RPCs, not device operations. */
    val deviceRpcs: Map<String, Set<CapabilityId>> =
        mapOf(
            "ListDevices" to emptySet(),
            "ListAvds" to emptySet(),
            "StartEmulator" to emptySet(),
            "WaitEmulatorReady" to emptySet(),
            "StopEmulator" to emptySet(),
            "GetEmulatorNetwork" to setOf(CAPABILITY_EMULATOR_NETWORK),
            "SetEmulatorNetworkSpeed" to setOf(CAPABILITY_EMULATOR_NETWORK),
            "SetEmulatorNetworkLatency" to setOf(CAPABILITY_EMULATOR_NETWORK),
            "SetEmulatorCameraImage" to setOf(CAPABILITY_EMULATOR_CAMERA),
            "ClearEmulatorCameraImage" to setOf(CAPABILITY_EMULATOR_CAMERA),
            "EmulatorAction" to setOf(CAPABILITY_EMULATOR_ACTIONS),
            "Unquarantine" to emptySet(),
            "Attach" to emptySet(),
            "Detach" to emptySet(),
            "Execute" to emptySet(),
            "WatchDeviceEvents" to setOf(CAPABILITY_DEVICE_EVENTS),
            "GetDeviceCapabilities" to emptySet(),
            "Screenshot" to setOf(CAPABILITY_SCREENSHOT),
            "DriverLog" to setOf(CAPABILITY_DRIVER_LOG),
            "DeviceLogs" to setOf(CAPABILITY_DEVICE_LOGS),
            "ListAppDeaths" to emptySet(),
            "AcknowledgeAppDeaths" to emptySet(),
            "StartRecording" to
                setOf(
                    CAPABILITY_RECORD_VIDEO,
                    CAPABILITY_RECORD_AUDIO_OUTPUT,
                    CAPABILITY_RECORD_AUDIO_PLAYBACK,
                    CAPABILITY_RECORD_AUDIO_MIC,
                ),
            "StopRecording" to setOf(CAPABILITY_STOP_RECORDING),
            "StartPerformanceCapture" to setOf(CAPABILITY_PERFORMANCE_FRAMES, CAPABILITY_PERFORMANCE_MEMORY, CAPABILITY_PERFORMANCE_PROCESS),
            "StopPerformanceCapture" to setOf(CAPABILITY_STOP_PERFORMANCE_CAPTURE),
            "StartSystemTrace" to setOf(CAPABILITY_SYSTEM_TRACE, CAPABILITY_NATIVE_HEAP_PROFILE, CAPABILITY_JAVA_HEAP_GRAPH),
            "StopSystemTrace" to setOf(CAPABILITY_STOP_SYSTEM_TRACE),
            "DumpHeap" to setOf(CAPABILITY_HEAP_DUMP),
            "StartAppProfile" to setOf(CAPABILITY_CPU_PROFILE, CAPABILITY_METHOD_TRACE),
            "StopAppProfile" to setOf(CAPABILITY_STOP_APP_PROFILE),
            "ScreenSnapshot" to setOf(CAPABILITY_SCREEN_SNAPSHOT),
            "ResolveRef" to setOf(CAPABILITY_RESOLVE_REF),
            "SetAnimations" to setOf(CAPABILITY_DEVICE_SET_ANIMATIONS),
            "SetDarkMode" to setOf(CAPABILITY_DEVICE_SET_DARK_MODE),
            "SetFontScale" to setOf(CAPABILITY_DEVICE_SET_FONT_SCALE),
            "SetDensity" to setOf(CAPABILITY_DEVICE_SET_DENSITY),
            "SetNetwork" to setOf(CAPABILITY_DEVICE_SET_NETWORK, CAPABILITY_NETWORK_DISABLE_WIFI, CAPABILITY_NETWORK_ENABLE_AIRPLANE_MODE),
            "ListWifiAccessPoints" to setOf(CAPABILITY_LIST_WIFI_NETWORKS),
            "ListSavedWifiNetworks" to setOf(CAPABILITY_LIST_WIFI_NETWORKS),
            "ScanWifi" to setOf(CAPABILITY_SCAN_WIFI),
            "ConnectWifi" to setOf(CAPABILITY_CONNECT_WIFI),
            "SetSystemLocales" to setOf(CAPABILITY_DEVICE_SET_SYSTEM_LOCALES),
            "SetLocation" to setOf(CAPABILITY_SET_LOCATION),
            "SetStayAwake" to setOf(CAPABILITY_DEVICE_SET_STAY_AWAKE),
            "SetShowImeWithHardKeyboard" to setOf(CAPABILITY_DEVICE_SET_SHOW_IME_WITH_HARD_KEYBOARD),
            "SetAccessibilityDisplay" to setOf(CAPABILITY_DEVICE_SET_ACCESSIBILITY_DISPLAY, CAPABILITY_DEVICE_SET_BOLD_TEXT),
            "GetForegroundActivity" to setOf(CAPABILITY_GET_FOREGROUND_ACTIVITY),
            "Shell" to setOf(CAPABILITY_SHELL),
            "PushFile" to setOf(CAPABILITY_PUSH_FILE),
            "PullFile" to setOf(CAPABILITY_PULL_FILE),
            "AddMedia" to setOf(CAPABILITY_ADD_MEDIA),
            "InjectMicrophone" to setOf(CAPABILITY_INJECT_MICROPHONE),
            "PlayMicrophone" to setOf(CAPABILITY_INJECT_MICROPHONE),
            "StopMicrophone" to setOf(CAPABILITY_INJECT_MICROPHONE),
            "GetMicrophoneStatus" to setOf(CAPABILITY_INJECT_MICROPHONE),
            "ListenAudio" to setOf(CAPABILITY_LISTEN_AUDIO_OUTPUT, CAPABILITY_LISTEN_AUDIO_PLAYBACK, CAPABILITY_LISTEN_AUDIO_MIC),
        )

    /** AwaitIdle is intentionally excluded: synchronization is a separate work in progress. */
    val appRpcs: Map<String, Set<CapabilityId>> =
        mapOf(
            "Install" to setOf(CAPABILITY_APP_INSTALL),
            "Uninstall" to setOf(CAPABILITY_APP_UNINSTALL),
            "IsInstalled" to setOf(CAPABILITY_APP_IS_INSTALLED),
            "GetVersion" to setOf(CAPABILITY_APP_IS_INSTALLED),
            "ForceStop" to setOf(CAPABILITY_APP_FORCE_STOP),
            "ClearData" to setOf(CAPABILITY_APP_CLEAR_DATA),
            "GrantPermission" to setOf(CAPABILITY_APP_GRANT_PERMISSION),
            "RevokePermission" to setOf(CAPABILITY_APP_REVOKE_PERMISSION),
            "IsPermissionGranted" to setOf(CAPABILITY_APP_IS_PERMISSION_GRANTED),
            "SetLocales" to setOf(CAPABILITY_APP_SET_LOCALES),
            "GetLocales" to setOf(CAPABILITY_APP_GET_LOCALES),
            "Launch" to setOf(CAPABILITY_APP_LAUNCH),
            "ColdLaunch" to setOf(CAPABILITY_APP_COLD_LAUNCH),
            "Foreground" to setOf(CAPABILITY_APP_FOREGROUND),
            "OpenLink" to setOf(CAPABILITY_APP_OPEN_LINK),
            "Process" to setOf(CAPABILITY_APP_PROCESS),
            "IsRunning" to setOf(CAPABILITY_APP_IS_RUNNING),
            "LaunchReports" to setOf(CAPABILITY_LAUNCH_REPORTS),
            "AwaitIdle" to emptySet(),
        )

    val androidSystemRpcs = mapOf(
        "ActivityStack" to CAPABILITY_ACTIVITY_STACK,
        "FragmentStack" to CAPABILITY_FRAGMENT_STACK,
        "ListServices" to CAPABILITY_LIST_SERVICES,
        "ListJobs" to CAPABILITY_LIST_JOBS,
        "ListAlarms" to CAPABILITY_LIST_ALARMS,
        "ListExitReasons" to CAPABILITY_LIST_EXIT_REASONS,
        "ListWakeLocks" to CAPABILITY_LIST_WAKE_LOCKS,
        "AudioUsage" to CAPABILITY_AUDIO_USAGE,
        "ListLocationRequests" to CAPABILITY_LIST_LOCATION_REQUESTS,
        "ListSensorListeners" to CAPABILITY_LIST_SENSOR_LISTENERS,
        "ListAppOps" to CAPABILITY_LIST_APP_OPS,
        "KillBackgroundApp" to CAPABILITY_KILL_BACKGROUND_APP,
        "RunJob" to CAPABILITY_RUN_JOB,
        "SetDoze" to CAPABILITY_SET_DOZE,
        "SetStandbyBucket" to CAPABILITY_SET_STANDBY_BUCKET,
        "UnplugBattery" to CAPABILITY_UNPLUG_BATTERY,
        "SetBatteryLevel" to CAPABILITY_SET_BATTERY_LEVEL,
        "SendTrimMemory" to CAPABILITY_SEND_TRIM_MEMORY,
        "StartIntentActivity" to CAPABILITY_START_INTENT_ACTIVITY,
        "SendBroadcast" to CAPABILITY_SEND_BROADCAST,
        "StartIntentService" to CAPABILITY_START_INTENT_SERVICE,
        "StopIntentService" to CAPABILITY_STOP_INTENT_SERVICE,
    )

    val deviceDataRpcs: Map<String, Set<CapabilityId>> =
        mapOf(
            "CreateContact" to setOf(CAPABILITY_CONTACTS),
            "UpdateContact" to setOf(CAPABILITY_CONTACTS),
            "ListContacts" to setOf(CAPABILITY_CONTACTS),
            "CreateCalendarEvent" to setOf(CAPABILITY_CALENDAR_EVENTS),
            "UpdateCalendarEvent" to setOf(CAPABILITY_CALENDAR_EVENTS),
            "ListCalendarEvents" to setOf(CAPABILITY_CALENDAR_EVENTS),
            "CreateCall" to setOf(CAPABILITY_CALL_LOG),
            "UpdateCall" to setOf(CAPABILITY_CALL_LOG),
            "ListCalls" to setOf(CAPABILITY_CALL_LOG),
            "CreateTextMessage" to setOf(CAPABILITY_TEXT_MESSAGES),
            "UpdateTextMessage" to setOf(CAPABILITY_TEXT_MESSAGES),
            "ListTextMessages" to setOf(CAPABILITY_TEXT_MESSAGES),
            "DeleteDeviceData" to setOf(CAPABILITY_CONTACTS, CAPABILITY_CALENDAR_EVENTS, CAPABILITY_CALL_LOG, CAPABILITY_TEXT_MESSAGES),
        )
    private val deviceData = deviceDataRpcs.values.flatten().toSet()

    private val pages =
        setOf(
            CAPABILITY_ACCESSIBILITY_PAGE_UP,
            CAPABILITY_ACCESSIBILITY_PAGE_DOWN,
            CAPABILITY_ACCESSIBILITY_PAGE_LEFT,
            CAPABILITY_ACCESSIBILITY_PAGE_RIGHT,
        )
    private val actions =
        pages +
            setOf(
                CAPABILITY_ACCESSIBILITY_PRESS_AND_HOLD,
                CAPABILITY_ACCESSIBILITY_ACTION,
                CAPABILITY_SET_PROGRESS,
                CAPABILITY_KEYBOARD_IME_ACTION,
            )
    private val emulator = setOf(CAPABILITY_EMULATOR_NETWORK, CAPABILITY_EMULATOR_CAMERA, CAPABILITY_EMULATOR_ACTIONS)
    private val recording =
        setOf(CAPABILITY_RECORD_VIDEO, CAPABILITY_RECORD_AUDIO_OUTPUT, CAPABILITY_RECORD_AUDIO_PLAYBACK, CAPABILITY_RECORD_AUDIO_MIC)
    private val listening = setOf(CAPABILITY_LISTEN_AUDIO_OUTPUT, CAPABILITY_LISTEN_AUDIO_PLAYBACK, CAPABILITY_LISTEN_AUDIO_MIC)
    private val ids = (commands.values + deviceRpcs.values.flatten() + appRpcs.values.flatten() + actions + androidSystemRpcs.values + deviceData + CAPABILITY_START_INTENT_FOREGROUND_SERVICE).distinct().sortedBy { it.number }

    /** One result per catalog ID, sorted; no I/O, mutations, UI inspection or permission changes. */
    fun discover(facts: CapabilityFacts): List<DeviceCapability> =
        ids.map { id ->
            val minimum =
                when (id) {
                    CAPABILITY_LIST_EXIT_REASONS -> EXIT_HISTORY_API
                    CAPABILITY_ACTIVITY_STACK, CAPABILITY_FRAGMENT_STACK, CAPABILITY_LIST_SERVICES, CAPABILITY_LIST_JOBS, CAPABILITY_LIST_ALARMS,
                    CAPABILITY_LIST_WAKE_LOCKS, CAPABILITY_AUDIO_USAGE, CAPABILITY_LIST_LOCATION_REQUESTS,
                    CAPABILITY_LIST_SENSOR_LISTENERS, CAPABILITY_LIST_APP_OPS,
                    -> SYSTEM_DUMP_API
                    CAPABILITY_SET_STANDBY_BUCKET -> STANDBY_BUCKET_API
                    in androidSystemRpcs.values, CAPABILITY_START_INTENT_FOREGROUND_SERVICE -> 26
                    CAPABILITY_CONTACTS, CAPABILITY_CALENDAR_EVENTS -> CONTENT_WRITE_API
                    CAPABILITY_CALL_LOG -> CALL_LOG_API
                    CAPABILITY_TEXT_MESSAGES -> TEXT_MESSAGES_API
                    CAPABILITY_KEYBOARD_IME_ACTION -> OperationRequirements.IME_ACTION_API
                    in pages -> OperationRequirements.PAGE_ACTION_API
                    CAPABILITY_ACCESSIBILITY_PRESS_AND_HOLD -> OperationRequirements.PRESS_AND_HOLD_API
                    CAPABILITY_DEVICE_SET_DARK_MODE -> DeviceConditions.DARK_MODE_API
                    CAPABILITY_DEVICE_SET_NETWORK, CAPABILITY_NETWORK_DISABLE_WIFI, CAPABILITY_NETWORK_ENABLE_AIRPLANE_MODE -> DeviceConditions.NETWORK_API
                    CAPABILITY_LIST_WIFI_NETWORKS, CAPABILITY_SCAN_WIFI, CAPABILITY_CONNECT_WIFI -> DeviceWifi.WIFI_API
                    CAPABILITY_DEVICE_SET_BOLD_TEXT -> DeviceConditions.BOLD_TEXT_API
                    CAPABILITY_APP_SET_LOCALES, CAPABILITY_APP_GET_LOCALES -> APP_LOCALES_API
                    CAPABILITY_RECORD_AUDIO_OUTPUT, CAPABILITY_RECORD_AUDIO_MIC,
                    CAPABILITY_LISTEN_AUDIO_OUTPUT, CAPABILITY_LISTEN_AUDIO_MIC,
                    -> OperationRequirements.RECORD_AUDIO_API
                    CAPABILITY_RECORD_AUDIO_PLAYBACK, CAPABILITY_LISTEN_AUDIO_PLAYBACK -> OperationRequirements.RECORD_PLAYBACK_API
                    // As root from Android 10 on; a shell known not to be root needs Android 13.
                    CAPABILITY_INJECT_MICROPHONE -> if (facts.rootShell == false) MICROPHONE_INJECTION_API else MICROPHONE_INJECTION_ROOT_API
                    CAPABILITY_SYSTEM_TRACE, CAPABILITY_NATIVE_HEAP_PROFILE -> SystemTraceConfigs.MIN_API
                    CAPABILITY_JAVA_HEAP_GRAPH -> SystemTraceConfigs.JAVA_HEAP_GRAPH_API
                    CAPABILITY_HEAP_DUMP -> HeapDumps.MIN_API
                    CAPABILITY_CPU_PROFILE, CAPABILITY_METHOD_TRACE -> AppProfiles.MIN_API
                    else -> null
                }
            val requirements =
                buildList<CapabilityRequirement> {
                    if (id in androidSystemRpcs.values || id == CAPABILITY_START_INTENT_FOREGROUND_SERVICE) add(CAPABILITY_REQUIREMENT_ANDROID_SYSTEM_SHELL)
                    if (id in deviceData) add(CAPABILITY_REQUIREMENT_CONTENT_PROVIDER)
                    if (id in actions) add(CAPABILITY_REQUIREMENT_TARGET_OFFERS_ACTION)
                    if (id == CAPABILITY_DISMISS_KEYGUARD) add(CAPABILITY_REQUIREMENT_NONSECURE_KEYGUARD)
                    if (id == CAPABILITY_CHOOSE_PERMISSION) add(CAPABILITY_REQUIREMENT_PERMISSION_CHOICE_OFFERED)
                    if (id in recording || id in listening) add(CAPABILITY_REQUIREMENT_RECORDING_RUNTIME)
                    if (id == CAPABILITY_RECORD_AUDIO_PLAYBACK || id == CAPABILITY_LISTEN_AUDIO_PLAYBACK) {
                        add(CAPABILITY_REQUIREMENT_CAPTURE_NOT_EXCLUDED)
                    }
                    if (id == CAPABILITY_DEVICE_SET_NETWORK && overNetwork(facts.serial)) add(CAPABILITY_REQUIREMENT_SAFE_NETWORK_VALUES)
                    if (id == CAPABILITY_STOP_RECORDING) add(CAPABILITY_REQUIREMENT_RECORDING_ACTIVE)
                    if (id == CAPABILITY_INJECT_MICROPHONE) {
                        add(CAPABILITY_REQUIREMENT_AUDIO_POLICY_ACCEPTED)
                        if (facts.rootShell == null && (facts.apiLevel == null || facts.apiLevel < MICROPHONE_INJECTION_API)) add(CAPABILITY_REQUIREMENT_ROOT_ADB_SHELL)
                    }
                    if (id == CAPABILITY_PERFORMANCE_FRAMES) add(CAPABILITY_REQUIREMENT_ANDROID_RENDERED_UI)
                    if (id == CAPABILITY_STOP_PERFORMANCE_CAPTURE) add(CAPABILITY_REQUIREMENT_PERFORMANCE_CAPTURE_ACTIVE)
                    if (id == CAPABILITY_STOP_SYSTEM_TRACE) add(CAPABILITY_REQUIREMENT_SYSTEM_TRACE_ACTIVE)
                    if (id == CAPABILITY_HEAP_DUMP) add(CAPABILITY_REQUIREMENT_DEBUGGABLE_APP)
                    if (id in setOf(CAPABILITY_NATIVE_HEAP_PROFILE, CAPABILITY_JAVA_HEAP_GRAPH, CAPABILITY_CPU_PROFILE, CAPABILITY_METHOD_TRACE)) {
                        add(CAPABILITY_REQUIREMENT_PROFILEABLE_APP)
                    }
                    if (id == CAPABILITY_STOP_APP_PROFILE) add(CAPABILITY_REQUIREMENT_APP_PROFILE_ACTIVE)
                }
            val wire =
                when (id) {
                    CAPABILITY_SCREENSHOT -> "artifact.screenshot.v1"
                    CAPABILITY_DEVICE_EVENTS -> io.github.noamcohen48.tap.protocol.DEVICE_EVENTS_CAPABILITY
                    CAPABILITY_DUMP_HIERARCHY, CAPABILITY_SCREEN_SNAPSHOT -> "diagnostic.hierarchy.v1"
                    CAPABILITY_PRESS_KEY, CAPABILITY_TYPE_TEXT, CAPABILITY_HIDE_KEYBOARD -> "input.key-events.v1"
                    else -> null
                }
            val reasons =
                buildList {
                    if (minimum != null && facts.apiLevel != null && facts.apiLevel > 0 &&
                        facts.apiLevel < minimum
                    ) {
                        add(CAPABILITY_REASON_REQUIRES_API)
                    }
                    if (id in recording && facts.scrcpyAvailable == false) add(CAPABILITY_REASON_MISSING_HOST_TOOL)
                    if (id in listening && facts.scrcpyServerAvailable == false) add(CAPABILITY_REASON_MISSING_HOST_TOOL)
                    if (id in setOf(CAPABILITY_NETWORK_DISABLE_WIFI, CAPABILITY_NETWORK_ENABLE_AIRPLANE_MODE, CAPABILITY_CONNECT_WIFI) &&
                        overNetwork(facts.serial)
                    ) {
                        add(CAPABILITY_REASON_NETWORK_ADB)
                    }
                    if (wire != null && wire !in facts.negotiatedCapabilities) add(CAPABILITY_REASON_NOT_NEGOTIATED)
                }.toMutableList()
            val status =
                when {
                    id in emulator && !localEmulatorSerial(facts.serial) -> {
                        reasons.add(CAPABILITY_REASON_PREREQUISITE)
                        CAPABILITY_STATUS_UNSUPPORTED
                    }

                    id in emulator -> {
                        reasons.add(CAPABILITY_REASON_PREREQUISITE)
                        CAPABILITY_STATUS_CONDITIONAL
                    }

                    reasons.isNotEmpty() -> {
                        CAPABILITY_STATUS_UNSUPPORTED
                    }

                    (minimum != null && (facts.apiLevel == null || facts.apiLevel <= 0)) ||
                        (id in recording && facts.scrcpyAvailable == null) ||
                        (id in listening && facts.scrcpyServerAvailable == null) -> {
                        reasons.add(CAPABILITY_REASON_FACT_UNAVAILABLE)
                        CAPABILITY_STATUS_UNKNOWN
                    }

                    requirements.isNotEmpty() -> {
                        reasons.add(CAPABILITY_REASON_PREREQUISITE)
                        CAPABILITY_STATUS_CONDITIONAL
                    }

                    else -> {
                        CAPABILITY_STATUS_SUPPORTED
                    }
                }
            val detail =
                buildList {
                    if (id == CAPABILITY_INJECT_MICROPHONE) {
                        add(
                            "Requires Android API $MICROPHONE_INJECTION_API, or API $MICROPHONE_INJECTION_ROOT_API with a root ADB shell (adb root); " +
                                "device API ${facts.apiLevel ?: "unknown"}.",
                        )
                    } else if (minimum != null) {
                        add("Requires Android API $minimum; device API ${facts.apiLevel ?: "unknown"}.")
                    }
                    if (CAPABILITY_REASON_MISSING_HOST_TOOL in reasons) {
                        add(if (id in listening) "The daemon has no scrcpy server (--scrcpy-server)." else "scrcpy is not executable on the daemon host.")
                    }
                    if (CAPABILITY_REASON_NETWORK_ADB in reasons) add("Refused: this change would disconnect network ADB.")
                    if (id in androidSystemRpcs.values || id == CAPABILITY_START_INTENT_FOREGROUND_SERVICE) add("Requires the Android system service to expose its shell operation on this build.")
                    if (id in deviceData) add("The device must have this content provider and open it to the ADB shell, as Android does.")
                    if (id == CAPABILITY_CONNECT_WIFI) add("Requires USB ADB or a local emulator, and a reachable Wi-Fi network.")
                    if (CAPABILITY_REASON_NOT_NEGOTIATED in reasons) add("Driver did not negotiate $wire.")
                    if (CAPABILITY_REASON_FACT_UNAVAILABLE in reasons) add("A required device or host fact could not be established.")
                    if (id in emulator) add("Requires a local Android SDK emulator with a reachable console.")
                    if (id == CAPABILITY_EMULATOR_NETWORK) add("Applies to emulator Ethernet/cellular shaping, subject to the guest route.")
                    if (id == CAPABILITY_EMULATOR_CAMERA) add("Requires a VirtualScene camera and a caller-owned default poster slot.")
                    if (id == CAPABILITY_EMULATOR_ACTIONS) add("Each action requires its corresponding emulated hardware and guest support.")
                    if (id in actions) add("The target must offer the requested accessibility action; inspect the element's actions.")
                    if (id == CAPABILITY_DISMISS_KEYGUARD) add("Only a keyguard without a PIN, pattern or password can be dismissed.")
                    if (id == CAPABILITY_CHOOSE_PERMISSION) add("The permission dialog must offer the requested choice and accuracy.")
                    if (id in
                        recording
                    ) {
                        add("Recording still requires compatible scrcpy, device encoders and capture access; discovery starts no process.")
                    }
                    if (id in listening) {
                        add("Listening still requires device encoders and capture access; discovery starts no process.")
                    }
                    if (id == CAPABILITY_RECORD_AUDIO_PLAYBACK || id == CAPABILITY_LISTEN_AUDIO_PLAYBACK) {
                        add("Apps may exclude their playback audio; silence does not prove the app was silent.")
                    }
                    if (id == CAPABILITY_DEVICE_SET_NETWORK &&
                        overNetwork(facts.serial)
                    ) {
                        add("Over network ADB, Wi-Fi off and airplane mode on are refused.")
                    }
                    if (id == CAPABILITY_SHELL) {
                        add("Tap does not restore what a shell command changes.")
                    }
                    if (id == CAPABILITY_STOP_RECORDING) add("A recording must have been started on this attachment.")
                    if (id == CAPABILITY_PERFORMANCE_FRAMES) {
                        add("Frame timings cover what the app draws with Android's renderer, not SurfaceView, GL or Vulkan surfaces.")
                    }
                    if (id == CAPABILITY_STOP_PERFORMANCE_CAPTURE) add("A performance capture must have been started on this attachment.")
                    if (id == CAPABILITY_SYSTEM_TRACE && facts.apiLevel != null && facts.apiLevel < SystemTraceConfigs.TRACED_DEFAULT_ON_API) {
                        add("On Android 10 Tap turns on Perfetto's tracing service (persist.traced.enable) and restores it at detach.")
                    }
                    if (id == CAPABILITY_STOP_SYSTEM_TRACE) add("A system trace must have been started on this attachment.")
                    if (id == CAPABILITY_HEAP_DUMP) {
                        add("Android dumps the heap only of a debuggable app, or of any app on a debuggable (userdebug or eng) build.")
                    }
                    if (id == CAPABILITY_NATIVE_HEAP_PROFILE) {
                        add("On user builds heapprofd profiles only a profileable or debuggable app; any other gets an empty profile, not an error.")
                    }
                    if (id == CAPABILITY_JAVA_HEAP_GRAPH) add("On user builds only a profileable or debuggable app's Java heap is dumped.")
                    if (id == CAPABILITY_CPU_PROFILE || id == CAPABILITY_METHOD_TRACE) {
                        add("On user builds Android profiles only a profileable or debuggable app; any other is refused.")
                    }
                    if (id == CAPABILITY_STOP_APP_PROFILE) add("An app profile must have been started on this attachment.")
                    if (id == CAPABILITY_LAUNCH_REPORTS) add("Fully drawn is reported only by an app that calls Activity.reportFullyDrawn().")
                    if (id == CAPABILITY_INJECT_MICROPHONE) {
                        add("Firmware may refuse the shell's audio policy, and an app may record with another preset; check what it recorded.")
                    }
                    if (id ==
                        CAPABILITY_CLIPBOARD_READ
                    ) {
                        add("Tap adopts shell background-read permission on API 29+; no manual IME or focus setup is normally needed.")
                    }
                    if (id in
                        setOf(
                            CAPABILITY_AWAIT_NOTIFICATION,
                            CAPABILITY_LIST_NOTIFICATIONS,
                            CAPABILITY_OPEN_NOTIFICATION,
                            CAPABILITY_DISMISS_NOTIFICATION,
                        )
                    ) {
                        add("Tap grants notification-listener access on the first notification operation, not during discovery.")
                    }
                    add("Execution-time checks and Android acceptance still apply.")
                }.joinToString(" ")
            DeviceCapability
                .newBuilder()
                .setId(id)
                .setStatus(status)
                .addAllReasons(reasons)
                .addAllRequirements(requirements)
                .setDetail(detail)
                .apply { minimum?.let { requiredApi = it } }
                .build()
        }
}

/**
 * Inspect executable presence only, without starting a process or touching the device. A present
 * tool is not proof of compatible flags/codecs. Null means inspection failed or PATH was excessive.
 */
internal fun executableAvailable(
    executable: String,
    searchPath: String? = System.getenv("PATH"),
): Boolean? =
    try {
        if ('/' in executable) {
            Path.of(executable).let { Files.isRegularFile(it) && Files.isExecutable(it) }
        } else {
            val directories = searchPath?.split(java.io.File.pathSeparator) ?: emptyList()
            if (directories.size > 128) {
                null
            } else {
                directories.any { directory ->
                    Path.of(directory.ifEmpty { "." }, executable).let { Files.isRegularFile(it) && Files.isExecutable(it) }
                }
            }
        }
    } catch (_: SecurityException) {
        null
    } catch (_: java.nio.file.InvalidPathException) {
        null
    }
