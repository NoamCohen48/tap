"""The project's tests and what became of them. Two sources are put together here: the runner, which
knows every test and its result, and the daemon, which knows what a test did on its devices, also
when someone else started it."""

from __future__ import annotations

import asyncio
import contextlib
import logging
import os
import pathlib
import re
import time
from collections.abc import Iterable, Sequence
from dataclasses import dataclass, field

from tap_e2e import run_files
from tap_e2e.proto import event_log_pb2 as event_log
from tap_e2e.proto import history_pb2 as history
from tap_e2e.proto import test_pb2 as test
from tap_e2e.proto import watch_pb2 as watch

from . import events, files
from ._gen import test_ui_pb2 as pb
from .attempts import Attempt, Capture, ScreenStore
from .daemon import Daemon, DaemonError
from .notify import Changing
from .runner import Output, Process, Runner

_log = logging.getLogger(__name__)
# How often the project's files are looked at.
LOOK_S = 0.5
RECONNECT_S = 2.0
# The last screen is read while the device is given back, so it can come this long after the test.
CLOSING_MS = 5_000
_MAX_SOURCE = 2 * 1024 * 1024
_PACKAGE = re.compile(r"[A-Za-z]\w*(\.[A-Za-z]\w*)+", re.ASCII)
_OUTCOMES = {
    "passed": test.TEST_OUTCOME_PASSED, "failed": test.TEST_OUTCOME_FAILED, "skipped": test.TEST_OUTCOME_SKIPPED,
}


class Refused(Exception):
    """The page asked for something that cannot be done now."""


class Unknown(Exception):
    """The page named something that is not there."""


@dataclass
class Item:
    """A test of the list."""

    id: str
    name: str
    file: str
    line: int = 0
    group: str = ""
    uses_device: bool = False
    activity: pb.Activity = pb.ACTIVITY_NONE


@dataclass
class _Collected:
    items: dict[str, Item] = field(default_factory=dict)
    errors: list[pb.CollectError] = field(default_factory=list)
    listed: bool = False


def now_ms() -> int:
    return int(time.time() * 1000)


def package_names(names: Iterable[str]) -> list[str]:
    """Valid app packages, once each; ``ValueError`` names the first that is not one."""
    cleaned = list(dict.fromkeys(name.strip() for name in names if name.strip()))
    for name in cleaned:
        if not _PACKAGE.fullmatch(name):
            raise ValueError(f"{name!r} is not an app package, such as com.example.shop")
    return cleaned


