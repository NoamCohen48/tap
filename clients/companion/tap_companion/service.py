"""Install a service in the current user's login session."""

from __future__ import annotations

import contextlib
import os
import pathlib
import plistlib
import shutil
import subprocess
import sys
from dataclasses import dataclass

from . import CompanionError, files

UNIT = "tap-companion.service"
LABEL = "io.github.noamcohen48.tap-companion"
DAEMON = "Daemon (starts at login)"
PROCESS = "Process only (does not start at login)"


def _call(*command: str) -> bool:
    try:
        return subprocess.run(command, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=20).returncode == 0
    except (OSError, subprocess.TimeoutExpired):
        return False


def find() -> Service | None:
    if sys.platform == "linux" and (tool := shutil.which("systemctl")):
        if _call(tool, "--user", "show", "--property=Version"):
            config = pathlib.Path(os.environ.get("XDG_CONFIG_HOME") or pathlib.Path.home() / ".config")
            return Service(tool, config / "systemd/user" / UNIT)
    if sys.platform == "darwin" and (tool := shutil.which("launchctl")):
        domain = f"gui/{os.getuid()}"
        if _call(tool, "print", domain):
            return Service(tool, pathlib.Path.home() / "Library/LaunchAgents" / f"{LABEL}.plist", domain)
    return None


def unit_argument(value: str) -> str:
    if any(ord(char) < 32 or ord(char) == 127 for char in value):
        raise CompanionError("service arguments cannot contain control characters")
    escaped = value.replace("\\", "\\\\").replace('"', '\\"').replace("%", "%%").replace("$", "$$")
    return f'"{escaped}"'


@dataclass(frozen=True)
class Service:
    tool: str
    path: pathlib.Path
    domain: str = ""

    def _run(self, *args: str) -> bool:
        return _call(self.tool, *args) if self.domain else _call(self.tool, "--user", *args)

    def _require(self, *args: str) -> None:
        if not self._run(*args):
            raise CompanionError(f"the user service manager could not {args[0]} tap-companion")

    @property
    def target(self) -> str:
        return f"{self.domain}/{LABEL}"

    def definition(self, command: list[str]) -> bytes:
        # Start with a clean environment even if the manager has imported shell credentials.
        environment = {"HOME": str(pathlib.Path.home()), "PATH": os.environ.get("PATH", os.defpath)}
        environment.update({name: os.environ[name] for name in ("CODEX_HOME", "CLAUDE_CONFIG_DIR") if name in os.environ})
        args = ["/usr/bin/env", "-i", *(f"{key}={value}" for key, value in environment.items()), *command]
        if self.domain:
            return plistlib.dumps({
                "Label": LABEL, "ProgramArguments": args, "RunAtLoad": True,
                "KeepAlive": True, "ThrottleInterval": 5,
            })
        line = " ".join(map(unit_argument, args))
        return (
            "[Unit]\nDescription=Tap Companion\nStartLimitIntervalSec=60\nStartLimitBurst=5\n"
            f"[Service]\nExecStart={line}\nRestart=on-failure\nRestartSec=2\n"
            "StandardOutput=null\nStandardError=null\n"
            "[Install]\nWantedBy=default.target\n"
        ).encode()

    def install(self, definition: bytes) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True)
        try:
            files.write(self.path, definition)
            if self.domain:
                self._require("enable", self.target)
                self._require("bootstrap", self.domain, str(self.path))
            else:
                self._require("daemon-reload")
                self._require("enable", UNIT)
                self._require("start", UNIT)
        except BaseException:
            with contextlib.suppress(CompanionError):
                self.remove()
            raise

    def remove(self) -> bool:
        if not self.path.exists():
            return False
        if self.domain:
            if self._run("print", self.target):
                self._require("bootout", self.target)
        else:
            self._require("stop", UNIT)
            self._require("disable", UNIT)
        self.path.unlink()
        if not self.domain:
            self._require("daemon-reload")
        return True


def mode(status: dict) -> str:
    return DAEMON if status.get("daemon") else PROCESS
