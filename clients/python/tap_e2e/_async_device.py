"""Async device commands and live event subscriptions."""

from __future__ import annotations

import asyncio
import dataclasses
import logging
import os
from collections import deque
from collections.abc import AsyncIterator, Callable, Mapping, Sequence
from contextlib import asynccontextmanager
from typing import TYPE_CHECKING, Any, Generic, TypeVar, overload

import grpc

from . import _audio, _downloads, _gen as pb, _microphone, _proto, _recording, _shell
from ._audio import AsyncAudioListener, AudioSource, Encoding, HeardAudio
from ._async_cleanup import _await_rpc, _finish
from ._recording import ActiveRecording
from ._timeouts import RPC_DEADLINE_SLACK, Timeouts, _or
from .capabilities import Capability, DeviceCapabilities, _from_proto as _capabilities_from_proto
from .client import _map_rpc_error
from .element import _tap_command
from .errors import CommandError, DeviceOperationInProgressError, TapError, WaitTimeoutError
from .evidence import CAPTURE_TIMEOUT, GET_TIMEOUT, EvidenceInfo, EvidencePolicy, ScreenEvidence, _policy_for_command
from .events import READY_TIMEOUT, DeviceEvent, _decode, _kind, _package, _TYPES
from .keys import Key
from ._microphone import AsyncMicrophone
from .models import AppProcess, DeviceInfo, ImageFormat, Long, MicrophonePreset, MicrophoneStatus, Recording, RecordingInfo, Screenshot, ShellResult
from .performance import LaunchTiming
from .selectors import Selector

if TYPE_CHECKING:
    from ._async_client import AsyncTapConnection

_log = logging.getLogger(__name__)
_E = TypeVar("_E", bound=DeviceEvent)
_DETACH_TIMEOUT = 120.0
# Calls that change nothing on the device: it does not matter whether a lost one ran.
_READS = frozenset({
    "device_info", "exists", "snapshot", "screenshot", "wait_app_visible", "wait_visible", "wait_state",
    "ActivityStack", "FragmentStack", "ListServices", "ListJobs", "ListAlarms", "ListExitReasons", "ListWakeLocks",
    "AudioUsage", "ListLocationRequests", "ListSensorListeners", "ListAppOps",
    "ListContacts", "ListCalendarEvents", "ListCalls", "ListTextMessages",
})


