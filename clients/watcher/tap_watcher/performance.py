"""Performance samples: one daemon `WatchPerformance` stream per attached device.

Only what a test's own capture (`StartPerformanceCapture`) reads: the watcher starts none.
"""

from __future__ import annotations

from collections import Counter
from typing import Any

from ._gen import watcher_pb2 as pb
from .activity import ActivityHub
from .attachments import AttachmentHub
from .daemon import Daemon

# Samples kept per serial: about 25 minutes of frames at 60 Hz.
HISTORY = 100_000
# How long after a frame was drawn its sample can still arrive: the longest usual read interval
# of a capture (0.5 s), the daemon's polling and the transport.
LAG_S = 1.0


class PerformanceHub(AttachmentHub[pb.PerformanceRecord]):
    what = "performance samples"

    def __init__(self, daemon: Daemon, activity: ActivityHub) -> None:
        super().__init__(daemon, activity, HISTORY)
        # Serials with a capture that is still running, and the attachment it runs on.
        self._capturing: dict[str, str] = {}

    def capturing(self, serial: str) -> bool:
        return serial in self._capturing

    @staticmethod
    def time_ns(record: pb.PerformanceRecord) -> int:
        """When the frame was due, or when the daemon got the other samples."""
        kind = record.WhichOneof("sample")
        return getattr(record, kind).host_monotonic_ns if kind else 0

    async def _read(self, attached_id: str, serial: str, state: dict[str, Any]) -> None:
        # A stream starts again at its capture's first sample: skip what an earlier one gave.
        read: Counter[tuple[int, str]] = Counter()
        seen: Counter[tuple[int, str]] = state.setdefault("seen", Counter())
        try:
            async for response in self._daemon.watch_performance(attached_id):
                number, samples = response.capture_number, response.samples
                if number and not samples.finished_monotonic_ns:
                    self._capturing[serial] = attached_id
                elif self._capturing.get(serial) == attached_id:
                    del self._capturing[serial]
                records: list[pb.PerformanceRecord] = []
                for kind, values in (
                    ("display_refresh", samples.display_refresh),
                    ("frame", samples.frames),
                    ("memory", samples.memory),
                    ("process", samples.process),
                    ("event", samples.events),
                ):
                    key = (number, kind)
                    for value in values:
                        read[key] += 1
                        if read[key] <= seen[key]:
                            continue
                        seen[key] += 1
                        # A frame the daemon could not place on its own clock has no place on
                        # the timeline either.
                        if value.host_monotonic_ns:
                            records.append(
                                pb.PerformanceRecord(
                                    clock_id=samples.clock_id,
                                    package_name=samples.package_name,
                                    **{kind: value},
                                )
                            )
                for record in sorted(records, key=self.time_ns):
                    self._append(serial, record)
        finally:
            if self._capturing.get(serial) == attached_id:
                del self._capturing[serial]
