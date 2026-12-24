"""The commands that keep maps, against the fake server."""

from __future__ import annotations

import json
import pathlib
import socket

import pytest
from tap_e2e.proto import AppVersion, HistoryEntry, LoggedEvent
from tap_e2e.proto import app_map_pb2 as app_map

from tap_explorer import cli
from tap_explorer.service import Explorer


@pytest.fixture
def explorer(tap, monkeypatch, tmp_path):
    """The command line, run in an empty directory against the fake server."""
    fake, endpoint = tap
    monkeypatch.setattr(cli, "Explorer", lambda: Explorer(endpoint=endpoint))
    monkeypatch.chdir(tmp_path)
    return fake


def test_a_map_is_saved_listed_moved_and_deleted(explorer, capsys):
    explorer.entries = [HistoryEntry(source_id="new", call=LoggedEvent())]
    cli.main(["save", "shop"])
    assert list(explorer.requests[-1].selection.connection_ids) == ["new"]
    assert capsys.readouterr().out == (
        "Added 30 steps.\nshop  com.example.shop  2 device paths, 31 steps, 2.3 MB\n"
    )
    cli.main(["save", "shop", "c1", "c2", "--app", "com.example.shop"])
    assert list(explorer.requests[-1].selection.connection_ids) == ["c1", "c2"]
    assert explorer.requests[-1].package_name == "com.example.shop"

    cli.main(["export", "shop"])
    assert pathlib.Path("shop.tapmap").read_bytes() == b"one map"
    cli.main(["import", "shop.tapmap", "copy"])
    assert explorer.files["copy"] == b"one map"
    cli.main(["delete", "shop"])
    capsys.readouterr()
    cli.main(["maps"])
    assert capsys.readouterr().out.startswith("copy ")


def test_refusals_are_the_servers_words_and_leave_no_file(explorer):
    with pytest.raises(SystemExit, match="no map is named gone"):
        cli.main(["export", "gone"])
    assert not pathlib.Path("gone.tapmap").exists()
    explorer.files["shop"] = b"one map"
    pathlib.Path("shop.tapmap").write_bytes(b"mine")
    with pytest.raises(SystemExit, match="a map is named shop"):
        cli.main(["import", "shop.tapmap"])
    with pytest.raises(SystemExit, match="exists"):
        cli.main(["export", "shop"])
    assert pathlib.Path("shop.tapmap").read_bytes() == b"mine"
    with pytest.raises(SystemExit, match="keeps no session"):
        cli.main(["save", "shop"])


@pytest.fixture
def two_versions(explorer):
    """A saved map `shop` whose version 2 has a new dialog, a changed screen and one not reached."""
    kinds = {
        "s1": app_map.SCREEN_CHANGE_KIND_CHANGED,
        "s2": app_map.SCREEN_CHANGE_KIND_NEW,
        "s3": app_map.SCREEN_CHANGE_KIND_NOT_REACHED,
    }
    seen = {"l1": ("1.9", ["s1", "s3"]), "l2": ("2.0", ["s1", "s2"])}
    explorer.files["shop"] = b"one map"
    explorer.comparison = app_map.CompareMapsResponse(
        map=app_map.AppMap(
            package_name="com.example.shop",
            screens=[
                app_map.MapScreen(id="s1", name="Log in"),
                app_map.MapScreen(id="s2", name="Forgot?", over_screen_id="s1"),
                app_map.MapScreen(id="s3", name="Help"),
            ],
            lanes=[
                app_map.MapLane(
                    id=lane,
                    app_version=AppVersion(name=version),
                    visits=[app_map.MapVisit(screen_id=id) for id in screens],
                )
                for lane, (version, screens) in seen.items()
            ],
        ),
        before_lane_ids=["l1"],
        after_lane_ids=["l2"],
        changes=[
            app_map.ScreenChange(screen_id=id, kind=kind) for id, kind in kinds.items()
        ],
    )
    explorer.comparison.changes[0].added.add(resource_name="peek", text="Show password")
    explorer.comparison.changes[0].removed.add(text="Remember me")
    explorer.comparison.map.screens[0].states.add(
        id="s1/1",
        signs=[app_map.MapSign(summary="says “Wrong password”")],
        causes=[
            app_map.MapStateCause(
                action=app_map.MapAction(operation="tap", target="Log in"),
                filled=["Password"],
            )
        ],
    )
    explorer.comparison.changes[0].not_seen_state_ids.append("s1/1")
    return explorer


