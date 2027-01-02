"""Run the service commands with fake managers and real companion processes."""

from __future__ import annotations

import json
import os
import pathlib
import plistlib
import socket
import sys
from types import SimpleNamespace

import pytest

from tap_companion import cli, control, service

MANAGER = """#!{python}
import json
import os
import pathlib
import plistlib
import re
import signal
import subprocess
import sys
from contextlib import suppress

home = pathlib.Path.home()
pid = home / 'child'
args = sys.argv[1:]
if args[0] == '--user':
    args.pop(0)
unit = home / '.config/systemd/user/tap-companion.service'
action = args[0]
with (home / 'manager-calls').open('a') as calls:
    print(action, file=calls)
if action == 'print' and '/' in args[1] and args[1].count('/') == 2:
    sys.exit(0 if pid.exists() else 1)
if action in ('start', 'bootstrap'):
    if (home / 'reject').exists():
        sys.exit(1)
    if action == 'bootstrap':
        command = plistlib.loads(pathlib.Path(args[-1]).read_bytes())['ProgramArguments']
    else:
        line = next(line for line in unit.read_text().splitlines() if line.startswith('ExecStart='))
        command = [json.loads(word).replace('%%', '%').replace('$$', '$')
                   for word in re.findall(r'"(?:[^"\\\\]|\\\\.)*"', line)]
    child = subprocess.Popen(command, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    pid.write_text(str(child.pid))
elif action in ('stop', 'bootout') and pid.exists():
    with suppress(ProcessLookupError):
        os.kill(int(pid.read_text()), signal.SIGTERM)
    pid.unlink()
    import time
    until = time.monotonic() + 5
    while (home / '.tap/companion/running.json').exists() and time.monotonic() < until:
        time.sleep(0.02)
"""

OPTIONS = ["--host", "127.0.0.1", "--port", "0", "--model", "codex/test"]


@pytest.fixture(params=["systemctl", "launchctl"])
def managed(request, tmp_path, monkeypatch):
    folder = tmp_path / "home %h \"$USER"
    folder.mkdir()
    programs = tmp_path / "my %t $PATH programs"
    programs.mkdir()
    manager = programs / request.param
    manager.write_text(MANAGER.format(python=sys.executable))
    manager.chmod(0o755)
    codex = programs / "codex"
    codex.write_text("#!/bin/sh\nexit 0\n")
    codex.chmod(0o755)
    monkeypatch.setenv("HOME", str(folder))
    monkeypatch.setenv("PATH", str(programs))
    monkeypatch.delenv("XDG_CONFIG_HOME", raising=False)
    monkeypatch.setenv("CODEX_HOME", str(folder))
    monkeypatch.setenv("ANTHROPIC_API_KEY", "secret-key")
    monkeypatch.setattr(service, "sys", SimpleNamespace(platform="linux" if request.param == "systemctl" else "darwin"))
    found = service.find()
    assert found is not None
    try:
        yield folder, found
    finally:
        cli.main(["stop"])


def test_login_service_can_be_updated_and_removed(managed, capsys):
    home, manager = managed
    folder = home / ".tap/companion"
    assert cli.main(["start", *OPTIONS]) == 0
    output = capsys.readouterr()
    assert "Daemon (starts at login)" in output.out
    assert "does not receive ANTHROPIC_API_KEY" in output.err
    original = control.ask(folder, "status")
    assert original is not None
    definition = manager.path.read_bytes()
    assert b"secret-key" not in definition
    if manager.domain:
        arguments = plistlib.loads(definition)["ProgramArguments"]
        assert f"PATH={os.environ['PATH']}" in arguments
        assert f"CODEX_HOME={home}" in arguments
    else:
        assert b"StartLimitBurst=5" in definition
        assert b'%%h \\"$$USER' in definition
        assert b"%%t $$PATH" in definition
    assert cli.main(["start", *OPTIONS]) == 0
    assert "Already running." in capsys.readouterr().out
    assert cli.main(["start", *OPTIONS[:-1], "codex/changed", "--effort", "high"]) == 0
    changed = control.ask(folder, "status")
    assert changed and changed["pid"] != original["pid"] and changed["models"] == ["codex/changed"]
    assert b"high" in manager.path.read_bytes()
    assert cli.main(["stop"]) == 0
    assert not manager.path.exists()
    assert control.ask(folder, "status") is None
    calls = (home / "manager-calls").read_text().splitlines()
    assert ("bootout" if manager.domain else "disable") in calls


def test_failed_start_leaves_no_login_service(managed, capsys):
    home, manager = managed
    with socket.socket() as occupied:
        occupied.bind(("127.0.0.1", 0))
        occupied.listen()
        port = str(occupied.getsockname()[1])
        assert cli.main(["start", *OPTIONS, "--port", port]) == 2
        assert "cannot listen" in capsys.readouterr().err
        assert not manager.path.exists()
    (home / "reject").touch()
    assert cli.main(["start", *OPTIONS]) == 2
    assert "user service manager could not" in capsys.readouterr().err
    assert not manager.path.exists()


def test_systemd_escapes_arguments():
    assert service.unit_argument('/my path/"hello"\\%t/$USER') == r'"/my path/\"hello\"\\%%t/$$USER"'
