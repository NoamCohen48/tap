"""What happened: the server's history, app deaths and the maps it draws."""

from typing import Annotated, Literal

from tap_e2e import LogPriority

from ..core import Agent
from ..maps import ACTIONS as MAP_ACTIONS
from ..targets import UsageError
from .common import Device
from .registry import READS, Arg, Misuse, command


def _priority(text: str) -> str:
    """The name of a priority, which logcat's users write as ``W`` or ``WARN`` too."""
    try:
        return LogPriority.of(text).name.lower()
    except ValueError as error:
        raise UsageError(str(error)) from None


@command("history", everyday=True, help="What happened: calls, crashes, ANRs and (with --logs) device logs, with this agent's steps; or mark/redact held devices, or keep a named range past retention",
         deaths=False)
def history(
    agent: Agent,
    action: Annotated[Literal["read", "mark", "redact", "keep"], Arg(mcp_choices=("read", "mark", "redact"))] = "read",
    value: Annotated[str | None, Arg("mark NAME or redact REGEX, on this session's held devices.", cli_help="mark NAME, redact REGEX, or keep start|stop|list|clean")] = None,
    name: Annotated[str | None, Arg("keep start/stop/clean: the kept range's name (or its id, as `history keep list -L` shows it).", only="cli")] = None, *,
    long: Annotated[bool, Arg("keep list: state, id, connection, times and disk use.", flags=("-L", "--long"), only="cli")] = False,
    devices: Annotated[list[str], Arg("Only these serials; for mark/redact, these held devices.", cli_help="Only these devices (repeatable); for mark/redact, these held devices",
                                      flags=("-d", "--device"), metavar="SERIAL")] = [],  # noqa: B006
    kept: Annotated[str | None, Arg("Only this kept range (name or id), also after its session ended.", metavar="NAME")] = None,
    start: Annotated[str | None, Arg("Start at this ISO time with a time zone, e.g. 2026-11-21T12:00:00Z.", flags=("--from",), metavar="TIME", one_of="start")] = None,
    last: Annotated[str | None, Arg("Everything in the last duration, e.g. 30s or 5m.", metavar="DURATION", one_of="start")] = None,
    since_marker: Annotated[str | None, Arg("Start at the newest marker with this name.", metavar="NAME", one_of="start")] = None,
    step: Annotated[str | None, Arg("One step, by the cursor or id history prints.", metavar="STEP", one_of="start")] = None,
    last_action: Annotated[bool, Arg("Start at the newest step.", one_of="start")] = False,
    after: Annotated[str | None, Arg("The next page: the position a previous history printed after next: or older:.", metavar="POSITION", one_of="start")] = None,
    until: Annotated[str | None, Arg("End before this ISO time.", metavar="TIME")] = None,
    until_marker: Annotated[str | None, Arg("End at the newest marker with this name, included.", metavar="NAME")] = None,
    logs: Annotated[bool, Arg("Add device logs; any log filter implies it.")] = False,
    packages: Annotated[list[str], Arg("Only these apps' log lines.", cli_help="Only this app's log lines (repeatable)", flags=("--package",), metavar="PACKAGE")] = [],  # noqa: B006
    priority: Annotated[Literal["verbose", "debug", "info", "warn", "error", "fatal"] | None, Arg("Only log lines at least this severe.", parse=_priority)] = None,
    tags: Annotated[list[str], Arg("Only log lines with these tags.", cli_help="Only log lines with this tag (repeatable)", flags=("--tag",), metavar="TAG")] = [],  # noqa: B006
    grep: Annotated[str | None, Arg("Only log lines whose message matches (Java regex).", metavar="REGEX")] = None,
    actions: Annotated[bool, Arg("Show Tap's own action entries in the logs.", cli_help="Leave Tap's own action entries out of the logs")] = True,
    driver_lines: Annotated[bool, Arg("Keep the Tap driver's own logcat lines.")] = False,
    details: Annotated[bool, Arg("Show crash and ANR stack traces.")] = False,
    save_screens: Annotated[str | None, Arg("Write the page's recorded screens (`record-screens`) to this directory, as JSON and JPEG.", metavar="DIR")] = None,
    limit: Annotated[int, Arg("At most this many server entries per page; a step's calls print as its one line.", metavar="N", ge=1, le=5000)] = 200,
    as_json: Annotated[bool, Arg("JSON (tap-history/2) instead of text.", flags=("--json",))] = False,
):
    """What happened: calls, crashes, ANRs and gaps (plus device logs with logs or a log
    filter), with this agent's steps, oldest first; the newest entries without a start.
    Missing evidence is shown as gaps and warnings. history_keep keeps a named range past the
    server's retention; read it here with kept="NAME"."""
    return agent.history(
        action, value, start=start, until=until, last=last, limit=limit, logs=logs, as_json=as_json, details=details, devices=devices,
        packages=packages, priority=priority, tags=tags, grep=grep, actions=actions, driver_lines=driver_lines, since_marker=since_marker,
        until_marker=until_marker, step=step, last_action=last_action, kept=kept, after=after, name=name, long=long, save_screens=save_screens)


