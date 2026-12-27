"""The Android system: what its services report, device conditions, intents and files."""

import sys
from typing import Annotated, Any, Literal

from ..core import CONDITIONS, Agent
from .common import AsJson, Device, Package, budget
from .input import ReadJson
from .registry import NOT_TWICE, READS, REPLACES_FILE, Arg, Misuse, command

Intent = Annotated[dict[str, Any], Arg(
    "Android intent object with action, data_uri, mime_type, categories, package_name, component, extras and flags.",
    cli_help="Android intent as a JSON object with action, data_uri, mime_type, categories, package_name, component, extras and flags")]


@command("activity-stack", effect=READS)
def activity_stack(agent: Agent, device: Device):
    """Read tasks and activity lifecycle states in Android display order."""
    return agent._android_system("activity_stack", device)


def _reads_package(name: str, about: str) -> None:
    @command(name, about=about, effect=READS)
    def read(agent: Agent, device: Device, package: Package):
        return agent._android_system(name.replace("-", "_"), device, package_name=package)


for _name, _about in {
    "fragment-stack": "Read the AndroidX fragments and fragment back stacks of a package's activities, top activity first.",
    "list-services": "Read live services and their foreground status for a package.",
    "list-jobs": "Read registered jobs, constraints and scheduler state for a package.",
    "list-alarms": "Read scheduled and deferred alarms attributed to a package.",
    "list-exit-reasons": "Read Android process exit history for a package on API 30 and above.",
    "list-wake-locks": "Read the wake locks a package holds, including those a system process holds for it.",
    "audio-usage": "Read a package's audio players, recorders and place in the audio focus stack.",
    "list-location-requests": "Read the location requests a package has registered, or another app has made for it.",
    "list-sensor-listeners": "Read the sensors a package listens to, except through direct channels.",
    "list-app-ops": "Read a package's app operations (appops): modes, current use and last use.",
}.items():
    _reads_package(_name, _about)


@command("kill-background-app", effect=NOT_TWICE)
def kill_background_app(agent: Agent, device: Device, package: Package):
    """Ask Android to kill background processes and show which observed process identities survived."""
    return agent._android_system("kill_background_app", device, package_name=package)


@command("run-job", effect=NOT_TWICE)
def run_job(agent: Agent, device: Device, package: Package, job_id: Annotated[int, Arg("The job's number, from list-jobs.")], *,
            namespace: Annotated[str | None, Arg("The job's namespace, when it has one.")] = None,
            force: Annotated[bool, Arg("Run it even when its constraints are not met.")] = False):
    """Ask Android to start a scheduled job. Success means the request was accepted."""
    return agent._android_system("run_job", device, package_name=package, job_id=job_id, namespace=namespace, force=force)


@command("set-doze", effect=NOT_TWICE)
def set_doze(agent: Agent, device: Device, enabled: Annotated[bool, Arg("true: force it; false: release the force.")]):
    """Force deep Doze or release the force. Tap restores the baseline on detach."""
    return agent._android_system("set_doze", device, enabled=enabled)


@command("set-standby-bucket", effect=NOT_TWICE)
def set_standby_bucket(agent: Agent, device: Device, package: Package, bucket: Literal["ACTIVE", "WORKING_SET", "FREQUENT", "RARE", "RESTRICTED"]):
    """Set an app standby bucket until detach."""
    return agent._android_system("set_standby_bucket", device, package_name=package, bucket=bucket)


@command("unplug-battery", effect=NOT_TWICE)
def unplug_battery(agent: Agent, device: Device):
    """Simulate battery unplugging until detach."""
    return agent._android_system("unplug_battery", device)


@command("set-battery-level", effect=NOT_TWICE)
def set_battery_level(agent: Agent, device: Device, percent: Annotated[int, Arg("The battery level to report.", ge=0, le=100)]):
    """Simulate an Android battery percentage until detach."""
    return agent._android_system("set_battery_level", device, percent=percent)


