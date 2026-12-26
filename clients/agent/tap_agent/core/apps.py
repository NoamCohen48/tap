"""Apps: their lifecycle, the activity on top, and a debuggable app's private data."""

from __future__ import annotations

import json
import math
import os
import pathlib
from collections.abc import Sequence

from tap_e2e import App, DatabaseBundle, LaunchReportKind, LaunchTiming, Long  # pyright: ignore[reportMissingImports]

from ..output import json_text
from ..step_capture import sending
from .common import EXIT_USAGE, AgentError, command_timeout
from .screen import Screen

APP_SETTLES = ("launch", "cold-launch", "foreground", "open-link")
"""The `app` actions that bring a screen up, so take `--settle` (MCP: by default)."""
EXTRA_TYPES = ("string", "int", "long", "float", "bool")


def launch_note(timing: LaunchTiming | None) -> str:
    """Android's own launch numbers as a suffix: `` (COLD, first frame 812 ms)``; empty when it printed none."""
    if timing is None:
        return ""
    parts = [timing.launch_state] if timing.launch_state else []
    if timing.total_time_ms is not None:
        parts.append(f"first frame {timing.total_time_ms} ms")
    return f" ({', '.join(parts)})" if parts else ""


def parse_extras(items: Sequence[str]) -> dict[str, str | bool | int | float | Long]:
    """Launch extras from ``KEY=VALUE`` (a string) or ``KEY:TYPE=VALUE`` with TYPE one of
    string, int (32-bit), long, float or bool, as ``am start --es/--ei/--el/--ef/--ez`` put them."""
    extras: dict[str, str | bool | int | float | Long] = {}
    for item in items:
        name, eq, value = item.partition("=")
        key, colon, kind = name.partition(":")
        kind = kind.strip().lower() if colon else "string"
        key = key.strip()
        if not eq or not key or kind not in EXTRA_TYPES:
            raise AgentError(f"an extra is KEY=VALUE or KEY:TYPE=VALUE (TYPE: {', '.join(EXTRA_TYPES)}), not {item!r}", EXIT_USAGE)
        if key in extras:
            raise AgentError(f"extra {key!r} is given twice", EXIT_USAGE)
        try:
            if kind == "string":
                extras[key] = value
            elif kind == "bool":
                if value.strip().lower() not in ("true", "false"):
                    raise ValueError
                extras[key] = value.strip().lower() == "true"
            elif kind == "float":
                number = float(value)
                if not math.isfinite(number):
                    raise ValueError
                extras[key] = number
            else:
                whole = int(value.strip())
                if kind == "int" and not -(2**31) <= whole < 2**31:
                    raise ValueError
                extras[key] = Long(whole) if kind == "long" else whole
        except ValueError:
            raise AgentError(f"extra {key!r}: {value!r} is not a {kind}", EXIT_USAGE) from None
    return extras


APP_DATA_ACTIONS = ("capabilities", "list", "read", "write", "delete", "export-db", "import-db")
APP_READS = ("granted", "running", "locale", "installed", "process", "launch-times")
APP_ACTIONS = (
    "launch", "cold-launch", "foreground", "background", "open-link",
    "stop", "clear", "install", "uninstall", "grant", "revoke", "granted", "running", "locale", "installed", "process", "visible",
    "launch-times",
)


