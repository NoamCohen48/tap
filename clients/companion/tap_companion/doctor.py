"""Finds out why a phone cannot connect or a model does not answer. Asks no model anything and changes nothing."""

from __future__ import annotations

import pathlib
import shutil
import socket
import subprocess
import threading
from collections.abc import Iterator
from concurrent.futures import CancelledError

from . import CompanionError, control, harness, service
from .catalog import unavailable
from .harness import HARNESSES
from .phones import Phones
from .run import PORT
from .server import address

PATIENCE = 40
"""Codex can take half of it to start on a busy computer."""
Found = tuple[str, str]
"""``ok``, ``note`` or ``fail``, and what to read."""


def check(folder: pathlib.Path, plans: bool) -> Iterator[Found]:
    works = False
    for name in HARNESSES:
        found = _model(name, plans)
        works |= found[0] == "ok"
        yield found
    if not works:
        yield "fail", "No model works, so a phone gets no answers. Set up Codex or Claude."
    yield from _network(folder)


def _model(name: str, plans: bool) -> Found:
    if reason := unavailable(name, plans):
        return "note", reason
    try:
        started = harness.start(name, HARNESSES[name].model, "low", plans)
    except CompanionError as error:
        return "fail", str(error)
    late = threading.Event()

    def give_up() -> None:
        late.set()
        started.close()  # Which ends the check below.

    timer = threading.Timer(PATIENCE, give_up)
    timer.start()
    try:
        return "ok", started.check()
    except (CompanionError, CancelledError) as error:
        return "fail", f"{name.capitalize()} did not answer within {PATIENCE} seconds" if late.is_set() else str(error)
    finally:
        timer.cancel()
        started.close()


def _network(folder: pathlib.Path) -> Iterator[Found]:
    running = control.ask(folder, "status")
    at, port = address(), PORT
    if running:
        at, port = (at if running["host"] == "0.0.0.0" else running["host"]), running["port"]
        yield "ok", f"Running, process {running['pid']}. {service.mode(running)}."
    if at.startswith("127."):
        yield "fail", "This computer has no network address that a phone could reach"
        return
    if running:
        yield ("ok", f"Answers at {at}, port {port}") if _answers(at, port) else ("fail", f"Does not answer at {at}, port {port}")
    elif _answers("127.0.0.1", port):
        yield "fail", f"Another program uses port {port}: choose another with --port"
    else:
        yield "note", f"Not running: tap-companion start. This computer's address is {at}"
    phones = Phones(folder).all()
    yield "ok" if phones else "note", f"{len(phones)} paired phone(s)"
    wall = _firewall()
    if wall:
        name, command = wall
        yield "note", f"A firewall ({name}) is on. If a phone cannot connect, let it in: {command.format(port=port)}"


def _answers(host: str, port: int) -> bool:
    try:
        socket.create_connection((host, port), 2).close()
        return True
    except OSError:
        return False


def _firewall() -> tuple[str, str] | None:
    """The usual ones on Linux. Whether the port is open there can only be read with a password."""
    try:
        if "ENABLED=yes" in pathlib.Path("/etc/ufw/ufw.conf").read_text():
            return "ufw", "sudo ufw allow {port}/tcp"
    except OSError:
        pass
    if shutil.which("systemctl") and shutil.which("firewall-cmd"):
        try:
            state = subprocess.run(["systemctl", "is-active", "firewalld"], capture_output=True, text=True, timeout=5).stdout
        except (OSError, subprocess.TimeoutExpired):
            return None
        if state.strip() == "active":
            return "firewalld", "sudo firewall-cmd --add-port={port}/tcp, and once more with --permanent to keep it"
    return None