class AsyncDevice:
    """One device lease. Start only one command at a time; event streams are independent."""

    def __init__(self, connection: AsyncTapConnection, response: pb.AttachResponse, timeouts: Timeouts,
                 evidence_policy: EvidencePolicy | None = None):
        self.owner_connection = connection
        self.client = connection.client
        self.serial = response.serial
        self.generation = response.generation
        self.attached_device_id = response.attached_device_id
        self.driver_reused: bool | None = response.driver_reused if response.HasField("driver_reused") else None
        self.learned_packages: tuple[str, ...] = tuple(response.learned_packages)
        self.quarantine_reason: str | None = response.quarantine_reason if response.HasField("quarantine_reason") else None
        from .android_system import AsyncAndroidSystem

        self.android = AsyncAndroidSystem(self)
        from .device_data import AsyncDeviceData

        self.data = AsyncDeviceData(self)
        self.timeouts = timeouts
        self.evidence_policy = evidence_policy
        self.screen = AsyncScreen(self)
        self.events = AsyncDeviceEvents(self)
        self._active: tuple[str, grpc.aio.UnaryUnaryCall] | None = None
        self._uncertain = False
        self._stopped = False
        self._stop_cause: TapError | None = None
        self._detach_task: asyncio.Task[str | None] | None = None
        self._streams: set[AsyncEventStream] = set()
        self._microphones: set[AsyncMicrophone] = set()

    def _identity(self) -> dict[str, str]:
        return {"client_connection_id": self.owner_connection.id, "attached_device_id": self.attached_device_id}

    def _ensure_attached(self) -> None:
        self.owner_connection._ensure_usable()
        if self._stopped:
            raise TapError(f"device {self.serial} is detached")

    async def _call(self, operation: str, method, request, timeout: float):
        self._ensure_attached()
        if self._uncertain:
            raise TapError(f"device {self.serial} has an unconfirmed command; detach and attach again")
        if self._active is not None:
            raise DeviceOperationInProgressError(self.serial, self._active[0], operation)
        call = method(request, timeout=timeout, metadata=self.client._metadata())
        self._active = (operation, call)
        try:
            return await _await_rpc(call, self._command_stopped)
        except asyncio.CancelledError:
            if not self._stopped:
                self._lost(operation)
            raise
        except grpc.aio.AioRpcError as error:
            # A proxy, channel failure, or elapsed client deadline can hide a terminal reply.
            if error.code() in {
                grpc.StatusCode.CANCELLED, grpc.StatusCode.DEADLINE_EXCEEDED,
                grpc.StatusCode.INTERNAL, grpc.StatusCode.UNKNOWN, grpc.StatusCode.UNAVAILABLE,
            } and not any(key == "tap-failure-bin" for key, _ in (error.trailing_metadata() or ())):
                self._lost(operation)
            raise _map_rpc_error(error, self.serial) from error
        finally:
            self._active = None

    def _lost(self, operation: str) -> None:
        """Nobody knows whether ``operation`` ran: what comes after an input would build on a guess."""
        if operation not in _READS:
            self._uncertain = True

    async def _execute(
        self, timeout: float | None, selector: Selector | None = None, *,
        wait_description: str | None = None, fast: bool = False, **op,
    ) -> pb.CommandResult:
        (name,) = op
        command = pb.Command(timeout_ms=int(_or(timeout, self.timeouts.action) * 1000), fast=fast, **op)
        response = await self._call(
            name, self.client._device_stub.Execute, pb.ExecuteRequest(command=command, evidence=_policy_for_command(), **self._identity()),
            command.timeout_ms / 1000 + RPC_DEADLINE_SLACK,
        )
        result = response.result
        if result.HasField("error"):
            selectors = _proto.command_selectors(op)
            if wait_description is not None and result.error.code == pb.ERR_WAIT_TIMEOUT:
                condition = op["wait_state"].condition if name == "wait_state" else None
                raise WaitTimeoutError._from_result(
                    result, wait_description, self.serial, condition=condition, selectors=selectors,
                )
            if result.error.code in (pb.ERR_INDETERMINATE, pb.ERR_TRANSPORT_LOST):
                self._uncertain = True
            raise CommandError._from_result(result, name, self.serial, selector.render() if selector else None, selectors)
        return result

    def app(self, package_name: str) -> AsyncApp:
        return AsyncApp(self, package_name)

    async def info(self) -> DeviceInfo:
        result = await self._execute(None, device_info=pb.DeviceInfoQuery())
        return _proto.device_info(result.device_info)

    async def capabilities(self) -> DeviceCapabilities:
        """Operation eligibility on this device, as ``Device.capabilities``."""
        return _capabilities_from_proto(await self._side_call(
            self.client._device_stub.GetDeviceCapabilities, pb.GetDeviceCapabilitiesRequest(**self._identity()),
        ))

    async def supports(self, capability: Capability) -> bool:
        """Whether ``capability`` is worth trying here, as ``Device.supports``."""
        return (await self.capabilities())[capability].usable

    async def _side_call(self, method: Any, request: Any, timeout: float | None = 30) -> Any:
        """A call outside the one-command slot: it does not touch the driver, so it runs alongside
        a command, and losing it leaves nothing uncertain."""
        self._ensure_attached()
        try:
            return await method(request, timeout=timeout, metadata=self.client._metadata())
        except grpc.aio.AioRpcError as error:
            raise _map_rpc_error(error, self.serial) from error

    async def press_back(self, *, fast: bool = False) -> None:
        await self._execute(None, fast=fast, press_key=pb.PressKey(key_code=Key.BACK))

    async def shell(self, command: str | Sequence[str], timeout: float = _shell.DEFAULT_TIMEOUT) -> ShellResult:
        """Run ``command`` with ``adb shell``, as ``Device.shell``. It takes the device's one command
        slot, and cancelling it kills the command."""
        request = _shell.request(self._identity(), command, timeout)
        return _shell.result(await self._call("shell", self.client._device_stub.Shell, request, timeout + RPC_DEADLINE_SLACK))

    async def screenshot(
        self, timeout: float | None = None, *, element: Selector | None = None, include_snapshot: bool = False,
        format: ImageFormat = ImageFormat.PNG,  # noqa: A002
    ) -> Screenshot:
        """Capture a PNG or JPEG, optionally cropped or paired with its snapshot, as in Device.screenshot."""
        seconds = _or(timeout, self.timeouts.lifecycle)
        request = pb.ScreenshotRequest(
            timeout_ms=int(seconds * 1000), element=element.to_proto() if element is not None else None,
            include_snapshot=include_snapshot, format=_proto.image_format(format), **self._identity(),
        )
        response = await self._call("screenshot", self.client._device_stub.Screenshot, request, seconds + RPC_DEADLINE_SLACK)
        return await asyncio.to_thread(_proto.screenshot, response, self.serial, request)

    async def evidence(self, source: str | EvidenceInfo | BaseException, timeout: float = GET_TIMEOUT) -> ScreenEvidence:
        """The screen as it was when a command failed, as in ``Device.evidence``. It is read from
        the server, not the device: it may run beside a command, and after the lease ended."""
        return await self.client.evidence(source, timeout)

    async def capture_evidence(self, image: bool | None = None) -> str:
        """Ask the server to capture the screen now and return the evidence id, as in
        ``Device.capture_evidence``."""
        self._ensure_attached()
        response = await self.client._unary(
            self.client._evidence_stub.CaptureEvidence,
            pb.CaptureEvidenceRequest(image=image, **self._identity()), timeout=CAPTURE_TIMEOUT,
        )
        return response.evidence_id

    async def set_evidence_policy(self, policy: EvidencePolicy) -> EvidencePolicy:
        """Change what the server captures from here on, as in ``Device.set_evidence_policy``."""
        self._ensure_attached()
        response = await self.client._unary(
            self.client._evidence_stub.SetEvidencePolicy,
            pb.SetEvidencePolicyRequest(policy=_proto.evidence_policy_message(policy), **self._identity()),
            timeout=CAPTURE_TIMEOUT,
        )
        self.evidence_policy = _proto.evidence_policy(response.policy)
        return self.evidence_policy

    def microphone(self, preset: MicrophonePreset | str = MicrophonePreset.MIC) -> AsyncMicrophone:
        """Replace the microphone apps hear, as ``Device.microphone``; experimental, Android 13+
        (10+ with ``adb root``)::

            async with device.microphone("voice-recognition") as mic:  # apps hear it from here on
                mic.play("turn-on-the-lights.wav")  # in the background
                await app.element(res("listening")).tap()
                async for pcm in synthesizer.stream("and the radio"):
                    await mic.write(pcm)
            print(mic.frames)

        It runs alongside other commands on this device (it is not the one-command slot);
        ``detach()`` stops it at once.
        """
        header = _microphone.header(self, preset)
        self._ensure_attached()
        microphone = AsyncMicrophone(
            self.serial,
            lambda requests: self.client._device_stub.InjectMicrophone(requests, metadata=self.client._metadata()),
            header, lambda: self._microphones.discard(microphone),
        )
        self._microphones.add(microphone)
        return microphone

    async def inject_microphone(self, audio: Any, preset: MicrophonePreset | str = MicrophonePreset.MIC) -> int:
        """Play ``audio`` into the microphone, wait until all of it played and return its frames,
        as ``Device.inject_microphone``: a WAV path, PCM bytes, or a sync or async iterable of PCM
        chunks. Files and sync iterables are read on a worker thread. Cancelling it stops the
        audio at once."""
        await asyncio.to_thread(_microphone.check, audio)
        async with self.microphone(preset) as microphone:
            microphone.play(audio)
        return microphone.frames or 0

    async def start_microphone(self, audio: Any, preset: MicrophonePreset | str = MicrophonePreset.MIC) -> MicrophoneStatus:
        """Hand all of ``audio`` to the server, which plays it into the microphone on its own, as
        ``Device.start_microphone``. Returns once apps hear it."""
        first = _microphone.header(self, preset)
        await asyncio.to_thread(_microphone.check, audio)

        async def parts() -> AsyncIterator[pb.PlayMicrophoneRequest]:
            yield pb.PlayMicrophoneRequest(header=first)
            async for piece in _microphone.async_pieces(audio):
                yield pb.PlayMicrophoneRequest(pcm=piece)

        return _microphone.status((await self._side_call(self.client._device_stub.PlayMicrophone, parts(), None)).status)

    async def stop_microphone(self) -> MicrophoneStatus:
        """Stop ``start_microphone``'s playback at once and return how far it got."""
        response = await self._side_call(self.client._device_stub.StopMicrophone, pb.StopMicrophoneRequest(**self._identity()))
        return _microphone.status(response.status)

    async def microphone_status(self) -> MicrophoneStatus:
        """How ``start_microphone``'s running, or else last, playback is doing."""
        response = await self._side_call(
            self.client._device_stub.GetMicrophoneStatus, pb.GetMicrophoneStatusRequest(**self._identity()),
        )
        return _microphone.status(response.status)

    async def hear(
        self, source: AudioSource = "auto", seconds: float = 5, *, sample_rate: int = 48_000, channels: int = 2,
    ) -> HeardAudio:
        """Listen for ``seconds`` and return what was heard as PCM, as ``Device.hear``."""
        async with self.listen_audio(source, seconds=seconds, sample_rate=sample_rate, channels=channels) as listener:
            return await listener.hear()

    @asynccontextmanager
    async def listen_audio(
        self, source: AudioSource = "auto", *, seconds: float | None = None, encoding: Encoding = "pcm",
        sample_rate: int = 48_000, channels: int = 2,
    ) -> AsyncIterator[AsyncAudioListener]:
        """Listen to the device's audio live, as ``Device.listen_audio``; it runs alongside
        commands, recordings and the microphone::

            async with device.listen_audio() as listener:
                await app.element(res("play")).tap()
                heard = await listener.hear(3)
            assert not heard.is_silent()

        Entering returns once the capture runs (``listener.header``); leaving stops listening.
        """
        request = _audio.request(self._identity(), source, seconds, encoding, sample_rate, channels)
        self._ensure_attached()
        call = self.client._device_stub.ListenAudio(request, metadata=self.client._metadata())
        listener = None
        try:
            try:
                first = await call.read()
            except grpc.aio.AioRpcError as error:
                raise _map_rpc_error(error, self.serial) from error
            if first is grpc.aio.EOF:
                raise TapError(f"audio from {self.serial} ended before it started")
            listener = AsyncAudioListener(
                call, self.serial, _audio._first_header(first), lambda error: _map_rpc_error(error, self.serial),
            )
            yield listener
        finally:
            call.cancel()
            if listener is not None:
                listener.close()

    @asynccontextmanager
    async def record(
        self, path: str | os.PathLike[str], *, video: bool = True, audio: AudioSource | None = None,
        seconds: float | None = None, max_size: int | None = None,
    ) -> AsyncIterator[ActiveRecording]:
        """Record the block to ``path``, as ``Device.record``::

            async with device.record("artifacts/checkout", audio="auto") as recording:
                await app.element(res("pay")).tap()
            print(recording.path)
        """
        active = ActiveRecording(None)
        with _downloads.Destination(path, _recording.FORMATS) as destination:
            active.audio = await self.start_recording(video=video, audio=audio, seconds=seconds, max_size=max_size, name=active.name)
            try:
                yield active
            except BaseException:
                try:
                    active.info = await self._save_recording(destination, active.name, fit_name=True)
                except Exception as error:
                    _log.warning("the recording %s of %s was not saved: %s", path, self.serial, error)
                raise
            active.info = await self._save_recording(destination, active.name, fit_name=True)

    async def start_recording(
        self, *, video: bool = True, audio: AudioSource | None = None, seconds: float | None = None,
        max_size: int | None = None, name: str = "",
    ) -> str | None:
        """Begin recording until ``stop_recording``, as ``Device.start_recording``; returns the
        audio source, the one ``auto`` chose. Recording runs alongside commands."""
        request = _recording.start_request(self._identity(), video, audio, seconds, max_size, name)
        return _recording.chosen_source(await self._side_call(self.client._device_stub.StartRecording, request))

    @overload
    async def stop_recording(self, *, name: str = "") -> Recording: ...

    @overload
    async def stop_recording(self, to: str | os.PathLike[str], *, name: str = "") -> RecordingInfo: ...

    async def stop_recording(self, to: str | os.PathLike[str] | None = None, *, name: str = "") -> Recording | RecordingInfo:
        """Stop and verify a recording, as ``Device.stop_recording``: with ``to``, saved to that
        file; without, its bytes in memory."""
        if to is not None:
            with _downloads.Destination(to) as destination:
                return await self._save_recording(destination, name)
        chunks: list[bytes] = []
        info = await self._download_recording(chunks.append, name)
        return Recording(b"".join(chunks), info.format, info)

    async def _save_recording(self, destination: _downloads.Destination, name: str, fit_name: bool = False) -> RecordingInfo:
        self._ensure_attached()
        return _recording.finish(destination, await self._download_recording(destination.stream.write, name), fit_name)

    async def _download_recording(self, write: Callable[[bytes], object], name: str) -> RecordingInfo:
        self._ensure_attached()
        download = _recording.Download(self.serial, write)
        call = self.client._device_stub.StopRecording(
            pb.StopRecordingRequest(name=name, **self._identity()), metadata=self.client._metadata(),
        )
        try:
            async for part in call:
                download.add(part)
        except grpc.aio.AioRpcError as error:
            raise _map_rpc_error(error, self.serial) from error
        finally:
            call.cancel()
        return download.info()

    def _stop(self, cause: TapError | None = None) -> None:
        self._stopped = True
        if cause is not None:
            self._stop_cause = cause
        if self._active is not None:
            self._active[1].cancel()
        for stream in tuple(self._streams):
            stream._stop(cause)
        for microphone in tuple(self._microphones):
            microphone._halt()

    def _command_stopped(self) -> TapError:
        if self._stop_cause is not None:
            return TapError(f"Command stopped on {self.serial}: {self._stop_cause}")
        return TapError(f"Command stopped on {self.serial} during teardown")

    async def _detach(self) -> str | None:
        try:
            response = await self.client._unary(
                self.client._device_stub.Detach, pb.DetachRequest(**self._identity()), timeout=_DETACH_TIMEOUT,
            )
            return None if response.clean else response.detail or "daemon reported an unclean detach"
        finally:
            self.owner_connection._devices.discard(self)

    async def detach(self) -> str | None:
        """Release this lease, returning any quarantine detail."""
        self.client._check_loop()
        connection = self.owner_connection
        if self._detach_task is None:
            if connection._close_task is not None or connection.broken is not None:
                await _finish(connection._start_close())
                return None
            self._stop()
            self._detach_task = asyncio.create_task(self._detach())
        try:
            return await _finish(self._detach_task)
        except BaseException as error:
            if self._detach_task.done() and not self._detach_task.cancelled() and self._detach_task.exception() is not None:
                # Detach can lose its reply after the daemon removed the ID. Preserve that
                # error even if connection cleanup confirms it closed the remaining leases.
                await _finish(connection._start_close(), error)
            raise


