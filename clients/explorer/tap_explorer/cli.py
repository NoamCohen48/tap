"""`tap-explorer`: serve the map page on loopback, and keep maps. Never starts the Tap server."""

from __future__ import annotations

import argparse
import asyncio
import contextlib
import os
import pathlib
import secrets
import socket
import sys
from collections.abc import AsyncIterator

import uvicorn
from connectrpc.code import Code
from connectrpc.errors import ConnectError
from tap_e2e import TapClient, TapError
from tap_e2e.proto import app_map_pb2 as app_map
from tap_e2e.proto import history_pb2 as history

from . import __version__, compare
from ._gen import explorer_pb2 as pb
from .crawler.rules import Rules
from .crawler.rules import load as load_rules
from .crawler.run import Job, crawl
from .server import create_app
from .service import SUFFIX, Explorer

CHUNK = 1 << 20


def main(argv: list[str] | None = None) -> None:
    """Parse the command line and run the chosen command until it ends."""
    parser = argparse.ArgumentParser(
        prog="tap-explorer",
        description="A map of an app's screens, drawn from Tap sessions.",
    )
    parser.add_argument(
        "--version", action="version", version=f"tap-explorer {__version__}"
    )
    commands = parser.add_subparsers(dest="command", required=True)
    page = commands.add_parser("open", help="show a map in the browser")
    page.add_argument(
        "connection",
        nargs="?",
        default="",
        help="the connection to show first (default: the newest)",
    )
    page.add_argument(
        "--map", default="", metavar="NAME", help="show a saved map instead"
    )
    page.add_argument(
        "--app",
        default="",
        metavar="PACKAGE",
        help="the app to map (default: the one the session launched most)",
    )
    page.add_argument(
        "--port",
        type=int,
        default=0,
        help="loopback port (default: choose an unused port)",
    )
    commands.add_parser("maps", help="list the saved maps")
    save = commands.add_parser(
        "save", help="add sessions to a saved map, which the first one creates"
    )
    save.add_argument("name", help="letters, digits, dots, dashes and underscores")
    save.add_argument(
        "connections",
        nargs="*",
        metavar="connection",
        help="the connections to add (default: the newest)",
    )
    save.add_argument(
        "--app", default="", metavar="PACKAGE", help="the app of a new map"
    )
    export = commands.add_parser("export", help="write a saved map to one file")
    export.add_argument("name")
    export.add_argument(
        "file", nargs="?", type=pathlib.Path, help=f"default: NAME{SUFFIX}"
    )
    load = commands.add_parser("import", help="save an exported map")
    load.add_argument("file", type=pathlib.Path)
    load.add_argument("name", nargs="?", help="default: the file's name")
    delete = commands.add_parser("delete", help="delete a saved map and its pictures")
    delete.add_argument("name")
    differ = commands.add_parser(
        "compare",
        help="list the screens that differ between two versions or runs",
        description="List the screens that differ between two sides. A side is a saved map (NAME), "
        "one version of the app in it (NAME@VERSION), or sessions (CONNECTION[,CONNECTION...]). A "
        "screen that the after side did not reach can still be in the app.",
    )
    differ.add_argument("before")
    differ.add_argument("after", nargs="?", help="default: the newest session")
    differ.add_argument(
        "--app",
        default="",
        metavar="PACKAGE",
        help="the app, when both sides are sessions (default: the one they launched most)",
    )
    differ.add_argument("--json", action="store_true", help="print the result as JSON")
    differ.add_argument(
        "--exit-code",
        action="store_true",
        help="end with 1 when something differs, as in git diff",
    )
    walk = commands.add_parser(
        "run",
        help="walk through an app on an emulator and put its screens on a map",
        description="Walk through an app on an emulator and put its screens on a map. It presses "
        "what it finds, except what looks like deleting, paying, sending or signing out. That "
        "is judged by words and can miss: use a test build and test data.",
    )
    walk.add_argument("package", help="the app's package name")
    walk.add_argument(
        "--map", metavar="NAME", help="the map to add to (default: the package name)"
    )
    walk.add_argument("--serial", help="default: the only emulator")
    walk.add_argument("--activity", help="start here instead of the launcher's activity")
    walk.add_argument(
        "--rules",
        type=pathlib.Path,
        metavar="FILE",
        help="what it may and may not press, and values for fields (TOML)",
    )
    walk.add_argument(
        "--clear-data", action="store_true", help="clear the app's data first"
    )
    walk.add_argument(
        "--inputs", type=int, default=300, help="stop after this many (default: 300)"
    )
    walk.add_argument(
        "--minutes", type=float, default=20, help="stop after this long (default: 20)"
    )
    walk.add_argument("--json", action="store_true", help="print the result as JSON")
    args = parser.parse_args(argv)
    if args.command == "run":
        if args.inputs < 1 or not 0 < args.minutes <= 24 * 60:
            parser.error("--inputs and --minutes must be more than 0")
        sys.exit(run_crawl(args))
    if args.command == "open":
        if not 0 <= args.port <= 65535:
            parser.error("--port must be 0..65535")
        if args.map and (args.connection or args.app):
            parser.error("--map shows a saved map: give no connection and no --app")
        serve(Explorer(args.connection, args.app, map_name=args.map), args.port)
        return
    if args.command == "compare":
        sys.exit(run_compare(args))
    try:
        print(asyncio.run(run(args, Explorer())))
    except ConnectError as error:
        sys.exit(f"tap-explorer: {error.message}")
    except OSError as error:
        sys.exit(f"tap-explorer: {error}")


