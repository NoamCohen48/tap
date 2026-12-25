package io.github.noamcohen48.tap.sdk

import io.github.noamcohen48.tap.api.v1.ListWakeLocksRequest
import io.github.noamcohen48.tap.api.v1.AudioUsageRequest
import io.github.noamcohen48.tap.api.v1.ListLocationRequestsRequest
import io.github.noamcohen48.tap.api.v1.ListSensorListenersRequest
import io.github.noamcohen48.tap.api.v1.ListAppOpsRequest
import io.github.noamcohen48.tap.api.v1.KillBackgroundAppRequest
import io.github.noamcohen48.tap.api.v1.RunJobRequest
import io.github.noamcohen48.tap.api.v1.SetDozeRequest
import io.github.noamcohen48.tap.api.v1.SetStandbyBucketRequest
import io.github.noamcohen48.tap.api.v1.UnplugBatteryRequest
import io.github.noamcohen48.tap.api.v1.SetBatteryLevelRequest
import io.github.noamcohen48.tap.api.v1.SendTrimMemoryRequest
import io.github.noamcohen48.tap.api.v1.StartIntentActivityRequest
import io.github.noamcohen48.tap.api.v1.SendBroadcastRequest
import io.github.noamcohen48.tap.api.v1.StartIntentServiceRequest
import io.github.noamcohen48.tap.api.v1.StopIntentServiceRequest
import io.github.noamcohen48.tap.api.v1.AppTarget
import io.github.noamcohen48.tap.api.v1.ActivityStackRequest
import io.github.noamcohen48.tap.api.v1.FragmentStackRequest
import io.github.noamcohen48.tap.api.v1.ListServicesRequest
import io.github.noamcohen48.tap.api.v1.ListJobsRequest
import io.github.noamcohen48.tap.api.v1.ListAlarmsRequest
import io.github.noamcohen48.tap.api.v1.ListExitReasonsRequest

/** Android system-server operations for a device. Responses use typed SDK models. */
class AndroidSystem internal constructor(private val device: Device) {
    private fun app(packageName: String): AppTarget = AppTarget.newBuilder()
        .setClientConnectionId(device.ownerConnection.id)
        .setAttachedDeviceId(device.attachedDeviceId)
        .setPackageName(packageName)
        .build()

    /** Read tasks and activity lifecycle states in Android display order. */
    suspend fun activityStack(): List<AndroidTask> =
        device.androidCall("activity_stack") {
            activityStack(ActivityStackRequest.newBuilder()
                .setClientConnectionId(device.ownerConnection.id)
                .setAttachedDeviceId(device.attachedDeviceId).build()).tasksList.map { it.toModel() }
        }

    /**
     * Read the AndroidX fragments and fragment back stacks of a package's activities, top activity
     * first. The app needs no change, but its main thread answers: a busy or frozen app fails the
     * call. A minified build prints shortened class names. Platform `android.app` fragments are not read.
     */
    suspend fun fragmentStack(packageName: String): List<ActivityFragments> =
        device.androidCall("fragment_stack") {
            fragmentStack(FragmentStackRequest.newBuilder().setApp(app(packageName)).build()).activitiesList.map { it.toModel() }
        }

    /** Read live services and their foreground status for a package. */
    suspend fun listServices(packageName: String): List<AndroidService> =
        device.androidCall("list_services") {
            listServices(ListServicesRequest.newBuilder().setApp(app(packageName)).build()).servicesList.map { it.toModel() }
        }

    /** Read registered jobs, constraints and scheduler state for a package. */
    suspend fun listJobs(packageName: String): List<AndroidJob> =
        device.androidCall("list_jobs") {
            listJobs(ListJobsRequest.newBuilder().setApp(app(packageName)).build()).jobsList.map { it.toModel() }
        }

    /** Read scheduled and deferred alarms attributed to a package. */
    suspend fun listAlarms(packageName: String): List<AndroidAlarm> =
        device.androidCall("list_alarms") {
            listAlarms(ListAlarmsRequest.newBuilder().setApp(app(packageName)).build()).alarmsList.map { it.toModel() }
        }

