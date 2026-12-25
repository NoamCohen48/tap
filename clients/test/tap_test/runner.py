"""What tap-test needs from a test runner, and the runner as a process whose events are read."""

from __future__ import annotations

import asyncio
import codecs
import collections
import contextlib
import os
import pathlib
import signal
import tempfile
from collections.abc import Callable, Mapping, Sequence
from dataclasses import dataclass, field
from typing import Protocol

from .events import Event, read

# How long the runner may clean up (give its devices back) before it is ended.
STOP_GRACE_S = 10.0
KILL_GRACE_S = 3.0
OUTPUT_CHARS = 1024 * 1024
_POLL_S = 0.05


@dataclass(frozen=True)
class Start:
    """One way to start a runner."""

    command: Sequence[str]
    shown: str
    """The command as the user would type it."""
    environment: Mapping[str, str] = field(default_factory=dict)
    """On top of tap-test's own."""
    interrupt_all: bool = True
    """Stop interrupts the processes it started too, as Ctrl-C in a terminal does."""


class Runner(Protocol):
    """How the tests of a project are listed and run. It is fixed when tap-test starts: the page adds
    ids of listed tests to it, no more. What it starts tells what happens as ``events``."""

    @property
    def name(self) -> str:
        """The start of a sentence about it."""
        ...

    @property
    def directory(self) -> pathlib.Path:
        """Where it starts."""
        ...

    @property
    def watch(self) -> Sequence[str]:
        """Patterns of the files whose change makes results old."""
        ...

    def watched_folder(self, root: pathlib.Path) -> pathlib.Path:
        """What ``watch`` is relative to; ``root`` is the project's."""
        ...

    def list(self) -> Start: ...

    def run(self, test_ids: Sequence[str] | None, root: pathlib.Path) -> Start:
        """Runs these tests, or all of them. ``root`` is the project's, as its ``Session`` told."""
        ...

    def unlisted(self, test_id: str) -> tuple[str, str]:
        """Name and file of a test that ran without being in the list."""
        ...


@dataclass
class Output:
    """The end of what the runner printed."""

    limit: int = OUTPUT_CHARS
    cut: bool = False
    _pieces: collections.deque[str] = field(default_factory=collections.deque)
    _size: int = 0

    def add(self, piece: str) -> None:
        self._pieces.append(piece)
        self._size += len(piece)
        while self._size > self.limit and len(self._pieces) > 1:
            self._size -= len(self._pieces.popleft())
            self.cut = True

    def text(self) -> str:
        return "".join(self._pieces)


class Process:
    """One start of the runner: ``run`` returns its exit code after passing every event on."""

    def __init__(self, start: Start, directory: pathlib.Path, environment: Mapping[str, str]) -> None:
        self.start = start
        self.output = Output()
        self._directory = directory
        self._environment = environment
        self._process: asyncio.subprocess.Process | None = None
        self._stopping: asyncio.Task[None] | None = None
        self._stop_asked = False

    async def run(self, on_event: Callable[[Event], None]) -> int:
        with tempfile.TemporaryDirectory(prefix="tap-test-") as scratch:
            events = pathlib.Path(scratch, "events.jsonl")
            events.touch()
            environment = {**self._environment, **self.start.environment, "TAP_TEST_EVENTS": str(events)}
            # A session of its own: Ctrl-C in tap-test's terminal reaches it once, through stop().
            self._process = process = await asyncio.create_subprocess_exec(
                *self.start.command, cwd=self._directory, env=environment, stdin=asyncio.subprocess.DEVNULL,
                stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.STDOUT, start_new_session=True,
            )
            if self._stop_asked:
                self.stop()
            reading = asyncio.create_task(self._read(process))
            try:
                with events.open("rb") as lines:
                    rest = b""
                    while True:
                        # Not process.wait(): it also waits for every child that holds the output open.
                        ended = process.returncode is not None
                        rest = _pass_on(rest + lines.read(), on_event)
                        if ended:
                            if rest.strip() and not self._stop_asked:  # a last line without its end
                                on_event(read(rest.decode("utf-8", "replace")))
                            break
                        await asyncio.sleep(_POLL_S)
                if self._stopping is not None and self.start.interrupt_all:
                    while not self._stopping.done() and self._signal(0):
                        await asyncio.sleep(_POLL_S)
                # What a child it left behind still prints is not waited for.
                await asyncio.wait({reading}, timeout=1)
                assert process.returncode is not None
                return process.returncode
            finally:
                reading.cancel()
                if process.returncode is None:
                    self._signal(signal.SIGKILL)
                    while process.returncode is None:
                        await asyncio.sleep(_POLL_S)
                if self._stopping is not None:
                    self._stopping.cancel()

    def stop(self) -> None:
        """Asks the runner to stop as Ctrl-C does; ends it when it does not. Returns at once."""
        self._stop_asked = True
        if self._process is not None and self._stopping is None:
            self._stopping = asyncio.get_running_loop().create_task(self._stop(self._process))

    async def _stop(self, process: asyncio.subprocess.Process) -> None:
        if self.start.interrupt_all:
            self._signal(signal.SIGINT)
        else:
            with contextlib.suppress(ProcessLookupError):
                process.send_signal(signal.SIGINT)
        await asyncio.sleep(STOP_GRACE_S)
        self._signal(signal.SIGTERM)
        await asyncio.sleep(KILL_GRACE_S)
        self._signal(signal.SIGKILL)

    def _signal(self, number: int) -> bool:
        """To the command and what it started, also once the command itself has ended; False when
        none of them is left."""
        assert self._process is not None
        try:
            os.killpg(self._process.pid, number)
        except (ProcessLookupError, PermissionError):
            return False
        return True

    async def _read(self, process: asyncio.subprocess.Process) -> None:
        assert process.stdout is not None
        decoder = codecs.getincrementaldecoder("utf-8")("replace")  # a read can end inside a character
        while piece := await process.stdout.read(65536):
            self.output.add(decoder.decode(piece))


def _pass_on(data: bytes, on_event: Callable[[Event], None]) -> bytes:
    """Passes every complete line on and returns the rest."""
    *lines, rest = data.split(b"\n")
    for line in lines:
        if line.strip():
            on_event(read(line.decode("utf-8", "replace")))
    return rest
