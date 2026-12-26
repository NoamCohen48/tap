"""Writes the tap-agent command reference from the CLI parser and the MCP server.

    python clients/agent/scripts/gen_reference.py docs/agent/commands.md

scripts/build-docs.sh runs it on every docs build, so the page never drifts from
`tap-agent --help`. The grouping and the group introductions are the only hand-written parts;
clients/agent/tests/test_reference.py fails when a verb or an MCP tool is missing from them.
"""

from __future__ import annotations

import argparse
import os
import sys
from pathlib import Path

# argparse wraps usage lines to the terminal width; pin it so the output is the same everywhere.
os.environ["COLUMNS"] = "96"

import anyio  # noqa: E402  # pyright: ignore[reportMissingImports]
from mcp_types import Tool  # noqa: E402  # pyright: ignore[reportMissingImports]

from tap_agent import cli  # noqa: E402
from tap_agent.mcp_server import create_server  # noqa: E402

# (title, introduction, verbs). Every CLI verb appears in exactly one group.
GROUPS: list[tuple[str, str, list[str]]] = [
    (
        "Sessions and devices",
        "A session is a held connection on the server: it outlives each CLI call, is shared by the "
        "CLI and the MCP server, and ends on `release` or after 15 idle minutes. `--session NAME` "
        "(or `TAP_AGENT_SESSION`) keeps several apart. A device is held by one session at a time, "
        "exactly as a test holds it.",
        ["devices", "attach", "sessions", "detach", "release", "server-info", "device-info", "capabilities", "run"],
    ),
    (
        "Android system",
        "Read typed system-server observations or control Android conditions on the attached device. "
        "The daemon journals Doze, standby buckets, and battery changes for detach and crash recovery.",
        ["activity-stack", "fragment-stack", "list-services", "list-jobs", "list-alarms", "list-exit-reasons", "list-wake-locks", "audio-usage", "list-location-requests", "list-sensor-listeners", "list-app-ops", "kill-background-app", "run-job", "set-doze", "set-standby-bucket", "unplug-battery", "set-battery-level", "send-trim-memory", "start-intent-activity", "send-broadcast", "start-intent-service", "stop-intent-service"],
    ),
    (
        "Reading the screen",
        "`snapshot` is the main way to see the screen: text, one node per line, grouped by window, "
        "each with a ref (`@e12`) to act on. A ref names a selector the server found to match "
        "exactly that node, and keeps naming it while it stays on screen. Prefer it to "
        "`screenshot`, which an agent has to look at. `elements` reads a collection, one line per "
        "match, in one bulk call, without a diagnostic snapshot; `--texts` projects raw text. "
        "Snapshots and settle append unread historical toasts; `toast` reads retained "
        "toasts without consuming them, and `toast --wait` waits for one. Gaps/resets are explicit; history is not current UI.",
        ["snapshot", "inspect", "exists", "count", "elements", "settle", "wait", "activity", "screenshot", "evidence", "record-screens", "capture", "deaths", "media-record", "perf", "trace", "profile", "heap", "analyze"],
    ),
    (
        "Acting on elements",
        "Every action takes a target and needs exactly one matching node: zero is `NOT_FOUND`, "
        "several is `AMBIGUOUS`, and both fail before anything touches the device. A tap whose "
        "point another window covers (a dialog, the shade) fails as `NOT_INTERACTABLE` / "
        "`OBSCURED`. An action prints what it changed on the screen, which is usually enough to pick "
        "the next step. `do` runs several steps in one call, `replay` runs saved ones again, and "
        "`goal` has a model choose them.",
        ["do", "replay", "goal", "tap", "fill", "type", "clear", "submit", "action", "progress", "keyboard"],
    ),
    (
        "Gestures",
        "Gestures run on one node, sized relative to it, never at screen coordinates.",
        ["scroll", "scroll-until", "swipe", "fling", "drag", "pinch"],
    ),
    (
        "Keys, system panels and the display",
        "Target the shade's and quick settings' nodes with `pkg=com.android.systemui`; `key back` "
        "closes them (twice from quick settings on newer Android). A rotation is kept until "
        "release, which restores the device's own setting.",
        ["key", "panel", "rotate", "screen"],
    ),
    (
        "Apps and permissions",
        "`app <action> <package> [argument]` covers the app lifecycle. `permission` handles the "
        "runtime-permission dialog an app shows, whatever app shows it.",
        ["app", "permission"],
    ),
    (
        "Debuggable app data",
        "`app-data <action> <package> [path] [local]` probes run-as, lists/reads/writes/deletes "
        "private files and exports/imports SQLite bundles (database plus WAL/journal, never SHM). "
        "Except the probe, stop the app explicitly first. No SQL, root, printed contents, implicit "
        "restart or restore on release. Read outputs are owner-only and new; database export needs "
        "a new directory. Use `--overwrite` explicitly for remote replacement. After interrupted "
        "import, repair/clear data before launch; do not retry blindly.",
        ["app-data"],
    ),
    (
        "Device conditions and location",
        "Everything changed here is restored on release: animations, dark mode, font scale, "
        "density, the network switches, the languages and the accessibility display settings, and "
        "the mocked location.",
        ["condition", "location"],
    ),
    (
        "Android Emulator",
        "List AVDs and launch, wait for, or stop a Tap-owned emulator independently of device attachment. "
        "Network, camera, and hardware controls use an existing attachment. "
        "See [Android Emulator](../guide/emulator.md) for configuration and limitations.",
        ["avds", "emulator-start", "emulator-wait", "emulator-stop", "emulator-network", "emulator-camera", "emulator-action"],
    ),
    (
        "Wi-Fi networks",
        "Experimental CLI command for attached Android 11+ devices. "
        "List Android's latest nearby scan results or saved networks with `--saved`. "
        "The `scan` action requests a fresh scan. Use `--wait` to print fresh results or time out. "
        "Switching supports USB ADB and local Android emulators. Release restores the Wi-Fi switch if Tap enabled it to connect.",
        ["wifi"],
    ),
    (
        "Notifications, toasts and the clipboard",
        "Notifications are read as data: the shade stays closed. Toasts are caught when shown in "
        "the last 3.5 s or while waiting.",
        ["notification", "toast", "clipboard"],
    ),
    (
        "Files, the gallery and audio",
        "The bytes stream through the server. What Tap created on the device is removed on "
        "release, and an existing file is never overwritten. `mic` plays audio to apps in place "
        "of the microphone while it runs (experimental, Android 13+, or 10+ with `adb root`); `listen` saves what the "
        "device plays, or its microphone, and says how loud it was. Both have `start` and `stop`, "
        "so other commands can run meanwhile.",
        ["push", "pull", "media", "mic", "listen"],
    ),
    (
        "Turning a session into a test",
        "The server keeps every call, crash, ANR and device-log line after release; `history` shows "
        "them with this agent's own steps, page by page, as text or JSON on stdout. `history keep start` / "
        "`history keep stop` keep a named range past the server's retention; read it with "
        "`history --kept NAME`. See [History and kept ranges](export.md).",
        ["history"],
    ),
    (
        "What is known of the app",
        "The server draws an app's screens, and the actions that led from one to the next, as a map: "
        "from this session, from tests, or from a crawl. `map path SCREEN` says how somebody came to a "
        "screen, so you need not look for the way again. Every answer starts with how old the map is "
        "and with the app's version: the app may have changed since. The verb sends no input. See "
        "[Tap explorer](../explorer/index.md) for how maps are made and corrected.",
        ["map"],
    ),
    (
        "Device events",
        "Android reports toasts, window changes, clicks, scrolls, text edits and content changes as "
        "they happen. Supported verbs take `--events KINDS` to print events observed during the "
        "step and `--expect KIND[:TEXT]` to require one (see each verb's options; not "
        "`scroll-until`). Capture is finite and observations do not prove causality. "
        "`watch KIND --until-first` waits for the next one, and `watch` "
        "streams them (run it in the background to be told when something happens). Events are "
        "hints: read the screen again before acting on one.",
        ["watch"],
    ),
    (
        "Agent setup",
        "Register the MCP server with your agent, or give it the CLI with the skill text.",
        ["mcp", "skill"],
    ),
]