    /** Read Android process exit history for a package on API 30 and above. */
    suspend fun listExitReasons(packageName: String): List<AndroidExitReason> =
        device.androidCall("list_exit_reasons") {
            listExitReasons(ListExitReasonsRequest.newBuilder().setApp(app(packageName)).build()).exitsList.map { it.toModel() }
        }

    /**
     * Read the wake locks a package holds, including those a system process holds for it.
     * Apps that share a uid are not told apart.
     */
    suspend fun listWakeLocks(packageName: String): List<AndroidWakeLock> =
        device.androidCall("list_wake_locks") {
            listWakeLocks(ListWakeLocksRequest.newBuilder().setApp(app(packageName)).build()).wakeLocksList.map { it.toModel() }
        }

    /**
     * Read a package's audio players, recorders and place in the audio focus stack.
     * Apps that share a uid are not told apart.
     */
    suspend fun audioUsage(packageName: String): AndroidAudioUsage =
        device.androidCall("audio_usage") {
            audioUsage(AudioUsageRequest.newBuilder().setApp(app(packageName)).build()).toModel()
        }

    /**
     * Read the location requests a package has registered, or another app has made for it.
     * Apps that share a uid are not told apart.
     */
    suspend fun listLocationRequests(packageName: String): List<AndroidLocationRequest> =
        device.androidCall("list_location_requests") {
            listLocationRequests(ListLocationRequestsRequest.newBuilder().setApp(app(packageName)).build()).requestsList.map { it.toModel() }
        }

    /**
     * Read the sensors a package listens to, except through direct channels.
     * Apps that share a uid are not told apart.
     */
    suspend fun listSensorListeners(packageName: String): List<AndroidSensorListener> =
        device.androidCall("list_sensor_listeners") {
            listSensorListeners(ListSensorListenersRequest.newBuilder().setApp(app(packageName)).build()).listenersList.map { it.toModel() }
        }

    /** Read a package's app operations (`appops`): modes, current use and last use. */
    suspend fun listAppOps(packageName: String): List<AndroidAppOp> =
        device.androidCall("list_app_ops") {
            listAppOps(ListAppOpsRequest.newBuilder().setApp(app(packageName)).build()).opsList.map { it.toModel() }
        }

    /** Ask Android to kill background processes and report which observed identities survived. */
    suspend fun killBackgroundApp(packageName: String): BackgroundKill =
        device.androidCall("kill_background_app") {
            killBackgroundApp(
                KillBackgroundAppRequest.newBuilder()
                    .setApp(app(packageName))
                    .build(),
            ).let { BackgroundKill(it.observedBeforeList.map { p -> p.toModel() }, it.stillRunningList.map { p -> p.toModel() }) }
        }

    /** Ask Android to start a scheduled job and return when the request is accepted. */
    suspend fun runJob(packageName: String, jobId: Int, namespace: String? = null, force: Boolean = false): Unit =
        device.androidCall("run_job") {
            runJob(
                RunJobRequest.newBuilder()
                    .setApp(app(packageName))
                    .setJobId(jobId)
                    .setForce(force)
                    .apply { namespace?.let(::setNamespace) }
                    .build(),
            )
            Unit
        }

    /** Force deep Doze or release the force until detach restores the baseline. */
    suspend fun setDoze(enabled: Boolean): Unit =
        device.androidCall("set_doze") {
            setDoze(
                SetDozeRequest.newBuilder()
                    .setClientConnectionId(device.ownerConnection.id)
                    .setAttachedDeviceId(device.attachedDeviceId)
                    .setEnabled(enabled)
                    .build(),
            )
            Unit
        }

