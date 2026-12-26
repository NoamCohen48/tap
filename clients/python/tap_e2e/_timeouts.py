"""The default timeouts of a device and what its RPCs add to them."""

from __future__ import annotations

from dataclasses import dataclass


@dataclass(frozen=True)
class Timeouts:
    """Per-device defaults in seconds. Every call also accepts an explicit timeout."""

    action: float = 10.0
    wait: float = 10.0
    lifecycle: float = 30.0
    poll_interval: float = 0.1


# Extra seconds a device RPC's gRPC deadline allows past the command's own timeout, so that a
# command timeout arrives as a device result rather than a client-side DEADLINE_EXCEEDED.
RPC_DEADLINE_SLACK = 60.0


def _or(value: float | None, default: float) -> float:
    """``value`` unless it is None (0 is a real timeout, not "use the default")."""
    return default if value is None else value
