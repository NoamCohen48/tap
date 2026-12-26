"""What the server says about itself, its devices and its connections."""

from __future__ import annotations

import enum
from dataclasses import dataclass, fields, replace


class DeviceState(enum.Enum):
    """A device's state in ``TapClient.devices()``. Only ``FREE`` and ``LEASED`` devices can be
    attached; ``UNKNOWN`` is a state this client version does not know."""

    FREE = "FREE"
    LEASED = "LEASED"
    QUARANTINED = "QUARANTINED"
    OFFLINE = "OFFLINE"
    UNAUTHORIZED = "UNAUTHORIZED"
    UNKNOWN = "UNKNOWN"


@dataclass(frozen=True)
class DeviceEntry:
    """One device ADB lists (``TapClient.devices()``). ``client_connection_id`` is the holding
    connection when this daemon holds the device; ``quarantine_reason`` says why it is
    ``QUARANTINED``."""

    serial: str
    state: DeviceState
    client_connection_id: str | None
    quarantine_reason: str | None
    properties: DeviceProperties | None = None
    """What the device is; ``None`` for a device the server could not read (offline,
    unauthorized)."""
    retry_on_attach: bool = False
    """``QUARANTINED`` only because device settings a session changed did not read back when it
    put them back: attaching writes them again first, and goes ahead once they do."""
    under_inspection: bool = False
    """``QUARANTINED`` and attached by someone inspecting it (``inspect_quarantined``)."""


@dataclass(frozen=True)
class UnquarantineResult:
    """What ``TapClient.unquarantine`` did."""

    was_quarantined: bool
    """``False`` when the device was not quarantined: nothing was done."""
    quarantine_reason: str
    """Why it had been quarantined; empty when it was not."""
    cleaned: list[str]
    """What the cleanup retry put right."""
    remaining: list[str]
    """What it could not; the device keeps it."""


@dataclass(frozen=True)
class DeviceProperties:
    """What a device is (``DeviceEntry.properties``), read by the server from its system
    properties: ``ro.build.version.sdk``, ``ro.product.manufacturer``, ``ro.product.model``, and
    whether it is an Android emulator."""

    api_level: int
    manufacturer: str
    model: str
    emulator: bool


@dataclass(frozen=True)
class ServerDefaults:
    """The daemon's default timeouts in seconds (``ServerInfo.defaults``)."""

    action: float
    wait: float
    lifecycle: float
    idle_stable: float
    acquire: float


@dataclass(frozen=True)
class ServerInfo:
    """What the server reports about itself (``TapClient.info()``)."""

    daemon_version: str
    host_build_id: str
    protocol_version: str
    adb_executable: str
    state_dir: str
    driver_available: bool
    pid: int
    defaults: ServerDefaults
    api_compatibility: int = 0
    """tap.v1 compatibility epoch; zero means the daemon does not report one."""


@dataclass(frozen=True)
class EvidencePolicy:
    """What the server captures around commands (``TapConnection.attach_device(evidence=...)``,
    or ``evidence_policy()`` for one block). None leaves a field as it is: at attach the server's
    default, in a block the device's own policy."""

    on_failure: bool | None = None
    """Capture the screen of a command that failed. Default on: a command that succeeds costs
    nothing, one that fails delays only the next command, while the screen is read."""
    image: bool | None = None
    """Take a picture as well as the structured screen. Default on. Pictures are not redacted."""
    before_input: bool | None = None
    """Keep the screen every input is made on in the connection's history (``HistoryEntry.evidence``),
    read just before the input. Default off. The screen an input led to is the one before the next
    input, as settled as your own waits made it; the last one is captured when this is switched
    off or the device is detached. Each input waits for the read."""
    after_input: bool | None = None
    """Keep the screen right after every input that succeeded too. Default off. Nothing waits for
    the app to react unless ``settle`` asks for it; the next command waits for the capture."""
    after_wait: bool | None = None
    """Keep the screen that ended every wait command that succeeded too, read right after it.
    Default off. Unlike the screen before the next input, it is there when no input follows. The
    next command waits for the capture. A wait the client polls itself is not one command and has
    none: use ``Device.capture_evidence``."""
    settle: float | None = None
    """For ``after_input``: wait up to this many seconds (at most 5) for the screen's accessibility
    events to pause before reading it. Default 0. ``EvidenceInfo.settled`` says whether they did."""
    packages: tuple[str, ...] | None = None
    """Keep only screens of these apps in history; another app's screen is kept as missing, with
    the reason ``OTHER_APP``. None or empty: every app at attach, the device's list in a block."""
    history_image: bool | None = None
    """Take a picture with the screens ``before_input``, ``after_input`` and ``after_wait`` keep.
    None: as ``image``, which decides for failures."""

    def __post_init__(self) -> None:
        if isinstance(self.packages, str):
            raise TypeError("packages is a sequence of package names, not one string")
        if self.packages is not None:
            object.__setattr__(self, "packages", tuple(self.packages) or None)
        if self.settle is not None and not 0 <= self.settle <= 5:
            raise ValueError("settle must be 0 to 5 seconds")

    def _over(self, base: EvidencePolicy | None) -> EvidencePolicy:
        """This policy, with ``base`` where it says nothing."""
        if base is None:
            return self
        return replace(base, **{f.name: v for f in fields(self) if (v := getattr(self, f.name)) is not None})


@dataclass(frozen=True)
class AttachedDeviceEntry:
    """A device attached to a connection (``ConnectionEntry.attached_devices``)."""

    attached_device_id: str
    serial: str
    generation: int
    evidence: EvidencePolicy | None = None
    """What the server captures around its commands."""
    learned_packages: tuple[str, ...] = ()
    """The apps that are learned from it now (``Device.learned_packages``)."""
    learn: bool = True
    """Whether it may be learned from (``attach_device(learn=…)``), also while no app is."""


@dataclass(frozen=True)
class ConnectionEntry:
    """A live client connection (``TapClient.connections()``). ``hold`` is the idle timeout in
    seconds of a held connection, None for an observed one; ``idle`` is how long, in seconds,
    no call has named it (0 while one is running)."""

    id: str
    name: str
    hold: float | None
    idle: float
    attached_devices: tuple[AttachedDeviceEntry, ...]
