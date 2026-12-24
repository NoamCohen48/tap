"""`map`: what the server's app maps know, as short answers for an agent.

A map (``AppMapService``) holds an app's screens and the actions that led from one to the next, as
tests, people and agents took them. It tells what was seen, so every answer starts with how old
that is and in which version of the app. Nothing here sends input.
"""
from __future__ import annotations

import datetime
import time
from collections import Counter
from collections.abc import Callable, Iterable, Sequence
from dataclasses import dataclass, replace
from typing import TYPE_CHECKING, NoReturn, TypeVar

from tap_e2e import Device
from tap_e2e.client import mapped_errors
from tap_e2e.proto import app_map_pb2 as pb
from tap_e2e.proto import app_map_pb2_grpc, history_pb2

from .targets import UsageError

if TYPE_CHECKING:
    from .core import Agent

T = TypeVar("T")

ACTIONS = ("list", "show", "path", "where", "blocked", "save")
LAUNCH = "the launch"
MAX_TEXT = 80
MAX_SIGNS = 3
MAX_CAUSES = 5
TIMEOUT = 60.0

WORDS = {
    "press_key": "Press", "set_text": "Type in", "type_text": "Type", "clear_text": "Clear",
    "launch": "Launch", "cold_launch": "Launch", "open_link": "Open a link",
    "start_intent_activity": "Open with an intent", "perform_ime_action": "Keyboard action in",
    "hide_keyboard": "Hide the keyboard",
}
REASONS = {
    pb.UNOPENED_REASON_HELD: "left alone",
    pb.UNOPENED_REASON_NEEDS_INPUT: "needs a value",
    pb.UNOPENED_REASON_NO_SELECTOR: "only its position tells it apart",
    pb.UNOPENED_REASON_FAILED: "could not be opened",
    pb.UNOPENED_REASON_NOT_REACHED: "the crawl ended first",
    pb.UNOPENED_REASON_ALIKE: "not tried, others like it brought nothing new",
}


def app_map(
    agent: Agent, action: str, value: str | None, *, map_name: str | None, this_session: bool, from_screen: str | None,
    here: bool, package: str | None, device: str | None,
) -> str:
    def usage(message: str) -> NoReturn:
        raise UsageError(f"map {message}")

    if action not in ACTIONS:
        usage(f"takes one of {', '.join(ACTIONS)}")
    if value is not None and action in ("list", "where"):
        usage(f"{action} takes no name")
    if value is None and action == "path":
        usage("path needs the screen to reach; `map show` lists them")
    if (from_screen is not None or here) and action != "path":
        usage("--from and --here go with path")
    if from_screen is not None and here:
        usage("path takes one of --from and --here")
    if map_name is not None and this_session:
        usage("takes one of --map and --this-session")
    if (map_name is not None or this_session) and action == "list":
        usage("list shows every map")
    if action == "save" and this_session:
        usage("save always saves this session")
    if action == "save" and map_name is not None and value is not None:
        usage("save takes the map's name once")
    if package is not None and not (this_session or action == "save"):
        usage("--package goes with --this-session and save; a saved map has its app")

    maps = _Maps(agent)
    if action == "list":
        return maps.list()
    if action == "save":
        return maps.save(value or map_name, package)
    drawn = maps.draw(map_name, this_session, package)
    if action == "show":
        return drawn.screen(value) if value is not None else drawn.overview()
    if action == "blocked":
        return drawn.blocked(value)
    if action == "where":
        return drawn.say(maps.where(drawn, device))
    assert value is not None
    to = drawn.find(value)
    start = drawn.find(from_screen).id if from_screen is not None else ""
    if here:
        located = maps.locate(drawn, device)
        if not located.known:
            return drawn.say(_unknown(located) + " The way to a screen of the map is not known from here.",
                             "Go back to a screen of the map, or ask for the way from the launch (without --here).")
        start = located.screen_id
    return drawn.way(start, to, maps.way(drawn, start, to.id))


