"""What Android shows and runs outside the test's own screen."""

from __future__ import annotations

import datetime
import enum
from dataclasses import dataclass

from ..performance import LaunchTiming
from ._input import LocationAccuracy, PermissionChoice


@dataclass(frozen=True)
class AppProcess:
    """A process of an app as the host sees it: PID plus the ``/proc`` start token that tells
    reused PIDs apart."""

    pid: int
    start_token: str
    launch_timing: LaunchTiming | None = None
    """Android's timing of the launch that started it, when ``App.cold_launch`` returned it."""


@dataclass(frozen=True)
class PermissionPrompt:
    """A runtime-permission dialog on screen (``Device.await_permission_prompt``): the package
    of its window (what ``in_package`` scopes its other elements with), the choices it offers,
    in ``PermissionChoice`` order, and the location accuracies it lets the user pick (empty
    unless it asks for precise location)."""

    package_name: str
    choices: tuple[PermissionChoice, ...]
    accuracies: tuple[LocationAccuracy, ...] = ()


@dataclass(frozen=True)
class Toast:
    """A toast ``Device.await_toast`` saw: its text and the package that showed it (on Android
    11+ a text toast is drawn by SystemUI but still reported under the app that posted it)."""

    text: str
    package_name: str


@dataclass(frozen=True)
class ToastEvent:
    """One retained accessibility toast observation, ordered by ``sequence`` within its stream.

    ``at_epoch_ms`` is device wall time, not host time. ``text_truncated`` marks text capped at
    1024 UTF-16 code units. This is history, not evidence that the toast is still on screen.
    """

    sequence: int
    at_epoch_ms: int
    toast: Toast
    text_truncated: bool


@dataclass(frozen=True)
class ToastHistory:
    """Non-consuming driver history (last 128 toasts, oldest first). Not disk-persistent.

    Use ``stream_id`` and ``next_sequence`` together for the next read. ``gap`` reports lost
    observations; ``reset`` reports a different stream or an ahead-of-stream cursor. An empty
    result still carries the high-water mark. Retention has no age-based expiry.
    """

    stream_id: str
    events: tuple[ToastEvent, ...]
    next_sequence: int
    oldest_sequence: int
    gap: bool
    reset: bool


@dataclass(frozen=True)
class Notification:
    """An active notification (``Device.notifications``, ``Device.await_notification``): the
    package that posted it, its title and text (the ``android.title`` / ``android.text`` extras,
    ``None`` when it has none), the titles of its action buttons (what
    ``Device.open_notification``'s ``action`` names), whether a swipe dismisses it (``False`` for
    an ongoing one, such as a foreground service's), and when it was posted (UTC)."""

    package_name: str
    title: str | None
    text: str | None
    actions: tuple[str, ...]
    clearable: bool
    posted_at: datetime.datetime


class WifiSecurity(enum.Enum):
    """How a Wi-Fi network is protected."""

    OPEN = "OPEN"
    OWE = "OWE"
    """Enhanced Open: encrypted, but without a password."""
    WEP = "WEP"
    WPA2_PERSONAL = "WPA2_PERSONAL"
    """A password (PSK); also the first WPA."""
    WPA3_PERSONAL = "WPA3_PERSONAL"
    """A password (SAE)."""
    ENTERPRISE = "ENTERPRISE"
    """Credentials of the user's own (EAP), Passpoint included."""
    OTHER = "OTHER"
    """Protected in another way, or in one this client version does not know."""


@dataclass(frozen=True)
class WifiAccessPoint:
    """An access point of the latest scan (``Device.wifi_access_points``, ``Device.scan_wifi``). A
    network with several access points has one of these for each."""

    ssid: str
    """The network's name, empty when it is hidden."""
    bssid: str
    frequency_mhz: int
    signal_dbm: int
    age_ms: int | None
    """How long ago Android last heard it; ``None`` when Android does not know or it is over 1000 seconds."""
    security: tuple[WifiSecurity, ...]
    """Each kind it accepts: a WPA2/WPA3 network has both."""
    capabilities: str
    """What it announces, as Android prints it: ``[WPA2-PSK-CCMP][ESS]``."""


@dataclass(frozen=True)
class SavedWifiNetwork:
    """A network Android has saved (``Device.saved_wifi_networks``), in range or not."""

    network_id: int
    ssid: str
    security: tuple[WifiSecurity, ...]
    """Each kind Android may join it with."""


@dataclass(frozen=True)
class ShellResult:
    """How a shell command ended, and what it wrote (``Device.shell``)."""

    exit_code: int
    """The command's own exit code; 128 + the signal's number when a signal ended it."""
    stdout_bytes: bytes
    """Exactly what it wrote, for binary output such as ``screencap -p``."""
    stderr_bytes: bytes = b""

    @property
    def ok(self) -> bool:
        """Whether the exit code is 0."""
        return self.exit_code == 0

    @property
    def stdout(self) -> str:
        """The output as text, line breaks included; bytes that are not UTF-8 become ``\ufffd``."""
        return self.stdout_bytes.decode("utf-8", "replace")

    @property
    def stderr(self) -> str:
        """The error output as text, as ``stdout``."""
        return self.stderr_bytes.decode("utf-8", "replace")


@dataclass(frozen=True)
class ForegroundActivity:
    """The activity on top of the screen (``Device.foreground_activity``): its package and its
    fully qualified class name."""

    package_name: str
    class_name: str
