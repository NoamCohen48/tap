"""A device under one live driver session, proxied by the host server."""
# pyright: reportAttributeAccessIssue=false, reportArgumentType=false, reportCallIssue=false

from __future__ import annotations

import concurrent.futures
import hashlib
import logging
import math
import os
import pathlib
import tempfile
import time
from collections.abc import Callable, Iterable, Iterator, Sequence
from contextlib import contextmanager
from dataclasses import dataclass
from typing import TYPE_CHECKING, Literal, TypeVar, overload

from . import _gen as pb
from . import _audio, _deaths, _microphone, _proto
from ._audio import AudioListener, AudioSource
from ._deaths import AllowedDeaths, DeathGuard, ExpectedDeath
from ._microphone import Microphone
from .app import App
from .capabilities import DeviceCapabilities, _from_proto as _capabilities_from_proto
from .errors import CommandError, ServerError, SettingsRestorationError, TapError, WaitTimeoutError, WifiError
from .models import (
    AppDeath,
    AppDeathKind,
    AttachedDeviceEntry,
    Capture,
    DeviceInfo,
    DisplayRotation,
    DeviceLogs,
    DriverLog,
    FailureReason,
    ForegroundActivity,
    Hierarchy,
    Orientation,
    MatchMode,
    LocationAccuracy,
    Notification,
    PermissionChoice,
    PermissionPrompt,
    Recording,
    RecordingInfo,
    ScreenSnapshot,
    Screenshot,
    StabilitySignal,
    Toast,
    ToastEvent,
    ToastHistory,
    MicrophonePreset,
)
from .emulator import EmulatorAction, EmulatorNetwork, EmulatorPosterSlot
from .events import DeviceEvents
from .keys import Key
from .logs import DeviceLog
from .performance import AppProfile, AppProfileRun, HeapDump, PerformanceCapture, SystemTrace, SystemTraceRun
from .selectors import Selector
from .screen import Screen
from .client import TapConnection, mapped_errors
from .evidence import CAPTURE_TIMEOUT, EvidenceInfo, EvidencePolicy, ScreenEvidence, _policy_for_command, _wanted

# A long press is the device's long-press timeout: 0.4-0.5 s by default, up to 1.5 s with the
# accessibility setting. The server counts it at 1.5 s against the 30 s key sequence cap, and so do we.
_LONG_PRESS_WORST_CASE = 1.5

if TYPE_CHECKING:
    # typing.Self is 3.11+; the annotation is never evaluated at runtime (PEP 563).
    from typing_extensions import Self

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

MAX_FILE_BYTES = 512 << 20
"""Largest file ``push_file``, ``pull_file`` and ``add_media`` move (512 MiB)."""

FILE_CHUNK_BYTES = 1 << 20
"""Size of each chunk the file uploads stream."""

_T = TypeVar("_T")

FILE_DEADLINE = 600.0
"""A file transfer's whole-call deadline: the server's 5-minute adb transfer plus the upload."""



def _or(value: float | None, default: float) -> float:
    """``value`` unless it is None (0 is a real timeout, not "use the default")."""
    return default if value is None else value


