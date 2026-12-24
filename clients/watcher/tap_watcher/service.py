"""The page's Connect service (`tap.watcher.v1.WatcherService`).

Every method reads from the back end's own state (activity history, video feeds, library) or
makes a read-only daemon call; none attaches, executes, observes or renews a connection.
"""

from __future__ import annotations

import asyncio
import contextlib
import logging
from collections.abc import AsyncGenerator, Coroutine, Sequence
from typing import Any, TypeVar

from connectrpc.code import Code
from connectrpc.errors import ConnectError
from connectrpc.request import RequestContext
from tap_e2e.client import Endpoint
from tap_e2e.proto import device_pb2 as device
from tap_e2e.proto import watch_pb2 as watch

from ._gen import watcher_pb2 as pb
from .activity import ActivityHub, ReaderOverflow
from .attachments import BATCH
from .daemon import Daemon
from .logs import LogHub
from .performance import PerformanceHub
from .pictures import PictureHub
from .recorder import Recorders
from .recordings import MAX_LIBRARY_BYTES, Library
from .video import HISTORY_BYTES, HISTORY_SECONDS, VideoHub

# How often entries past `--keep-days` are deleted while the watcher runs.
SWEEP_S = 60 * 60
# How many serials one WatchScreens stream carries.
MAX_SCREENS = 32
# WatchScreens and WatchDevice: updates waiting for the page, and the wait (doubling) before a
# video that failed is tried again.
UPDATE_QUEUE = 64
VIDEO_RETRY_S = 3.0
VIDEO_RETRY_MAX_S = 30.0
_log = logging.getLogger(__name__)
U = TypeVar("U")