class _Maps:
    """The server's side: which map, and the calls on it."""

    def __init__(self, agent: Agent) -> None:
        self._agent = agent
        self._stub = app_map_pb2_grpc.AppMapServiceStub(agent.client.channel)

    @staticmethod
    def _call(call: Callable[[], T]) -> T:
        with mapped_errors():
            return call()

    def _saved(self) -> Sequence[pb.SavedMap]:
        return self._call(lambda: self._stub.ListMaps(pb.ListMapsRequest(), timeout=TIMEOUT)).maps

    def _session(self) -> history_pb2.HistorySelection:
        return history_pb2.HistorySelection(connection_ids=[self._agent._connection().id])

    def _only(self, saved: Sequence[pb.SavedMap]) -> str:
        if len(saved) == 1:
            return saved[0].name
        if not saved:
            raise UsageError("there is no saved map; `record-screens on`, use the app, then `map save NAME`, "
                             "or `map show --this-session`")
        raise UsageError("name a map with --map: " + ", ".join(f"{one.name} ({one.package_name})" for one in saved))

    def list(self) -> str:
        saved = self._saved()
        if not saved:
            return "no saved map; `record-screens on`, use the app, then `map save NAME`"
        return "\n".join(
            f"{one.name} · {one.package_name} · {_count(one.lanes, 'path')}, {_count(one.visits, 'step')} · changed {_day(one.updated_at_ms)}"
            for one in saved
        )

    def save(self, name: str | None, package: str | None) -> str:
        name = name or self._only(self._saved())
        # A screen is recorded with the next input made on it. The one the last input led to is what
        # an agent most often came to save, and switching the recording off reads it.
        for device in self._agent._connection().attached_devices():
            policy = device.evidence_policy
            if policy is not None and policy.before_input:
                device.set_evidence_policy(replace(policy, before_input=False))
                device.set_evidence_policy(policy)
        request = pb.AddToMapRequest(map_name=name, selection=self._session(), package_name=package or "")
        done = self._call(lambda: self._stub.AddToMap(request, timeout=TIMEOUT))
        added = f"saved {_count(done.added_visits, 'new step')} of this session" if done.added_visits else "every step of this session was saved before"
        return f"{added}: {done.map.name} · {done.map.package_name} · {_count(done.map.lanes, 'path')}, {_count(done.map.visits, 'step')}"

    def draw(self, name: str | None, this_session: bool, package: str | None) -> _Drawn:
        if this_session:
            request = pb.GetMapRequest(selection=self._session(), package_name=package or "")
        else:
            request = pb.GetMapRequest(map_name=name or self._only(self._saved()))
        drawn = self._call(lambda: self._stub.GetMap(request, timeout=TIMEOUT)).map
        # The app of a session is chosen by the server; the later calls must be about the same one.
        if this_session:
            request.package_name = drawn.package_name
        return _Drawn(drawn, request)

    def way(self, drawn: _Drawn, start: str, to: str) -> pb.FindWayResponse:
        request = pb.FindWayRequest(from_screen_id=start, to_screen_id=to, map_name=drawn.request.map_name, package_name=drawn.request.package_name)
        if drawn.request.HasField("selection"):
            request.selection.CopyFrom(drawn.request.selection)
        return self._call(lambda: self._stub.FindWay(request, timeout=TIMEOUT))

    def locate(self, drawn: _Drawn, serial: str | None) -> pb.LocateScreenResponse:
        device: Device = self._agent._device(serial)
        request = pb.LocateScreenRequest(
            client_connection_id=device.owner_connection.id, attached_device_id=device.attached_device_id,
            snapshot_id=device.screen_snapshot().snapshot_id, map_name=drawn.request.map_name, package_name=drawn.request.package_name,
        )
        if drawn.request.HasField("selection"):
            request.selection.CopyFrom(drawn.request.selection)
        return self._call(lambda: self._stub.LocateScreen(request, timeout=TIMEOUT))

    def where(self, drawn: _Drawn, serial: str | None) -> str:
        located = self.locate(drawn, serial)
        return f"The device shows {drawn.name(located.screen_id)}." if located.known else _unknown(located)


def _unknown(located: pb.LocateScreenResponse) -> str:
    if located.other_package:
        return f"The device shows another app: {located.other_package}."
    return "The device shows a screen that is not on the map." if located.look else "The device does not show the map's app."


