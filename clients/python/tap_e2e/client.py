"""Talking to the Tap host server: discovery, the ``TapClient`` channel and this process's
``TapConnection``.

Discovery order: ``TAP_SERVER=host:port`` → ``<state dir>/epoch-<N>/daemon.json`` written by a
running daemon of this client's API epoch N (state dir = ``TAP_STATE_DIR`` or ``~/.tap``). Every
RPC carries the daemon's bearer token (``authorization: Bearer <token>``): read from
``daemon.json``, or from ``TAP_TOKEN`` when the address is explicit. The client never starts the
daemon: ``tap start`` (or :func:`start_daemon`) does, and like the ADB server it stays up until
``tap stop`` / :func:`stop_daemon`.
"""
# pyright: reportAttributeAccessIssue=false

from __future__ import annotations

import collections
import contextlib
import importlib
import os
import pathlib
import re
import shutil
import subprocess
import threading
import uuid
from collections.abc import Callable, Generator, Iterator, Sequence
from dataclasses import dataclass
from typing import TYPE_CHECKING, Literal

import grpc

from . import _gen as pb
from . import _proto
from ._gen import (
    app_pb2_grpc,
    app_data_pb2_grpc,
    device_data_pb2_grpc,
    device_log_pb2_grpc,
    client_connection_pb2_grpc,
    device_pb2_grpc,
    evidence_pb2_grpc,
    history_pb2_grpc,
    test_pb2_grpc,
    watch_pb2_grpc,
)
from ._async_cleanup import _record_cleanup
from ._discovery import epoch_mismatch, no_server_message, read_descriptor, server_directory
from ._source import HEADER as SOURCE_HEADER, SourceRoot
from ._gen.engine_version import API_COMPATIBILITY, ENGINE_VERSION
from .errors import (
    AppLifecycleError,
    AppDataError,
    DeviceBusyError,
    DeviceQuarantinedError,
    ServerError,
    TapError,
    WaitTimeoutError,
)
from .emulator import EmulatorLaunch
from .steps import current_step
from .models import (
    ConnectionEntry,
    DeviceEntry,
    DeviceState,
    UnquarantineResult,
    EventLog,
    FailureReason,
    ServerInfo,
)

if TYPE_CHECKING:
    # typing.Self is 3.11+; the annotation is never evaluated at runtime (PEP 563).
    from typing_extensions import Self

    from .analysis import Analysis
    from .device import Device, Timeouts
    from .evidence import EvidenceInfo, EvidencePolicy, ScreenEvidence
    from .history import History


def state_dir() -> pathlib.Path:
    """``TAP_STATE_DIR`` or ``~/.tap``: the root that every server's state lives under. Servers of
    different API epochs each keep their ``daemon.json`` in their own directory inside it."""
    return pathlib.Path(os.environ.get("TAP_STATE_DIR") or pathlib.Path.home() / ".tap")


@dataclass(frozen=True)
class Endpoint:
    """Where a server listens and the bearer token its RPCs need (None: send no token)."""

    address: str
    token: str | None = None


@dataclass(frozen=True)
class _CallDetails(grpc.ClientCallDetails):
    method: str
    timeout: float | None
    metadata: tuple[tuple[str, str | bytes], ...] | None
    credentials: grpc.CallCredentials | None
    wait_for_ready: bool | None
    compression: grpc.Compression | None


class _CallHeaders(
    grpc.UnaryUnaryClientInterceptor,
    grpc.UnaryStreamClientInterceptor,
    grpc.StreamUnaryClientInterceptor,
    grpc.StreamStreamClientInterceptor,
):
    """Adds ``authorization: Bearer <token>`` (when there is a token) and, inside ``step()``,
    ``tap-step: <id>`` to every call: unary, server-streaming (Observe), client-streaming (Install)
    and both (InjectMicrophone). With a ``source_root`` also the project lines that made the call."""

    def __init__(self, token: str | None, step_id: str | None = None):
        self._headers = (("authorization", f"Bearer {token}"),) if token else ()
        self._step_id = step_id
        self.source_root: SourceRoot | None = None

    def _details(self, details: grpc.ClientCallDetails) -> _CallDetails:
        current = current_step() or self._step_id
        metadata = (
            *(details.metadata or ()), *self._headers, *((("tap-step", current),) if current else ()), *self._made_by()
        )
        return _CallDetails(
            details.method,
            details.timeout,
            metadata,
            details.credentials,
            getattr(details, "wait_for_ready", None),
            getattr(details, "compression", None),
        )

    def _made_by(self) -> tuple[tuple[str, bytes], ...]:
        frames = self.source_root.stack() if self.source_root is not None else []
        return ((SOURCE_HEADER, pb.SourceStack(frames=frames).SerializeToString()),) if frames else ()

    def intercept_unary_unary(self, continuation, client_call_details, request):
        return continuation(self._details(client_call_details), request)

    def intercept_unary_stream(self, continuation, client_call_details, request):
        return continuation(self._details(client_call_details), request)

    def intercept_stream_unary(self, continuation, client_call_details, request_iterator):
        return continuation(self._details(client_call_details), request_iterator)

    def intercept_stream_stream(self, continuation, client_call_details, request_iterator):
        return continuation(self._details(client_call_details), request_iterator)


