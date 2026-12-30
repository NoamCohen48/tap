package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.AcknowledgeAppDeathsRequest
import io.github.noamcohen48.tap.api.v1.AcknowledgeAppDeathsResponse
import io.github.noamcohen48.tap.api.v1.AddMediaRequest
import io.github.noamcohen48.tap.api.v1.AddMediaResponse
import io.github.noamcohen48.tap.api.v1.AttachRequest
import io.github.noamcohen48.tap.api.v1.AttachResponse
import io.github.noamcohen48.tap.api.v1.ClearEmulatorCameraImageRequest
import io.github.noamcohen48.tap.api.v1.ClearEmulatorCameraImageResponse
import io.github.noamcohen48.tap.api.v1.ConnectWifiRequest
import io.github.noamcohen48.tap.api.v1.ConnectWifiResponse
import io.github.noamcohen48.tap.api.v1.DetachRequest
import io.github.noamcohen48.tap.api.v1.DetachResponse
import io.github.noamcohen48.tap.api.v1.DeviceLogsRequest
import io.github.noamcohen48.tap.api.v1.DeviceLogsResponse
import io.github.noamcohen48.tap.api.v1.DeviceServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.DriverLogRequest
import io.github.noamcohen48.tap.api.v1.DriverLogResponse
import io.github.noamcohen48.tap.api.v1.DumpHeapRequest
import io.github.noamcohen48.tap.api.v1.DumpHeapResponse
import io.github.noamcohen48.tap.api.v1.EmulatorActionRequest
import io.github.noamcohen48.tap.api.v1.EmulatorActionResponse
import io.github.noamcohen48.tap.api.v1.ExecuteRequest
import io.github.noamcohen48.tap.api.v1.ExecuteResponse
import io.github.noamcohen48.tap.api.v1.GetDeviceCapabilitiesRequest
import io.github.noamcohen48.tap.api.v1.GetDeviceCapabilitiesResponse
import io.github.noamcohen48.tap.api.v1.GetEmulatorNetworkRequest
import io.github.noamcohen48.tap.api.v1.GetEmulatorNetworkResponse
import io.github.noamcohen48.tap.api.v1.GetForegroundActivityRequest
import io.github.noamcohen48.tap.api.v1.GetForegroundActivityResponse
import io.github.noamcohen48.tap.api.v1.GetMicrophoneStatusRequest
import io.github.noamcohen48.tap.api.v1.GetMicrophoneStatusResponse
import io.github.noamcohen48.tap.api.v1.InjectMicrophoneRequest
import io.github.noamcohen48.tap.api.v1.InjectMicrophoneResponse
import io.github.noamcohen48.tap.api.v1.ListAppDeathsRequest
import io.github.noamcohen48.tap.api.v1.ListAppDeathsResponse
import io.github.noamcohen48.tap.api.v1.ListAvdsRequest
import io.github.noamcohen48.tap.api.v1.ListAvdsResponse
import io.github.noamcohen48.tap.api.v1.ListDevicesRequest
import io.github.noamcohen48.tap.api.v1.ListSavedWifiNetworksRequest
import io.github.noamcohen48.tap.api.v1.ListSavedWifiNetworksResponse
import io.github.noamcohen48.tap.api.v1.ListWifiAccessPointsRequest
import io.github.noamcohen48.tap.api.v1.ListWifiAccessPointsResponse
import io.github.noamcohen48.tap.api.v1.ListenAudioRequest
import io.github.noamcohen48.tap.api.v1.ListenAudioResponse
import io.github.noamcohen48.tap.api.v1.PlayMicrophoneRequest
import io.github.noamcohen48.tap.api.v1.PlayMicrophoneResponse
import io.github.noamcohen48.tap.api.v1.PullFileRequest
import io.github.noamcohen48.tap.api.v1.PullFileResponse
import io.github.noamcohen48.tap.api.v1.PushFileRequest
import io.github.noamcohen48.tap.api.v1.PushFileResponse
import io.github.noamcohen48.tap.api.v1.ResolveRefRequest
import io.github.noamcohen48.tap.api.v1.ResolveRefResponse
import io.github.noamcohen48.tap.api.v1.ScanWifiRequest
import io.github.noamcohen48.tap.api.v1.ScanWifiResponse
import io.github.noamcohen48.tap.api.v1.ScreenSnapshotRequest
import io.github.noamcohen48.tap.api.v1.ScreenSnapshotResponse
import io.github.noamcohen48.tap.api.v1.ScreenshotRequest
import io.github.noamcohen48.tap.api.v1.ScreenshotResponse
import io.github.noamcohen48.tap.api.v1.SetAccessibilityDisplayRequest
import io.github.noamcohen48.tap.api.v1.SetAccessibilityDisplayResponse
import io.github.noamcohen48.tap.api.v1.SetAnimationsRequest
import io.github.noamcohen48.tap.api.v1.SetAnimationsResponse
import io.github.noamcohen48.tap.api.v1.SetDarkModeRequest
import io.github.noamcohen48.tap.api.v1.SetDarkModeResponse
import io.github.noamcohen48.tap.api.v1.SetDensityRequest
import io.github.noamcohen48.tap.api.v1.SetDensityResponse
import io.github.noamcohen48.tap.api.v1.SetEmulatorCameraImageRequest
import io.github.noamcohen48.tap.api.v1.SetEmulatorCameraImageResponse
import io.github.noamcohen48.tap.api.v1.SetEmulatorNetworkLatencyRequest
import io.github.noamcohen48.tap.api.v1.SetEmulatorNetworkLatencyResponse
import io.github.noamcohen48.tap.api.v1.SetEmulatorNetworkSpeedRequest
import io.github.noamcohen48.tap.api.v1.SetEmulatorNetworkSpeedResponse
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
import io.github.noamcohen48.tap.api.v1.ShellRequest
import io.github.noamcohen48.tap.api.v1.ShellResponse
import io.github.noamcohen48.tap.api.v1.StartAppProfileRequest
import io.github.noamcohen48.tap.api.v1.StartAppProfileResponse
import io.github.noamcohen48.tap.api.v1.StartEmulatorRequest
import io.github.noamcohen48.tap.api.v1.StartEmulatorResponse
import io.github.noamcohen48.tap.api.v1.StartPerformanceCaptureRequest
import io.github.noamcohen48.tap.api.v1.StartPerformanceCaptureResponse
import io.github.noamcohen48.tap.api.v1.StartRecordingRequest
import io.github.noamcohen48.tap.api.v1.StartRecordingResponse
import io.github.noamcohen48.tap.api.v1.StartSystemTraceRequest
import io.github.noamcohen48.tap.api.v1.StartSystemTraceResponse
import io.github.noamcohen48.tap.api.v1.StopAppProfileRequest
import io.github.noamcohen48.tap.api.v1.StopAppProfileResponse
import io.github.noamcohen48.tap.api.v1.StopEmulatorRequest
import io.github.noamcohen48.tap.api.v1.StopEmulatorResponse
import io.github.noamcohen48.tap.api.v1.StopMicrophoneRequest
import io.github.noamcohen48.tap.api.v1.StopMicrophoneResponse
import io.github.noamcohen48.tap.api.v1.StopPerformanceCaptureRequest
import io.github.noamcohen48.tap.api.v1.StopPerformanceCaptureResponse
import io.github.noamcohen48.tap.api.v1.StopRecordingRequest
import io.github.noamcohen48.tap.api.v1.StopRecordingResponse
import io.github.noamcohen48.tap.api.v1.StopSystemTraceRequest
import io.github.noamcohen48.tap.api.v1.StopSystemTraceResponse
import io.github.noamcohen48.tap.api.v1.UnquarantineRequest
import io.github.noamcohen48.tap.api.v1.UnquarantineResponse
import io.github.noamcohen48.tap.api.v1.WaitEmulatorReadyRequest
import io.github.noamcohen48.tap.api.v1.WaitEmulatorReadyResponse
import io.github.noamcohen48.tap.api.v1.WatchDeviceEventsRequest
import io.github.noamcohen48.tap.api.v1.WatchDeviceEventsResponse
import io.github.noamcohen48.tap.daemon.core.TapDaemon
import kotlinx.coroutines.flow.Flow

