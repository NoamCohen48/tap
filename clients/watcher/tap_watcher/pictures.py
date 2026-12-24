"""The screen before and after each action, kept long after its video left the history.

A picture is the driver's own evidence when the test asked for it (every failed command has it by
default), else a frame of the video the watcher is already receiving. Nothing here captures: a
device no page or recording watches has only its evidence.
"""

from __future__ import annotations

import asyncio
import contextlib
import hashlib
import io
import logging
from collections import OrderedDict, deque
from collections.abc import AsyncGenerator, Awaitable
from dataclasses import dataclass
from fractions import Fraction

import av
from av.codec.context import Flags
from av.video.codeccontext import VideoCodecContext
from connectrpc.errors import ConnectError
from tap_e2e.proto import event_log_pb2 as event_log
from tap_e2e.proto import evidence_pb2 as evidence
from tap_e2e.proto import watch_pb2 as watch

from ._gen import watcher_pb2 as pb
from .activity import ActivityHub
from .daemon import Daemon
from .video import History, VideoHub

MAX_BYTES = 256 * 1024 * 1024
# Actions remembered per serial, with or without a picture left.
ACTIONS = 5_000
# "After" is the last frame within this long of the reply, unless the next input starts sooner. A
# test's own waits do not end it: they are how the screen gets to settle.
SETTLE_NS = 1_000_000_000
# After a call that only looks, the screen it saw: its frame arrives a little later.
LOOK_NS = 250_000_000
_LOOKS = {
    "device_info",
    "dump_hierarchy",
    "exists",
    "count",
    "snapshot",
    "snapshots",
    "reachable",
    "get_clipboard",
    "list_notifications",
    "read_toast_history",
}
# How long to wait for a frame of that moment to arrive before taking the newest one.
ARRIVAL_S = 0.1
_START_MEMORY = 256
_QUALITY = "4"
# A picture shrunk to this many cells, each its average colour: two of the same screen differ a
# little in every cell (video encoding), a changed screen a lot in some.
_SKETCH = (32, 64)
_NOISE = 14
# Every codec and scaler below runs on one thread: by default each picture starts and ends one
# thread per core, which costs more than the picture.
_log = logging.getLogger(__name__)

_Frame = tuple[watch.VideoHeader, watch.VideoFrame]


def looks(event: event_log.LoggedEvent) -> bool:
    """The call only waits for or reads the screen."""
    operation = event.command.WhichOneof("op") if event.HasField("command") else None
    return operation is not None and (
        operation in _LOOKS or operation.startswith(("wait_", "await_"))
    )


class PictureStore:
    """JPEGs by id within one byte budget; the oldest leave first."""

    def __init__(self, max_bytes: int = MAX_BYTES) -> None:
        self.max_bytes = max_bytes
        self.bytes = 0
        self._pictures: OrderedDict[str, tuple[bytes, bytes]] = OrderedDict()

    def __contains__(self, identifier: str) -> bool:
        return identifier in self._pictures

    def get(self, identifier: str) -> bytes | None:
        return self._pictures.get(identifier, (None, b""))[0]

    def put(self, identifier: str, jpeg: bytes, sketch: bytes = b"") -> None:
        if identifier in self._pictures:
            self._pictures.move_to_end(identifier)
            return
        self._pictures[identifier] = (jpeg, sketch)
        self.bytes += len(jpeg) + len(sketch)
        while self.bytes > self.max_bytes and len(self._pictures) > 1:
            _, oldest = self._pictures.popitem(last=False)
            self.bytes -= sum(map(len, oldest))

    def differ(self, one: str, other: str) -> bool:
        """Whether two kept pictures look different. Without both sketches, two frames do."""
        if one == other:
            return False
        first, second = self._pictures[one][1], self._pictures[other][1]
        if not first or not second:
            return True
        return any(abs(a - b) > _NOISE for a, b in zip(first, second, strict=True))