def _channel(endpoint: Endpoint, options: list | None = None, headers: _CallHeaders | None = None) -> grpc.Channel:
    channel = grpc.insecure_channel(endpoint.address, options=options or [])
    return grpc.intercept_channel(channel, headers or _CallHeaders(endpoint.token))


def _alive(endpoint: Endpoint, timeout: float = 2.0) -> bool:
    channel = _channel(endpoint)
    try:
        client_connection_pb2_grpc.ClientConnectionServiceStub(channel).Info(
            pb.InfoRequest(), timeout=timeout
        )
        return True
    except grpc.RpcError:
        return False
    finally:
        channel.close()


def find_binary() -> str | None:
    """The ``tap`` executable: ``TAP_BIN``, the installed ``tap-daemon`` package's, or ``tap`` on PATH."""
    return os.environ.get("TAP_BIN") or _packaged_binary() or shutil.which("tap")


def _packaged_binary() -> str | None:
    try:
        return importlib.import_module("tap_daemon").binary()
    except ImportError:
        return None


def _descriptor_endpoint(descriptor: dict) -> Endpoint:
    token = descriptor.get("token")
    return Endpoint(
        f"127.0.0.1:{descriptor['port']}", token if isinstance(token, str) and token else None
    )


def _no_server_error(root: pathlib.Path) -> TapError:
    return TapError(
        no_server_message(root, lambda descriptor: _alive(_descriptor_endpoint(descriptor), 0.5))
    )


def running_endpoint(directory: pathlib.Path | None = None) -> Endpoint | None:
    """Address and token of this client's server in the state dir ``directory``, if it answers
    ``Info``."""
    descriptor = read_descriptor(server_directory(directory or state_dir()))
    if not descriptor:
        return None
    endpoint = _descriptor_endpoint(descriptor)
    return endpoint if _alive(endpoint) else None


def running_server(directory: pathlib.Path | None = None) -> str | None:
    """Address of this client's server in the state dir ``directory``, if it answers ``Info``."""
    endpoint = running_endpoint(directory)
    return endpoint.address if endpoint else None


def resolve_endpoint(address: str | None = None, token: str | None = None) -> Endpoint:
    """The server to use and its token. An explicit ``address`` (or ``TAP_SERVER``) takes its
    token from ``token`` or ``TAP_TOKEN``; otherwise both come from the ``daemon.json`` of a live
    server of this client's API epoch. Never starts a server."""
    explicit = address or os.environ.get("TAP_SERVER")
    if explicit:
        return Endpoint(explicit, token or os.environ.get("TAP_TOKEN") or None)
    directory = state_dir()
    endpoint = running_endpoint(directory)
    if endpoint is None:
        raise _no_server_error(directory)
    return endpoint


def resolve_address() -> str:
    """Address of a server to use: ``TAP_SERVER``, else a live ``daemon.json``; never starts one."""
    return resolve_endpoint().address


@dataclass(frozen=True)
class DaemonStartResult:
    """``address`` of the server; ``started`` is False when it was already running."""

    address: str
    started: bool


def _tap(binary: str | None, args: list[str], timeout: float) -> str:
    executable = binary or find_binary()
    if executable is None:
        raise TapError("no `tap` executable found (install tap-daemon, set TAP_BIN or add it to PATH)")
    try:
        result = subprocess.run(
            [executable, *args],
            stdin=subprocess.DEVNULL,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            timeout=timeout,
            check=False,
        )
    except subprocess.TimeoutExpired as error:
        raise TapError(
            f"`tap {args[0]}` did not finish within {timeout}s: {error.output}"
        ) from error
    if result.returncode != 0:
        raise TapError(
            f"`tap {args[0]}` failed (exit {result.returncode}): {result.stdout.strip()}"
        )
    return result.stdout


