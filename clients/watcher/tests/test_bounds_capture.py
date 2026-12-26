import asyncio
import sys

import pytest
from tap_watcher.bounds_capture import BoundsCapture, BoundsChunk


def test_bounds_capture_can_tail_and_collect_without_consuming_trace(
    tmp_path, monkeypatch
):
    directory = tmp_path / "files" / "tap-bounds"
    directory.mkdir(parents=True)
    monkeypatch.chdir(tmp_path)
    fake_adb = tmp_path / "adb"
    fake_adb.write_text(
        f"#!{sys.executable}\n"
        "import os, shlex, sys\n"
        "args = sys.argv[3:]\n"
        "if args == ['shell', 'am', 'get-current-user']:\n"
        "    print(0)\n"
        "else:\n"
        "    os.execvp('sh', ['sh', '-c', shlex.split(args[-1])[-1]])\n"
    )
    fake_adb.chmod(0o755)

    def new_capture():
        return BoundsCapture("fixture", "test.fixture", adb=str(fake_adb))

    async def exercise():
        capture = new_capture()
        payload = b'{"type":"header"}\n{"type":"sample"}\n'
        with pytest.raises(AttributeError):
            capture.id = "other"  # type: ignore[misc]
        async with capture:
            assert (directory / "capture").read_text() == capture.id
            with pytest.raises(RuntimeError):
                await new_capture().start()
            assert (directory / "capture").read_text() == capture.id
            assert await capture.read() == BoundsChunk(b"", 0, False)
            partial = directory / f"{capture.id}.partial"
            partial.write_bytes(payload)
            chunk = await capture.read(limit=7)
            assert chunk == BoundsChunk(payload[:7], 7, False)
            assert (await capture.read(0, 7)) == chunk
            records = capture.records()
            assert await anext(records) == {"type": "header"}
            assert await anext(records) == {"type": "sample"}
        assert not (directory / "capture").exists()
        with pytest.raises(RuntimeError, match="not finalized"):
            await capture.discard()
        with pytest.raises(TimeoutError, match="stopped producing data"):
            await anext(capture.records(idle_timeout=0.001))
        final = partial.with_suffix(".jsonl")
        partial.rename(final)
        assert await capture.read(7) == BoundsChunk(payload[7:], len(payload), True)
        with pytest.raises(StopAsyncIteration):
            await anext(records)
        # Bound the polling time without counting how long the caller handles a record.
        follow = capture.records(idle_timeout=1)
        original_read = capture.read

        async def one_record_at_a_time(offset):
            return await original_read(offset, limit=len(b'{"type":"header"}\n'))

        with monkeypatch.context() as patch:
            patch.setattr(capture, "read", one_record_at_a_time)
            assert await anext(follow) == {"type": "header"}
            await asyncio.sleep(1.01)
            assert await anext(follow) == {"type": "sample"}
            await follow.aclose()
        assert await capture.collect() == payload
        await capture.discard()
        assert not final.exists()
        with pytest.raises(RuntimeError, match="discarded"):
            await capture.read()

        immediate = new_capture()
        await immediate.start()
        stopping = asyncio.create_task(immediate.stop())
        await asyncio.sleep(0.03)
        assert (directory / "capture").read_text() == immediate.id
        (directory / f"{immediate.id}.jsonl").write_bytes(
            b'{"type":"header"}\n{"type":"end"}\n'
        )
        await stopping
        assert await immediate.collect() == b'{"type":"header"}\n{"type":"end"}\n'

        async def slow_read(*args, **kwargs):
            await asyncio.sleep(30)

        monkeypatch.setattr(immediate, "_read", slow_read)
        with pytest.raises(TimeoutError, match="did not finalize"):
            await asyncio.wait_for(immediate.collect(timeout=0.02), 1)

        cancelling = new_capture()
        marker_created = asyncio.Event()
        original = cancelling._adb.private

        async def slow_start(script):
            result = await original(script)
            if "set -C" in script:
                marker_created.set()
                await asyncio.sleep(30)
            return result

        monkeypatch.setattr(cancelling._adb, "private", slow_start)
        starting = asyncio.create_task(cancelling.start())
        await asyncio.wait_for(marker_created.wait(), 2)
        starting.cancel()
        with pytest.raises(asyncio.CancelledError):
            await starting
        assert not (directory / "capture").exists()

        stopping_capture = new_capture()
        await stopping_capture.start()
        waiting_for_ready = asyncio.Event()

        async def slow_ready(*, timeout):
            waiting_for_ready.set()
            await asyncio.sleep(30)

        monkeypatch.setattr(stopping_capture, "wait_ready", slow_ready)
        stopping = asyncio.create_task(stopping_capture.stop())
        await asyncio.wait_for(waiting_for_ready.wait(), 2)
        stopping.cancel()
        with pytest.raises(asyncio.CancelledError):
            await stopping
        assert not (directory / "capture").exists()

    asyncio.run(exercise())


def test_watch_video_exposes_original_messages_and_cancels_when_closed(monkeypatch):
    from tap_e2e.client import Endpoint, TapClient
    from tap_e2e.proto import WatchVideoResponse

    response = WatchVideoResponse()
    response.header.stream_id = "one"

    class Call:
        cancelled = False

        def __iter__(self):
            yield response

        def cancel(self):
            self.cancelled = True

    call = Call()

    def watch(request, *, timeout):
        assert request.serial == "fixture"
        assert timeout == 5
        return call

    with TapClient(Endpoint("localhost:1", None)) as client:
        monkeypatch.setattr(client.watch_stub, "WatchVideo", watch)
        stream = client.watch_video("fixture", timeout=5)
        assert next(stream) is response
        stream.close()
    assert call.cancelled
