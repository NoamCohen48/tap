"""``visual-report.zip`` of one test attempt: its steps from the server's history and the screens
kept around them (``EvidencePolicy.before_input``, ``after_wait``)."""
from __future__ import annotations

import dataclasses
import io
import json
from typing import TYPE_CHECKING, Any
from zipfile import ZIP_STORED, ZipFile

from .errors import ServerError, TapError
from .evidence import EvidenceInfo, EvidenceMoment

if TYPE_CHECKING:
    from .client import TapClient, TapConnection
    from .device import Device
    from .history import HistoryEntry
    from .models import LoggedEvent

LIMIT = 100
"""Steps in one report: the newest, which lead to the outcome."""


class VisualReport:
    def __init__(self) -> None:
        self._connection: TapConnection | None = None
        self._source = ""
        self._after = 0
        self._recorded: dict[str, tuple[bool | None, bool | None]] = {}
        """Serial -> ``before_input`` and ``after_wait`` before ``start``."""
        self._pictures: dict[str, bytes] = {}
        self._timeline: dict[str, Any] | None = None

    def start(self, connection: TapConnection, devices: dict[str, Device]) -> None:
        """From here on the server keeps the screen around every input and after every wait of
        ``devices``."""
        (source,) = (s for s in connection.client.history.sources(connections=[connection]) if not s.is_device_log)
        self._connection, self._source, self._after = connection, source.id, source.last_sequence
        for device in devices.values():
            policy = device.evidence_policy or _default_policy()
            self._recorded[device.serial] = (policy.before_input, policy.after_wait)
            device.set_evidence_policy(dataclasses.replace(policy, before_input=True, after_wait=True))

    def collect(self, devices: dict[str, Device]) -> None:
        """Ends the recording and reads what it kept. The devices must still be attached; one that
        died has its steps in the report too, and its error is raised at the end."""
        connection = self._connection
        if connection is None:
            return
        failure: TapError | None = None
        for device in devices.values():
            if device.serial in self._recorded:
                policy = device.evidence_policy or _default_policy()
                try:
                    # Switching it off keeps the last screen and lets the history catch up.
                    device.set_evidence_policy(dataclasses.replace(policy, before_input=False, after_wait=False))
                    before, wait = self._recorded[device.serial]
                    if before or wait:
                        device.set_evidence_policy(dataclasses.replace(policy, before_input=before, after_wait=wait))
                except TapError as error:
                    failure = failure or error
        calls: list[LoggedEvent] = []
        screens: dict[int, list[EvidenceInfo]] = {}
        closing: list[EvidenceInfo] = []
        for entry in self._entries(connection.client, list(self._recorded)):
            if entry.call is not None:
                calls.append(entry.call)
            elif (evidence := entry.evidence) is None:
                continue
            elif evidence.call_seq is not None:
                screens.setdefault(evidence.call_seq, []).append(evidence)
            elif evidence.moment is EvidenceMoment.CLOSING:
                closing.append(evidence)
        steps = [call for call in calls if call.seq in screens or not call.ok or _operation(call).startswith("wait")]
        self._timeline = {
            "step_limit": LIMIT,
            "omitted_steps": max(0, len(steps) - LIMIT),
            "steps": [
                self._step(connection.client, index, call, screens.get(call.seq, []))
                for index, call in enumerate(steps[-LIMIT:], 1)
            ],
            "closing": [self._frame(connection.client, evidence) for evidence in closing],
        }
        if failure is not None:
            raise failure

    def archive(self, identity: str, outcome: str) -> bytes | None:
        """The ZIP; None when there is nothing to show."""
        timeline, self._timeline = self._timeline, None
        pictures, self._pictures = self._pictures, {}
        if timeline is None or not (timeline["steps"] or timeline["closing"]):
            return None
        output = io.BytesIO()
        with ZipFile(output, "w", compression=ZIP_STORED) as archive:
            for path, jpeg in pictures.items():
                archive.writestr(path, jpeg)
            archive.writestr("timeline.json", json.dumps(
                {"schema": "tap-visual/2", "identity": identity, "outcome": outcome, **timeline}, ensure_ascii=False,
            ) + "\n")
        return output.getvalue()

    def _entries(self, client: TapClient, serials: list[str]) -> list[HistoryEntry]:
        """What this attempt added to the connection's history, oldest first."""
        entries: list[HistoryEntry] = []
        for page in client.history.pages(sources=[self._source], serials=serials, newest_first=True):
            fresh = [entry for entry in page.entries if entry.sequence > self._after]
            entries += fresh
            if len(fresh) < len(page.entries):
                break
        return sorted(entries, key=lambda entry: entry.sequence)

    def _step(self, client: TapClient, index: int, call: LoggedEvent, screens: list[EvidenceInfo]) -> dict[str, Any]:
        error = (call.error or {}).get("code") or (call.failure or {}).get("reason")
        return {
            "index": index,
            "seq": call.seq,
            "serial": call.serial,
            "at_epoch_ms": round(call.at * 1000),
            "duration_ms": round(call.duration * 1000),
            "step": call.step,
            "operation": _operation(call),
            "call": call.command or call.app or call.device,
            "ok": call.ok,
            "error": error,
            "frames": [self._frame(client, evidence) for evidence in screens],
        }

    def _frame(self, client: TapClient, info: EvidenceInfo) -> dict[str, Any]:
        path = size = None
        missing = info.image_part.reason
        try:
            evidence = client.evidence(info)
        except ServerError:
            evidence = None  # retention removed it since the page was read
        if evidence is not None:
            missing = evidence.image_part.reason
            if evidence.screen is not None:
                size = {"width": evidence.screen.display_width, "height": evidence.screen.display_height}
            if evidence.image is not None:
                path = f"frames/{info.image_sha256 or info.evidence_id}.jpg"
                self._pictures[path] = evidence.image.bytes
        target = info.target
        return {
            "serial": info.serial,
            "moment": info.moment.value,
            "path": path,
            "missing": missing.value if missing is not None else None,
            "display": size,
            "targets": [
                {"left": b.left, "top": b.top, "right": b.right, "bottom": b.bottom} for b in (target.bounds if target else ())
            ],
            "touch": {"x": target.touch[0], "y": target.touch[1]} if target and target.touch else None,
        }


def _default_policy():
    from .models import EvidencePolicy

    return EvidencePolicy()


def _operation(call: LoggedEvent) -> str:
    if call.command:
        return next((name for name in call.command if name != "timeout_ms"), "")
    return str((call.app or call.device or {}).get("operation", ""))