def start_daemon(
    binary: str | None = None,
    directory: pathlib.Path | None = None,
    adb: str | None = None,
    timeout: float = 45.0,
) -> DaemonStartResult:
    """``tap start``: starts the daemon in the background unless one is already running in the
    state dir. The executable picks the port, detaches the process and waits for ``Info`` to
    answer; nothing is parsed from the daemon process itself."""
    args = ["start", "--state-dir", str(directory or state_dir())]
    if adb:
        args += ["--adb", adb]
    output = _tap(binary, args, timeout)
    match = re.search(r"^(started|running) (\S+)", output, re.MULTILINE)
    if not match:
        raise TapError(f"unexpected `tap start` output: {output}")
    return DaemonStartResult(match.group(2), started=match.group(1) == "started")


def stop_daemon(
    binary: str | None = None,
    directory: pathlib.Path | None = None,
    timeout: float = 45.0,
) -> None:
    """``tap stop``: stops the daemon recorded in the state dir; a no-op when none is running.
    ``tap stop`` itself waits up to 35 s for the daemon to close its sessions."""
    _tap(binary, ["stop", "--state-dir", str(directory or state_dir())], timeout)


# The binary trailer carrying a serialized ``tap.v1.Failure`` on every non-OK daemon status.
FAILURE_TRAILER = "tap-failure-bin"


def _failure(error: grpc.RpcError) -> pb.Failure:
    """The ``tap-failure-bin`` trailer of ``error``; an empty ``Failure`` (reason UNSPECIFIED)
    when the status did not come from the daemon (a proxy, a transport failure, a cancel)."""
    trailers = error.trailing_metadata() if hasattr(error, "trailing_metadata") else None
    for trailer in trailers or ():
        # RpcError's stubs expose key/value attributes; Call implementations also
        # return ordinary metadata tuples. Accept both without casting away the type.
        if isinstance(trailer, tuple):
            key, value = trailer
        else:
            key, value = trailer.key, trailer.value
        if key == FAILURE_TRAILER and isinstance(value, bytes):
            return pb.Failure.FromString(value)
    return pb.Failure()


def _map_rpc_error(error: grpc.RpcError, serial: str | None = None) -> TapError:
    """Switches on the daemon's failure reason; the status message is carried for humans only."""
    failure = _failure(error)
    mapped = _mapped(error, failure, serial)
    mapped.outcome = _proto.call_outcome(failure.outcome)
    return mapped


def _mapped(error: grpc.RpcError, failure: pb.Failure, serial: str | None) -> TapError:
    code = error.code()
    details = error.details() or ""
    reason = _proto.failure_reason(failure.reason)
    failed_serial = failure.serial or serial or "?"
    if reason is FailureReason.UNAUTHENTICATED:
        return ServerError(
            code.name,
            "wrong or missing daemon token (read from the running server's daemon.json, or "
            f"TAP_TOKEN with an explicit TAP_SERVER): {details}",
            reason,
        )
    if reason is FailureReason.NOT_OWNER:
        return ServerError(
            code.name,
            f"device {failed_serial} is attached by another client connection; only the "
            f"connection that attached it may use or detach it: {details}",
            reason,
        )
    if reason is FailureReason.HOST_WAIT_TIMEOUT:
        return WaitTimeoutError(
            details, failed_serial, failure.waited_ms,
            evidence_id=failure.evidence_id if failure.HasField("evidence_id") else None,
        )
    if reason is FailureReason.DEVICE_BUSY:
        return DeviceBusyError(details)
    if reason is FailureReason.DEVICE_QUARANTINED:
        return DeviceQuarantinedError(failed_serial, details)
    if reason is FailureReason.APP_LIFECYCLE:
        return AppLifecycleError(details)
    if reason is FailureReason.APP_DATA:
        return AppDataError(failure.detail, failed_serial, details)
    return ServerError(code.name, details, reason)


@contextlib.contextmanager
def mapped_errors(serial: str | None = None) -> Iterator[None]:
    """Maps a ``grpc.RpcError`` raised inside the block to a ``TapError``, chained to it."""
    try:
        yield
    except grpc.RpcError as error:
        raise _map_rpc_error(error, serial) from error


# How long ``connect`` waits for the server to acknowledge the liveness stream.
FIRST_EVENT_TIMEOUT = 30.0
# Liveness-stream messages kept for diagnostics (older ones are dropped).
MAX_EVENTS = 200


_VERSION_NUMBERS = re.compile(r"^(\d+)\.(\d+)\.(\d+)")


