"""A scripted Tap daemon (only the read RPCs the watcher may call) and synthetic H.264."""

from __future__ import annotations

import asyncio
import re
from fractions import Fraction

import av
import grpc
from av.video.codeccontext import VideoCodecContext
from tap_e2e.client import Endpoint
from tap_e2e.proto import client_connection_pb2 as connection
from tap_e2e.proto import (
    client_connection_pb2_grpc,
    device_pb2_grpc,
    evidence_pb2_grpc,
    watch_pb2_grpc,
)
from tap_e2e.proto import command_pb2 as command
from tap_e2e.proto import device_log_pb2 as device_log
from tap_e2e.proto import device_pb2 as device
from tap_e2e.proto import event_log_pb2 as event_log
from tap_e2e.proto import evidence_pb2 as evidence
from tap_e2e.proto import performance_pb2 as performance
from tap_e2e.proto import watch_pb2 as watch

Stream = tuple[watch.VideoHeader, list[watch.VideoFrame]]


def encoded(
    pts_us: list[int],
    width: int = 32,
    height: int = 48,
    keyint: int = 3,
    stream_id: str = "stream-1",
    first_seq: int = 1,
    lumas: list[int] | None = None,
) -> Stream:
    """A real H.264 stream of flat frames at [pts_us], as the daemon would send it. [lumas] is
    how bright each frame is."""
    codec = av.CodecContext.create("libx264", "w")
    assert isinstance(codec, VideoCodecContext)
    codec.width, codec.height = width, height
    codec.pix_fmt = "yuv420p"
    codec.time_base = Fraction(1, 1_000_000)
    codec.framerate = Fraction(15)
    codec.options = {
        "preset": "ultrafast",
        "tune": "zerolatency",
        "x264-params": f"keyint={keyint}:bframes=0",
    }
    packets = []
    for number, pts in enumerate(pts_us):
        luma = lumas[number] if lumas else 80
        frame = av.VideoFrame(width, height, "yuv420p")
        for index, plane in enumerate(frame.planes):
            plane.update(bytes([luma if index == 0 else 128]) * plane.buffer_size)
        frame.pts, frame.time_base = pts, Fraction(1, 1_000_000)
        packets.extend(codec.encode(frame))
    packets.extend(codec.encode(None))
    configuration = b"".join(
        b"\x00\x00\x00\x01" + nal
        for nal in re.split(b"\x00\x00(?:\x00)?\x01", bytes(packets[0]))
        if nal and nal[0] & 31 in (7, 8)
    )
    header = watch.VideoHeader(
        stream_id=stream_id,
        clock_id="clock",
        width=width,
        height=height,
        configuration=configuration,
    )
    frames = [
        watch.VideoFrame(
            seq=first_seq + index,
            pts_us=packet.pts,
            key_frame=packet.is_keyframe,
            data=bytes(packet),
            received_monotonic_ns=packet.pts * 1000,
            received_epoch_ms=1_700_000_000_000 + packet.pts // 1000,
        )
        for index, packet in enumerate(packets)
    ]
    return header, frames


def event(
    seq: int, serial: str, started_ns: int, finished_ns: int, failed: bool = False
) -> watch.Activity:
    """A command connection "c1" ran on [serial], with host boundaries on the fake clock."""
    logged = event_log.LoggedEvent(
        seq=seq,
        serial=serial,
        at_epoch_ms=1_700_000_000_000,
        duration_ms=(finished_ns - started_ns) // 1_000_000,
        started_monotonic_ns=started_ns,
        finished_monotonic_ns=finished_ns,
        clock_id="clock",
        command=command.Command(),
    )
    if failed:
        logged.error.code = command.ERR_NOT_FOUND
        logged.error.message = "no match"
    return watch.Activity(client_connection_id="c1", event=logged)


def line(cursor: int, monotonic_ns: int, message: str = "") -> device_log.LogEntry:
    """A logcat line the daemon got at [monotonic_ns] on the fake clock."""
    return device_log.LogEntry(
        cursor=cursor,
        host_time_ms=1_700_000_000_000 + monotonic_ns // 1_000_000,
        host_monotonic_ns=monotonic_ns,
        line=device_log.LogLine(
            priority=device_log.LOG_PRIORITY_INFO,
            tag="App",
            message=message or f"line {cursor}",
        ),
    )


