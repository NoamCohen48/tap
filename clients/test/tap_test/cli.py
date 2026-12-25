"""``tap-test ui``: serves the page for the project in this folder. Never starts the Tap daemon."""

from __future__ import annotations

import argparse
import pathlib
import secrets
import socket
import sys
from collections.abc import Sequence

import uvicorn

from . import __version__, config
from .daemon import Daemon
from .project import Project, package_names
from .pytest_runner import PytestRunner, find_python
from .server import create_app


def parser() -> argparse.ArgumentParser:
    top = argparse.ArgumentParser(prog="tap-test", description="List, run and watch a project's tests in the browser.")
    top.add_argument("--version", action="version", version=f"tap-test {__version__}")
    commands = top.add_subparsers(dest="command", required=True)
    ui = commands.add_parser(
        "ui", help="open the project in this folder",
        description="Serves a page that lists the tests of this folder, runs them and shows what each did. "
        f"They are pytest tests, unless {config.NAME} names another runner.",
        epilog="Everything after -- goes to pytest as it is: tap-test ui tests/e2e -- -m 'not slow'",
    )
    ui.add_argument("paths", nargs="*", metavar="PATH", help="what to list (default: what pytest collects here)")
    ui.add_argument(
        "--app", action="append", default=[], metavar="PACKAGE",
        help="an app whose screens are kept around each input of the runs started here; repeatable "
        "(default: the project's tap_screens setting)",
    )
    ui.add_argument(
        "--also-watch", action="append", default=[], type=pathlib.Path, metavar="PATH",
        help="a file or folder besides the project's source files whose change runs tests again, such as the APK; repeatable",
    )
    ui.add_argument("--python", help="the Python the tests run with (default: the active or the project's environment)")
    ui.add_argument("--port", type=int, default=0, help="loopback port (default: an unused one)")
    return top


def main(argv: Sequence[str] | None = None) -> None:
    """Serves until interrupted, then stops a running test and gives its devices back."""
    words = list(sys.argv[1:] if argv is None else argv)
    options: list[str] = []
    if "--" in words:
        at = words.index("--")
        words, options = words[:at], words[at + 1 :]
    top = parser()
    args = top.parse_args(words)
    if not 0 <= args.port <= 65535:
        top.error("--port must be 0..65535")
    try:
        apps = package_names(args.app)
    except ValueError as error:
        top.error(str(error))
    directory = pathlib.Path.cwd()
    try:
        runner = config.load(directory)
    except config.BadConfig as error:
        top.error(str(error))
    if runner is None:
        runner = PytestRunner(directory, args.python or find_python(directory), tuple(args.paths), tuple(options))
    elif args.paths or args.python or options:
        top.error(f"PATH, --python and what follows -- are for pytest, but {config.NAME} names another runner")
    project = Project(runner, Daemon(), apps, [path.absolute() for path in args.also_watch])
    token = secrets.token_urlsafe(32)
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as listener:
        listener.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        listener.bind(("127.0.0.1", args.port))
        listener.listen(128)
        port = listener.getsockname()[1]
        print(f"tap-test: http://127.0.0.1:{port}/login?t={token}", flush=True)
        server = uvicorn.Config(
            create_app(token, project), host="127.0.0.1", port=port, access_log=False, log_level="warning",
            # The page's streams never end by themselves.
            timeout_graceful_shutdown=1,
        )
        uvicorn.Server(server).run(sockets=[listener])


if __name__ == "__main__":
    main()
