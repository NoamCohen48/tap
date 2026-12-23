"""`tap-explorer open`: serve the map page on loopback. Never starts the Tap server."""

from __future__ import annotations

import argparse
import secrets
import socket

import uvicorn

from . import __version__
from .server import create_app
from .service import Explorer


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
    page = commands.add_parser("open", help="show the map of a session in the browser")
    page.add_argument(
        "connection",
        nargs="?",
        default="",
        help="the connection to show first (default: the newest)",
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
    args = parser.parse_args(argv)
    if not 0 <= args.port <= 65535:
        parser.error("--port must be 0..65535")
    serve(Explorer(args.connection, args.app), args.port)


def serve(explorer: Explorer, port: int) -> None:
    """Serve the page until interrupted, and print its login link."""
    token = secrets.token_urlsafe(32)
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as listener:
        listener.bind(("127.0.0.1", port))
        listener.listen(128)
        port = listener.getsockname()[1]
        print(f"Tap Explorer: http://127.0.0.1:{port}/login?t={token}", flush=True)
        config = uvicorn.Config(
            create_app(token, explorer), host="127.0.0.1", port=port, access_log=False
        )
        uvicorn.Server(config).run(sockets=[listener])


if __name__ == "__main__":
    main()
