"""Reading the screen, waiting for it, and pictures of it."""

from typing import Annotated, Literal

from ..after_input import paced
from ..core import DEFAULT_WAIT, WAIT_STATES, Agent
from ..output import json_text
from ..render import WINDOW_VIEWS
from .common import AsJson, Budget, Changes, Device, FastRead, FastWait, ReadBudget, Target, View, acts, budget, view
from .registry import DESTROYS, READS, WRITES_FILES, Arg, Image, Misuse, Result, Shortcut, command

WindowView = Literal[WINDOW_VIEWS]  # pyright: ignore[reportInvalidTypeForm]
WaitState = Literal[WAIT_STATES]  # pyright: ignore[reportInvalidTypeForm]


@command("snapshot", everyday=True, help="Print the screen, one node per line with its ref", effect=WRITES_FILES)
def snapshot(
    agent: Agent, device: Device, *,
    level: Annotated[View, view("interactive: controls with descendant context and labeled groups; all: layout containers too.", mcp_name="view")] = "default",
    as_json: Annotated[bool, Arg("The complete structured SDK snapshot with selector candidates; no view or filter.", flags=("--json",))] = False,
    package: Annotated[str | None, Arg("Only windows rooted in this package.")] = None,
    window: Annotated[int | None, Arg("One-based window ordinal from the snapshot header, not a persistent ID.", ge=1)] = None,
    keyboard: Annotated[WindowView, Arg("The keyboard window: one header line with a node count (collapse), its nodes (show), or nothing (omit).")] = "collapse",
    system_bars: Annotated[WindowView, Arg("The status and navigation bars, as {keyboard}. The shade, quick settings and system dialogs always show.")] = "collapse",
):
    """The current screen with refs and grouping. context= is descriptive descendant text,
    not a selector: act on the container's @ref. Filters affect output only, never refs.
    Unknown window types remain visible. Also delivers and acknowledges unread historical
    toasts in a separate section; filters do not apply to them. as_json returns the complete
    structured SDK snapshot plus toast_events metadata."""
    return agent.snapshot(device, level, as_json=as_json, package=package, window=window, keyboard=keyboard, system_bars=system_bars)


@command("inspect", help="Read one node's complete state", effect=READS)
def inspect(agent: Agent, device: Device, target: Target, *, timeout: ReadBudget = None, as_json: AsJson = False, fast: FastRead = False):
    """One node's state: its snapshot line, package, bounds, state, offered actions and range
    (as_json: the complete SDK element snapshot). Ambiguity remains an error."""
    with paced(fast):
        return agent.inspect(target, device, timeout, as_json=as_json)


@command("exists", effect=READS)
def exists(
    agent: Agent, device: Device, target: Target, *,
    reachable: Annotated[bool, Arg("Instead: whether a tap would land on the one matching node (on screen, nothing covering it).")] = False,
    timeout: ReadBudget = None, as_json: AsJson = False, fast: FastRead = False,
):
    """Whether any node matches now (yes / no), without waiting or input."""
    with paced(fast):
        return agent.exists(target, device, timeout, reachable=reachable, as_json=as_json)


@command("count", effect=READS)
def count(agent: Agent, device: Device, target: Target, *, timeout: ReadBudget = None, as_json: AsJson = False, fast: FastRead = False):
    """Count matching nodes now, using SDK count semantics."""
    with paced(fast):
        return agent.count(target, device, timeout, as_json=as_json)


@command("elements", help="Read all matching nodes in one bulk read, one line each", effect=READS)
def elements(
    agent: Agent, device: Device,
    target: Annotated[str, Arg("Written selector terms or a JSON selector string, with optional pkg and relations; "
                               'e.g. id=title,pkg=com.shop or {"id":"title","ancestor":{"id":"products"}}. No snapshot refs, first or index.')], *,
    texts: Annotated[bool, Arg("Return raw text values, duplicates, empty strings and nulls included, instead of element state.")] = False,
    timeout: Budget = None, as_json: Annotated[bool, Arg("The SDK snapshots (or texts) as a JSON array, [] if none.", flags=("--json",))] = False, fast: FastRead = False,
):
    """All currently exposed matches in one fresh bulk device read, one snapshot-style line
    each ("no match" if none). Accessibility order, not necessarily visual order; no refs, dump, auto-scroll,
    implicit wait or atomic-UI guarantee. Staleness/overflow (1000 matches / 1 MiB) fails
    the whole read, never partial results. Text may be a hint, as in SDK element reads."""
    with paced(fast):
        return agent.elements(target, device, timeout, texts=texts, as_json=as_json)


