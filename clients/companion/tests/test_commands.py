"""The commands around a running ``tap-companion``, which is a real process with the scripted Codex."""

from __future__ import annotations

import json
import os
import pathlib
import threading
import time

import pytest

from tap_companion import CompanionError, cli, control, doctor, files, log
from tap_companion.harness import claude
from tap_companion.identity import Identity
from tap_companion.phones import Phones
from tap_companion.server import Companion
from tap_companion.talk import Lost

from test_companion import TOOLS, Scripted, computer  # noqa: F401 - a fixture


@pytest.fixture
def home(tmp_path, monkeypatch):
    monkeypatch.setenv("HOME", str(tmp_path))
    monkeypatch.setattr(pathlib.Path, "home", lambda: tmp_path)
    return tmp_path / ".tap" / "companion"


def test_it_is_started_looked_after_and_stopped(home, codex, capsys):
    codex({"say": "never"})
    options = ["--host", "127.0.0.1", "--port", "0", "--model", "codex/some-model"]
    assert cli.main(["status"]) == 1
    assert cli.main(["stop"]) == 0
    try:
        assert cli.main(["start", *options]) == 0
        started = capsys.readouterr()
        assert "Code  " in started.out
        assert "Process only" in started.out
        assert "will not come back after a restart" in started.err
        assert cli.main(["start", *options]) == 2
        assert "already running" in capsys.readouterr().err
        assert cli.main(["status"]) == 0
        assert "Models    codex/some-model" in capsys.readouterr().out
        status = control.ask(home, "status")
        assert cli.main(["pair"]) == 0
        assert status and status["code"] in capsys.readouterr().out
        assert (home / "running.json").stat().st_mode & 0o077 == 0
        assert cli.main(["logs"]) == 0
        assert "offering codex/some-model" in capsys.readouterr().out
    finally:
        assert cli.main(["stop"]) == 0
    assert "Stopped." in capsys.readouterr().out
    assert cli.main(["status"]) == 1
    assert log.last(home, 1)[0].endswith("stopped")
    assert not list(home.glob("start-*"))


def test_a_start_that_fails_says_why(home, codex, capsys):
    codex()
    assert cli.main(["start", "--host", "192.0.2.1", "--model", "codex/some-model"]) == 2
    assert "cannot listen on 192.0.2.1" in capsys.readouterr().err


def test_a_program_that_was_killed_is_not_running(home):
    home.mkdir(parents=True)
    (home / "running.json").write_text(json.dumps({"host": "127.0.0.1", "port": 1, "key": "k", "pid": os.getpid()}))
    assert control.ask(home, "status") is None


def test_only_this_computer_can_give_commands(computer):  # noqa: F811
    computer.key = ""
    assert computer.ask("POST", "/v1/computer/status", {})[0] == 401
    computer.key = computer.pair(computer.companion.identity.code)[1]["key"]
    computer.companion.control_key = "secret"
    assert computer.ask("POST", "/v1/computer/status", {})[0] == 401
    computer.key = "secret"
    assert computer.ask("POST", "/v1/computer/status", {})[1]["phones"][0]["talking"] is None
    assert computer.ask("GET", "/v1/models")[0] == 401


def test_phones_are_listed_renamed_and_removed(home, capsys):
    home.mkdir(parents=True)
    phones = Phones(home)
    (one, key), (two, _), _ = phones.add("Pixel 8"), phones.add("Pixel 8"), phones.add("\x1b[31mTab\nlet" + "x" * 99)
    assert cli.main(["phones"]) == 0
    listed = capsys.readouterr().out
    assert one.id in listed and "\x1b" not in listed and "x" * 41 not in listed
    assert cli.main(["phones", "remove", "Pixel 8"]) == 2
    assert "several" in capsys.readouterr().err
    assert cli.main(["phones", "rename", two.id, "Old phone"]) == 0
    assert cli.main(["phones", "remove", "old PHONE"]) == 0
    assert cli.main(["phones", "remove"]) == 2
    left = Phones(home)
    assert len(left.all()) == 2 and left.of(key)
    assert cli.main(["phones", "remove", "--all"]) == 0
    assert Phones(home).of(key) is None


def test_removing_a_phone_ends_its_conversation(tmp_path, monkeypatch):
    monkeypatch.setattr(Companion, "_prepare", lambda *_: None)
    monkeypatch.setattr(Companion, "_open", lambda *_: Scripted(lambda text, tool: text))
    companion = Companion(Identity(tmp_path), ["codex/a"], "low", False, print)
    (phone, key), (other, _) = companion.identity.phones.add("Pixel"), companion.identity.phones.add("Tablet")
    number = companion.start(phone, "codex/a", "", TOOLS)
    assert [one["talking"] for one in companion.status()["phones"]] == ["codex/a", None]
    companion.control("remove", {"id": other.id})
    assert companion.talk(number).next(["hi"], None, 5) == {"text": "hi"}
    companion.control("remove", {"id": phone.id})
    with pytest.raises(Lost):
        companion.talk(number)
    with pytest.raises(Lost):
        companion.start(phone, "codex/a", "", TOOLS)
    assert companion.identity.phones.of(key) is None
    companion.close()


