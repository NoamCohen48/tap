"""Device selection for `history`, and its `mark` / `redact` controls on held attachments."""
from __future__ import annotations

import datetime
import uuid
from typing import TYPE_CHECKING

from .records import RecordError

if TYPE_CHECKING:
    from tap_e2e import Device

    from .core import Agent


def serials(values) -> tuple[str, ...]:
    if isinstance(values, str):
        values = (values,)
    if not isinstance(values, (tuple, list)) or len(values) > 64 or any(
        not isinstance(value, str) or not value or len(value) > 256 for value in values
    ):
        raise RecordError("devices must be nonempty serials (at most 64)")
    return tuple(dict.fromkeys(values))


def control(agent: Agent, action: str, value: str | None, devices: tuple[str, ...], *, as_json: bool) -> str:
    from .core import AgentError
    from .output import json_text
    if not isinstance(value, str) or not value or len(value) > (512 if action == "redact" else 200) or any(ord(c) < 32 for c in value):
        raise RecordError(f"history {action} needs a valid {'pattern' if action == 'redact' else 'marker name'}")
    connection = agent._connection()
    attached = connection.attached_devices()
    available = {device.serial: device for device in attached}
    missing = set(devices) - available.keys()
    if missing or not available:
        raise RecordError("selected devices are not attached to this session: " + ", ".join(sorted(missing)))
    selected = [available[name] for name in (devices or tuple(sorted(available)))]
    batch = uuid.uuid4().hex
    completed = []
    attempted = "(none)"
    try:
        for device in selected:
            attempted = device.serial
            if action == "redact":
                device.logs.redact(value)
                _hide(agent, device)
                completed.append({"serial": device.serial, "redaction_registered": True})
            else:
                marker = device.logs.mark(value)
                completed.append({"serial": device.serial, "name": marker.name, "cursor": f"{device.attached_device_id}:{marker.cursor}"})
                at = datetime.datetime.fromtimestamp(marker.at, datetime.timezone.utc).isoformat(timespec="milliseconds").replace("+00:00", "Z")
                record = agent.records.ensure(agent.session, connection.id)
                with agent.records.lease(record["id"]):
                    agent.records.mark(record, marker.name, device.serial, marker.cursor, batch_id=batch,
                        attached_device_id=device.attached_device_id, at=at)
                completed[-1]["at"] = at
    except Exception as error:
        raise AgentError(f"history {action}: acknowledged devices {', '.join(row['serial'] for row in completed) or '(none)'}; "
            f"inspection required on {attempted} ({type(error).__name__}); do not blindly repeat the control") from error
    if as_json:
        return json_text({"action": action, "devices": completed})
    return "\n".join(f"{action} {row['serial']}" + (f" {row['name']!r} at {row['cursor']}" if action == "mark" else " (attachment redaction updated)") for row in completed)


def _hide(agent: Agent, device: Device) -> None:
    """The names of this device's markers in the agent's own history, as the server shows them after a new
    pattern. One the server no longer has is hidden whole: nothing says what the pattern is in it."""
    kept = agent.records.marker_cursors(device.attached_device_id)
    if not kept:
        return
    shown = {entry.cursor: entry.marker for entry in device.logs.read(since=min(kept) - 1, grep=_NO_LINE, actions=False) if entry.marker is not None}
    agent.records.rename_markers(device.attached_device_id, {cursor: shown.get(cursor, "<redacted>") for cursor in kept})


_NO_LINE = "(?!)"
"""Matches no log line: markers pass every filter."""