class Decoder:
    """Decodes single frames of one serial's history. Actions come in time order, so it goes on
    from the last frame it decoded instead of from the key frame each time."""

    def __init__(self) -> None:
        self._codec: VideoCodecContext | None = None
        self._stream: tuple[str, bytes] = ("", b"")
        self._seq = -1
        self._picture: av.VideoFrame | None = None

    def picture(self, frames: list[_Frame], index: int) -> tuple[bytes, bytes] | None:
        """frames[index] as a JPEG and its sketch; None when it does not decode."""
        header, wanted = frames[index]
        stream = (header.stream_id, header.configuration)
        start = index
        while not frames[start][1].key_frame:
            start -= 1
        if stream == self._stream and self._codec is not None:
            if wanted.seq == self._seq and self._picture is not None:
                return encode(self._picture), _cells(self._picture)
            if frames[start][1].seq <= self._seq < wanted.seq:
                start = index
                while frames[start - 1][1].seq > self._seq:
                    start -= 1
            else:
                self._codec = None
        else:
            self._codec = None
        codec = self._codec
        if codec is None:
            created = av.CodecContext.create("h264", "r")
            assert isinstance(created, VideoCodecContext)
            codec = created
            codec.thread_count = 1
            codec.flags |= Flags.low_delay
            self._codec, self._stream, self._picture = codec, stream, None
        for _, frame in frames[start : index + 1]:
            packet = av.Packet(
                header.configuration + frame.data if frame.key_frame else frame.data
            )
            packet.pts = frame.pts_us
            for picture in codec.decode(packet):
                self._picture = picture
        self._seq = wanted.seq
        if self._picture is None or self._picture.pts != wanted.pts_us:
            # The stream holds frames back: drain it, and start over at the next picture.
            for picture in codec.decode(None):
                if picture.pts == wanted.pts_us:
                    self._picture = picture
            self._codec = None
        if self._picture is None or self._picture.pts != wanted.pts_us:
            return None
        return encode(self._picture), _cells(self._picture)


def sketch(jpeg: bytes) -> bytes:
    """[jpeg] as a few averaged cells, to compare pictures; empty when it does not decode."""
    try:
        with av.open(io.BytesIO(jpeg), format="jpeg_pipe") as container:
            container.streams.video[0].codec_context.thread_count = 1
            picture = next(container.decode(video=0))
    except (av.FFmpegError, StopIteration):
        return b""
    assert isinstance(picture, av.VideoFrame)
    return _cells(picture)


def _cells(picture: av.VideoFrame) -> bytes:
    width, height = _SKETCH
    small = picture.reformat(width, height, "rgb24", interpolation="AREA", threads=1)
    plane = small.planes[0]
    raw = bytes(plane)
    return b"".join(
        raw[row * plane.line_size : row * plane.line_size + width * 3] for row in range(height)
    )


def encode(picture: av.VideoFrame) -> bytes:
    codec = av.CodecContext.create("mjpeg", "w")
    assert isinstance(codec, VideoCodecContext)
    still = picture.reformat(format="yuvj420p", dst_color_range="JPEG", threads=1)
    codec.width, codec.height = still.width, still.height
    codec.pix_fmt = "yuvj420p"
    codec.thread_count = 1
    codec.time_base = Fraction(1, 1)
    codec.options = {"qmin": _QUALITY, "qmax": _QUALITY}
    still.pts = 0
    return b"".join(bytes(packet) for packet in [*codec.encode(still), *codec.encode(None)])


@dataclass
class _Job:
    owner: str
    event: event_log.LoggedEvent
    # When the event was read, on the loop's clock.
    at: float


class _Serial:
    def __init__(self) -> None:
        self.actions: OrderedDict[tuple[str, int], pb.ActionPictures] = OrderedDict()
        self.starts: deque[tuple[str, int]] = deque(maxlen=_START_MEMORY)
        self.jobs: asyncio.Queue[_Job] = asyncio.Queue()
        self.worker: asyncio.Task[None] | None = None
        self.decoder = Decoder()
        self.readers: set[asyncio.Queue[pb.ActionPictures]] = set()