def test_a_phone_can_leave(computer):  # noqa: F811
    computer.key = computer.pair(computer.companion.identity.code)[1]["key"]
    assert computer.ask("DELETE", "/v1/phone")[0] == 200
    assert computer.ask("GET", "/v1/models")[0] == 401


def test_the_log_has_the_steps_but_not_the_words(computer, codex, tmp_path):  # noqa: F811
    log.begin(tmp_path, show=False)
    computer.key = computer.pair(computer.companion.identity.code)[1]["key"]
    codex({"call": [["read_screen", {"app": "private-argument"}]], "say": "private answer"})
    path = "/v1/conversations/" + computer.ask("POST", "/v1/conversations", {"model": "codex/some-model", "instructions": "", "tools": TOOLS})[1]["id"]
    call = computer.ask("POST", path, {"said": ["private words"]})[1]["call"]
    computer.ask("POST", path, {"result": {"id": call["id"], "output": "private screen"}})
    computer.ask("DELETE", path)
    log.end()
    text = "\n".join(log.last(tmp_path, 99))
    assert "Phone was paired from 127.0.0.1" in text and "read_screen on the phone took" in text and "answered after" in text
    assert "private" not in text and computer.key not in text


def test_the_log_is_followed_into_a_new_file(tmp_path):
    got = []
    (tmp_path / log.NAME).write_text("old\n")

    def read():
        for line in log.follow(tmp_path, 0.01):
            got.append(line)
            if line == "last":
                return

    reader = threading.Thread(target=read, daemon=True)
    reader.start()
    time.sleep(0.2)
    with (tmp_path / log.NAME).open("a") as out:
        out.write("one\n")
    time.sleep(0.2)
    (tmp_path / log.NAME).rename(tmp_path / f"{log.NAME}.1")
    (tmp_path / log.NAME).write_text("last\n")
    reader.join(5)
    assert got == ["one", "last"]


def test_the_doctor_names_what_is_missing(home, codex, monkeypatch, capsys):
    monkeypatch.setattr(doctor, "address", lambda: "192.168.1.5")
    monkeypatch.setattr(doctor, "_answers", lambda *_: False)
    monkeypatch.setattr(doctor, "_firewall", lambda: ("ufw", "sudo ufw allow {port}/tcp"))
    monkeypatch.setattr(claude, "installed", lambda: False)
    monkeypatch.setenv("ALONE", "1")  # Nothing but the account is asked for.
    codex()
    assert cli.main(["doctor"]) == 0
    said = capsys.readouterr().out
    assert "ok    Codex 0.179, signed in with ChatGPT" in said and "sudo ufw allow 8765/tcp" in said and "tap-companion start" in said
    monkeypatch.setenv("ACCOUNT", "apiKey")
    assert cli.main(["doctor"]) == 1
    assert "fail  Codex is not signed in" in capsys.readouterr().out
    monkeypatch.delenv("ALONE")
    monkeypatch.setattr(doctor, "PATIENCE", 1)
    assert cli.main(["doctor"]) == 1
    assert "fail  Codex did not answer within 1 seconds" in capsys.readouterr().out

def test_offline_edits_cannot_run_while_the_server_owns_the_state(home, capsys):
    home.mkdir(parents=True)
    phone, _ = Phones(home).add("Pixel")
    with files.exclusive(home):
        assert cli.main(["phones", "remove", phone.id]) == 2
    assert "already running" in capsys.readouterr().err
    assert len(Phones(home).all()) == 1


def test_model_error_details_stay_out_of_the_log(tmp_path, monkeypatch):
    def fail(text, tool):
        raise CompanionError(text)

    monkeypatch.setattr(Companion, "_prepare", lambda *_: None)
    monkeypatch.setattr(Companion, "_open", lambda *_: Scripted(fail))
    companion = Companion(Identity(tmp_path), ["codex/a"], "low", False, print)
    log.begin(tmp_path, show=False)
    try:
        phone, _ = companion.identity.phones.add("Pixel")
        number = companion.start(phone, "codex/a", "", TOOLS)
        assert companion.talk(number).next(["private error details"], None, 5) == {"error": "private error details"}
        lines = "\n".join(log.last(tmp_path, 10))
        assert "failed after" in lines and "private error details" not in lines
    finally:
        companion.close()
        log.end()
