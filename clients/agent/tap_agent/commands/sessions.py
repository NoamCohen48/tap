"""Sessions, devices and what the server and a device say of themselves."""

from typing import Annotated, Literal

from ..core import Agent
from .common import AsJson, Device
from .registry import READS, Arg, Misuse, command


@command("devices", everyday=True, help="List devices, properties and who holds them; or unquarantine SERIAL: put a checked quarantined device back in service (retries its cleanup first)",
         effect=READS, deaths=False, session=False)
def devices(agent: Agent, action: Annotated[Literal["unquarantine"] | None, Arg("Omit to list.", only="cli")] = None,
            serial: Annotated[str | None, Arg("unquarantine: the device's serial.", only="cli")] = None, *,
            as_json: Annotated[bool, Arg("Structured JSON instead of text, each device with held_by.", flags=("--json",))] = False):
    """List the devices ADB sees, their state and the session holding each."""
    if action is None:  # argparse gives a lone word to action, so serial is None here
        return agent.devices(as_json=as_json)
    if as_json:
        raise Misuse("{as_json} goes with the device list")
    if serial is None:
        raise Misuse("devices unquarantine needs the device's SERIAL")
    return agent.unquarantine(serial)


@command("unquarantine", under="devices", deaths=False, session=False)
def unquarantine(agent: Agent, serial: Annotated[str, Arg("Serial of a QUARANTINED device from `devices`.")]):
    """Put a quarantined device back in service, once you (or the user) checked it is in a good
    state, for example after attaching it with inspect_quarantined and detaching. Retries its
    cleanup first and says what is still off. Ask the user first when you did not check it."""
    return agent.unquarantine(serial)


@command("attach", everyday=True, help="Attach a device to the session (created if needed)", deaths=False)
def attach(
    agent: Agent, serial: Annotated[str, Arg("Device serial from `devices`.")], *,
    idle: Annotated[float | None, Arg("End a new session after this long unused (15 minutes by default).", unit="minutes", gt=0)] = None,
    wait_for_device: Annotated[float, Arg("Wait this long for a device another session holds.", unit="seconds", ge=0)] = 0,
    inspect_quarantined: Annotated[bool, Arg(
        "Attach a QUARANTINED device to inspect and fix it (screenshots, snapshots, actions). It stays quarantined after "
        "detach until `unquarantine`. Never run tests on it.", flags=("--quarantined",))] = False,
    driver_start: Annotated[Literal["auto", "cold"], Arg("cold forces fresh instrumentation; detach an existing attachment first.")] = "auto",
    evidence: Annotated[Literal["on-failure", "off"] | None, Arg("off: do not capture the screen when a command fails (see `evidence`). On-failure by default.")] = None,
    evidence_image: Annotated[bool | None, Arg("Capture that screen with a picture (as usual); pictures are never redacted.")] = None,
    learn: Annotated[bool, Arg("false: keep this session out of the maps of learned apps.",
                               cli_help="Keep this session out of the maps of learned apps (see `tap learn`)")] = True,
):
    """Attach a device with a fresh session, creating the held connection if needed. Call this first."""
    return agent.attach(serial, idle=idle, wait_for_device=wait_for_device, inspect_quarantined=inspect_quarantined,
                        driver_start=driver_start, evidence=evidence, evidence_image=evidence_image, learn=learn)


@command("sessions", effect=READS, deaths=False, session=False)
def sessions(agent: Agent, *, as_json: AsJson = False):
    """List sessions, how long each has been idle, and their devices."""
    return agent.sessions(as_json=as_json)


@command("detach", help="Detach one device without ending its session")
def detach(agent: Agent, device: Device):
    """Detach one device, preserving the held session and its other devices."""
    return agent.detach(device)


@command("release", everyday=True, help="End the session and detach its devices", deaths=False)
def release(agent: Agent):
    """End the session and finalize protected capture; history remains available after release."""
    return agent.release()


@command("server-info", effect=READS, deaths=False, session=False)
def server_info(agent: Agent, *, as_json: AsJson = False):
    """Daemon version, compatibility and configuration, one line each; never starts it."""
    return agent.server_info(as_json=as_json)


@command("device-info", effect=READS)
def device_info(agent: Agent, device: Device, *, as_json: AsJson = False):
    """The whole device state, one line each: display, current package, screen and keyguard,
    keyboard, every condition and the foreground activity."""
    return agent.device_info(device, as_json=as_json)


@command("capabilities", help="Read SDK operation support and prerequisites; no device changes", effect=READS)
def capabilities(agent: Agent, device: Device, *, as_json: AsJson = False):
    """Read SDK operation support, blockers and prerequisites, one line each. Never starts an
    operation, grants permission or changes settings. Support does not guarantee success."""
    return agent.capabilities(device, as_json=as_json)