# CLI verb -> MCP tool, where the names differ. None: the verb has no MCP tool.
MCP_NAMES: dict[str, str | None] = {
    "activity-stack": "activity_stack",
    "fragment-stack": "fragment_stack",
    "list-services": "list_services",
    "list-jobs": "list_jobs",
    "list-alarms": "list_alarms",
    "list-exit-reasons": "list_exit_reasons",
    "list-wake-locks": "list_wake_locks",
    "audio-usage": "audio_usage",
    "list-location-requests": "list_location_requests",
    "list-sensor-listeners": "list_sensor_listeners",
    "list-app-ops": "list_app_ops",
    "kill-background-app": "kill_background_app",
    "run-job": "run_job",
    "set-doze": "set_doze",
    "set-standby-bucket": "set_standby_bucket",
    "unplug-battery": "unplug_battery",
    "set-battery-level": "set_battery_level",
    "send-trim-memory": "send_trim_memory",
    "start-intent-activity": "start_intent_activity",
    "send-broadcast": "send_broadcast",
    "start-intent-service": "start_intent_service",
    "stop-intent-service": "stop_intent_service",

    "server-info": "server_info",
    "device-info": "device_info",
    "record-screens": "record_screens",
    "map": "app_map",
    "scroll-until": "scroll_until",
    "media-record": "media_record",
    "app-data": "app_data",
    "type": "type_text",
    "action": "accessibility_action",
    "progress": "set_progress",
    "location": "set_location",
    "activity": "foreground_activity",
    "push": "push_file",
    "pull": "pull_file",
    "media": "add_media",
    "mic": "inject_microphone",
    "listen": "listen_audio",
    "key": "press_key",
    "panel": "open_panel",
    "wait": "wait_for",
    "emulator-start": "emulator_start",
    "emulator-wait": "emulator_wait",
    "emulator-stop": "emulator_stop",
    "emulator-network": "emulator_network",
    "emulator-camera": "emulator_camera",
    "emulator-action": "emulator_action",
    "wifi": None,
    "goal": None,
    "mcp": None,
    "run": "run_python",
    "skill": None,
}

