"""Device conditions, location, Wi-Fi, files, the clipboard and typed Android system operations."""

from __future__ import annotations

import contextlib
import json
import math
import os
import pathlib
from collections.abc import Callable
from typing import Any

from tap_e2e import Device, WifiAccessPoint, WifiSecurity  # pyright: ignore[reportMissingImports]

from ..output import json_text
from ..step_capture import sending
from ..targets import UsageError
from .base import AgentBase
from .common import EXIT_USAGE, AgentError, _stamp

CONDITIONS = (
    "animations", "dark-mode", "font-scale", "density", "airplane-mode", "wifi", "mobile-data", "locale",
    "stay-awake", "ime-with-hard-keyboard", "high-contrast-text", "color-inversion", "bold-text",
)
"""The device conditions `condition` reads or changes (restored on release)."""
CONDITION_FIELDS = {
    "animations": "animations_enabled", "dark-mode": "dark_mode", "font-scale": "font_scale", "density": "density_dpi",
    "airplane-mode": "airplane_mode", "wifi": "wifi_enabled", "mobile-data": "mobile_data_enabled", "locale": "system_locales",
    "stay-awake": "stay_awake", "ime-with-hard-keyboard": "show_ime_with_hard_keyboard",
    "high-contrast-text": "high_contrast_text", "color-inversion": "color_inversion", "bold-text": "bold_text",
}
"""The `DeviceInfo` field each condition reads; `condition` and `device-info` print them alike."""

WIFI_SECURITY = {
    "open": WifiSecurity.OPEN, "owe": WifiSecurity.OWE, "wpa2": WifiSecurity.WPA2_PERSONAL, "wpa3": WifiSecurity.WPA3_PERSONAL,
}
"""What `wifi connect --security` takes; `wifi list` prints the same words."""


def _quoted(text: str) -> str:
    return json.dumps(text, ensure_ascii=not text.isprintable())


def _securities(kinds: tuple[WifiSecurity, ...]) -> str:
    words = {kind: word for word, kind in WIFI_SECURITY.items()}
    return "/".join(words.get(kind, kind.value.lower()) for kind in kinds)


def _access_point_line(point: WifiAccessPoint) -> str:
    name = _quoted(point.ssid) if point.ssid else "(hidden)"
    age = "age unknown" if point.age_ms is None else f"{point.age_ms / 1000:.1f}s ago"
    return f"{name}  {_securities(point.security)}  {point.signal_dbm} dBm  {point.frequency_mhz} MHz  {point.bssid}  {age}"


