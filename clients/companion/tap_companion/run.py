"""Serving the phones, in this terminal or in the background."""

from __future__ import annotations

import argparse
import contextlib
import pathlib
import signal
import socket
import subprocess
import sys
import tempfile
import threading
import time
from typing import Any

from . import CompanionError, control, files, log, service
from .harness import HARNESSES, claude
from .identity import Identity
from .phones import Phone
from .server import Companion, Server, address, usable

PORT = 8765
HELP = "https://noamcohen48.github.io/tap/guide/companion/"
STARTING = 20.0


def say(line: str) -> None:
    print(line, file=sys.stderr, flush=True)


def place(host: str, port: int) -> str:
    """What to enter on the phone."""
    at = address() if host == "0.0.0.0" else host
    return at if port == PORT else f"{at}:{port}"


def invitation(at: str, code: str) -> str:
    return f"To add a phone: Ask Tap > Provider > Remote > Pair\n  Address  {at}\n  Code     {code}"


def models(options: argparse.Namespace, *, managed: bool = False) -> list[str]:
    for model in options.model:
        name, _, chosen = model.partition("/")
        if name not in HARNESSES or not chosen:
            raise CompanionError(f"--model: write it as {' or '.join(f'{one}/NAME' for one in HARNESSES)}")
    found = options.model or [
        f"{name}/{entry.model}" for name, entry in HARNESSES.items()
        if _usable(name, options.claude_plan, managed)
    ]
    if managed:
        for model in found:
            name = model.partition("/")[0]
            if not _usable(name, options.claude_plan, managed):
                raise CompanionError(f"{name} is not set up for the service: run tap-companion doctor, or see {HELP}")
    if not found:
        where = "for the service" if managed else "here"
        raise CompanionError(f"neither Codex nor Claude is set up {where}: run tap-companion doctor, or see {HELP}")
    return found


def _usable(name: str, plans: bool, managed: bool) -> bool:
    return (not managed or name != "claude" or plans) and usable(name, plans)


def _not_twice(folder: pathlib.Path) -> None:
    status = control.ask(folder, "status")
    if status:
        raise CompanionError(f"it is already running (process {status['pid']}): see tap-companion status, or end it with tap-companion stop")


def serve(folder: pathlib.Path, options: argparse.Namespace) -> None:
    """Until Ctrl+C or ``stop``."""
    with files.exclusive(folder):
        _serve(folder, options)


def _serve(folder: pathlib.Path, options: argparse.Namespace) -> None:
    offered = models(options, managed=options.daemon)
    identity = Identity(folder)
    at = place(options.host, options.port)
    shown = not options.background

    def paired(phone: Phone) -> None:
        if shown:
            say(f"{phone.name} is paired.\n{invitation(at, identity.code)}")

    def ended(*_: Any) -> None:
        raise KeyboardInterrupt

    log.begin(folder, shown)
    try:
        companion = Companion(identity, offered, options.effort, options.claude_plan, paired, fixed=bool(options.model), managed=options.daemon)
    except BaseException:
        log.end()
        raise
    try:
        try:
            server = Server(companion, options.host, options.port)
        except OSError as error:
            raise CompanionError(f"cannot listen on {options.host}:{options.port}: {error.strerror}") from None
        # From another thread: the request that asks for it is served by this one.
        companion.daemon = options.daemon
        companion.stop = lambda: threading.Thread(target=server.shutdown, daemon=True).start()
        signal.signal(signal.SIGTERM, ended)
        with server, control.running(folder, options.host, server.server_address[1]) as companion.control_key:
            log.log.info("started at %s, offering %s", at, ", ".join(offered))
            if shown:
                say(f"{invitation(at, identity.code)}\nCtrl+C ends it. In another terminal: tap-companion status, phones, doctor")
            with contextlib.suppress(KeyboardInterrupt):
                server.serve_forever()
            log.log.info("stopped")
    finally:
        companion.close()
        log.end()