class PictureHub:
    """Follows every action and keeps its two pictures."""

    def __init__(self, daemon: Daemon, activity: ActivityHub, video: VideoHub) -> None:
        self.store = PictureStore()
        self._daemon = daemon
        self._video = video
        self._serials: dict[str, _Serial] = {}
        self._reading: set[asyncio.Task[None]] = set()
        activity.listen(self._on_activity)

    def _serial(self, serial: str) -> _Serial:
        return self._serials.setdefault(serial, _Serial())

    def _on_activity(self, activity: watch.Activity) -> None:
        kind = activity.WhichOneof("kind")
        if kind == "call_started":
            event = activity.call_started.call
            if (
                event.serial
                and event.HasField("started_monotonic_ns")
                and not looks(event)
            ):
                self._serial(event.serial).starts.append(
                    (event.clock_id, event.started_monotonic_ns)
                )
        elif kind == "event" and activity.event.serial:
            owner, event = activity.client_connection_id, activity.event
            loop = asyncio.get_running_loop()
            state = self._serial(event.serial)
            for side in ("before", "after"):
                identifier = getattr(event.evidence, f"{side}_evidence_id")
                if identifier:
                    self._start(self._read_evidence(owner, event, side, identifier))
            # Only a call that is over by the clock of a video being received has frames.
            if event.HasField("finished_monotonic_ns") and event.serial in self._video.feeds:
                state.jobs.put_nowait(_Job(owner, event, loop.time()))
                if state.worker is None or state.worker.done():
                    state.worker = loop.create_task(self._work(event.serial, state))

    def _start(self, work: Awaitable[None]) -> None:
        async def run() -> None:
            await work

        task = asyncio.get_running_loop().create_task(run())
        self._reading.add(task)
        task.add_done_callback(self._reading.discard)

    async def _read_evidence(
        self, owner: str, event: event_log.LoggedEvent, side: str, identifier: str
    ) -> None:
        """The daemon keeps only a connection's newest evidence and drops it with the
        connection, so it is read as soon as the call is reported."""
        try:
            found = await self._daemon.get_evidence(identifier)
        except ConnectError as error:
            _log.debug("evidence %s: %s", identifier, error.message)
            return
        if not found.jpeg:
            return
        name = hashlib.sha256(found.jpeg).hexdigest()[:32]
        self.store.put(name, found.jpeg, await asyncio.to_thread(sketch, found.jpeg))
        shot = found.evidence
        edge = (
            event.started_monotonic_ns if side == "before" else event.finished_monotonic_ns
        )
        picture = pb.ScreenPicture(
            id=name,
            width=shot.image_width,
            height=shot.image_height,
            source=pb.PICTURE_SOURCE_EVIDENCE,
            offset_ms=round((shot.image.captured_monotonic_ns - edge) / 1e6)
            if edge and shot.clock_id == event.clock_id
            else 0,
            targets=_targets(found),
        )
        self._keep(owner, event, side, picture)

    async def _work(self, serial: str, state: _Serial) -> None:
        while True:
            job = await state.jobs.get()
            try:
                await self._from_video(serial, state, job)
            except Exception:  # noqa: BLE001
                # A frame that does not decode costs its picture, not the ones after it.
                _log.exception("pictures of an action on %s failed", serial)
                state.decoder = Decoder()

    async def _from_video(self, serial: str, state: _Serial, job: _Job) -> None:
        event = job.event
        clock, started, finished = (
            event.clock_id,
            event.started_monotonic_ns,
            event.finished_monotonic_ns,
        )
        loop = asyncio.get_running_loop()
        settle_ns = LOOK_NS if looks(event) else SETTLE_NS
        settled = job.at + settle_ns / 1e9 + ARRIVAL_S
        # Until the screen had its time, or the next input or a later frame ends the wait.
        while True:
            following = min(
                (at for c, at in state.starts if c == clock and at > finished),
                default=None,
            )
            limit = finished + settle_ns
            if following is not None:
                limit = min(limit, following)
            feed = self._video.feeds.get(serial)
            if feed is None:
                return
            newest = _newest(feed.history)
            passed = (
                newest is not None
                and newest[0].clock_id == clock
                and newest[1].received_monotonic_ns > limit
            )
            overdue = following is not None and loop.time() > job.at + ARRIVAL_S
            if passed or overdue or loop.time() >= settled:
                break
            await asyncio.sleep(0.05)
        frames = [entry for entry in feed.history.frames() if entry[0].clock_id == clock]
        before = _last_at(frames, started)
        after = _last_at(frames, limit)
        # When the video broke off, its last frame says nothing about the screen since.
        if (
            feed.error
            and after is not None
            and frames[after][1].received_monotonic_ns < finished
        ):
            after = None
        for side, index, edge in (("before", before, started), ("after", after, finished)):
            if index is None or self._has_evidence(serial, job, side):
                continue
            header, frame = frames[index]
            name = f"{header.stream_id}-{header.clock_id}-{frame.seq}"
            name = hashlib.sha256(name.encode() + header.configuration).hexdigest()[:32]
            if name not in self.store:
                decoded = await asyncio.to_thread(state.decoder.picture, frames, index)
                if decoded is None:
                    continue
                self.store.put(name, *decoded)
            self._keep(
                job.owner,
                event,
                side,
                pb.ScreenPicture(
                    id=name,
                    width=header.width,
                    height=header.height,
                    source=pb.PICTURE_SOURCE_VIDEO,
                    offset_ms=round((frame.received_monotonic_ns - edge) / 1e6),
                ),
            )

    def _has_evidence(self, serial: str, job: _Job, side: str) -> bool:
        kept = self._serial(serial).actions.get((job.owner, job.event.seq))
        return (
            kept is not None
            and kept.HasField(side)
            and getattr(kept, side).source == pb.PICTURE_SOURCE_EVIDENCE
        )

    def _keep(
        self, owner: str, event: event_log.LoggedEvent, side: str, picture: pb.ScreenPicture
    ) -> None:
        state = self._serial(event.serial)
        key = (owner, event.seq)
        kept = state.actions.get(key)
        if kept is None:
            kept = state.actions[key] = pb.ActionPictures(
                client_connection_id=owner, event_seq=event.seq
            )
            if len(state.actions) > ACTIONS:
                state.actions.popitem(last=False)
        getattr(kept, side).CopyFrom(picture)
        if kept.before.id in self.store and kept.after.id in self.store:
            kept.changed = self.store.differ(kept.before.id, kept.after.id)
        for reader in state.readers:
            reader.put_nowait(self._stored(kept))

    def _stored(self, kept: pb.ActionPictures) -> pb.ActionPictures:
        """[kept] without the pictures that have left the store."""
        result = pb.ActionPictures()
        result.CopyFrom(kept)
        for side in ("before", "after"):
            if result.HasField(side) and getattr(result, side).id not in self.store:
                result.ClearField(side)
                result.ClearField("changed")
        return result

    async def read(self, serial: str) -> AsyncGenerator[pb.ActionPictures, None]:
        """What is kept of [serial]'s actions, oldest first, then what is added."""
        state = self._serial(serial)
        queue: asyncio.Queue[pb.ActionPictures] = asyncio.Queue()
        backlog = [self._stored(kept) for kept in state.actions.values()]
        state.readers.add(queue)
        try:
            for kept in backlog:
                if kept.HasField("before") or kept.HasField("after"):
                    yield kept
            while True:
                yield await queue.get()
        finally:
            state.readers.discard(queue)

    async def close(self) -> None:
        workers = [s.worker for s in self._serials.values() if s.worker is not None]
        tasks = [*workers, *self._reading]
        for task in tasks:
            task.cancel()
        for task in tasks:
            with contextlib.suppress(asyncio.CancelledError):
                await task


def _newest(history: History) -> _Frame | None:
    if not history.segments:
        return None
    segment = history.segments[-1]
    return segment.header, segment.frames[-1]


def _last_at(frames: list[_Frame], ns: int) -> int | None:
    """The index of the last frame received at or before [ns]: what the screen still showed then,
    since a screen that does not change sends none."""
    return next(
        (i for i in range(len(frames) - 1, -1, -1) if frames[i][1].received_monotonic_ns <= ns),
        None,
    )


def _targets(found: evidence.GetEvidenceResponse) -> list[pb.PictureBox]:
    width, height = found.screen.display_width, found.screen.display_height
    if not width or not height:
        return []
    return [
        pb.PictureBox(
            left=box.left / width,
            top=box.top / height,
            right=box.right / width,
            bottom=box.bottom / height,
        )
        for box in found.evidence.target.bounds
    ]
