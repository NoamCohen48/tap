"""The time a whole goal has: one clock for the model, the device calls and the replay."""

from __future__ import annotations

import time

from .core import AgentError


class OutOfTime(AgentError):
    def __init__(self) -> None:
        super().__init__("the goal ran out of time (--timeout)")


class Deadline:
    def __init__(self, seconds: float):
        self._end = time.monotonic() + seconds

    @property
    def left(self) -> float:
        return max(0.0, self._end - time.monotonic())

    def check(self) -> None:
        if not self.left:
            raise OutOfTime()
