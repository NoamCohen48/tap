"""Exercise async ownership over a real loopback gRPC transport."""

import asyncio
import hashlib
import os
import threading
from collections import Counter
from contextlib import asynccontextmanager
from pathlib import Path

import grpc
import pytest

from tap_e2e import (
    AsyncEventStream, AsyncTapClient, DeviceBusyError, DeviceOperationInProgressError, ServerError, TapError,
    ToastShownEvent, text,
)
from tap_e2e import _gen as pb
from tap_e2e._gen import android_system_pb2_grpc, app_pb2_grpc, client_connection_pb2_grpc, device_pb2_grpc
from tap_e2e._gen.engine_version import API_COMPATIBILITY, ENGINE_VERSION
from tap_e2e.steps import step


class FakeDaemon(
    android_system_pb2_grpc.AndroidSystemServiceServicer,
    client_connection_pb2_grpc.ClientConnectionServiceServicer,
    device_pb2_grpc.DeviceServiceServicer,
    app_pb2_grpc.AppServiceServicer,
):
    async def ActivityStack(self, request, context):
        assert request.client_connection_id in self.connections
        assert request.attached_device_id in self.attachments
        return pb.ActivityStackResponse(tasks=[pb.AndroidTask(task_id=42, display_id=2)])

    async def ListAppOps(self, request, context):
        assert request.app.attached_device_id in self.attachments
        assert request.app.package_name == "test.app"
        return pb.ListAppOpsResponse(ops=[pb.AndroidAppOp(name="CAMERA", mode="allow")])

    async def FragmentStack(self, request, context):
        assert request.app.client_connection_id in self.connections
        assert request.app.attached_device_id in self.attachments
        component = pb.AndroidComponent(package_name=request.app.package_name)
        return pb.FragmentStackResponse(activities=[pb.AndroidActivityFragments(component=component)])

    def __init__(self):
        self.connections = {}
        self.attachments = {}
        self.calls = []
        self.disconnects = Counter()
        self.observing = asyncio.Event()
        self.delay_observe = False
        self.keep_observe_open = False
        self.delay_attach = None
        self.attach_failure = None
        self.attach_registered = asyncio.Event()
        self.attach_cancelled = asyncio.Event()
        self.disconnect_gate = None
        self.detach_gate = None
        self.detach_entered = asyncio.Event()
        self.disconnect_entered = asyncio.Event()
        self.disconnect_issues = {}
        self.connect_gate = None
        self.connect_entered = asyncio.Event()
        self.command_gate = asyncio.Event()
        self.commands = asyncio.Queue()
        self.command_cancelled = asyncio.Event()
        self.event = asyncio.Event()
        self.event_cancelled = asyncio.Event()
        self.event_status = None
        self.attach_cancellation_safe = True
        self.info_gate = None
        self.info_entered = asyncio.Event()
        self.microphone = []
        self.microphone_started = asyncio.Event()
        self.microphone_cancelled = asyncio.Event()
        self.microphone_gate = asyncio.Event()
        self.microphone_gate.set()
        self.recorded = []
        self.listened = []
        self.listen_cancelled = asyncio.Event()

    async def Info(self, request, context):
        self.info_entered.set()
        if self.info_gate is not None:
            await self.info_gate.wait()
        return pb.InfoResponse(
            daemon_version=ENGINE_VERSION, api_compatibility=API_COMPATIBILITY,
            attach_cancellation_safe=self.attach_cancellation_safe,
        )

    async def ListDevices(self, request, context):
        return pb.ListDevicesResponse()

    async def Connect(self, request, context):
        connection = request.name
        self.connections[connection] = asyncio.Event()
        self.connect_entered.set()
        if self.connect_gate is not None:
            await self.connect_gate.wait()
        return pb.ConnectResponse(client_connection_id=connection)

    async def Observe(self, request, context):
        connection = request.client_connection_id
        closing = self.connections[connection]
        self.observing.set()
        if not self.delay_observe:
            yield pb.ObserveResponse(observing=pb.Observing(client_connection_id=connection))
        if self.keep_observe_open:
            await asyncio.Future()
        await closing.wait()
        yield pb.ObserveResponse(closing=pb.Closing(reason="client request"))

    async def Disconnect(self, request, context):
        connection = request.client_connection_id
        self.disconnects[connection] += 1
        self.disconnect_entered.set()
        if self.disconnect_gate is not None:
            await self.disconnect_gate.wait()
        closing = self.connections.pop(connection, None)
        if closing is not None:
            closing.set()
        self.attachments = {key: value for key, value in self.attachments.items() if value != connection}
        return pb.DisconnectResponse(cleanup_issues=self.disconnect_issues)

    async def Attach(self, request, context):
        serial = request.serial
        if self.attach_failure is not None:
            status, reason = self.attach_failure
            trailer = () if reason is None else (("tap-failure-bin", pb.Failure(reason=reason).SerializeToString()),)
            await context.abort(status, "failed", trailing_metadata=trailer)
        if serial in self.attachments:
            await context.abort(
                grpc.StatusCode.FAILED_PRECONDITION, "leased",
                trailing_metadata=(("tap-failure-bin", pb.Failure(reason=pb.FAILURE_REASON_DEVICE_BUSY).SerializeToString()),),
            )
        self.attachments[serial] = request.client_connection_id
        if self.delay_attach == serial:
            self.attach_registered.set()
            try:
                await asyncio.Future()
            finally:
                self.attach_cancelled.set()
        return pb.AttachResponse(serial=serial, attached_device_id=serial, generation=1)

    async def Detach(self, request, context):
        self.detach_entered.set()
        if self.detach_gate is not None:
            await self.detach_gate.wait()
        assert self.attachments.pop(request.attached_device_id) == request.client_connection_id
        return pb.DetachResponse(clean=True)

    async def ColdLaunch(self, request, context):
        self.calls.append(("launch", request.app.attached_device_id))
        return pb.ColdLaunchResponse(process=pb.ProcessIdentity(pid=1))

    async def Execute(self, request, context):
        serial, operation = request.attached_device_id, request.command.WhichOneof("op")
        self.calls.append((operation, serial))
        if operation == "wait_visible":
            self.commands.put_nowait(serial)
            await self.command_gate.wait()
        if operation == "tap":
            assert dict(context.invocation_metadata())["authorization"] == "Bearer token"
            assert dict(context.invocation_metadata())["tap-step"] == "parallel"
            self.commands.put_nowait(serial)
            try:
                await self.command_gate.wait()
            except asyncio.CancelledError:
                self.command_cancelled.set()
                raise
        return pb.ExecuteResponse(result=pb.CommandResult(bool=True))

    async def Shell(self, request, context):
        self.calls.append(("shell", request.WhichOneof("command")))
        if request.script == "sleep 60":
            self.commands.put_nowait("shell")
            try:
                await self.command_gate.wait()
            except asyncio.CancelledError:
                self.command_cancelled.set()
                raise
        return pb.ShellResponse(exit_code=2, stdout=b"out", stderr=b"err")

    async def InjectMicrophone(self, request_iterator, context):
        header, chunks, frames = None, [], 0
        try:
            async for part in request_iterator:
                if part.HasField("header"):
                    header = part.header
                    yield pb.InjectMicrophoneResponse(started=pb.MicrophoneStarted(clock_id="c", started_monotonic_ns=5))
                else:
                    chunks.append(bytes(part.pcm))
                    self.microphone_started.set()
                    await self.microphone_gate.wait()
                    frames += len(part.pcm) // 4
                    yield pb.InjectMicrophoneResponse(played=pb.MicrophonePlayed(frames=frames, monotonic_ns=5 + frames * 1_000_000 // 48))
        except asyncio.CancelledError:
            self.microphone_cancelled.set()
            raise
        self.microphone.append((header.preset, chunks))
        yield pb.InjectMicrophoneResponse(finished=pb.MicrophonePlayed(frames=frames, monotonic_ns=5 + frames * 1_000_000 // 48))

    async def PlayMicrophone(self, request_iterator, context):
        parts = [part async for part in request_iterator]
        frames = sum(len(part.pcm) for part in parts[1:]) // 4
        return pb.PlayMicrophoneResponse(status=pb.MicrophoneStatus(
            state=pb.MICROPHONE_STATE_PLAYING, preset=parts[0].header.preset, frames_total=frames))

    async def StopMicrophone(self, request, context):
        return pb.StopMicrophoneResponse(status=pb.MicrophoneStatus(state=pb.MICROPHONE_STATE_STOPPED))

    async def GetMicrophoneStatus(self, request, context):
        return pb.GetMicrophoneStatusResponse(status=pb.MicrophoneStatus(state=pb.MICROPHONE_STATE_IDLE))

    async def GetDeviceCapabilities(self, request, context):
        return pb.GetDeviceCapabilitiesResponse(capabilities=[
            pb.DeviceCapability(id=pb.CAPABILITY_INJECT_MICROPHONE, status=pb.CAPABILITY_STATUS_CONDITIONAL),
            pb.DeviceCapability(id=pb.CAPABILITY_LISTEN_AUDIO_MIC, status=pb.CAPABILITY_STATUS_UNSUPPORTED),
        ])

    async def StartRecording(self, request, context):
        self.recorded.append(request)
        return pb.StartRecordingResponse(audio_source=request.audio_source and pb.AUDIO_SOURCE_PLAYBACK)

    async def StopRecording(self, request, context):
        assert request.name == self.recorded[-1].name
        yield pb.StopRecordingResponse(chunk=b"media")
        yield pb.StopRecordingResponse(result=pb.RecordingResult(
            format="mp4", sha256=hashlib.sha256(b"media").hexdigest(), audio_level=pb.AudioLevel(peak_dbfs=-3, rms_dbfs=-9)))

    async def ListenAudio(self, request, context):
        self.listened.append(request)
        try:
            yield pb.ListenAudioResponse(header=pb.AudioStreamHeader(
                stream_id="s", clock_id="c", source=request.source, opus_head=b"" if request.HasField("pcm") else b"OpusHead" + bytes(11),
                sample_rate=48_000, channels=2))
            data = b"\x00\x10" * 1_920
            for seq in (1, 2):
                yield pb.ListenAudioResponse(packet=pb.AudioStreamPacket(seq=seq, pts_us=seq * 20_000, data=data, duration_us=20_000))
            yield pb.ListenAudioResponse(packet=pb.AudioStreamPacket(seq=5, pts_us=100_000, data=data, duration_us=20_000, dropped_before=2))
            await (asyncio.sleep(request.max_duration_ms / 1000) if request.max_duration_ms else asyncio.Future())
        finally:
            self.listen_cancelled.set()

    async def WatchDeviceEvents(self, request, context):
        try:
            yield pb.WatchDeviceEventsResponse(ready=True)
            await self.event.wait()
            if self.event_status is not None:
                await context.abort(self.event_status, "event stream lost")
            yield pb.WatchDeviceEventsResponse(batch=pb.DeviceEventBatch(events=[
                pb.DeviceEvent(toast_shown=pb.ToastShown(text="Saved")),
            ]))
            await asyncio.Future()
        finally:
            self.event_cancelled.set()


@asynccontextmanager
async def daemon():
    fake = FakeDaemon()
    server = grpc.aio.server()
    client_connection_pb2_grpc.add_ClientConnectionServiceServicer_to_server(fake, server)
    device_pb2_grpc.add_DeviceServiceServicer_to_server(fake, server)
    app_pb2_grpc.add_AppServiceServicer_to_server(fake, server)
    android_system_pb2_grpc.add_AndroidSystemServiceServicer_to_server(fake, server)
    port = server.add_insecure_port("127.0.0.1:0")
    await server.start()
    try:
        yield fake, f"127.0.0.1:{port}"
    finally:
        await server.stop(grace=None)


def run(test):
    asyncio.run(asyncio.wait_for(test(), timeout=10))


def test_same_device_rejected_before_rpc_different_devices_overlap():
    async def test():
        async with daemon() as (fake, address), AsyncTapClient(address, "token") as client:
            async with client.connect("test") as connection:
                async with connection.attach_device("left") as left, connection.attach_device("right") as right:
                    app = left.app("com.example")
                    assert (await app.cold_launch()).pid == 1
                    async with left.events.stream(ToastShownEvent) as events:
                        with step("parallel"):
                            first = asyncio.create_task(app.element(text("Save")).tap())
                            second = asyncio.create_task(right.screen.element(text("Save")).tap())
                            assert {await fake.commands.get(), await fake.commands.get()} == {"left", "right"}
                            with pytest.raises(DeviceOperationInProgressError, match="await it"):
                                await left.screen.wait(text("Saved")).visible()
                            assert Counter(fake.calls) == Counter([("launch", "left"), ("tap", "left"), ("tap", "right")])
                            fake.event.set()
                            assert (await anext(events)).text == "Saved"
                            assert not first.done() and not second.done()
                            fake.command_gate.set()
                            await asyncio.gather(first, second)
                        await app.wait(text("Saved")).text_equals("Saved")
                assert not fake.attachments
            assert not fake.connections
    run(test)


def test_cancelled_command_was_sent_once_and_requires_reattach():
    async def test():
        async with daemon() as (fake, address), AsyncTapClient(address, "token", step_id="parallel") as client:
            async with client.connect("test") as connection:
                async with connection.attach_device("phone") as device:
                    task = asyncio.create_task(device.screen.element(text("Save")).tap())
                    assert await fake.commands.get() == "phone"
                    task.cancel()
                    with pytest.raises(asyncio.CancelledError):
                        await task
                    await fake.command_cancelled.wait()
                    with pytest.raises(TapError, match="unconfirmed command"):
                        await device.info()
                    assert fake.calls == [("tap", "phone")]
                async with connection.attach_device("phone") as device:
                    assert await device.screen.element(text("Save")).exists()
    run(test)


def test_after_a_cancelled_read_the_device_takes_the_next_command():
    async def test():
        async with daemon() as (fake, address), AsyncTapClient(address, "token", step_id="parallel") as client:
            async with client.connect("test") as connection, connection.attach_device("phone") as device:
                with pytest.raises(asyncio.TimeoutError):
                    await asyncio.wait_for(device.screen.wait(text("Saved"), timeout=30).visible(), 0.2)
                assert await fake.commands.get() == "phone"
                assert await device.screen.element(text("Save")).exists()
                fake.command_gate.set()
                await device.screen.element(text("Save")).tap()
    run(test)


def test_an_attach_the_server_answered_as_failed_keeps_the_connection():
    async def test():
        async with daemon() as (fake, address), AsyncTapClient(address) as client, client.connect("owner") as owner:
            async with owner.attach_device("left"):
                for status, reason in (
                    (grpc.StatusCode.UNAVAILABLE, pb.FAILURE_REASON_ADB_FAILED),
                    (grpc.StatusCode.UNAVAILABLE, pb.FAILURE_REASON_DRIVER_START_FAILED),
                    (grpc.StatusCode.FAILED_PRECONDITION, pb.FAILURE_REASON_DRIVER_BUILD_MISMATCH),
                    (grpc.StatusCode.DEADLINE_EXCEEDED, pb.FAILURE_REASON_HOST_WAIT_TIMEOUT),
                    (grpc.StatusCode.INTERNAL, pb.FAILURE_REASON_INTERNAL),
                ):
                    fake.attach_failure = (status, reason)
                    with pytest.raises(TapError):
                        async with owner.attach_device("right"):
                            pytest.fail("attached")
                    assert owner.usable
                # A status with no reason did not come from the server: it may have attached.
                fake.attach_failure = (grpc.StatusCode.UNAVAILABLE, None)
                with pytest.raises(ServerError):
                    async with owner.attach_device("right"):
                        pytest.fail("attached")
                assert not owner.usable
    run(test)


def test_cancelling_ambiguous_attach_closes_only_its_connection():
    async def test():
        async with daemon() as (fake, address), AsyncTapClient(address) as client:
            async with client.connect("owner") as owner, client.connect("independent") as independent:
                async with owner.attach_device("left"), independent.attach_device("other"):
                    with pytest.raises(DeviceBusyError):
                        async with owner.attach_device("other"):
                            pytest.fail("second lease unexpectedly obtained")
                    assert owner.usable
                    fake.delay_attach = "right"

                    async def attach_right():
                        async with owner.attach_device("right"):
                            pytest.fail("cancelled attachment was exposed")

                    attaching = asyncio.create_task(attach_right())
                    await fake.attach_registered.wait()
                    attaching.cancel()
                    with pytest.raises(asyncio.CancelledError):
                        await attaching
                    await fake.attach_cancelled.wait()
                    assert not owner.usable
                    assert fake.attachments == {"other": "independent"}
                    assert independent.usable
                    async with independent.attach_device("left"):
                        pass
            assert fake.disconnects == {"owner": 1, "independent": 1}
    run(test)


def test_setup_cancellation_joins_disconnect_after_repeated_cancellation():
    async def test():
        async with daemon() as (fake, address), AsyncTapClient(address) as client:
            fake.delay_observe = True
            fake.disconnect_gate = asyncio.Event()

            async def connect():
                async with client.connect("test"):
                    pytest.fail("connection exposed before acknowledgement")

            opening = asyncio.create_task(connect())
            await fake.observing.wait()
            opening.cancel()
            await fake.disconnect_entered.wait()
            opening.cancel()
            fake.disconnect_gate.set()
            with pytest.raises(asyncio.CancelledError):
                await opening
            assert not fake.connections
            assert fake.disconnects == {"test": 1}
    run(test)


def test_connection_close_joins_open_observer_once():
    async def test():
        async with daemon() as (fake, address), AsyncTapClient(address) as client:
            fake.keep_observe_open = True
            async with client.connect("test") as connection:
                await asyncio.gather(connection.aclose(), connection.aclose())
            assert fake.disconnects == {"test": 1}
    run(test)


def test_cancelled_connect_disconnects_the_id_returned_after_cancellation():
    async def test():
        async with daemon() as (fake, address), AsyncTapClient(address) as client:
            fake.connect_gate = asyncio.Event()

            async def connect():
                async with client.connect("late id"):
                    pytest.fail("cancelled connection was exposed")

            opening = asyncio.create_task(connect())
            await fake.connect_entered.wait()
            opening.cancel()
            fake.connect_gate.set()
            with pytest.raises(asyncio.CancelledError):
                await opening
            assert fake.disconnects == {"late id": 1}
            assert not fake.observing.is_set()
    run(test)


def test_disconnect_cleanup_details_preserve_body_failure():
    async def test():
        async with daemon() as (fake, address), AsyncTapClient(address) as client:
            fake.disconnect_issues = {"phone": "settings restoration failed"}
            with pytest.raises(AssertionError, match="primary") as failed:
                async with client.connect("test"):
                    raise AssertionError("primary")
            (cleanup,) = failed.value.tap_cleanup_errors
            assert "phone: settings restoration failed" in str(cleanup)
    run(test)


def test_observer_loss_invalidates_device_and_wakes_event_consumer():
    async def test():
        async with daemon() as (fake, address), AsyncTapClient(address) as client:
            async with client.connect("owner") as connection, connection.attach_device("phone") as device:
                async with device.events.stream(ToastShownEvent) as events:
                    next_event = asyncio.create_task(anext(events))
                    await asyncio.sleep(0)
                    fake.connections.pop("owner").set()
                    fake.attachments.clear()
                    with pytest.raises(TapError, match="daemon closed"):
                        await next_event
                    assert connection.broken is not None
                    with pytest.raises(TapError, match="unusable"):
                        await device.info()
                    assert not fake.calls
    run(test)


def test_observer_loss_fails_active_command_and_attach():
    async def test():
        async with daemon() as (fake, address), AsyncTapClient(address, "token", step_id="parallel") as client:
            async with client.connect("owner") as connection, connection.attach_device("phone") as device:
                async def attach():
                    async with connection.attach_device("other"):
                        pytest.fail("attach survived liveness loss")

                fake.delay_attach = "other"
                command = asyncio.create_task(device.screen.element(text("Save")).tap())
                attaching = asyncio.create_task(attach())
                await fake.commands.get()
                await fake.attach_registered.wait()
                fake.connections["owner"].set()
                with pytest.raises(TapError, match="Command stopped.*daemon closed"):
                    await command
                with pytest.raises(TapError, match="Attach stopped.*daemon closed"):
                    await attaching
                await fake.command_cancelled.wait()
                await fake.attach_cancelled.wait()
                assert not fake.attachments
    run(test)


@pytest.mark.parametrize("resource", ["connection", "device"])
def test_cleanup_inside_unrelated_exception_handler_preserves_cancellation(resource):
    async def test():
        async with daemon() as (fake, address), AsyncTapClient(address) as client:
            gate = asyncio.Event()
            unrelated = RuntimeError("unrelated failure")
            if resource == "connection":
                fake.disconnect_gate = gate
                entered = fake.disconnect_entered
            else:
                fake.detach_gate = gate
                entered = fake.detach_entered

            async def use_resource():
                try:
                    raise unrelated
                except RuntimeError:
                    async with client.connect("owner") as connection:
                        if resource == "device":
                            async with connection.attach_device("phone"):
                                pass

            caller = asyncio.create_task(use_resource())
            await entered.wait()
            caller.cancel()
            gate.set()
            with pytest.raises(asyncio.CancelledError):
                await caller
            assert not fake.connections and not fake.attachments
            assert not hasattr(unrelated, "tap_cleanup_errors")
    run(test)


@pytest.mark.parametrize("phase", ["descriptor", "probe"])
def test_client_close_during_discovery(monkeypatch, phase):
    monkeypatch.delenv("TAP_SERVER", raising=False)

    async def test():
        async with daemon() as (fake, address):
            client = AsyncTapClient()
            descriptor_entered = asyncio.Event()
            descriptor_gate = threading.Event()
            loop = asyncio.get_running_loop()

            def descriptor():
                if phase == "descriptor":
                    loop.call_soon_threadsafe(descriptor_entered.set)
                    assert descriptor_gate.wait(timeout=5)
                return Path("unused"), {"port": int(address.rsplit(":", 1)[1])}

            monkeypatch.setattr(client, "_local_descriptor", descriptor)
            if phase == "probe":
                fake.info_gate = asyncio.Event()
            entering = asyncio.create_task(client.__aenter__())
            try:
                entered = descriptor_entered if phase == "descriptor" else fake.info_entered
                await entered.wait()
                await client.aclose()
            finally:
                descriptor_gate.set()
                if fake.info_gate is not None:
                    fake.info_gate.set()
            with pytest.raises(TapError):
                await entering
            if phase == "descriptor":
                assert client._channel is None
            else:
                with pytest.raises(grpc.aio.UsageError, match="closed"):
                    await client._connection_stub.Info(pb.InfoRequest())
    run(test)


def test_stream_readiness_cancellation_collects_simultaneous_failure(monkeypatch):
    async def test():
        entered = asyncio.Event()
        release = asyncio.Event()
        stream_error = TapError("stream failed before readiness")

        async def fail_read(stream):
            entered.set()
            await release.wait()
            raise stream_error

        monkeypatch.setattr(AsyncEventStream, "_read", fail_read)
        async with daemon() as (_, address), AsyncTapClient(address) as client:
            async with client.connect("owner") as connection, connection.attach_device("phone") as device:
                async def subscribe():
                    try:
                        async with device.events.stream(ToastShownEvent):
                            pytest.fail("stream entered before readiness")
                    except asyncio.CancelledError as error:
                        assert error.tap_cleanup_errors == (stream_error,)
                        raise

                caller = asyncio.create_task(subscribe())
                await entered.wait()
                release.set()
                caller.cancel()
                with pytest.raises(asyncio.CancelledError):
                    await caller
    run(test)


@pytest.mark.parametrize("termination", ["close", "detach", "cancel", "overflow", "driver-loss"])
def test_pending_event_read_termination(termination):
    async def test():
        async with daemon() as (fake, address), AsyncTapClient(address) as client:
            async with client.connect("test") as connection, connection.attach_device("phone") as device:
                async with device.events.stream(ToastShownEvent) as events:
                    waiting = asyncio.create_task(anext(events))
                    await asyncio.sleep(0)
                    if termination == "close":
                        await events.aclose()
                    elif termination == "detach":
                        await device.detach()
                    elif termination == "cancel":
                        waiting.cancel()
                    else:
                        fake.event_status = {
                            "overflow": grpc.StatusCode.RESOURCE_EXHAUSTED,
                            "driver-loss": grpc.StatusCode.ABORTED,
                        }[termination]
                        fake.event.set()
                    if termination == "cancel":
                        with pytest.raises(asyncio.CancelledError):
                            await waiting
                    elif fake.event_status is not None:
                        with pytest.raises(ServerError) as failure:
                            await waiting
                        assert failure.value.code == fake.event_status.name
                    else:
                        with pytest.raises(StopAsyncIteration):
                            await waiting
                    await fake.event_cancelled.wait()
    run(test)


def test_daemon_must_prove_cancellation_safe_attach():
    async def test():
        async with daemon() as (fake, address), AsyncTapClient(address) as client:
            fake.attach_cancellation_safe = False
            with pytest.raises(TapError, match="cancellation-safe Attach"):
                async with client.connect("test"):
                    pytest.fail("unsupported daemon accepted")
            assert not fake.connections
    run(test)


def test_android_system_uses_async_attachment_identity():
    async def test():
        async with daemon() as (_, address), AsyncTapClient(address, "token") as client:
            async with client.connect("test") as connection:
                async with connection.attach_device("left") as device:
                    result = await device.android.activity_stack()
                    assert [(task.task_id, task.display_id) for task in result] == [(42, 2)]
                    ops = await device.android.list_app_ops("test.app")
                    assert [op.name for op in ops] == ["CAMERA"]
                    activity, = await device.android.fragment_stack("com.test")
                    assert activity.component.package_name == "com.test"

    run(test)


def test_async_shell_answers_as_the_blocking_one_and_cancelling_it_reaches_the_server():
    async def test():
        async with daemon() as (fake, address), AsyncTapClient(address, token="token") as client:
            async with client.connect("shell") as connection:
                async with connection.attach_device("one") as device:
                    result = await device.shell(["ls", "a b"])
                    assert (result.exit_code, result.stdout, result.stderr, result.ok) == (2, "out", "err", False)
                    task = asyncio.create_task(device.shell("sleep 60"))
                    await fake.commands.get()
                    task.cancel()
                    with pytest.raises(asyncio.CancelledError):
                        await task
                    await fake.command_cancelled.wait()
                assert fake.calls == [("shell", "arguments"), ("shell", "script")]
    run(test)


def test_async_microphone_streams_writes_alongside_commands_and_stops_on_detach(tmp_path):
    import struct

    from tap_e2e import MicrophonePreset

    fmt = struct.pack("<HHIIHH", 1, 1, 24_000, 48_000, 2, 16)
    pcm = struct.pack("<4800h", *([1000, -1000] * 2_400))
    body = b"WAVE" + b"fmt " + struct.pack("<I", 16) + fmt + b"data" + struct.pack("<I", len(pcm)) + pcm
    wav = tmp_path / "tone.wav"
    wav.write_bytes(b"RIFF" + struct.pack("<I", len(body)) + body)

    async def test():
        async with daemon() as (fake, address), AsyncTapClient(address, "token") as client:
            async with client.connect("test") as connection, connection.attach_device("left") as device:
                assert await device.inject_microphone(wav, MicrophonePreset.CAMCORDER) == 9_600
                assert fake.microphone[-1][0] == pb.MICROPHONE_PRESET_CAMCORDER
                assert all(len(c) == 3_840 for c in fake.microphone[-1][1])

                async def chunks():
                    yield bytes(400)
                    await asyncio.sleep(0.2)  # a live source thinking: silence plays meanwhile
                    yield bytes(4)

                assert await device.inject_microphone(chunks()) == 101
                with pytest.raises(ValueError):
                    await device.inject_microphone(bytes(6))

                async with device.microphone() as mic:
                    await mic.write(bytes(40_000))
                    await device.info()  # other commands run while the microphone is open
                assert mic.frames == 10_000
                async with device.microphone() as idle:
                    pass
                assert idle.frames == 0

                fake.microphone_gate.clear()
                async with device.microphone("voice-recognition") as mic:
                    assert mic.started_monotonic_ns == 5
                    song = mic.play(wav)  # not awaited: it plays while the test goes on
                    live = mic.play(chunks())
                    await device.info()
                    assert not song.done
                    fake.microphone_gate.set()
                    await live.wait()
                    assert song.done and mic.frames_played == 9_701
                    assert song.finished_monotonic_ns <= live.started_monotonic_ns

                # A source that has nothing to give, async or on a thread, can be stopped.
                cancelled, answer = asyncio.Event(), threading.Event()

                async def paused():
                    yield bytes(400)
                    try:
                        await asyncio.Event().wait()
                    finally:
                        cancelled.set()

                closed = threading.Event()

                def blocked():
                    try:
                        answer.wait(20)
                        yield bytes(400)
                    finally:
                        closed.set()

                async with device.microphone() as mic:
                    async_source, thread_source = mic.play(paused()), mic.play(blocked())
                    while not async_source.frames:
                        await asyncio.sleep(0.01)
                    async_source.stop()
                    thread_source.stop()
                    for ended in (async_source.wait(), thread_source.wait(), mic.play(bytes(4)).wait(), cancelled.wait()):
                        await asyncio.wait_for(ended, 5)
                    answer.set()
                    assert await asyncio.to_thread(closed.wait, 5)
                assert mic.frames == 101

                # A named pipe is opened once, off the event loop: its writer comes later.
                pipe = tmp_path / "live.wav"
                os.mkfifo(pipe)
                async with device.microphone() as mic:
                    live = mic.play(pipe)
                    await asyncio.sleep(0.05)
                    await asyncio.to_thread(pipe.write_bytes, wav.read_bytes())
                    await live.wait()
                assert mic.frames == 9_600

                # Cancelled while it plays out: nothing more is played.
                fake.microphone_gate.clear()
                fake.microphone_started.clear()
                fake.microphone_cancelled.clear()
                finished = len(fake.microphone)
                playing = asyncio.create_task(device.inject_microphone(bytes(4_000)))
                await fake.microphone_started.wait()
                await asyncio.sleep(0.05)
                playing.cancel()
                with pytest.raises(asyncio.CancelledError):
                    await playing
                await asyncio.wait_for(fake.microphone_cancelled.wait(), 5)
                assert len(fake.microphone) == finished

                fake.microphone_started.clear()
                fake.microphone_cancelled.clear()
                mic = await device.microphone().open()
                await mic.write(bytes(400))
                await fake.microphone_started.wait()
                await device.detach()
                await asyncio.wait_for(fake.microphone_cancelled.wait(), 5)
                with pytest.raises(TapError):
                    await mic.close()
    run(test)


def test_a_microphone_that_ends_cancels_the_sources_it_plays():
    async def test():
        async with daemon() as (_, address), AsyncTapClient(address, "token") as client:
            async with client.connect("test") as connection, connection.attach_device("left") as device:
                waiting, cancelled = asyncio.Event(), asyncio.Event()

                async def live():
                    yield bytes(400)
                    waiting.set()
                    try:
                        await asyncio.Event().wait()
                    finally:
                        cancelled.set()

                mic = await device.microphone().open()
                playing = mic.play(live())
                await asyncio.wait_for(waiting.wait(), 5)
                await device.detach()
                await asyncio.wait_for(cancelled.wait(), 5)
                with pytest.raises(TapError, match="stopped"):  # why it ended, not the cancellation
                    await asyncio.wait_for(playing.wait(), 5)
    run(test)


def test_async_listen_audio_streams_packets_alongside_commands_and_stops_when_left(tmp_path):
    async def test():
        async with daemon() as (fake, address), AsyncTapClient(address, "token") as client:
            async with client.connect("test") as connection, connection.attach_device("left") as device:
                with pytest.raises(ValueError):
                    async with device.listen_audio("speaker"):  # type: ignore[arg-type]
                        pass
                async with device.listen_audio("mic") as listener:
                    assert listener.header.source == "mic"
                    heard = []
                    async for packet in listener:
                        heard.append(packet.seq)
                        if len(heard) == 3:
                            break
                    assert heard == [1, 2, 5] and listener.dropped == 2
                    # A quiet device: a timed read ends without ending the stream.
                    assert (await listener.hear(0.05)).pcm == b""
                    assert (await listener.hear(0.05)).is_silent()
                await asyncio.wait_for(fake.listen_cancelled.wait(), 5)
                assert [r.source for r in fake.listened] == [pb.AUDIO_SOURCE_MIC]

                sound = await device.hear("output", 0.05)
                assert sound.duration == pytest.approx(0.1) and sound.dropped == 2 and not sound.is_silent()
                async with device.listen_audio("output", encoding="opus") as listener:
                    saved = await listener.save(tmp_path / "heard.opus", 0.1)
                assert saved.read_bytes().startswith(b"OggS")

    asyncio.run(test())


def test_async_recording_capabilities_and_server_owned_playback(tmp_path):
    from tap_e2e import Capability, MicrophoneState

    async def test():
        async with daemon() as (fake, address), AsyncTapClient(address, "token") as client:
            async with client.connect("test") as connection, connection.attach_device("left") as device:
                async with device.record(tmp_path / "flow", audio="auto") as recording:
                    await device.info()
                assert recording.path == tmp_path / "flow.mp4" and recording.path.read_bytes() == b"media"
                assert recording.audio == "playback" and recording.info.audio_level.peak_dbfs == -3
                assert await device.start_recording(seconds=1.5) is None
                assert fake.recorded[-1].max_duration_ms == 1_500
                assert (await device.stop_recording()).bytes == b"media"

                assert await device.supports(Capability.INJECT_MICROPHONE)
                assert not await device.supports(Capability.LISTEN_AUDIO_MIC)

                assert (await device.microphone_status()).state is MicrophoneState.IDLE
                assert (await device.start_microphone(bytes(4_000))).frames_total == 1_000
                assert (await device.stop_microphone()).state is MicrophoneState.STOPPED

    asyncio.run(test())