/**
 * `tap.v1.DeviceService`: gRPC wants all its RPCs in one class, so this one only hands each to the
 * handlers of its area.
 */
class DeviceService(
    daemon: TapDaemon,
) : DeviceServiceGrpcKt.DeviceServiceCoroutineImplBase() {
    private val transfers = FileTransfers(daemon)
    private val emulators = EmulatorHandlers(daemon)
    private val attachments = AttachmentHandlers(daemon)
    private val commands = CommandHandlers(daemon)
    private val screen = ScreenHandlers(daemon)
    private val profiling = ProfilingHandlers(daemon, transfers)
    private val recordings = RecordingHandlers(daemon)
    private val logs = DeviceEvidenceHandlers(daemon)
    private val conditions = ConditionHandlers(daemon)
    private val files = FileHandlers(daemon, transfers)
    private val shells = ShellHandlers(daemon)
    private val microphone = MicrophoneHandlers(daemon, transfers)

    override suspend fun listAvds(request: ListAvdsRequest): ListAvdsResponse = emulators.listAvds(request)

    override suspend fun startEmulator(request: StartEmulatorRequest): StartEmulatorResponse = emulators.startEmulator(request)

    override suspend fun waitEmulatorReady(request: WaitEmulatorReadyRequest): WaitEmulatorReadyResponse = emulators.waitEmulatorReady(request)

    override suspend fun stopEmulator(request: StopEmulatorRequest): StopEmulatorResponse = emulators.stopEmulator(request)

    override suspend fun getEmulatorNetwork(request: GetEmulatorNetworkRequest): GetEmulatorNetworkResponse = emulators.getEmulatorNetwork(request)

    override suspend fun setEmulatorNetworkSpeed(request: SetEmulatorNetworkSpeedRequest): SetEmulatorNetworkSpeedResponse = emulators.setEmulatorNetworkSpeed(request)

    override suspend fun setEmulatorNetworkLatency(request: SetEmulatorNetworkLatencyRequest): SetEmulatorNetworkLatencyResponse = emulators.setEmulatorNetworkLatency(request)

    override suspend fun setEmulatorCameraImage(request: SetEmulatorCameraImageRequest): SetEmulatorCameraImageResponse = emulators.setEmulatorCameraImage(request)

    override suspend fun clearEmulatorCameraImage(request: ClearEmulatorCameraImageRequest): ClearEmulatorCameraImageResponse = emulators.clearEmulatorCameraImage(request)

    override suspend fun emulatorAction(request: EmulatorActionRequest): EmulatorActionResponse = emulators.emulatorAction(request)

    override suspend fun listDevices(request: ListDevicesRequest) = attachments.listDevices(request)

    override suspend fun unquarantine(request: UnquarantineRequest): UnquarantineResponse = attachments.unquarantine(request)

    override suspend fun attach(request: AttachRequest): AttachResponse = attachments.attach(request)

    override suspend fun getDeviceCapabilities(request: GetDeviceCapabilitiesRequest): GetDeviceCapabilitiesResponse = attachments.getDeviceCapabilities(request)

    override suspend fun detach(request: DetachRequest): DetachResponse = attachments.detach(request)

    override fun watchDeviceEvents(request: WatchDeviceEventsRequest): Flow<WatchDeviceEventsResponse> = screen.watchDeviceEvents(request)

    override suspend fun execute(request: ExecuteRequest): ExecuteResponse = commands.execute(request)

    override suspend fun screenshot(request: ScreenshotRequest): ScreenshotResponse = screen.screenshot(request)

    override suspend fun screenSnapshot(request: ScreenSnapshotRequest): ScreenSnapshotResponse = screen.screenSnapshot(request)

    override suspend fun resolveRef(request: ResolveRefRequest): ResolveRefResponse = screen.resolveRef(request)

    override suspend fun startPerformanceCapture(request: StartPerformanceCaptureRequest): StartPerformanceCaptureResponse = profiling.startPerformanceCapture(request)

    override suspend fun stopPerformanceCapture(request: StopPerformanceCaptureRequest): StopPerformanceCaptureResponse = profiling.stopPerformanceCapture(request)

    override suspend fun startSystemTrace(request: StartSystemTraceRequest): StartSystemTraceResponse = profiling.startSystemTrace(request)

    override fun stopSystemTrace(request: StopSystemTraceRequest): Flow<StopSystemTraceResponse> = profiling.stopSystemTrace(request)

    override fun dumpHeap(request: DumpHeapRequest): Flow<DumpHeapResponse> = profiling.dumpHeap(request)

    override suspend fun startAppProfile(request: StartAppProfileRequest): StartAppProfileResponse = profiling.startAppProfile(request)

    override fun stopAppProfile(request: StopAppProfileRequest): Flow<StopAppProfileResponse> = profiling.stopAppProfile(request)

    override suspend fun startRecording(request: StartRecordingRequest): StartRecordingResponse = recordings.startRecording(request)

    override fun listenAudio(request: ListenAudioRequest): Flow<ListenAudioResponse> = recordings.listenAudio(request)

    override fun stopRecording(request: StopRecordingRequest): Flow<StopRecordingResponse> = recordings.stopRecording(request)

    override suspend fun driverLog(request: DriverLogRequest): DriverLogResponse = logs.driverLog(request)

    override suspend fun listAppDeaths(request: ListAppDeathsRequest): ListAppDeathsResponse = logs.listAppDeaths(request)

    override suspend fun acknowledgeAppDeaths(request: AcknowledgeAppDeathsRequest): AcknowledgeAppDeathsResponse = logs.acknowledgeAppDeaths(request)

    override suspend fun deviceLogs(request: DeviceLogsRequest): DeviceLogsResponse = logs.deviceLogs(request)

    override suspend fun setAnimations(request: SetAnimationsRequest): SetAnimationsResponse = conditions.setAnimations(request)

    override suspend fun setDarkMode(request: SetDarkModeRequest): SetDarkModeResponse = conditions.setDarkMode(request)

    override suspend fun setFontScale(request: SetFontScaleRequest): SetFontScaleResponse = conditions.setFontScale(request)

    override suspend fun setDensity(request: SetDensityRequest): SetDensityResponse = conditions.setDensity(request)

    override suspend fun setNetwork(request: SetNetworkRequest): SetNetworkResponse = conditions.setNetwork(request)

    override suspend fun setSystemLocales(request: SetSystemLocalesRequest): SetSystemLocalesResponse = conditions.setSystemLocales(request)

    override suspend fun listWifiAccessPoints(request: ListWifiAccessPointsRequest): ListWifiAccessPointsResponse = conditions.listWifiAccessPoints(request)

    override suspend fun listSavedWifiNetworks(request: ListSavedWifiNetworksRequest): ListSavedWifiNetworksResponse = conditions.listSavedWifiNetworks(request)

    override suspend fun scanWifi(request: ScanWifiRequest): ScanWifiResponse = conditions.scanWifi(request)

    override suspend fun connectWifi(request: ConnectWifiRequest): ConnectWifiResponse = conditions.connectWifi(request)

    override suspend fun setLocation(request: SetLocationRequest): SetLocationResponse = conditions.setLocation(request)

    override suspend fun setStayAwake(request: SetStayAwakeRequest): SetStayAwakeResponse = conditions.setStayAwake(request)

    override suspend fun setShowImeWithHardKeyboard(request: SetShowImeWithHardKeyboardRequest): SetShowImeWithHardKeyboardResponse = conditions.setShowImeWithHardKeyboard(request)

    override suspend fun setAccessibilityDisplay(request: SetAccessibilityDisplayRequest): SetAccessibilityDisplayResponse = conditions.setAccessibilityDisplay(request)

    override suspend fun getForegroundActivity(request: GetForegroundActivityRequest): GetForegroundActivityResponse = screen.getForegroundActivity(request)

    override suspend fun shell(request: ShellRequest): ShellResponse = shells.shell(request)

    override suspend fun pushFile(requests: Flow<PushFileRequest>): PushFileResponse = files.pushFile(requests)

    override fun pullFile(request: PullFileRequest): Flow<PullFileResponse> = files.pullFile(request)

    override suspend fun addMedia(requests: Flow<AddMediaRequest>): AddMediaResponse = files.addMedia(requests)

    override fun injectMicrophone(requests: Flow<InjectMicrophoneRequest>): Flow<InjectMicrophoneResponse> = microphone.injectMicrophone(requests)

    override suspend fun playMicrophone(requests: Flow<PlayMicrophoneRequest>): PlayMicrophoneResponse = microphone.playMicrophone(requests)

    override suspend fun stopMicrophone(request: StopMicrophoneRequest): StopMicrophoneResponse = microphone.stopMicrophone(request)

    override suspend fun getMicrophoneStatus(request: GetMicrophoneStatusRequest): GetMicrophoneStatusResponse = microphone.getMicrophoneStatus(request)
}
