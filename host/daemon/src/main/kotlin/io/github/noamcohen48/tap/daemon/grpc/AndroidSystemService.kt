package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.ActivityStackRequest
import io.github.noamcohen48.tap.api.v1.ActivityStackResponse
import io.github.noamcohen48.tap.api.v1.AndroidSystemServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.AppTarget
import io.github.noamcohen48.tap.api.v1.DeviceCall
import io.github.noamcohen48.tap.api.v1.ListWakeLocksRequest
import io.github.noamcohen48.tap.api.v1.ListWakeLocksResponse
import io.github.noamcohen48.tap.api.v1.AudioUsageRequest
import io.github.noamcohen48.tap.api.v1.AudioUsageResponse
import io.github.noamcohen48.tap.api.v1.ListLocationRequestsRequest
import io.github.noamcohen48.tap.api.v1.ListLocationRequestsResponse
import io.github.noamcohen48.tap.api.v1.ListSensorListenersRequest
import io.github.noamcohen48.tap.api.v1.ListSensorListenersResponse
import io.github.noamcohen48.tap.api.v1.ListAppOpsRequest
import io.github.noamcohen48.tap.api.v1.ListAppOpsResponse
import io.github.noamcohen48.tap.api.v1.FragmentStackRequest
import io.github.noamcohen48.tap.api.v1.FragmentStackResponse
import io.github.noamcohen48.tap.api.v1.ListAlarmsRequest
import io.github.noamcohen48.tap.api.v1.ListAlarmsResponse
import io.github.noamcohen48.tap.api.v1.ListExitReasonsRequest
import io.github.noamcohen48.tap.api.v1.ListExitReasonsResponse
import io.github.noamcohen48.tap.api.v1.ListJobsRequest
import io.github.noamcohen48.tap.api.v1.ListJobsResponse
import io.github.noamcohen48.tap.api.v1.ListServicesRequest
import io.github.noamcohen48.tap.api.v1.ListServicesResponse
import io.github.noamcohen48.tap.api.v1.KillBackgroundAppRequest
import io.github.noamcohen48.tap.api.v1.KillBackgroundAppResponse
import io.github.noamcohen48.tap.api.v1.RunJobRequest
import io.github.noamcohen48.tap.api.v1.RunJobResponse
import io.github.noamcohen48.tap.api.v1.SetDozeRequest
import io.github.noamcohen48.tap.api.v1.SetDozeResponse
import io.github.noamcohen48.tap.api.v1.SetStandbyBucketRequest
import io.github.noamcohen48.tap.api.v1.SetStandbyBucketResponse
import io.github.noamcohen48.tap.api.v1.UnplugBatteryRequest
import io.github.noamcohen48.tap.api.v1.UnplugBatteryResponse
import io.github.noamcohen48.tap.api.v1.SetBatteryLevelRequest
import io.github.noamcohen48.tap.api.v1.SetBatteryLevelResponse
import io.github.noamcohen48.tap.api.v1.SendTrimMemoryRequest
import io.github.noamcohen48.tap.api.v1.SendTrimMemoryResponse
import io.github.noamcohen48.tap.api.v1.StartIntentActivityRequest
import io.github.noamcohen48.tap.api.v1.StartIntentActivityResponse
import io.github.noamcohen48.tap.api.v1.SendBroadcastRequest
import io.github.noamcohen48.tap.api.v1.SendBroadcastResponse
import io.github.noamcohen48.tap.api.v1.StartIntentServiceRequest
import io.github.noamcohen48.tap.api.v1.StartIntentServiceResponse
import io.github.noamcohen48.tap.api.v1.StopIntentServiceRequest
import io.github.noamcohen48.tap.api.v1.StopIntentServiceResponse
import io.github.noamcohen48.tap.daemon.core.TapDaemon
import io.github.noamcohen48.tap.host.AndroidSystem

class AndroidSystemService(private val daemon: TapDaemon) : AndroidSystemServiceGrpcKt.AndroidSystemServiceCoroutineImplBase() {
    private suspend fun <T> onDevice(
        attachment: String,
        connection: String,
        operation: String,
        action: suspend (AndroidSystem) -> T,
    ): T = reply {
        val device = daemon.attachedDevice(attachment, connection)
        val event = DeviceCall.newBuilder().setOperation(operation).build()
        device.recorded({ setDevice(event) }) {
            try {
                action(device.deviceSession.androidSystem)
            } catch (error: IllegalArgumentException) {
                throw InvalidArgumentException(error.message ?: "Invalid Android system argument")
            }
        }
    }

    private suspend fun <T> onApp(
        app: AppTarget,
        operation: String,
        action: suspend (AndroidSystem, String) -> T,
    ): T = onDevice(app.attachedDeviceId, app.clientConnectionId, operation) { action(it, app.packageName) }

    override suspend fun activityStack(request: ActivityStackRequest): ActivityStackResponse =
        onDevice(request.attachedDeviceId, request.clientConnectionId, "activity_stack") {
            ActivityStackResponse.newBuilder().addAllTasks(it.activityStack()).build()
        }

    override suspend fun fragmentStack(request: FragmentStackRequest): FragmentStackResponse =
        onApp(request.app, "fragment_stack") { system, pkg ->
            FragmentStackResponse.newBuilder().addAllActivities(system.fragmentStack(pkg)).build()
        }

    override suspend fun listServices(request: ListServicesRequest): ListServicesResponse =
        onApp(request.app, "list_services") { system, pkg ->
            ListServicesResponse.newBuilder().addAllServices(system.services(pkg)).build()
        }

