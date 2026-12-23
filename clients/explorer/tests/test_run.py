"""Choosing the emulator, what goes to the map, and what the command prints."""

from __future__ import annotations

import json
from types import SimpleNamespace
from typing import Any, cast

import pytest
from tap_e2e import TapClient, TapError
from tap_e2e.proto import app_map_pb2 as app_map
from tap_explorer.cli import main
from tap_explorer.crawler.controls import Unopened
from tap_explorer.crawler.loop import Permission, Result, Screen
from tap_explorer.crawler.run import Job, Report, emulator, report

ICON = (
    "an icon without a name",
    Unopened(app_map.UNOPENED_REASON_NO_SELECTOR),
)
SCREENS = [
    Screen(
        "s1",
        unopened={
            "a": ("Delete", Unopened(app_map.UNOPENED_REASON_HELD, "it deletes")),
            "b": ICON,
            "c": ICON,
        },
    ),
    Screen("s9", unopened={"a": ("Gone", Unopened(app_map.UNOPENED_REASON_FAILED))}),
]


def client(**devices: bool | None) -> TapClient:
    """Serials, and whether each is an emulator (None: not known)."""
    entries = [
        SimpleNamespace(
            serial=serial,
            properties=None if known is None else SimpleNamespace(emulator=known),
        )
        for serial, known in devices.items()
    ]
    return cast(Any, SimpleNamespace(devices=lambda: entries))


def test_uses_the_only_emulator_and_never_a_phone() -> None:
    assert emulator(client(phone=False, emu=True, gone=None), None) == "emu"
    assert emulator(client(emu=True, other=True), "other") == "other"
    for serial in ("phone", "gone"):
        with pytest.raises(TapError, match="is not an emulator"):
            emulator(client(phone=False, emu=True, gone=None), serial)
    with pytest.raises(TapError, match="found: none"):
        emulator(client(phone=False), None)
    with pytest.raises(TapError, match="found: emu, other"):
        emulator(client(emu=True, other=True), None)


def test_puts_each_control_on_a_step_that_showed_its_screen() -> None:
    drawn = app_map.AppMap(
        screens=[app_map.MapScreen(id="s1", looks=[app_map.MapLook(evidence_id="e7")])]
    )

    sent = report(drawn, SCREENS)

    assert [(u.evidence_id, u.control, u.detail) for u in sent.unopened] == [
        ("e7", "Delete", "it deletes"),
        ("e7", "an icon without a name", ""),
    ]


def test_prints_the_result_for_people_and_for_programs() -> None:
    done = Report(
        Job("com.example.shop", "shop"),
        "emulator-5554",
        Result(SCREENS, 12, 90.0, "nothing is left to try", ["Broken: boom"]),
        {"s1": "Home"},
        app_map.SavedMap(name="shop"),
    )

    assert "asked" not in done.text()
    assert done.text().splitlines() == [
        "com.example.shop on emulator-5554: 2 screens, 12 inputs, 1.5 minutes.",
        "Ended: nothing is left to try.",
        "Map: shop (tap-explorer open --map shop)",
        "Crash: Broken: boom",
        "Not opened:",
        "  Home",
        "    Delete — held: it deletes",
        "    an icon without a name — only its position tells it from others",
        "  s9",
        "    Gone — did not open",
    ]
    result = json.loads(done.json())
    assert result["screens"] == ["Home", "s9"]
    assert result["crashes"] == ["Broken: boom"]
    assert result["unopened"][0] == {
        "screen": "Home",
        "control": "Delete",
        "reason": "held",
        "detail": "it deletes",
    }


def test_says_what_the_app_asked_for_and_what_it_got() -> None:
    asked = [
        Permission("Allow Shop to take pictures?", True),
        Permission("Allow Shop to access this device’s location?", False),
    ]
    done = Report(
        Job("com.example.shop", "shop"),
        "emulator-5554",
        Result([], 2, 1.0, "nothing is left to try", [], permissions=asked),
        {},
        None,
    )

    assert done.text().splitlines()[2:] == [
        "The app asked, and the crawler answered:",
        "  Allow Shop to take pictures? — allowed",
        "  Allow Shop to access this device’s location? — denied",
        "  Screens behind a denied permission may be missing.",
    ]
    assert json.loads(done.json())["permissions"][1]["allowed"] is False


def test_a_wrong_rules_file_ends_before_anything_runs(tmp_path, capsys) -> None:
    file = tmp_path / "rules.toml"
    file.write_text("nevr = []")

    with pytest.raises(SystemExit) as ended:
        main(["run", "com.example.shop", "--rules", str(file)])

    assert ended.value.code == 1
    assert "unknown: nevr" in capsys.readouterr().err