# Options every on-device verb takes; documented once at the top instead of in every table.
COMMON_DESTS = {"help", "session", "device"}


def subparsers(root: argparse.ArgumentParser) -> dict[str, argparse.ArgumentParser]:
    for action in root._actions:
        if isinstance(action, argparse._SubParsersAction):
            return dict(action.choices)
    raise AssertionError("tap-agent has no verbs")


def mcp_tools() -> dict[str, Tool]:
    server = create_server(default_session="agent", allow_run=True)
    return {tool.name: tool for tool in anyio.run(server.list_tools)}


# MCP tools documented under a verb whose CLI form they cover: `devices unquarantine SERIAL` is
# the MCP `unquarantine` tool, so MCP `devices` stays a read-only tool; `history keep` is the
# MCP `history_keep` tool, so MCP `history`'s value means one thing.
ALSO: dict[str, str] = {"unquarantine": "devices", "history_keep": "history"}


def mcp_name(verb: str) -> str | None:
    return MCP_NAMES.get(verb, verb)


def check(verbs: dict[str, argparse.ArgumentParser], tools: dict[str, Tool]) -> list[str]:
    """Problems that would make the page incomplete; empty when it covers everything."""
    problems = []
    grouped = [verb for _, _, names in GROUPS for verb in names]
    for verb in verbs:
        if grouped.count(verb) != 1:
            problems.append(f"verb {verb!r} is in {grouped.count(verb)} groups (want 1)")
    for verb in grouped:
        if verb not in verbs:
            problems.append(f"group lists {verb!r}, which is not a tap-agent verb")
    mapped = ({mcp_name(verb) for verb in verbs} | set(ALSO)) - {None}
    for name in tools:
        if name not in mapped:
            problems.append(f"MCP tool {name!r} has no CLI verb in MCP_NAMES")
    for name in mapped:
        if name not in tools:
            problems.append(f"MCP_NAMES maps a verb to {name!r}, which is not an MCP tool")
    return problems


def cell(text: str) -> str:
    return " ".join(text.replace("|", "\\|").split())


def sentence(text: str | None) -> str:
    """A parser description, capitalised and without its trailing period."""
    text = (text or "").strip().rstrip(".")
    return text[:1].upper() + text[1:]


def argument_name(action: argparse.Action) -> str:
    if not action.option_strings:
        return f"`{action.metavar or action.dest}`"
    names = ", ".join(action.option_strings)
    if action.nargs == 0:
        return f"`{names}`"
    metavar = action.metavar or action.dest.upper()
    return f"`{names} {metavar}`"


def argument_help(action: argparse.Action) -> str:
    parts = []
    if action.help and action.help != argparse.SUPPRESS:
        parts.append(action.help)
    if action.choices and not isinstance(action, argparse._SubParsersAction):
        parts.append("one of " + ", ".join(f"`{c}`" for c in action.choices))
    optional_positional = not action.option_strings and action.nargs == "?"
    if optional_positional:
        parts.append("optional")
    default = action.default
    if (
        default not in (None, False, [], argparse.SUPPRESS)
        and action.nargs != 0
        and "default" not in (action.help or "")
    ):
        parts.append(f"default `{default}`")
    if isinstance(action, argparse._AppendAction) and "repeat" not in (action.help or ""):
        parts.append("repeatable")
    return cell("; ".join(parts)) or "—"


