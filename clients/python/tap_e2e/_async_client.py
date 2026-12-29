"""Async transport and observed connection ownership."""

from __future__ import annotations

import asyncio
import os
from collections.abc import AsyncIterator, Sequence
from contextlib import asynccontextmanager
from typing import Literal

import grpc

from . import _gen as pb, _proto
from ._async_cleanup import _await_rpc, _close_all, _finish, _record_cleanup
from ._async_device import AsyncDevice
from ._attach import _attach_request
from ._discovery import epoch_mismatch, read_descriptor, server_directory
from ._gen import app_pb2_grpc, client_connection_pb2_grpc, device_data_pb2_grpc, device_pb2_grpc, evidence_pb2_grpc
from ._gen.engine_version import API_COMPATIBILITY
from ._timeouts import Timeouts
from .client import FIRST_EVENT_TIMEOUT, Endpoint, _map_rpc_error, _no_server_error, server_incompatibility, state_dir
from .errors import DeviceBusyError, DeviceQuarantinedError, ServerError, TapError, WaitTimeoutError
from .evidence import GET_TIMEOUT, EvidenceInfo, EvidencePolicy, ScreenEvidence, evidence_id_of
from .models import DeviceEntry, FailureReason, ServerInfo
from .steps import current_step

_DISCONNECT_TIMEOUT = 75.0
_LOCAL_CLOSE_TIMEOUT = 5.0


def _definitive_attach_rejection(error: BaseException) -> bool:
    """Whether the server answered that the attach failed, so it holds no device for it. Without
    an answer (cancelled, deadline, transport lost) it may have attached."""
    if isinstance(error, (DeviceBusyError, DeviceQuarantinedError, WaitTimeoutError)):
        return True
    return isinstance(error, ServerError) and error.reason is not FailureReason.UNSPECIFIED


