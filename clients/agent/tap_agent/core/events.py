"""Toasts, notifications and other device events."""

from __future__ import annotations

import json
import queue
import re
import time
from collections.abc import Callable, Iterator, Sequence
from dataclasses import replace

from tap_e2e import MatchMode, Notification  # pyright: ignore[reportMissingImports]

from .. import events as device_events
from ..output import json_text, json_value
from ..step_capture import sending
from ..targets import UsageError, format_duration, parse_mode
from .common import DEFAULT_WAIT, EXIT_USAGE, AgentError, command_timeout
from .screen import Screen, _toast_history_text, _toast_next

NOTIFICATION_ACTIONS = ("open", "dismiss")


class Events(Screen):
    def toast(
        self,
        text: str | None = None,
        device: str | None = None,
        mode: str | None = None,
        ignore_case: bool = False,
        package: str | None = None,
        timeout: float | None = None,
        *, wait: bool = False, after: str | None = None, as_json: bool = False,
    ) -> str:
        """Reads the retained toast observations immediately, oldest first, of any app (only
        ``package``'s when given) whose text contains ``text``, ignoring case (the rule
        ``watch --text`` and ``--expect toast:TEXT`` use), or matches it under ``mode`` (an SDK
        match mode, case-sensitive unless ``ignore_case``);
        ``after`` is the opaque cursor a previous read printed (``next: --after CURSOR``; JSON
        ``next``), read without consuming anything. History is not current UI state.
        With ``wait``: waits instead for a matching toast shown in the last 3.5 s or arriving
        within ``timeout`` (default ``DEFAULT_WAIT``)."""
        timeout = command_timeout(timeout)
        if timeout is not None and not wait:
            raise AgentError("toast --timeout goes with --wait", EXIT_USAGE)
        timeout = DEFAULT_WAIT if timeout is None else timeout
        if text is None and (mode is not None or ignore_case):
            raise AgentError("toast --mode and --ignore-case need a text", EXIT_USAGE)
        # Without a mode: part of the text, any case.
        match_mode, any_case = (MatchMode.CONTAINS, True) if mode is None else (parse_mode(mode), ignore_case)
        if wait and (after is not None or as_json):
            raise AgentError("--after and --json read toast history; --wait takes neither", EXIT_USAGE)
        stream, after_seq = _toast_cursor(after)
        matches = None if text is None or wait else _text_filter(text, match_mode, any_case)

        def step() -> str:
            d = self._device(device)
            if not wait:
                page = d.toast_history(after_seq, stream_id=stream)
                kept = tuple(e for e in page.events if (package is None or e.toast.package_name == package)
                             and (matches is None or matches(e.toast.text)))
                page = replace(page, events=kept)
                if as_json:
                    return json_text(dict(json_value(page), next=_toast_next(page)))
                return _toast_history_text(page)
            seen = d.await_toast(text, match_mode, ignore_case=any_case, package_name=package, timeout=timeout)
            return f"toast {seen.text!r} from {seen.package_name}"

        return self._run(step)

    def observing_events(
        self,
        step: Callable[[], str],
        *,
        device: str | None = None,
        events: Sequence[str] = (),
        expect: Sequence[str] = (),
        timeout: float | None = None,
    ) -> str:
        """Runs one step while listening for device events, then appends an ``events:`` block
        with what was observed: the kinds in ``events`` (names or comma lists: ``toast,window``)
        and those the ``expect`` specs name (``KIND`` or ``KIND:TEXT``, TEXT a case-insensitive
        part of the event). Listening starts before the step, without guaranteeing complete
        capture or causality, and goes on ``GRACE_SECONDS`` after it, or with ``expect`` until every expectation was
        met or ``timeout`` seconds (default the wait timeout) passed: then the step fails, its
        output saying what did happen. A step that fails is reported as it is. The CLI and the
        MCP server wrap supported input steps in this when either option is given."""
        if not events and not expect:
            return step()
        wait = command_timeout(DEFAULT_WAIT if timeout is None else timeout)
        assert wait is not None

        def start() -> tuple[device_events.Observation, list[device_events.Expectation]]:
            classes = device_events.kinds(events)
            expectations = [device_events.Expectation.parse(spec) for spec in expect]
            classes += [x.kind for x in expectations if x.kind not in classes]
            return device_events.Observation(self._device(device), classes), expectations

        observation, expectations = self._run(start)
        try:
            result = step()
            if expectations:
                unmet = observation.wait(expectations, wait)
            else:
                unmet = []
                time.sleep(device_events.GRACE_SECONDS)
        finally:
            observation.close()
        report = device_events.block(observation.snapshot(), expectations, observation.lost())
        output = f"{result}\n{report}" if result else report
        if unmet:
            missing = ", ".join(str(x) for x in unmet)
            raise AgentError(f"{output}\nexpected event did not happen within {format_duration(wait)}: {missing}")
        return output

    def watch_first(
        self,
        kinds: str | Sequence[str],
        text: str | None = None,
        device: str | None = None,
        package: str | None = None,
        timeout: float = DEFAULT_WAIT,
    ) -> str:
        """``watch --until-first``: waits up to ``timeout`` for the first event of one kind
        (``toast``, ``window``, ``content``, ``click``, ``scroll``, ``text``) from now on, whose
        subject contains ``text`` (ignoring case) when given, from ``package`` only when given,
        and prints it. Only events after the call count: for what an input causes, use
        ``--expect`` on it."""
        command_timeout(timeout)
        names = [name.strip() for part in ([kinds] if isinstance(kinds, str) else kinds) for name in part.split(",") if name.strip()]
        if len(names) != 1:
            raise AgentError(f"--until-first waits for one event kind, not {len(names)}", EXIT_USAGE)
        kind = names[0]

        def step() -> str:
            expectation = device_events.Expectation(device_events.kind(kind), text or None)
            event = self._device(device).events.wait_for(expectation.kind, where=expectation.matches, package=package, timeout=timeout)
            return device_events.line(event)

        return self._run(step)

    def watch(
        self,
        kinds: Sequence[str],
        device: str | None = None,
        package: str | None = None,
        duration: float | None = None,
        as_json: bool = False,
    ) -> Iterator[str]:
        """Yields one line per device event of ``kinds`` as it happens (a JSON object per line
        with ``as_json``), for ``duration`` seconds or, without one, until the device is detached
        or the caller stops iterating. Read-only: other steps run meanwhile, from this session
        or another process. A last line says why it ended when that was not ``duration``."""
        if duration is not None and duration <= 0:
            raise AgentError("watch duration must be positive", EXIT_USAGE)
        arrived: queue.Queue[device_events.DeviceEvent] = queue.Queue()

        def start() -> list:
            classes = device_events.kinds(kinds)
            if not classes:
                raise UsageError(f"name at least one event kind: {', '.join(device_events.KIND_NAMES)}")
            d = self._device(device)
            registrations = []
            try:
                for cls in classes:
                    registrations.append(d.events.register(cls, arrived.put, package=package))
            except BaseException:
                for registration in registrations:
                    registration.close()
                raise
            return registrations

        registrations = self._run(start)
        deadline = None if duration is None else time.monotonic() + duration
        try:
            while True:
                remaining = None if deadline is None else deadline - time.monotonic()
                if remaining is not None and remaining <= 0:
                    return
                try:
                    event = arrived.get(timeout=0.2 if remaining is None else min(remaining, 0.2))
                except queue.Empty:
                    ended = [r for r in registrations if not r.active]
                    if ended:
                        errors = [str(r.error) for r in ended if r.error is not None]
                        yield f"(watch ended: {errors[0]})" if errors else "(watch ended: the device was detached)"
                        return
                    continue
                yield json.dumps(device_events.json_event(event), ensure_ascii=False) if as_json else device_events.line(event)
        finally:
            for registration in registrations:
                registration.close()

    def notification(
        self,
        action: str | None = None,
        title: str | None = None,
        text: str | None = None,
        device: str | None = None,
        mode: str | None = None,
        ignore_case: bool = False,
        package: str | None = None,
        button: str | None = None,
        timeout: float = DEFAULT_WAIT,
        settle: bool = False,
        *, wait: bool = False, as_json: bool = False,
    ) -> str:
        """The device's notifications, read as data (the shade stays closed). Without ``action``:
        every active one, newest first; with ``wait``: wait until one matches and print it.
        ``open``: open the one that matches as a tap does (or press its ``button``); ``dismiss``:
        swipe it away. ``title`` / ``text`` match under ``mode`` (an SDK match
        mode, exact by default), in any case with ``ignore_case``; ``package`` narrows to one app. Notification access is given to the driver for the
        session. ``as_json`` (reads only): the SDK notifications, or the one waited for."""
        command_timeout(timeout)
        action = action or None
        if action is not None and action not in NOTIFICATION_ACTIONS:
            raise AgentError(f"notification takes {' or '.join(NOTIFICATION_ACTIONS)}, or nothing to read, not {action!r}", EXIT_USAGE)
        if wait and action is not None:
            raise AgentError(f"--wait reads; it does not go with {action}", EXIT_USAGE)
        if as_json and action is not None:
            raise AgentError(f"--json goes with a read, not {action}", EXIT_USAGE)
        if settle and action is None:
            raise AgentError("--settle goes with open or dismiss, not a read", EXIT_USAGE)
        if (mode is not None or ignore_case) and title is None and text is None:
            raise AgentError("notification --mode and --ignore-case need a title or text", EXIT_USAGE)
        if button is not None and action != "open":
            raise AgentError("--button is for notification open", EXIT_USAGE)
        match_mode = MatchMode.EXACT if mode is None else parse_mode(mode)

        def step() -> str:
            d = self._device(device)
            if action is None and not wait:
                shown = d.notifications(timeout=timeout)
                if package is not None:
                    shown = [n for n in shown if n.package_name == package]
                if as_json:
                    return json_text(shown)
                return "\n".join(_notification_line(n) for n in shown) or "no notifications"
            if action is None:
                found = d.await_notification(title, text, match_mode, ignore_case=ignore_case, package_name=package, timeout=timeout)
                return json_text(found) if as_json else _notification_line(found)
            if action == "open":
                with sending():
                    d.open_notification(
                        title, text, match_mode, ignore_case=ignore_case, package_name=package, action=button, timeout=timeout
                    )
                done = f"pressed {button!r} on the notification" if button else "opened the notification"
            else:
                with sending():
                    d.dismiss_notification(title, text, match_mode, ignore_case=ignore_case, package_name=package, timeout=timeout)
                done = "dismissed the notification"
            return f"{done}\n{self._settled_after_input(d)}" if settle else done

        return self._run(step)