def usage(parser: argparse.ArgumentParser) -> str:
    text = parser.format_usage().removeprefix("usage: ").strip()
    return text.replace(" [-h]", "")


def verb_section(verb: str, parser: argparse.ArgumentParser, tools: dict[str, Tool]) -> list[str]:
    lines = [f"### `{verb}`", "", sentence(parser.description) + ".", "", "```text", usage(parser), "```", ""]
    arguments = [a for a in parser._actions if a.dest not in COMMON_DESTS]
    arguments.sort(key=lambda a: bool(a.option_strings))  # positionals first, in their order
    if arguments:
        lines += ["| Argument | Meaning |", "|---|---|"]
        lines += [f"| {argument_name(a)} | {argument_help(a)} |" for a in arguments]
        lines.append("")
    name = mcp_name(verb)
    if name is None:
        lines += ["MCP: none (CLI only).", ""]
    else:
        tool = tools[name]
        params = [p for p in (tool.input_schema or {}).get("properties", {}) if p not in ("session",)]
        signature = f"`{name}({', '.join(params)})`"
        summary = cell((tool.description or "").strip().split("\n\n")[0])
        lines += [f"MCP: {signature}: {summary}", ""]
        for extra in (t for t, under in ALSO.items() if under == verb):
            params = [p for p in (tools[extra].input_schema or {}).get("properties", {}) if p not in ("session",)]
            lines += [f"MCP: `{extra}({', '.join(params)})`: {cell((tools[extra].description or '').strip().split(chr(10) * 2)[0])}", ""]
    return lines


def render(verbs: dict[str, argparse.ArgumentParser], tools: dict[str, Tool]) -> str:
    from tap_agent.targets import SELECTOR_KEYS

    out = [
        "# Tap agent command reference",
        "",
        '!!! warning "Experimental"',
        "    `tap-agent` and its export format may change in any release until this notice goes away.",
        "",
        "Every `tap-agent` verb, its arguments and the MCP tool that does the same. The page is",
        "generated from the CLI parser and the MCP server, so it matches `tap-agent <verb> --help`.",
        "The [Tap agent](index.md) pages explain the flow; this page is for looking",
        "things up. [Commands on one page](command-reference.html) is the same reference with",
        "an example of each command's output and a filter.",
        "",
        "## Conventions",
        "",
        "| Term | Meaning |",
        "|---|---|",
        "| Target | A ref from `snapshot` (`@e12`), or `key=value` terms joined by commas, all of which "
        f"must match. Keys: {cell(SELECTOR_KEYS)}. `~=` means contains. A target matches anywhere on the "
        "screen; `pkg=` keeps it to one app's nodes. |",
        "| `-s`, `--session NAME` | The session to use (default `$TAP_AGENT_SESSION`, else `agent`). Every verb but `mcp` and `skill` takes it. |",
        "| `-d`, `--device SERIAL` | Needed only when the session holds several devices. Every verb that runs on a device takes it. |",
        "| `--no-settle` | Return at once, without printing what changed on the screen (the default of an input, `wait` and `scroll-until`). |",
        "| Durations | `--timeout`, `--idle`, `--wait-for-device`: `500ms`, `10s`, `2m`, or a number of seconds. |",
        "| Files | `screenshot`, `capture` and `pull` write under `.tap/agent/` unless `-o` says otherwise, and print the path. |",
        "| Exit codes | `0` ok, `1` the step failed (the reason is on stderr), `2` usage, `3` no server running (`tap start`), `4` a watched app crashed or stopped responding during the step. |",
        "| MCP | Every tool also takes `session`; tools that run on a device take `device`. Actions, `wait_for` and `scroll_until` take `settle`. |",
        "",
        "## At a glance",
        "",
        "| Command | What it does | MCP tool |",
        "|---|---|---|",
    ]
    for _title, _, names in GROUPS:
        for verb in names:
            description = sentence(verbs[verb].description)
            tool = mcp_name(verb)
            out.append(f"| [`{verb}`](#{verb}) | {cell(description)} | {f'`{tool}`' if tool else '—'} |")
    out.append("")
    for title, intro, names in GROUPS:
        out += [f"## {title}", "", intro, ""]
        for verb in names:
            out += verb_section(verb, verbs[verb], tools)
    return "\n".join(out).rstrip() + "\n"


def main(argv: list[str]) -> int:
    if len(argv) != 2:
        print(__doc__, file=sys.stderr)
        return 2
    verbs = subparsers(cli.parser())
    tools = mcp_tools()
    problems = check(verbs, tools)
    if problems:
        print("\n".join(problems), file=sys.stderr)
        return 1
    Path(argv[1]).write_text(render(verbs, tools), encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
