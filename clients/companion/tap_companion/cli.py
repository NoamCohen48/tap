"""``tap-companion``: serves the phones, and the commands to look after it."""

from __future__ import annotations

import argparse
import contextlib
import pathlib
import sys
import time

from . import CompanionError, __version__, control, doctor, log, run, service
from .files import exclusive, folder as home
from .harness import EFFORTS
from .phones import Phones


def _serve(folder: pathlib.Path, options: argparse.Namespace) -> int:
    run.serve(folder, options)
    return 0


def _start(folder: pathlib.Path, options: argparse.Namespace) -> int:
    status, started = run.start(folder, options)
    print("Started. tap-companion stop ends it." if started else "Already running.")
    _show(status)
    if not status["phones"]:
        print(_invitation(status))
    return 0


def _stop(folder: pathlib.Path, options: argparse.Namespace) -> int:
    print("Stopped." if run.stop(folder) else "It was not running.")
    return 0


def _status(folder: pathlib.Path, options: argparse.Namespace) -> int:
    status = control.ask(folder, "status")
    if status is None:
        print("Not running. Start it with tap-companion start.")
        return 1
    _show(status)
    return 0


def _pair(folder: pathlib.Path, options: argparse.Namespace) -> int:
    status = control.ask(folder, "status")
    if status is None:
        raise CompanionError("it is not running: tap-companion start")
    print(_invitation(status))
    return 0


def _phones(folder: pathlib.Path, options: argparse.Namespace) -> int:
    status = control.ask(folder, "status")
    if options.action is None:
        _list(status["phones"] if status else [vars(phone) for phone in Phones(folder).all()])
    elif options.action == "remove" and options.all == bool(options.phone):
        raise CompanionError("name the phone to remove, or use --all")
    elif status:
        fields = {"id": options.phone or ""} if options.action == "remove" else {"id": options.phone, "name": options.name}
        if control.ask(folder, options.action, **fields) is None:
            raise CompanionError("tap-companion stopped responding; check its status and try again")
    else:
        with exclusive(folder):
            phones = Phones(folder)
            if options.action == "rename":
                phones.rename(phones.find(options.phone).id, options.name)
            else:
                for phone in phones.all() if options.all else [phones.find(options.phone)]:
                    phones.remove(phone.id)
                    print(f"Removed {phone.name}.")
    return 0


def _logs(folder: pathlib.Path, options: argparse.Namespace) -> int:
    if options.lines < 0:
        raise CompanionError("--lines must be zero or more")
    for line in log.last(folder, options.lines):
        print(line)
    if options.follow:
        with contextlib.suppress(KeyboardInterrupt):
            for line in log.follow(folder):
                print(line, flush=True)
    return 0


def _doctor(folder: pathlib.Path, options: argparse.Namespace) -> int:
    worst = 0
    for state, text in doctor.check(folder, options.claude_plan):
        print(f"{state:<5} {text}", flush=True)
        worst |= state == "fail"
    return worst


def _invitation(status: dict) -> str:
    return run.invitation(run.place(status["host"], status["port"]), status["code"])


def _show(status: dict) -> None:
    print(f"Running   since {_when(status['began'])}, process {status['pid']}, version {status['version']}")
    print(f"Mode      {service.mode(status)}")
    print(f"Address   {run.place(status['host'], status['port'])}")
    print(f"Models    {', '.join(status['models'])}")
    print(f"Phones    {len(status['phones'])} paired")
    if status["phones"]:
        _list(status["phones"])


def _list(phones: list[dict]) -> None:
    if not phones:
        print("No phone is paired. tap-companion pair shows how to add one.")
    wide = max((len(phone["name"]) for phone in phones), default=0)
    for phone in phones:
        seen = f"talking now with {phone['talking']}" if phone.get("talking") else f"last seen {_when(phone['seen'])}"
        print(f"  {phone['id']}  {phone['name']:<{wide}}  {seen}")


def _when(moment: float) -> str:
    if not moment:
        return "never"
    there, now = time.localtime(moment), time.localtime()
    return time.strftime("%H:%M" if there[:3] == now[:3] else "%Y-%m-%d %H:%M", there)


def parser() -> argparse.ArgumentParser:
    made = argparse.ArgumentParser(
        prog="tap-companion", description="Let the Ask Tap app on a phone use Codex or Claude on this computer. Without a command: serve.",
    )
    made.add_argument("--version", action="version", version=f"tap-companion {__version__}")
    commands = made.add_subparsers(dest="command", required=True, metavar="COMMAND")

    def command(name, work, text):
        one = commands.add_parser(name, help=text, description=text[0].upper() + text[1:] + ".")
        one.set_defaults(work=work)
        return one

    def claude_plan(one):
        one.add_argument("--claude-plan", action="store_true",
                         help="let Claude use your own claude.ai plan; whether that fits Anthropic's terms is yours to check")

    for name, work, text in (("serve", _serve, "serve the phones in this terminal, until Ctrl+C"), ("start", _start, "start the user service for the phones")):
        one = command(name, work, text)
        one.add_argument("--model", action="append", default=[], metavar="HARNESS/NAME",
                         help="offer this model, such as codex/gpt-6-luna; repeatable (default: one for each harness that is set up)")
        one.add_argument("--effort", choices=EFFORTS, default="low", help="how long the model thinks before each step (default: low)")
        claude_plan(one)
        one.add_argument("--host", default="0.0.0.0", help="listen only on this address of the computer")
        one.add_argument("--port", type=int, default=run.PORT, help=f"the port the phone connects to (default: {run.PORT})")
        one.add_argument("--daemon", action="store_true", help=argparse.SUPPRESS)
        one.add_argument("--background", action="store_true", help=argparse.SUPPRESS)
    command("stop", _stop, "stop it, wherever it was started")
    command("status", _status, "show whether it runs, its address and models, and who is connected")
    command("pair", _pair, "show the address and code that add a phone")
    phones = command("phones", _phones, "list, rename or remove the paired phones")
    actions = phones.add_subparsers(dest="action", metavar="ACTION")
    remove = actions.add_parser("remove", help="end a phone's conversation and lock it out until it is paired again")
    remove.add_argument("phone", nargs="?", help="its ID or name")
    remove.add_argument("--all", action="store_true", help="remove every phone")
    rename = actions.add_parser("rename", help="give a phone another name here")
    rename.add_argument("phone", help="its ID or name")
    rename.add_argument("name")
    logs = command("logs", _logs, "show what happened: connections, steps and errors, but never what was said or is on the screen")
    logs.add_argument("-f", "--follow", action="store_true", help="go on showing new lines, until Ctrl+C")
    logs.add_argument("-n", "--lines", type=int, default=50, help="how many of the last lines to show (default: 50)")
    claude_plan(command("doctor", _doctor, "check the models, the network and the firewall"))
    return made


def main(argv: list[str] | None = None) -> int:
    given = sys.argv[1:] if argv is None else argv
    if not given or (given[0].startswith("-") and given[0] not in ("-h", "--help", "--version")):
        given = ["serve", *given]
    commands = parser()
    options = commands.parse_args(given)
    if hasattr(options, "port") and not 0 <= options.port <= 65535:
        commands.error("--port must be between 0 and 65535")
    try:
        return options.work(home(), options)
    except CompanionError as error:
        run.say(f"error: {error}")
        return 2
