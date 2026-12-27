"""Sessions, the devices they hold, and what the server and a device say about themselves."""

from __future__ import annotations

import contextlib
from collections.abc import Callable
from typing import Literal

from tap_e2e import Device, EvidencePolicy, TapConnection, TapError  # pyright: ignore[reportMissingImports]

from .. import render
from ..output import json_text, json_value
from ..step_capture import CURRENT, sending
from ..targets import format_duration
from .common import EXIT_USAGE, AgentError
from .deaths import Deaths, _ended
from .system import CONDITION_FIELDS, CONDITIONS, _condition_text

DEFAULT_IDLE = 15 * 60.0


class Sessions(Deaths):
    def attach(
        self,
        serial: str,
        idle: float | None = None,
        wait_for_device: float = 0,
        inspect_quarantined: bool = False,
        driver_start: Literal["auto", "cold"] = "auto",
        evidence: Literal["on-failure", "off"] | None = None,
        evidence_image: bool | None = None,
        learn: bool = True,
    ) -> str:
        """Attaches ``serial`` to the session, creating the session (a held connection with an
        ``idle`` timeout, default 15 minutes) when it does not exist. ``inspect_quarantined`` attaches a quarantined
        device to inspect and fix it; it stays quarantined after detach until ``unquarantine``.
        ``driver_start="cold"`` forces a fresh driver, independently of APK installation. Release
        an existing attachment first; cold mode never silently replaces an active session.
        ``evidence="off"`` captures no screen when a command fails (``evidence``);
        ``evidence_image=False`` captures it without a picture, which is never redacted.
        ``learn=False`` keeps this session out of the maps of the apps the server learns (``tap learn``).
        An existing session or attachment keeps its options: asking for others is refused."""

        def step() -> str:
            if driver_start not in ("auto", "cold"):
                raise AgentError("driver_start must be auto or cold", EXIT_USAGE)
            if evidence not in (None, "on-failure", "off"):
                raise AgentError("evidence must be on-failure or off", EXIT_USAGE)
            entry = self._held()
            created, used = entry is None, ""
            if entry is None:
                connection = self.client.connect(self.session, hold=DEFAULT_IDLE if idle is None else idle)
            else:
                # Its last call may have been another agent's of this project.
                used = f"last used {format_duration(round(entry.idle))} ago; if that was not you, use a session name of your own"
                if idle is not None and entry.hold is not None and round(idle * 1000) != round(entry.hold * 1000):
                    raise AgentError(
                        f"session {self.session!r} already has an idle timeout of {format_duration(entry.hold)}; "
                        "release it first, or use another session", EXIT_USAGE)
                connection = TapConnection(self.client, entry.id, name=entry.name, hold=entry.hold)
                attached = next((d for d in entry.attached_devices if d.serial == serial), None)
                if attached is not None:
                    if driver_start == "cold":
                        raise AgentError("Release or detach the existing attachment before requesting a cold driver", EXIT_USAGE)
                    now = attached.evidence or EvidencePolicy()
                    wanted = (None if evidence is None else evidence == "on-failure", evidence_image)
                    if any(None not in (want, have) and want != have for want, have in zip(wanted, (now.on_failure, now.image), strict=True)):
                        raise AgentError(
                            f"{serial} is already attached with evidence {'on-failure' if now.on_failure else 'off'}, "
                            f"{'with' if now.image else 'without'} pictures; detach it first to change that", EXIT_USAGE)
                    if not learn and attached.learn:
                        raise AgentError(f"{serial} is already attached with learning on; detach it first to change that", EXIT_USAGE)
                    return f"{serial} is already attached to session {self.session!r}, {used}"
            try:
                device = connection.attach_device(
                    serial, wait_for_device=wait_for_device, inspect_quarantined=inspect_quarantined,
                    driver_start=driver_start,
                    evidence=EvidencePolicy(on_failure=evidence != "off", image=evidence_image is not False),
                    learn=learn,
                )
            except BaseException:
                if created:  # leave no empty session behind
                    with contextlib.suppress(Exception):
                        connection.close()
                raise
            text = (
                f"attached {serial} to session {self.session!r}, "
                f"idle timeout {format_duration(connection.hold or idle)}"
            )
            if entry is not None and entry.attached_devices:
                text += f"\nthe session already had {', '.join(d.serial for d in entry.attached_devices)}, {used}"
            if device.quarantine_reason is not None:
                text += (
                    f"\n{serial} is quarantined ({device.quarantine_reason}): inspect and fix it; "
                    f"it stays quarantined after detach until `devices unquarantine {serial}`"
                )
            if device.learned_packages:
                text += f"\nlearning {', '.join(device.learned_packages)}: what is done there goes into the app's saved map"
            return text

        from .. import routines

        return self._run(step) + routines.known()

    def unquarantine(self, serial: str) -> str:
        """Puts a quarantined device back in service once it was checked: the server retries the
        cleanup, then lifts the quarantine and says what is still off."""

        def step() -> str:
            result = self.client.unquarantine(serial)
            if not result.was_quarantined:
                return f"{serial} is not quarantined; nothing to do"
            lines = [f"{serial} is back in service (it was quarantined: {result.quarantine_reason})"]
            lines += [f"  - {line}" for line in result.cleaned]
            lines += [f"  - still off: {line}" for line in result.remaining]
            return "\n".join(lines)

        return self._run(step)

    def sessions(self, *, as_json: bool = False) -> str:
        """Held connections (agent sessions) with their idle time and devices (``as_json``: the SDK
        connections and how many other connections there are)."""

        def step() -> str:
            entries = self.client.connections()
            held = sorted((c for c in entries if c.hold is not None), key=lambda c: c.name)
            if as_json:
                return json_text({"sessions": held, "other_connections": len(entries) - len(held)})
            lines = []
            for c in held:
                devices = ", ".join(d.serial for d in c.attached_devices) or "no device"
                lines.append(
                    f"{c.name}  idle {format_duration(round(c.idle))} of {format_duration(c.hold or 0)}  {devices}"
                )
            others = len(entries) - len(held)
            if others:
                lines.append(f"({others} other connection{'s' if others > 1 else ''}, e.g. test runs)")
            return "\n".join(lines) or "no sessions"

        return self._run(step)

    def release(self) -> str:
        """Release the session and finalize protected capture, without exporting files."""
        from ..history import release
        return release(self)

    def detach(self, device: str | None = None) -> str:
        """Detach only the selected device; retain the held session and its other devices."""
        def step() -> str:
            selected = self._device(device)
            deaths = self._last_deaths([selected])
            quarantine = selected.detach()
            text = f"detached {selected.serial} from session {self.session!r}"
            if quarantine is not None:
                text += f"\nWARNING: {selected.serial} was quarantined during cleanup ({quarantine})"
            return _ended(text, deaths)
        return self._run(step)

    def server_info(self, *, as_json: bool = False) -> str:
        """Daemon version, compatibility and configuration, one ``name  value`` line each
        (``as_json``: the SDK object); no daemon startup."""
        return self._run(lambda: json_text(self.client.info()) if as_json else render.fields_text(json_value(self.client.info())))

    def device_info(self, device: str | None = None, *, as_json: bool = False) -> str:
        """The whole current device state, one ``name  value`` line each: the SDK device
        information (display, current package, screen and keyguard, keyboard) and the activity on
        top (``foreground-activity``, ``none`` when none is resumed), then every condition as
        ``condition`` prints it (``dark-mode off``). With ``as_json``: the SDK object plus
        ``foreground_activity`` (``package_name`` and ``class_name``, or null) and
        ``foreground_activity_error`` (why it could not be read, else null). A failed activity
        read never fails the rest."""
        def step() -> str:
            d = self._device(device)
            info = d.info()
            top, error = None, None
            try:
                top = d.foreground_activity()
            except TapError as failure:
                error = f"{type(failure).__name__}: {failure}"
            values = json_value(info)
            if as_json:
                return json_text(dict(values, foreground_activity=json_value(top), foreground_activity_error=error))
            conditions = set(CONDITION_FIELDS.values())
            shown = {key.replace("_", "-"): value for key, value in values.items() if key not in conditions}
            shown["foreground-activity"] = (f"unavailable ({error})" if error is not None
                else "none" if top is None else f"{top.package_name}/{top.class_name}")
            shown.update((name, _condition_text(name, getattr(info, CONDITION_FIELDS[name]))) for name in CONDITIONS)
            return render.fields_text(shown)
        return self._run(step)

    def capabilities(self, device: str | None = None, *, as_json: bool = False) -> str:
        """Read SDK operation eligibility without input or implicit setup; not guaranteed success."""
        def step() -> str:
            capabilities = self._device(device).capabilities()
            if as_json:
                return json_text(capabilities)
            return "\n".join(
                f"{entry.id.name if entry.id.name != 'UNKNOWN' else f'UNKNOWN_{entry.raw_id}'}  "
                f"{entry.status.name}  {entry.detail}"
                for entry in capabilities.entries
            )
        return self._run(step)

    def devices(self, *, as_json: bool = False) -> str:
        """Every device ADB lists, its state, and the session holding it (``as_json``: the SDK
        devices, each with ``held_by``, the holding session's name or null)."""

        def step() -> str:
            names = {c.id: c.name for c in self.client.connections()}
            if as_json:
                return json_text([
                    {**json_value(d), "held_by": names.get(d.client_connection_id, d.client_connection_id) if d.client_connection_id else None}
                    for d in self.client.devices()
                ])
            lines = []
            for d in self.client.devices():
                line = f"{d.serial}  {d.state.name}"
                if d.properties is not None:
                    p = d.properties
                    line += f"  API {p.api_level}  {p.manufacturer} {p.model}  {'emulator' if p.emulator else 'physical'}"
                if d.client_connection_id:
                    line += f"  held by {names.get(d.client_connection_id, d.client_connection_id)!r}"
                if d.quarantine_reason:
                    line += f"  ({d.quarantine_reason})"
                if d.under_inspection:
                    line += "  under inspection"
                elif d.retry_on_attach:
                    line += "  retried on attach"
                lines.append(line)
            return "\n".join(lines) or "no devices (adb devices lists none)"

        return self._run(step)

    def _run_script(
        self, script: str, connection: TapConnection, device: Device | None, execute: Callable[[], str], *, settle: bool,
    ) -> str:
        """Record subprocess activity on the selected connection as one action."""
        def run() -> str:
            capture = CURRENT.get()
            if capture is None or capture.connection_id != connection.id:
                raise AgentError("the session changed before the script started")
            if device is not None:
                self._selected_device(device)
                if settle:
                    device.screen_snapshot()
            with sending(compound=True):
                return execute()

        return self._run(run)