def start(folder: pathlib.Path, options: argparse.Namespace) -> tuple[dict, bool]:
    """Start serving and wait for the server to answer. Return its status and whether it started."""
    command = [sys.executable, "-m", "tap_companion", "serve", "--background", "--host", options.host, "--port", str(options.port), "--effort", options.effort]
    command += [part for model in options.model for part in ("--model", model)] + ["--claude-plan"] * options.claude_plan
    with files.exclusive(folder, "service.lock"):
        manager = service.find()
        if manager:
            return _start_service(folder, options, manager, command)
        models(options)
        _not_twice(folder)
        say("No user service manager is available. This process will not come back after a restart.")
        return _detach(folder, command), True


def _start_service(folder: pathlib.Path, options: argparse.Namespace, manager: service.Service, command: list[str]) -> tuple[dict, bool]:
    definition = manager.definition([*command, "--daemon"])
    status = control.ask(folder, "status")
    if status and not status.get("daemon"):
        _not_twice(folder)
    if status and manager.path.exists() and manager.path.read_bytes() == definition:
        return status, False

    if claude.paid():
        say("The service does not receive ANTHROPIC_API_KEY or Claude cloud environment variables.")
    models(options, managed=True)
    _check_port(options.host, options.port, status)

    manager.remove()
    manager.install(definition)
    try:
        until = time.monotonic() + STARTING
        while time.monotonic() < until:
            status = control.ask(folder, "status")
            if status and status.get("daemon"):
                return status, True
            time.sleep(0.1)
        raise CompanionError(f"the service did not start within {STARTING:.0f} seconds: see tap-companion logs")
    except BaseException:
        manager.remove()
        raise


def _check_port(host: str, port: int, status: dict | None) -> None:
    try:
        if status and port == status["port"]:
            # The old listener may cover the new address until the service stops.
            socket.getaddrinfo(host, port, socket.AF_INET, socket.SOCK_STREAM)
            return
        with socket.socket() as probe:
            probe.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            probe.bind((host, port))
            probe.listen()
    except (OSError, OverflowError) as error:
        raise CompanionError(f"cannot listen on {host}:{port}: {error}") from None


def _detach(folder: pathlib.Path, command: list[str]) -> dict:
    errors = tempfile.NamedTemporaryFile(dir=folder, prefix="start-", delete=False)
    said = pathlib.Path(errors.name)
    apart: dict[str, Any] = {"start_new_session": True}
    if sys.platform == "win32":
        apart = {"creationflags": subprocess.CREATE_NEW_PROCESS_GROUP | subprocess.DETACHED_PROCESS}
    process = None
    try:
        with errors:
            process = subprocess.Popen(command, cwd=folder, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=errors, **apart)
        until = time.monotonic() + STARTING
        while time.monotonic() < until:
            if process.poll() is not None:
                lines = said.read_text(errors="replace").strip().splitlines()
                raise CompanionError(lines[-1].removeprefix("error: ") if lines else "it ended at once")
            status = control.ask(folder, "status")
            if status and status["pid"] == process.pid:
                return status
            time.sleep(0.1)
        raise CompanionError(f"it did not start within {STARTING:.0f} seconds: see tap-companion logs")
    except BaseException:
        if process is not None and process.poll() is None:
            process.terminate()
            try:
                process.wait(timeout=3)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()
        raise
    finally:
        with contextlib.suppress(OSError):  # Windows keeps a file that is in use.
            said.unlink()


def stop(folder: pathlib.Path) -> bool:
    """Whether there was one to stop. Returns once it is gone."""
    with files.exclusive(folder, "service.lock"):
        manager = service.find()
        removed = manager is not None and manager.remove()
        return _stop_process(folder) or removed


def _stop_process(folder: pathlib.Path) -> bool:
    if control.ask(folder, "stop") is None:
        return False
    until = time.monotonic() + 15
    while (folder / "running.json").exists():
        if time.monotonic() > until:
            raise CompanionError("it did not stop within 15 seconds")
        time.sleep(0.05)
    return True