class AsyncTapClient:
    """One asyncio channel. Enter and use it on the same event loop."""

    def __init__(self, address: str | None = None, token: str | None = None, *, step_id: str | None = None):
        self._address = address
        self._token = token
        self._step_id = step_id
        self._loop: asyncio.AbstractEventLoop | None = None
        self._channel: grpc.aio.Channel | None = None
        self._connections: set[AsyncTapConnection] = set()
        self._opening: set[asyncio.Task[AsyncTapConnection]] = set()
        self._close_task: asyncio.Task[None] | None = None
        self._version_checked = False

    def _check_loop(self) -> None:
        if self._loop is not asyncio.get_running_loop():
            raise TapError("Use AsyncTapClient inside its async context on the same event loop")

    def _ensure_open(self) -> None:
        self._check_loop()
        if self._channel is None or self._close_task is not None:
            raise TapError("AsyncTapClient is closed")

    async def __aenter__(self) -> AsyncTapClient:
        if self._loop is not None:
            raise TapError("AsyncTapClient can only be entered once")
        self._loop = asyncio.get_running_loop()
        address = self._address or os.environ.get("TAP_SERVER")
        if address:
            endpoint = Endpoint(address, self._token or os.environ.get("TAP_TOKEN") or None)
        else:
            directory, descriptor = await asyncio.to_thread(self._local_descriptor)
            if self._close_task is not None:
                raise TapError("AsyncTapClient was closed during discovery")
            if descriptor is None:
                raise await asyncio.to_thread(_no_server_error, directory)
            token = descriptor.get("token")
            endpoint = Endpoint(f"127.0.0.1:{descriptor['port']}", token if isinstance(token, str) else None)
        self.endpoint = endpoint
        self.address = endpoint.address
        self._channel = grpc.aio.insecure_channel(
            endpoint.address, options=[("grpc.max_receive_message_length", 64 * 1024 * 1024), ("grpc.enable_retries", 0)],
        )
        self._connection_stub = client_connection_pb2_grpc.ClientConnectionServiceStub(self._channel)
        self._device_stub = device_pb2_grpc.DeviceServiceStub(self._channel)
        from ._gen.android_system_pb2_grpc import AndroidSystemServiceStub

        self._android_stub = AndroidSystemServiceStub(self._channel)
        self._data_stub = device_data_pb2_grpc.DeviceDataServiceStub(self._channel)
        self._evidence_stub = evidence_pb2_grpc.EvidenceServiceStub(self._channel)
        self._app_stub = app_pb2_grpc.AppServiceStub(self._channel)
        if not address:
            try:
                await self._unary(self._connection_stub.Info, pb.InfoRequest(), timeout=2)
                self._ensure_open()
            except BaseException as error:
                closing = self._close_task is not None
                await _finish(self._start_close(), error)
                if isinstance(error, TapError) and not closing:
                    raise await asyncio.to_thread(_no_server_error, directory) from error
                raise
        return self

    async def evidence(self, source: str | EvidenceInfo | BaseException, timeout: float = GET_TIMEOUT) -> ScreenEvidence:
        """The screen captured around a command, as in ``TapClient.evidence``."""
        request = pb.GetEvidenceRequest(evidence_id=evidence_id_of(source))
        return ScreenEvidence(await self._unary(self._evidence_stub.GetEvidence, request, timeout=timeout))

    @staticmethod
    def _local_descriptor():
        directory = state_dir()
        return directory, read_descriptor(server_directory(directory))

    def _metadata(self) -> tuple[tuple[str, str], ...]:
        token = self.endpoint.token
        step_id = current_step() or self._step_id
        headers = (("authorization", f"Bearer {token}"),) if token else ()
        return (*headers, ("tap-step", step_id)) if step_id else headers

    async def _unary(self, method, request, *, timeout: float):
        call = method(request, timeout=timeout, metadata=self._metadata())
        try:
            return await _await_rpc(call, lambda: TapError(f"Tap RPC for {self.address} was stopped"))
        except grpc.aio.AioRpcError as error:
            raise _map_rpc_error(error) from error

    async def info(self) -> ServerInfo:
        self._ensure_open()
        return _proto.server_info(await self._unary(self._connection_stub.Info, pb.InfoRequest(), timeout=10))

    async def devices(self) -> list[DeviceEntry]:
        self._ensure_open()
        response = await self._unary(self._device_stub.ListDevices, pb.ListDevicesRequest(), timeout=30)
        return [_proto.device_entry(device) for device in response.devices]

    async def _check_server(self) -> None:
        if self._version_checked:
            return
        response = await self._unary(self._connection_stub.Info, pb.InfoRequest(), timeout=10)
        if response.api_compatibility != API_COMPATIBILITY:
            raise TapError(epoch_mismatch(response.api_compatibility))
        reason = server_incompatibility(response.daemon_version)
        if reason:
            raise TapError(reason)
        if not response.attach_cancellation_safe:
            raise TapError("This daemon does not support cancellation-safe Attach; upgrade the Tap daemon")
        self._version_checked = True

    async def _create_connection(self, name: str) -> AsyncTapConnection:
        response = await self._unary(self._connection_stub.Connect, pb.ConnectRequest(name=name), timeout=10)
        connection = AsyncTapConnection(self, response.client_connection_id, name)
        self._connections.add(connection)
        return connection

    @asynccontextmanager
    async def connect(self, name: str, *, first_event_timeout: float = FIRST_EVENT_TIMEOUT) -> AsyncIterator[AsyncTapConnection]:
        """Open an observed connection and await its liveness acknowledgement."""
        self._ensure_open()
        await self._check_server()
        self._ensure_open()
        opening = asyncio.create_task(self._create_connection(name))
        self._opening.add(opening)
        try:
            try:
                connection = await asyncio.shield(opening)
            except asyncio.CancelledError as error:
                connection = await _finish(opening, error)
                if connection is not None:
                    await _finish(connection._start_close(), error)
                raise
        finally:
            self._opening.discard(opening)
        primary = None
        try:
            self._ensure_open()
            await connection._observe(first_event_timeout)
            yield connection
        except BaseException as error:
            primary = error
            raise
        finally:
            await _finish(connection._start_close(), primary)

    def _start_close(self) -> asyncio.Task[None]:
        if self._close_task is None:
            self._close_task = asyncio.create_task(self._close())
        return self._close_task

    async def _close(self) -> None:
        try:
            await asyncio.gather(*self._opening, return_exceptions=True)
            await _close_all([connection._start_close() for connection in tuple(self._connections)])
        finally:
            if self._channel is not None:
                await self._channel.close()

    async def aclose(self) -> None:
        self._check_loop()
        await _finish(self._start_close())

    async def __aexit__(self, exc_type, exc, traceback) -> None:
        await _finish(self._start_close(), exc)