def server_incompatibility(daemon_version: str, engine_version: str = ENGINE_VERSION) -> str | None:
    """Why a server reporting ``daemon_version`` cannot serve a client whose stubs come from
    ``engine_version``, or ``None`` when it can. Within one API epoch, ``tap.v1`` only gains
    fields and calls, so a
    server at least as new understands every request; an older one would silently ignore new
    fields or answer ``UNIMPLEMENTED`` mid-test. A version that is not ``major.minor.patch`` (a
    development or test server) is not checked."""
    server = _VERSION_NUMBERS.match(daemon_version)
    client = _VERSION_NUMBERS.match(engine_version)
    if not server or not client:
        return None
    if tuple(map(int, server.groups())) >= tuple(map(int, client.groups())):
        return None
    return (
        f"the tap server is version {daemon_version}, older than the engine {engine_version} this "
        "client was built against; upgrade the server (run `tap start` with the newer `tap`; it "
        f"replaces an idle older server) or use a client built for engine {daemon_version}"
    )


class TapClient:
    """One gRPC channel to a host server. Cheap to create; share one per process.

    :meth:`create` is the usual entry point: it resolves the endpoint (see
    :func:`resolve_endpoint`) and, when discovering from ``daemon.json``, checks that the
    server answers ``Info``. The constructor takes an already-resolved :class:`Endpoint` and
    does no I/O. Pass ``step_id`` to tag calls made outside an explicit ``step()`` scope,
    including calls from worker threads. Use it as a context manager, or call :meth:`close` when done.
    """

    def __init__(self, endpoint: Endpoint, *, step_id: str | None = None):
        self.endpoint: Endpoint = endpoint
        """The server address and bearer token this client uses."""
        self.address: str = endpoint.address
        """The server's ``host:port``."""
        self._headers = _CallHeaders(endpoint.token, step_id)
        self.channel = _channel(
            endpoint, options=[("grpc.max_receive_message_length", 64 * 1024 * 1024)], headers=self._headers
        )
        self.client_connections = client_connection_pb2_grpc.ClientConnectionServiceStub(
            self.channel
        )
        self.device_stub = device_pb2_grpc.DeviceServiceStub(self.channel)
        from ._gen.android_system_pb2_grpc import AndroidSystemServiceStub

        self._android_stub = AndroidSystemServiceStub(self.channel)
        self._data_stub = device_data_pb2_grpc.DeviceDataServiceStub(self.channel)
        self.apps = app_pb2_grpc.AppServiceStub(self.channel)
        self.app_data = app_data_pb2_grpc.AppDataServiceStub(self.channel)
        self.device_log = device_log_pb2_grpc.DeviceLogServiceStub(self.channel)
        self.history_stub = history_pb2_grpc.HistoryServiceStub(self.channel)
        self.evidence_stub = evidence_pb2_grpc.EvidenceServiceStub(self.channel)
        self.watch_stub = watch_pb2_grpc.WatchServiceStub(self.channel)
        self._tests = test_pb2_grpc.TestServiceStub(self.channel)
        self._version_checked = False

    @classmethod
    def create(cls, address: str | None = None, token: str | None = None) -> TapClient:
        """A client for ``address`` (token: ``token`` or ``TAP_TOKEN``), or for ``TAP_SERVER``,
        or for the live server of this API epoch in the state dir. Raises ``TapError`` telling you
        to run ``tap start`` when none is running. Never starts a server."""
        return cls(resolve_endpoint(address, token))

    def info(self) -> ServerInfo:
        """Daemon version and pid, protocol version, ADB executable, state dir, whether the
        daemon carries a driver to install (``driver_available``) and its default timeouts."""
        with mapped_errors():
            return _proto.server_info(self.client_connections.Info(pb.InfoRequest(), timeout=10))

    def _check_server_version(self) -> None:
        """Reject a missing/different API epoch or an older server; once per client."""
        if self._version_checked:
            return
        server = self.info()
        reason = (
            None if server.api_compatibility == API_COMPATIBILITY
            else epoch_mismatch(server.api_compatibility)
        ) or server_incompatibility(server.daemon_version)
        if reason:
            raise TapError(reason)
        self._version_checked = True

    @property
    def history(self) -> History:
        """The server's history: every connection's calls, the crashes and ANRs on its devices
        and those devices' logs, kept after detach and restart."""
        from .history import History
        return History(self)

    def evidence(self, source: str | EvidenceInfo | BaseException, timeout: float = 20.0) -> ScreenEvidence:
        """The screen captured around a command, by evidence id, by the error that carries one
        (``CommandError``, ``WaitTimeoutError``, or an error one of them caused) or by a history
        entry's ``HistoryEntry.evidence``. Waits for a capture that is still running. The server
        keeps a connection's newest 16 captures, at most 16 MiB, until the connection ends, and
        those of an attachment that records its inputs (``EvidencePolicy.before_input``) as long
        as its history; after that ``ServerError`` with ``FailureReason.UNKNOWN_EVIDENCE``."""
        from .evidence import ScreenEvidence, evidence_id_of  # circular import at module load

        request = pb.GetEvidenceRequest(evidence_id=evidence_id_of(source))
        with mapped_errors():
            return ScreenEvidence(self.evidence_stub.GetEvidence(request, timeout=timeout))

    def list_avds(self) -> list[str]:
        """List pre-provisioned Android Virtual Devices on the daemon host."""
        with mapped_errors():
            return list(self.device_stub.ListAvds(pb.ListAvdsRequest(), timeout=10).names)

    def devices(self) -> list[DeviceEntry]:
        """Every device ADB lists, with its state (``FREE``, ``LEASED``, ``QUARANTINED``,
        ``OFFLINE``, ``UNAUTHORIZED``); only ``FREE`` and ``LEASED`` devices can be attached."""
        with mapped_errors():
            return [
                _proto.device_entry(entry)
                for entry in self.device_stub.ListDevices(pb.ListDevicesRequest(), timeout=30).devices
            ]

    def unquarantine(self, serial: str) -> UnquarantineResult:
        """Puts a quarantined device back in service, once a person (or an agent acting for one)
        has checked it, possibly by attaching it with ``inspect_quarantined``. The server retries
        the cleanup the session could not prove (stops the driver, removes Tap's port forwards,
        writes back the saved settings), then lifts the quarantine whatever the retry managed:
        ``UnquarantineResult.remaining`` says what is still off. Raises ``DeviceBusyError`` while
        another session holds the device. An operator call, not for tests or fixtures: quarantine
        is what keeps tests off a device in an unknown state."""
        with mapped_errors(serial):
            response = self.device_stub.Unquarantine(pb.UnquarantineRequest(serial=serial), timeout=120)
        return UnquarantineResult(
            was_quarantined=response.was_quarantined,
            quarantine_reason=response.quarantine_reason,
            cleaned=list(response.cleaned),
            remaining=list(response.remaining),
        )

    def connect(
        self,
        name: str,
        first_event_timeout: float = FIRST_EVENT_TIMEOUT,
        *,
        hold: float | None = None,
    ) -> TapConnection:
        """Open a ``TapConnection`` named ``name``.

        By default the connection is *observed*: its liveness stream is established before this
        returns (the server's first event, ``observing``, is awaited for up to
        ``first_event_timeout`` seconds, else ``TapError`` and the new id is disconnected), so
        every later ``attach_device`` belongs to a live connection: if this process dies, the
        server detaches every device the connection owns. A later ``closing`` event (the daemon
        reaped the connection or is shutting down) makes it unusable with the daemon's reason.

        With ``hold`` (seconds, 1 to 86400) the connection is *held* instead: it has no liveness
        stream and outlives this process, so a later process can pick it up with :meth:`resume`.
        Every call naming it restarts its idle clock; it ends after ``hold`` seconds without one,
        on ``close`` from any process, or when the daemon stops. Its name must be unique among
        held connections (else ``ServerError``, reason ``DAEMON_PRECONDITION``). Tests should
        keep the default: a crashed test run would otherwise hold its devices until the timeout.
        ``hold`` is experimental (the agent surface): it may change in any release.

        The first connect or resume of a client also checks the server's version: a server older
        than the engine this client was built against raises ``TapError`` naming both versions.

        Use the result as a context manager, or call ``close`` when done.
        """
        self._check_server_version()
        request = pb.ConnectRequest(name=name)
        if hold is not None:
            request.hold.idle_timeout_ms = int(hold * 1000)
        with mapped_errors():
            client_connection_id = self.client_connections.Connect(
                request, timeout=10
            ).client_connection_id
        connection = TapConnection(self, client_connection_id, name=name, hold=hold)
        if hold is None:
            connection._observe(first_event_timeout)
        return connection

    def connections(self) -> list[ConnectionEntry]:
        """Every live client connection, held or observed, with the devices attached to it."""
        with mapped_errors():
            return [
                _proto.connection_entry(entry)
                for entry in self.client_connections.ListConnections(
                    pb.ListConnectionsRequest(), timeout=10
                ).connections
            ]

    def resume(self, name: str) -> TapConnection:
        """The held connection named ``name`` (see ``connect(..., hold=...)``), for this process
        to use; ``attached_devices()`` returns its devices. Raises ``TapError`` when no held
        connection has that name (it was closed, or it expired).

        Experimental: not covered by the compatibility promise; it may change in any release."""
        self._check_server_version()
        entry = next((c for c in self.connections() if c.hold is not None and c.name == name), None)
        if entry is None:
            raise TapError(f"no held connection named {name!r} (closed, or idle past its timeout)")
        return TapConnection(self, entry.id, name=entry.name, hold=entry.hold)

    def open_video(self, serial: str, *, timeout: float | None = None):
        """Open the raw gRPC video iterator. Call cancel() to interrupt a pending read."""
        return self.watch_stub.WatchVideo(pb.WatchVideoRequest(serial=serial), timeout=timeout)

    def watch_video(self, serial: str, *, timeout: float | None = None) -> Generator[pb.WatchVideoResponse, None, None]:
        """Yield original H.264 headers and packets, including clocks and timestamps.

        No device attachment is needed. Close the iterator to cancel the subscription.
        """
        call = self.open_video(serial, timeout=timeout)
        try:
            with mapped_errors():
                yield from call
        finally:
            call.cancel()

    def close(self) -> None:
        """Closes the channel. Close every ``TapConnection`` first."""
        self.channel.close()

    def __enter__(self) -> Self:
        return self

    def __exit__(self, *exc) -> None:
        self.close()