class System(AgentBase):
    def condition(self, name: str | None = None, value: str | None = None, device: str | None = None, *, as_json: bool = False) -> str:
        """Without ``name``: reports every device condition. With ``name`` (animations on|off,
        dark-mode on|off, font-scale 0.5..2.0, density DPI|reset, airplane-mode / wifi /
        mobile-data on|off, locale TAGS: the device languages as comma-separated BCP-47 tags,
        stay-awake on|off: the screen stays on while plugged in, ime-with-hard-keyboard on|off: the soft
        keyboard shows while a hardware keyboard is connected, high-contrast-text /
        color-inversion / bold-text on|off: accessibility display, bold text API 31+) and
        ``value``: changes it until release, which restores what the device had. Reports the value
        read back. A read prints one ``name value`` line each; ``as_json`` gives an object keyed by
        name, switches as booleans, ``font-scale`` a number, ``density`` the dpi and ``locale`` a
        list of tags."""
        if name is not None:
            name = name.strip().lower().replace("_", "-")
            if name not in CONDITIONS:
                raise AgentError(f"condition takes {', '.join(CONDITIONS)}, not {name!r}", EXIT_USAGE)
        change = None if value is None else _condition_change(name or "", value.strip())
        if as_json and change is not None:
            raise AgentError("--json goes with a read, not a change", EXIT_USAGE)

        def step() -> str:
            d = self._device(device)
            if change is not None:
                with sending():
                    change(d)
            info = d.info()
            names = CONDITIONS if name is None else (name,)
            if as_json:
                return json_text({key: getattr(info, CONDITION_FIELDS[key]) for key in names})
            shown = {key: _condition_text(key, getattr(info, CONDITION_FIELDS[key])) for key in names}
            if name is None:
                return "\n".join(f"{key} {shown[key]}" for key in CONDITIONS)
            return f"{name} {shown[name]}" + (" (restored on release)" if change is not None else "")

        return self._run(step)

    def location(
        self,
        latitude: float,
        longitude: float,
        accuracy: float | None = None,
        device: str | None = None,
        altitude: float | None = None,
    ) -> str:
        """Mocks the device location at ``latitude``, ``longitude`` (``accuracy`` and ``altitude``
        in meters) until release, which ends the mock and restores the device's location setting."""
        if not -90 <= latitude <= 90 or not -180 <= longitude <= 180:
            raise AgentError(f"location takes a latitude -90..90 and a longitude -180..180, not {latitude}, {longitude}", EXIT_USAGE)
        if accuracy is not None and not accuracy > 0:
            raise AgentError(f"accuracy must be a positive number of meters, not {accuracy}", EXIT_USAGE)
        if altitude is not None and not math.isfinite(altitude):
            raise AgentError(f"altitude must be a finite number of meters, not {altitude}", EXIT_USAGE)

        def step() -> str:
            d = self._device(device)
            with sending():
                d.set_location(latitude, longitude, accuracy_m=accuracy, altitude_m=altitude)
            shown = (
                f"{latitude:g}, {longitude:g}"
                + (f" ±{accuracy:g} m" if accuracy is not None else "")
                + (f", {altitude:g} m up" if altitude is not None else "")
            )
            return f"location mocked at {shown} (ends on release)"

        return self._run(step)

    def scan_wifi(self, device: str | None = None, *, wait_timeout: float | None = None, as_json: bool = False) -> str:
        def step() -> str:
            attached = self._device(device)
            if wait_timeout is None:
                attached.scan_wifi()
                return "Wi-Fi scan requested"
            found = attached.scan_wifi(wait=True, timeout=wait_timeout) or ()
            return json_text(found) if as_json else "\n".join(map(_access_point_line, found))

        return self._run(step)

    def wifi_networks(self, device: str | None = None, *, saved: bool = False, as_json: bool = False) -> str:
        def step() -> str:
            attached = self._device(device)
            if saved:
                networks = attached.saved_wifi_networks()
                lines = [f"{_quoted(network.ssid)}  {_securities(network.security)}" for network in networks]
            else:
                networks = attached.wifi_access_points()
                lines = [_access_point_line(point) for point in networks]
            if as_json:
                return json_text(networks)
            return "\n".join(lines) or ("no saved Wi-Fi networks" if saved else "no Wi-Fi networks in the latest scan")

        return self._run(step)

    def connect_wifi(
        self, ssid: str, device: str | None = None, *, security: str | None = None,
        password: str | None = None, timeout: float = 30.0,
    ) -> str:
        def step() -> str:
            d = self._device(device)
            try:
                with sending():
                    d.connect_wifi(ssid, security=None if security is None else WIFI_SECURITY[security], password=password, timeout=timeout)
            except ValueError as error:
                raise UsageError(str(error)) from error
            return f"connected to Wi-Fi {ssid!r}"

        return self._run(step)

    def push(self, local: str | os.PathLike[str], device_path: str, device: str | None = None) -> str:
        """Copies the local file ``local`` to ``device_path`` on the device until release (its
        directory must exist; a file already there that Tap did not push is refused)."""
        source = pathlib.Path(local)
        if not source.is_file():
            raise AgentError(f"{source} is not a file", EXIT_USAGE)

        def step() -> str:
            d = self._device(device)
            with sending():
                d.push_file(device_path, source)
            return f"pushed {source.stat().st_size} bytes to {device_path} (removed on release)"

        return self._run(step)

    def pull(self, device_path: str, out: str | os.PathLike[str] | None = None, device: str | None = None) -> str:
        """Copies the device file ``device_path`` to ``out`` (default ``.tap/agent/<name>``) and
        returns that path."""

        def step() -> str:
            d = self._device(device)
            name = device_path.rstrip("/").rsplit("/", 1)[-1] or "pulled"
            target = pathlib.Path(out) if out else self.out_dir / f"{d.serial}-{_stamp()}-{name}"
            target.parent.mkdir(parents=True, exist_ok=True)
            d.pull_file(device_path, target)
            return str(target)

        return self._run(step)

    def media(self, local: str | os.PathLike[str], name: str | None = None, device: str | None = None) -> str:
        """Adds the local photo or video ``local`` to the device's gallery (as ``name``, default
        its own name) until release, and returns its device path."""
        source = pathlib.Path(local)
        if not source.is_file():
            raise AgentError(f"{source} is not a file", EXIT_USAGE)

        def step() -> str:
            d = self._device(device)
            with sending():
                path = d.add_media(source, name)
            return f"added {path} to the gallery (removed on release)"

        return self._run(step)

    def clipboard(self, text: str | None = None, device: str | None = None, *, as_json: bool = False) -> str:
        """Without ``text``: prints the device clipboard (``as_json``: as a JSON string, so an
        empty clipboard and trailing whitespace show). With it: puts it on the clipboard."""
        if as_json and text is not None:
            raise AgentError("--json goes with a read, not with text to set", EXIT_USAGE)

        def step() -> str:
            d = self._device(device)
            if text is None:
                return json_text(d.clipboard()) if as_json else d.clipboard()
            with sending():
                d.set_clipboard(text)
            return f"clipboard set ({len(text)} characters)"

        return self._run(step)

    def _android_system(self, operation: str, device: str | None = None, **fields) -> str:
        """Run a typed Android system operation on the selected attachment."""
        from google.protobuf.json_format import MessageToDict

        def step() -> str:
            system = self._device(device).android
            method = getattr(system, operation)
            from tap_e2e.android_system import StandbyBucket, TrimMemoryLevel

            if "bucket" in fields:
                fields["bucket"] = StandbyBucket.Value("STANDBY_BUCKET_" + fields["bucket"])
            if "level" in fields and operation == "send_trim_memory":
                fields["level"] = TrimMemoryLevel.Value("TRIM_MEMORY_LEVEL_" + fields["level"])
            if "intent" in fields:
                from google.protobuf.json_format import ParseDict, ParseError
                from tap_e2e.android_system import AndroidIntent

                try:
                    fields["intent"] = ParseDict(fields["intent"], AndroidIntent())
                except (ParseError, TypeError):
                    raise UsageError("Invalid Android intent fields or value types") from None
            reads = operation.startswith("list_") or operation in ("activity_stack", "fragment_stack", "audio_usage")
            with contextlib.nullcontext() if reads else sending():
                result = method(**fields)
            if result is None:
                return "{}"
            if isinstance(result, list):
                return json_text([MessageToDict(item, preserving_proto_field_name=True, always_print_fields_with_no_presence=True) for item in result])
            return json_text(MessageToDict(result, preserving_proto_field_name=True, always_print_fields_with_no_presence=True))

        return self._run(step)