def test_two_versions_are_compared_for_people_and_for_ci(two_versions, capsys):
    with pytest.raises(SystemExit) as end:
        cli.main(["compare", "shop@1.9", "shop@2.0"])
    assert end.value.code == 0
    request = two_versions.requests[-1]
    assert (request.before.map_name, request.before.app_version) == ("shop", "1.9")
    assert (request.after.map_name, request.after.app_version) == ("shop", "2.0")
    assert (
        capsys.readouterr().out
        == """\
com.example.shop: 1.9 (2 screens) → 2.0 (2 screens)
New:
  Log in › Forgot?
Changed:
  Log in
    + Show password (peek)
    - Remember me
    not seen after: says “Wrong password”, on tap “Log in” with a value in “Password”
Not reached after:
  Help
"""
    )
    with pytest.raises(SystemExit) as end:
        cli.main(["compare", "shop@1.9", "shop@2.0", "--json", "--exit-code"])
    assert end.value.code == 1
    result = json.loads(capsys.readouterr().out)
    assert result["before"] == {
        "versions": ["1.9"],
        "paths": 1,
        "screens": 2,
        "learned_only": False,
    }
    assert result["changes"][0] == {
        "screen": "Log in",
        "kind": "changed",
        "added": [{"id": "peek", "text": "Show password"}],
        "removed": [{"id": "", "text": "Remember me"}],
        "new_states": [],
        "not_seen_states": [
            {
                "shows": ["says “Wrong password”"],
                "after": ["tap “Log in” with a value in “Password”"],
            }
        ],
    }


def test_a_side_that_was_only_learned_says_what_a_missing_screen_means(
    two_versions, capsys
):
    after = two_versions.comparison.after_lane_ids[0]
    for lane in two_versions.comparison.map.lanes:
        lane.learned = lane.id == after
    with pytest.raises(SystemExit):
        cli.main(["compare", "shop@1.9", "shop@2.0"])
    said = capsys.readouterr().out
    assert "The after side was only learned" in said and "nobody went to" in said
    assert "The before side" not in said


def test_a_map_is_compared_with_the_newest_session(two_versions, capsys):
    two_versions.entries = [HistoryEntry(source_id="new", call=LoggedEvent())]
    del two_versions.comparison.changes[:]
    with pytest.raises(SystemExit) as end:
        cli.main(["compare", "shop", "--exit-code"])
    assert end.value.code == 0
    request = two_versions.requests[-1]
    assert request.before.map_name == "shop"
    assert list(request.after.selection.connection_ids) == ["new"]
    assert "No screen differs." in capsys.readouterr().out

    with pytest.raises(SystemExit):
        cli.main(["compare", "c1,c2", "c3", "--app", "com.example.shop"])
    request = two_versions.requests[-1]
    assert list(request.before.selection.connection_ids) == ["c1", "c2"]
    assert request.after.package_name == "com.example.shop"


def test_a_comparison_that_failed_is_not_a_difference(explorer, capsys):
    for sides in (["gone@1", "c1"], ["c1"]):
        with pytest.raises(SystemExit) as end:
            cli.main(["compare", *sides, "--exit-code"])
        assert end.value.code == 2
    assert "no map is named gone" in capsys.readouterr().err


def test_a_saved_map_is_opened_alone():
    with pytest.raises(SystemExit):
        cli.main(["open", "c1", "--map", "shop"])


def test_a_port_in_use_is_said_plainly(explorer):
    with socket.socket() as other:
        other.bind(("127.0.0.1", 0))
        other.listen()
        port = other.getsockname()[1]
        with pytest.raises(SystemExit, match=f"port {port}: Address already in use"):
            cli.serve(Explorer(), port)