class Apps(Screen):
    def app(
        self,
        action: str,
        package: str,
        argument: str | None = None,
        device: str | None = None,
        any_app: bool = False,
        extras: Sequence[str] = (),
        *, timeout: float | None = None, as_json: bool = False, settle: bool = False,
    ) -> str:
        """App lifecycle for ``package``: launch [activity], cold-launch
        [activity] (both with ``extras`` on the intent, ``KEY[:TYPE]=VALUE``), foreground, background, open-link URI (``any_app``: any app may handle it),
        stop, clear, install APK, uninstall, grant PERMISSION, revoke PERMISSION, granted PERMISSION, running,
        locale [TAGS] (prints the app's languages; comma-separated BCP-47 tags set them, ``system``
        makes the app follow the system again; API 33+, restored on release), installed, process,
        launch-times (Android's logged Displayed / Fully drawn times; ``timeout`` waits that long
        for a Fully drawn line). The reads print a sentence; ``as_json`` prints the value instead. ``settle`` (launch,
        cold-launch, foreground, open-link) then waits for the screen and prints what changed."""
        if action not in APP_ACTIONS:
            raise AgentError(f"unknown app action {action!r} (known: {', '.join(APP_ACTIONS)})", EXIT_USAGE)
        if settle and action not in APP_SETTLES:
            raise AgentError(f"--settle goes with app {', '.join(APP_SETTLES)}, not {action}", EXIT_USAGE)
        needs = {"install": "APK path", "grant": "permission", "revoke": "permission", "granted": "permission", "open-link": "URI"}
        if action in needs and not argument:
            raise AgentError(f"app {action} needs an argument ({needs[action]})", EXIT_USAGE)
        if extras and action not in ("launch", "cold-launch"):
            raise AgentError(f"extras go with launch and cold-launch, not {action}", EXIT_USAGE)
        timeout = command_timeout(timeout)
        timed = {"launch", "cold-launch", "foreground", "open-link", "stop", "clear", "install", "process", "visible", "launch-times"}
        if timeout is not None and action not in timed:
            raise AgentError(f"app {action} uses the SDK's fixed/default budget, not --timeout", EXIT_USAGE)
        if any_app and action != "open-link":
            raise AgentError("--any-app is only for open-link", EXIT_USAGE)
        if as_json and action not in APP_READS:
            raise AgentError(f"--json goes with the reads ({', '.join(APP_READS)}), not {action}", EXIT_USAGE)
        if action in ("installed", "process", "visible", "launch-times") and argument is not None:
            raise AgentError(f"app {action} takes no argument", EXIT_USAGE)
        intent = parse_extras(extras)

        def step() -> str:
            d = self._device(device)
            done = lifecycle(d.app(package))
            return f"{done}\n{self._settled_after_input(d)}" if settle else done

        def lifecycle(app: App) -> str:
            name = app.package_name
            if action == "installed":
                installed = app.is_installed()
                return json_text(installed) if as_json else f"{name} is {'installed' if installed else 'not installed'}"
            if action == "process":
                process = app.process(timeout)
                return json_text(process) if as_json else f"{name} pid {process.pid} (start {process.start_token})"
            if action == "visible":
                app.await_visible(timeout)
                return f"{name} is visible"
            if action == "launch-times":
                reports = app.launch_reports(await_fully_drawn=timeout or 0)
                if as_json:
                    return json_text(reports)
                if not reports:
                    return f"Android logged no launch times for {name} (logcat may have rotated them out)"
                lines = [
                    f"{'Fully drawn' if r.kind is LaunchReportKind.FULLY_DRAWN else 'Displayed'} {r.activity} +{r.duration_ms} ms"
                    for r in reports
                ]
                return "\n".join([f"{name} launch times (oldest first):", *lines])
            if action == "launch":
                with sending():
                    timing = app.launch(argument, timeout, extras=intent)
                return f"launched {name}{launch_note(timing)}"
            if action == "cold-launch":
                with sending():
                    process = app.cold_launch(argument, timeout, extras=intent)
                return f"cold-launched {name} (pid {process.pid}){launch_note(process.launch_timing)}"
            if action == "foreground":
                with sending():
                    timing = app.foreground(timeout)
                return f"brought {name} to the foreground{launch_note(timing)}"
            if action == "background":
                with sending():
                    app.background()
                return f"sent {name} to the background (pressed home)"
            if action == "open-link":
                assert argument is not None  # Validated before admitting the step.
                with sending():
                    activity = app.open_link(argument, any_app=any_app, timeout=timeout)
                return f"opened {argument}" + (f" in {activity}" if activity else "")
            if action == "stop":
                with sending():
                    app.force_stop(timeout)
                return f"stopped {name}"
            if action == "clear":
                with sending():
                    app.clear_data(timeout)
                return f"cleared data of {name}"
            if action == "install":
                assert argument is not None
                with sending():
                    app.install(argument, timeout)
                return f"installed {argument}"
            if action == "uninstall":
                with sending():
                    app.uninstall()
                return f"uninstalled {name}"
            if action == "grant":
                assert argument is not None
                with sending():
                    app.grant_permission(argument)
                return f"granted {argument} to {name}"
            if action == "revoke":
                assert argument is not None
                with sending():
                    app.revoke_permission(argument)
                return f"revoked {argument} from {name} (Android stops its process)"
            if action == "granted":
                assert argument is not None
                granted = app.is_permission_granted(argument)
                if as_json:
                    return json_text(granted)
                return f"{argument} is {'granted' if granted else 'not granted'} to {name}"
            if action == "locale":
                if argument is not None:
                    tags = [] if argument.strip().lower() == "system" else [t.strip() for t in argument.split(",") if t.strip()]
                    with sending():
                        app.set_locales(tags)
                locales = app.locales()
                if as_json:
                    return json_text(list(locales))
                return f"{name} languages: {', '.join(locales)}" if locales else f"{name} follows the system language"
            running = app.is_running()
            return json_text(running) if as_json else f"{name} is {'running' if running else 'not running'}"

        return self._run(step)

    def activity(self, device: str | None = None, *, as_json: bool = False) -> str:
        """The activity on top of the screen (package/class), or that none is resumed (the
        keyguard is showing, or one is starting). Changes nothing. ``as_json``: ``package_name``
        and ``class_name``, or null when none is resumed."""

        def step() -> str:
            top = self._device(device).foreground_activity()
            if as_json:
                return json_text(top)
            return "no activity is resumed" if top is None else f"{top.package_name}/{top.class_name}"

        return self._run(step)

    def app_data(
        self, action: str, package: str, path: str = "", local: str | None = None,
        device: str | None = None, *, overwrite: bool = False,
    ) -> str:
        """Debuggable-app private data: capabilities, list [PATH], read PATH LOCAL,
        write PATH LOCAL, delete PATH, export-db NAME DIRECTORY, import-db NAME DIRECTORY.
        Paths are relative private paths; database names are basenames. Except capabilities,
        requires a stopped app: stop/relaunch explicitly. Never prints contents. Downloads
        create owner-only files and refuse existing outputs; exports require a new directory.
        Overwrite is explicit for remote write/import only. Bundles keep WAL/journal, not SHM.
        After interrupted import, repair/clear data before launch; never retry blindly."""
        if action not in APP_DATA_ACTIONS:
            raise AgentError("unknown app-data action", EXIT_USAGE)
        transfers = ("read", "write", "export-db", "import-db")
        if action != "capabilities" and action != "list" and not path:
            raise AgentError(f"app-data {action} needs a private path or database name", EXIT_USAGE)
        if (action in transfers) != (local is not None):
            raise AgentError(f"app-data {action}: local path {'required' if action in transfers else 'not accepted'}", EXIT_USAGE)
        if action == "capabilities" and path:
            raise AgentError("app-data capabilities takes no path", EXIT_USAGE)
        if overwrite and action not in ("write", "import-db"):
            raise AgentError("--overwrite is only for remote write/import-db", EXIT_USAGE)
        if action in ("export-db", "import-db") and (
            pathlib.PurePosixPath(path).name != path or path in (".", "..") or "\\" in path
            or path.endswith(("-wal", "-journal", "-shm"))
        ):
            raise AgentError("database name must be a basename, not a path or sidecar", EXIT_USAGE)

        def load(source: pathlib.Path, limit: int = 64 * 1024 * 1024) -> bytes:
            with source.open("rb") as stream:
                data = stream.read(limit + 1)
            if len(data) > limit:
                raise AgentError("private-data transfer exceeds 64 MiB", EXIT_USAGE)
            return data

        def save(destination: pathlib.Path, data: bytes) -> None:
            destination.parent.mkdir(parents=True, exist_ok=True)
            fd = os.open(destination, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            with os.fdopen(fd, "wb") as stream:
                stream.write(data)

        def step() -> str:
            data = self._device(device).app(package).data
            if action == "capabilities":
                access = data.capabilities()
                return "private data available (run-as)" if access.available else f"private data unavailable: {access.reason}"
            if action == "list":
                return "\n".join(f"{'link' if e.is_symlink else 'dir' if e.is_directory else 'file'} {e.size_bytes} {json.dumps(e.name, ensure_ascii=False)}" for e in data.list(path)) or "(empty)"
            if action == "delete":
                with sending():
                    data.delete(path)
                return "deleted private file"
            target = pathlib.Path(local or "")
            if action == "read":
                if target.exists():
                    raise AgentError("local output already exists; choose a new path", EXIT_USAGE)
                save(target, data.read(path))
                return f"saved private file to {target}"
            if action == "write":
                payload = load(target)
                with sending():
                    data.write(path, payload, overwrite=overwrite)
                return "wrote private file"
            if action == "export-db":
                if target.exists():
                    raise AgentError("database export needs a new local directory", EXIT_USAGE)
                bundle = data.export_database(path)
                target.mkdir(mode=0o700, parents=True)
                for suffix, contents in (("", bundle.database), ("-wal", bundle.wal), ("-journal", bundle.journal)):
                    if contents is not None:
                        save(target / (path + suffix), contents)
                return f"saved database bundle to {target} (keep database and sidecars together)"
            base = load(target / path)
            remaining = 64 * 1024 * 1024 - len(base)
            sidecars: list[bytes | None] = []
            for suffix in ("-wal", "-journal"):
                source = target / (path + suffix)
                contents = load(source, remaining) if source.exists() else None
                if contents is not None:
                    remaining -= len(contents)
                sidecars.append(contents)
            with sending():
                data.import_database(DatabaseBundle(path, base, *sidecars), overwrite=overwrite)
            return "imported database bundle; app remains stopped"

        return self._run(step)
