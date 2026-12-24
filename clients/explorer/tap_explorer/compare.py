"""What differs between two sides of a map, as text for people and JSON for CI."""

from __future__ import annotations

import json

from tap_e2e.proto import app_map_pb2 as app_map

KINDS = {
    app_map.SCREEN_CHANGE_KIND_NEW: "new",
    app_map.SCREEN_CHANGE_KIND_CHANGED: "changed",
    app_map.SCREEN_CHANGE_KIND_NOT_REACHED: "not_reached",
}


def as_json(result: app_map.CompareMapsResponse) -> str:
    """One object; `changes` is empty when nothing differs."""
    names = _names(result)
    return json.dumps(
        {
            "package": result.map.package_name,
            "before": _side(result, result.before_lane_ids),
            "after": _side(result, result.after_lane_ids),
            "changes": [
                {
                    "screen": names[change.screen_id],
                    "kind": KINDS[change.kind],
                    "added": [_control(one) for one in change.added],
                    "removed": [_control(one) for one in change.removed],
                    "new_states": _states(result, change.new_state_ids),
                    "not_seen_states": _states(result, change.not_seen_state_ids),
                }
                for change in result.changes
            ],
            "issues": sorted({issue.message for issue in result.map.issues}),
        },
        ensure_ascii=False,
        indent=2,
    )


def as_text(result: app_map.CompareMapsResponse) -> str:
    """The screens that differ, by kind."""
    names = _names(result)
    before, after = (
        _side(result, ids) for ids in (result.before_lane_ids, result.after_lane_ids)
    )
    lines = [f"{result.map.package_name}: {_text(before)} → {_text(after)}"]
    if not result.changes:
        lines.append("No screen differs.")
    for kind, title in (
        (app_map.SCREEN_CHANGE_KIND_NEW, "New"),
        (app_map.SCREEN_CHANGE_KIND_CHANGED, "Changed"),
        (app_map.SCREEN_CHANGE_KIND_NOT_REACHED, "Not reached after"),
    ):
        changes = [change for change in result.changes if change.kind == kind]
        if changes:
            lines.append(f"{title}:")
        for change in changes:
            lines.append(f"  {names[change.screen_id]}")
            lines += [f"    + {name(one)}" for one in change.added]
            lines += [f"    - {name(one)}" for one in change.removed]
            for title, ids in (
                ("only after", change.new_state_ids),
                ("not seen after", change.not_seen_state_ids),
            ):
                for state in _states(result, ids):
                    shows, action = ", ".join(state["shows"]), " or ".join(state["after"])
                    lines.append(f"    {title}: {shows}, on {action}")
    for side, word in ((before, "before"), (after, "after")):
        if side["learned_only"]:
            lines.append(
                f"The {word} side was only learned from sessions as they came: a screen it does "
                "not have is one that nobody went to."
            )
    if result.map.issues:
        lines.append("Steps are missing, so a difference can be missing too:")
        lines += sorted({f"  {issue.message}" for issue in result.map.issues})
    return "\n".join(lines)


def name(control: app_map.MapControl) -> str:
    """The control's text and resource name, as far as it has them."""
    if control.text and control.resource_name:
        return f"{control.text} ({control.resource_name})"
    return control.text or control.resource_name


def _names(result: app_map.CompareMapsResponse) -> dict[str, str]:
    """Every screen's name; a dialog's says which screen it was opened from."""
    names = {screen.id: screen.name for screen in result.map.screens}
    return {
        screen.id: f"{names[screen.over_screen_id]} › {screen.name}"
        if screen.over_screen_id in names
        else screen.name
        for screen in result.map.screens
    }


def _control(control: app_map.MapControl) -> dict[str, str]:
    return {"id": control.resource_name, "text": control.text}


def _states(result: app_map.CompareMapsResponse, ids) -> list[dict[str, list[str]]]:
    """What only one side showed on a screen, and the actions that led to it."""
    return [
        {
            "shows": [sign.summary for sign in state.signs],
            "after": [_action(cause) for cause in state.causes],
        }
        for screen in result.map.screens
        for state in screen.states
        if state.id in set(ids)
    ]


def _action(cause: app_map.MapStateCause) -> str:
    target = f" “{cause.action.target}”" if cause.action.target else ""
    filled = " with a value in " + ", ".join(f"“{one}”" for one in cause.filled)
    return (
        cause.action.operation.replace("_", " ") + target + (filled if cause.filled else "")
    )


def _side(result: app_map.CompareMapsResponse, lane_ids) -> dict:
    lanes = [lane for lane in result.map.lanes if lane.id in set(lane_ids)]
    versions = {
        lane.app_version.name or str(lane.app_version.code)
        for lane in lanes
        if lane.HasField("app_version")
    }
    seen = {visit.screen_id for lane in lanes for visit in lane.visits}
    return {
        "versions": sorted(versions),
        "paths": len(lanes),
        "screens": len(seen),
        "learned_only": bool(lanes) and all(lane.learned for lane in lanes),
    }


def _text(side: dict) -> str:
    versions = ", ".join(side["versions"]) or "unknown version"
    return f"{versions} ({side['screens']} screens)"
