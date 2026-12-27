"""What the device shows or does by itself: notifications, toasts and events."""

from typing import Annotated, Literal

from ..core import DEFAULT_WAIT, NOTIFICATION_ACTIONS, Agent
from ..events import KIND_NAMES
from .common import Device, EventKind, MatchMode, Settle, acts, budget
from .registry import READS, Arg, Misuse, command


@command("notification", help="List the device's notifications, --wait for one, or open or dismiss one (read as data; the shade stays closed)")
def notification(
    agent: Agent, device: Device,
    action: Annotated[Literal[NOTIFICATION_ACTIONS] | None,  # pyright: ignore[reportInvalidTypeForm]
                      Arg("Omit to list every active notification (or wait for one with {wait}); open: tap it (or press {button}); dismiss: swipe it away.")] = None, *,
    wait: Annotated[bool, Arg("With no action: wait until one matches and return it.")] = False,
    title: Annotated[str | None, Arg("The notification's title; omit to match any.")] = None,
    text: Annotated[str | None, Arg("The notification's text; omit to match any.")] = None,
    mode: Annotated[MatchMode | None, Arg("How title/text match; regex (RE2) must match the whole string. Omit for exact.")] = None,
    ignore_case: Annotated[bool, Arg("title/text match in any case.")] = False,
    package: Annotated[str | None, Arg("Only this package's notifications; omit for any app's.")] = None,
    button: Annotated[str | None, Arg("open: press the action button with this title instead of the notification.")] = None,
    as_json: Annotated[bool, Arg("With a read (no action): the SDK notifications as JSON.", flags=("--json",))] = False,
    timeout: Annotated[float, budget("Command/wait budget.")] = DEFAULT_WAIT, settle: Settle = None,
):
    """The device's notifications as data (the shade stays closed; they never appear in
    snapshot). open and dismiss need exactly one match. The driver gets notification access
    for the session."""
    return agent.notification(action, title, text, device, mode=mode, ignore_case=ignore_case, package=package, button=button,
                              timeout=timeout, settle=acts(settle, action is not None), wait=wait, as_json=as_json)


@command("toast", everyday=True, help="Read retained toasts (oldest first, never consumes), or --wait for one", effect=READS)
def toast(
    agent: Agent, device: Device,
    text: Annotated[str | None, Arg("Part of the toast's text, any case, or what {mode} says; omit for any toast.")] = None, *,
    mode: Annotated[MatchMode | None, Arg("How text matches, case included; regex (RE2) must match the whole toast. Omit for part of it, any case.")] = None,
    ignore_case: Annotated[bool, Arg("With {mode}: match in any case.")] = False,
    package: Annotated[str | None, Arg("Only this package's toasts; omit for any app's.")] = None,
    wait: Annotated[bool, Arg("Wait for a matching toast (one shown in the last 3.5 s counts) instead of reading.")] = False,
    after: Annotated[str | None, Arg("Read: the toasts after the cursor a previous read printed (next: ..., JSON next).", metavar="CURSOR", max_length=160)] = None,
    as_json: Annotated[bool, Arg("Read: structured observations and cursor metadata.", flags=("--json",))] = False,
    timeout: Annotated[float | None, budget("With {wait} only: how long, 10 s by default.")] = None,
):
    """Read the last 128 retained toast observations, oldest first (never consumes the
    inbox), or with wait=true wait for a toast."""
    return agent.toast(text, device, mode=mode, ignore_case=ignore_case, package=package, timeout=timeout, wait=wait, after=after, as_json=as_json)


@command("watch", help="Print device events as they happen, one per line, until stopped (Ctrl-C), --for ends or the device is detached; or --until-first KIND",
         effect=READS, deaths=lambda given: given["until_first"] is not None)
def watch(
    agent: Agent, device: Device,
    kinds: Annotated[list[EventKind], Arg("The event kinds to collect; none with {until_first}.",
                                          cli_help=f"Event kinds, each or comma lists: {', '.join(KIND_NAMES)} (none with --until-first)",
                                          metavar="KIND", open_choices=True)] = [], *,  # noqa: B006
    duration: Annotated[float | None, Arg("How long to collect; required unless {until_first}.", cli_help="Stop after this long (default: until stopped)",
                                          flags=("--for",), unit="seconds", ge=0.001, le=120)] = None,
    package: Annotated[str | None, Arg("Only this package's events; omit for any app's.")] = None,
    until_first: Annotated[EventKind | None, Arg("Wait for the first event of this kind from now on and return it (an error after {timeout}).", metavar="KIND")] = None,
    text: Annotated[str | None, Arg("With {until_first}: part of the event's text, any case: a toast's message, a window's title or class, a click's label, an edit's text; omit for any.")] = None,
    timeout: Annotated[float | None, budget("With {until_first}: how long to wait, 10 s by default.")] = None,
    as_json: Annotated[bool, Arg("One JSON object per line.", flags=("--json",), only="cli")] = False,
):
    """Collect device events of some kinds for a while (one line each, in order) and return
    them: what happens on the device with no step of yours, such as a push message or a
    background sync. With until_first: wait for the next event of one kind and return it;
    for an event an input step causes, pass expect_events to that step instead (it listens
    from before it). Read-only."""
    if until_first is None:
        if text is not None or timeout is not None:
            raise Misuse("{text} and {timeout} go with {until_first}")
        if not kinds:
            raise Misuse(f"watch needs at least one event kind ({', '.join(KIND_NAMES)}), or {{until_first}} and one")
        return agent.watch(kinds, device, package=package, duration=duration, as_json=as_json)
    if duration is not None or as_json or kinds:
        raise Misuse("{until_first} returns one event of its kind: it takes no {kinds}, {duration} or JSON")
    return agent.watch_first(until_first, text, device, package=package, timeout=DEFAULT_WAIT if timeout is None else timeout)
