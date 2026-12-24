"""The screen before and after each action: which frames they are, and that they outlive video."""

from __future__ import annotations

import asyncio
import contextlib
import io
from unittest.mock import Mock

import av
import pytest
from connectrpc.request import RequestContext
from fakes import FakeDaemon, encoded, event, serve, until
from starlette.testclient import TestClient
from tap_e2e.proto import command_pb2 as command
from tap_e2e.proto import evidence_pb2 as evidence
from tap_e2e.proto import watch_pb2 as watch

from tap_watcher._gen import watcher_pb2 as pb
from tap_watcher.pictures import Decoder, PictureStore, sketch
from tap_watcher.recordings import Library
from tap_watcher.server import create_app
from tap_watcher.service import Watcher

MS = 1_000_000


def brightness(jpeg: bytes) -> int:
    with av.open(io.BytesIO(jpeg), format="jpeg_pipe") as container:
        picture = next(container.decode(video=0))
        assert isinstance(picture, av.VideoFrame)
        return bytes(picture.planes[0])[0]


def entries(count: int = 9, keyint: int = 4):
    lumas = [40 + 20 * i for i in range(count)]
    header, frames = encoded(
        [i * 100_000 for i in range(count)], keyint=keyint, lumas=lumas
    )
    return [(header, frame) for frame in frames]


def test_the_decoder_gives_each_frame_in_any_order():
    frames = entries()
    decoder = Decoder()
    seen = {}
    # Forward, the same again, across a key frame, and back.
    for index in (1, 2, 2, 7, 0, 8):
        decoded = decoder.picture(frames, index)
        assert decoded is not None
        seen[index] = brightness(decoded[0])
    assert sorted(seen, key=lambda i: seen[i]) == [0, 1, 2, 7, 8]


def test_the_store_drops_the_oldest_over_its_budget():
    store = PictureStore(max_bytes=10)
    for name in "abc":
        store.put(name, b"xxxx")
    assert "a" not in store and "b" in store and "c" in store and store.bytes == 8
    store.put("b", b"xxxx")  # used again: now the newest
    store.put("d", b"xxxx")
    assert "c" not in store and "b" in store


def test_the_same_screen_encoded_again_is_no_change():
    # Two key frames of one screen, a slightly brighter one, and another screen.
    header, frames = encoded(
        [i * 100_000 for i in range(4)], 96, 192, keyint=1, lumas=[80, 80, 83, 140]
    )
    store, decoder = PictureStore(), Decoder()
    for index in range(4):
        decoded = decoder.picture([(header, frame) for frame in frames], index)
        assert decoded is not None
        store.put(str(index), *decoded)
        # Evidence arrives as a JPEG: the same screen looks the same either way.
        store.put(f"jpeg {index}", decoded[0], sketch(decoded[0]))
        assert not store.differ(str(index), f"jpeg {index}")
    assert not store.differ("0", "1") and not store.differ("0", "2")
    assert store.differ("0", "3") and not store.differ("3", "3")
    # A picture that does not decode has no sketch: another frame then counts as a change.
    assert sketch(b"not a picture") == b""


@contextlib.asynccontextmanager
async def running(tmp_path, daemon: FakeDaemon):
    server, endpoint = await serve(daemon)
    watcher = Watcher(Library(tmp_path), endpoint)
    await watcher.start()
    try:
        await until(lambda: watcher.activity.connected)
        yield watcher
    finally:
        await watcher.close()
        await server.stop(0)


async def pictures(stream, wanted: int) -> pb.ActionPictures:
    """The first update with both pictures of event [wanted]."""
    while True:
        update = await asyncio.wait_for(anext(stream), 5)
        kept = update.pictures
        if (
            update.HasField("pictures")
            and kept.event_seq == wanted
            and kept.HasField("before")
            and kept.HasField("after")
        ):
            return kept