def run_crawl(args: argparse.Namespace) -> int:
    """Crawls and prints what came of it; 1 when it could not go on."""
    try:
        job = Job(
            args.package,
            args.map or args.package,
            args.serial,
            args.activity,
            load_rules(args.rules) if args.rules else Rules(),
            args.clear_data,
            args.inputs,
            args.minutes * 60,
        )
        with TapClient.create() as client:
            report = crawl(client, job, lambda text: print(text, file=sys.stderr))
    except (TapError, ValueError, OSError) as error:
        print(f"tap-explorer: {error}", file=sys.stderr)
        return 1
    print(report.json() if args.json else report.text())
    return int(report.result.failed)


def run_compare(args: argparse.Namespace) -> int:
    """Compares and prints; 2 when it could not, so that 1 only ever means a difference."""

    async def found() -> app_map.CompareMapsResponse:
        explorer = Explorer()
        try:
            after = args.after or (await newest(explorer))[0]
            saved = await explorer.list_maps(app_map.ListMapsRequest())
            names = {one.name for one in saved.maps}
            return await explorer.compare_maps(
                app_map.CompareMapsRequest(
                    before=side(args.before, names, args.app),
                    after=side(after, names, args.app),
                )
            )
        finally:
            await explorer.close()

    try:
        result = asyncio.run(found())
    except ConnectError as error:
        print(f"tap-explorer: {error.message}", file=sys.stderr)
        return 2
    print(compare.as_json(result) if args.json else compare.as_text(result))
    return int(args.exit_code and bool(result.changes))


def side(text: str, maps: set[str], app: str) -> app_map.MapSide:
    """What `text` names: a map when one has that name, else connections."""
    name, _, version = text.partition("@")
    if version or name in maps:
        return app_map.MapSide(map_name=name, app_version=version)
    return app_map.MapSide(
        selection=history.HistorySelection(connection_ids=name.split(",")),
        package_name=app,
    )


async def run(args: argparse.Namespace, explorer: Explorer) -> str:
    """One command on the saved maps; returns what to print."""
    try:
        if args.command == "maps":
            found = await explorer.list_maps(app_map.ListMapsRequest())
            return "\n".join(map(describe, found.maps)) or "No saved maps."
        if args.command == "save":
            connections = args.connections or await newest(explorer)
            added = await explorer.add_to_map(
                app_map.AddToMapRequest(
                    map_name=args.name,
                    selection=history.HistorySelection(connection_ids=connections),
                    package_name=args.app,
                )
            )
            return f"Added {added.added_visits} steps.\n{describe(added.map)}"
        if args.command == "export":
            file = args.file or pathlib.Path(args.name + SUFFIX)
            async with contextlib.aclosing(explorer.export_map(args.name)) as chunks:
                # A refusal comes before the first chunk, so it leaves no file behind.
                first = await anext(chunks, b"")
                with file.open("xb") as out:
                    out.write(first)
                    async for chunk in chunks:
                        out.write(chunk)
            return f"Wrote {file}"
        if args.command == "import":
            name = args.name or args.file.name.removesuffix(SUFFIX)
            return describe(await explorer.import_map(name, read(args.file)))
        await explorer.delete_map(app_map.DeleteMapRequest(map_name=args.name))
        return f"Deleted {args.name}."
    finally:
        await explorer.close()


async def newest(explorer: Explorer) -> list[str]:
    """The connection with the newest call."""
    found = await explorer.list_sessions(pb.ListSessionsRequest())
    if not found.sessions:
        raise ConnectError(
            Code.NOT_FOUND, "the server keeps no session; name a connection"
        )
    return [found.sessions[0].connection_id]


async def read(file: pathlib.Path) -> AsyncIterator[bytes]:
    with file.open("rb") as source:
        while chunk := source.read(CHUNK):
            yield chunk


def describe(saved: app_map.SavedMap) -> str:
    paths = "1 device path" if saved.lanes == 1 else f"{saved.lanes} device paths"
    return (
        f"{saved.name}  {saved.package_name}  {paths}, "
        f"{saved.visits} steps, {saved.retained_bytes / 1_000_000:.1f} MB"
    )


def serve(explorer: Explorer, port: int) -> None:
    """Serve the page until interrupted, and print its login link."""
    token = secrets.token_urlsafe(32)
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as listener:
        if os.name == "posix":
            # Else the same --port is refused for a minute after the last run.
            listener.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            listener.bind(("127.0.0.1", port))
        except OSError as error:
            sys.exit(f"tap-explorer: port {port}: {error.strerror}")
        listener.listen(128)
        port = listener.getsockname()[1]
        print(f"Tap Explorer: http://127.0.0.1:{port}/login?t={token}", flush=True)
        config = uvicorn.Config(
            create_app(token, explorer), host="127.0.0.1", port=port, access_log=False
        )
        uvicorn.Server(config).run(sockets=[listener])


if __name__ == "__main__":
    main()
