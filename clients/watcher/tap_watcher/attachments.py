"""What the back end follows on every attached device, kept per serial.

A hub opens one daemon stream per attachment from the moment it learns of it (the activity
stream) until the device is detached, so what a test left behind is still here to read and to
save with a recording. Records are numbered per serial with the back end's own sequence: a
serial outlives its attachments.
"""

from __future__ import annotations

import asyncio
import contextlib
from abc import ABC, abstractmethod
from collections import deque
from collections.abc import Callable
from dataclasses import dataclass, field
from typing import Any, Generic, Protocol, TypeVar

from connectrpc.code import Code
from connectrpc.errors import ConnectError
from tap_e2e.proto import watch_pb2 as watch

from .activity import ActivityHub, ReaderOverflow
from .daemon import Daemon

READER_QUEUE = 20_000
BATCH = 1_000
_OVERFLOW = object()
_CLOSED = object()


class Record(Protocol):
    seq: int
    clock_id: str


R = TypeVar("R", bound=Record)


@dataclass
class Subscription(Generic[R]):
    backlog: list[R]
    dropped: int
    unavailable: str
    queue: asyncio.Queue[object]


@dataclass
class _Device(Generic[R]):
    records: deque[R] = field(default_factory=deque)
    seq: int = 0
    readers: set[asyncio.Queue[object]] = field(default_factory=set)
    # Why the current attachment has nothing to follow; empty otherwise.
    unavailable: str = ""


class AttachmentHub(ABC, Generic[R]):
    """[history] records are kept per serial; older ones leave."""

    # What an older daemon without the stream does not serve, for [unavailable].
    what: str

    def __init__(
        self,
        daemon: Daemon,
        activity: ActivityHub,
        history: int,
        reader_queue: int = READER_QUEUE,
    ) -> None:
        self._daemon = daemon
        self._activity = activity
        self._capacity = history
        self._reader_queue = reader_queue
        self._devices: dict[str, _Device[R]] = {}
        self._following: dict[str, asyncio.Task[None]] = {}
        self._listeners: list[Callable[[str, R], None]] = []
        activity.listen(self._on_activity)
        activity.on_resync(self._on_resync)

    @abstractmethod
    async def _read(self, attached_id: str, serial: str, state: dict[str, Any]) -> None:
        """Reads one daemon stream to its end, giving [_append] each new record. [state] is
        the attachment's, empty at first, for resuming after a broken stream."""

    @staticmethod
    @abstractmethod
    def time_ns(record: R) -> int:
        """When it happened, on the clock [record.clock_id]."""

    def listen(self, listener: Callable[[str, R], None]) -> None:
        """Calls [listener] with every new record and its serial, in order (the recordings)."""
        self._listeners.append(listener)

    def _on_activity(self, activity: watch.Activity) -> None:
        if activity.HasField("device_attached"):
            attached = activity.device_attached
            self._follow(attached.attached_device_id, attached.serial)

    def _on_resync(self) -> None:
        """Attachments made before the back end was following the daemon."""
        for entry in self._activity.connections.values():
            for device in entry.attached_devices:
                self._follow(device.attached_device_id, device.serial)

    def _follow(self, attached_id: str, serial: str) -> None:
        current = self._following.get(attached_id)
        if current is not None and not current.done():
            return
        self._device(serial).unavailable = ""
        self._following[attached_id] = asyncio.get_running_loop().create_task(
            self._run(attached_id, serial)
        )

    def _device(self, serial: str) -> _Device[R]:
        return self._devices.setdefault(serial, _Device())

    def _attached(self, attached_id: str) -> bool:
        return any(
            device.attached_device_id == attached_id
            for entry in self._activity.connections.values()
            for device in entry.attached_devices
        )

    async def _run(self, attached_id: str, serial: str, retry_s: float = 1.0) -> None:
        """Follows one attachment until it is detached, resuming a broken stream."""
        state: dict[str, Any] = {}
        try:
            while True:
                try:
                    await self._read(attached_id, serial, state)
                    return  # The daemon ended the stream: the device was detached.
                except ConnectError as error:
                    if error.code == Code.FAILED_PRECONDITION:
                        self._device(serial).unavailable = error.message
                        return
                    if error.code in (Code.NOT_FOUND, Code.INVALID_ARGUMENT):
                        return
                    if error.code == Code.UNIMPLEMENTED:
                        self._device(
                            serial
                        ).unavailable = f"This Tap daemon does not serve {self.what}"
                        return
                    if error.code != Code.RESOURCE_EXHAUSTED:
                        # The daemon is unreachable; the activity stream decides whether the
                        # attachment survived.
                        await asyncio.sleep(retry_s)
                        if not self._attached(attached_id):
                            return
        finally:
            if self._following.get(attached_id) is asyncio.current_task():
                del self._following[attached_id]

    def _append(self, serial: str, record: R) -> None:
        device = self._device(serial)
        device.seq += 1
        record.seq = device.seq
        if len(device.records) == self._capacity:
            device.records.popleft()
        device.records.append(record)
        for reader in list(device.readers):
            if reader.qsize() >= self._reader_queue:
                device.readers.discard(reader)
                reader.put_nowait(_OVERFLOW)
            else:
                reader.put_nowait(record)
        for listener in self._listeners:
            listener(serial, record)

    def subscribe(self, serial: str, after_seq: int) -> Subscription[R]:
        """The retained records after [after_seq] and a queue of what follows, taken together."""
        device = self._device(serial)
        queue: asyncio.Queue[object] = asyncio.Queue()
        device.readers.add(queue)
        oldest = device.records[0].seq if device.records else device.seq + 1
        return Subscription(
            backlog=[r for r in device.records if r.seq > after_seq],
            dropped=max(0, oldest - 1 - after_seq),
            unavailable=device.unavailable,
            queue=queue,
        )

    def unsubscribe(self, serial: str, subscription: Subscription[R]) -> None:
        self._device(serial).readers.discard(subscription.queue)

    async def next_batch(self, subscription: Subscription[R]) -> list[R] | None:
        """What is queued for [subscription], waiting for at least one; None once closed."""
        batch: list[Any] = []
        item = await subscription.queue.get()
        while True:
            if item is _OVERFLOW:
                raise ReaderOverflow()
            if item is _CLOSED:
                return batch or None
            batch.append(item)
            if len(batch) == BATCH:
                return batch
            try:
                item = subscription.queue.get_nowait()
            except asyncio.QueueEmpty:
                return batch

    def records(self, serial: str, clock_id: str, from_ns: int, to_ns: int) -> list[R]:
        """Retained records of [serial] with a time in [from_ns, to_ns] on [clock_id]."""
        device = self._devices.get(serial)
        if device is None:
            return []
        return [
            record
            for record in device.records
            if record.clock_id == clock_id
            and from_ns <= self.time_ns(record) <= to_ns
        ]

    async def close(self) -> None:
        for device in self._devices.values():
            for reader in device.readers:
                reader.put_nowait(_CLOSED)
            device.readers.clear()
        tasks = list(self._following.values())
        for task in tasks:
            task.cancel()
        for task in tasks:
            with contextlib.suppress(asyncio.CancelledError):
                await task
