"""Android Virtual Devices on the server's host, and the controls of an attached one."""

import base64
import binascii
from pathlib import Path
from typing import Annotated, Literal

from ..core import Agent
from ..targets import UsageError
from .common import AsJson, Device, budget
from .registry import DESTROYS, READS, WRITES_FILES, Arg, Effect, command

MAX_PNG = 2 * 1024 * 1024


@command("avds", help="List Android Virtual Devices on the daemon host", effect=READS, deaths=False)
def avds(agent: Agent, *, as_json: AsJson = False):
    """List installed AVDs on the daemon host. Works before any emulator is online."""
    return agent.avds(as_json=as_json)


@command("emulator-start", help="Start an AVD without attaching it; prints the launch id and the serial", effect=WRITES_FILES, deaths=False)
def emulator_start(
    agent: Agent, avd: Annotated[str, Arg("Name from `avds`.")], port: Annotated[int, Arg("Unused even console port, 5554-5682.")],
    launch_id: Annotated[str | None, Arg("A UUID of your own; omit for a new one.")] = None, *,
    headless: Annotated[bool, Arg("Start without a window.")] = False,
    no_snapshot: Annotated[bool, Arg("Disable Quick Boot snapshot load and save.")] = False,
):
    """Start the named AVD on an even console port. Returns the launch id, for emulator_wait and emulator_stop, and the serial."""
    return agent.emulator_start(avd, port, launch_id=launch_id, headless=headless, no_snapshot=no_snapshot)


@command("emulator-wait", help="Wait for an emulator launch to be ready", effect=READS, deaths=False)
def emulator_wait(agent: Agent, launch_id: Annotated[str, Arg("From emulator-start.")], *, timeout: Annotated[float, budget("How long to wait.")] = 120.0):
    """Wait for Android and its package manager. Returns the serial and leaves the emulator running."""
    return agent.emulator_wait(launch_id, timeout=timeout)


@command("emulator-stop", help="Stop a Tap-launched emulator after detaching it", effect=Effect(destructive=True, idempotent=True), deaths=False)
def emulator_stop(agent: Agent, launch_id: Annotated[str, Arg("From emulator-start.")]):
    """Stop a Tap-launched emulator. Its attachment must be closed first."""
    return agent.emulator_stop(launch_id)


@command("emulator-network", help="Read shaping or set an explicit rate or latency pair", effect=WRITES_FILES)
def emulator_network(
    agent: Agent, device: Device, *,
    upload_bps: Annotated[int | None, Arg("Upload bits per second. Two zero rates remove the cap.")] = None,
    download_bps: Annotated[int | None, Arg("Download bits per second.")] = None,
    min_ms: Annotated[int | None, Arg("Minimum added latency in milliseconds.")] = None,
    max_ms: Annotated[int | None, Arg("Maximum added latency in milliseconds.")] = None,
):
    """Read emulator shaping, or send either an upload/download pair or a minimum/maximum latency pair."""
    return agent.emulator_network(device, upload_bps=upload_bps, download_bps=download_bps, min_ms=min_ms, max_ms=max_ms)


def _png_file(path: str) -> bytes:
    try:
        with Path(path).open("rb") as source:
            return _small(source.read(MAX_PNG + 1))
    except OSError as error:
        raise UsageError(str(error)) from error


def _png_base64(text: str) -> bytes:
    try:
        return _small(base64.b64decode(text, validate=True))
    except binascii.Error:
        raise UsageError("png must be base64") from None


def _small(png: bytes) -> bytes:
    if len(png) > MAX_PNG:
        raise UsageError("camera PNG must be at most 2 MiB")
    return png


@command("emulator-camera", help="Set a local PNG or clear an attached emulator's VirtualScene poster", effect=DESTROYS)
def emulator_camera(
    agent: Agent, device: Device, slot: Literal["wall", "table"], *,
    png: Annotated[bytes | None, Arg("The poster, a PNG in base64. Omit to clear.", cli_help="Local PNG file. Omit to clear", metavar="FILE",
                                     load=_png_file, parse_mcp=_png_base64, max_length=2_796_204, blank=True)] = None,
    default_baseline: Annotated[bool, Arg("Confirm that the slot starts with its default poster.")] = False,
):
    """Supply a base64 PNG of at most 2 MiB and confirm the default baseline. Omit png to clear the slot."""
    return agent.emulator_camera(slot, device, png=png, default_baseline=default_baseline)


@command("emulator-action", help="Send a named action to the attached emulator")
def emulator_action(
    agent: Agent, device: Device,
    action: Annotated[str, Arg("Named hardware action, such as sensor-list, battery-get, posture, call-incoming, or sms-incoming.")], *,
    sensor: Annotated[str, Arg("Sensor name from sensor-list.")] = "",
    axes: Annotated[list[float], Arg("Sensor values in its native coordinate units.")] = [],  # noqa: B006
    capacity_percent: Annotated[int | None, Arg("Battery percentage for battery-capacity.")] = None,
    ac_connected: Annotated[bool | None, Arg("AC power state for battery-ac.")] = None,
    fingerprint_id: Annotated[int, Arg("ID for finger-touch, 1-10.")] = 0,
    phone_number: Annotated[str, Arg("Number for a call action or sms-incoming.")] = "",
    message: Annotated[str, Arg("Text to deliver for sms-incoming.")] = "",
    posture_id: Annotated[int, Arg("Emulator posture identifier for posture.")] = 0,
):
    """Control fold posture, sensors, battery, fingerprint, phone calls, or SMS on an attached AVD."""
    return agent.emulator_action(action, device, sensor=sensor, axes=axes, capacity_percent=capacity_percent, ac_connected=ac_connected,
                                 fingerprint_id=fingerprint_id, phone_number=phone_number, message=message, posture_id=posture_id)
