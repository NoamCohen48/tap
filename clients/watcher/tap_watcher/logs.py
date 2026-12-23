"""Device logs: one daemon `WatchLog` stream per attached device, kept per serial."""

from __future__ import annotations

from typing import Any

from tap_e2e.proto import device_log_pb2 as device_log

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
            lost = state.get("lost", 0) + response.dropped
            if lost and response.entries:
                # Kept in the log at the place it is missing, for pages and saved recordings.
                following = response.entries[0]
                gap = device_log.LogEntry(
                    host_time_ms=following.host_time_ms,
                    host_monotonic_ns=following.host_monotonic_ns,
                    gap=f"the daemon had already dropped {lost} entries when the watcher read them",
                )
                self._append(serial, pb.LogRecord(clock_id=clock_id, entry=gap))
                lost = 0
            state["lost"] = lost
            for entry in response.entries:
                state["cursor"] = entry.cursor
                self._append(serial, pb.LogRecord(clock_id=clock_id, entry=entry))
