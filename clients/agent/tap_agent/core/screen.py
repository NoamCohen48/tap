"""Reading the screen: snapshots, queries, waits, pictures, and what an input changed on it."""

from __future__ import annotations

import contextlib
import json
import math
import os
import pathlib
import re
import time
from collections.abc import Callable, Sequence
from dataclasses import replace
from typing import TYPE_CHECKING, Any, Literal

from tap_e2e import Device, EvidencePolicy, StabilitySignal, TapError, WaitTimeoutError  # pyright: ignore[reportMissingImports]
from tap_e2e.device import _responsive_device_commands

from .. import render
from ..after_input import AT_ONCE, BETWEEN, CONTROLS_STILL, Look, Shown, watch
from ..evidence import EvidenceExport
from ..output import json_text, json_value, save_private
from ..screenshots import ScreenshotExport, overlay
from ..targets import UsageError, format_duration, parse_condition, parse_int32, parse_target
from ..toast_inbox import ToastInbox
from .base import AgentBase
from .common import DEFAULT_WAIT, EXIT_FAILED, EXIT_USAGE, AgentError, NotSent, _new_output, _stamp, command_timeout

if TYPE_CHECKING:
    from tap_e2e import ScreenSnapshot

WAIT_STATES = ("visible", "gone", "one", "reachable", "enabled", "disabled", "checked", "unchecked", "focused", "text", "text-contains", "count")
PICKED_ONE = "wait one is for a target that must match a single node; one with index or first already names one: wait for visible"
SETTLE_STABLE_FOR = 0.5
SETTLE_TIMEOUT = 10.0
AFTER_INPUT_SETTLE_TIMEOUT = 3.0
"""The settle that follows a step's input (`--settle`, MCP's default) stops here: a screen that
keeps moving (a spinner, a video) would otherwise hold every step for SETTLE_TIMEOUT."""
LOOK_TIMEOUT = 0.75
"""One look at the screen around an input; a slower one counts as a changing screen."""