@command("wait", everyday=True, help="Wait until a target is visible (or gone, or exactly one node), then print what changed", effect=WRITES_FILES)
def wait(
    agent: Agent, device: Device, target: Target, *,
    state: Annotated[WaitState, Arg(
        "A visibility/state condition; reachable: one match with nothing covering it, so a tap would land on it; text, text-contains and count require {value}.",
        one_of="state", shortcuts=(Shortcut(("--gone",), "gone", "Until nothing matches"), Shortcut(("--one",), "one", "Until exactly one node matches")),
    )] = "visible",
    until: Annotated[str | None, Arg(
        "Instead of {state}: a condition in the target grammar (enabled=true,text=Pay or a JSON selector) the target's one node must satisfy, all parts at once.",
        one_of="state", metavar="CONDITION")] = None,
    value: Annotated[int | str | None, Arg("Expected text or integer count for those states.", blank=True)] = None,
    stable_for: Annotated[float | None, budget("Require consecutive matches for this duration.")] = None,
    timeout: Annotated[float, budget("How long to wait.")] = DEFAULT_WAIT, fast: FastWait = False, settle: Changes = None,
):
    """Wait for visibility, state, text, count or a condition through SDK waits, then return what changed on
    screen and unread historical toast observations. Never sends input."""
    with paced(fast):
        return agent.wait(target, device, state, timeout, value=value, until=until, stable_for=stable_for, settle=acts(settle))


@command("settle", help="Wait for the screen to stop changing, then print what changed", effect=WRITES_FILES)
def settle(
    agent: Agent, device: Device, *, full: Annotated[bool, Arg("Also list unchanged nodes (=).")] = False,
    timeout: Annotated[float, budget("How long to wait.")] = DEFAULT_WAIT,
    package: Annotated[str | None, Arg("Explicit package; omit for the focused app.")] = None,
    stable_for: Annotated[float, Arg("Quiet period, no greater than {timeout}.", unit="seconds", ge=0.001, le=30)] = 0.5,
    signal: Annotated[Literal["tree", "pixels", "all"], Arg("What must stop changing.")] = "tree",
):
    """Wait for the screen to stop changing, then list the snapshot diff and acknowledge
    unread historical toast observations. Toasts are not current UI state."""
    return agent.settle(device, full=full, timeout=timeout, package=package, stable_for=stable_for, signal=signal)


@command("screenshot", everyday=True, help="Save a PNG and print its path", effect=WRITES_FILES, picture=True)
def screenshot(
    agent: Agent, device: Device, *,
    out: Annotated[str | None, Arg("New file for the PNG, never overwritten; under .tap/agent by default.", flags=("-o", "--out"), mcp_name="path")] = None,
    crop_on: Annotated[str | None, Arg("Crop to one target, a selector or @ref.", one_of="mode", metavar="TARGET")] = None,
    overlay_refs: Annotated[bool, Arg("Draw the paired snapshot's interactive refs and rectangles.", one_of="mode")] = False,
    save: Annotated[bool, Arg("Save the PNG to disk as well as returning it.", only="mcp")] = True,
    as_json: Annotated[bool, Arg("Print the path and image geometry as JSON.", flags=("--json",), only="cli")] = False,
):
    """Capture a PNG, optionally cropped or labeled with refs. Choose one mode at a time."""
    shot = agent.screenshot_export(device, out, crop_on=crop_on, overlay_refs=overlay_refs, save=save)
    if as_json:
        return json_text(shot.metadata())
    said = (shot.text(),) if shot.text() else ()
    return Result((Image(shot.image.bytes, "image/png"), *said), data=shot.metadata() if crop_on or overlay_refs or not save else None)


@command("evidence", everyday=True, help="Show the screen as it was when a command failed, by the id its error printed (or a recorded screen, by the id `history` prints), and save its picture",
         effect=WRITES_FILES, deaths=False)
def evidence(
    agent: Agent, evidence_id: Annotated[str, Arg("The id a failed step or `history` printed.", metavar="ID")], *,
    out: Annotated[str | None, Arg("The picture's new file, never overwritten; under .tap/agent by default.", flags=("-o", "--out"), mcp_name="path")] = None,
    level: Annotated[View, view("How much of the outline to show, as in `snapshot`.", mcp_name="view")] = "default",
    save: Annotated[bool, Arg("Save the picture to disk as well as returning it.", only="mcp")] = True,
    as_json: Annotated[bool, Arg("The whole evidence as JSON (tap.v1.GetEvidenceResponse).", flags=("--json",), only="cli", one_of="view")] = False,
):
    """The screen as it was when a command failed or a wait gave up: its outline and picture,
    captured right then, whatever happened on the device since. Its nodes have no refs."""
    shown = agent.evidence(evidence_id, out, level=level, save=save)
    if as_json:
        return json_text(shown.metadata())
    image = shown.evidence.image
    return Result((shown.text(), *([Image(image.bytes, image.media_type)] if image is not None else [])))


@command("record-screens", help="Record the screen around every input in the server's history (`history` lists them, `evidence ID` shows one), or stop")
def record_screens(
    agent: Agent, device: Device, state: Annotated[Literal["on", "off"], Arg("on: from here on; off: stop, after one last screen.")], *,
    after: Annotated[bool, Arg("The screen right after each input too, not only the one it was made on.")] = False,
    waits: Annotated[bool, Arg("The screen that ended each wait too.")] = False,
    settle: Annotated[float | None, Arg("With {after}: wait up to this long for the screen to stop changing first.", unit="seconds", ge=0, le=5)] = None,
    packages: Annotated[list[str], Arg("Keep only these apps' screens.", cli_help="Keep only this app's screens (repeatable)", flags=("--package",), metavar="PACKAGE")] = [],  # noqa: B006
    image: Annotated[bool, Arg("Record pictures too; pictures are never redacted.", cli_help="Record without pictures; pictures are never redacted")] = True,
):
    """Record the screen around every input in the server's history, or stop. history lists the
    screens and evidence shows one by its id. Each input waits for its capture."""
    return agent.record_screens(state, device, after=after, waits=waits, settle=settle, packages=packages, image=image)


