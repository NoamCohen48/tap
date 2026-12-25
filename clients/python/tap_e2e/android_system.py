"""Typed Android system-server operations for attached devices."""

from __future__ import annotations

from typing import TYPE_CHECKING

from ._gen import android_system_pb2 as pb
from ._gen.app_pb2 import AppTarget, IntentExtra as IntentExtra
from .client import mapped_errors

if TYPE_CHECKING:
    from .device import Device
    from ._async_device import AsyncDevice

AndroidTask = pb.AndroidTask
AndroidActivityFragments = pb.AndroidActivityFragments
AndroidFragmentManager = pb.AndroidFragmentManager
AndroidFragment = pb.AndroidFragment
AndroidFragmentBackStackEntry = pb.AndroidFragmentBackStackEntry
AndroidFragmentOperation = pb.AndroidFragmentOperation
AndroidService = pb.AndroidService
AndroidJob = pb.AndroidJob
AndroidAlarm = pb.AndroidAlarm
AndroidExitReason = pb.AndroidExitReason


AndroidIntent = pb.AndroidIntent
AndroidComponent = pb.AndroidComponent
AndroidIntentFlag = pb.AndroidIntentFlag
StartIntentActivityResponse = pb.StartIntentActivityResponse
SendBroadcastResponse = pb.SendBroadcastResponse
StartIntentServiceResponse = pb.StartIntentServiceResponse
StopIntentServiceResponse = pb.StopIntentServiceResponse
KillBackgroundAppResponse = pb.KillBackgroundAppResponse
StandbyBucket = pb.StandbyBucket
TrimMemoryLevel = pb.TrimMemoryLevel
AudioUsageResponse = pb.AudioUsageResponse
AndroidWakeLock = pb.AndroidWakeLock
AndroidAudioPlayer = pb.AndroidAudioPlayer
AndroidAudioRecorder = pb.AndroidAudioRecorder
AndroidAudioFocus = pb.AndroidAudioFocus
AndroidLocationRequest = pb.AndroidLocationRequest
AndroidSensorListener = pb.AndroidSensorListener
AndroidAppOp = pb.AndroidAppOp


