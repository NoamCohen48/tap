"""``tap-studio``: serve the studio on a loopback port and open it in the browser."""

from __future__ import annotations

import argparse
import asyncio
import pathlib
import secrets
import socket
import sys
import webbrowser

import uvicorn

from . import __version__, export, headless
from ._gen import studio_pb2 as studio
from .recording import RecordingError, load
from .server import create_app
from .service import Studio


def _parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="tap-studio",
        description="Inspect an Android app's screen in the browser and record what you do as tap-recording/2 JSON (opens legacy /1).",
    )
    parser.add_argument("--port", type=int, default=0, help="loopback port to serve on (default: a free one)")
    parser.add_argument("--no-open", action="store_true", help="print the link but do not open a browser")
    parser.add_argument(
        "--page-origin",
        metavar="URL",
        help="print the link on this origin instead (page development: the Vite dev server, e.g. http://127.0.0.1:5173)",
    )
    parser.add_argument("--serial", help="attach this device at start")
    parser.add_argument("--version", action="version", version=f"tap-studio {__version__}")
    commands = parser.add_subparsers(dest="command", metavar="COMMAND", title="without a browser")
    replay = commands.add_parser(
        "replay",
        help="run a recording on a device",
        description="Run a recording on a device, with no browser. Needs a running Tap server (`tap start`). Nothing is retried.",
    )
    replay.add_argument("recording", help="a tap-recording file")
    replay.add_argument("--serial", required=True, help="the device to run it on")
    replay.add_argument("--param", action="append", default=[], metavar="NAME=VALUE", help="a parameter's value for this run")
    replay.add_argument(
        "--secret", action="append", default=[], metavar="NAME=ENV_VAR", help="the environment variable holding a secret's value (never the value itself)"
    )
    replay.add_argument("--from-step", metavar="ID", help="start at this step")
    replay.add_argument("--results", metavar="FILE", help="write the run's results (tap-studio-run/1) to this new file")
    replay.add_argument("--evidence-dir", metavar="DIR", help="after a failure, save a screenshot, hierarchy and device logs here; they can show private data")
    replay.add_argument("--measure", metavar="PACKAGE", help="measure how this app performs in each step (frames, CPU, memory); adds it to the results")
    exported = commands.add_parser("export", help="write a recording as a pytest file", description="Write a recording as a pytest file on tap-e2e's public API.")
    exported.add_argument("recording", help="a tap-recording file")
    exported.add_argument("-o", "--output", metavar="FILE", help="write to this new file (default: standard output)")
    exported.add_argument("--name", help="the test's name (default: the file's)")
    return parser


def _pairs(values: list[str], flag: str) -> dict[str, str] | None:
    pairs: dict[str, str] = {}
    for value in values:
        name, separator, rest = value.partition("=")
        if not separator or not name:
            print(f"tap-studio: {flag} takes NAME=VALUE, not {value.split('=')[0]!r}", file=sys.stderr)
            return None
        if name in pairs:
            print(f"tap-studio: {flag} {name} is given twice", file=sys.stderr)
            return None
        pairs[name] = rest
    return pairs


def _replay(args: argparse.Namespace) -> int:
    parameters, secrets = _pairs(args.param, "--param"), _pairs(args.secret, "--secret")
    if parameters is None or secrets is None:
        return headless.INVALID
    return headless.replay(
        args.recording,
        args.serial,
        parameters=parameters,
        secret_env=secrets,
        from_step=args.from_step,
        results=args.results,
        evidence_dir=args.evidence_dir,
        measure=args.measure,
    )


def _export(args: argparse.Namespace) -> int:
    try:
        source = export.to_pytest(load(args.recording), args.name or pathlib.Path(args.recording).name.split(".")[0])
    except (export.ExportError, RecordingError) as error:
        print(f"tap-studio: cannot export {args.recording}: {error}", file=sys.stderr)
        return headless.INVALID
    except OSError as error:
        print(f"tap-studio: cannot read {args.recording}: {error.strerror}", file=sys.stderr)
        return headless.INVALID
    if not args.output:
        sys.stdout.write(source)
        return 0
    try:
        with open(args.output, "x", encoding="utf-8") as file:
            file.write(source)
    except OSError as error:
        print(f"tap-studio: cannot write {args.output}: {error.strerror}", file=sys.stderr)
        return headless.INVALID
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = _parser()
    args = parser.parse_args(argv)
    if args.command == "replay":
        return _replay(args)
    if args.command == "export":
        return _export(args)
    token = secrets.token_urlsafe(32)
    sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    try:
        sock.bind(("127.0.0.1", args.port))
    except OSError as error:
        print(f"tap-studio: cannot listen on 127.0.0.1:{args.port}: {error.strerror}", file=sys.stderr)
        return 1
    port = sock.getsockname()[1]
    origin = (args.page_origin or f"http://127.0.0.1:{port}").rstrip("/")
    link = f"{origin}/login?t={token}"
    print(f"Tap Studio {__version__} on http://127.0.0.1:{port}", flush=True)
    print(f"Open {link}", flush=True)
    if not args.no_open:
        webbrowser.open(link)
    attach = studio.AttachRequest(serial=args.serial) if args.serial else None
    service = Studio()
    app = create_app(token, service=service, attach=attach)
    server = _Server(service, uvicorn.Config(app, log_level="warning", lifespan="on", timeout_graceful_shutdown=5))
    try:
        server.run(sockets=[sock])
    except KeyboardInterrupt:
        pass
    return 0


class _Server(uvicorn.Server):
    """Releases the device as soon as an exit is asked for. uvicorn waits for open responses
    before it shuts the app down, and a page's ``Frames`` stream only ends when the device is
    released: without this, Ctrl-C or SIGTERM would wait on the stream (then, after the graceful
    timeout, cut it) while the device stays attached."""

    def __init__(self, service: Studio, config: uvicorn.Config) -> None:
        super().__init__(config)
        self._service = service
        self._releasing: asyncio.Task[None] | None = None

    def handle_exit(self, sig, frame) -> None:  # noqa: ANN001 - uvicorn's signal handler signature
        if self._releasing is None:
            try:
                loop = asyncio.get_running_loop()
            except RuntimeError:
                loop = None
            if loop is not None:
                self._releasing = loop.create_task(self._service.close())
        super().handle_exit(sig, frame)
