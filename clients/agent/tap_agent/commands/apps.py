"""Apps: their lifecycle, permission dialogs and private data."""

from dataclasses import replace
from typing import Annotated, Literal

from ..core import ACCURACIES, APP_ACTIONS, APP_DATA_ACTIONS, APP_SETTLES, DEFAULT_WAIT, PERMISSION_CHOICES, Agent
from .common import SETTLE, Budget, Device, Package, Settle, acts, budget
from .input import ReadJson
from .registry import Arg, command


@command("app", everyday=True, help="App lifecycle: " + ", ".join(APP_ACTIONS) + " (foreground brings a running app back, background sends it away, visible waits until it owns the focused window)")
def app(
    agent: Agent, device: Device, action: Literal[APP_ACTIONS], package: Package,  # pyright: ignore[reportInvalidTypeForm]
    argument: Annotated[str | None, Arg("launch/cold-launch: activity (optional); open-link: URI; install: APK path; grant/revoke/granted: permission; "
                                        "locale: comma-separated BCP-47 tags, or system (omit to read).")] = None, *,
    any_app: Annotated[bool, Arg("open-link: let any app handle the link, not only this one.")] = False,
    timeout: Budget = None,
    as_json: Annotated[bool, Arg("Reads (granted, running, locale, installed, process, launch-times): the value as JSON.", flags=("--json",))] = False,
    extras: Annotated[list[str], Arg("launch/cold-launch: intent extras as KEY=VALUE (a string) or KEY:TYPE=VALUE, TYPE one of string, int, long, float, bool (e.g. item:long=42).",
                                     cli_help="launch/cold-launch: an intent extra; TYPE is string (default), int, long, float or bool; repeat for more",
                                     flags=("--extra",), metavar="KEY[:TYPE]=VALUE")] = [],  # noqa: B006
    settle: Annotated[bool | None, replace(SETTLE, help=f"{', '.join(APP_SETTLES)}: wait for the screen to settle, then return what changed.")] = None,
):
    """App lifecycle: launch, cold-launch (force-stop first), foreground (as the launcher
    would: back where it was), background (home key), open-link (a deep link, restricted to
    the app unless any_app), stop, clear data, install, uninstall, grant or revoke a runtime
    permission (revoking stops the app's process), ask whether a permission is granted,
    whether the app is running, or read or set the app's own languages (locale, API 33+,
    restored on release); visible waits until the app owns the focused window."""
    return agent.app(action, package, argument, device, any_app=any_app, extras=extras, timeout=timeout, as_json=as_json,
                     settle=acts(settle, action in APP_SETTLES))


@command("permission", everyday=True, help="List the permission dialog's buttons, or press one")
def permission(
    agent: Agent, device: Device,
    choice: Annotated[Literal[PERMISSION_CHOICES] | None, Arg("The button to press; omit to list them.")] = None, *,  # pyright: ignore[reportInvalidTypeForm]
    timeout: Annotated[float, budget("How long to wait for the dialog, and to act on it.")] = DEFAULT_WAIT,
    accuracy: Annotated[Literal[ACCURACIES] | None,  # pyright: ignore[reportInvalidTypeForm]
                        Arg("With a choice: pick Precise or Approximate first (location dialog, Android 12+).")] = None,
    as_json: ReadJson = False, settle: Settle = None,
):
    """Android's runtime-permission dialog: without a choice, wait for it and list the buttons
    (and location accuracies) it offers; with one, press that button."""
    return agent.permission(choice, device, timeout, settle=acts(settle, choice is not None), accuracy=accuracy, as_json=as_json)


@command("app-data", help="Debuggable-app private files and SQLite bundles; stop the app explicitly first")
def app_data(
    agent: Agent, device: Device, action: Literal[APP_DATA_ACTIONS],  # pyright: ignore[reportInvalidTypeForm]
    package: Annotated[str, Arg("Debuggable app package; no root fallback.")],
    path: Annotated[str, Arg("Normalized relative private path or database basename; list defaults to root.")] = "",
    local: Annotated[str | None, Arg("read/write: local file; export-db/import-db: bundle directory (database plus WAL/journal).", mcp_name="local_path")] = None, *,
    overwrite: Annotated[bool, Arg("Explicitly replace existing remote data for write/import-db only.")] = False,
):
    """Private files/SQLite bundles, never SQL or printed contents. Except capabilities,
    requires a stopped app: use app stop/relaunch explicitly. Downloads create owner-only
    files; export needs a new directory. No restore on release. Keep WAL/journal with base
    database, not SHM. After interrupted import, repair/clear before launch; never retry blindly."""
    return agent.app_data(action, package, path, local, device, overwrite=overwrite)