def _text_filter(text: str, mode: MatchMode, ignore_case: bool) -> Callable[[str], bool]:
    """A match mode applied here, to texts already read (the device matches the ones it waits
    for). ``REGEX`` must match the whole text, as on the device; Python's syntax stands in for
    RE2, which has no backreferences or lookaround."""
    if mode is MatchMode.REGEX:
        try:
            pattern = re.compile(text, re.IGNORECASE if ignore_case else 0)
        except re.error as error:
            raise AgentError(f"invalid regex {text!r}: {error}", EXIT_USAGE) from error
        return lambda seen: pattern.fullmatch(seen) is not None
    fold = str.casefold if ignore_case else str
    wanted = fold(text)
    compare = {
        MatchMode.EXACT: str.__eq__,
        MatchMode.CONTAINS: str.__contains__,
        MatchMode.STARTS_WITH: str.startswith,
        MatchMode.ENDS_WITH: str.endswith,
    }[mode]
    return lambda seen: compare(fold(seen), wanted)


def _toast_cursor(after: str | None) -> tuple[str, int]:
    """``(stream, after_sequence)`` from a cursor ``_toast_next`` printed; none starts at the beginning."""
    if after is None:
        return "", 0
    stream, colon, sequence = after.rpartition(":") if isinstance(after, str) else ("", "", "")
    if not colon or not sequence.isascii() or not sequence.isdigit() or len(stream) > 128 or int(sequence) > 2**63 - 1:
        raise AgentError(f"--after takes the cursor a previous toast read printed after next:, not {after!r}", EXIT_USAGE)
    return stream, int(sequence)


def _notification_line(n: Notification) -> str:
    parts = [n.package_name + ":", repr(n.title) if n.title is not None else "(no title)"]
    if n.text is not None:
        parts.append(f"- {n.text!r}")
    if n.actions:
        parts.append("[" + ", ".join(n.actions) + "]")
    if not n.clearable:
        parts.append("(ongoing)")
    return " ".join(parts)
