"""One crawl from the command line: attach an emulator, walk, and put the session on a map."""

from __future__ import annotations

import json
from collections.abc import Callable, Iterator
from dataclasses import dataclass
from datetime import date

from tap_e2e import Device, EvidencePolicy, TapClient, TapError
from tap_e2e.client import mapped_errors
from tap_e2e.proto import app_map_pb2 as app_map
from tap_e2e.proto import app_map_pb2_grpc, history_pb2

from .controls import MAX_NAME, Unopened
from .loop import Crawl, Result, Screen
from .phone import Emulator
from .rules import Rules

MAX_DETAIL = 200
MAX_UNOPENED = 2000

REASONS = {
    app_map.UNOPENED_REASON_HELD: "held",
    app_map.UNOPENED_REASON_NEEDS_INPUT: "needs a value from you",
    app_map.UNOPENED_REASON_NO_SELECTOR: "only its position tells it from others",
    app_map.UNOPENED_REASON_FAILED: "did not open",
    app_map.UNOPENED_REASON_NOT_REACHED: "not reached",
    app_map.UNOPENED_REASON_ALIKE: "not tried, others like it brought nothing new",
}


@dataclass(frozen=True)
class Job:
    """What to crawl and how far."""

    package: str
    map_name: str
    serial: str | None = None
    activity: str | None = None
    rules: Rules = Rules()
    clear_data: bool = False
    max_actions: int = 300
    max_seconds: float = 20 * 60


@dataclass(frozen=True)
class Report:
    """What a crawl did, with the names of the map it was put on."""

    job: Job
    serial: str
    result: Result
    names: dict[str, str]
    saved: app_map.SavedMap | None

    def unopened(self) -> Iterator[tuple[str, str, Unopened]]:
        """Screen, control and why, screen by screen."""
        for screen in self.result.screens:
            for control, why in screen.left_alone():
                yield self.names.get(screen.id, screen.id), control, why

    def text(self) -> str:
        result = self.result
        lines = [
            f"{self.job.package} on {self.serial}: {len(result.screens)} screens, "
            f"{result.actions} inputs, {result.seconds / 60:.1f} minutes.",
            f"Ended: {result.ended}.",
        ]
        if self.saved:
            lines.append(
                f"Map: {self.saved.name} (tap-explorer open --map {self.saved.name})"
            )
        lines += [f"Crash: {crash}" for crash in result.crashes]
        if result.permissions:
            lines.append("The app asked, and the crawler answered:")
            lines += [
                f"  {asked.question} — {'allowed' if asked.allowed else 'denied'}"
                for asked in result.permissions
            ]
        if not all(asked.allowed for asked in result.permissions):
            lines.append("  Screens behind a denied permission may be missing.")
        last = None
        for screen, control, why in self.unopened():
            if last is None:
                lines.append("Not opened:")
            if screen != last:
                lines.append(f"  {screen}")
                last = screen
            detail = f": {why.detail}" if why.detail else ""
            lines.append(f"    {control} — {REASONS[why.reason]}{detail}")
        return "\n".join(lines)

    def json(self) -> str:
        return json.dumps(
            {
                "package": self.job.package,
                "serial": self.serial,
                "map": self.saved.name if self.saved else None,
                "screens": [
                    self.names.get(screen.id, screen.id)
                    for screen in self.result.screens
                ],
                "inputs": self.result.actions,
                "seconds": round(self.result.seconds, 1),
                "ended": self.result.ended,
                "failed": self.result.failed,
                "crashes": self.result.crashes,
                "permissions": [
                    {"question": asked.question, "allowed": asked.allowed}
                    for asked in self.result.permissions
                ],
                "unopened": [
                    {
                        "screen": screen,
                        "control": control,
                        "reason": app_map.UnopenedReason.Name(why.reason)
                        .removeprefix("UNOPENED_REASON_")
                        .lower(),
                        "detail": why.detail,
                    }
                    for screen, control, why in self.unopened()
                ],
            },
            ensure_ascii=False,
            indent=2,
        )


def crawl(client: TapClient, job: Job, say: Callable[[str], None]) -> Report:
    """Walks through the app and puts the session on the map, also when it ended early."""
    serial = emulator(client, job.serial)
    policy = EvidencePolicy(before_input=True, packages=(job.package,))
    with client.connect("tap-explorer crawl") as connection:
        # Its walk goes on the map with its report, so a learned app must not get it a second time.
        with connection.attach_device(serial, evidence=policy, learn=False) as device:
            device.set_animations(False)
            if job.clear_data:
                device.app(job.package).clear_data()
            phone = Emulator(device, job.package, job.activity, job.rules)
            say(f"crawling {job.package} on {serial}; its map is {job.map_name}")
            result = Crawl(
                phone,
                job.rules,
                job.max_actions,
                job.max_seconds,
                say,
                today=str(date.today().day),
            ).run()
            _keep_the_last_screen(device)
        names, saved = _save(client, connection.id, job, result)
    return Report(job, serial, result, names, saved)


def emulator(client: TapClient, serial: str | None) -> str:
    """The emulator to use. A real device is refused: a crawler presses what it finds."""
    devices = {entry.serial: entry for entry in client.devices()}
    if serial is not None:
        entry = devices.get(serial)
        if entry is None:
            raise TapError(f"no device {serial}")
        if entry.properties is None or not entry.properties.emulator:
            raise TapError(f"{serial} is not an emulator: the crawler runs on emulators only")
        return serial
    emulators = [
        entry.serial
        for entry in devices.values()
        if entry.properties is not None and entry.properties.emulator
    ]
    if len(emulators) != 1:
        found = ", ".join(emulators) or "none"
        raise TapError(f"name an emulator with --serial (found: {found})")
    return emulators[0]


def _keep_the_last_screen(device: Device) -> None:
    """Ends the capture, which keeps the screen the last input led to."""
    try:
        device.set_evidence_policy(EvidencePolicy(before_input=False))
    except TapError:
        pass  # The device is gone; the map has the steps before.


def _save(
    client: TapClient, connection_id: str, job: Job, result: Result
) -> tuple[dict[str, str], app_map.SavedMap | None]:
    """Puts the session on the map; returns the screens' names and the map."""
    maps = app_map_pb2_grpc.AppMapServiceStub(client.channel)
    session = history_pb2.HistorySelection(connection_ids=[connection_id])
    with mapped_errors():
        drawn = maps.GetMap(
            app_map.GetMapRequest(selection=session, package_name=job.package),
            timeout=120,
        ).map
        if not drawn.screens:
            return {}, None
        added = maps.AddToMap(
            app_map.AddToMapRequest(
                map_name=job.map_name,
                selection=session,
                package_name=job.package,
                crawl=report(drawn, result.screens),
            ),
            timeout=120,
        )
    return {screen.id: screen.name for screen in drawn.screens}, added.map


def report(drawn: app_map.AppMap, screens: list[Screen]) -> app_map.CrawlReport:
    """What was not opened, each on a step that showed its screen."""
    steps = {screen.id: screen.looks[0].evidence_id for screen in drawn.screens}
    return app_map.CrawlReport(
        unopened=[
            app_map.UnopenedControl(
                evidence_id=steps[screen.id],
                control=control[:MAX_NAME],
                reason=why.reason,
                detail=why.detail[:MAX_DETAIL],
            )
            for screen in screens
            if screen.id in steps
            for control, why in screen.left_alone()
        ][:MAX_UNOPENED]
    )