    override suspend fun listJobs(request: ListJobsRequest): ListJobsResponse =
        onApp(request.app, "list_jobs") { system, pkg ->
            ListJobsResponse.newBuilder().addAllJobs(system.jobs(pkg)).build()
        }

    override suspend fun listAlarms(request: ListAlarmsRequest): ListAlarmsResponse =
        onApp(request.app, "list_alarms") { system, pkg ->
            ListAlarmsResponse.newBuilder().addAllAlarms(system.alarms(pkg)).build()
        }

    override suspend fun listExitReasons(request: ListExitReasonsRequest): ListExitReasonsResponse =
        onApp(request.app, "list_exit_reasons") { system, pkg ->
            ListExitReasonsResponse.newBuilder().addAllExits(system.exitReasons(pkg)).build()
        }

    override suspend fun listWakeLocks(request: ListWakeLocksRequest): ListWakeLocksResponse =
        onApp(request.app, "list_wake_locks") { system, pkg ->
            ListWakeLocksResponse.newBuilder().addAllWakeLocks(system.listWakeLocks(pkg)).build()
        }

    override suspend fun audioUsage(request: AudioUsageRequest): AudioUsageResponse =
        onApp(request.app, "audio_usage") { system, pkg ->
            val audio = system.audioUsage(pkg)
            AudioUsageResponse.newBuilder().addAllPlayers(audio.players).addAllRecorders(audio.recorders).addAllFocus(audio.focus).build()
        }

    override suspend fun listLocationRequests(request: ListLocationRequestsRequest): ListLocationRequestsResponse =
        onApp(request.app, "list_location_requests") { system, pkg ->
            ListLocationRequestsResponse.newBuilder().addAllRequests(system.listLocationRequests(pkg)).build()
        }

    override suspend fun listSensorListeners(request: ListSensorListenersRequest): ListSensorListenersResponse =
        onApp(request.app, "list_sensor_listeners") { system, pkg ->
            ListSensorListenersResponse.newBuilder().addAllListeners(system.listSensorListeners(pkg)).build()
        }

    override suspend fun listAppOps(request: ListAppOpsRequest): ListAppOpsResponse =
        onApp(request.app, "list_app_ops") { system, pkg ->
            ListAppOpsResponse.newBuilder().addAllOps(system.listAppOps(pkg)).build()
        }

    override suspend fun killBackgroundApp(request: KillBackgroundAppRequest): KillBackgroundAppResponse =
        onApp(request.app, "kill_background_app") { system, pkg -> system.killBackgroundApp(pkg) }

    override suspend fun runJob(request: RunJobRequest): RunJobResponse =
        onApp(request.app, "run_job") { system, pkg ->
            argument(request.hasJobId()) { "job_id is required" }
            system.runJob(pkg, request.jobId, request.namespace.takeIf { request.hasNamespace() }, request.force)
            RunJobResponse.getDefaultInstance()
        }

    override suspend fun setDoze(request: SetDozeRequest): SetDozeResponse =
        onDevice(request.attachedDeviceId, request.clientConnectionId, "set_doze") {
            argument(request.hasEnabled()) { "enabled is required" }
            it.setDoze(request.enabled)
            SetDozeResponse.getDefaultInstance()
        }

    override suspend fun setStandbyBucket(request: SetStandbyBucketRequest): SetStandbyBucketResponse =
        onApp(request.app, "set_standby_bucket") { system, pkg ->
            system.setStandbyBucket(pkg, request.bucket)
            SetStandbyBucketResponse.getDefaultInstance()
        }

    override suspend fun unplugBattery(request: UnplugBatteryRequest): UnplugBatteryResponse =
        onDevice(request.attachedDeviceId, request.clientConnectionId, "unplug_battery") {
            it.unplugBattery()
            UnplugBatteryResponse.getDefaultInstance()
        }

    override suspend fun setBatteryLevel(request: SetBatteryLevelRequest): SetBatteryLevelResponse =
        onDevice(request.attachedDeviceId, request.clientConnectionId, "set_battery_level") {
            argument(request.hasPercent()) { "percent is required" }
            it.setBatteryLevel(request.percent)
            SetBatteryLevelResponse.getDefaultInstance()
        }

    override suspend fun sendTrimMemory(request: SendTrimMemoryRequest): SendTrimMemoryResponse =
        onApp(request.app, "send_trim_memory") { system, pkg ->
            system.sendTrimMemory(pkg, request.processSuffix.takeIf { request.hasProcessSuffix() }, request.level)
            SendTrimMemoryResponse.getDefaultInstance()
        }

    override suspend fun startIntentActivity(request: StartIntentActivityRequest): StartIntentActivityResponse =
        onDevice(request.attachedDeviceId, request.clientConnectionId, "start_intent_activity") {
            it.startActivity(request.intent)
        }

    override suspend fun sendBroadcast(request: SendBroadcastRequest): SendBroadcastResponse =
        onDevice(request.attachedDeviceId, request.clientConnectionId, "send_broadcast") {
            SendBroadcastResponse.newBuilder().setResultCode(it.broadcast(request.intent)).build()
        }

    override suspend fun startIntentService(request: StartIntentServiceRequest): StartIntentServiceResponse =
        onDevice(
            request.attachedDeviceId,
            request.clientConnectionId,
            if (request.foreground) "start_intent_foreground_service" else "start_intent_service",
        ) {
            StartIntentServiceResponse.newBuilder().setComponent(it.startService(request.intent, request.foreground)).build()
        }

    override suspend fun stopIntentService(request: StopIntentServiceRequest): StopIntentServiceResponse =
        onDevice(request.attachedDeviceId, request.clientConnectionId, "stop_intent_service") {
            StopIntentServiceResponse.newBuilder().setStopped(it.stopService(request.intent)).build()
        }
}
