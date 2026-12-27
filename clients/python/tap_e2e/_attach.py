"""The request that attaches a device, for ``TapConnection`` and ``AsyncConnection``."""
# pyright: reportAttributeAccessIssue=false, reportArgumentType=false, reportCallIssue=false

from __future__ import annotations

from collections.abc import Sequence
from typing import Literal

from . import _gen as pb
from . import _proto
from ._timeouts import Timeouts
from .evidence import EvidencePolicy


def _attach_request(
    connection_id: str, serial: str | Sequence[str], timeouts: Timeouts, *, skip_driver_install: bool,
    wait_for_device: float, inspect_quarantined: bool, capture_logs: bool, driver_start: Literal["auto", "cold"],
    evidence: EvidencePolicy | None = None, learn: bool = True,
) -> pb.AttachRequest:
    if driver_start not in ("auto", "cold"):
        raise ValueError("driver_start must be 'auto' or 'cold'")
    first, *others = [serial] if isinstance(serial, str) else serial
    request = pb.AttachRequest(
        client_connection_id=connection_id, serial=first, alternative_serials=others, default_timeout_ms=int(timeouts.action * 1000),
        driver_start=pb.DRIVER_START_COLD if driver_start == "cold" else pb.DRIVER_START_AUTO,
    )
    if wait_for_device > 0:
        request.lease_timeout_ms = int(wait_for_device * 1000)
    if skip_driver_install:
        request.skip_driver_install = True
    if inspect_quarantined:
        request.inspect_quarantined = True
    if not capture_logs:
        request.capture_logs = False
    if evidence is not None:
        request.evidence.CopyFrom(_proto.evidence_policy_message(evidence))
    if not learn:
        request.learn = False
    return request