async def from_video(tmp_path):
    daemon = FakeDaemon()
    daemon.video = encoded(
        [i * 100_000 for i in range(20)], lumas=[40 + 10 * i for i in range(20)]
    )
    ctx = Mock(spec=RequestContext)
    async with running(tmp_path, daemon) as watcher:
        request = pb.WatchDeviceRequest(serial="serial")
        stream = watcher.watch_device(request, ctx)
        async for update in stream:
            if any(got.frame.seq == 20 for got in update.video.updates):
                break
        # A tap, a wait the test makes after it, and the next tap 600 ms after the first.
        waited = watch.Activity(client_connection_id="c1")
        waited.call_started.call.CopyFrom(event(2, "serial", 260 * MS, 0).event)
        waited.call_started.call.command.wait_visible.SetInParent()
        second = watch.Activity(client_connection_id="c1")
        second.call_started.call.CopyFrom(event(3, "serial", 850 * MS, 0).event)
        second.call_started.call.command.tap.SetInParent()
        daemon.push(waited)
        daemon.push(second)
        daemon.push(event(1, "serial", 120 * MS, 250 * MS))
        first = await pictures(stream, 1)
        assert first.client_connection_id == "c1"
        assert first.before.offset_ms == -20 and first.after.offset_ms == 550
        assert first.before.source == pb.PICTURE_SOURCE_VIDEO
        assert (first.before.width, first.before.height) == (32, 48)
        jpegs = [watcher.pictures.store.get(p.id) for p in (first.before, first.after)]
        assert jpegs[0] and jpegs[1] and brightness(jpegs[0]) < brightness(jpegs[1])
        assert first.changed
        # Nothing changed on screen between these: one picture, not two.
        daemon.push(event(4, "serial", 1_950 * MS, 1_960 * MS))
        still = await pictures(stream, 4)
        assert still.before.id == still.after.id and not still.changed
        await stream.aclose()

        # A page opened later still gets them, whatever became of the video.
        watcher.video.feeds["serial"].history.segments.clear()
        again = watcher.watch_device(request, ctx)
        assert (await pictures(again, 1)).before.id == first.before.id
        await again.aclose()
        status = await watcher.status(pb.StatusRequest(), ctx)
        assert 0 < status.pictures.bytes < status.pictures.max_bytes


def test_pictures_are_the_frames_around_an_action_and_outlive_the_video(tmp_path):
    asyncio.run(from_video(tmp_path))


async def from_evidence(tmp_path):
    """Nobody watches the device: the driver's own pictures are still kept."""
    daemon = FakeDaemon()
    shot = evidence.GetEvidenceResponse(jpeg=b"\xff\xd8 the failure \xff\xd9")
    shot.evidence.clock_id = "clock"
    shot.evidence.image_width, shot.evidence.image_height = 360, 640
    shot.evidence.image.captured_monotonic_ns = 300 * MS
    shot.evidence.target.bounds.add(left=100, top=200, right=300, bottom=400)
    shot.screen.display_width, shot.screen.display_height = 1000, 2000
    daemon.evidence["e1"] = shot
    async with running(tmp_path, daemon) as watcher:
        failed = event(1, "serial", 100 * MS, 250 * MS, failed=True)
        failed.event.command.tap.SetInParent()
        failed.event.evidence.after_evidence_id = "e1"
        failed.event.evidence.before_evidence_id = "gone"
        assert failed.event.error.code == command.ERR_NOT_FOUND
        daemon.push(failed)
        await until(lambda: watcher.pictures.store.bytes)
        stream = watcher.pictures.read("serial")
        kept = await anext(stream)
        await stream.aclose()
        assert not kept.HasField("before") and not kept.HasField("changed")
        assert kept.after.source == pb.PICTURE_SOURCE_EVIDENCE
        assert kept.after.offset_ms == 50
        assert kept.after.targets[0].left == pytest.approx(0.1)
        assert kept.after.targets[0].bottom == pytest.approx(0.2)
        assert "WatchVideo" not in {name for name, _ in daemon.calls}


def test_evidence_is_kept_for_a_device_nobody_watches(tmp_path):
    asyncio.run(from_evidence(tmp_path))


def test_a_picture_needs_the_login_and_is_not_written_to_the_browser_cache(tmp_path):
    watcher = Watcher(Library(tmp_path))
    watcher.pictures.store.put("abc", b"jpeg")
    app = create_app("token", watcher)
    client = TestClient(app, base_url="http://127.0.0.1")
    assert client.get("/pictures/abc").status_code == 401
    client.get("/login?t=token", follow_redirects=False)
    found = client.get("/pictures/abc")
    assert found.content == b"jpeg" and found.headers["cache-control"] == "no-store"
    assert found.headers["content-type"] == "image/jpeg"
    assert client.get("/pictures/other").status_code == 404