class AndroidSystem:
    """Android system operations for a synchronous attachment."""

    def __init__(self, device: Device):
        self._device = device

    def _identity(self) -> dict[str, str]:
        return dict(client_connection_id=self._device.owner_connection.id, attached_device_id=self._device.attached_device_id)

    def _call(self, rpc: str, request):
        self._device._ensure_usable(rpc)
        with mapped_errors(self._device.serial):
            return getattr(self._device.client._android_stub, rpc)(request, timeout=45)

    def activity_stack(self) -> list[AndroidTask]:
        """Read tasks and activity lifecycle states in Android display order."""
        request = pb.ActivityStackRequest(**self._identity())
        return list(self._call("ActivityStack", request).tasks)

    def fragment_stack(self, package_name: str) -> list[AndroidActivityFragments]:
        """Read the AndroidX fragments and fragment back stacks of a package's activities, top
        activity first.

        ``fragment_manager.fragments`` has the added fragments, the last added first, then those
        only the back stack keeps (``added`` false); ``back_stack`` is top to bottom, and
        ``children`` is a fragment's own manager. ``activity.HasField("fragment_manager")`` is
        false when the activity is not a ``FragmentActivity`` or the app holds no instance of it
        (``loaded`` false). The app needs no change, but its main thread answers: a busy or frozen
        app fails the call. A minified build prints shortened class names. Platform
        ``android.app`` fragments are not read."""
        request = pb.FragmentStackRequest(app=AppTarget(package_name=package_name, **self._identity()))
        return list(self._call("FragmentStack", request).activities)

    def list_services(self, package_name: str) -> list[AndroidService]:
        """Read live services and their foreground status for a package."""
        request = pb.ListServicesRequest(app=AppTarget(package_name=package_name, **self._identity()))
        return list(self._call("ListServices", request).services)

    def list_jobs(self, package_name: str) -> list[AndroidJob]:
        """Read registered jobs, constraints and scheduler state for a package."""
        request = pb.ListJobsRequest(app=AppTarget(package_name=package_name, **self._identity()))
        return list(self._call("ListJobs", request).jobs)

    def list_alarms(self, package_name: str) -> list[AndroidAlarm]:
        """Read scheduled and deferred alarms attributed to a package."""
        request = pb.ListAlarmsRequest(app=AppTarget(package_name=package_name, **self._identity()))
        return list(self._call("ListAlarms", request).alarms)

    def list_exit_reasons(self, package_name: str) -> list[AndroidExitReason]:
        """Read Android process exit history for a package on API 30 and above."""
        request = pb.ListExitReasonsRequest(app=AppTarget(package_name=package_name, **self._identity()))
        return list(self._call("ListExitReasons", request).exits)

    def list_wake_locks(self, package_name: str) -> list[AndroidWakeLock]:
        """Read the wake locks a package holds, including those a system process holds for it.

        Apps that share a uid are not told apart.
        """
        request = pb.ListWakeLocksRequest(app=AppTarget(package_name=package_name, **self._identity()))
        return list(self._call("ListWakeLocks", request).wake_locks)

    def audio_usage(self, package_name: str) -> AudioUsageResponse:
        """Read a package's audio players, recorders and place in the audio focus stack.

        Apps that share a uid are not told apart.
        """
        request = pb.AudioUsageRequest(app=AppTarget(package_name=package_name, **self._identity()))
        return self._call("AudioUsage", request)

    def list_location_requests(self, package_name: str) -> list[AndroidLocationRequest]:
        """Read the location requests a package has registered, or another app has made for it.

        Apps that share a uid are not told apart.
        """
        request = pb.ListLocationRequestsRequest(app=AppTarget(package_name=package_name, **self._identity()))
        return list(self._call("ListLocationRequests", request).requests)

    def list_sensor_listeners(self, package_name: str) -> list[AndroidSensorListener]:
        """Read the sensors a package listens to, except through direct channels.

        Apps that share a uid are not told apart.
        """
        request = pb.ListSensorListenersRequest(app=AppTarget(package_name=package_name, **self._identity()))
        return list(self._call("ListSensorListeners", request).listeners)

    def list_app_ops(self, package_name: str) -> list[AndroidAppOp]:
        """Read a package's app operations (``appops``): modes, current use and last use."""
        request = pb.ListAppOpsRequest(app=AppTarget(package_name=package_name, **self._identity()))
        return list(self._call("ListAppOps", request).ops)

    def kill_background_app(self, package_name: str) -> KillBackgroundAppResponse:
        """Ask Android to kill background processes and report which observed identities survived."""
        request = pb.KillBackgroundAppRequest(app=AppTarget(package_name=package_name, **self._identity()))
        return self._call("KillBackgroundApp", request)

    def run_job(self, package_name: str, job_id: int, namespace: str | None = None, force: bool = False) -> None:
        """Ask Android to start a scheduled job and return when the request is accepted."""
        request = pb.RunJobRequest(app=AppTarget(package_name=package_name, **self._identity()), job_id=job_id, namespace=namespace, force=force)
        self._call("RunJob", request)

    def set_doze(self, enabled: bool) -> None:
        """Force deep Doze or release the force until detach restores the baseline."""
        request = pb.SetDozeRequest(enabled=enabled, **self._identity())
        self._call("SetDoze", request)

    def set_standby_bucket(self, package_name: str, bucket: StandbyBucket) -> None:
        """Set the package standby bucket for the current Android user until detach."""
        request = pb.SetStandbyBucketRequest(app=AppTarget(package_name=package_name, **self._identity()), bucket=bucket)
        self._call("SetStandbyBucket", request)

    def unplug_battery(self) -> None:
        """Simulate unplugging all Android battery power sources until detach."""
        request = pb.UnplugBatteryRequest(**self._identity())
        self._call("UnplugBattery", request)

    def set_battery_level(self, percent: int) -> None:
        """Simulate an Android battery percentage from zero to 100 until detach."""
        request = pb.SetBatteryLevelRequest(percent=percent, **self._identity())
        self._call("SetBatteryLevel", request)

    def send_trim_memory(self, package_name: str, level: TrimMemoryLevel, process_suffix: str | None = None) -> None:
        """Ask Android to deliver a trim-memory level to the package process."""
        request = pb.SendTrimMemoryRequest(app=AppTarget(package_name=package_name, **self._identity()), level=level, process_suffix=process_suffix)
        self._call("SendTrimMemory", request)


    def start_intent_activity(self, intent: AndroidIntent) -> StartIntentActivityResponse:
        """Open an Android activity with a structured intent and return the component Android reports."""
        request = pb.StartIntentActivityRequest(intent=intent, **self._identity())
        return self._call("StartIntentActivity", request)

    def send_broadcast(self, intent: AndroidIntent) -> SendBroadcastResponse:
        """Send an ordered Android broadcast and return its result code."""
        request = pb.SendBroadcastRequest(intent=intent, **self._identity())
        return self._call("SendBroadcast", request)

    def start_intent_service(self, intent: AndroidIntent, *, foreground: bool = False) -> StartIntentServiceResponse:
        """Start an explicit Android service, optionally as a foreground service."""
        request = pb.StartIntentServiceRequest(intent=intent, foreground=foreground, **self._identity())
        return self._call("StartIntentService", request)

    def stop_intent_service(self, intent: AndroidIntent) -> StopIntentServiceResponse:
        """Stop an explicit Android service and report whether it was running."""
        request = pb.StopIntentServiceRequest(intent=intent, **self._identity())
        return self._call("StopIntentService", request)