@command("send-trim-memory", effect=NOT_TWICE)
def send_trim_memory(
    agent: Agent, device: Device, package: Package,
    level: Literal["HIDDEN", "RUNNING_MODERATE", "RUNNING_LOW", "RUNNING_CRITICAL", "BACKGROUND", "MODERATE", "COMPLETE"], *,
    process_suffix: Annotated[str | None, Arg("The part after `:` of the process, when it is not the main one.")] = None,
):
    """Send a trim-memory callback to the app process."""
    return agent._android_system("send_trim_memory", device, package_name=package, level=level, process_suffix=process_suffix)


@command("start-intent-activity", effect=NOT_TWICE)
def start_intent_activity(agent: Agent, device: Device, intent: Intent):
    """Open an Android activity with a structured intent and return the component Android reports."""
    return agent._android_system("start_intent_activity", device, intent=intent)


@command("send-broadcast", effect=NOT_TWICE)
def send_broadcast(agent: Agent, device: Device, intent: Intent):
    """Send an ordered Android broadcast and return its result code."""
    return agent._android_system("send_broadcast", device, intent=intent)


@command("start-intent-service", effect=NOT_TWICE)
def start_intent_service(agent: Agent, device: Device, intent: Intent, *, foreground: Annotated[bool, Arg("As a foreground service.")] = False):
    """Start an explicit Android service, optionally as a foreground service."""
    return agent._android_system("start_intent_service", device, intent=intent, foreground=foreground)


@command("stop-intent-service", effect=NOT_TWICE)
def stop_intent_service(agent: Agent, device: Device, intent: Intent):
    """Stop an explicit Android service and report whether it was running."""
    return agent._android_system("stop_intent_service", device, intent=intent)


@command("activity", help="Print the activity on top of the screen (package/class)", effect=READS)
def activity(agent: Agent, device: Device, *, as_json: AsJson = False):
    """The activity on top of the screen as package/class, or that none is resumed (the
    keyguard shows, or one is starting). Use it to check that a link or a notification opened
    the right screen."""
    return agent.activity(device, as_json=as_json)


@command("condition", everyday=True, help="Device conditions (animations, dark mode, font scale, density, network switches, languages, stay awake, accessibility display): print or change until release")
def condition(
    agent: Agent, device: Device,
    name: Annotated[Literal[CONDITIONS] | None, Arg("The condition to read or change; omit to read them all.")] = None,  # pyright: ignore[reportInvalidTypeForm]
    value: Annotated[str | None, Arg(
        "animations/dark-mode/airplane-mode/wifi/mobile-data/stay-awake/ime-with-hard-keyboard (the soft keyboard shows with a hardware keyboard)/"
        "high-contrast-text/color-inversion/bold-text: on or off; font-scale: 0.5..2.0; density: dpi (100..1000) or reset; "
        "locale: the device languages as comma-separated BCP-47 tags (fr-FR,en). Omit to read.")] = None, *,
    as_json: ReadJson = False,
):
    """Read the device conditions (animations, dark mode, font scale, display density, airplane
    mode, Wi-Fi, mobile data, the device languages, stay awake while plugged in, the soft
    keyboard with a hardware keyboard, high-contrast text, colour inversion, bold text) or
    change one. A change lasts until release, which
    restores what the device had, and the result is the value read back. Dark mode and the
    network switches need API 29+, bold text API 31+; the network switches are real (nothing
    is mocked)."""
    return agent.condition(name, value, device, as_json=as_json)


@command("location", help="Mock the device location until release")
def location(
    agent: Agent, device: Device, latitude: Annotated[float, Arg(ge=-90, le=90)], longitude: Annotated[float, Arg(ge=-180, le=180)], *,
    accuracy: Annotated[float | None, Arg("Accuracy in meters; omit for 5.", mcp_name="accuracy_m", gt=0)] = None,
    altitude: Annotated[float | None, Arg("Altitude in meters; omit for none.", mcp_name="altitude_m")] = None,
):
    """Mock the device location until release (the device's location providers report this
    fix, and location is turned on if it was off). Call again to move it; release restores
    the device."""
    return agent.location(latitude, longitude, accuracy, device, altitude=altitude)