class Watcher:
    def __init__(self, library: Library, endpoint: Endpoint | None = None) -> None:
        self.daemon = Daemon(endpoint)
        self.activity = ActivityHub(self.daemon)
        self.video = VideoHub(self.daemon)
        self.logs = LogHub(self.daemon, self.activity)
        self.performance = PerformanceHub(self.daemon, self.activity)
        self.recorders = Recorders(
            library, self.activity, self.video, self.logs, self.performance
        )
        self.pictures = PictureHub(self.daemon, self.activity, self.video)
        self._following: asyncio.Task[None] | None = None
        self._sweeping: asyncio.Task[None] | None = None

    async def start(self) -> None:
        loop = asyncio.get_running_loop()
        self._following = loop.create_task(self.activity.run())
        self._sweeping = loop.create_task(self._sweep())

    async def _sweep(self) -> None:
        library = self.recorders.library
        while True:
            try:
                expired = await asyncio.to_thread(library.sweep)
                if expired:
                    _log.info(
                        "deleted %d recordings older than %d days",
                        len(expired),
                        library.keep_days,
                    )
            except OSError as error:
                _log.warning("cleaning the recording library failed: %s", error)
            if library.keep_days <= 0:
                return
            await asyncio.sleep(SWEEP_S)

    async def close(self) -> None:
        """Saves running recordings, ends the streams and closes the channel. The daemon sees
        only its read streams end."""
        await self.recorders.close()
        self.activity.close()
        await self.pictures.close()
        await self.logs.close()
        await self.performance.close()
        await self.video.close()
        for task in (self._following, self._sweeping):
            if task is not None:
                task.cancel()
                with contextlib.suppress(asyncio.CancelledError):
                    await task
        await self.daemon.close()

    async def status(
        self, request: pb.StatusRequest, ctx: RequestContext
    ) -> pb.StatusResponse:
        return pb.StatusResponse(
            daemon_connected=self.activity.connected,
            daemon_error="" if self.activity.connected else self.activity.error,
            recordings=self.recorders.statuses(),
            history=pb.VideoHistory(
                max_seconds=HISTORY_SECONDS, max_bytes=HISTORY_BYTES
            ),
            pictures=pb.PictureStorage(
                bytes=self.pictures.store.bytes, max_bytes=self.pictures.store.max_bytes
            ),
        )

    async def list_devices(
        self, request: device.ListDevicesRequest, ctx: RequestContext
    ) -> device.ListDevicesResponse:
        return await self.daemon.list_devices()

    async def watch(
        self, request: watch.WatchRequest, ctx: RequestContext
    ) -> AsyncGenerator[watch.WatchResponse, None]:
        if request.after_seq < 0:
            raise ConnectError(Code.INVALID_ARGUMENT, "after_seq must be >= 0")
        subscription = self.activity.subscribe(request.after_seq)
        try:
            yield watch.WatchResponse(
                connections=subscription.connections,
                activities=subscription.backlog,
                dropped=subscription.dropped,
            )
            while (batch := await self.activity.next_batch(subscription)) is not None:
                yield watch.WatchResponse(activities=batch)
        except ReaderOverflow as error:
            raise ConnectError(
                Code.RESOURCE_EXHAUSTED,
                "activity reader fell behind; resume after the last seq",
            ) from error
        finally:
            self.activity.unsubscribe(subscription)

    async def watch_video(
        self, request: watch.WatchVideoRequest, ctx: RequestContext
    ) -> AsyncGenerator[watch.WatchVideoResponse, None]:
        if not request.serial:
            raise ConnectError(Code.INVALID_ARGUMENT, "serial is required")
        async for response in self.video.feed(request.serial).read():
            yield response

    async def watch_hierarchy(
        self, request: watch.WatchHierarchyRequest, ctx: RequestContext
    ) -> AsyncGenerator[watch.WatchHierarchyResponse, None]:
        async with contextlib.aclosing(self.daemon.watch_hierarchy(request)) as samples:
            async for sample in samples:
                yield sample

    async def watch_log(
        self, request: pb.WatchLogRequest, ctx: RequestContext
    ) -> AsyncGenerator[pb.WatchLogResponse, None]:
        if not request.serial:
            raise ConnectError(Code.INVALID_ARGUMENT, "serial is required")
        if request.after_seq < 0:
            raise ConnectError(Code.INVALID_ARGUMENT, "after_seq must be >= 0")
        subscription = self.logs.subscribe(request.serial, request.after_seq)
        try:
            backlog = subscription.backlog
            yield pb.WatchLogResponse(
                records=backlog[:BATCH],
                dropped=subscription.dropped,
                unavailable=subscription.unavailable,
            )
            for start in range(BATCH, len(backlog), BATCH):
                yield pb.WatchLogResponse(records=backlog[start : start + BATCH])
            while (batch := await self.logs.next_batch(subscription)) is not None:
                yield pb.WatchLogResponse(records=batch)
        except ReaderOverflow as error:
            raise ConnectError(
                Code.RESOURCE_EXHAUSTED,
                "log reader fell behind; resume after the last seq",
            ) from error
        finally:
            self.logs.unsubscribe(request.serial, subscription)

    async def watch_performance(
        self, request: pb.WatchPerformanceRequest, ctx: RequestContext
    ) -> AsyncGenerator[pb.WatchPerformanceResponse, None]:
        if not request.serial:
            raise ConnectError(Code.INVALID_ARGUMENT, "serial is required")
        if request.after_seq < 0:
            raise ConnectError(Code.INVALID_ARGUMENT, "after_seq must be >= 0")
        subscription = self.performance.subscribe(request.serial, request.after_seq)
        try:
            backlog = subscription.backlog
            yield pb.WatchPerformanceResponse(
                records=backlog[:BATCH],
                dropped=subscription.dropped,
                unavailable=subscription.unavailable,
            )
            for start in range(BATCH, len(backlog), BATCH):
                yield pb.WatchPerformanceResponse(
                    records=backlog[start : start + BATCH]
                )
            while (
                batch := await self.performance.next_batch(subscription)
            ) is not None:
                yield pb.WatchPerformanceResponse(records=batch)
        except ReaderOverflow as error:
            raise ConnectError(
                Code.RESOURCE_EXHAUSTED,
                "performance reader fell behind; resume after the last seq",
            ) from error
        finally:
            self.performance.unsubscribe(request.serial, subscription)

    async def watch_screens(
        self, request: pb.WatchScreensRequest, ctx: RequestContext
    ) -> AsyncGenerator[pb.ScreenUpdate, None]:
        serials = list(dict.fromkeys(request.serials))
        if not serials or len(serials) > MAX_SCREENS or not all(serials):
            raise ConnectError(
                Code.INVALID_ARGUMENT, f"serials: 1 to {MAX_SCREENS} non-empty serials"
            )
        # A full queue stops a serial's task reading, so its feed drops it as too slow and
        # it restarts from the next key frame: a slow page skips ahead instead of piling up.
        updates: asyncio.Queue[pb.ScreenUpdate] = asyncio.Queue(UPDATE_QUEUE)

        async def follow(serial: str) -> None:
            async for update in self._video(serial, latest_only=True):
                if isinstance(update, str):
                    await updates.put(pb.ScreenUpdate(serial=serial, error=update))
                else:
                    await updates.put(pb.ScreenUpdate(serial=serial, video=update))

        async with contextlib.aclosing(
            _merged(updates, [follow(serial) for serial in serials])
        ) as merged:
            async for update in merged:
                yield update

    async def watch_device(
        self, request: pb.WatchDeviceRequest, ctx: RequestContext
    ) -> AsyncGenerator[pb.DeviceUpdate, None]:
        serial = request.serial
        if not serial:
            raise ConnectError(Code.INVALID_ARGUMENT, "serial is required")
        if request.log_after_seq < 0 or request.performance_after_seq < 0:
            raise ConnectError(Code.INVALID_ARGUMENT, "seqs must be >= 0")
        updates: asyncio.Queue[pb.DeviceUpdate] = asyncio.Queue(UPDATE_QUEUE)

        async def video() -> None:
            async for update in self._video(serial):
                if isinstance(update, str):
                    await updates.put(pb.DeviceUpdate(video_error=update))
                else:
                    await updates.put(pb.DeviceUpdate(video=update))

        async def log() -> None:
            after = request.log_after_seq
            while True:
                try:
                    async for response in self.watch_log(
                        pb.WatchLogRequest(serial=serial, after_seq=after), ctx
                    ):
                        await updates.put(pb.DeviceUpdate(log=response))
                        if response.records:
                            after = response.records[-1].seq
                    return
                except ConnectError as error:
                    if error.code != Code.RESOURCE_EXHAUSTED:
                        raise

        async def performance() -> None:
            after = request.performance_after_seq
            while True:
                try:
                    async for response in self.watch_performance(
                        pb.WatchPerformanceRequest(serial=serial, after_seq=after), ctx
                    ):
                        await updates.put(pb.DeviceUpdate(performance=response))
                        if response.records:
                            after = response.records[-1].seq
                    return
                except ConnectError as error:
                    if error.code != Code.RESOURCE_EXHAUSTED:
                        raise

        async def pictures() -> None:
            async for kept in self.pictures.read(serial):
                await updates.put(pb.DeviceUpdate(pictures=kept))

        async with contextlib.aclosing(
            _merged(updates, [video(), log(), performance(), pictures()])
        ) as merged:
            async for update in merged:
                yield update

    async def _video(
        self, serial: str, latest_only: bool = False
    ) -> AsyncGenerator[pb.VideoBatch | str, None]:
        """[serial]'s video for as long as it is read; a string says why it stopped, before it is
        tried again."""
        delay = VIDEO_RETRY_S
        while True:
            try:
                async with contextlib.aclosing(
                    self.video.feed(serial).batches(latest_only)
                ) as batches:
                    async for batch in batches:
                        delay = VIDEO_RETRY_S
                        yield batch
                message = "the video stream ended"
            except ConnectError as error:
                if error.code == Code.RESOURCE_EXHAUSTED:
                    continue  # The page fell behind: read the history again.
                message = error.message
            yield message
            await asyncio.sleep(delay)
            delay = min(VIDEO_RETRY_MAX_S, delay * 2)

    async def start_recording(
        self, request: pb.StartRecordingRequest, ctx: RequestContext
    ) -> pb.StartRecordingResponse:
        if not request.serial:
            raise ConnectError(Code.INVALID_ARGUMENT, "serial is required")
        return pb.StartRecordingResponse(
            recording=self.recorders.start(request.serial).status()
        )

    async def stop_recording(
        self, request: pb.StopRecordingRequest, ctx: RequestContext
    ) -> pb.StopRecordingResponse:
        return pb.StopRecordingResponse(
            recording=await self.recorders.stop(request.serial)
        )

    async def save_clip(
        self, request: pb.SaveClipRequest, ctx: RequestContext
    ) -> pb.SaveClipResponse:
        return pb.SaveClipResponse(recording=await self.recorders.save_clip(request))

    async def list_recordings(
        self, request: pb.ListRecordingsRequest, ctx: RequestContext
    ) -> pb.ListRecordingsResponse:
        library = self.recorders.library
        return pb.ListRecordingsResponse(
            recordings=await asyncio.to_thread(library.list),
            directory=str(library.directory),
            used_bytes=await asyncio.to_thread(library.used_bytes),
            max_bytes=MAX_LIBRARY_BYTES,
            keep_days=library.keep_days,
        )

    async def delete_recordings(
        self, request: pb.DeleteRecordingsRequest, ctx: RequestContext
    ) -> pb.DeleteRecordingsResponse:
        await asyncio.to_thread(self.recorders.library.delete, list(request.ids))
        return pb.DeleteRecordingsResponse()


async def _merged(
    updates: asyncio.Queue[U], parts: Sequence[Coroutine[Any, Any, None]]
) -> AsyncGenerator[U, None]:
    """What [parts] put in [updates], until the reader leaves or the last part ends. A part that
    fails ends the stream with its error."""
    tasks = [asyncio.create_task(part) for part in parts]
    taking: asyncio.Task[U] | None = None
    try:
        running: set[asyncio.Task[Any]] = set(tasks)
        while running or not updates.empty():
            taking = asyncio.create_task(updates.get())
            while not taking.done():
                done, _ = await asyncio.wait(
                    {taking, *running}, return_when=asyncio.FIRST_COMPLETED
                )
                for task in done & running:
                    task.result()
                    running.discard(task)
                if not running and updates.empty() and not taking.done():
                    return
            yield taking.result()
    finally:
        for task in [*tasks, *([taking] if taking is not None else [])]:
            task.cancel()
        await asyncio.gather(*tasks, return_exceptions=True)