class AsyncAndroidSystem:
    """Native asyncio Android system operations for an asynchronous attachment."""

    def __init__(self, device: AsyncDevice):
        self._device = device

    async def _call(self, rpc: str, request):
        return await self._device._call(rpc, getattr(self._device.client._android_stub, rpc), request, 45)

    async def activity_stack(self) -> list[AndroidTask]:
        """Read tasks and activity lifecycle states in Android display order."""
        request = pb.ActivityStackRequest(**self._device._identity())
        response = await self._call("ActivityStack", request)
        return list(response.tasks)

    async def fragment_stack(self, package_name: str) -> list[AndroidActivityFragments]:
        """Read the AndroidX fragments and fragment back stacks of a package's activities, top
        activity first.

        ``fragment_manager.fragments`` has the added fragments, the last added first, then those
        only the back stack keeps (``added`` false); ``back_stack`` is top to bottom, and
        ``children`` is a fragment's own manager. ``activity.HasField("fragment_manager")`` is
        false when the activity is not a ``FragmentActivity`` or the app holds no instance of it
        (``loaded`` false). The app needs no change, but its main thread answers: a busy or frozen
        app fails the call. A minified build prints shortened class names. Platform
        ``android.app`` fragments are not read."""
        request = pb.FragmentStackRequest(app=AppTarget(package_name=package_name, **self._device._identity()))
        response = await self._call("FragmentStack", request)
        return list(response.activities)

    async def list_services(self, package_name: str) -> list[AndroidService]:
        """Read live services and their foreground status for a package."""
        request = pb.ListServicesRequest(app=AppTarget(package_name=package_name, **self._device._identity()))
        response = await self._call("ListServices", request)
        return list(response.services)

    async def list_jobs(self, package_name: str) -> list[AndroidJob]:
        """Read registered jobs, constraints and scheduler state for a package."""
        request = pb.ListJobsRequest(app=AppTarget(package_name=package_name, **self._device._identity()))
        response = await self._call("ListJobs", request)
        return list(response.jobs)

    async def list_alarms(self, package_name: str) -> list[AndroidAlarm]:
        """Read scheduled and deferred alarms attributed to a package."""
        request = pb.ListAlarmsRequest(app=AppTarget(package_name=package_name, **self._device._identity()))
        response = await self._call("ListAlarms", request)
        return list(response.alarms)

    async def list_exit_reasons(self, package_name: str) -> list[AndroidExitReason]:
        """Read Android process exit history for a package on API 30 and above."""
        request = pb.ListExitReasonsRequest(app=AppTarget(package_name=package_name, **self._device._identity()))
        response = await self._call("ListExitReasons", request)
        return list(response.exits)

    async def list_wake_locks(self, package_name: str) -> list[AndroidWakeLock]:
        """Read the wake locks a package holds, including those a system process holds for it.

        Apps that share a uid are not told apart.
        """
        request = pb.ListWakeLocksRequest(app=AppTarget(package_name=package_name, **self._device._identity()))
        response = await self._call("ListWakeLocks", request)
        return list(response.wake_locks)

    async def audio_usage(self, package_name: str) -> AudioUsageResponse:
        """Read a package's audio players, recorders and place in the audio focus stack.

        Apps that share a uid are not told apart.
        """
        request = pb.AudioUsageRequest(app=AppTarget(package_name=package_name, **self._device._identity()))
        return await self._call("AudioUsage", request)

    async def list_location_requests(self, package_name: str) -> list[AndroidLocationRequest]:
        """Read the location requests a package has registered, or another app has made for it.

        Apps that share a uid are not told apart.
        """
        request = pb.ListLocationRequestsRequest(app=AppTarget(package_name=package_name, **self._device._identity()))
        response = await self._call("ListLocationRequests", request)
        return list(response.requests)

    async def list_sensor_listeners(self, package_name: str) -> list[AndroidSensorListener]:
        """Read the sensors a package listens to, except through direct channels.

        Apps that share a uid are not told apart.
        """
        request = pb.ListSensorListenersRequest(app=AppTarget(package_name=package_name, **self._device._identity()))
        response = await self._call("ListSensorListeners", request)
        return list(response.listeners)

    async def list_app_ops(self, package_name: str) -> list[AndroidAppOp]:
        """Read a package's app operations (``appops``): modes, current use and last use."""
        request = pb.ListAppOpsRequest(app=AppTarget(package_name=package_name, **self._device._identity()))
        response = await self._call("ListAppOps", request)
        return list(response.ops)

    async def kill_background_app(self, package_name: str) -> KillBackgroundAppResponse:
        """Ask Android to kill background processes and report which observed identities survived."""
        request = pb.KillBackgroundAppRequest(app=AppTarget(package_name=package_name, **self._device._identity()))
        return await self._call("KillBackgroundApp", request)

    async def run_job(self, package_name: str, job_id: int, namespace: str | None = None, force: bool = False) -> None:
        """Ask Android to start a scheduled job and return when the request is accepted."""
        request = pb.RunJobRequest(app=AppTarget(package_name=package_name, **self._device._identity()), job_id=job_id, namespace=namespace, force=force)
        await self._call("RunJob", request)

    async def set_doze(self, enabled: bool) -> None:
        """Force deep Doze or release the force until detach restores the baseline."""
        request = pb.SetDozeRequest(enabled=enabled, **self._device._identity())
        await self._call("SetDoze", request)

    async def set_standby_bucket(self, package_name: str, bucket: StandbyBucket) -> None:
        """Set the package standby bucket for the current Android user until detach."""
        request = pb.SetStandbyBucketRequest(app=AppTarget(package_name=package_name, **self._device._identity()), bucket=bucket)
        await self._call("SetStandbyBucket", request)

    async def unplug_battery(self) -> None:
        """Simulate unplugging all Android battery power sources until detach."""
        request = pb.UnplugBatteryRequest(**self._device._identity())
        await self._call("UnplugBattery", request)

    async def set_battery_level(self, percent: int) -> None:
        """Simulate an Android battery percentage from zero to 100 until detach."""
        request = pb.SetBatteryLevelRequest(percent=percent, **self._device._identity())
        await self._call("SetBatteryLevel", request)

    async def send_trim_memory(self, package_name: str, level: TrimMemoryLevel, process_suffix: str | None = None) -> None:
        """Ask Android to deliver a trim-memory level to the package process."""
        request = pb.SendTrimMemoryRequest(app=AppTarget(package_name=package_name, **self._device._identity()), level=level, process_suffix=process_suffix)
        await self._call("SendTrimMemory", request)

    async def start_intent_activity(self, intent: AndroidIntent) -> StartIntentActivityResponse:
        """Open an Android activity with a structured intent and return the component Android reports."""
        request = pb.StartIntentActivityRequest(intent=intent, **self._device._identity())
        return await self._call("StartIntentActivity", request)

    async def send_broadcast(self, intent: AndroidIntent) -> SendBroadcastResponse:
        """Send an ordered Android broadcast and return its result code."""
        request = pb.SendBroadcastRequest(intent=intent, **self._device._identity())
        return await self._call("SendBroadcast", request)

    async def start_intent_service(self, intent: AndroidIntent, *, foreground: bool = False) -> StartIntentServiceResponse:
        """Start an explicit Android service, optionally as a foreground service."""
        request = pb.StartIntentServiceRequest(intent=intent, foreground=foreground, **self._device._identity())
        return await self._call("StartIntentService", request)

    async def stop_intent_service(self, intent: AndroidIntent) -> StopIntentServiceResponse:
        """Stop an explicit Android service and report whether it was running."""
        request = pb.StopIntentServiceRequest(intent=intent, **self._device._identity())
        return await self._call("StopIntentService", request)
