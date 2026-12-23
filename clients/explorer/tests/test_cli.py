"""The commands that keep maps, against the fake server."""

from __future__ import annotations

import pathlib
import socket

import pytest
from tap_e2e.proto import HistoryEntry, LoggedEvent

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