_NAME = Arg("Taking: a label for the bundle; show/clean: its name or id.",
            cli_help="Taking: a label for the bundle (1..80 letters, digits, dots, dashes, underscores)")
_OUT = Arg("Taking: a new private directory, never overwritten; under .tap/agent by default.", flags=("-o", "--out"), mcp_name="path")
_LAST = Arg("Taking: only the last duration of history, e.g. 5m (default: all that is kept).", one_of="from", metavar="DURATION")
_START = Arg("Taking: history from this ISO time with a time zone.", flags=("--from",), one_of="from", metavar="TIME")
_NEWER_THAN = Arg("list: bundles taken in the last duration, e.g. 1h.", one_of="taken", metavar="DURATION")
_SINCE = Arg("list: bundles taken since this ISO time with a time zone.", one_of="taken", metavar="TIME")
_LONG = Arg("list: id, folder, parts and failed parts.", flags=("-L", "--long"))
_JSON = Arg("list/show: structured JSON instead of text.", flags=("--json",))
_OLDER_THAN = Arg("clean: every bundle taken longer ago than this duration, e.g. 2h.", metavar="DURATION")
_ALL = Arg("clean: every bundle.", flags=("--all",))


@command("capture", help="Save one evidence bundle (the screen, hierarchy, device/driver logs and activity/window state now, and the device's history as text and JSON); "
         "or list, show or clean the bundles taken", effect=WRITES_FILES)
def capture(
    agent: Agent, device: Device,
    action: Annotated[Literal["list", "show", "clean"] | None, Arg("Omit to take a bundle; list, show or clean the ones taken.")] = None,
    target: Annotated[str | None, Arg("show/clean: the bundle's name or id.", metavar="NAME|ID")] = None, *,
    name: Annotated[str | None, _NAME] = None,
    out: Annotated[str | None, _OUT] = None,
    last: Annotated[str | None, _LAST] = None,
    start: Annotated[str | None, _START] = None,
    newer_than: Annotated[str | None, _NEWER_THAN] = None,
    since: Annotated[str | None, _SINCE] = None,
    long: Annotated[bool, _LONG] = False,
    older_than: Annotated[str | None, _OLDER_THAN] = None,
    all_captures: Annotated[bool, _ALL] = False,
    as_json: Annotated[bool, _JSON] = False,
):
    """Save one evidence bundle to a new private directory: the screenshot, hierarchy (and its
    snapshot outline with refs), device/driver logs and activity/window state now, and the device's history (steps, calls,
    crashes, ANRs, device log) as history.txt and history.json. Returns its name or id and the
    paths; a part that fails is listed and the rest are saved. Never a past screen. list
    and show read the bundles taken; capture_clean deletes them."""
    if target is not None and name is not None:
        raise Misuse(f"{{name}} labels a new bundle; capture {action} takes {{target}}")
    return agent.capture(action, target or name, device, out, last=last, start=start, long=long, older_than=older_than,
                         all_captures=all_captures, as_json=as_json, newer_than=newer_than, since=since)


@capture.mcp
def _capture_tool(
    agent: Agent, device: Device,
    action: Annotated[Literal["list", "show"] | None, Arg("Omit to take a bundle; list or show the ones taken.")] = None, *,
    name: Annotated[str | None, Arg("Taking: a label for the bundle; show: its name or id.")] = None,
    out: Annotated[str | None, _OUT] = None,
    last: Annotated[str | None, _LAST] = None,
    start: Annotated[str | None, _START] = None,
    newer_than: Annotated[str | None, _NEWER_THAN] = None,
    since: Annotated[str | None, _SINCE] = None,
    long: Annotated[bool, _LONG] = False,
    as_json: Annotated[bool, _JSON] = False,
):
    return agent.capture(action, name, device, out, last=last, start=start, long=long, as_json=as_json, newer_than=newer_than, since=since)


# A tool of its own, so that a client asks its user before it deletes and not before it captures.
@command("capture-clean", under="capture", effect=DESTROYS)
def capture_clean(
    agent: Agent, device: Annotated[str | None, Arg("Only this device's bundles; omit for those of every device.", narrows=True)],
    name: Annotated[str | None, Arg("One bundle: its name or id.", narrows=True)] = None, *,
    older_than: Annotated[str | None, Arg("Every bundle taken longer ago than this duration, e.g. 2h.", narrows=True)] = None,
    all_captures: Annotated[bool, Arg("Every bundle.")] = False,
):
    """Delete evidence bundles that capture took: one by name, every one older_than, or
    all_captures; with device, only that device's, else every device's. Deletes only the files the agent saved."""
    return agent.capture("clean", name, device, older_than=older_than, all_captures=all_captures)
