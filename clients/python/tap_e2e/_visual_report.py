"""Per-attempt visual evidence collected through the original command RPC."""
from __future__ import annotations

import io
import json
from threading import Lock
from time import monotonic_ns
from zipfile import ZIP_STORED, ZipFile

from .visual import VisualFrame, VisualStep, _VisualCapture

LIMIT = 40


def _frame(archive: ZipFile, index: int, visual: VisualFrame | None, tap: bool) -> dict | None:
    if visual is None:
        return None
    path = f"frames/{index}.jpg"
    archive.writestr(path, visual.jpeg)
    return {
        "path": path,
        "phase": "before_action" if tap else "after_check",
        "screen_width": visual.screen_width,
        "screen_height": visual.screen_height,
        "targets": [
            {"left": b.left, "top": b.top, "right": b.right, "bottom": b.bottom} for b in visual.targets
        ],
        "touch": (
            {"x": visual.touch[0], "y": visual.touch[1]} if visual.touch is not None else None
        ),
    }


class VisualReport:
    def __init__(self) -> None:
        self._lock = Lock()
        self._count = 0
        self._finished = False
        self._started = monotonic_ns()
        self._starts: list[int] = []
        self._steps: dict[int, VisualStep] = {}

    @property
    def capture(self) -> _VisualCapture:
        return _VisualCapture(self.reserve, self.record)

    def reserve(self) -> int | None:
        with self._lock:
            if self._finished:
                return None
            self._count += 1
            if self._count > LIMIT:
                return None
            self._starts.append((monotonic_ns() - self._started) // 1000)
            return self._count

    def record(self, step: VisualStep) -> None:
        with self._lock:
            if not self._finished:
                self._steps[step.index] = step

    def archive(self, identity: str, outcome: str) -> bytes | None:
        with self._lock:
            if self._finished:
                return None
            self._finished = True
            requested = self._count
            starts, self._starts = self._starts, []
            steps, self._steps = self._steps, {}
        if not requested:
            return None
        output = io.BytesIO()
        timeline = []
        with ZipFile(output, "w", compression=ZIP_STORED) as archive:
            for index, started_us in enumerate(starts, start=1):
                step = steps.get(index)
                entry: dict[str, object] = {
                    "index": index, "started_us": started_us, "result_received": step is not None,
                }
                if step is not None:
                    entry.update(
                        operation=step.operation,
                        description=step.description[:1024],
                        serial=step.serial,
                        generation=step.generation,
                        duration_ms=step.duration_ms,
                        error=step.error.value if step.error is not None else None,
                        match_count=step.match_count,
                        observed_text=step.observed_text,
                        frame=_frame(archive, index, step.frame, step.operation == "tap"),
                    )
                timeline.append(entry)
            archive.writestr("timeline.json", json.dumps({
                "schema": "tap-visual/1",
                "identity": identity,
                "outcome": outcome,
                "capture_limit": LIMIT,
                "omitted_steps": requested - len(starts),
                "steps": timeline,
            }, ensure_ascii=False) + "\n")
        return output.getvalue()
