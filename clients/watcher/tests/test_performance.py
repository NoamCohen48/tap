"""The back end follows the performance captures of every attached device."""

from __future__ import annotations

import asyncio
from unittest.mock import Mock

import pytest
from connectrpc.code import Code
from connectrpc.errors import ConnectError
from connectrpc.request import RequestContext
from fakes import FakeDaemon, attached, samples, serve, until
from tap_e2e.proto import client_connection_pb2 as connection

from tap_watcher._gen import watcher_pb2 as pb
from tap_watcher.recordings import Library
from tap_watcher.service import Watcher


def told(records) -> list[tuple[int, str, int]]:
    return [
        (
            r.seq,
            r.WhichOneof("sample"),
            getattr(r, r.WhichOneof("sample")).host_monotonic_ns,
        )
        for r in records
    ]


def test_a_page_gets_each_sample_once_even_when_the_daemon_stream_breaks(tmp_path):
    async def scenario():
        daemon = FakeDaemon()
        # The frame without a host time has no place on the timeline.
        daemon.sampled("a1", samples(frames=(30, 0), memory=(20,)))
        daemon.push(attached("a1", "serial"))
        server, endpoint = await serve(daemon)
        watcher = Watcher(Library(tmp_path), endpoint)
        await watcher.start()
        ctx = Mock(spec=RequestContext)
        hub = watcher.performance
        try:
            await until(lambda: hub._device("serial").seq == 2)
            assert hub.capturing("serial") and not hub.capturing("other")
            stream = watcher.watch_performance(
                pb.WatchPerformanceRequest(serial="serial"), ctx
            )
            first = await anext(stream)
            assert told(first.records) == [(1, "memory", 20), (2, "frame", 30)]
            assert {(r.clock_id, r.package_name) for r in first.records} == {
                ("clock", "com.example")
            }

            # The stream breaks: the new one starts at the capture's first sample again.
            hub._following["a1"].cancel()
            await until(lambda: "a1" not in hub._following)
            assert not hub.capturing("serial")
            state: dict = {}
            reading = asyncio.create_task(hub._read("a2", "again", state))
            daemon.sampled("a2", samples(frames=(30,)))
            await until(lambda: hub._device("again").seq == 1)
            reading.cancel()
            await asyncio.gather(reading, return_exceptions=True)
            daemon.sampled("a2", samples(frames=(40,), finished=True))
            daemon.sampled("a2", samples(number=2, frames=(50,)))
            reading = asyncio.create_task(hub._read("a2", "again", state))
            await until(lambda: hub._device("again").seq == 3)
            assert hub.capturing("again")
            daemon.sampled("a2", samples(number=2, finished=True))
            await until(lambda: not hub.capturing("again"))
            daemon.sampled("a2", None)  # Detached: the stream ends normally.
            await reading
            assert told(hub._device("again").records) == [
                (1, "frame", 30),
                (2, "frame", 40),
                (3, "frame", 50),
            ]
            await stream.aclose()

            with pytest.raises(ConnectError) as refused:
                await anext(
                    watcher.watch_performance(pb.WatchPerformanceRequest(), ctx)
                )
            assert refused.value.code == Code.INVALID_ARGUMENT
        finally:
            await watcher.close()
            await server.stop(0)

    asyncio.run(scenario())


def test_a_daemon_that_fails_is_read_again_without_repeating_samples(tmp_path):
    async def scenario():
        daemon = FakeDaemon()
        daemon.sampled("a1", samples(frames=(10, 20)))
        daemon.snapshot = [
            connection.ConnectionEntry(
                client_connection_id="c1",
                name="suite",
                attached_devices=[
                    connection.AttachedDeviceEntry(
                        attached_device_id="a1", serial="serial"
                    )
                ],
            )
        ]
        server, endpoint = await serve(daemon)
        watcher = Watcher(Library(tmp_path), endpoint)
        await watcher.start()
        hub = watcher.performance
        try:
            await until(lambda: hub._device("serial").seq == 2)
            daemon.sampled("a1", RuntimeError("gone for a moment"))
            await until(lambda: len(daemon.performance_calls) == 2)
            daemon.sampled("a1", samples(frames=(30,)))
            await until(lambda: hub._device("serial").seq == 3)
            assert [ns for _, _, ns in told(hub._device("serial").records)] == [
                10,
                20,
                30,
            ]
        finally:
            await watcher.close()
            await server.stop(0)

    asyncio.run(scenario())