class AsyncScreen:
    """Unscoped selectors for every window on the device."""

    def __init__(self, device: AsyncDevice):
        self.device = device

    def element(self, selector: Selector) -> AsyncElement:
        return AsyncElement(self.device, selector)

    def wait(self, selector: Selector, timeout: float | None = None, *, fast: bool = False) -> AsyncElementWait:
        return AsyncElementWait(self.device, selector, _or(timeout, self.device.timeouts.wait), fast=fast)


class AsyncApp:
    """An app and its package-scoped selectors."""

    def __init__(self, device: AsyncDevice, package_name: str):
        self.device = device
        self.package_name = package_name

    def element(self, selector: Selector) -> AsyncElement:
        return self.device.screen.element(selector._in_package(self.package_name))

    def wait(self, selector: Selector, timeout: float | None = None, *, fast: bool = False) -> AsyncElementWait:
        return self.device.screen.wait(selector._in_package(self.package_name), timeout, fast=fast)

    async def cold_launch(
        self, activity: str | None = None, timeout: float | None = None, *,
        extras: Mapping[str, str | bool | int | float | Long] | None = None,
    ) -> AppProcess:
        seconds = _or(timeout, self.device.timeouts.lifecycle)
        request = pb.ColdLaunchRequest(
            app=pb.AppTarget(package_name=self.package_name, **self.device._identity()),
            timeout_ms=int(seconds * 1000), extras=_proto.intent_extras(extras or {}),
        )
        if activity:
            request.activity = activity
        response = await self.device._call(
            "cold_launch", self.device.client._app_stub.ColdLaunch, request, seconds + RPC_DEADLINE_SLACK,
        )
        timing = LaunchTiming._from_proto(response.timing) if response.HasField("timing") else None
        return dataclasses.replace(_proto.app_process(response.process), launch_timing=timing)

    async def await_visible(self, timeout: float | None = None) -> None:
        await self.device._execute(
            _or(timeout, self.device.timeouts.wait), wait_description=f"package {self.package_name} to be in the foreground",
            wait_app_visible=pb.WaitAppVisible(package_name=self.package_name),
        )


