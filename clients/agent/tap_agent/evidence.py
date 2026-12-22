"""One captured screen (``Agent.evidence``), as text for an agent."""

from __future__ import annotations

from dataclasses import dataclass
from pathlib import Path

from tap_e2e import EvidenceMoment, EvidencePart, EvidenceStatus, ScreenEvidence, ScreenSnapshot

from . import render


@dataclass(frozen=True)
class EvidenceExport:
    evidence: ScreenEvidence
    path: Path | None
    """Where the picture was saved, if anywhere."""
    level: str = render.DEFAULT

    def metadata(self) -> dict:
        return {"path": str(self.path) if self.path is not None else None, **self.evidence.to_dict()}

    def text(self) -> str:
        evidence = self.evidence
        what = f"on {evidence.serial}"
        if evidence.request_id is not None:
            what += f" (request {evidence.request_id})"
        moment = {
            EvidenceMoment.AFTER_FAILURE: "after a failed command", EvidenceMoment.BEFORE_INPUT: "the next input was made on,",
            EvidenceMoment.AFTER_INPUT: "after an input", EvidenceMoment.AFTER_WAIT: "after a wait", EvidenceMoment.CLOSING: "the last input led to",
        }.get(evidence.moment, "when evidence was asked for")
        lines = [f"The screen {moment} {what}, "
                 + _state(evidence.screen_part)]
        picture = f" {self.path}" if self.path is not None else ""
        lines.append(f"picture:{picture} {_state(evidence.image_part)}"
                     + ("; not redacted" if evidence.image is not None else ""))
        if evidence.settled is False:
            lines.append("! it was still changing when it was read")
        if (target := evidence.target) is not None and target.bounds:
            shown = " or ".join(f"[{b.left},{b.top}][{b.right},{b.bottom}]" for b in target.bounds)
            lines.append(f"the input aimed at {shown}" + (f", touched {target.touch[0]},{target.touch[1]}" if target.touch else ""))
        if evidence.commands_between:
            lines.append(f"! {evidence.commands_between} other command(s) ran before it was read: "
                         "this may not be the screen the failed one left")
        if (screen := evidence.screen) is not None:
            snapshot = ScreenSnapshot(0, screen.nodes, (), screen.rotation, screen.display_width, screen.display_height, screen.density_dpi)
            lines += ["", render.snapshot_text(snapshot, self.level)]
        return "\n".join(lines)


def _state(part: EvidencePart) -> str:
    if part.status is EvidenceStatus.OFF:
        return "not asked for"
    if part.status is EvidenceStatus.MISSING:
        reason = part.reason.value.upper() if part.reason is not None else "UNKNOWN"
        return f"missing: {reason}" + (f" ({part.detail})" if part.detail else "")
    return "read" if part.after_command_ms is None else f"read {part.after_command_ms} ms after it ended"