@dataclass(frozen=True)
class _Drawn:
    map: pb.AppMap
    request: pb.GetMapRequest

    # --- what every answer starts with -------------------------------------------------------------

    def header(self) -> str:
        if not self.map.lanes:
            return f"Map {self._title()} · no screen was kept" + "".join(f"\n! {issue.message}" for issue in self.map.issues)
        newest = max(self.map.lanes, key=lambda lane: lane.started_at_ms)
        versions = list(dict.fromkeys(_version(lane) for lane in sorted(self.map.lanes, key=lambda lane: -lane.started_at_ms) if _version(lane)))
        shown = ", ".join(versions[:3]) + (f" and {len(versions) - 3} older" if len(versions) > 3 else "")
        crawls, learned = sum(lane.crawled for lane in self.map.lanes), sum(lane.learned for lane in self.map.lanes)
        by = ", ".join([*([f"{crawls} by the crawler"] if crawls else []), *([f"{learned} learned"] if learned else [])])
        return (f"Map {self._title()}{' ' + shown if shown else ''} · {_count(len(self._shown()), 'screen')} · {_count(len(self.map.lanes), 'path')}"
                f"{f' ({by})' if by else ''}, newest {_day(newest.started_at_ms)}")

    def _title(self) -> str:
        return " · ".join(filter(None, (self.map.name or "of this session", self.map.package_name)))

    def say(self, *lines: str) -> str:
        return "\n".join((self.header(), *lines))

    # --- names ---------------------------------------------------------------------------------------

    def _shown(self) -> list[pb.MapScreen]:
        return [screen for screen in self.map.screens if not screen.hidden]

    def name(self, screen_id: str) -> str:
        return next((_quoted(screen.name) for screen in self.map.screens if screen.id == screen_id), LAUNCH)

    def find(self, wanted: str) -> pb.MapScreen:
        """By its whole name, else by the only name that holds the words."""
        words = wanted.strip().strip("“”\"").casefold()
        whole = [screen for screen in self.map.screens if screen.name.casefold() == words]
        found = whole or [screen for screen in self.map.screens if words and words in screen.name.casefold()]
        if len(found) == 1:
            return found[0]
        names = ", ".join(_quoted(screen.name) for screen in (found or self._shown())[:30])
        if found:
            raise UsageError(f"{wanted!r} is in the name of several screens: {names}")
        # A button is often called what the screen behind it should be: “Basket” opens “1 product”.
        behind = dict.fromkeys(f"{_words(arrow.action)} leads to {self.name(arrow.to_screen_id)}" for arrow in self.map.arrows
                               if words and words in arrow.action.target.casefold())
        raise UsageError(f"the map has no screen {wanted!r}; " + (", ".join(list(behind)[:10]) if behind else f"it has {names or 'none'}"))

    # --- answers -------------------------------------------------------------------------------------

    def _visits(self) -> dict[str, tuple[int, pb.MapLane]]:
        """How often each screen was seen, and the newest path that came there."""
        times: Counter[str] = Counter()
        newest: dict[str, pb.MapLane] = {}
        for lane in self.map.lanes:
            for visit in lane.visits:
                times[visit.screen_id] += 1
                if visit.screen_id not in newest or lane.started_at_ms > newest[visit.screen_id].started_at_ms:
                    newest[visit.screen_id] = lane
        return {screen: (count, newest[screen]) for screen, count in times.items()}

    def overview(self) -> str:
        visits = self._visits()
        lines = []
        for screen in self._shown():
            seen = visits.get(screen.id)
            to = dict.fromkeys(arrow.to_screen_id for arrow in self.map.arrows if arrow.from_screen_id == screen.id)
            parts = [_quoted(screen.name) + (f" (over {self.name(screen.over_screen_id)})" if screen.over_screen_id else "")]
            if seen:
                parts.append(f"seen {_times(seen[0])}")
            if to:
                parts.append("goes to " + ", ".join(self.name(one) for one in to))
            if states := sum(not state.hidden for state in screen.states):
                parts.append(_count(states, "state"))
            if screen.unopened:
                parts.append(f"{len(screen.unopened)} not opened")
            lines.append(" · ".join(parts))
        if hidden := len(self.map.screens) - len(lines):
            lines.append(f"{_count(hidden, 'screen')} hidden by a person")
        if not self.map.name:
            lines.append("The screen the last input led to joins with the next one, or when you `map save`.")
        return self.say(*lines, "`map show SCREEN` tells more of one, `map path SCREEN` how to come to it.") if lines else self.header()

    def screen(self, wanted: str) -> str:
        screen = self.find(wanted)
        lines = [f"{_quoted(screen.name)}" + (f", opened over {self.name(screen.over_screen_id)}" if screen.over_screen_id else "")
                 + (", hidden by a person" if screen.hidden else "")]
        if seen := self._visits().get(screen.id):
            count, lane = seen
            version = _version(lane)
            lines.append(f"seen {_times(count)}, last {_day(lane.started_at_ms)}{f' in {version}' if version else ''}")
        lines += _section("Comes from:", (
            f"{self.name(arrow.from_screen_id)}: {_action(arrow)}" for arrow in self.map.arrows if arrow.to_screen_id == screen.id))
        lines += _section("Goes to:", (
            f"{_action(arrow)} → {self.name(arrow.to_screen_id)}" for arrow in self.map.arrows if arrow.from_screen_id == screen.id))
        lines += _section("Showed after an action here:", self._states(screen))
        lines += _section("Other apps opened from here:", (f"{exit.package_name}, {_times(exit.times)}" for exit in screen.exits))
        lines += _section("Not opened by the last crawl:", _unopened(screen.unopened))
        return self.say(*lines)

    def _states(self, screen: pb.MapScreen) -> Iterable[str]:
        """What an action led to on the screen that is not another screen: an error, a control that changed."""
        for state in screen.states:
            if state.hidden:
                continue
            showed = ", ".join(sign.summary for sign in state.signs[:MAX_SIGNS])
            for cause in state.causes[:MAX_CAUSES]:
                filled = f" with a value in {', '.join(map(_quoted, cause.filled))}" if cause.filled else ""
                there = "" if cause.from_screen_id == screen.id else f" on {self.name(cause.from_screen_id)}" if cause.from_screen_id else ""
                yield f"{_words(cause.action)}{filled}{there}: {showed}, {_times(len(cause.passages))}"

    def blocked(self, wanted: str | None) -> str:
        screens = [self.find(wanted)] if wanted is not None else self._shown()
        lines = []
        for screen in screens:
            lines += _section(f"{_quoted(screen.name)}:", _unopened(screen.unopened, limit=None if wanted is not None else 5))
        if not lines:
            where = self.name(screens[0].id) if wanted is not None else "the map"
            return self.say(f"Nothing on {where} is known to be left out." + ("" if any(lane.crawled for lane in self.map.lanes)
                            else " Only a crawl (`tap-explorer run`) lists what it did not open, and this map has none."))
        save = f"`map save {self.map.name}`" if self.map.name else "`map save NAME`"
        return self.say(
            *lines,
            f"To open one: `map path SCREEN`, `record-screens on --package {self.map.package_name}`, do it on the device, then {save}.",
            "Ask your user first for a value you were not given, and before anything left alone: it may pay, send or delete.",
        )

    def way(self, start: str, to: pb.MapScreen, found: pb.FindWayResponse) -> str:
        origin = self.name(start)
        if start == to.id:
            return self.say(f"{origin} is where you start.")
        if not found.found:
            hint = "`map path` without --from starts at the launch." if start else "`map show SCREEN` tells what was seen to lead there."
            return self.say(f"No way from {origin} to {_quoted(to.name)} was seen.", hint)
        lines, typed = [], False
        for number, step in enumerate(found.steps, 1):
            before = "".join(f"{_words(action)}, then " for action in step.before)
            unsure = " (not certain: the input may not have been the reason)" if any(one.uncertain for one in step.arrow.passages) else ""
            place = f"on {self.name(step.arrow.from_screen_id)}: " if step.arrow.from_screen_id else ""
            lines.append(f"{number}. {place}{before}{_action(step.arrow)} → {self.name(step.arrow.to_screen_id)}{unsure}")
            typed = typed or any(action.operation in ("set_text", "type_text") for action in (*step.before, step.arrow.action))
        if typed:
            lines.append("What was typed is not kept: use values of your own.")
        return self.say(f"From {origin} to {_quoted(to.name)}, {_count(len(found.steps), 'step')}:", *lines,
                        "This is how it was done before, and the app may have changed: look at the screen after each step.")