class AsyncTapConnection:
    """A daemon connection that owns its attached devices."""

    def __init__(self, client: AsyncTapClient, connection_id: str, name: str):
        self.client = client
        self.id = connection_id
        self.name = name
        self._broken: TapError | None = None
        self._ready = False
        self._observe_call: grpc.aio.UnaryStreamCall | None = None
        self._observer: asyncio.Task[None] | None = None
        self._close_task: asyncio.Task[None] | None = None
        self._attaches: set[grpc.aio.UnaryUnaryCall] = set()
        self._devices: set[AsyncDevice] = set()

    @property
    def usable(self) -> bool:
        return self._ready and self.broken is None and self._close_task is None and self.client._close_task is None

    @property
    def broken(self) -> TapError | None:
        return self._broken

    def _ensure_usable(self) -> None:
        self.client._ensure_open()
        if not self.usable:
            raise TapError(f"Tap connection {self.id} is unusable") from self.broken

    async def _observe(self, timeout: float) -> None:
        ready = asyncio.get_running_loop().create_future()
        self._observe_call = self.client._connection_stub.Observe(
            pb.ObserveRequest(client_connection_id=self.id), metadata=self.client._metadata(),
        )
        self._observer = asyncio.create_task(self._read_observe(self._observe_call, ready))
        completed, _ = await asyncio.wait((ready,), timeout=timeout)
        if not completed:
            raise TapError(f"connection {self.id}: no observing acknowledgement within {timeout:g}s")
        self._ensure_usable()

    async def _read_observe(self, call: grpc.aio.UnaryStreamCall, ready: asyncio.Future[None]) -> None:
        failure = TapError(f"connection {self.id}: liveness stream ended")
        try:
            async for event in call:
                if event.HasField("closing"):
                    failure = TapError(f"connection {self.id}: daemon closed it: {event.closing.reason}")
                    break
                if event.HasField("observing") and not ready.done():
                    if event.observing.client_connection_id != self.id:
                        failure = TapError(f"connection {self.id}: invalid observing acknowledgement")
                        break
                    self._ready = True
                    ready.set_result(None)
        except grpc.aio.AioRpcError as error:
            failure = _map_rpc_error(error)
        except asyncio.CancelledError:
            # grpc.aio raises CancelledError when we cancel the RPC to join this reader.
            if self._close_task is None:
                raise
        finally:
            if self._close_task is None:
                self._broken = failure
                for pending_attach in self._attaches:
                    pending_attach.cancel()
                for device in self._devices:
                    device._stop(failure)
            call.cancel()
            if not ready.done():
                ready.set_result(None)

    @asynccontextmanager
    async def attach_device(
        self, serial: str | Sequence[str], *, timeouts: Timeouts | None = None, skip_driver_install: bool = False,
        wait_for_device: float = 0, inspect_quarantined: bool = False, capture_logs: bool = True,
        driver_start: Literal["auto", "cold"] = "auto", evidence: EvidencePolicy | None = None, learn: bool = True,
    ) -> AsyncIterator[AsyncDevice]:
        """Lease a serial, or the first free one of several as ``TapConnection.attach_device`` does, until
        scope exit. An ambiguous attach closes the connection."""
        self._ensure_usable()
        timeouts = timeouts or Timeouts()
        request = _attach_request(
            self.id, serial, timeouts, skip_driver_install=skip_driver_install, wait_for_device=wait_for_device,
            inspect_quarantined=inspect_quarantined, capture_logs=capture_logs, driver_start=driver_start, evidence=evidence, learn=learn,
        )
        call = self.client._device_stub.Attach(request, timeout=180 + wait_for_device, metadata=self.client._metadata())
        self._attaches.add(call)
        try:
            try:
                response = await _await_rpc(call, self._attach_stopped)
            except grpc.aio.AioRpcError as error:
                raise _map_rpc_error(error, serial if isinstance(serial, str) else None) from error
        except BaseException as error:
            if not _definitive_attach_rejection(error):
                await _finish(self._start_close(), error)
            raise
        finally:
            self._attaches.discard(call)
        try:
            self._ensure_usable()
        except BaseException as error:
            await _finish(self._start_close(), error)
            raise
        device = AsyncDevice(self, response, timeouts, evidence)
        self._devices.add(device)
        primary = None
        try:
            yield device
        except BaseException as error:
            primary = error
            raise
        finally:
            try:
                detail = await device.detach()
                if detail:
                    raise TapError(f"device {device.serial} was quarantined during detach: {detail}")
            except BaseException as error:
                if primary is None:
                    raise
                _record_cleanup(primary, error)

    def _attach_stopped(self) -> TapError:
        if self.broken is not None:
            return TapError(f"Attach stopped: {self.broken}")
        return TapError(f"Attach stopped on connection {self.id}")

    def _start_close(self) -> asyncio.Task[None]:
        if self._close_task is None:
            self._close_task = asyncio.create_task(self._close())
            for call in self._attaches:
                call.cancel()
            for device in self._devices:
                device._stop()
        return self._close_task

    async def _close(self) -> None:
        # A concurrently started Detach can remove an attachment from the daemon's
        # registry before releasing its lease. Join it as well as disconnecting the rest.
        detaches = [device._detach_task for device in self._devices if device._detach_task is not None]
        failure: BaseException | None = None
        try:
            for cleanup in (_close_all(detaches), self._disconnect(), self._join_observer()):
                try:
                    await cleanup
                except BaseException as error:
                    if failure is None:
                        failure = error
                    else:
                        _record_cleanup(failure, error)
        finally:
            self.client._connections.discard(self)
            self._devices.clear()
        if failure is not None:
            raise failure

    async def _join_observer(self) -> None:
        if self._observe_call is not None:
            self._observe_call.cancel()
        if self._observer is not None:
            done, _ = await asyncio.wait((self._observer,), timeout=_LOCAL_CLOSE_TIMEOUT)
            if not done:
                self._observer.cancel()
                raise TapError(f"connection {self.id}: timed out joining liveness reader")
            self._observer.result()

    async def _disconnect(self) -> None:
        response = await self.client._unary(
            self.client._connection_stub.Disconnect, pb.DisconnectRequest(client_connection_id=self.id),
            timeout=_DISCONNECT_TIMEOUT,
        )
        if response.cleanup_issues:
            issues = ", ".join(f"{serial}: {detail}" for serial, detail in sorted(response.cleanup_issues.items()))
            raise TapError(f"connection {self.id} cleanup failed: {issues}")

    async def aclose(self) -> None:
        self.client._check_loop()
        await _finish(self._start_close())