class Screen(AgentBase):
    def snapshot(self, device: str | None = None, level: str = render.DEFAULT, *, as_json: bool = False,
                 package: str | None = None, window: int | None = None,
                 keyboard: str = "collapse", system_bars: str = "collapse") -> str:
        """Contextual ref-addressed outline, optionally filtered by window-root package or
        one-based window ordinal. ``keyboard`` says how an input-method window prints:
        ``collapse`` (one header line with a node count), ``show`` its nodes or ``omit`` it.
        ``system_bars`` does the same for the status and navigation bars; every other system
        window (the shade, quick settings, volume, system dialogs) always shows. Window kinds come
        from the server; unknown kinds stay visible. Filters never change refs or selectors.
        ``context`` is descriptive, not a target predicate. ``as_json`` returns the unfiltered
        structured SDK snapshot with selector candidates."""
        for name, value in (("keyboard", keyboard), ("system-bars", system_bars)):
            if value not in render.WINDOW_VIEWS:
                raise AgentError(f"--{name} takes {', '.join(render.WINDOW_VIEWS)}, not {value!r}", EXIT_USAGE)
        filters = render.SnapshotFilter(package, window, keyboard, system_bars)
        if window is not None and (isinstance(window, bool) or not isinstance(window, int) or window < 1):
            raise AgentError("window must be a positive one-based ordinal", EXIT_USAGE)
        if as_json and (level != render.DEFAULT or filters != render.SnapshotFilter()):
            raise AgentError("--json returns the complete structured snapshot; it takes no view level or filter", EXIT_USAGE)
        def step() -> str:
            selected = self._device(device)
            snapshot = selected.screen_snapshot(selector_candidates=as_json)
            output = json_text(snapshot) if as_json else render.snapshot_text(snapshot, level, filters=filters)
            return self._with_toasts(selected, output, structured=json_value(snapshot) if as_json else None)
        return self._run(step)

    def _with_toasts(self, device: Device, output: str, *, structured: dict | None = None) -> str:
        """Attach unread historical evidence, never replace a successful screen read with an inbox error."""
        def render_page(page) -> str:
            if structured is not None:
                return json_text({**structured, "toast_events": page})
            if not page.events and not page.gap:
                return output
            return output + "\n\nToast events since the previous inbox read (history, not current UI):\n" + _toast_history_text(page)
        try:
            return ToastInbox(self.out_dir).read(device, render_page)
        except (TapError, OSError, ValueError) as error:
            warning = f"toast inbox unavailable (cursor not advanced): {error}"
            if structured is not None:
                return json_text({**structured, "toast_events_error": warning})
            return output + "\n! " + warning

    def _screen_text(self, device_serial: str | None, snapshot: ScreenSnapshot | None = None) -> str:
        """The whole screen (``snapshot`` when it was just taken), for a step that ends a series."""

        def step() -> str:
            device = self._device(device_serial)
            return self._with_toasts(device, render.snapshot_text(snapshot or device.screen_snapshot(responsive=True)))

        return self._run(step)

    def _screen_now(self, device_serial: str | None) -> ScreenSnapshot:
        return self._run(lambda: self._device(device_serial).screen_snapshot(responsive=True))

    def inspect(self, target: str, device: str | None = None, timeout: float | None = None, *, as_json: bool = False) -> str:
        """One node's current state: its snapshot line, then package, bounds, state, the actions
        it offers and its range; ``as_json`` gives the complete SDK element snapshot. Ambiguity
        remains an error."""
        return self._query(target, device, "snapshot", timeout, as_json, render.element_text)

    def exists(
        self, target: str, device: str | None = None, timeout: float | None = None, *, reachable: bool = False,
        as_json: bool = False,
    ) -> str:
        """Whether at least one node matches now (``yes`` / ``no``); a read, not a wait. With
        ``reachable``: whether a tap would land on the one matching node, nothing covering it."""
        return self._query(target, device, "is_reachable" if reachable else "exists", timeout, as_json, lambda found: "yes" if found else "no")

    def count(self, target: str, device: str | None = None, timeout: float | None = None, *, as_json: bool = False) -> str:
        """The number of matches now, using the SDK's count semantics."""
        return self._query(target, device, "count", timeout, as_json, str)

    def elements(
        self, target: str, device: str | None = None, timeout: float | None = None, *, texts: bool = False,
        as_json: bool = False,
    ) -> str:
        """All matching nodes, one snapshot-style line each (``as_json``: the SDK snapshots as a
        JSON array); ``texts`` projects raw text instead (one quoted value a line, ``null`` for none).

        One fresh bulk device read, no diagnostic dump, scroll, wait or persistent handles.
        Accepts written selectors (including pkg and relations), not refs or first/index.
        Results follow accessibility order, not necessarily visual order. Only currently
        exposed nodes are read, sequentially rather than as an atomic UI transaction. Empty
        matches return []; staleness or overflow (1000 matches / 1 MiB) fails the whole read.
        Texts preserve duplicates, empty strings and null; hints match SDK text semantics.
        """
        timeout = command_timeout(timeout)

        def step() -> str:
            parsed = parse_target(target)
            if parsed.ref or parsed.selector is None:
                raise UsageError("elements needs a written selector, not a snapshot ref")
            if parsed.selector.to_proto().WhichOneof("pick") in ("first", "at"):
                raise UsageError("elements does not accept first/index; use inspect for one node")
            element, _ = self._element(self._device(device), parsed)
            collection = element.device.screen.elements(element.selector)
            values = collection.texts(timeout) if texts else collection.snapshots(timeout)
            if as_json:
                return json_text(values)
            if not values:
                return "no match"
            if texts:
                return "\n".join("null" if value is None else json.dumps(value, ensure_ascii=False) for value in values)
            return "\n".join(render.element_line(value) for value in values)

        return self._run(step)

    def _query(self, target: str, device: str | None, operation: str, timeout: float | None,
               as_json: bool, text: Callable[[Any], str]) -> str:
        timeout = command_timeout(timeout)

        def step() -> str:
            element, _ = self._element(self._device(device), target)
            value = getattr(element, operation)(timeout=timeout)
            return json_text(value) if as_json else text(value)

        return self._run(step)

    def wait(
        self, target: str, device: str | None = None, state: str = "visible", timeout: float = DEFAULT_WAIT, *,
        value: str | int | None = None, until: str | None = None, stable_for: float | None = None, settle: bool = False,
    ) -> str:
        """Wait for visibility, uniqueness, state, text or count using SDK waits (no input). With
        ``until`` (a condition in the target grammar, such as ``enabled=true,text=Pay``), wait until
        the one node the target picks satisfies it: ``ElementWait.until``, polled on the device.
        ``settle`` adds what changed on the screen since it was last printed."""
        command_timeout(timeout)
        if stable_for is not None and not 0.001 <= stable_for <= timeout:
            raise AgentError("stable duration must be at least 1 ms and fit within the wait timeout", EXIT_USAGE)

        def held(d: Device, text: str) -> str:
            return self._with_changes(d, text, settle, "the wait succeeded: use snapshot, do not repeat it")

        def wait_for(element):
            wait = element.wait(timeout)
            return wait.stable_for(stable_for) if stable_for is not None else wait

        if until is not None:
            if state != "visible" or value is not None:
                raise AgentError("wait --until takes no --state or --value", EXIT_USAGE)
            try:
                condition = parse_condition(until)
            except UsageError as error:
                raise AgentError(f"--until: {error}", EXIT_USAGE) from error

            def satisfied() -> str:
                d = self._device(device)
                element, described = self._element(d, target)
                wait_for(element).until(condition)
                return held(d, f"{described} satisfies {until}")

            return self._run(satisfied)
        if state not in WAIT_STATES:
            raise AgentError(f"state must be one of {', '.join(WAIT_STATES)}", EXIT_USAGE)
        if state in ("text", "text-contains") and not isinstance(value, str):
            raise AgentError(f"wait {state} needs a string value", EXIT_USAGE)
        count_value: int | None = None
        if state == "count":
            try:
                count_value = parse_int32(value, "wait count value")
                if not 0 <= count_value <= 1000:
                    raise UsageError("wait count value must be in 0..1000")
            except UsageError as error:
                raise AgentError(str(error), EXIT_USAGE) from error
        elif state not in ("text", "text-contains") and value is not None:
            raise AgentError(f"wait {state} does not take a value", EXIT_USAGE)
        if state == "one":  # said before anything runs; a ref's selector is known only below
            try:
                picked = parse_target(target).selector
            except UsageError as error:
                raise AgentError(str(error), EXIT_USAGE) from error
            if picked is not None and picked._has_pick:
                raise AgentError(PICKED_ONE, EXIT_USAGE)

        def step() -> str:
            d = self._device(device)
            element, described = self._element(d, target)
            if state == "one" and element.selector._has_pick:
                raise AgentError(PICKED_ONE, EXIT_USAGE)
            waiting = wait_for(element)
            if state == "count":
                assert count_value is not None
                waiting.count(count_value)
            elif state == "text":
                waiting.text_equals(str(value))
            elif state == "text-contains":
                waiting.text_contains(str(value))
            else:
                getattr(waiting, state)()
            label = 'exactly one node' if state == 'one' else state
            return held(d, f"{described} is {label}" + (f" {value!r}" if value is not None else ""))

        return self._run(step)

    def settle(self, device: str | None = None, full: bool = False, timeout: float = SETTLE_TIMEOUT, *, package: str | None = None, stable_for: float = SETTLE_STABLE_FOR, signal: str = "tree") -> str:
        """Wait for tree/pixel/both stability, then report a diff or an explicit changing-screen note."""
        command_timeout(timeout)
        if signal.upper() not in StabilitySignal.__members__:
            raise AgentError("signal must be tree, pixels or all", EXIT_USAGE)
        if isinstance(stable_for, bool) or not isinstance(stable_for, (int, float)) or not math.isfinite(stable_for) or not 0.001 <= stable_for <= min(30, timeout):
            raise AgentError("stable_for must be 1ms..30s and no greater than timeout", EXIT_USAGE)
        return self._run(lambda: self._settled(self._device(device), full=full, timeout=timeout, package=package, stable_for=stable_for, signal=StabilitySignal[signal.upper()]))

    def _settled(self, device: Device, level: str = render.DEFAULT, full: bool = False, timeout: float = SETTLE_TIMEOUT, *, package: str | None = None, stable_for: float = SETTLE_STABLE_FOR, signal: StabilitySignal = StabilitySignal.TREE) -> str:
        """Waits for the focused window's hierarchy to stop changing, then diffs a new snapshot
        against the previous one. A screen that keeps changing is reported, not an error."""
        note = self._wait_to_settle(device, timeout, package=package, stable_for=stable_for, signal=signal)
        # The wait already saw the screen stand still; a second idle wait would only repeat it.
        snapshot = device.screen_snapshot(responsive=True)
        between = BETWEEN.get()
        if between is not None:
            between.shown = Shown(snapshot)
            return note.strip()
        return self._with_toasts(device, note + (render.diff_text(snapshot, level, full) if full else render.changes_text(snapshot, level)))

    @staticmethod
    def _wait_to_settle(
        device: Device, timeout: float, *, package: str | None = None,
        stable_for: float = SETTLE_STABLE_FOR, signal: StabilitySignal = StabilitySignal.TREE,
    ) -> str:
        package = package or device.info().current_package
        if package is None:
            raise AgentError("no focused app to settle; use snapshot to inspect the screen", EXIT_FAILED)
        try:
            device.app(package).await_screen_stable(stable_for, timeout, signal)
        except WaitTimeoutError:
            longer = "; `settle` waits longer" if timeout < SETTLE_TIMEOUT else ""
            return f"(screen still changing after {format_duration(timeout)}{longer})\n"
        return ""

    def _settled_after_input(self, device: Device) -> str:
        """The settle that follows a step's input: evidence of what changed, never the step's
        outcome. The input was already sent, so a failed settle is reported in the output, not
        raised: raising would make a step that ran look failed, inviting a repeat."""
        try:
            return self._settled(device, timeout=AFTER_INPUT_SETTLE_TIMEOUT)
        except (AgentError, TapError) as error:
            return f"! not settled ({error}); the input was sent: use snapshot, do not repeat the step"

    def _before_input(self, device: Device, settle: bool) -> Look | None:
        """The screen just before an input, for ``_after_input``; None when nothing is to be
        reported or the screen could not be read (the input then falls back to a full settle).
        A step that was checked against a screen is only sent when this look finds the same window
        in front, saying what the check went by: ``NotSent`` when not, and when it cannot be read."""
        between = BETWEEN.get()
        judged = between.judged if between is not None else None
        if not settle and judged is None:
            return None
        left = between.left if between is not None and judged is None else None
        if left is not None and left.look is not None and time.monotonic() - left.at < AT_ONCE:
            return left.look
        try:
            if judged is not None:
                snapshot = judged
            else:
                snapshot = device.screen_snapshot(timeout=LOOK_TIMEOUT, responsive=True, peek=True)
                if snapshot.snapshot_id:
                    return None  # a server from before peeks answers with an ordinary snapshot
            first = Look.of(snapshot)
            now = device.screen_snapshot(timeout=LOOK_TIMEOUT, responsive=True, peek=True)
            second = Look.of(now)
        except TapError as error:
            if judged is not None:
                raise NotSent(f"the screen could not be read again just before the input ({error})") from error
            return None
        if judged is not None and (_window(now) != _window(judged) or second.moving and not first.moving):
            raise NotSent("the window in front changed after the check")
        if judged is not None and between.differs is not None and (problem := between.differs(now)) is not None:
            raise NotSent(f"the screen changed after the check: {problem}")
        if not settle:
            return None
        return replace(second, still=second.places == first.places and not second.moving)

    @staticmethod
    def _input(before: Look | None) -> contextlib.AbstractContextManager[None]:
        """Around an input's command: with the controls standing still, UiAutomator's own idle
        wait is skipped. It would hold every input for seconds on a screen with a running clock
        or a video, whose events never pause; a screen whose controls move still gets it."""
        return _responsive_device_commands() if before is not None and before.still else contextlib.nullcontext()

    def _after_input(self, device: Device, before: Look | None) -> str:
        """What the input changed, as soon as it can be read (``after_input.watch``)."""
        if before is None:
            return self._settled_after_input(device)

        between = BETWEEN.get()
        expected = between is not None and between.expected
        last: ScreenSnapshot | None = None

        def look() -> Look | None:
            nonlocal last
            try:
                last = device.screen_snapshot(timeout=LOOK_TIMEOUT, responsive=True, peek=True)
                return Look.of(last)
            except TapError:
                last = None
                return None

        try:
            effect = watch(before, look, controls_still=0 if expected else CONTROLS_STILL)
            # The next step's check starts from what the watch saw last; nobody else reads it.
            snapshot = last if expected and last is not None else device.screen_snapshot(responsive=True)
            notes = []
            if effect.kind in ("changing", "loading"):
                notes.append(f"(screen still {effect.kind} after {format_duration(round(effect.seconds, 1))}; `settle` waits longer)")
            elif effect.kind == "none":
                notes.append("(nothing on the screen changed after this input)")
            if effect.spinner and effect.kind != "loading":
                notes.append("(a progress bar appeared; if the page is still loading, `wait` for what you need)")
            if between is not None:
                now = Look.of(snapshot)
                still = not expected and last is not None and Look.of(last).places == now.places
                between.shown = Shown(snapshot, effect.kind, replace(now, still=True) if still else None)
                return "\n".join(notes)
            changes = render.changes_text(snapshot)
            if effect.kind == "none":
                if changes == "(no change)":
                    changes = ""
                else:
                    notes.append("changes since your last snapshot, from before the input:")
            return self._with_toasts(device, "\n".join([*notes, *([changes] if changes else [])]))
        except (AgentError, TapError) as error:
            return f"! not read ({error}); the input was sent: use snapshot, do not repeat the step"

    def _with_changes(self, device: Device, text: str, settle: bool, repeat: str) -> str:
        """``text``, then what is different from the last screen the agent was given, for a wait or
        a scroll loop that succeeded. Nothing is waited for: both end on a check of a screen at rest.
        The success stands when the screen cannot be read; ``repeat`` says what not to do again.
        Between the steps of ``steps`` nothing is read: whoever runs them reads the last screen."""
        if not settle or BETWEEN.get() is not None:
            return text
        try:
            return f"{text}\n{self._with_toasts(device, render.changes_text(device.screen_snapshot(responsive=True)))}"
        except (AgentError, TapError) as error:
            return f"{text}\n! not read ({error}); {repeat}"

    def screenshot(
        self, device: str | None = None, out: str | os.PathLike[str] | None = None, *,
        crop_on: str | None = None, overlay_refs: bool = False,
    ) -> pathlib.Path:
        """Saves a PNG and returns its path."""
        path = self.screenshot_export(device, out, crop_on=crop_on, overlay_refs=overlay_refs).path
        assert path is not None
        return path

    def screenshot_export(
        self, device: str | None = None, out: str | os.PathLike[str] | None = None, *,
        crop_on: str | None = None, overlay_refs: bool = False, save: bool = True,
    ) -> ScreenshotExport:
        """Capture the selected PNG and its geometry, optionally writing it to disk."""
        if crop_on is not None and overlay_refs:
            raise AgentError("choose either crop-on or overlay-refs", EXIT_USAGE)
        if out and not save:
            raise AgentError("a screenshot path requires saving the PNG", EXIT_USAGE)
        _new_output(out)

        def step() -> ScreenshotExport:
            d = self._device(device)
            if crop_on is not None:
                element, _ = self._element(d, crop_on)
                shot = d.screenshot(element=element.selector)
            elif overlay_refs:
                shot = d.screenshot(include_snapshot=True)
            else:
                shot = d.screenshot()
            result = overlay(shot) if overlay_refs else ScreenshotExport(shot, shot)
            if save:
                path = pathlib.Path(out) if out else self.out_dir / f"{d.serial}-{_stamp()}.png"
                result = replace(result, path=save_private(path, result.image.bytes))
            return result

        return self._run(step)

    def evidence(
        self, evidence_id: str, out: str | os.PathLike[str] | None = None, *, level: str = render.DEFAULT, save: bool = True,
    ) -> EvidenceExport:
        """The screen as it was when a command failed or a wait gave up, by the id its error
        printed, or a screen ``record_screens`` kept, by the id history prints. The server captured it right then, so it does not matter what happened on the
        device since; its nodes have no refs, for the same reason. ``out`` names the picture's
        file; ``save=False`` writes none. The server keeps the newest 16
        failures of a session, and recorded screens as long as its history."""
        _new_output(out)

        def step() -> EvidenceExport:
            captured = self.client.evidence(evidence_id)
            path = None
            if save and captured.image is not None:
                path = pathlib.Path(out) if out else self.out_dir / f"evidence-{captured.evidence_id}.jpg"
                # Evidence never changes: shown again, its picture is already there.
                if out or not path.is_file() or path.read_bytes() != captured.image.bytes:
                    path = save_private(path, captured.image.bytes)
            return EvidenceExport(captured, path, level)

        return self._run(step)

    def record_screens(
        self, state: Literal["on", "off"], device: str | None = None, *, after: bool = False, waits: bool = False, settle: float | None = None,
        packages: Sequence[str] = (), image: bool = True,
    ) -> str:
        """Records the screen around every input from here on, in the server's history: the outline
        and a picture just before each input, and one more when it is switched off or the device
        is detached. ``after`` adds the screen right after each input, ``settle`` seconds (at most
        5) of waiting for it to stop changing; ``waits`` the screen that ended each wait; ``packages`` keeps only these apps' screens;
        ``image=False`` takes no pictures. ``history`` lists them and ``evidence ID`` shows one."""
        if state not in ("on", "off"):
            raise AgentError("record-screens takes on or off", EXIT_USAGE)
        if state == "off" and (after or waits or settle is not None or packages or not image):
            raise AgentError("record-screens off takes no other option", EXIT_USAGE)
        if settle is not None and (not after or not 0 <= settle <= 5):
            raise AgentError("--settle takes up to 5s and goes with --after", EXIT_USAGE)

        def step() -> str:
            d = self._device(device)
            before = d.evidence_policy or EvidencePolicy()
            on = state == "on"
            # Either way what a failure captures stays as it was chosen at attach.
            d.set_evidence_policy(EvidencePolicy(
                on_failure=before.on_failure, image=before.image, history_image=image if on else None, before_input=on,
                after_input=after, after_wait=waits, settle=settle, packages=tuple(packages) or None,
            ))
            if not on:
                return f"stopped recording screens on {d.serial}; the screen the last input led to is recorded too"
            return (f"recording the screen before{' and after' if after else ''} every input{' and after every wait' if waits else ''} on {d.serial}: "
                    "`history` lists them, `evidence ID` shows one"
                    + ("; pictures are not redacted" if image else ""))
        return self._run(step)


def _window(snapshot: ScreenSnapshot) -> tuple[str, bool, str] | None:
    """Which window is in front; a number in its title may count up."""
    front = snapshot.front
    return None if front is None else (front.package_name, front.popup, re.sub(r"\d+", "#", front.title or ""))


def _toast_history_text(page) -> str:
    lines = []
    if page.reset:
        lines.append("! toast stream reset; earlier observations are unavailable")
    elif page.gap:
        lines.append(f"! toast history gap; first retained sequence is {page.oldest_sequence}")
    for event in page.events:
        note = " [text truncated]" if event.text_truncated else ""
        lines.append(f"#{event.sequence} {event.at_epoch_ms} toast {event.toast.text!r} from {event.toast.package_name!r}{note}")
    if not page.events:
        lines.append("No retained toasts matched.")
    lines.append(f"next: --after {_toast_next(page)}")
    return "\n".join(lines)


def _toast_next(page) -> str:
    """The cursor after ``page``: its stream and sequence, opaque to the reader (``toast --after``)."""
    return f"{page.stream_id}:{page.next_sequence}"