class Project:
    def __init__(
        self, runner: Runner, daemon: Daemon, apps: Sequence[str] = (), also_watch: Sequence[pathlib.Path] = (),
    ) -> None:
        self.runner = runner
        self.daemon = daemon
        self.root = runner.directory
        self.apps = package_names(apps)
        self._apps_chosen = bool(self.apps)
        self._watched = files.matcher(runner.watch)
        self._also_watch = tuple(also_watch)
        self.changing = Changing()
        self.store = ScreenStore()
        self.items: dict[str, Item] = {}
        self.attempts: dict[str, Attempt] = {}
        self.collect_errors: list[pb.CollectError] = []
        self.runner_error = ""
        self.phase: pb.Phase = pb.PHASE_IDLE
        self.last_run: pb.Run | None = None
        self.output = Output()
        self._kept: set[str] = set()
        """Tests missing from the last list because of a file that could not be read."""
        self.on_change: set[str] = set()
        self.all_on_change = False
        self.changed_ms = 0
        self.daemon_error = "Not connected yet"
        self._process: Process | None = None
        self._job: asyncio.Task[None] | None = None
        self._changed_files = False
        self._by_tap_id: dict[str, Attempt] = {}
        self._root_known = asyncio.Event()
        self._following: list[asyncio.Task[None]] = []
        self._tasks: set[asyncio.Task[None]] = set()
        self._fetching = asyncio.Semaphore(4)

    # -- lifetime

    async def start(self) -> None:
        self._begin(self._collect())
        self._following = [asyncio.create_task(self._follow_daemon()), asyncio.create_task(self._follow_files())]

    async def close(self) -> None:
        """Stops the runner first, and waits for it: its devices are given back."""
        for task in self._following:
            task.cancel()
        if self._process is not None:
            self._process.stop()
        if self._job is not None:
            await asyncio.gather(self._job, return_exceptions=True)
        for task in self._tasks:
            task.cancel()
        await asyncio.gather(*self._following, *self._tasks, return_exceptions=True)
        await self.daemon.close()

    # -- what the page asks for

    def run(self, test_ids: Sequence[str]) -> None:
        if self._busy():
            raise Refused("The runner is busy: wait for it or stop it")
        wanted = list(dict.fromkeys(test_ids))
        for test_id in wanted:
            if test_id not in self.items:
                raise Unknown(f"No test {test_id} in the list")
        self._begin(self._run(wanted or None), pb.PHASE_RUNNING)

    def stop(self) -> None:
        if self._process is not None and self.phase in (pb.PHASE_RUNNING, pb.PHASE_COLLECTING):
            self.phase = pb.PHASE_STOPPING
            self._process.stop()
            self.changing.bump()

    def refresh(self) -> None:
        if self._busy():
            raise Refused("The runner is busy: wait for it or stop it")
        self._begin(self._collect())

    def set_on_change(self, test_id: str, on: bool) -> None:
        if not test_id:
            self.all_on_change = on
        elif test_id not in self.items:
            raise Unknown(f"No test {test_id} in the list")
        elif on:
            self.on_change.add(test_id)
        else:
            self.on_change.discard(test_id)
        self.changing.bump()

    def set_apps(self, names: Sequence[str]) -> None:
        self.apps = package_names(names)
        self._apps_chosen = True
        self.changing.bump()

    def state(self) -> pb.State:
        return pb.State(
            project=self.root.name, project_dir=str(self.root), phase=self.phase,
            tests=[self._item(item) for item in self.items.values()], collect_errors=self.collect_errors,
            runner_error=self.runner_error, run=self.last_run, run_all_on_change=self.all_on_change,
            apps=self.apps, daemon_connected=not self.daemon_error, daemon_error=self.daemon_error,
        )

    def attempt(self, test_id: str) -> pb.Attempt:
        attempt = self.attempts.get(test_id)
        return attempt.message(self.store) if attempt else pb.Attempt(test_id=test_id)

    def source(self, test_id: str, file: str) -> pb.GetSourceResponse:
        attempt = self.attempts.get(test_id)
        then = attempt.sources.get(file) if attempt else None
        named = then is not None or any(item.file == file for item in self.items.values())
        current = read_source(self.root, file) if named or self._is_source(file) else None
        text = then if then is not None else current
        if text is None:
            raise Unknown(f"No source file {file} in the project")
        return pb.GetSourceResponse(text=text, changed=text != current)

    async def save(self, attempt_id: str) -> tuple[str, bytes]:
        """A run as one HTML file, and a name for it."""
        attempt = next((a for a in self.attempts.values() if a.id == attempt_id), None)
        if attempt is None:
            raise Unknown("This run is no longer shown: a newer one took its place")
        if not attempt.savable:
            raise Refused("The daemon has no finished run of this test")
        item = self.items.get(attempt.test_id)
        places = [event_log.SourceLocation(file=item.file, line=attempt.line)] if item else []
        if attempt.failure is not None:
            places += attempt.failure.source
        for call in attempt.calls:
            places += call.source
        html = await self.daemon.save_test(test.SaveTestRequest(
            test_attempt_id=attempt.tap_id, outcome=attempt.outcome, failure=attempt.failure,
            failure_text=attempt.failure_text, sources=run_files.excerpts(attempt.sources, places),
        ))
        return run_files.file_name(item.name if item else attempt.test_id), html

    def _item(self, item: Item) -> pb.TestItem:
        attempt = self.attempts.get(item.id)
        running = attempt is not None and attempt.running
        return pb.TestItem(
            id=item.id, name=item.name, group=item.group, file=item.file, line=item.line, uses_device=item.uses_device,
            activity=pb.ACTIVITY_RUNNING if running else item.activity,
            outcome=attempt.outcome if attempt else test.TEST_OUTCOME_UNSPECIFIED,
            duration_ms=attempt.duration_ms if attempt and not running else 0,
            finished_at_epoch_ms=attempt.finished_ms if attempt else 0,
            outdated=attempt is not None and attempt.started_ms < self.changed_ms,
            run_on_change=self.all_on_change or item.id in self.on_change,
        )

    # -- the runner

    def _busy(self) -> bool:
        return self._job is not None and not self._job.done()

    def _begin(self, job, phase: pb.Phase = pb.PHASE_COLLECTING) -> None:
        self.phase = phase  # at once: whoever asked sees that it began
        self._job = asyncio.create_task(self._guarded(job))
        self.changing.bump()

    async def _guarded(self, job) -> None:
        try:
            await job
        except OSError as error:  # no such command, no such folder
            self.runner_error = f"The runner did not start: {error}"
        except events.BadEvent as error:
            self.runner_error = f"{self.runner.name} reported something tap-test does not understand: {error}"
        except Exception as error:
            _log.exception("the runner's job failed")
            self.runner_error = f"tap-test could not follow the runner: {error}"
        finally:
            self._process = None
            self.phase = pb.PHASE_IDLE
            self._root_known.set()
            self.changing.bump()

    def _environment(self) -> dict[str, str]:
        environment = dict(os.environ)
        if self._apps_chosen:
            environment["TAP_SCREENS"] = ",".join(self.apps)
        return environment

    async def _collect(self) -> None:
        self.phase = pb.PHASE_COLLECTING
        found = _Collected()
        self._process = process = Process(self.runner.list(), self.runner.directory, self._environment())

        def on_event(event: events.Event) -> None:
            match event:
                case events.Session():
                    self._on_session(event)
                case events.Test():
                    found.items[event.id] = _item_of(event)
                case events.CollectError():
                    found.errors.append(pb.CollectError(file=event.file, text=event.text))
                case events.Listed():
                    found.listed = True

        exit_code = await process.run(on_event)
        if self.phase == pb.PHASE_STOPPING:
            return
        if not found.listed:
            self.collect_errors = found.errors
            self.runner_error = f"{self.runner.name} gave no full list (exit {exit_code}):\n{process.output.text().strip()}"
            return
        self.runner_error = ""
        self.collect_errors = found.errors
        broken = {error.file for error in found.errors}
        # A compiler may name a file without tests, or a folder: any test may be missing because of it.
        anywhere = not broken <= {item.file for item in (*self.items.values(), *found.items.values())}
        kept = {
            i.id: i for i in self.items.values() if i.id not in found.items and (anywhere and broken or i.file in broken)
        }
        self._kept = set(kept)
        self.items = found.items | kept
        self.on_change &= self.items.keys()
        for gone in self.attempts.keys() - self.items.keys():
            if not self.attempts[gone].running:
                self._forget(self.attempts.pop(gone))

    async def _run(self, test_ids: list[str] | None, on_change: bool = False) -> None:
        self.phase = pb.PHASE_RUNNING
        self.runner_error = ""
        selected = list(self.items) if test_ids is None else test_ids
        for test_id in selected:
            self.items[test_id].activity = pb.ACTIVITY_QUEUED
        environment = self._environment()
        self._process = process = Process(self.runner.run(test_ids, self.root), self.runner.directory, environment)
        self.output = process.output
        prefix = f"TAP_SCREENS={environment['TAP_SCREENS']} " if self._apps_chosen and self.apps else ""
        self.last_run = run = pb.Run(
            command=prefix + process.start.shown, started_at_epoch_ms=now_ms(), selected=len(selected), on_change=on_change,
        )
        self.changing.bump()
        started = False
        waiting = set(selected) - self._kept

        def on_event(event: events.Event) -> None:
            nonlocal started
            started = started or isinstance(event, (events.Start, events.Finish))
            if isinstance(event, (events.Start, events.Finish)):
                waiting.discard(event.id)
            self._on_run_event(event)

        try:
            run.exit_code = await process.run(on_event)
            if self.phase == pb.PHASE_STOPPING:
                pass
            elif not started:
                self.runner_error = f"{self.runner.name} ran no test (exit {run.exit_code}):\n{process.output.text().strip()}"
            elif waiting:
                self.runner_error = (
                    f"{self.runner.name} ended (exit {run.exit_code}) and {len(waiting)} of {len(selected)} tests did not run"
                )
        finally:
            run.finished_at_epoch_ms = now_ms()
            run.stopped = self.phase == pb.PHASE_STOPPING
            for item in self.items.values():
                item.activity = pb.ACTIVITY_NONE
            for attempt in self.attempts.values():
                if attempt.running and not attempt.external:
                    self._finish(attempt, test.TEST_OUTCOME_INCOMPLETE, now_ms())

    def _on_session(self, event: events.Session) -> None:
        self.root = pathlib.Path(os.path.normpath(self.runner.directory / event.root))
        if not self._apps_chosen:
            self.apps = event.apps
        self._root_known.set()
        self.changing.bump()

    def _on_run_event(self, event: events.Event) -> None:
        match event:
            case events.Session():
                self._on_session(event)
            case events.CollectError():
                error = pb.CollectError(file=event.file, text=event.text)
                self.collect_errors = [e for e in self.collect_errors if e.file != error.file] + [error]
            case events.Test():  # found while running, such as one case of a test
                item = _item_of(event)
                if event.id in self.items:
                    item.activity = self.items[event.id].activity
                self.items[event.id] = item
            case events.Start():
                self._started(event.id)
            case events.Failure():
                attempt = self._started(event.id, told=False)
                attempt.failure_text = "\n\n".join(filter(None, [attempt.failure_text, event.text]))
                if attempt.failure is None:
                    attempt.failure = self._crash(event)
                    self._keep_sources(attempt, [at.file for at in attempt.failure.source], named=True)
            case events.Finish():
                attempt = self._started(event.id, told=False)
                if event.duration_ms:
                    attempt.told_ms = event.duration_ms
                if event.outcome == "skipped" and event.message:
                    attempt.failure_text = event.message
                elif event.outcome == "failed" and event.message and attempt.failure is None:
                    attempt.failure = test.TestFailure(message=event.message)
                self.items[event.id].activity = pb.ACTIVITY_NONE
                self._finish(attempt, _OUTCOMES[event.outcome], now_ms())
            case _:
                return
        self.changing.bump()

    def _started(self, test_id: str, told: bool = True) -> Attempt:
        """The runner's run of this test. Without a ``start`` (``told`` is false) all that is known
        is that it began after the runner did."""
        if test_id not in self.items:  # written since the list was read
            self.items[test_id] = Item(test_id, *self.runner.unlisted(test_id))
        self.items[test_id].activity = pb.ACTIVITY_RUNNING
        attempt = self.attempts.get(test_id)
        # The daemon may have told of it first.
        if attempt is None or not attempt.running or attempt.external:
            attempt = Attempt(test_id, now_ms(), external=False)
            if not told and self.last_run is not None:
                attempt.started_ms, attempt.told_ms = self.last_run.started_at_epoch_ms, 0
            self._show(attempt)
        return attempt

    def _crash(self, event: events.Failure) -> test.TestFailure:
        """The failure as the runner tells it, for a test the daemon does not know."""
        failure = test.TestFailure(message=event.message)
        # The file may be absolute.
        path = os.path.relpath(self.root / event.file, self.root).replace(os.sep, "/")
        if event.line and event.file and not path.startswith("../"):
            failure.source.add(file=path, line=event.line)
        return failure

    # -- runs of tests

    def _show(self, attempt: Attempt) -> None:
        """The page shows a test's newest run; what was kept of the one before goes."""
        before = self.attempts.get(attempt.test_id)
        if before is not None:
            self._forget(before)
        self.attempts[attempt.test_id] = attempt
        item = self.items[attempt.test_id]
        attempt.line = item.line
        self._keep_sources(attempt, filter(None, [item.file]), named=True)

    def _forget(self, attempt: Attempt) -> None:
        self._by_tap_id.pop(attempt.tap_id, None)
        self.store.drop(attempt.captures)

    def _finish(self, attempt: Attempt, outcome: test.TestOutcome, at_ms: int) -> None:
        attempt.running = False
        attempt.outcome = outcome
        attempt.finished_ms = at_ms
        attempt.give_up()
        if outcome == test.TEST_OUTCOME_PASSED:
            attempt.failure, attempt.failure_text = None, ""  # of an attempt that was run again
        self.changing.bump()

    def _is_source(self, name: str) -> bool:
        path = os.path.relpath(self.root / name, self.runner.watched_folder(self.root)).replace(os.sep, "/")
        return name.endswith(files.SOURCES) or self._watched.fullmatch(path) is not None

    def _keep_sources(self, attempt: Attempt, names: Iterable[str], named: bool = False) -> None:
        """``named``: the runner says it is a place in the test, whatever its language."""
        for name in names:
            if name not in attempt.sources and (named or self._is_source(name)) and (text := read_source(self.root, name)) is not None:
                attempt.sources[name] = text

    # -- the daemon

    async def _follow_daemon(self) -> None:
        # Tests are told apart by project, and only the runner knows its root.
        await self._root_known.wait()
        after, instance = 0, ""
        while True:
            try:
                info = await self.daemon.info()
                current = f"{info.pid} {info.host_build_id}"
                if current != instance:  # another daemon counts from 1 again
                    after, instance = 0, current
                async for response in self.daemon.watch(after):
                    if self.daemon_error:
                        self.daemon_error = ""
                        self.changing.bump()
                    for activity in response.activities:
                        after = activity.seq
                        self.on_activity(activity)
                self.daemon_error = "The daemon ended the connection"
            except DaemonError as error:
                self.daemon_error = str(error)
            except Exception as error:
                _log.exception("following the daemon failed")
                self.daemon_error = str(error)
            self.changing.bump()
            await self.daemon.reset()
            await asyncio.sleep(RECONNECT_S)

    def on_activity(self, activity: watch.Activity) -> None:
        kind = activity.WhichOneof("kind")
        if kind == "test_started":
            self._on_test_started(activity)
        elif kind == "test_finished":
            finished = activity.test_finished
            attempt = self._by_tap_id.get(finished.test_attempt_id)
            if attempt is None:
                return
            attempt.released_ms = activity.at_epoch_ms
            if finished.HasField("failure"):
                attempt.failure = finished.failure
                self._keep_sources(attempt, [at.file for at in finished.failure.source])
            # The runner has the last word on a test it runs: a later cleanup can still fail it.
            if attempt.external:
                self._finish(attempt, finished.outcome, activity.at_epoch_ms)
            self._spawn(self._read_kept(attempt, wait_s=0.2))
        elif kind == "device_detached":
            for attempt in self._by_tap_id.values():
                if activity.device_detached.attached_device_id in attempt.device_ids:
                    self._spawn(self._read_kept(attempt, wait_s=1.0))
        elif kind in ("call_started", "event"):
            call = activity.event if kind == "event" else activity.call_started.call
            attempt = self._by_tap_id.get(call.test_attempt_id)
            if attempt is None:
                return
            self._keep_sources(attempt, [at.file for at in call.source])
            if kind == "call_started":
                attempt.started(call)
            else:
                attempt.ended(call)
                if call.HasField("command"):
                    ids = (call.evidence.before_evidence_id, call.evidence.after_evidence_id)
                    self._spawn(self._fetch(attempt, [i for i in ids if i]))
                else:
                    # Only the history says which screens belong to an app or device call.
                    self._spawn(self._read_kept(attempt, wait_s=0.5))
        else:
            return
        self.changing.bump()

    def _on_test_started(self, activity: watch.Activity) -> None:
        started = activity.test_started
        if os.path.realpath(started.test.project) != os.path.realpath(self.root):
            return
        test_id = started.test.id
        if test_id not in self.items:
            name, file = self.runner.unlisted(test_id)
            self.items[test_id] = Item(test_id, started.test.display_name or name, file, uses_device=True)
        held = self.attempts.get(test_id)
        ours = self.phase in (pb.PHASE_RUNNING, pb.PHASE_STOPPING) and self.items[test_id].activity != pb.ACTIVITY_NONE
        if ours and held is not None and held.running and not held.external and not held.tap_id:
            attempt = held
        else:
            attempt = Attempt(test_id, activity.at_epoch_ms, external=not ours)
            self._show(attempt)
        attempt.tap_id = started.test_attempt_id
        attempt.connection_id = activity.client_connection_id
        attempt.device_ids = list(started.attached_device_ids)
        attempt.serials = list(started.serials)
        self._by_tap_id[attempt.tap_id] = attempt

    def _spawn(self, work) -> None:
        task = asyncio.create_task(work)
        self._tasks.add(task)
        task.add_done_callback(self._tasks.discard)

    async def _fetch(self, attempt: Attempt, evidence_ids: Iterable[str]) -> None:
        wanted = [identifier for identifier in evidence_ids if identifier not in attempt.asked]
        attempt.asked.update(wanted)
        for identifier in wanted:
            async with self._fetching:
                try:
                    response = await self.daemon.evidence(identifier)
                except DaemonError as error:
                    if error.not_found:
                        held = attempt.captures.get(identifier)
                        if held is not None:
                            held.gone = True
                    else:
                        attempt.asked.discard(identifier)
                    continue
            if self.attempts.get(attempt.test_id) is not attempt:
                return  # a newer run took its place meanwhile
            attempt.captures[identifier] = Capture(
                response.evidence, response.screen.display_width, response.screen.display_height
            )
            self.store.put(response)
            self.changing.bump()

    async def _read_kept(self, attempt: Attempt, wait_s: float) -> None:
        """Finds the screens the history has for the attempt: those of app and device calls, and the
        last one of the device."""
        await asyncio.sleep(wait_s)
        request = history.ReadHistoryRequest(
            selection=history.HistorySelection(connection_ids=[attempt.connection_id]),
            from_time_ms=attempt.started_ms - 1_000, limit=5_000,
        )
        if attempt.released_ms:
            request.until_time_ms = attempt.released_ms + CLOSING_MS
        found: list[str] = []
        try:
            while True:
                page = await self.daemon.history(request)
                calls = {call.seq for call in attempt.calls}
                for entry in page.entries:
                    info = entry.evidence
                    if not entry.HasField("evidence") or info.attached_device_id not in attempt.device_ids:
                        continue
                    if info.call_seq in calls if info.HasField("call_seq") else True:
                        found.append(info.evidence_id)
                if not page.page.next_cursor:
                    break
                request = history.ReadHistoryRequest(cursor=page.page.next_cursor, limit=5_000)
        except DaemonError as error:
            _log.debug("reading the kept screens failed: %s", error)
        await self._fetch(attempt, found)

    # -- the project's files

    async def _follow_files(self) -> None:
        await self._root_known.wait()
        stamps = await asyncio.to_thread(self._scan)
        self.changed_ms = max((modified for modified, _ in stamps.values()), default=0) // 1_000_000
        self.changing.bump()
        changes = files.Changes(stamps)
        while True:
            await asyncio.sleep(LOOK_S)
            with contextlib.suppress(OSError):
                stamps = await asyncio.to_thread(self._scan)
            if changes.look(stamps):
                self.changed_ms = now_ms()
                self._changed_files = True
                self.changing.bump()
            # A change during a run waits for its end.
            if self._changed_files and not self._busy():
                self._changed_files = False
                self._begin(self._after_change())

    def _scan(self) -> files.Stamps:
        return files.scan(self.runner.watched_folder(self.root), self._watched, self._also_watch)

    async def _after_change(self) -> None:
        await self._collect()
        if self.phase == pb.PHASE_STOPPING or self.runner_error:
            return
        broken = {error.file for error in self.collect_errors}
        chosen = [
            i.id for i in self.items.values()
            if (self.all_on_change or i.id in self.on_change) and i.file not in broken and i.id not in self._kept
        ]
        if chosen:
            await self._run(None if len(chosen) == len(self.items) and not broken else chosen, on_change=True)


def _item_of(event: events.Test) -> Item:
    return Item(event.id, event.name or event.id, event.file, event.line, event.group, event.uses_device)


def read_source(root: pathlib.Path, name: str) -> str | None:
    """The text of a file inside the project; None for anything else."""
    try:
        path = (root / name).resolve(strict=True)
        if not path.is_relative_to(root.resolve()) or not path.is_file() or path.stat().st_size > _MAX_SOURCE:
            return None
        text = path.read_text(encoding="utf-8", errors="replace")
        return None if "\0" in text else text
    except (OSError, ValueError):
        return None