class AsyncElement:
    """A lazy selector bound to an attached device."""

    def __init__(self, device: AsyncDevice, selector: Selector):
        self.device = device
        self.selector = selector

    async def tap(self, timeout: float | None = None, *, count: int = 1, interval: float = 0.1, fast: bool = False) -> None:
        await self.device._execute(timeout, self.selector, fast=fast, **_tap_command(self.selector._proto, count, interval))

    async def exists(self, timeout: float | None = None, *, fast: bool = False) -> bool:
        result = await self.device._execute(timeout, self.selector, fast=fast, exists=pb.Exists(selector=self.selector._proto))
        return result.bool

    async def text(self, timeout: float | None = None, *, fast: bool = False) -> str | None:
        result = await self.device._execute(timeout, self.selector, fast=fast, snapshot=pb.Snapshot(selector=self.selector._proto))
        return _proto.element_snapshot(result.snapshot).text


class AsyncElementWait:
    """A driver-side wait for a selector."""

    def __init__(self, device: AsyncDevice, selector: Selector, timeout: float, *, fast: bool = False):
        self.device = device
        self.selector = selector
        self.timeout = timeout
        self.fast = fast

    async def visible(self) -> AsyncElement:
        await self.device._execute(
            self.timeout, self.selector, fast=self.fast, wait_description=f"{self.selector.render()} to be visible",
            wait_visible=pb.WaitVisible(selector=self.selector._proto),
        )
        return AsyncElement(self.device, self.selector)

    async def text_equals(self, expected: str) -> AsyncElement:
        condition = pb.Node(match=pb.Match(property=pb.PROPERTY_TEXT, value=expected, mode=pb.MATCH_EXACT))
        await self.device._execute(
            self.timeout, self.selector, fast=self.fast, wait_description=f"{self.selector.render()} to satisfy {_proto.describe_node(condition)}",
            wait_state=pb.WaitState(selector=self.selector._proto, condition=condition),
        )
        return AsyncElement(self.device, self.selector)