# --- words --------------------------------------------------------------------------------------------


def _section(title: str, rows: Iterable[str]) -> list[str]:
    # Two arrows can read the same, for example two rows of a list without a name.
    listed = list(dict.fromkeys(f"  {row}" for row in rows))
    return [title, *listed] if listed else []


def _action(arrow: pb.MapArrow) -> str:
    said = _words(arrow.action) if arrow.HasField("action") else "By itself"
    return said + (f" (through {arrow.through_package})" if arrow.through_package else "")


def _words(action: pb.MapAction) -> str:
    verb = WORDS.get(action.operation) or action.operation.replace("_", " ").capitalize()
    if not action.target or action.operation in ("launch", "cold_launch", "open_link"):
        return verb
    return f"{verb} {action.target.removeprefix('key=')}" if action.operation == "press_key" else f"{verb} {_quoted(action.target)}"


def _unopened(controls: Iterable[pb.UnopenedControl], limit: int | None = 5) -> list[str]:
    """One line per reason: the rows of a list share one."""
    by_reason: dict[str, list[str]] = {}
    for one in controls:
        by_reason.setdefault(": ".join(filter(None, (REASONS.get(one.reason, ""), one.detail))), []).append(_quoted(one.control))
    return [", ".join(names[:limit]) + (f" and {len(names) - limit} more" if limit is not None and len(names) > limit else "") + f": {reason}"
            for reason, names in by_reason.items()]


def _quoted(text: str) -> str:
    text = " ".join(text.split())
    return f"“{text if len(text) <= MAX_TEXT else text[:MAX_TEXT - 1] + '…'}”"


def _count(count: int, noun: str) -> str:
    return f"{count} {noun}{'' if count == 1 else 's'}"


def _times(count: int) -> str:
    return {1: "once", 2: "twice"}.get(count, f"{count} times")


def _version(lane: pb.MapLane) -> str:
    version = lane.app_version
    return version.name or (f"code {version.code}" if version.code else "")


def _day(ms: int) -> str:
    then = datetime.datetime.fromtimestamp(ms / 1000)
    days = (datetime.date.fromtimestamp(time.time()) - then.date()).days
    return f"{then:%Y-%m-%d} ({'today' if days <= 0 else 'yesterday' if days == 1 else f'{days} days ago'})"