@command("history-keep", under="history", deaths=False)
def history_keep(
    agent: Agent,
    action: Annotated[Literal["start", "stop", "list", "clean"], Arg("start or stop keeping a named range of this session's history, list the kept ranges, or clean a stopped one.")],
    name: Annotated[str | None, Arg("start/stop/clean: the kept range's name, or its id as list shows it; list takes none.")] = None, *,
    long: Annotated[bool, Arg("list: state, id, connection, times and disk use.")] = False,
    as_json: Annotated[bool, Arg("list: the kept ranges as JSON.")] = False,
):
    """Keep a named range of this session's history past the server's retention policy,
    devices attached later included (the CLI's `history keep`). Read it with history
    kept="NAME", also after the session ended. Not media-record, which records video."""
    return agent.history("keep", action, name=name, long=long, as_json=as_json)


@command("deaths", help="App crashes and ANRs since the device was attached (watched apps; --all for every app)", effect=READS, deaths=False)
def deaths(
    agent: Agent, device: Device, *,
    package: Annotated[str | None, Arg("Only this app's deaths.")] = None,
    all_apps: Annotated[bool, Arg("Also apps the session did not start or target.", flags=("--all",))] = False,
    trace: Annotated[int | None, Arg("Return this death's full stack trace instead.", metavar="SEQ", ge=1)] = None,
    as_json: Annotated[bool, Arg("Structured entries.", flags=("--json",))] = False,
    wait: Annotated[bool, Arg("Block until a watched app dies (exit 4), the session ends or --timeout (exit 0); "
                              "run it in the background to be told; keeps no idle session alive.", only="cli")] = False,
    timeout: Annotated[float | None, Arg("With {wait}: give up after this long (default: until the session ends).", unit="seconds", only="cli")] = None,
):
    """App crashes and ANRs since the device was attached, oldest first (#sequence, app,
    exception). Every step already reports new ones after its output; use this to look back,
    or with trace for one death's full stack trace."""
    if wait:
        if trace is not None or as_json:
            raise Misuse("{wait} does not take {trace} or {as_json}")
        return agent.wait_for_death(device, package=package, all_apps=all_apps, timeout=timeout)
    if timeout is not None:
        raise Misuse("{timeout} needs {wait}")
    return agent.deaths(device, package=package, all_apps=all_apps, trace=trace, as_json=as_json)


@command("map", everyday=True, help="Ask the app maps the server keeps: which screens an app has, how to come to one, where the device is, what a crawl left out; or save this session's recorded screens as a map",
         deaths=False)
def app_map(
    agent: Agent, device: Device,
    action: Annotated[Literal[MAP_ACTIONS], Arg(  # pyright: ignore[reportInvalidTypeForm]
        "list: the saved maps; show: a map's screens, or one of them with what it opens and the errors and changes it showed; path: how to come to a screen; "
        "where: the device's screen; blocked: what a crawl did not open and why; save: this session's screens (`record-screens`).")] = "list",
    value: Annotated[str | None, Arg("show/path/blocked: a screen, by its name or words that only it has; save: the map (a new name makes one).", metavar="NAME")] = None, *,
    map_name: Annotated[str | None, Arg("The saved map; needed only when there are several.", flags=("--map",), metavar="MAP")] = None,
    this_session: Annotated[bool, Arg("The screens this session recorded, saved or not.")] = False,
    from_screen: Annotated[str | None, Arg("path: from this screen instead of the launch.", flags=("--from",), metavar="SCREEN")] = None,
    here: Annotated[bool, Arg("path: from the screen the device shows.")] = False,
    package: Annotated[str | None, Arg("save, {this_session}: the app; default the one the session launched.", metavar="PKG")] = None,
):
    """What is known of an app's screens before you look for them: a map drawn from earlier
    tests, sessions and crawls. path tells the actions that led to a screen; do them yourself
    and look after each, since the app may have changed. Sends no input."""
    return agent.map(action, value, map_name=map_name, this_session=this_session, from_screen=from_screen, here=here, package=package, device=device)