class AsyncDeviceEvents:
    """Live subscriptions that can run alongside a device command."""

    def __init__(self, device: AsyncDevice):
        self._device = device

    @asynccontextmanager
    async def stream(
        self, kind: type[_E], *, package: str | None = None, ready_timeout: float = READY_TIMEOUT,
        timeout: float | None = None,
    ) -> AsyncIterator[AsyncEventStream[_E]]:
        device = self._device
        device._ensure_attached()
        kind = _kind(kind)
        package = _package(package)
        request = pb.WatchDeviceEventsRequest(types=[_TYPES[kind]], **device._identity())
        if package is not None:
            request.package_name = package
        call = device.client._device_stub.WatchDeviceEvents(request, timeout=timeout, metadata=device.client._metadata())
        stream = AsyncEventStream(device, call, kind)
        device._streams.add(stream)
        try:
            await stream._ready(ready_timeout)
            yield stream
        finally:
            stream._stop()


class AsyncEventStream(Generic[_E]):
    """One consumer can iterate this subscription. Closing it wakes a pending read."""

    def __init__(self, device: AsyncDevice, call: grpc.aio.UnaryStreamCall, kind: type[_E]):
        self._device = device
        self._call = call
        self._kind = kind
        self._batch: deque[pb.DeviceEvent] = deque()
        self._closed = False
        self._reading = False
        self._failure: TapError | None = None

    def _stop(self, failure: TapError | None = None) -> None:
        if not self._closed:
            self._closed = True
            self._failure = failure
            self._batch.clear()
            self._device._streams.discard(self)
            self._call.cancel()

    async def _read(self):
        try:
            return await self._call.read()
        except asyncio.CancelledError:
            if not self._closed:
                raise
            if self._failure is not None:
                raise self._failure
            return grpc.aio.EOF
        except grpc.aio.AioRpcError as error:
            raise _map_rpc_error(error, self._device.serial) from error

    async def _ready(self, timeout: float) -> None:
        task = asyncio.create_task(self._read())
        try:
            done, _ = await asyncio.wait((task,), timeout=timeout)
            if not done:
                raise TapError(f"device {self._device.serial}: event subscription did not become ready within {timeout:g}s")
            response = task.result()
            if response is grpc.aio.EOF or response.WhichOneof("kind") != "ready" or not response.ready:
                raise TapError(f"device {self._device.serial}: event stream ended before readiness")
        except BaseException as error:
            self._stop()
            await _finish(task, error)
            raise

    def __aiter__(self) -> AsyncEventStream[_E]:
        return self

    async def __anext__(self) -> _E:
        self._device.client._check_loop()
        if self._reading:
            raise TapError("an event stream has one consumer")
        self._reading = True
        try:
            while not self._closed:
                while self._batch:
                    event = _decode(self._batch.popleft())
                    if isinstance(event, self._kind):
                        return event
                # Shield the read to distinguish task cancellation from cancellation of
                # the gRPC call by a normal stream close or device detach.
                task = asyncio.create_task(self._read())
                try:
                    response = await asyncio.shield(task)
                except BaseException as error:
                    self._stop()
                    await _finish(task, error)
                    raise
                if response is grpc.aio.EOF:
                    self._stop()
                    break
                self._batch.extend(response.batch.events)
            if self._failure is not None:
                raise self._failure
            raise StopAsyncIteration
        finally:
            self._reading = False

    async def aclose(self) -> None:
        self._device.client._check_loop()
        self._stop()