def _condition_change(name: str, value: str) -> Callable[[Device], None]:
    """The device call that sets condition ``name`` to ``value``, checked before any call."""
    if not name:
        raise AgentError("condition: name the condition to change", EXIT_USAGE)
    if name == "locale":
        tags = [tag.strip() for tag in value.split(",") if tag.strip()]
        if not tags:
            raise AgentError("locale takes comma-separated BCP-47 tags, e.g. fr-FR,en", EXIT_USAGE)
        return lambda d: d.set_system_locales(tags)
    value = value.lower()
    if name in ("animations", "dark-mode", "airplane-mode", "wifi", "mobile-data", "stay-awake", "ime-with-hard-keyboard", "high-contrast-text",
                "color-inversion", "bold-text"):
        if value not in ("on", "off"):
            raise AgentError(f"{name} takes on or off, not {value!r}", EXIT_USAGE)
        enabled = value == "on"
        switch = {
            "animations": lambda d: d.set_animations(enabled),
            "dark-mode": lambda d: d.set_dark_mode(enabled),
            "airplane-mode": lambda d: d.set_network(airplane_mode=enabled),
            "wifi": lambda d: d.set_network(wifi=enabled),
            "mobile-data": lambda d: d.set_network(mobile_data=enabled),
            "stay-awake": lambda d: d.set_stay_awake(enabled),
            "ime-with-hard-keyboard": lambda d: d.set_show_ime_with_hard_keyboard(enabled),
            "high-contrast-text": lambda d: d.set_accessibility_display(high_contrast_text=enabled),
            "color-inversion": lambda d: d.set_accessibility_display(color_inversion=enabled),
            "bold-text": lambda d: d.set_accessibility_display(bold_text=enabled),
        }
        return switch[name]
    if name == "font-scale":
        try:
            scale = float(value)
        except ValueError:
            raise AgentError(f"font-scale takes a number (1.0 = default), not {value!r}", EXIT_USAGE) from None
        return lambda d: d.set_font_scale(scale)
    if value == "reset":
        return lambda d: d.set_density(None)
    try:
        dpi = int(value)
    except ValueError:
        raise AgentError(f"density takes a dpi or reset, not {value!r}", EXIT_USAGE) from None
    return lambda d: d.set_density(dpi)


def _switch(value: bool | None) -> str:
    return "unknown" if value is None else "on" if value else "off"


def _condition_text(name: str, value: Any) -> str:
    """A condition's value as ``condition`` prints it: on/off (unknown), a scale, dpi, tags."""
    if name == "font-scale":
        return f"{value:g}"
    if name == "density":
        return f"{value} dpi"
    if name == "locale":
        return ",".join(value) or "unknown"
    return _switch(value)