class TapConnection:
    """An identity at the server that owns attached devices, returned by ``TapClient.connect``.

    An observed connection (the default) has its liveness stream already running on a
    background thread. If this process dies, the server detaches every device owned by the
    connection. If the stream ends unexpectedly (server restart, network loss) or the daemon
    sends ``closing``, the connection becomes unusable: ``attach_device`` and every call on its
    devices raise ``TapError`` (``broken`` holds the cause).

    A held connection (``hold`` is its idle timeout in seconds) has no stream: it lives in the
    daemon until ``close``, its idle timeout, or daemon shutdown, and other processes reach it
    with ``TapClient.resume``. Dropping the object without ``close`` leaves it for them."""

    def __init__(
        self,
        client: TapClient,
        client_connection_id: str,
        name: str | None = None,
        hold: float | None = None,
    ):
        self.client: TapClient = client
        """The client this connection was opened on."""
        self.id: str = client_connection_id
        """The server's id for this connection."""
        self.name: str | None = name
        """The name given to ``connect``, shown by ``tap status``."""
        self.hold: float | None = hold
        """For a held connection, the idle timeout in seconds after which the server ends it;
        ``None`` for an ordinary one that ends with this process (experimental)."""
        self._stream = None
        self._events: collections.deque[str] = collections.deque(maxlen=MAX_EVENTS)
        self._closing = False
        self._closed = False
        self._broken: TapError | None = None
        self.on_event: Callable[[str], None] | None = None

    def _observe(self, first_event_timeout: float) -> None:
        stream = self.client.client_connections.Observe(
            pb.ObserveRequest(client_connection_id=self.id)
        )
        self._stream = stream
        first = threading.Event()

        def pump() -> None:
            ended: TapError | None = None
            try:
                for event in stream:
                    kind = event.WhichOneof("event")
                    if kind == "heartbeat":
                        continue  # idle traffic; not recorded
                    if kind == "closing":
                        described = f"closing: {event.closing.reason}"
                        ended = TapError(
                            f"daemon closed client connection {self.id}: {event.closing.reason}"
                        )
                    else:
                        described = kind or "unknown"
                    self._events.append(described)
                    callback = self.on_event
                    if callback is not None:
                        with contextlib.suppress(Exception):
                            callback(described)
                    if ended is not None:
                        break
                    first.set()
                if ended is None:
                    ended = TapError(f"connection {self.id} liveness stream ended unexpectedly")
            except grpc.RpcError as error:
                ended = TapError(f"connection {self.id} liveness stream failed: {error}")
                ended.__cause__ = error
            if not self._closing:
                self._broken = ended
            first.set()

        threading.Thread(
            target=pump, name=f"tap-connection-{self.id[:8]}", daemon=True
        ).start()
        if first.wait(first_event_timeout) and self._broken is None and self._events:
            return
        failure = self._broken or TapError(
            f"connection {self.id}: no liveness event within {first_event_timeout:g}s"
        )
        # Release the id the server just opened; the setup failure stays primary.
        with contextlib.suppress(Exception):
            self.close()
        raise failure

    @property
    def analysis(self) -> Analysis:
        """Server-side analysis of system traces, method traces and heap dumps on this machine
        (Trace Processor and Shark on the Tap server); performs no I/O itself."""
        from .analysis import Analysis
        return Analysis(self)

    @property
    def broken(self) -> TapError | None:
        """Why the liveness stream ended unexpectedly, or None while it is healthy."""
        return self._broken

    @property
    def usable(self) -> bool:
        """True while the connection can attach devices: not closed and its stream is alive."""
        return not self._closed and not self._closing and self._broken is None

    def ensure_usable(self, operation: str) -> None:
        """Raises ``TapError`` when the connection is closed or its liveness stream ended."""
        if self._closed or self._closing:
            raise TapError(f"connection {self.id} is closed; {operation} rejected")
        broken = self._broken
        if broken is not None:
            raise TapError(f"{broken}; {operation} rejected") from broken

    def start_emulator(
        self,
        avd_name: str,
        console_port: int,
        *,
        headless: bool = False,
        no_snapshot: bool = False,
        launch_id: str | None = None,
    ) -> EmulatorLaunch:
        """Start the named AVD. Supply a UUID to recover the handle if the response is lost."""
        self.ensure_usable("start_emulator")
        with mapped_errors():
            result = self.client.device_stub.StartEmulator(pb.StartEmulatorRequest(
                client_connection_id=self.id, avd_name=avd_name, console_port=console_port,
                launch_id=launch_id if launch_id is not None else str(uuid.uuid4()),
                headless=headless, no_snapshot=no_snapshot,
            ), timeout=20)
        return EmulatorLaunch(result.launch_id, result.serial)

    def wait_emulator_ready(self, launch_id: str, *, timeout: float) -> str:
        """Wait for Android and its package manager. A timeout leaves the process running."""
        self.ensure_usable("wait_emulator_ready")
        if not 0.001 <= timeout <= 600:
            raise ValueError("timeout must be in 0.001..600 seconds")
        with mapped_errors():
            return self.client.device_stub.WaitEmulatorReady(pb.WaitEmulatorReadyRequest(
                client_connection_id=self.id, launch_id=launch_id, timeout_ms=int(timeout * 1000),
            ), timeout=timeout + 10).serial

    def stop_emulator(self, launch_id: str) -> None:
        """Stop the process started by this launch ID. Detach the device first."""
        self.ensure_usable("stop_emulator")
        with mapped_errors():
            self.client.device_stub.StopEmulator(
                pb.StopEmulatorRequest(client_connection_id=self.id, launch_id=launch_id), timeout=25,
            )

    def available_serials(self) -> list[str]:
        """Serials a test can use, from ``TapClient.devices``: online and not quarantined, free
        ones first, then ones another session holds (``attach_device`` then waits for them when
        ``wait_for_device`` is set), then quarantined ones that attaching retries
        (``DeviceEntry.retry_on_attach``). Exclusive use is enforced by the session itself, so
        there is nothing to acquire beforehand."""
        return [serial for group in self._serials_by_use() for serial in group]

    def _serials_by_use(self) -> tuple[list[str], list[str], list[str]]:
        """``available_serials`` in its three groups: free, held by another session, and
        quarantined ones that attaching retries."""
        devices = self.client.devices()
        free, held = ([d.serial for d in devices if d.state is state] for state in (DeviceState.FREE, DeviceState.LEASED))
        usable = {*free, *held}
        return free, held, [d.serial for d in devices if d.retry_on_attach and d.serial not in usable]

    def attach_device(
        self,
        serial: str | Sequence[str],
        *,
        timeouts: Timeouts | None = None,
        skip_driver_install: bool = False,
        wait_for_device: float = 0,
        inspect_quarantined: bool = False,
        capture_logs: bool = True,
        driver_start: Literal["auto", "cold"] = "auto",
        evidence: EvidencePolicy | None = None,
        learn: bool = True,
    ) -> Device:
        """Attach ``serial`` with a fresh session, checking/installing the driver unless
        ``skip_driver_install`` is set. ``timeouts`` are this device's defaults;
        ``wait_for_device`` > 0 waits that many seconds for another session to release it.
        Given several serials it attaches the first that is free, in their order, or while waiting the
        one that comes free first; it passes over quarantined ones. ``Device.serial`` says which it was.
        ``capture_logs=False`` turns the device log off (``Device.logs``): the server then runs
        no ``logcat`` for this attachment, and failure artifacts hold what the device's own ring
        buffer still has.
        ``driver_start="auto"`` allows verified instrumentation reuse when the daemon enables
        it; ``"cold"`` forces fresh instrumentation and stops it on detach. Both create fresh
        generations and restore state between attachments. This is independent of installation.
        ``evidence`` says what the server captures around this device's commands; by default the
        structured screen and a picture of every command that fails (``Device.evidence``).
        ``EvidencePolicy(before_input=True)`` also keeps the screen around every input in history.
        ``learn=False`` keeps what is done here out of the saved maps of the apps the server learns
        (``Device.learned_packages``), for a run that would only bring junk into them.
        Raises ``TapError`` without an RPC once the connection is closed or broken.

        ``inspect_quarantined`` attaches a quarantined device to inspect and fix it before
        ``TapClient.unquarantine`` (a person or an agent deciding whether it can go back into
        service): it works as usual, ``Device.quarantine_reason`` says why it is quarantined, and
        after ``detach`` it still is. Not for tests: a test should never run on a quarantined
        device."""
        from .device import Device  # circular import at module load

        self.ensure_usable("attach_device")
        return Device._attach_device(
            self,
            serial,
            timeouts=timeouts,
            skip_driver_install=skip_driver_install,
            wait_for_device=wait_for_device,
            inspect_quarantined=inspect_quarantined,
            capture_logs=capture_logs,
            driver_start=driver_start,
            evidence=evidence,
            learn=learn,
        )

    def attached_devices(self, timeouts: Timeouts | None = None) -> list[Device]:
        """The devices attached to this connection now, as ``Device`` objects — including ones
        another process attached to a held connection. Nothing is re-attached: each keeps its
        session and generation. ``timeouts`` are this process's defaults for them. Raises
        ``TapError`` when the connection no longer exists at the server."""
        from .device import Device, Timeouts  # circular import at module load

        self.ensure_usable("attached_devices")
        entry = next((c for c in self.client.connections() if c.id == self.id), None)
        if entry is None:
            raise TapError(f"connection {self.id} no longer exists at the server")
        return [Device._resume(self, d, timeouts or Timeouts()) for d in entry.attached_devices]

    def close(self) -> None:
        """Disconnects (the server detaches this connection's devices), then drops the liveness
        stream. For a held connection this ends it for every process. Raises ``TapError`` when the
        server could not leave a device clean; the connection is closed all the same. Idempotent:
        later calls do nothing."""
        if self._closed:
            return
        self._closing = True
        # Close explicitly before dropping the liveness stream, so the server records a client
        # request rather than a dropped stream.
        try:
            with mapped_errors():
                response = self.client.client_connections.Disconnect(
                    pb.DisconnectRequest(client_connection_id=self.id),
                    timeout=60,
                )
        finally:
            self._closed = True
            if self._stream is not None:
                self._stream.cancel()
                self._stream = None
        if response.cleanup_issues:
            issues = ", ".join(f"{serial}: {detail}" for serial, detail in sorted(response.cleanup_issues.items()))
            raise TapError(f"connection {self.id} is closed, but its cleanup failed: {issues}")

    def event_log(self, after_seq: int = 0, *, timeout: float = 10) -> EventLog:
        """The device calls this connection made, as the server logged them: every command
        except the diagnostic ``device_info`` / ``dump_hierarchy``, and the app calls that change
        the device (install, uninstall, force-stop, clear-data, grant, launch, cold launch).
        Only events with ``seq > after_seq``. A selector appears as sent, so a snapshot ref shows
        as the selector it named. The log is data, for turning a session into a test in any
        language; nothing renders code from it. Typed text is recorded verbatim, passwords
        included. ``timeout`` is the RPC budget in seconds.

        Experimental: not covered by the compatibility promise; it may change in any release."""
        with mapped_errors():
            return _proto.event_log(
                self.client.client_connections.Events(
                    pb.EventsRequest(client_connection_id=self.id, after_seq=after_seq), timeout=timeout
                )
            )

    @property
    def events(self) -> list[str]:
        """The most recent liveness-stream events (at most ``MAX_EVENTS``), oldest first:
        ``observing`` and ``closing: <reason>``; heartbeats are not recorded."""
        return list(self._events)

    def __enter__(self) -> Self:
        return self

    def __exit__(self, kind: object, error: BaseException | None, traceback: object) -> None:
        # Never lost: a close failure is raised, or noted on the block's own failure, which wins.
        try:
            self.close()
        except TapError as cleanup:
            if error is None:
                raise
            _record_cleanup(error, cleanup)