def _attach_request(
    connection_id: str, serial: str, timeouts: Timeouts, *, skip_driver_install: bool,
    wait_for_device: float, inspect_quarantined: bool, capture_logs: bool, driver_start: Literal["auto", "cold"],
    evidence: EvidencePolicy | None = None,
) -> pb.AttachRequest:
    if driver_start not in ("auto", "cold"):
        raise ValueError("driver_start must be 'auto' or 'cold'")
    request = pb.AttachRequest(
        client_connection_id=connection_id, serial=serial, default_timeout_ms=int(timeouts.action * 1000),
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
    return request


def _wifi_timeout_ms(seconds: float) -> int:
    if not 0.001 <= seconds <= 120:
        raise ValueError("Wi-Fi timeout must be between 0.001 and 120 seconds")
    return round(seconds * 1000)


def _wifi_table(output: str) -> str:
    return "".join(char if char.isprintable() or char in "\n\t" else ascii(char)[1:-1] for char in output)


class Device:
    """All calls block. The client does not serialize calls on one device: issue them from one
    thread, and use one thread per Device for concurrency across devices. Nothing here caches
    UI state: ``App.element`` / ``Screen.element`` return a lazy selector that every action
    resolves again, and mutations fail with AMBIGUOUS/NOT_FOUND before any input when the
    selector does not match exactly one node."""

    def __init__(
        self,
        owner_connection: TapConnection,
        response: pb.AttachResponse,
        timeouts: Timeouts,
        evidence_policy: EvidencePolicy | None = None,
    ):
        self.owner_connection = owner_connection
        self.client = owner_connection.client
        self.attached_device_id = response.attached_device_id
        self.serial: str = response.serial
        """The device's ADB serial, e.g. ``emulator-5554``."""
        self.generation: int = response.generation
        """The server's session generation; it advances on every fresh attachment, including reuse."""
        self.driver_reused: bool | None = response.driver_reused if response.HasField("driver_reused") else None
        """Whether this fresh attachment reused instrumentation; None for older servers or a resumed handle."""
        self.quarantine_reason: str | None = (
            response.quarantine_reason if response.HasField("quarantine_reason") else None
        )
        """Why the device is quarantined, when it was attached with ``inspect_quarantined`` and
        is; ``None`` otherwise."""
        from .android_system import AndroidSystem

        self.android = AndroidSystem(self)
        self.screen: Screen = Screen(self)
        """Whatever is visible, without an implicit package predicate."""
        self.logs: DeviceLog = DeviceLog(self)
        """The device log since the attachment opened: logcat lines, Tap's actions and markers
        (``read``, ``follow``, ``mark``, ``redact``)."""
        self.events: DeviceEvents = DeviceEvents(self)
        """Live accessibility events (toasts, window and content changes, clicks, scrolls, text
        edits), each kind its own class: ``on_toast`` and the other ``on_*`` callbacks, ``register``, or
        ``expect`` / ``wait_for`` one event."""
        self.timeouts: Timeouts = timeouts
        """Default timeouts for actions, waits and app lifecycle calls on this device."""
        self.evidence_policy: EvidencePolicy | None = evidence_policy
        """What the server captures around this device's commands; None: its defaults."""
        self._detached = False

    @classmethod
    def _attach_device(
        cls,
        owner_connection: TapConnection,
        serial: str,
        timeouts: Timeouts | None = None,
        skip_driver_install: bool = False,
        wait_for_device: float = 0,
        inspect_quarantined: bool = False,
        capture_logs: bool = True,
        driver_start: Literal["auto", "cold"] = "auto",
        evidence: EvidencePolicy | None = None,
    ) -> Device:
        """Attach ``serial`` (used by ``TapConnection.attach_device``).
        The attachment holds the device's per-serial lock until ``detach``; if another device session holds
        it, attachment raises ``DeviceBusyError`` — at once, or after ``wait_for_device`` seconds.
        The driver is always the daemon's (bundled, or ``tap serve --driver-apk X
        --driver-test-apk Y``); ``skip_driver_install`` only skips reinstalling it."""
        timeouts = timeouts or Timeouts()
        request = _attach_request(
            owner_connection.id, serial, timeouts, skip_driver_install=skip_driver_install,
            wait_for_device=wait_for_device, inspect_quarantined=inspect_quarantined,
            capture_logs=capture_logs, driver_start=driver_start, evidence=evidence,
        )
        with mapped_errors(serial):
            response = owner_connection.client.device_stub.Attach(
                request, timeout=180 + wait_for_device
            )
        return cls(owner_connection, response, timeouts, evidence)

    @classmethod
    def _resume(
        cls, owner_connection: TapConnection, entry: AttachedDeviceEntry, timeouts: Timeouts
    ) -> Device:
        """A device ``owner_connection`` already has attached (``TapConnection.attached_devices``)."""
        response = pb.AttachResponse(
            attached_device_id=entry.attached_device_id,
            serial=entry.serial,
            generation=entry.generation,
        )
        return cls(owner_connection, response, timeouts, entry.evidence)

    # --- protocol commands (private: the public API is the typed methods) ------------------------

    def _execute(self, timeout: float | None = None, *, rpc_timeout: float | None = None, **op) -> pb.CommandResult:
        """Runs one protocol command and returns the result as data (the outcome may be ``error``).
        ``op`` is exactly one ``Command`` case: ``_execute(tap=pb.Tap(selector=...))``."""
        ((name, message),) = op.items()
        self._ensure_usable(f"execute {name}")
        command = pb.Command(timeout_ms=int(_or(timeout, self.timeouts.action) * 1000))
        getattr(command, name).CopyFrom(message)
        with mapped_errors(self.serial):
            return self.client.device_stub.Execute(
                pb.ExecuteRequest(
                    client_connection_id=self.owner_connection.id,
                    attached_device_id=self.attached_device_id,
                    command=command,
                    evidence=_policy_for_command(),
                ),
                timeout=rpc_timeout if rpc_timeout is not None else command.timeout_ms / 1000 + RPC_DEADLINE_SLACK,
            ).result

    def _ensure_usable(self, operation: str) -> None:
        """Raises ``TapError`` when detached or when the owning connection is closed/broken."""
        if self._detached:
            raise TapError(f"Device({self.serial}) is detached; {operation} rejected")
        self.owner_connection.ensure_usable(f"{operation} on {self.serial}")

    def _execute_or_raise(
        self, timeout: float | None = None, selector: Selector | None = None, *, rpc_timeout: float | None = None, **op
    ) -> pb.CommandResult:
        """``_execute`` that raises ``CommandError`` (naming ``selector``) instead of returning an error outcome."""
        result = self._execute(timeout, rpc_timeout=rpc_timeout, **op)
        if result.HasField("error"):
            (name,) = op
            raise CommandError._from_result(
                result, name, self.serial, selector.render() if selector else None, _proto.command_selectors(op)
            )
        return result

    # --- selector contexts --------------------------------------------------------------------

    def app(self, package_name: str) -> App:
        """Bind lifecycle and selectors to ``package_name``."""
        return App(self, package_name)

    def info(self) -> DeviceInfo:
        """API level, model, display size and the package owning the focused window."""
        return _proto.device_info(self._execute_or_raise(device_info=pb.DeviceInfoQuery()).device_info)

    def capabilities(self) -> DeviceCapabilities:
        """Read operation eligibility and prerequisites without changing device state.

        Returns supported, conditional, unsupported and unknown entries. This is not a promise
        that a particular action will succeed; matching and runtime checks still apply.
        """
        self._ensure_usable("capabilities")
        with mapped_errors(self.serial):
            response = self.client.device_stub.GetDeviceCapabilities(
                pb.GetDeviceCapabilitiesRequest(
                    client_connection_id=self.owner_connection.id,
                    attached_device_id=self.attached_device_id,
                ), timeout=30,
            )
        return _capabilities_from_proto(response)

    def press_back(self) -> None:
        """Send ``Key.BACK``."""
        self.press_key(Key.BACK)

    def press_home(self) -> None:
        """Send ``Key.HOME``."""
        self.press_key(Key.HOME)

    def press_key(self, key_code: int, *, count: int = 1, interval: float = 0.1, timeout: float | None = None) -> None:
        """Presses an Android key code (:class:`Key`) ``count`` times (a mutation: never replayed
        on transport loss), ``interval`` seconds (0.04..1) from each release to the next press.
        ``timeout`` defaults to the action timeout plus the sequence. Only whether the key events
        were injected is reported: what the key does is up to the device and the app in front."""
        self._press_keys(key_code, None, False, count, interval, timeout)

    def long_press_key(self, key_code: int, *, duration: float | None = None, count: int = 1, interval: float = 0.1,
                       timeout: float | None = None) -> None:
        """Holds an Android key code down, ``count`` times, as ``press_key``. Without ``duration``
        each press lasts the device's long-press timeout and sends the repeat Android reports as a
        long press (``KeyEvent.FLAG_LONG_PRESS``). With ``duration`` (seconds, 0.001..30) it stays
        down that long and repeats as a held key does, so holding Volume Down steps the volume; the
        repeat at the long-press timeout is the long press. The sequence must fit in 30 seconds, a
        long press counted at 1.5 s (the longest long-press timeout Android offers)."""
        if duration is not None and (isinstance(duration, bool) or not math.isfinite(duration) or not 0.001 <= duration <= 30):
            raise ValueError("duration must be in 0.001..30 seconds")
        self._press_keys(key_code, duration, duration is None, count, interval, timeout)

    def _press_keys(self, key_code: int, hold: float | None, long_press: bool, count: int, interval: float,
                    timeout: float | None) -> None:
        if isinstance(count, bool) or not isinstance(count, int) or not 1 <= count <= 100:
            raise ValueError("count must be an integer in 1..100")
        if isinstance(interval, bool) or not math.isfinite(interval) or not 0.04 <= interval <= 1:
            raise ValueError("interval must be in 0.04..1 seconds")
        press = _LONG_PRESS_WORST_CASE if long_press else (hold or 0.0)
        sequence = press * count + interval * (count - 1)
        if sequence > 30:
            raise ValueError("The key sequence must not exceed 30 seconds (a long press counts 1.5 s)")
        key = pb.PressKey(key_code=key_code)
        if count != 1:
            key.count, key.interval_ms = count, round(interval * 1000)
        if hold is not None:
            key.duration_ms = round(hold * 1000)
        if long_press:
            key.long_press = True
        self._execute_or_raise(_or(timeout, self.timeouts.action + sequence), press_key=key)

    def open_notifications(self) -> None:
        """Open the notification shade (the system's accessibility action).

        Only whether the system accepted it is reported: wait for what the test needs in the
        shade, and ``press_back`` closes it.
        """
        self._execute_or_raise(open_system_panel=pb.OpenSystemPanel(panel=pb.SYSTEM_PANEL_NOTIFICATIONS))

    def open_quick_settings(self) -> None:
        """Open the quick settings panel; otherwise as ``open_notifications``."""
        self._execute_or_raise(open_system_panel=pb.OpenSystemPanel(panel=pb.SYSTEM_PANEL_QUICK_SETTINGS))

    def set_orientation(self, orientation: Orientation) -> None:
        """Rotate the display to ``orientation`` geometry, whatever the device's natural
        orientation, and freeze it there until ``unfreeze_rotation``.

        Fails only when Android refuses the request; the call then waits briefly for the display
        to turn. The foreground app may pin its own orientation and keep the display where it
        wants it: assert with ``info()`` (``orientation``, ``display_rotation``). The rotation
        settings the device had before the session's first rotation call are restored when the
        device is detached.
        """
        self._execute_or_raise(set_orientation=pb.SetOrientation(orientation=_proto.orientation(orientation)))

    def set_display_rotation(self, rotation: DisplayRotation) -> None:
        """Rotate the display to the exact ``rotation`` and freeze it there; otherwise as
        ``set_orientation``."""
        self._execute_or_raise(
            set_display_rotation=pb.SetDisplayRotation(rotation=_proto.display_rotation(rotation))
        )

    def unfreeze_rotation(self) -> None:
        """Hand rotation back to the device's sensor (auto-rotate), without choosing a rotation."""
        self._execute_or_raise(unfreeze_rotation=pb.UnfreezeRotation())

    def wake(self) -> None:
        """Turn the screen on (``Key.WAKEUP``; nothing happens when it is on). The keyguard
        may still show: see ``dismiss_keyguard``."""
        self.press_key(Key.WAKEUP)

    def sleep(self) -> None:
        """Turn the screen off (``Key.SLEEP``; nothing happens when it is off)."""
        self.press_key(Key.SLEEP)

    def dismiss_keyguard(self) -> None:
        """Dismiss a keyguard that has no PIN, pattern or password (``wm dismiss-keyguard``); with
        no keyguard showing nothing is sent. A secure keyguard raises ``CommandError``
        (``ACTION_REJECTED`` / ``KEYGUARD_SECURE``) before any input: Tap never unlocks one.
        ``info()`` reports the state."""
        self._execute_or_raise(dismiss_keyguard=pb.DismissKeyguard())

    def await_permission_prompt(self, timeout: float | None = None) -> PermissionPrompt:
        """Wait until a runtime-permission dialog shows and return the choices it offers.

        Buttons are recognised by the permission controller's resource ids, never by label or
        position. Raises ``WaitTimeoutError`` (reason ``NO_PERMISSION_PROMPT``) when none appears
        within ``timeout`` (default ``timeouts.wait``).
        """
        timeout = self.timeouts.wait if timeout is None else timeout
        result = self._execute(timeout, wait_permission_prompt=pb.WaitPermissionPrompt())
        if result.HasField("error"):
            if result.error.code != pb.ERR_WAIT_TIMEOUT:
                raise CommandError._from_result(result, "wait_permission_prompt", self.serial, None)
            raise WaitTimeoutError._from_result(result, "a permission dialog", self.serial)
        return _proto.permission_prompt(result.permission_prompt)

    def choose_permission(
        self,
        choice: PermissionChoice,
        accuracy: LocationAccuracy | None = None,
        timeout: float | None = None,
    ) -> None:
        """Tap the permission dialog's button for ``choice`` (``NOT_FOUND`` before any input when
        the dialog does not offer it). With ``accuracy``, the location dialog's Precise /
        Approximate radio is selected first; it must be offered too (``PermissionPrompt.accuracies``,
        API 31+ when the app asks for fine location), or nothing is tapped. Only the taps are
        reported: assert the outcome, e.g. the dialog gone and the app's state."""
        request = pb.ChoosePermission(choice=_proto.permission_choice(choice))
        if accuracy is not None:
            request.accuracy = _proto.location_accuracy(accuracy)
        self._execute_or_raise(timeout, choose_permission=request)

    def keyboard_shown(self) -> bool:
        """Whether a soft keyboard (any input method's window) is on screen; ``info()`` reports
        the same."""
        return self.info().keyboard_shown

    def hide_keyboard(self, timeout: float | None = None) -> None:
        """Hide the soft keyboard with one Back key, which the keyboard consumes; with no keyboard
        showing nothing is sent, so Back never reaches the app. Only the key is reported: assert
        ``keyboard_shown()`` when it matters."""
        self._execute_or_raise(timeout, hide_keyboard=pb.HideKeyboard())

    def set_clipboard(self, text: str, timeout: float | None = None) -> None:
        """Put ``text`` on the device clipboard as plain text (at most 4096 characters)."""
        self._execute_or_raise(timeout, set_clipboard=pb.SetClipboard(text=text))

    def clipboard(self, timeout: float | None = None) -> str:
        """The device clipboard as text; ``""`` when it is empty or holds nothing that reads as
        text."""
        return self._execute_or_raise(timeout, get_clipboard=pb.GetClipboard()).text

    @contextmanager
    def temporary_settings(
        self,
        *,
        dark_mode: bool | None = None,
        font_scale: float | None = None,
        animations: bool | None = None,
    ) -> Iterator[None]:
        """Override settings for a ``with`` block, restoring them without detaching.

        Pass at least one setting; ``None`` leaves it unchanged. Values are saved on entry,
        so nested blocks restore their parent's values. Setup failures and every block exit
        (including exceptions) restore all attempted settings in reverse order. Attachment
        cleanup remains the safety net if restoration cannot reach the device.

        Restoration failures raise :class:`SettingsRestorationError` when the block succeeds.
        Otherwise the original exception is re-raised with ``settings_restoration_error``
        attached and a traceback note (Python 3.11+) or error log (Python 3.10).

        Restores the values exposed by :meth:`info`, not raw Android settings: automatic
        theme mode becomes explicit light/dark, and animations become all 0 or all 1 rather
        than their individual previous scales. Detach still restores the original raw state.
        Concurrent changes to these settings on the same device are unsupported. Android
        configuration changes may recreate activities; wait for the UI as needed.

        Example::

            with device.temporary_settings(dark_mode=True, font_scale=1.3):
                app.wait(text("Large text")).visible()
        """
        if dark_mode is None and font_scale is None and animations is None:
            raise ValueError("set at least one of dark_mode, font_scale or animations")
        if dark_mode is not None and not isinstance(dark_mode, bool):
            raise TypeError("dark_mode must be a bool")
        if animations is not None and not isinstance(animations, bool):
            raise TypeError("animations must be a bool")
        if font_scale is not None and not 0.5 <= font_scale <= 2.0:
            raise ValueError("font_scale must be 0.5 to 2.0")

        before = self.info()
        changes: list[tuple[str, Callable[[], None], Callable[[], None]]] = []
        if animations is not None:
            changes.append((
                "animations",
                lambda: self.set_animations(animations),
                lambda: self.set_animations(before.animations_enabled),
            ))
        if dark_mode is not None:
            changes.append((
                "dark_mode",
                lambda: self.set_dark_mode(dark_mode),
                lambda: self.set_dark_mode(before.dark_mode),
            ))
        if font_scale is not None:
            changes.append((
                "font_scale",
                lambda: self.set_font_scale(font_scale),
                lambda: self.set_font_scale(before.font_scale),
            ))

        attempted: list[tuple[str, Callable[[], None]]] = []
        primary: BaseException | None = None
        try:
            for name, apply, restore in changes:
                # A setter can mutate the device before failing its read-back or transport.
                attempted.append((name, restore))
                apply()
            yield
        except BaseException as error:
            primary = error
            raise
        finally:
            failures: list[tuple[str, BaseException]] = []
            for name, restore in reversed(attempted):
                try:
                    restore()
                except BaseException as error:
                    failures.append((name, error))
            if failures:
                restoration = SettingsRestorationError(failures)
                if primary is None:
                    raise restoration from failures[0][1]
                # Retain failures from inner scopes when the same exception crosses nesting.
                previous = getattr(primary, "settings_restoration_error", None)
                if isinstance(previous, SettingsRestorationError):
                    restoration = SettingsRestorationError((*previous.failures, *failures))
                primary.settings_restoration_error = restoration
                if hasattr(primary, "add_note"):
                    primary.add_note(str(SettingsRestorationError(failures)))
                else:
                    logging.getLogger(__name__).error("%s", restoration)

    def set_animations(self, enabled: bool) -> None:
        """Turn the window, transition and animator animations off (all three scales 0) or on
        (all 1) for this session.

        Like every device condition below, the value the device had before the session's first
        change is restored on ``detach()`` (or by the next attach when the server died first),
        and the change is read back: a value the device did not take raises ``ServerError``
        (reason ``DEVICE_SETTING``). ``info().animations_enabled`` reports it.
        """
        self._condition("set_animations", "SetAnimations", pb.SetAnimationsRequest, enabled=enabled)

    def set_dark_mode(self, enabled: bool) -> None:
        """Dark theme on or off (``cmd uimode night``) until ``detach()``, see
        ``set_animations``. API 29+: below, ``ServerError`` (reason ``UNSUPPORTED_API``). Read
        back with ``info().dark_mode``."""
        self._condition("set_dark_mode", "SetDarkMode", pb.SetDarkModeRequest, enabled=enabled)

    def set_font_scale(self, scale: float) -> None:
        """The system font scale, 0.5 to 2.0 (1.0 = default), until ``detach()``, see
        ``set_animations``. Read back with ``info().font_scale``."""
        self._condition("set_font_scale", "SetFontScale", pb.SetFontScaleRequest, scale=scale)

    def set_density(self, dpi: int | None) -> None:
        """Override the display density with ``dpi`` (100 to 1000), or with ``None`` go back to
        the display's physical density, until ``detach()``, see ``set_animations``. Read back
        with ``info().density_dpi``."""
        if dpi is None:
            self._condition("set_density", "SetDensity", pb.SetDensityRequest)
        else:
            self._condition("set_density", "SetDensity", pb.SetDensityRequest, dpi=dpi)

    def set_network(
        self,
        *,
        airplane_mode: bool | None = None,
        wifi: bool | None = None,
        mobile_data: bool | None = None,
    ) -> None:
        """Switch airplane mode, Wi-Fi and mobile data on or off until ``detach()``, see
        ``set_animations``; a switch left ``None`` stays as it is.

        These are the device's real switches (nothing is mocked): the app sees what it would see
        if a user flipped them, and turning Wi-Fi on says nothing about when it connects. Airplane
        mode is applied first, so ``set_network(airplane_mode=True, wifi=True)`` is airplane mode
        with Wi-Fi on. API 29+. A device reached over ADB on the network refuses Wi-Fi off or
        airplane mode on (``ServerError``, reason ``DEVICE_SETTING``): that would cut Tap off. Read
        back with ``info().airplane_mode``, ``wifi_enabled`` and ``mobile_data_enabled``.
        """
        switches = {"airplane_mode": airplane_mode, "wifi": wifi, "mobile_data": mobile_data}
        fields = {name: value for name, value in switches.items() if value is not None}
        if not fields:
            raise ValueError("set at least one of airplane_mode, wifi or mobile_data")
        self._condition("set_network", "SetNetwork", pb.SetNetworkRequest, **fields)

    def list_wifi_networks(self, *, saved: bool = False) -> str:
        """Return Android's latest nearby scan results or saved network table as text.

        Nearby results can be cached and can contain multiple access points with the same SSID.
        Requires Android 11+. The daemon queries the attached device through its configured ADB.
        """
        result = self._wifi_call("list_wifi_networks", self.client.device_stub.ListWifiNetworks,
                                 pb.ListWifiNetworksRequest, 0, saved=saved)
        return _wifi_table(result.networks)

    def scan_wifi(self, *, wait: bool = False, timeout: float = 30.0) -> str | None:
        """Request a Wi-Fi scan. With ``wait=True``, return the table of fresh access points.

        By default the request returns ``None`` immediately. A waiting scan raises ``WifiError``
        if Android reports no fresh access points within ``timeout`` seconds. Requires Android
        11+. The optional wait is between 0.001 and 120 seconds.
        """
        budget = _wifi_timeout_ms(timeout) if wait else None
        result = self._wifi_call("scan_wifi", self.client.device_stub.ScanWifi, pb.ScanWifiRequest,
                                 timeout if wait else 0, wait_timeout_ms=budget)
        return _wifi_table(result.networks) if result.HasField("networks") else None

    def connect_wifi(
        self, ssid: str, *, security: str | None = None, password: str | None = None,
        timeout: float = 30.0,
    ) -> None:
        """Request a connection to the exact SSID, then wait up to ``timeout`` seconds to verify it.

        Leave ``security`` unset to select a saved, visible network in Android Settings. Pass
        ``open``, ``owe``, ``wpa2`` or ``wpa3`` to join. WPA2 and WPA3 Personal require
        ``password``. Tap uses Android Settings on local emulators that deny the shell join.
        Joining can save or update a Wi-Fi profile.

        Requires Android 11+ and USB ADB or a local Android emulator on the daemon host. Android
        keeps its saved profiles after detach. If Tap enabled Wi-Fi to connect, detach restores
        the original Wi-Fi switch state. A failed or unverified switch raises ``WifiError``.
        """
        budget = _wifi_timeout_ms(timeout)
        self._wifi_call("connect_wifi", self.client.device_stub.ConnectWifi, pb.ConnectWifiRequest,
                        timeout + self.timeouts.lifecycle, ssid=ssid, security=security,
                        password=password, verification_timeout_ms=budget)

    def _wifi_call(self, operation: str, rpc, request_type, wait_timeout: float, **fields):
        self._ensure_usable(operation)
        request = request_type(client_connection_id=self.owner_connection.id,
                               attached_device_id=self.attached_device_id, **fields)
        try:
            with mapped_errors(self.serial):
                return rpc(request, timeout=wait_timeout + RPC_DEADLINE_SLACK)
        except ServerError as error:
            if error.reason is FailureReason.INVALID_ARGUMENT:
                raise ValueError(error.details) from error
            if error.reason in (FailureReason.DEVICE_SETTING, FailureReason.ADB_FAILED, FailureReason.ADB_TIMEOUT,
                                FailureReason.UNSUPPORTED_API, FailureReason.DRIVER_COMMAND):
                raise WifiError(error.details) from error
            raise

    def set_system_locales(self, locales: Sequence[str]) -> None:
        """Set the device's languages (Settings › Languages) until ``detach()``, see
        ``set_animations``: BCP-47 tags in preference order, 1 to 16 of them (``"fr-FR"``,
        ``"en"``).

        Every app that follows the system sees the change as a configuration change; an app with
        its own languages (``App.set_locales``) keeps them. Android has no shell command for
        this: the Tap driver app applies it as Settings' language picker does, and the result is
        read back (``ServerError``, reason ``DEVICE_SETTING``, when the device reports another
        list). Read back with ``info().system_locales``.
        """
        if isinstance(locales, str):
            raise TypeError("locales is a sequence of tags, e.g. ['fr-FR', 'en']")
        if not locales:
            raise ValueError("set at least one locale")
        self._condition("set_system_locales", "SetSystemLocales", pb.SetSystemLocalesRequest, locales=list(locales))

    def set_location(
        self,
        latitude: float,
        longitude: float,
        *,
        accuracy_m: float | None = None,
        altitude_m: float | None = None,
    ) -> None:
        """Mock the device location until ``detach()``.

        The gps and network providers (and fused, API 31+) report this fix, sent again every
        second so an app that starts listening later still gets one. ``latitude`` -90..90,
        ``longitude`` -180..180, ``accuracy_m`` in meters (> 0; ``None`` = 5), ``altitude_m`` in
        meters (``None`` = none). The Tap driver app becomes the device's mock-location app and,
        when location is off, location is turned on; both are restored on ``detach()``, which
        ends the mock. Calling it again moves the fix. Apps that read location through Google
        Play services see it as Play services relays the platform providers.
        """
        if not -90 <= latitude <= 90:
            raise ValueError(f"latitude must be -90 to 90, not {latitude}")
        if not -180 <= longitude <= 180:
            raise ValueError(f"longitude must be -180 to 180, not {longitude}")
        if accuracy_m is not None and not (math.isfinite(accuracy_m) and accuracy_m > 0):
            raise ValueError(f"accuracy_m must be a positive number of meters, not {accuracy_m}")
        if altitude_m is not None and not math.isfinite(altitude_m):
            raise ValueError(f"altitude_m must be finite, not {altitude_m}")
        fields = {"latitude": latitude, "longitude": longitude}
        if accuracy_m is not None:
            fields["accuracy_m"] = accuracy_m
        if altitude_m is not None:
            fields["altitude_m"] = altitude_m
        self._condition("set_location", "SetLocation", pb.SetLocationRequest, **fields)

    def set_stay_awake(self, enabled: bool) -> None:
        """Keep the screen on while the device is plugged in (USB, AC or wireless), or let it time
        out again, until ``detach()``: what Developer options › Stay awake sets. A device on ADB
        over USB is plugged in, so a long test does not find the screen off. Read back with
        ``DeviceInfo.stay_awake``."""
        self._condition("set_stay_awake", "SetStayAwake", pb.SetStayAwakeRequest, enabled=bool(enabled))

    def set_show_ime_with_hard_keyboard(self, enabled: bool) -> None:
        """Show the soft keyboard while a hardware keyboard is connected, or not, until
        ``detach()``: Settings › Physical keyboard › Show on-screen keyboard. Input methods that
        follow it hide the soft keyboard while a hardware keyboard is connected unless it is on (an
        emulator usually has one); Gboard on an API 34 emulator showed the keyboard either way.
        With no hardware keyboard it changes nothing. Read back with ``DeviceInfo.show_ime_with_hard_keyboard``."""
        self._condition("set_show_ime_with_hard_keyboard", "SetShowImeWithHardKeyboard", pb.SetShowImeWithHardKeyboardRequest, enabled=bool(enabled))

    def set_accessibility_display(
        self,
        *,
        high_contrast_text: bool | None = None,
        color_inversion: bool | None = None,
        bold_text: bool | None = None,
    ) -> None:
        """Turn the accessibility display settings on or off until ``detach()``; a ``None``
        setting is left as it is (``ValueError`` when all are ``None``). ``high_contrast_text``
        draws text with a black or white outline, ``color_inversion`` inverts the display's
        colors (screenshots stay uninverted: the inversion happens in the display pipeline), and
        ``bold_text`` makes the system font bold (API 31+, ``FailureReason.UNSUPPORTED_API`` below,
        before anything changes). The values are what Settings › Accessibility writes, read back
        (``FailureReason.DEVICE_SETTING`` when the device did not take one). Read back with
        ``DeviceInfo.high_contrast_text``, ``color_inversion`` and ``bold_text``."""
        fields = {
            name: bool(value)
            for name, value in (
                ("high_contrast_text", high_contrast_text),
                ("color_inversion", color_inversion),
                ("bold_text", bold_text),
            )
            if value is not None
        }
        if not fields:
            raise ValueError("set at least one of high_contrast_text, color_inversion, bold_text")
        self._condition(
            "set_accessibility_display", "SetAccessibilityDisplay", pb.SetAccessibilityDisplayRequest, **fields
        )

    def foreground_activity(self) -> ForegroundActivity | None:
        """The activity on top of the screen (the resumed one, the focused one in multi-window),
        or ``None`` when none is resumed: the keyguard is showing, or an activity is starting.
        Read on the host from ``dumpsys activity``; changes nothing. Use it to check that a deep
        link or a notification opened the right screen."""
        self._ensure_usable("foreground_activity")
        with mapped_errors(self.serial):
            response = self.client.device_stub.GetForegroundActivity(
                pb.GetForegroundActivityRequest(
                    client_connection_id=self.owner_connection.id,
                    attached_device_id=self.attached_device_id,
                ),
                timeout=self.timeouts.lifecycle + RPC_DEADLINE_SLACK,
            )
        return _proto.foreground_activity(response)

    def push_file(
        self, device_path: str, source: bytes | bytearray | memoryview | str | os.PathLike[str]
    ) -> None:
        """Copy a file to ``device_path`` on the device until ``detach()``.

        ``source`` is the content (``bytes``) or a file on *this* machine (``str`` /
        ``PathLike``), streamed in 1 MiB chunks; at most 512 MiB. ``device_path`` is absolute and
        normalised: ``/data/local/tmp/…``, or shared storage (``/sdcard/Download/…``) for an app
        with storage access to read. Its directory must exist. A file already there is refused
        (``ServerError``, reason ``DEVICE_FILE``) unless this device handle pushed it, so a test
        never overwrites the device's own files; the size is read back. The file is deleted on
        ``detach()``.
        """
        size, chunks = _file_source(source)
        header = pb.PushFileHeader(
            client_connection_id=self.owner_connection.id,
            attached_device_id=self.attached_device_id,
            device_path=device_path,
            size_bytes=size,
        )
        parts = _upload(pb.PushFileRequest(header=header), chunks, lambda c: pb.PushFileRequest(chunk=c))
        self._file_call("push_file", lambda: self.client.device_stub.PushFile(parts, timeout=FILE_DEADLINE))

    @overload
    def pull_file(self, device_path: str) -> bytes: ...

    @overload
    def pull_file(self, device_path: str, to: str | os.PathLike[str]) -> None: ...

    def pull_file(self, device_path: str, to: str | os.PathLike[str] | None = None) -> bytes | None:
        """The regular file at ``device_path`` on the device (at most 512 MiB): its bytes, or,
        with ``to``, written to that local file (replaced only once the whole file arrived)."""
        request = pb.PullFileRequest(
            client_connection_id=self.owner_connection.id,
            attached_device_id=self.attached_device_id,
            device_path=device_path,
        )

        def pull(write: Callable[[bytes], object]) -> None:
            expected, received = -1, 0
            for part in self.client.device_stub.PullFile(request, timeout=FILE_DEADLINE):
                if expected < 0:
                    expected = part.size_bytes
                received += len(part.chunk)
                write(part.chunk)
            if received != expected:
                raise TapError(f"pulled {received} of {expected} bytes of {device_path} from {self.serial}")

        if to is None:
            chunks: list[bytes] = []
            self._file_call("pull_file", lambda: pull(chunks.append))
            return b"".join(chunks)
        target = os.path.abspath(os.fspath(to))
        handle, partial = tempfile.mkstemp(prefix=os.path.basename(target), suffix=".part", dir=os.path.dirname(target))
        try:
            with os.fdopen(handle, "wb") as out:
                self._file_call("pull_file", lambda: pull(out.write))
            os.replace(partial, target)
        finally:
            if os.path.exists(partial):
                os.remove(partial)
        return None

    def add_media(
        self,
        source: bytes | bytearray | memoryview | str | os.PathLike[str],
        file_name: str | None = None,
    ) -> str:
        """Add a photo or video to the device's gallery until ``detach()``; return its device path.

        ``source`` is the content (``bytes``, which needs ``file_name``) or a local file
        (``file_name`` defaults to its name). ``file_name`` is letters, digits, ``.``, ``_``,
        ``-`` or spaces with a photo extension (jpg, jpeg, png, gif, webp, heic, heif, bmp) or a
        video one (mp4, 3gp, webm, mkv, mov): the file goes to ``/sdcard/Pictures/Tap/`` or
        ``/sdcard/Movies/Tap/`` and the media scanner indexes it, so gallery apps and photo
        pickers list it (read back). A name already there is refused (``ServerError``, reason
        ``DEVICE_FILE``) unless this device handle added it. Deleted, and dropped from the
        index, on ``detach()``; nothing else in the gallery is touched.
        """
        if file_name is None:
            if isinstance(source, (bytes, bytearray, memoryview)):
                raise TypeError("add_media of bytes needs a file_name")
            file_name = os.path.basename(os.fspath(source))
        size, chunks = _file_source(source)
        header = pb.AddMediaHeader(
            client_connection_id=self.owner_connection.id,
            attached_device_id=self.attached_device_id,
            file_name=file_name,
            size_bytes=size,
        )
        parts = _upload(pb.AddMediaRequest(header=header), chunks, lambda c: pb.AddMediaRequest(chunk=c))
        response = self._file_call("add_media", lambda: self.client.device_stub.AddMedia(parts, timeout=FILE_DEADLINE))
        return response.device_path

    def inject_microphone(
        self,
        audio: str | os.PathLike[str] | bytes | bytearray | memoryview | Iterable[bytes],
        *,
        preset: MicrophonePreset = MicrophonePreset.MIC,
    ) -> int:
        """Play ``audio`` to apps as if it reached the microphone; return the frames played.
        Experimental, Android 13+ (10+ with ``adb root``).

        ``audio`` is a 16-bit PCM WAV file on *this* machine (mono or stereo, any sample rate:
        converted to 48 kHz stereo as it is read, so a long file does not fill memory), raw 48 kHz
        stereo signed 16-bit little-endian PCM (``bytes``), or an iterable of such PCM chunks (4
        to 32768 bytes of whole 4-byte frames each) to stream live, for example from a speech
        synthesizer. There is no length limit; for a source you push to rather than pull from,
        use ``microphone()``.

        While it plays, an app recording with ``preset`` hears it instead of the microphone;
        before and after, the microphone. The call returns once every frame played (real time).
        A live iterable may pause as long as it likes: the device plays silence meanwhile.
        Raising from the iterable or ``detach()`` from another thread stops it at once. One at a
        time per device. ``ValueError`` for a WAV or PCM it cannot use, before anything is sent.

        Android may refuse it (``ServerError``, reason ``MICROPHONE_INJECTION``: the firmware
        refused the shell's audio policy), and an app may record with another preset or route,
        so assert on what the app recorded. ``UNSUPPORTED_API`` below Android 13.
        """
        if isinstance(audio, (str, os.PathLike)):
            pcm_chunks: Iterator[bytes] = _microphone.WavReader.open(audio).chunks()
        elif isinstance(audio, (bytes, bytearray, memoryview)):
            pcm_chunks = _microphone.chunks(audio)
        else:
            pcm_chunks = _microphone.checked(audio)
        source = _microphone.Source(pcm_chunks)
        parts = _upload(_microphone.header(self, preset), source, lambda c: pb.InjectMicrophoneRequest(pcm=c))
        try:
            response = self._file_call("inject_microphone", lambda: self.client.device_stub.InjectMicrophone(parts))
        except TapError:
            if source.failure is not None:
                raise source.failure from None
            raise
        return response.frames

    def microphone(self, preset: MicrophonePreset = MicrophonePreset.MIC) -> Microphone:
        """Open the microphone for live audio you push, for as long as you need; experimental,
        Android 13+ (10+ with ``adb root``). Use it as a context manager::

            with device.microphone(MicrophonePreset.VOICE_RECOGNITION) as mic:
                for pcm in synthesizer.stream("turn on the lights"):
                    mic.write(pcm)  # 48 kHz stereo PCM16LE, whole 4-byte frames
                think()  # silence plays meanwhile; the app still hears this input
                mic.write(more_pcm)
            print(mic.frames)

        Leaving the block normally waits until everything written has played and sets
        ``mic.frames``; an exception in the block, ``mic.abort()`` or ``detach()`` stops at
        once. ``write`` blocks while the device is behind real time. The same rules as
        ``inject_microphone`` otherwise: one at a time per device, the same failure reasons.
        """
        self._ensure_usable("microphone")
        return _microphone.Microphone(
            self.serial,
            lambda requests: self.client.device_stub.InjectMicrophone.future(requests),
            _microphone.header(self, preset),
            lambda: mapped_errors(self.serial),
        )

    def listen_audio(self, source: AudioSource = "output") -> AudioListener:
        """Listen to the device's audio live, for as long as you like: ``output`` (everything it
        plays, Android 11+), ``playback`` (apps' playback, Android 13+) or ``mic`` (Android 11+;
        while ``inject_microphone`` runs with ``MicrophonePreset.MIC`` it hears the injected
        audio). Returns once the capture runs, with ``listener.header``; iterate it for raw Opus
        packets, or save them with ``OggOpusWriter``::

            with device.listen_audio("output") as listener, OggOpusWriter("heard.opus", listener.header) as ogg:
                app.element(res("play")).tap()
                for packet in listener:
                    ogg.write(packet)
                    if packet.seq >= 250:  # five seconds of 20 ms packets
                        break

        Needs the server's scrcpy server (``tap start --scrcpy-server``). The server shares one
        capture per device and source between every listener and this device's recording, so
        it runs alongside ``start_recording`` and ``inject_microphone``. A listener that reads
        too slowly loses packets, counted in ``packet.dropped_before`` and ``listener.dropped``;
        nothing buffers without bound. Detach ends it with ``ServerError``
        (``FailureReason.UNKNOWN_ATTACHED_DEVICE``).
        """
        request = _audio.request(
            {"client_connection_id": self.owner_connection.id, "attached_device_id": self.attached_device_id}, source,
        )
        self._ensure_usable("listen_audio")
        with mapped_errors(self.serial):
            call = self.client.device_stub.ListenAudio(request)
        return AudioListener(call, self.serial, lambda: mapped_errors(self.serial))

    def _file_call(self, operation: str, call: Callable[[], _T]) -> _T:
        self._ensure_usable(operation)
        with mapped_errors(self.serial):
            return call()

    def _emulator(self, rpc: str, request_type, **fields):
        request = request_type(
            client_connection_id=self.owner_connection.id,
            attached_device_id=self.attached_device_id,
            **fields,
        )
        return self._file_call(rpc, lambda: getattr(self.client.device_stub, rpc)(
            request, timeout=self.timeouts.lifecycle + RPC_DEADLINE_SLACK,
        ))

    def get_emulator_network(self) -> EmulatorNetwork:
        """Read emulator Ethernet/cellular shaping settings."""
        return self._emulator_network("GetEmulatorNetwork", pb.GetEmulatorNetworkRequest)

    def set_emulator_network_speed(self, upload_bps: int, download_bps: int) -> EmulatorNetwork:
        """Set emulator rates in bits/s. Two zeros remove the cap."""
        return self._emulator_network(
            "SetEmulatorNetworkSpeed", pb.SetEmulatorNetworkSpeedRequest,
            upload_bps=upload_bps, download_bps=download_bps,
        )

    def set_emulator_network_latency(self, min_ms: int, max_ms: int) -> EmulatorNetwork:
        """Set the added latency range in milliseconds. Equal bounds set a fixed delay."""
        return self._emulator_network(
            "SetEmulatorNetworkLatency", pb.SetEmulatorNetworkLatencyRequest, min_ms=min_ms, max_ms=max_ms,
        )

    def _emulator_network(self, rpc: str, request_type, **fields) -> EmulatorNetwork:
        result = self._emulator(rpc, request_type, **fields).network
        return EmulatorNetwork(result.upload_bps, result.download_bps, result.min_latency_ms, result.max_latency_ms)

    def set_emulator_camera_image(
        self, slot: EmulatorPosterSlot, png: bytes, *, default_baseline: bool,
    ) -> None:
        """Set a VirtualScene poster on a caller-owned AVD. Confirm its default baseline."""
        self._emulator(
            "SetEmulatorCameraImage", pb.SetEmulatorCameraImageRequest,
            slot=pb.EmulatorPosterSlot.Value(f"EMULATOR_POSTER_SLOT_{EmulatorPosterSlot(slot).value}"),
            png=png, default_baseline=default_baseline,
        )

    def clear_emulator_camera_image(self, slot: EmulatorPosterSlot) -> None:
        """Restore the default for a VirtualScene slot used by this attachment."""
        self._emulator(
            "ClearEmulatorCameraImage", pb.ClearEmulatorCameraImageRequest,
            slot=pb.EmulatorPosterSlot.Value(f"EMULATOR_POSTER_SLOT_{EmulatorPosterSlot(slot).value}"),
        )

    def emulator_action(
        self, kind: EmulatorAction, *, sensor: str = "", axes: Sequence[float] = (),
        capacity_percent: int | None = None, ac_connected: bool | None = None,
        fingerprint_id: int = 0, phone_number: str = "", message: str = "", posture_id: int = 0,
    ) -> str:
        """Run a named emulator control and return its console output."""
        return self._emulator(
            "EmulatorAction", pb.EmulatorActionRequest,
            kind=pb.EmulatorActionKind.Value(f"EMULATOR_ACTION_KIND_{EmulatorAction(kind).value}"),
            sensor=sensor, axes=axes, capacity_percent=capacity_percent, ac_connected=ac_connected,
            fingerprint_id=fingerprint_id, phone_number=phone_number, message=message, posture_id=posture_id,
        ).output

    def _condition(self, operation: str, rpc: str, request_type, **fields) -> None:
        self._ensure_usable(operation)
        request = request_type(
            client_connection_id=self.owner_connection.id,
            attached_device_id=self.attached_device_id,
            **fields,
        )
        with mapped_errors(self.serial):
            getattr(self.client.device_stub, rpc)(
                request, timeout=self.timeouts.lifecycle + RPC_DEADLINE_SLACK
            )

    def toast_history(self, after_sequence: int = 0, *, stream_id: str = "") -> ToastHistory:
        """Read retained toasts immediately, oldest first, without consuming them.

        The driver keeps its last 128 observations while this session's listener lives, even
        between commands. Pass the previous result's ``next_sequence`` and ``stream_id`` for
        an incremental read. ``gap``/``reset`` explicitly report eviction or a lost stream.
        Release/reuse and driver restart clear history. This never changes snapshot refs.
        """
        if isinstance(after_sequence, bool) or not isinstance(after_sequence, int) or not 0 <= after_sequence <= 2**63 - 1:
            raise ValueError("after_sequence must be a nonnegative int64")
        if not isinstance(stream_id, str) or len(stream_id) > 128:
            raise ValueError("stream_id must be a string of at most 128 characters")
        result = self._execute(self.timeouts.action, read_toast_history=pb.ReadToastHistory(
            after_sequence=after_sequence, stream_id=stream_id,
        ))
        if result.HasField("error"):
            raise CommandError._from_result(result, "read_toast_history", self.serial, None)
        if not result.HasField("toast_history"):
            raise TapError("Driver returned no toast history")
        history = result.toast_history
        return ToastHistory(
            history.stream_id,
            tuple(ToastEvent(e.sequence, e.at_epoch_ms, _proto.toast(e.toast), e.text_truncated) for e in history.events),
            history.next_sequence, history.oldest_sequence, history.gap, history.reset,
        )

    def await_toast(
        self,
        text: str | None = None,
        mode: MatchMode = MatchMode.EXACT,
        *,
        ignore_case: bool = False,
        package_name: str | None = None,
        timeout: float | None = None,
    ) -> Toast:
        """Wait for a toast and return it: one shown in the last 3.5 s (the longest a toast stays
        up) or arriving within ``timeout`` (default ``timeouts.wait``).

        ``text`` matches with ``mode``, in any case with ``ignore_case`` (any text when ``None``); a
        toast from any package counts unless ``package_name`` names one (``App.await_toast`` passes its own). Not consuming: the
        same toast can satisfy two calls in a row. Raises ``WaitTimeoutError`` (reason ``NO_TOAST``)
        when none matches.
        """
        timeout = self.timeouts.wait if timeout is None else timeout
        request = pb.AwaitToast()
        if text is not None:
            request.text = text
            request.mode = _proto.match_mode(mode)
            request.ignore_case = ignore_case
        if package_name is not None:
            request.package_name = package_name
        result = self._execute(timeout, await_toast=request)
        if result.HasField("error"):
            if result.error.code != pb.ERR_WAIT_TIMEOUT:
                raise CommandError._from_result(result, "await_toast", self.serial, None)
            what = "a toast" if text is None else f"a toast {text!r}"
            origin = "" if package_name is None else f" from {package_name}"
            raise WaitTimeoutError._from_result(result, what + origin, self.serial)
        return _proto.toast(result.toast)

    def await_notification(
        self,
        title: str | None = None,
        text: str | None = None,
        mode: MatchMode = MatchMode.EXACT,
        *,
        ignore_case: bool = False,
        package_name: str | None = None,
        timeout: float | None = None,
    ) -> Notification:
        """Wait until a matching notification is active (one already posted counts) and return
        the newest, within ``timeout`` (default ``timeouts.wait``).

        ``title`` and ``text`` match with ``mode``, in any case with ``ignore_case`` (any when
        ``None``); ``package_name`` narrows it to one app's notifications (``App.await_notification`` passes its own). Notifications are
        read as data from a notification listener in the Tap driver app, not from the shade, so
        nothing opens on screen; the server gives the driver notification access for the session
        (taken back on ``detach()``). Group summaries are left out. Raises ``WaitTimeoutError``
        (reason ``NO_NOTIFICATION``) when none matches.
        """
        timeout = self.timeouts.wait if timeout is None else timeout
        match = _notification_match(title, text, mode, package_name, ignore_case)
        result = self._execute(timeout, await_notification=pb.AwaitNotification(match=match))
        if result.HasField("error"):
            if result.error.code != pb.ERR_WAIT_TIMEOUT:
                raise CommandError._from_result(result, "await_notification", self.serial, None)
            fields = [f"{name} {value!r}" for name, value in (("title", title), ("text", text)) if value is not None]
            what = "a notification" + (f" with {' and '.join(fields)}" if fields else "")
            origin = "" if package_name is None else f" from {package_name}"
            raise WaitTimeoutError._from_result(result, what + origin, self.serial)
        return _proto.notification(result.notification)

    def notifications(self, timeout: float | None = None) -> list[Notification]:
        """The active notifications, newest first (group summaries left out), as
        ``await_notification`` reads them."""
        result = self._execute_or_raise(timeout, list_notifications=pb.ListNotifications())
        return [_proto.notification(n) for n in result.notifications.notifications]

    def open_notification(
        self,
        title: str | None = None,
        text: str | None = None,
        mode: MatchMode = MatchMode.EXACT,
        *,
        ignore_case: bool = False,
        package_name: str | None = None,
        action: str | None = None,
        timeout: float | None = None,
    ) -> None:
        """Open the one active notification that matches (as for ``await_notification``) as a tap
        on it in the shade does: send its content intent and, when it auto-cancels, remove it.

        With ``action``, press its action button with exactly that title instead; the notification
        stays. No match or several matches raise ``CommandError`` (``NOT_FOUND`` / ``AMBIGUOUS``),
        and a notification that opens nothing or has no such action ``ACTION_REJECTED``
        (``ACTION_NOT_OFFERED``), before anything is sent. What the app does then is for the test
        to assert (an activity, say: ``foreground_activity()``).
        """
        request = pb.OpenNotification(match=_notification_match(title, text, mode, package_name, ignore_case))
        if action is not None:
            request.action = action
        self._execute_or_raise(timeout, open_notification=request)

    def dismiss_notification(
        self,
        title: str | None = None,
        text: str | None = None,
        mode: MatchMode = MatchMode.EXACT,
        *,
        ignore_case: bool = False,
        package_name: str | None = None,
        timeout: float | None = None,
    ) -> None:
        """Dismiss the one active notification that matches (as for ``await_notification``) as a
        swipe does. No match or several matches raise ``CommandError`` (``NOT_FOUND`` /
        ``AMBIGUOUS``), and an ongoing notification ``ACTION_REJECTED`` (``NOT_CLEARABLE``),
        before anything changes."""
        match = _notification_match(title, text, mode, package_name, ignore_case)
        self._execute_or_raise(timeout, dismiss_notification=pb.DismissNotification(match=match))

    def type_text(
        self, value: str, timeout: float | None = None, *, sensitive: bool = False
    ) -> None:
        """Type ``value`` as real key events into whatever has input focus now.

        No target and no click (``Element.type_text`` taps first). Unsupported characters are
        rejected before any input with ``INVALID_REQUEST``/``UNSUPPORTED_CHARACTERS``; otherwise
        it reports whether every key event was accepted. Where the characters landed is for the
        test to assert. With ``sensitive=True`` (a password, a token) the server logs the call
        without ``value``.
        """
        self._execute_or_raise(timeout, type_text=pb.TypeText(text=value, sensitive=sensitive))

    def screenshot(
        self, timeout: float | None = None, *, element: Selector | None = None, include_snapshot: bool = False,
    ) -> Screenshot:
        """A PNG ``Screenshot`` of the screen, with its size. The server verifies the bytes
        against the driver's checksum and the client checks the returned sha256 again. Keep it
        with ``Screenshot.save(path)`` or use ``Screenshot.bytes`` directly.

        Pass ``element`` to crop to a selector's visible rectangle, or ``include_snapshot`` to
        obtain the full PNG and its paired ref snapshot. These options are mutually exclusive and
        return ``Screenshot.geometry`` in current-orientation display pixels."""
        self._ensure_usable("screenshot")
        request = pb.ScreenshotRequest(
            client_connection_id=self.owner_connection.id,
            attached_device_id=self.attached_device_id,
            timeout_ms=int(_or(timeout, self.timeouts.lifecycle) * 1000),
            element=element.to_proto() if element is not None else None,
            include_snapshot=include_snapshot,
        )
        with mapped_errors(self.serial):
            response = self.client.device_stub.Screenshot(
                request, timeout=request.timeout_ms / 1000 + RPC_DEADLINE_SLACK
            )
        return _proto.screenshot(response, self.serial, request)

    def start_performance_capture(
        self,
        package_name: str,
        *,
        frames: bool = True,
        frame_interval: float = 0.5,
        memory_interval: float | None = None,
        process_interval: float | None = None,
        max_seconds: int = 600,
    ) -> None:
        """Start sampling how ``package_name`` performs on this device, read-only and with nothing
        changed in the app: per-frame render timings when ``frames`` (``dumpsys gfxinfo
        framestats``, read every ``frame_interval`` seconds), ``dumpsys meminfo`` every
        ``memory_interval`` seconds and ``/proc`` CPU time, threads and RSS every
        ``process_interval`` seconds (``None`` = not sampled). The package's process is followed
        across restarts. Sampling ends by itself after ``max_seconds``; collect it with
        ``stop_performance_capture``. One capture per attached device at a time; detaching
        discards an unfinished one.

        Frames cover what the app draws with Android's renderer (Views, Compose), not SurfaceView,
        GL or Vulkan content. A meminfo dump makes the app's own process walk its memory: keep
        ``memory_interval`` long. Budgets and verdicts are the caller's."""
        self._ensure_usable("start_performance_capture")
        if not (frames or memory_interval is not None or process_interval is not None):
            raise ValueError("sample frames, memory or process")
        if not 0.1 <= frame_interval <= 2:
            raise ValueError("frame_interval must be 0.1 to 2 seconds")
        if memory_interval is not None and not 0.25 <= memory_interval <= 60:
            raise ValueError("memory_interval must be 0.25 to 60 seconds")
        if process_interval is not None and not 0.05 <= process_interval <= 60:
            raise ValueError("process_interval must be 0.05 to 60 seconds")
        if not 1 <= max_seconds <= 3600:
            raise ValueError("max_seconds must be 1 to 3600")
        with mapped_errors(self.serial):
            self.client.device_stub.StartPerformanceCapture(
                pb.StartPerformanceCaptureRequest(
                    client_connection_id=self.owner_connection.id,
                    attached_device_id=self.attached_device_id,
                    package_name=package_name,
                    frames=frames,
                    frame_interval_ms=round(frame_interval * 1000),
                    memory_interval_ms=round(memory_interval * 1000) if memory_interval is not None else 0,
                    process_interval_ms=round(process_interval * 1000) if process_interval is not None else 0,
                    max_seconds=max_seconds,
                ),
                timeout=60,
            )

    def stop_performance_capture(self) -> PerformanceCapture:
        """End the running performance capture after one last frame read and return everything it
        collected. Raises when no capture is running on this attachment."""
        self._ensure_usable("stop_performance_capture")
        with mapped_errors(self.serial):
            response = self.client.device_stub.StopPerformanceCapture(
                pb.StopPerformanceCaptureRequest(
                    client_connection_id=self.owner_connection.id,
                    attached_device_id=self.attached_device_id,
                ),
                timeout=60,
            )
        return PerformanceCapture._from_proto(response.capture)

    def start_system_trace(
        self,
        *,
        app_packages: Sequence[str] = (),
        categories: Sequence[str] = (),
        buffer_size_kb: int = 32768,
        max_seconds: int = 60,
        native_heap_packages: Sequence[str] = (),
        native_heap_sampling_bytes: int = 4096,
        java_heap_packages: Sequence[str] = (),
        config_text: str | None = None,
    ) -> str:
        """Start a Perfetto system trace of the whole device (Android 10+) and return the config
        perfetto runs, in text format. Collect it with ``stop_system_trace``.

        By default Tap's config: CPU scheduling and frequency, Android's trace sections in
        ``categories`` (empty: am, wm, gfx, view, input, dalvik, binder_driver, res), process
        names, the frame timeline on Android 12+, and the app trace sections (``android.os.Trace``)
        of ``app_packages``, in a ring buffer of ``buffer_size_kb`` (it keeps the end of a long
        trace); perfetto ends the trace by itself after ``max_seconds``. ``config_text`` replaces
        all of that with a Perfetto ``TraceConfig`` in text format, passed to ``perfetto --txt``
        unchanged; it must set a top-level ``duration_ms`` (at most one hour) so the trace ends
        on the device even if the server is lost.

        Heap profiles of apps, in the same trace (a profileable or debuggable app on user builds):
        ``native_heap_packages`` are sampled by heapprofd (native malloc, Android 10+, about one
        sample per ``native_heap_sampling_bytes`` allocated; the profile of what was allocated and
        not freed is written as the trace ends, and an app Android will not profile gets an empty
        one), and ``java_heap_packages`` get a Java heap graph (every object, its class, size and
        references, Android 11+) taken as the trace starts. Open them in ui.perfetto.dev.

        On Android 10, where Perfetto's tracing service may be off, the server turns it on
        (``persist.traced.enable``) and restores it at detach. One trace per attached device at a
        time; detaching drops an unfinished one. Nothing in the app changes."""
        self._ensure_usable("start_system_trace")
        if config_text is not None:
            if (
                app_packages or categories or buffer_size_kb != 32768 or max_seconds != 60
                or native_heap_packages or java_heap_packages or native_heap_sampling_bytes != 4096
            ):
                raise ValueError("config_text replaces the built-in config's options")
            request = pb.StartSystemTraceRequest(config_text=config_text)
        else:
            if any(isinstance(names, str) for names in (app_packages, categories, native_heap_packages, java_heap_packages)):
                raise TypeError("app_packages, categories and the heap packages are sequences of names")
            if not 1 <= native_heap_sampling_bytes <= 16777216:
                raise ValueError("native_heap_sampling_bytes must be 1 to 16777216")
            if not 1024 <= buffer_size_kb <= 524288:
                raise ValueError("buffer_size_kb must be 1024 to 524288")
            if not 1 <= max_seconds <= 3600:
                raise ValueError("max_seconds must be 1 to 3600")
            request = pb.StartSystemTraceRequest(
                built_in=pb.BuiltInTraceConfig(
                    app_packages=list(app_packages),
                    atrace_categories=list(categories),
                    buffer_size_kb=buffer_size_kb,
                    max_seconds=max_seconds,
                    native_heap_packages=list(native_heap_packages),
                    native_heap_sampling_bytes=native_heap_sampling_bytes,
                    java_heap_packages=list(java_heap_packages),
                )
            )
        request.client_connection_id = self.owner_connection.id
        request.attached_device_id = self.attached_device_id
        with mapped_errors(self.serial):
            return self.client.device_stub.StartSystemTrace(request, timeout=60).config_text

    def stop_system_trace(self, to: str | os.PathLike[str]) -> SystemTrace:
        """End the running system trace, wait for perfetto to write it and save it to ``to``
        (replaced only once the checksum matches). Raises when no trace is running on this
        attachment."""
        self._ensure_usable("stop_system_trace")
        target = pathlib.Path(to).absolute()
        target.parent.mkdir(parents=True, exist_ok=True)
        stream = tempfile.NamedTemporaryFile(dir=target.parent, prefix=".tap-trace-", delete=False)
        partial = pathlib.Path(stream.name)
        request = pb.StopSystemTraceRequest(
            client_connection_id=self.owner_connection.id,
            attached_device_id=self.attached_device_id,
        )
        try:
            digest = hashlib.sha256()
            result = None
            with stream, mapped_errors(self.serial):
                parts = self.client.device_stub.StopSystemTrace(request)
                try:
                    for part in parts:
                        if result is not None:
                            raise TapError(f"unexpected data after the system trace checksum for {self.serial}")
                        if part.HasField("result"):
                            result = part.result
                        else:
                            digest.update(part.chunk)
                            stream.write(part.chunk)
                finally:
                    parts.cancel()
            if result is None or digest.hexdigest() != result.sha256:
                raise TapError(f"system trace of {self.serial} failed its checksum")
            os.replace(partial, target)
        finally:
            partial.unlink(missing_ok=True)
        return SystemTrace._from_proto(result, target)

    def dump_heap(
        self, package_name: str, to: str | os.PathLike[str], *, collect_garbage: bool = False
    ) -> HeapDump:
        """Dump the Java heap of ``package_name``'s main process (``am dumpheap``, Android 10+)
        and save it to ``to`` (replaced only once the checksum matches). Android dumps only a
        debuggable app, or any app on a debuggable (userdebug or eng) build; otherwise this
        raises. The app pauses while the dump is written, which can take seconds.
        ``collect_garbage`` runs a collection first, so the dump holds only reachable objects."""
        self._ensure_usable("dump_heap")
        target = pathlib.Path(to).absolute()
        target.parent.mkdir(parents=True, exist_ok=True)
        stream = tempfile.NamedTemporaryFile(dir=target.parent, prefix=".tap-heap-", delete=False)
        partial = pathlib.Path(stream.name)
        request = pb.DumpHeapRequest(
            client_connection_id=self.owner_connection.id,
            attached_device_id=self.attached_device_id,
            package_name=package_name,
            collect_garbage=collect_garbage,
        )
        try:
            digest = hashlib.sha256()
            result = None
            with stream, mapped_errors(self.serial):
                parts = self.client.device_stub.DumpHeap(request)
                try:
                    for part in parts:
                        if result is not None:
                            raise TapError(f"unexpected data after the heap dump checksum for {self.serial}")
                        if part.HasField("result"):
                            result = part.result
                        else:
                            digest.update(part.chunk)
                            stream.write(part.chunk)
                finally:
                    parts.cancel()
            if result is None or digest.hexdigest() != result.sha256:
                raise TapError(f"heap dump of {package_name} on {self.serial} failed its checksum")
            os.replace(partial, target)
        finally:
            partial.unlink(missing_ok=True)
        return HeapDump._from_proto(result, target)

    @contextmanager
    def system_trace(
        self,
        to: str | os.PathLike[str],
        *,
        app_packages: Sequence[str] = (),
        categories: Sequence[str] = (),
        buffer_size_kb: int = 32768,
        max_seconds: int = 60,
        native_heap_packages: Sequence[str] = (),
        native_heap_sampling_bytes: int = 4096,
        java_heap_packages: Sequence[str] = (),
        config_text: str | None = None,
    ) -> Iterator[SystemTraceRun]:
        """Record a system trace (``start_system_trace`` with the same options) while the
        ``with`` block runs and save it to ``to``; the yielded run's ``trace`` is set when the
        block ends. The trace is stopped and saved even when the block raises; then the block's
        exception propagates::

            with device.system_trace("scroll.perfetto-trace", app_packages=[app.package_name]) as run:
                screen.element(text("Feed")).swipe("up")
            print(run.trace.path, run.trace.size_bytes)
        """
        self.start_system_trace(
            app_packages=app_packages, categories=categories, buffer_size_kb=buffer_size_kb,
            max_seconds=max_seconds, native_heap_packages=native_heap_packages,
            native_heap_sampling_bytes=native_heap_sampling_bytes, java_heap_packages=java_heap_packages,
            config_text=config_text,
        )
        run = SystemTraceRun()
        try:
            yield run
        except BaseException:
            try:
                run.trace = self.stop_system_trace(to)
            except Exception:  # the block's failure is the one to report
                pass
            raise
        run.trace = self.stop_system_trace(to)

    _CALL_GRAPHS = {
        "dwarf": pb.CpuSamplingConfig.CALL_GRAPH_DWARF,
        "frame_pointer": pb.CpuSamplingConfig.CALL_GRAPH_FRAME_POINTER,
        "none": pb.CpuSamplingConfig.CALL_GRAPH_NONE,
    }

    def start_cpu_profile(
        self,
        package_name: str,
        *,
        frequency_hz: int = 1000,
        event: str = "cpu-clock",
        call_graph: Literal["dwarf", "frame_pointer", "none"] = "dwarf",
        max_seconds: int = 60,
    ) -> None:
        """Start sampling ``package_name``'s CPU with simpleperf (``simpleperf record --app``,
        Android 10+): the native and Java call stacks of its threads, ``frequency_hz`` samples per
        second of ``event`` (``cpu-clock``: time on a CPU, works on emulators; ``cpu-cycles``
        needs hardware counters), unwound with debug info (``dwarf``), frame pointers
        (``frame_pointer``: cheaper, reliable only for arm64 code built with them) or not at all
        (``none``). Processes the app starts meanwhile are included. simpleperf ends by itself
        after ``max_seconds``. Collect it with ``stop_app_profile``.

        Android profiles only a profileable (``<profileable android:shell="true"/>``) or
        debuggable app on user builds; any other is refused. One app profile per attached device
        at a time; detaching drops an unfinished one. Nothing in the app changes."""
        self._ensure_usable("start_cpu_profile")
        if not 1 <= frequency_hz <= 20000:
            raise ValueError("frequency_hz must be 1 to 20000")
        if not 1 <= max_seconds <= 3600:
            raise ValueError("max_seconds must be 1 to 3600")
        if call_graph not in self._CALL_GRAPHS:
            raise ValueError("call_graph must be dwarf, frame_pointer or none")
        self._start_app_profile(
            pb.StartAppProfileRequest(
                package_name=package_name,
                cpu_sampling=pb.CpuSamplingConfig(
                    frequency_hz=frequency_hz,
                    event=event,
                    call_graph=self._CALL_GRAPHS[call_graph],
                    max_seconds=max_seconds,
                ),
            )
        )

    def start_method_trace(
        self, package_name: str, *, sampling_interval_us: int = 1000, every_call: bool = False
    ) -> int:
        """Start ART's method tracer in ``package_name``'s main process (``am profile start``,
        Android 10+) and return the traced pid: its Java and Kotlin call stacks every
        ``sampling_interval_us``, or with ``every_call`` every method entry and exit (exact
        counts, but the app runs many times slower). The process must be running; ART writes the
        trace when ``stop_app_profile`` stops it, so a process that ends first leaves none. Same
        app and attachment rules as ``start_cpu_profile``."""
        self._ensure_usable("start_method_trace")
        if not 100 <= sampling_interval_us <= 1_000_000:
            raise ValueError("sampling_interval_us must be 100 to 1000000")
        return self._start_app_profile(
            pb.StartAppProfileRequest(
                package_name=package_name,
                method_trace=pb.MethodTraceConfig(sampling_interval_us=sampling_interval_us, every_call=every_call),
            )
        ).pid

    def _start_app_profile(self, request: pb.StartAppProfileRequest) -> pb.StartAppProfileResponse:
        request.client_connection_id = self.owner_connection.id
        request.attached_device_id = self.attached_device_id
        with mapped_errors(self.serial):
            return self.client.device_stub.StartAppProfile(request, timeout=60)

    def stop_app_profile(self, to: str | os.PathLike[str]) -> AppProfile:
        """End the running app profile (``start_cpu_profile`` or ``start_method_trace``), wait
        for it to be written and save it to ``to`` (replaced only once the checksum matches).
        Raises when no profile is running on this attachment."""
        self._ensure_usable("stop_app_profile")
        target = pathlib.Path(to).absolute()
        target.parent.mkdir(parents=True, exist_ok=True)
        stream = tempfile.NamedTemporaryFile(dir=target.parent, prefix=".tap-profile-", delete=False)
        partial = pathlib.Path(stream.name)
        request = pb.StopAppProfileRequest(
            client_connection_id=self.owner_connection.id,
            attached_device_id=self.attached_device_id,
        )
        try:
            digest = hashlib.sha256()
            result = None
            with stream, mapped_errors(self.serial):
                parts = self.client.device_stub.StopAppProfile(request)
                try:
                    for part in parts:
                        if result is not None:
                            raise TapError(f"unexpected data after the app profile checksum for {self.serial}")
                        if part.HasField("result"):
                            result = part.result
                        else:
                            digest.update(part.chunk)
                            stream.write(part.chunk)
                finally:
                    parts.cancel()
            if result is None or digest.hexdigest() != result.sha256:
                raise TapError(f"app profile on {self.serial} failed its checksum")
            os.replace(partial, target)
        finally:
            partial.unlink(missing_ok=True)
        return AppProfile._from_proto(result, target)

    @contextmanager
    def cpu_profile(
        self,
        package_name: str,
        to: str | os.PathLike[str],
        *,
        frequency_hz: int = 1000,
        event: str = "cpu-clock",
        call_graph: Literal["dwarf", "frame_pointer", "none"] = "dwarf",
        max_seconds: int = 60,
    ) -> Iterator[AppProfileRun]:
        """Sample ``package_name``'s CPU (``start_cpu_profile`` with the same options) while the
        ``with`` block runs and save the profile to ``to``; the yielded run's ``profile`` is set
        when the block ends. The profile is stopped and saved even when the block raises; then
        the block's exception propagates::

            with device.cpu_profile(app.package_name, "build/feed.perf.data") as run:
                screen.element(text("Feed")).swipe("up")
            print(run.profile.path, run.profile.profiler_output)
        """
        self.start_cpu_profile(
            package_name, frequency_hz=frequency_hz, event=event, call_graph=call_graph, max_seconds=max_seconds
        )
        yield from self._profiled(to)

    @contextmanager
    def method_trace(
        self,
        package_name: str,
        to: str | os.PathLike[str],
        *,
        sampling_interval_us: int = 1000,
        every_call: bool = False,
    ) -> Iterator[AppProfileRun]:
        """Trace ``package_name``'s methods (``start_method_trace`` with the same options) while
        the ``with`` block runs and save the trace to ``to``, like ``cpu_profile``."""
        self.start_method_trace(package_name, sampling_interval_us=sampling_interval_us, every_call=every_call)
        yield from self._profiled(to)

    def _profiled(self, to: str | os.PathLike[str]) -> Iterator[AppProfileRun]:
        run = AppProfileRun()
        try:
            yield run
        except BaseException:
            try:
                run.profile = self.stop_app_profile(to)
            except Exception:  # the block's failure is the one to report
                pass
            raise
        run.profile = self.stop_app_profile(to)

    def start_recording(
        self, *, video: bool = True, audio_source: str | None = None,
        max_seconds: int | None = None, max_size: int | None = None,
    ) -> None:
        """Begin recording this device through scrcpy on the server host.

        On a server started with ``--scrcpy-server JAR``, video joins the server's shared
        capture of the device, the server writes one MP4 (with audio, if asked) and this returns
        once the first frame is recorded and the audio is running, so every later action is
        recorded. Otherwise the server runs ``tap start --scrcpy PATH`` (default ``scrcpy`` on
        its ``PATH``); then capture begins shortly after this returns, a capture the device
        refuses is reported by ``stop_recording``, both tracks are Matroska and audio only is
        Opus. Defaults to silent H.264 video. Set ``audio_source`` to ``output`` (Android 11+,
        mutes device playback), ``playback`` (Android 13+, retains local audio but apps may
        opt out) or ``mic`` (the ``MIC`` capture preset: while ``inject_microphone`` or
        ``microphone`` plays with ``MicrophonePreset.MIC`` it records the injected audio, what an
        app recording the microphone hears; inject with another preset to keep recording the real
        microphone); ``video=False`` records audio only. Video and audio record until stopped
        unless ``max_seconds`` is set; there is no other duration limit. ``max_size`` limits the
        video's long edge in pixels (default 1024, or 0 for native resolution). One recording per
        attached device, alongside an injection if one runs; detach discards an unfinished one.
        """
        self._ensure_usable("start_recording")
        if (not video and audio_source is None) or (audio_source is not None and audio_source not in ("output", "playback", "mic")):
            raise ValueError("select video or an audio_source of output/playback/mic")
        if max_seconds is not None and not 1 <= max_seconds <= 2**31 - 1:
            raise ValueError("max_seconds must be 1..2147483647")
        if max_size is not None and (not video or not 0 <= max_size <= 2**31 - 1):
            raise ValueError("max_size must be a nonnegative 32-bit integer and requires video")
        with mapped_errors(self.serial):
            self.client.device_stub.StartRecording(
                pb.StartRecordingRequest(
                    client_connection_id=self.owner_connection.id,
                    attached_device_id=self.attached_device_id,
                    video=video,
                    audio_source=audio_source or "",
                    max_seconds=max_seconds or 0,
                    max_size=max_size,
                ), timeout=30,
            )

    @overload
    def stop_recording(self) -> Recording: ...

    @overload
    def stop_recording(self, to: str | os.PathLike[str]) -> str: ...

    def stop_recording(self, to: str | os.PathLike[str] | None = None) -> Recording | str:
        """Stop and verify the recording. With ``to``, stream it to a local file and return its
        format (``mp4``, ``mkv`` or ``opus``). The destination is replaced only after verification.
        Without ``to``, return a ``Recording`` containing the bytes in memory.
        """
        self._ensure_usable("stop_recording")
        if to is None:
            chunks: list[bytes] = []
            info = self._download_recording(chunks.append)
            return Recording(b"".join(chunks), info.format, info)
        return self.stop_recording_with_info(to).format

    def stop_recording_with_info(self, to: str | os.PathLike[str]) -> RecordingInfo:
        """Stream verified media to a file and return its checksum and available clock anchors."""
        self._ensure_usable("stop_recording")
        target = pathlib.Path(to).absolute()
        target.parent.mkdir(parents=True, exist_ok=True)
        stream = tempfile.NamedTemporaryFile(dir=target.parent, delete=False)
        partial = pathlib.Path(stream.name)
        try:
            with stream:
                info = self._download_recording(stream.write)
            os.replace(partial, target)
        finally:
            partial.unlink(missing_ok=True)
        return info

    def _download_recording(self, write: Callable[[bytes], object]) -> RecordingInfo:
        request = pb.StopRecordingStreamRequest(
            client_connection_id=self.owner_connection.id,
            attached_device_id=self.attached_device_id,
        )
        digest = hashlib.sha256()
        result = None
        with mapped_errors(self.serial):
            parts = self.client.device_stub.StopRecordingStream(request)
            try:
                for part in parts:
                    if result is not None:
                        raise TapError(f"unexpected data after recording checksum for {self.serial}")
                    if part.HasField("result"):
                        result = part.result
                    else:
                        digest.update(part.chunk)
                        write(part.chunk)
            finally:
                parts.cancel()
        if result is None or digest.hexdigest() != result.sha256:
            raise TapError(f"recording of {self.serial} failed its checksum")
        if result.format not in ("mp4", "mkv", "opus"):
            raise TapError(f"unknown recording format: {result.format}")
        return _proto.recording_info(result)

    def dump_hierarchy(self, timeout: float | None = None) -> Hierarchy:
        """The diagnostic accessibility ``Hierarchy``. Never used by selectors; keep it out of
        assertions."""
        return Hierarchy(
            self._execute_or_raise(
                _or(timeout, self.timeouts.lifecycle), dump_hierarchy=pb.DumpHierarchy()
            ).text
        )

    def screen_snapshot(self, timeout: float | None = None, *, selector_candidates: bool = False) -> ScreenSnapshot:
        """The visible screen as ref-addressed ``ScreenNode``s, each with a selector the daemon
        found to match only that node — for exploring an app, not for tests (it is built from
        the diagnostic hierarchy dump). Refs stay stable across snapshots of this attached
        device, and each node says whether it was added since the previous snapshot; nodes
        that are gone are in ``removed``. Act on a node through its selector
        (``device.screen.element(node.selector)``) or ``resolve_ref``: the device still requires
        exactly one match at action time. With ``selector_candidates`` each node also lists every
        selector that matched only it (``ScreenNode.candidates``), for an inspector that lets a
        person choose.

        Experimental: not covered by the compatibility promise; it may change in any release."""
        self._ensure_usable("screen_snapshot")
        request = pb.ScreenSnapshotRequest(
            client_connection_id=self.owner_connection.id,
            attached_device_id=self.attached_device_id,
            timeout_ms=int(_or(timeout, self.timeouts.lifecycle) * 1000),
            selector_candidates=selector_candidates,
        )
        with mapped_errors(self.serial):
            return _proto.screen_snapshot(
                self.client.device_stub.ScreenSnapshot(
                    request, timeout=request.timeout_ms / 1000 + RPC_DEADLINE_SLACK
                )
            )

    def resolve_ref(self, ref: str) -> Selector:
        """The selector behind a ``ScreenNode.ref`` (``e7`` or ``@e7``) of any snapshot of this
        attached device. Raises ``ServerError`` with reason ``UNKNOWN_REF`` for a ref the daemon
        never issued or whose node has gone, and ``REF_NOT_ADDRESSABLE`` for a node without a
        selector.

        Experimental: not covered by the compatibility promise; it may change in any release."""
        self._ensure_usable("resolve_ref")
        with mapped_errors(self.serial):
            response = self.client.device_stub.ResolveRef(
                pb.ResolveRefRequest(
                    client_connection_id=self.owner_connection.id,
                    attached_device_id=self.attached_device_id,
                    ref=ref,
                ),
                timeout=30,
            )
        return Selector(response.selector)

    def driver_log(self) -> DriverLog:
        """The driver instrumentation's recent output."""
        self._ensure_usable("driver_log")
        with mapped_errors(self.serial):
            return DriverLog(
                self.client.device_stub.DriverLog(
                    pb.DriverLogRequest(
                        client_connection_id=self.owner_connection.id,
                        attached_device_id=self.attached_device_id,
                    ),
                    timeout=30,
                ).lines
            )

    def device_logs(self, timeout: float = 30.0) -> DeviceLogs:
        """What the device recorded since this attachment opened, as text: the whole device log
        (``logs``), crashes and ANRs, and the activity and window state now (``DeviceLogs``).
        Diagnostic; not in the event log. For part of the log, or its entries, use ``logs``."""
        self._ensure_usable("device_logs")
        with mapped_errors(self.serial):
            response = self.client.device_stub.DeviceLogs(
                pb.DeviceLogsRequest(
                    client_connection_id=self.owner_connection.id,
                    attached_device_id=self.attached_device_id,
                ),
                timeout=timeout,
            )
        return DeviceLogs(
            logcat=response.logcat,
            logcat_truncated=response.logcat_truncated,
            crashes=response.crashes,
            activities=response.activities,
            windows=response.windows,
        )

    def app_deaths(self, after: int = 0, package_name: str | None = None) -> list[AppDeath]:
        """The crashes and ANRs Android logged on this device since the attachment opened,
        oldest first (the newest 256): those with a ``sequence`` above ``after``, of
        ``package_name`` when given. Every app is listed; ``AppDeath.watched`` says which ones
        count for this attachment. Reads the server's record, so it is cheap to call."""
        return _deaths.list_deaths(self, after, package_name)[0]

    def await_app_deaths(self, after: int, timeout: float, package_name: str | None = None) -> list[AppDeath]:
        """Waits until a death after ``after`` is recorded (of ``package_name`` when given;
        ``AppDeath.watched`` says whether it counts), at most ``timeout`` seconds, and returns the
        deaths after ``after``, oldest first: empty when none came in time. Raises when the device
        is detached meanwhile. The wait runs on the server and does not count as use of a held
        connection, so it never keeps an idle session alive. Changes nothing: the deaths stay
        unhandled."""
        return _deaths.await_deaths(self, after, timeout, package_name)

    def death_sequence(self) -> int:
        """The latest ``AppDeath.sequence`` the server recorded on this attachment (0 = none):
        pass it to ``app_deaths`` or ``take_unhandled_deaths`` as ``after`` to see only later
        deaths."""
        return _deaths.mark(self)

    def take_unhandled_deaths(self, after: int) -> list[AppDeath]:
        """The watched deaths after ``after`` that no client has yet (``AppDeath.handled``: no
        command's error carried them, and no ``guard`` / ``allow_deaths`` / ``expect_death`` block
        took them), and takes them, so a second call does not return them. It first waits until
        0.3 s after the latest input, because Android logs a crash shortly after the input that
        caused it. This is the end-of-test check the pytest plugin runs; another runner can run it
        the same way."""
        deaths = _deaths.open_deaths(self, after)
        _deaths.acknowledge(self, deaths)
        return deaths

    def guard(self) -> DeathGuard:
        """A context manager that raises ``AppDiedError`` if any watched app crashed or stopped
        responding inside it: from the command that failed because of it (that ``CommandError``
        is the ``AppDiedError``'s ``failure`` and cause), when the block ends without failing, or
        in place of the block's own failure (chained the same way). Without a death, the block's
        outcome comes through unchanged::

            try:
                with device.guard():
                    app.element(text("Pay")).tap()
                    app.wait(text("Paid")).visible()
            except AppDiedError as died:
                print(died.death.stack_trace)

        A death the block raised for is handled (``AppDeath.handled``): no outer block or
        end-of-test check reports it again, and it explains no later failure. The client learns of
        a death at the next Tap call or when the block ends (up to 0.3 s after the latest input);
        it cannot stop the block's own code at the moment of the crash. Inside pytest the
        end-of-test check already fails a test whose app died; ``guard`` moves that failure to the
        end of the block, for code that goes on after it, or outside a test."""
        return DeathGuard(self, None)

    def allow_deaths(self) -> AllowedDeaths:
        """A context manager that lets watched apps die inside it: those deaths are handled, so
        they fail no test and explain no later failure, and are its ``deaths`` once it ends.
        Nothing else changes: the block's outcome, including a ``CommandError`` for a death, comes
        through as it is. For monkey and stress sections."""
        return AllowedDeaths(self, None)

    def expect_death(self, kind: AppDeathKind | None = None, timeout: float | None = None) -> ExpectedDeath:
        """A context manager whose block should make a watched app crash or stop responding
        (``kind`` when given); its ``death`` is that death: the one a failing command in the block
        carried, or the first logged during the block or within ``timeout`` seconds after it
        (default the wait timeout). Raises ``AssertionError`` when none came. A command failing
        because of the death does not fail the block; any other failure does. Only that death is
        handled: another one during the block still fails the test."""
        return ExpectedDeath(self, None, kind, self.timeouts.wait if timeout is None else timeout)

    def capture(self, timeout: float = 30.0) -> Capture:
        """Takes a screenshot, the hierarchy, the device info, the driver log and the device
        logs (``device_logs()``) at once, each
        within ``timeout`` seconds, and returns them as one ``Capture``. Never raises for the
        device: a part that fails or runs out of time is None in the result, with its cause in
        ``Capture.failures``. Use it wherever a test wants evidence (after a step, in an
        ``except``); the pytest plugin calls it for every failed test."""
        parts: dict[str, Callable[[], object]] = {
            Capture.SCREENSHOT: lambda: self.screenshot(timeout),
            Capture.HIERARCHY: lambda: self.dump_hierarchy(timeout),
            Capture.DEVICE_INFO: self.info,
            Capture.DRIVER_LOG: self.driver_log,
            Capture.LOGS: lambda: self.device_logs(timeout),
        }
        produced: dict[str, object] = {}
        failures: dict[str, BaseException] = {}
        # A straggler is abandoned, not joined: its own gRPC deadline ends it later.
        pool = concurrent.futures.ThreadPoolExecutor(max_workers=len(parts), thread_name_prefix="tap-capture")
        try:
            futures = {name: pool.submit(produce) for name, produce in parts.items()}
            concurrent.futures.wait(futures.values(), timeout=timeout)
            for name, future in futures.items():
                if not future.done():
                    failures[name] = TimeoutError(f"{name} of {self.serial} not produced within {timeout}s")
                elif (error := future.exception()) is not None:
                    failures[name] = error
                else:
                    produced[name] = future.result()
        finally:
            pool.shutdown(wait=False, cancel_futures=True)
        return Capture(
            self.serial,
            produced.get(Capture.SCREENSHOT),  # type: ignore[arg-type]
            produced.get(Capture.HIERARCHY),  # type: ignore[arg-type]
            produced.get(Capture.DEVICE_INFO),  # type: ignore[arg-type]
            produced.get(Capture.DRIVER_LOG),  # type: ignore[arg-type]
            failures,
            produced.get(Capture.LOGS),  # type: ignore[arg-type]
        )

    def evidence(self, source: str | EvidenceInfo | BaseException, timeout: float = 20.0) -> ScreenEvidence:
        """The screen as it was when a command failed or a wait gave up, by the error or by its
        ``evidence_id``. The server read it right then, before any later command could change the
        screen; ``after_command_ms`` says how long after. See ``TapClient.evidence``; also usable
        after ``detach()``, while the connection is open."""
        return self.client.evidence(source, timeout)

    def capture_evidence(self, image: bool | None = None) -> str:
        """Asks the server to capture the screen now, for a failure it cannot see (an assertion of
        the test), and returns the evidence id at once: ``evidence(id)`` waits for the capture.
        ``image`` overrides the policy's. The next command on the device waits until the screen
        was read."""
        self._ensure_usable("capture evidence")
        with mapped_errors(self.serial):
            return self.client.evidence_stub.CaptureEvidence(
                pb.CaptureEvidenceRequest(
                    client_connection_id=self.owner_connection.id,
                    attached_device_id=self.attached_device_id, image=image,
                ), timeout=CAPTURE_TIMEOUT,
            ).evidence_id

    def set_evidence_policy(self, policy: EvidencePolicy) -> EvidencePolicy:
        """Changes what the server captures from here on, without a new attachment:
        ``before_input=True`` to start recording the screens around the inputs,
        ``EvidencePolicy()`` to go back to the defaults (which captures the screen the last input
        led to). It replaces the policy: a field left None takes the server's default. Returns the
        policy now in force, every field set."""
        self._ensure_usable("set the evidence policy")
        with mapped_errors(self.serial):
            response = self.client.evidence_stub.SetEvidencePolicy(
                pb.SetEvidencePolicyRequest(
                    client_connection_id=self.owner_connection.id, attached_device_id=self.attached_device_id,
                    policy=_proto.evidence_policy_message(policy),
                ), timeout=CAPTURE_TIMEOUT,
            )
        self.evidence_policy = _proto.evidence_policy(response.policy)
        return self.evidence_policy

    def _timeout_evidence(self) -> dict[str, str]:
        """``WaitTimeoutError`` keywords for a wait this client polled. Never raises: the timeout
        is the failure to report."""
        wanted = _wanted(self.evidence_policy)
        if wanted.on_failure is False:
            return {}
        try:
            return {"evidence_id": self.capture_evidence(wanted.image)}
        except Exception as error:  # noqa: BLE001 - see above
            return {"evidence_missing": f"{type(error).__name__}: {error}"}

    def _await_app_visible(self, package_name: str, timeout: float | None) -> None:
        """``App.await_visible``."""
        timeout = self.timeouts.wait if timeout is None else timeout
        result = self._execute(
            timeout, wait_app_visible=pb.WaitAppVisible(package_name=package_name)
        )
        if result.HasField("error"):
            if result.error.code != pb.ERR_WAIT_TIMEOUT:
                raise CommandError._from_result(result, "wait_app_visible", self.serial, None)
            try:
                last = f"currentPackage={self.info().current_package}"
            except Exception:  # noqa: BLE001 - diagnostics only
                last = None
            raise WaitTimeoutError._from_result(
                result, f"package {package_name} to be in the foreground", self.serial, last
            )

    def _await_screen_stable(
        self,
        package_name: str,
        stable_for: float,
        timeout: float | None,
        signal: StabilitySignal,
    ) -> None:
        """``App.await_screen_stable`` and its single-signal shorthands."""
        timeout = self.timeouts.wait if timeout is None else timeout
        result = self._execute(
            timeout,
            wait_screen_stable=pb.WaitScreenStable(
                package_name=package_name,
                stable_for_ms=int(stable_for * 1000),
                signal=_proto.stability_signal(signal),
            ),
        )
        if result.HasField("error"):
            if result.error.code != pb.ERR_WAIT_TIMEOUT:
                raise CommandError._from_result(result, "wait_screen_stable", self.serial, None)
            what = {StabilitySignal.TREE: "hierarchy", StabilitySignal.PIXELS: "pixels"}.get(
                signal, "screen"
            )
            raise WaitTimeoutError._from_result(
                result, f"the {package_name} {what} to stay unchanged for {stable_for:g}s", self.serial
            )

    def await_until(
        self,
        description: str,
        condition: Callable[[], bool],
        timeout: float | None = None,
        poll_interval: float | None = None,
        observe: Callable[[], str | None] | None = None,
    ) -> None:
        """Host-side polling for conditions the driver cannot evaluate in one command
        (cross-device, backend state). Prefer ``wait`` for UI conditions: it polls on the device."""
        timeout = self.timeouts.wait if timeout is None else timeout
        poll_interval = (
            self.timeouts.poll_interval if poll_interval is None else poll_interval
        )
        started = time.monotonic()
        deadline = started + timeout
        polls = 0
        while True:
            polls += 1
            if condition():
                return
            if time.monotonic() >= deadline:
                waited_ms = int((time.monotonic() - started) * 1000)
                evidence = self._timeout_evidence()  # before observe(), which may take its time
                last = None
                if observe:
                    try:
                        last = observe()
                    except Exception:  # noqa: BLE001 - diagnostics only
                        last = None
                raise WaitTimeoutError(
                    description,
                    self.serial,
                    waited_ms,
                    polls,
                    last,
                    **evidence,
                )
            time.sleep(poll_interval)

    # --- lifecycle --------------------------------------------------------------------------------

    @property
    def detached(self) -> bool:
        """True once ``detach()`` ran; every later call on this device is rejected."""
        return self._detached

    def detach(self) -> str | None:
        """Detaches the device. Returns the quarantine detail when the device could not be left
        clean (the server keeps it out of circulation), else None. Idempotent once it
        succeeded; a failed detach may be retried."""
        if self._detached:
            return None
        with mapped_errors(self.serial):
            response = self.client.device_stub.Detach(
                pb.DetachRequest(
                    client_connection_id=self.owner_connection.id,
                    attached_device_id=self.attached_device_id,
                ),
                timeout=120,
            )
        self._detached = True
        return None if response.clean else response.detail

    def __enter__(self) -> Self:
        return self

    def __exit__(self, *exc) -> None:
        self.detach()

    def __repr__(self) -> str:
        return f"Device({self.serial}, generation={self.generation})"


def _file_source(
    source: bytes | bytearray | memoryview | str | os.PathLike[str],
) -> tuple[int, Callable[[], Iterator[bytes]]]:
    """The size and a chunk reader of file content (bytes) or a local file (a path)."""
    if isinstance(source, (bytes, bytearray, memoryview)):
        data = bytes(source)
        size = len(data)

        def from_bytes() -> Iterator[bytes]:
            for start in range(0, size, FILE_CHUNK_BYTES):
                yield data[start : start + FILE_CHUNK_BYTES]

        reader = from_bytes
    elif isinstance(source, (str, os.PathLike)):
        path = os.fspath(source)
        size = os.path.getsize(path)  # raises for a missing file before any RPC

        def from_file() -> Iterator[bytes]:
            with open(path, "rb") as file:
                while chunk := file.read(FILE_CHUNK_BYTES):
                    yield chunk

        reader = from_file
    else:
        raise TypeError(f"file content is bytes or a local path, not {type(source).__name__}")
    if size > MAX_FILE_BYTES:
        raise ValueError(f"at most {MAX_FILE_BYTES} bytes are sent, not {size}")
    return size, reader


def _notification_match(
    title: str | None, text: str | None, mode: MatchMode, package_name: str | None, ignore_case: bool
) -> pb.NotificationMatch:
    match = pb.NotificationMatch()
    if title is not None:
        match.title = title
    if text is not None:
        match.text = text
    if title is not None or text is not None:
        match.mode = _proto.match_mode(mode)
        match.ignore_case = ignore_case
    if package_name is not None:
        match.package_name = package_name
    return match


def _upload(header, chunks: Callable[[], Iterator[bytes]], part: Callable[[bytes], object]) -> Iterator:
    yield header
    for chunk in chunks():
        yield part(chunk)