def samples(
    number: int = 1,
    frames: tuple[int, ...] = (),
    memory: tuple[int, ...] = (),
    finished: bool = False,
) -> watch.WatchPerformanceResponse:
    """What capture [number] read: 20 ms frames and memory samples at these host times."""
    return watch.WatchPerformanceResponse(
        capture_number=number,
        samples=performance.PerformanceCapture(
            clock_id="clock",
            package_name="com.example",
            started_monotonic_ns=1,
            finished_monotonic_ns=2 if finished else 0,
            frames=[
                performance.FrameTiming(
                    pid=7,
                    intended_vsync_ns=5_000 + ns,
                    frame_completed_ns=20_005_000 + ns,
                    # 0: the daemon could not read the device's clock.
                    host_monotonic_ns=ns or None,
                )
                for ns in frames
            ],
            memory=[
                performance.MemorySample(
                    host_monotonic_ns=ns, pid=7, total_pss_kb=1_000
                )
                for ns in memory
            ],
        ),
    )


def attached(attached_device_id: str, serial: str) -> watch.Activity:
    return watch.Activity(
        client_connection_id="c1",
        device_attached=watch.DeviceAttached(
            attached_device_id=attached_device_id, serial=serial, generation=1
        ),
    )


class FakeDaemon(
    client_connection_pb2_grpc.ClientConnectionServiceServicer,
    device_pb2_grpc.DeviceServiceServicer,
    watch_pb2_grpc.WatchServiceServicer,
    evidence_pb2_grpc.EvidenceServiceServicer,
):
    """Records every call (with its metadata). `Watch` replays [snapshot] + [activities] after
    the requested seq, then whatever [push] adds; `WatchVideo` sends [video] (one stream, or
    several in a row as a rotation would)."""

    def __init__(self) -> None:
        self.calls: list[tuple[str, tuple]] = []
        self.pid = 100
        self.snapshot: list[connection.ConnectionEntry] = []
        self.activities: list[watch.Activity] = []
        # The first activities the daemon has evicted, and the first entries of each log.
        self.dropped = 0
        self.log_dropped: dict[str, int] = {}
        self.live: asyncio.Queue[watch.Activity | None] = asyncio.Queue()
        self.video: Stream | list[Stream] | None = None
        self.video_open = asyncio.Event()
        # Sent after [video], while the stream is held open.
        self.video_live: asyncio.Queue[watch.WatchVideoResponse] = asyncio.Queue()
        self.video_calls = 0
        self.hold_video = True
        # `WatchLog`: an attachment's entries, then what its queue gets (None = detached). An
        # attachment in neither is NOT_FOUND; one in [log_off] has its capture off.
        self.logs: dict[str, list[device_log.LogEntry]] = {}
        self.log_live: dict[str, asyncio.Queue[device_log.LogEntry | None]] = {}
        self.log_off: set[str] = set()
        self.log_calls: list[tuple[str, int]] = []
        # `WatchPerformance`: what an attachment's captures read so far, then what its queue
        # gets (None = detached, an exception = the stream breaks).
        self.performance: dict[str, list[watch.WatchPerformanceResponse]] = {}
        self.performance_live: dict[
            str, asyncio.Queue[watch.WatchPerformanceResponse | None | Exception]
        ] = {}
        self.performance_calls: list[str] = []
        self.evidence: dict[str, evidence.GetEvidenceResponse] = {}

    def _call(self, name: str, context: grpc.aio.ServicerContext) -> None:
        self.calls.append((name, tuple(context.invocation_metadata() or ())))

    async def Info(self, request, context):
        self._call("Info", context)
        return connection.InfoResponse(pid=self.pid, daemon_version="test")

    async def GetEvidence(self, request, context):
        self._call("GetEvidence", context)
        if request.evidence_id not in self.evidence:
            await context.abort(grpc.StatusCode.NOT_FOUND, "Unknown evidence")
        return self.evidence[request.evidence_id]

    async def ListDevices(self, request, context):
        self._call("ListDevices", context)
        return device.ListDevicesResponse(
            devices=[device.DeviceEntry(serial="serial", state=device.DEVICE_FREE)]
        )

    def push(self, activity: watch.Activity) -> None:
        activity.seq = len(self.activities) + 1
        self.activities.append(activity)
        self.live.put_nowait(activity)

    async def Watch(self, request, context):
        self._call("Watch", context)
        # Activity pushed before this call is in the backlog, not in `live`.
        while not self.live.empty():
            self.live.get_nowait()
        yield watch.WatchResponse(
            connections=self.snapshot,
            activities=[
                a
                for a in self.activities[self.dropped :]
                if a.seq > request.after_seq
            ],
            dropped=self.dropped,
        )
        while (activity := await self.live.get()) is not None:
            yield watch.WatchResponse(activities=[activity])

    async def WatchVideo(self, request, context):
        self._call("WatchVideo", context)
        self.video_calls += 1
        if self.video is None:
            await context.abort(
                grpc.StatusCode.FAILED_PRECONDITION, "No scrcpy server configured"
            )
            return
        for header, frames in (
            self.video if isinstance(self.video, list) else [self.video]
        ):
            yield watch.WatchVideoResponse(header=header)
            for frame in frames:
                yield watch.WatchVideoResponse(frame=frame)
        self.video_open.set()
        while self.hold_video:
            yield await self.video_live.get()


    def log(self, attached_device_id: str, entry: device_log.LogEntry | None) -> None:
        if entry is not None:
            self.logs.setdefault(attached_device_id, []).append(entry)
        self.log_live.setdefault(attached_device_id, asyncio.Queue()).put_nowait(entry)

    async def WatchLog(self, request, context):
        self._call("WatchLog", context)
        identifier = request.attached_device_id
        self.log_calls.append((identifier, request.after_cursor))
        if identifier in self.log_off:
            await context.abort(
                grpc.StatusCode.FAILED_PRECONDITION, "Log capture is off"
            )
            return
        if identifier not in self.logs:
            await context.abort(grpc.StatusCode.NOT_FOUND, "Unknown attached device")
            return
        live = self.log_live.setdefault(identifier, asyncio.Queue())
        while not live.empty():
            live.get_nowait()
        yield watch.WatchLogResponse(
            entries=[e for e in self.logs[identifier] if e.cursor > request.after_cursor],
            dropped=self.log_dropped.get(identifier, 0),
            clock_id="clock",
        )
        while (entry := await live.get()) is not None:
            yield watch.WatchLogResponse(entries=[entry])


    def sampled(
        self,
        attached_device_id: str,
        response: watch.WatchPerformanceResponse | None | Exception,
    ) -> None:
        if isinstance(response, watch.WatchPerformanceResponse):
            self.performance.setdefault(attached_device_id, []).append(response)
        self.performance_live.setdefault(
            attached_device_id, asyncio.Queue()
        ).put_nowait(response)

    async def WatchPerformance(self, request, context):
        self._call("WatchPerformance", context)
        identifier = request.attached_device_id
        self.performance_calls.append(identifier)
        live = self.performance_live.setdefault(identifier, asyncio.Queue())
        while not live.empty():
            live.get_nowait()
        for response in self.performance.get(identifier, []) or [samples(number=0)]:
            yield response
        while (response := await live.get()) is not None:
            if isinstance(response, Exception):
                await context.abort(grpc.StatusCode.UNAVAILABLE, str(response))
                return
            yield response


async def serve(daemon: FakeDaemon) -> tuple[grpc.aio.Server, Endpoint]:
    server = grpc.aio.server()
    client_connection_pb2_grpc.add_ClientConnectionServiceServicer_to_server(
        daemon, server
    )
    device_pb2_grpc.add_DeviceServiceServicer_to_server(daemon, server)
    watch_pb2_grpc.add_WatchServiceServicer_to_server(daemon, server)
    evidence_pb2_grpc.add_EvidenceServiceServicer_to_server(daemon, server)
    port = server.add_insecure_port("127.0.0.1:0")
    await server.start()
    return server, Endpoint(f"127.0.0.1:{port}", "secret")


async def until(condition, timeout: float = 5.0) -> None:
    async def wait() -> None:
        while not condition():
            await asyncio.sleep(0.01)

    await asyncio.wait_for(wait(), timeout)
