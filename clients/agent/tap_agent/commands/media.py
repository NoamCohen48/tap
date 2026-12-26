"""Recordings, sound and the gallery."""

from typing import Annotated, Literal

from ..core import AUDIO_SOURCES, MICROPHONE_PRESETS, Agent
from .common import Device
from .registry import Arg, Misuse, command

AudioSource = Literal[AUDIO_SOURCES]  # pyright: ignore[reportInvalidTypeForm]
Preset = Annotated[Literal[MICROPHONE_PRESETS], Arg("The recordings it replaces: the capture preset the app records with.")]  # pyright: ignore[reportInvalidTypeForm]
Out = Annotated[str | None, Arg("Stop: additional new local output; a private canonical copy is retained.", flags=("-o", "--out"), mcp_name="path")]


@command("media-record", help="Record video/audio and save privately on stop")
def media_record(
    agent: Agent, device: Device, action: Literal["start", "stop"], *,
    video: Annotated[bool, Arg("Start: record video; false for audio only.", cli_help="Start: audio only")] = True,
    audio: Annotated[AudioSource | None, Arg("Start: also record this sound. auto: playback, or output below Android 13; output mutes the speakers; mic is the microphone.")] = None,
    duration: Annotated[float | None, Arg("Start: stop after this long (default: until stop).", flags=("--for",), unit="seconds", gt=0, le=2**31 - 1)] = None,
    max_size: Annotated[int | None, Arg("Start: video's long edge in pixels, 1024 by default or 0 for native resolution.", ge=0, le=2**31 - 1)] = None,
    out: Out = None,
):
    """Explicit recording of an agent-owned device. Start needs scrcpy; video-only
    by default, audio needs API 30+. Stop saves SDK-verified bytes privately and says how loud
    the audio was. Never replay
    start/stop or relaunch an app on failure. Track, duration and resolution options are for start only."""
    return agent.recording(action, device, video=video, audio=audio, seconds=duration, max_size=max_size, out=out)


@command("mic", help="Play a WAV to apps as if it reached the device microphone (experimental, Android 13+, or 10+ with adb root)")
def mic(
    agent: Agent, device: Device,
    action: Annotated[Literal["play", "start", "stop", "status"], Arg(
        "play: waits until it all played; start: returns once apps hear it, so that you can act while it plays; status: how far it is; stop: ends it now.")] = "play", *,
    local: Annotated[str | None, Arg("Play and start: a 16-bit PCM WAV on this machine (mono or stereo, any sample rate, any length).", mcp_name="local_path")] = None,
    preset: Preset = "mic",
):
    """Play a WAV to apps as if someone spoke into the device microphone (experimental,
    Android 13+, or 10+ with `adb root`). An app that must already be listening (a held
    talk button, a recording screen) needs start, then your steps. An app recording with
    another preset or route hears the real microphone, so check what the app recorded."""
    if action == "play":
        return agent.play_microphone(local or "", preset, device)
    return agent.microphone(action, local, preset, device)


@mic.cli
def mic_words(
    agent: Agent, device: Device,
    local: Annotated[list[str], Arg("A 16-bit PCM WAV on this machine (mono or stereo, any rate, any length): waits until it all played; "
                                    "start: returns once apps hear it, so that you can act while it plays; status: how far it is; stop: ends it.",
                                    metavar="{WAV | start WAV | stop | status}")], *, preset: Preset = "mic",
):
    """`mic WAV` plays it: the word `play` is left out."""
    action, *files = local if len(local) > 1 or local[0] in ("start", "stop", "status") else ("play", *local)
    if action not in ("play", "start", "stop", "status") or len(files) != (action in ("play", "start")):
        raise Misuse("use `mic WAV`, `mic start WAV`, `mic status` or `mic stop`")
    if action == "play":
        return agent.play_microphone(files[0], preset, device)
    return agent.microphone(action, files[0] if files else None, preset, device)


@command("listen", help="Record what the device plays, or its microphone, and say how loud it was")
def listen(
    agent: Agent, device: Device,
    action: Annotated[Literal["start", "stop"] | None, Arg(
        "start: returns once it listens, so that you can cause the sound; stop: ends it and saves. Omit to listen for {duration}.")] = None, *,
    duration: Annotated[float | None, Arg("Without {action}: how long to listen.", flags=("--for",), unit="seconds", gt=0, le=3600)] = None,
    source: Annotated[AudioSource | None, Arg("auto (default): playback, or output below Android 13; playback: what apps play; output: everything, with the speakers muted; "
                                              "mic: the microphone, or audio injected with the mic preset.")] = None,
    out: Annotated[str | None, Arg("Additional new local output (without {action}, or with stop); a private canonical copy is retained.", flags=("-o", "--out"), mcp_name="path")] = None,
):
    """Record what the device plays, or its microphone (API 30+), and report how loud it was:
    silent, or its peak and average level. To check the sound a step causes: start, the
    step, stop. Runs alongside media_record and mic."""
    return agent.listen(action, seconds=duration, source=source, device=device, out=out)


@command("media", help="Add a photo or video to the device gallery until release")
def media(
    agent: Agent, device: Device,
    local: Annotated[str, Arg("A photo (jpg, png, gif, webp, heic, bmp) or video (mp4, 3gp, webm, mkv, mov) on this machine.", mcp_name="local_path")], *,
    name: Annotated[str | None, Arg("File name on the device; omit for the local name.")] = None,
):
    """Add a photo or video to the device gallery (Pictures/Tap or Movies/Tap, indexed so
    gallery apps and photo pickers list it) until release."""
    return agent.media(local, name, device)