    /** Set the package standby bucket for the current Android user until detach. */
    suspend fun setStandbyBucket(packageName: String, bucket: StandbyBucket): Unit =
        device.androidCall("set_standby_bucket") {
            setStandbyBucket(
                SetStandbyBucketRequest.newBuilder()
                    .setApp(app(packageName))
                    .setBucket(io.github.noamcohen48.tap.api.v1.StandbyBucket.valueOf("STANDBY_BUCKET_${bucket.name}"))
                    .build(),
            )
            Unit
        }

    /** Simulate unplugging all Android battery power sources until detach. */
    suspend fun unplugBattery(): Unit =
        device.androidCall("unplug_battery") {
            unplugBattery(
                UnplugBatteryRequest.newBuilder()
                    .setClientConnectionId(device.ownerConnection.id)
                    .setAttachedDeviceId(device.attachedDeviceId)
                    .build(),
            )
            Unit
        }

    /** Simulate an Android battery percentage from zero to 100 until detach. */
    suspend fun setBatteryLevel(percent: Int): Unit =
        device.androidCall("set_battery_level") {
            setBatteryLevel(
                SetBatteryLevelRequest.newBuilder()
                    .setClientConnectionId(device.ownerConnection.id)
                    .setAttachedDeviceId(device.attachedDeviceId)
                    .setPercent(percent)
                    .build(),
            )
            Unit
        }

    /** Ask Android to deliver a trim-memory level to the package process. */
    suspend fun sendTrimMemory(packageName: String, level: TrimMemoryLevel, processSuffix: String? = null): Unit =
        device.androidCall("send_trim_memory") {
            sendTrimMemory(
                SendTrimMemoryRequest.newBuilder()
                    .setApp(app(packageName))
                    .setLevel(io.github.noamcohen48.tap.api.v1.TrimMemoryLevel.valueOf("TRIM_MEMORY_LEVEL_${level.name}"))
                    .apply { processSuffix?.let(::setProcessSuffix) }
                    .build(),
            )
            Unit
        }

    /** Open an Android activity with a structured intent and return the component Android reports. */
    suspend fun startIntentActivity(intent: AndroidIntent): StartedAndroidActivity =
        device.androidCall("start_intent_activity") {
            startIntentActivity(
                StartIntentActivityRequest.newBuilder()
                    .setClientConnectionId(device.ownerConnection.id)
                    .setAttachedDeviceId(device.attachedDeviceId)
                    .setIntent(intent.toProto())
                    .build(),
            ).let { StartedAndroidActivity(it.activity.takeIf { _ -> it.hasActivity() }?.toModel(), it.waitTimedOut) }
        }

    /** Send an ordered Android broadcast and return its result code. */
    suspend fun sendBroadcast(intent: AndroidIntent): Int =
        device.androidCall("send_broadcast") {
            sendBroadcast(
                SendBroadcastRequest.newBuilder()
                    .setClientConnectionId(device.ownerConnection.id)
                    .setAttachedDeviceId(device.attachedDeviceId)
                    .setIntent(intent.toProto())
                    .build(),
            ).resultCode
        }

    /** Start an explicit Android service, optionally as a foreground service. */
    suspend fun startIntentService(intent: AndroidIntent, foreground: Boolean = false): AndroidComponent =
        device.androidCall("start_intent_service") {
            startIntentService(
                StartIntentServiceRequest.newBuilder()
                    .setClientConnectionId(device.ownerConnection.id)
                    .setAttachedDeviceId(device.attachedDeviceId)
                    .setIntent(intent.toProto())
                    .setForeground(foreground)
                    .build(),
            ).component.toModel()
        }

    /** Stop an explicit Android service and report whether it was running. */
    suspend fun stopIntentService(intent: AndroidIntent): Boolean =
        device.androidCall("stop_intent_service") {
            stopIntentService(
                StopIntentServiceRequest.newBuilder()
                    .setClientConnectionId(device.ownerConnection.id)
                    .setAttachedDeviceId(device.attachedDeviceId)
                    .setIntent(intent.toProto())
                    .build(),
            ).stopped
        }
}
