"""Record a Tap video with a trace from the debuggable app's bounds SDK."""

from __future__ import annotations

import argparse
import asyncio
import contextlib
import json
import pathlib
import re
import shutil
import tempfile

from connectrpc.errors import ConnectError
from tap_e2e.client import resolve_endpoint
from tap_e2e.errors import TapError

from .bounds_capture import BoundsCapture, measure_bounds_clock
from .daemon import Daemon
from .media import Parts, part_name

MAX_VIDEO_BYTES = 1024 * 1024 * 1024


async def _video(
    daemon: Daemon, serial: str, parts: Parts, ready: asyncio.Event
) -> None:
    header = None
    needs_key = True
    async with contextlib.aclosing(daemon.watch_video(serial)) as stream:
        async for message in stream:
            if message.HasField("header"):
                header = message.header
                needs_key = True
            elif header is not None:
                frame = message.frame
                if needs_key and not frame.key_frame:
                    continue
                needs_key = False
                parts.add(header, frame)
                ready.set()
                if parts.bytes > MAX_VIDEO_BYTES:
                    raise RuntimeError("Video reached the 1 GiB size limit")
    raise RuntimeError("The daemon video stream ended")


async def _wait_or_video(video: asyncio.Task, operation, timeout: float | None = None):
    pending = asyncio.create_task(operation)
    try:
        done, _ = await asyncio.wait(
            (video, pending), timeout=timeout, return_when=asyncio.FIRST_COMPLETED
        )
        if video in done:
            await video
        if pending in done:
            return await pending
        raise RuntimeError("Timed out waiting for a video key frame")
    finally:
        pending.cancel()
        await asyncio.gather(pending, return_exceptions=True)


def _timeline(parts: Parts, package: str, before: dict, after: dict) -> dict:
    return {
        "format": "tap-bounds-recording/1",
        "package": package,
        "boundsFile": "bounds.jsonl",
        "alignment": "Approximate. Convert bounds epochMs from device to host using the clock offset. "
        "Frame receivedEpochMs is daemon receipt, which includes encoding and transport delay.",
        "deviceClockAtStart": before,
        "deviceClockAtEnd": after,
        "parts": [
            {
                "file": part_name(index),
                "streamId": part.header.stream_id,
                "clockId": part.header.clock_id,
                "width": part.header.width,
                "height": part.header.height,
                "frames": [
                    {
                        "ptsUs": frame.pts_us - part.frames[0].pts_us,
                        "seq": str(frame.seq),
                        "originalPtsUs": str(frame.pts_us),
                        "receivedMonotonicNs": str(frame.received_monotonic_ns),
                        "receivedEpochMs": frame.received_epoch_ms,
                    }
                    for frame in part.frames
                ],
            }
            for index, part in enumerate(parts.parts)
        ],
    }


async def record(
    serial: str, package: str, duration: float, output: pathlib.Path, adb_path: str
) -> None:
    if output.exists():
        raise FileExistsError(output)
    endpoint = await asyncio.to_thread(resolve_endpoint)
    if endpoint.address.rsplit(":", 1)[0].strip("[]") not in {
        "localhost",
        "127.0.0.1",
        "::1",
    }:
        raise RuntimeError("Bounds recording needs the Tap daemon and ADB on this host")
    capture = BoundsCapture(serial, package, adb=adb_path)
    before = await measure_bounds_clock(serial, adb=adb_path)
    staging = pathlib.Path(tempfile.mkdtemp(prefix=".tap-bounds-", dir=output.parent))
    parts = Parts(staging)
    daemon = Daemon(endpoint)
    ready = asyncio.Event()
    video = asyncio.create_task(_video(daemon, serial, parts, ready))
    closed = False

    try:
        await _wait_or_video(video, ready.wait(), timeout=20)
        async with capture:
            await _wait_or_video(video, capture.wait_ready())
            await _wait_or_video(video, asyncio.sleep(duration))
        video.cancel()
        await asyncio.gather(video, return_exceptions=True)
        closed = True
        parts.close()
        data = await capture.collect()
        after = await measure_bounds_clock(serial, adb=adb_path)
        (staging / "bounds.jsonl").write_bytes(data)
        (staging / "timeline.json").write_text(
            json.dumps(_timeline(parts, package, before, after), indent=2) + "\n"
        )
        if output.exists():
            raise FileExistsError(output)
        staging.rename(output)
        with contextlib.suppress(RuntimeError, TimeoutError, OSError):
            await capture.discard()
    finally:
        if not video.done():
            video.cancel()
        await asyncio.gather(video, return_exceptions=True)
        await daemon.close()
        if not closed:
            with contextlib.suppress(Exception):
                parts.close()
        if staging.exists():
            shutil.rmtree(staging)


def main(argv: list[str] | None = None) -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument(
        "--package", required=True, help="debuggable app's application ID"
    )
    parser.add_argument("--seconds", type=float, default=15)
    parser.add_argument(
        "--output", type=pathlib.Path, required=True, help="new output directory"
    )
    parser.add_argument(
        "--adb", default="adb", help="ADB executable on the daemon host"
    )
    args = parser.parse_args(argv)
    if not re.fullmatch(
        r"[a-zA-Z][a-zA-Z0-9_]*(?:\.[a-zA-Z][a-zA-Z0-9_]*)+", args.package
    ):
        parser.error("--package must be an Android application ID")
    if not 0 < args.seconds <= 1800:
        parser.error("--seconds must be greater than zero and at most 1800")
    try:
        asyncio.run(
            record(
                args.serial,
                args.package,
                args.seconds,
                args.output.absolute(),
                args.adb,
            )
        )
    except (
        RuntimeError,
        OSError,
        ValueError,
        TimeoutError,
        ConnectError,
        TapError,
    ) as error:
        parser.exit(1, f"tap-record-bounds: {error}\n")
    print(args.output)


if __name__ == "__main__":
    main()
