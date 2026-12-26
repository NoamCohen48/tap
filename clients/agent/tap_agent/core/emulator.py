"""Android Virtual Devices on the daemon's host, and the controls only an emulator has."""

from __future__ import annotations

import uuid
from typing import Any

from ..output import json_text
from ..step_capture import sending
from ..targets import UsageError
from .base import AgentBase
from .common import EXIT_NO_DAEMON, AgentError


class Emulators(AgentBase):
    def avds(self, *, as_json: bool = False) -> str:
        def step() -> str:
            names = self.client.list_avds()
            return json_text(names) if as_json else "\n".join(names) or "(no AVDs)"
        return self._run(step)

    def emulator_start(
        self, avd: str, port: int, *, launch_id: str | None = None, headless: bool = False, no_snapshot: bool = False,
    ) -> str:
        launch = launch_id or str(uuid.uuid4())  # made here, so that it is known when the answer is lost
        asked = False

        def step() -> str:
            nonlocal asked
            with self.client.connect(f"{self.session}-emulator") as connection:
                asked = True
                return json_text(connection.start_emulator(avd, port, launch_id=launch, headless=headless, no_snapshot=no_snapshot))

        try:
            return self._run(step)
        except AgentError as error:
            if asked and error.exit_code == EXIT_NO_DAEMON:
                raise AgentError(f"{error}\nthe emulator may have started: `emulator-wait {launch}` or `emulator-stop {launch}`", EXIT_NO_DAEMON) from error
            raise

    def emulator_wait(self, launch_id: str, *, timeout: float = 120) -> str:
        def step() -> str:
            with self.client.connect(f"{self.session}-emulator") as connection:
                return connection.wait_emulator_ready(launch_id, timeout=timeout)
        return self._run(step)

    def emulator_stop(self, launch_id: str) -> str:
        def step() -> str:
            with self.client.connect(f"{self.session}-emulator") as connection:
                connection.stop_emulator(launch_id)
            return "emulator stopped"
        return self._run(step)

    def emulator_network(
        self, device: str | None = None, *, upload_bps: int | None = None, download_bps: int | None = None,
        min_ms: int | None = None, max_ms: int | None = None,
    ) -> str:
        def step() -> str:
            speed = upload_bps is not None or download_bps is not None
            latency = min_ms is not None or max_ms is not None
            if speed and latency:
                raise UsageError("set speed and latency in separate calls")
            attached = self._device(device)
            if speed:
                if upload_bps is None or download_bps is None:
                    raise UsageError("supply both upload_bps and download_bps")
                with sending():
                    result = attached.set_emulator_network_speed(upload_bps, download_bps)
            elif latency:
                if min_ms is None or max_ms is None:
                    raise UsageError("supply both min_ms and max_ms")
                with sending():
                    result = attached.set_emulator_network_latency(min_ms, max_ms)
            else:
                result = attached.get_emulator_network()
            return json_text(result)
        return self._run(step)

    def emulator_camera(
        self, slot: str, device: str | None = None, *, png: bytes | None = None, default_baseline: bool = False,
    ) -> str:
        def step() -> str:
            attached = self._device(device)
            from tap_e2e import EmulatorPosterSlot

            poster = EmulatorPosterSlot(slot.upper())
            if png is None:
                if default_baseline:
                    raise UsageError("default_baseline applies to setting a PNG")
                with sending():
                    attached.clear_emulator_camera_image(poster)
                return f"cleared {slot} camera poster"
            if not default_baseline:
                raise UsageError("confirm the poster's default baseline before setting a PNG")
            with sending():
                attached.set_emulator_camera_image(poster, png, default_baseline=True)
            return f"set {slot} camera poster"
        return self._run(step)

    def emulator_action(self, action: str, device: str | None = None, **fields: Any) -> str:
        def step() -> str:
            attached = self._device(device)
            from tap_e2e import EmulatorAction

            try:
                kind = EmulatorAction(action.upper().replace("-", "_"))
            except ValueError:
                raise UsageError("unknown emulator action. Choose " + ", ".join(item.value for item in EmulatorAction)) from None
            with sending():
                return attached.emulator_action(kind, **fields) or "emulator command accepted"
        return self._run(step)
