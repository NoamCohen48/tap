"""Local, asynchronous access to a debug app's Tap Bounds SDK.

The capture owns a marker in the app's private directory. Offsets are byte offsets
into the unchanged JSON Lines trace; clients can save, tail or decode it themselves.
Video is independently available through the daemon's WatchVideo RPC.
"""

from __future__ import annotations

import asyncio
import contextlib
import json
import re
import shlex
import time
import uuid
from collections.abc import AsyncIterator, Awaitable
from dataclasses import dataclass
from typing import TYPE_CHECKING, Any, TypeVar

if TYPE_CHECKING:
    from typing_extensions import Self

_T = TypeVar("_T")
_CAPTURE_ID = re.compile(r"[0-9a-f]{32}")
MAX_TRACE_BYTES = 64 * 1024 * 1024
_DIRECTORY = "files/tap-bounds"
_PACKAGE = re.compile(r"[a-zA-Z][a-zA-Z0-9_]*(?:\.[a-zA-Z][a-zA-Z0-9_]*)+")


class _Adb:
    def __init__(self, executable: str, serial: str, package: str) -> None:
        self.command = (executable, "-s", serial)
        self.package = package
        self.user = ""

    async def exec(self, *args: str) -> bytes:
        process = await asyncio.create_subprocess_exec(
            *self.command,
            *args,
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.PIPE,
        )
        try:
            stdout, stderr = await asyncio.wait_for(process.communicate(), 20)
        except BaseException as error:
            if process.returncode is None:
                with contextlib.suppress(ProcessLookupError):
                    process.kill()
            await process.wait()
            if isinstance(error, asyncio.TimeoutError):
                raise TimeoutError("ADB command timed out") from error
            raise
        if process.returncode:
            message = stderr or stdout
            raise RuntimeError(
                message.decode(errors="replace").strip() or "ADB command failed"
            )
        return stdout

    async def open(self) -> None:
        self.user = (
            (await self.exec("shell", "am", "get-current-user")).decode().strip()
        )
        if not self.user.isascii() or not self.user.isdecimal():
            raise RuntimeError("ADB did not report the current Android user")

    async def private(self, script: str) -> bytes:
        command = shlex.join(
            ("run-as", self.package, "--user", self.user, "sh", "-c", script)
        )
        return await self.exec("shell", "-T", command)

    async def clock(self) -> dict[str, int]:
        samples = []
        for _ in range(5):
            start = time.time_ns()
            device = int(await self.exec("shell", "date", "+%s%N"))
            end = time.time_ns()
            if end >= start and device > 10**17:
                samples.append((end - start, (start + end) // 2 - device))
        if not samples:
            raise RuntimeError("Could not measure the device's wall clock")
        rtt, offset = min(samples)
        return {"hostMinusDeviceNs": offset, "roundTripNs": rtt}


@dataclass(frozen=True)
class BoundsChunk:
    """Exact trace bytes and the offset for the next read.

    A chunk can end partway through a JSON record. An empty unfinished chunk means
    the producer has not flushed more data yet. EOF means the finalized file was drained.
    """

    data: bytes
    next_offset: int
    eof: bool


class BoundsCapture:
    """Start and stop one recording of an already-running SDK-enabled app over ADB.

    Use a context manager for ownership cleanup or call start() and stop() explicitly.
    Stop asks the app to finalize asynchronously. The trace stays readable until discard().
    Only one capture per app can hold the marker at a time.
    """

    def __init__(self, serial: str, package: str, *, adb: str = "adb") -> None:
        if not _PACKAGE.fullmatch(package):
            raise ValueError("package must be an Android application ID")
        self._adb = _Adb(adb, serial, package)
        self._id = uuid.uuid4().hex
        self._started = False
        self._discarded = False
        self._owns_marker = False
        self._lifecycle = asyncio.Lock()

    @property
    def id(self) -> str:
        """The immutable identifier used for this capture's marker and files."""
        if not _CAPTURE_ID.fullmatch(self._id):
            raise ValueError("Invalid bounds capture ID")
        return self._id

    async def start(self) -> None:
        async with self._lifecycle:
            if self._started:
                raise RuntimeError("Use a new BoundsCapture for each recording")
            await self._adb.open()
            if (
                await self._adb.private(f"test -d {_DIRECTORY} && printf ready || true")
                != b"ready"
            ):
                raise RuntimeError(
                    "Launch the debuggable app with tap-bounds-sdk installed first"
                )
            self._owns_marker = True
            try:
                await self._adb.private(
                    f"cd {_DIRECTORY} && set -C && printf %s {self.id} > capture"
                )
            except BaseException:
                with contextlib.suppress(RuntimeError, TimeoutError, OSError):
                    await self._release_marker()
                raise
            self._started = True

    async def wait_ready(self, *, timeout: float = 5) -> None:
        """Wait until the app has opened a trace for this capture."""
        self._require_trace()
        deadline = time.monotonic() + timeout
        while True:
            ready = await self._before(
                deadline,
                self._adb.private(
                    f"cd {_DIRECTORY} && "
                    f"if test -f {self.id}.partial || test -f {self.id}.jsonl; then printf ready; fi"
                ),
                "The app did not acknowledge the bounds capture",
            )
            if ready == b"ready":
                return
            await asyncio.sleep(min(0.05, max(0, deadline - time.monotonic())))

    async def stop(self, *, ready_timeout: float = 5) -> None:
        """Stop after the app acknowledges the capture, then request finalization."""
        async with self._lifecycle:
            if self._owns_marker:
                if self._started:
                    try:
                        await self.wait_ready(timeout=ready_timeout)
                    finally:
                        await self._release_marker()
                else:
                    await self._release_marker()

    def _require_trace(self) -> None:
        if not self._started:
            raise RuntimeError("Start the bounds capture before reading it")
        if self._discarded:
            raise RuntimeError("This bounds trace has been discarded")

    @staticmethod
    async def _before(deadline: float, operation: Awaitable[_T], message: str) -> _T:
        try:
            return await asyncio.wait_for(
                operation, max(0, deadline - time.monotonic())
            )
        except asyncio.TimeoutError as error:
            raise TimeoutError(message) from error

    async def _release_marker(self) -> None:
        if self._owns_marker:
            await self._adb.private(
                f'cd {_DIRECTORY} && if test "$(cat capture 2>/dev/null)" = {self.id}; then rm capture; fi'
            )
            self._owns_marker = False

    async def read(self, offset: int = 0, limit: int = 256 * 1024) -> BoundsChunk:
        """Read available bytes from the live or finalized trace without advancing shared state."""
        return await self._read(offset, limit, live=True)

    async def _read(self, offset: int, limit: int, *, live: bool) -> BoundsChunk:
        self._require_trace()
        if (
            not isinstance(offset, int)
            or offset < 0
            or not isinstance(limit, int)
            or not 0 < limit <= MAX_TRACE_BYTES
        ):
            raise ValueError(
                "offset must be nonnegative and limit must be between 1 byte and 64 MiB"
            )
        # Redirect the function itself so it emits its status byte only if the file opens.
        # Try the final name again if the writer renamed the file between the two opens.
        partial = (
            f"elif read_trace P <{self.id}.partial 2>/dev/null; then :; "
            if live
            else ""
        )
        raw = await self._adb.private(
            f"cd {_DIRECTORY} && {{ "
            f'read_trace() {{ printf %s "$1"; tail -c +{offset + 1} | head -c {limit + 1}; }}; '
            f"if read_trace F <{self.id}.jsonl 2>/dev/null; then :; "
            f"{partial}"
            f"elif read_trace F <{self.id}.jsonl 2>/dev/null; then :; fi; }}"
        )
        data = raw[1 : limit + 1]
        return BoundsChunk(
            data, offset + len(data), raw[:1] == b"F" and len(raw) <= limit + 1
        )

    async def collect(self, *, timeout: float = 5) -> bytes:
        """Wait for stop() to finalize the trace and return all its original bytes."""
        if self._owns_marker:
            raise RuntimeError("Stop the bounds capture before collecting the trace")
        deadline = time.monotonic() + timeout
        while True:
            chunk = await self._before(
                deadline,
                self._read(0, MAX_TRACE_BYTES, live=False),
                "The app did not finalize its bounds trace",
            )
            if chunk.eof:
                return chunk.data
            if chunk.data:
                raise RuntimeError("Bounds trace exceeded the 64 MiB limit")
            await asyncio.sleep(min(0.1, max(0, deadline - time.monotonic())))

    async def records(
        self, *, poll_interval: float = 0.1, idle_timeout: float | None = 30
    ) -> AsyncIterator[dict[str, Any]]:
        """Yield decoded records from the beginning until EOF. Cancel to stop following."""
        if poll_interval <= 0:
            raise ValueError("poll_interval must be positive")
        if idle_timeout is not None and idle_timeout <= 0:
            raise ValueError("idle_timeout must be positive")
        deadline = time.monotonic() + idle_timeout if idle_timeout is not None else None
        offset = 0
        pending = bytearray()
        while True:
            if deadline is None:
                chunk = await self.read(offset)
            else:
                chunk = await self._before(
                    deadline, self.read(offset), "Bounds trace stopped producing data"
                )
            offset = chunk.next_offset
            lines = chunk.data.split(b"\n")
            pending.extend(lines[0])
            if len(lines) > 1:
                yield json.loads(pending)
                for line in lines[1:-1]:
                    yield json.loads(line)
                pending = bytearray(lines[-1])
            if chunk.eof:
                if pending:
                    yield json.loads(pending)
                return
            # Time spent suspended at yield is downstream work, not producer idleness.
            if chunk.data and idle_timeout is not None:
                deadline = time.monotonic() + idle_timeout
            if not chunk.data:
                delay = (
                    poll_interval
                    if deadline is None
                    else min(poll_interval, max(0, deadline - time.monotonic()))
                )
                await asyncio.sleep(delay)

    async def discard(self) -> None:
        """Remove the finalized trace owned by this stopped capture."""
        async with self._lifecycle:
            if self._owns_marker or not self._started:
                raise RuntimeError(
                    "Start and stop the bounds capture before discarding it"
                )
            if self._discarded:
                return
            removed = await self._adb.private(
                f"cd {_DIRECTORY} && if test -f {self.id}.jsonl; "
                f"then rm {self.id}.jsonl && printf removed; fi"
            )
            if removed != b"removed":
                raise RuntimeError(
                    "Bounds trace is not finalized. Collect it before discarding it."
                )
            self._discarded = True

    async def __aenter__(self) -> Self:
        await self.start()
        return self

    async def __aexit__(self, exc_type, exc, traceback) -> None:
        if exc_type is None:
            await self.stop()
        else:
            async with self._lifecycle:
                with contextlib.suppress(RuntimeError, TimeoutError, OSError):
                    await self._release_marker()


async def measure_bounds_clock(serial: str, *, adb: str = "adb") -> dict[str, int]:
    """Estimate the host minus device wall-clock offset and report its ADB round trip."""
    return await _Adb(adb, serial, "").clock()