@command("clipboard", help="Print the device clipboard, or set it")
def clipboard(agent: Agent, device: Device, text: Annotated[str | None, Arg("Put this on the clipboard; omit to read it.", blank=True)] = None, *, as_json: ReadJson = False):
    """Read the device clipboard as text, or set it."""
    return agent.clipboard(text, device, as_json=as_json)


@command("push", help="Copy a local file to the device until release")
def push(agent: Agent, device: Device, local: Annotated[str, Arg("The file on this machine.", mcp_name="local_path")],
         device_path: Annotated[str, Arg("Absolute path on the device; its directory must exist (e.g. /sdcard/Download/a.pdf).")]):
    """Copy a local file to the device until release. A device file Tap did not push is never
    overwritten."""
    return agent.push(local, device_path, device)


@command("pull", help="Copy a device file here and print the local path", effect=REPLACES_FILE)
def pull(agent: Agent, device: Device, device_path: Annotated[str, Arg("Absolute path of a regular file on the device.")], *,
         out: Annotated[str | None, Arg("Local file to write; omit for one under .tap/agent.", flags=("-o", "--out"), mcp_name="local_path")] = None):
    """Copy a device file to this machine; returns the local path."""
    return agent.pull(device_path, out, device)


@command("wifi", only="cli")
def wifi(
    agent: Agent, device: Device, action: Literal["scan", "list", "connect"],
    ssid: Annotated[str | None, Arg("connect: exact Wi-Fi network name.")] = None, *,
    saved: Annotated[bool, Arg("list: show saved networks instead of the latest nearby scan results.")] = False,
    wait: Annotated[bool, Arg("scan: wait for fresh results and print them.")] = False,
    security: Annotated[Literal["open", "owe", "wpa2", "wpa3"] | None, Arg("Join with this security type (omit to select a saved network in Settings).")] = None,
    password_stdin: Annotated[bool, Arg("Read one password line from stdin, required with wpa2 or wpa3.")] = False,
    timeout: Annotated[float | None, budget("Time to wait for scan results with {wait} or verify a connection, 30s by default.")] = None,
    as_json: Annotated[bool, Arg("The networks as JSON.", flags=("--json",))] = False,
):
    """Experimental: scan or list Wi-Fi networks, or switch on USB devices and local emulators."""
    if action != "connect" and (ssid is not None or security is not None or password_stdin):
        raise Misuse("{ssid}, {security} and {password_stdin} apply to wifi connect")
    if saved and action != "list":
        raise Misuse("{saved} applies to wifi list")
    if wait and action != "scan":
        raise Misuse("{wait} applies to wifi scan")
    if timeout is not None and action != "connect" and not wait:
        raise Misuse("{timeout} requires wifi connect or wifi scan {wait}")
    if as_json and action != "list" and not wait:
        raise Misuse("{as_json} applies to wifi list and wifi scan {wait}")
    limit = 30.0 if timeout is None else timeout
    if action == "scan":
        return agent.scan_wifi(device, wait_timeout=limit if wait else None, as_json=as_json)
    if action == "list":
        return agent.wifi_networks(device, saved=saved, as_json=as_json)
    if ssid is None:
        raise Misuse("wifi connect requires an SSID")
    secured = security in ("wpa2", "wpa3")
    if secured != password_stdin:
        raise Misuse("{password_stdin} is required for wpa2 or wpa3 and applies only to those security types")
    password = sys.stdin.readline().removesuffix("\n") if secured else None
    return agent.connect_wifi(ssid, device, security=security, password=password, timeout=limit)
