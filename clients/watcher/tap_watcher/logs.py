"""Device logs: one daemon `WatchLog` stream per attached device, kept per serial."""

from __future__ import annotations

from typing import Any

from ._gen import watcher_pb2 as pb
from .activity import ActivityHub
from .attachments import AttachmentHub
from .daemon import Daemon

# Entries kept per serial (the daemon keeps 16 MiB per attachment itself).
HISTORY = 50_000


class LogHub(AttachmentHub[pb.LogRecord]):
    what = "device logs"

    def __init__(self, daemon: Daemon, activity: ActivityHub) -> None:
        super().__init__(daemon, activity, HISTORY)

    @staticmethod
    def time_ns(record: pb.LogRecord) -> int:
        """When the daemon got it."""
        return record.entry.host_monotonic_ns

    async def _read(self, attached_id: str, serial: str, state: dict[str, Any]) -> None:
        async for response in self._daemon.watch_log(
            attached_id, state.get("cursor", 0)
        ):
            clock_id = response.clock_id or state.get("clock_id", "")
            state["clock_id"] = clock_id
            for entry in response.entries:
                state["cursor"] = entry.cursor
                self._append(serial, pb.LogRecord(clock_id=clock_id, entry=entry))
