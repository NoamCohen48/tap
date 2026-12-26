"""Screen and audio recordings, and sound played into the microphone."""

from __future__ import annotations

import contextlib
import os
import pathlib
import time
import uuid
from typing import TYPE_CHECKING, Any

from tap_e2e import Device, TapError  # pyright: ignore[reportMissingImports]

from ..output import save_private
from ..step_capture import sending
from .base import AgentBase
from .common import EXIT_USAGE, AgentError, _integer, _seconds

if TYPE_CHECKING:
    from tap_e2e import MicrophoneStatus, RecordingInfo

MAX_LISTEN_SECONDS = 3600.0
"""One waiting ``listen`` call's bound; ``listen start`` has none."""
AUDIO_SOURCES = ("auto", "playback", "output", "mic")
LISTENING = "tap-agent-listen"
"""The name of the recording between ``listen start`` and ``listen stop``."""
MEDIA_SUFFIXES = frozenset({".mp4", ".mkv", ".opus", ".ogg", ".wav"})
MICROPHONE_PRESETS = ("mic", "camcorder", "voice-recognition", "voice-communication")


def _wav(local: str | os.PathLike[str]) -> pathlib.Path:
    """``local``, checked to be a WAV the microphone takes."""
    from tap_e2e import _microphone

    source = pathlib.Path(local)
    if not source.is_file():
        raise AgentError(f"{source} is not a file", EXIT_USAGE)
    try:
        _microphone.check(source)
    except (OSError, ValueError) as error:
        raise AgentError(f"{source}: {error}", EXIT_USAGE) from None
    return source


def _microphone_text(status: MicrophoneStatus) -> str:
    preset = f" ({status.preset.name.lower().replace('_', '-')} preset)" if status.preset is not None else ""
    match status.state.name:
        case "PLAYING":
            return f"playing: {status.played:.2f}s of {status.total:.2f}s{preset}"
        case "FINISHED":
            return f"played {status.total:.2f}s into the microphone{preset}"
        case "STOPPED":
            return f"stopped after {status.played:.2f}s of {status.total:.2f}s{preset}"
        case "FAILED":
            return f"microphone injection failed after {status.played:.2f}s of {status.total:.2f}s: {status.error}"
        case _:
            return "nothing was played into the microphone"


def _capturing(source: str | None) -> str:
    """The audio source a capture started with (the one ``auto`` chose) and its side effect."""
    if source is None:
        return ""
    return f" with {source} audio" + ("; the device speakers are silent meanwhile" if source == "output" else "")


def _sound(info: RecordingInfo) -> str:
    """How loud a recording was, and what is missing in it."""
    text = ""
    level = info.audio_level
    if level is not None:
        text = f"; silent (nothing above {level.peak_dbfs:.0f} dBFS)" if level.is_silent() else f"; peak {level.peak_dbfs:.1f} dBFS, average {level.rms_dbfs:.1f} dBFS"
    if info.timeline is not None:
        for what, count in (("audio", info.timeline.audio_interruptions), ("video", info.timeline.video_interruptions)):
            if count:
                text += f"; {what} interrupted {count} time{'s' if count > 1 else ''}"
    return text


class Media(AgentBase):
    def recording(self, action: str, device: str | None = None, *, video: bool = True, audio: str | None = None, seconds: float | None = None, max_size: int | None = None, out: str | None = None) -> str:
        """Save verified recording bytes privately; never replay start/stop."""
        if action not in ("start", "stop"):
            raise AgentError("recording action must be start or stop", EXIT_USAGE)
        if not isinstance(video, bool) or audio not in (None, *AUDIO_SOURCES):
            raise AgentError(f"choose video and/or audio {', '.join(AUDIO_SOURCES)}", EXIT_USAGE)
        if action == "start":
            if out is not None or (not video and audio is None):
                raise AgentError("start needs a track; --out is only for stop", EXIT_USAGE)
            if seconds is not None:
                _seconds(seconds, 2**31 - 1)
            if max_size is not None:
                _integer(max_size, "max_size", 0, 2**31 - 1)
                if not video:
                    raise AgentError("max_size requires video", EXIT_USAGE)
        elif not video or audio is not None or seconds is not None or max_size is not None:
            raise AgentError("track, duration and resolution options are only for start", EXIT_USAGE)

        def step() -> str:
            d = self._device(device)
            if action == "start":
                chosen = self._start_recording(d, video=video, audio=audio, seconds=seconds, max_size=max_size)
                return f"recording started{_capturing(chosen)}"
            saved, info = self._stop_recording(d, "", out)
            timeline = info.timeline
            clock = f"\nclock {timeline.clock_id}: started {timeline.started_monotonic_ns}, finished {timeline.finished_monotonic_ns}" if timeline else ""
            return f"saved recording to {saved}{_sound(info)}{clock}"
        return self._run(step)

    def _start_recording(self, d: Device, **options: Any) -> str | None:
        try:
            return d.start_recording(**options)
        except TapError as error:
            name = options.get("name")
            raise self._control_failed("listen" if name else "media-record", "start", error, stops=name in (None, LISTENING)) from error

    def _stop_recording(self, d: Device, name: str, out: str | os.PathLike[str] | None) -> tuple[str, RecordingInfo]:
        """Where the recording was saved, described, and what is known of it."""
        target = pathlib.Path(out) if out is not None else None
        if target is not None and os.path.lexists(target):
            raise AgentError("local output already exists; choose a new path", EXIT_USAGE)
        # Establish a private canonical destination before stopping. A later custom-copy
        # error must not make the caller repeat the device stop to recover the artifact.
        directory = self.out_dir / f"recording-{d.serial}-{uuid.uuid4().hex}"
        directory.mkdir(mode=0o700, parents=True)
        pending = directory / "recording"
        try:
            info = d.stop_recording(to=pending, name=name)
        except (TapError, ValueError, OSError) as error:
            with contextlib.suppress(OSError):
                directory.rmdir()
            raise self._control_failed("listen" if name else "media-record", "stop", error) from error
        canonical = directory / f"recording.{info.format}"
        try:
            pending.rename(canonical)
        except OSError as error:
            raise AgentError(f"recording stopped but local artifact save failed: {error}; do not repeat stop") from error
        if target is None:
            return str(canonical), info
        # A name that says another format gets the recorded one's: a player trusts the name.
        if target.suffix.lower() in MEDIA_SUFFIXES and target.suffix.lower() != f".{info.format}":
            target = target.with_suffix(f".{info.format}")
        try:
            save_private(target, canonical)
        except OSError as error:
            raise AgentError(f"recording stopped; artifact is saved at {canonical}; custom output failed: {error}") from error
        return f"{target} (private canonical copy: {canonical})", info

    def microphone(self, action: str, local: str | os.PathLike[str] | None = None, preset: str = "mic", device: str | None = None) -> str:
        """``start``: the server plays the local 16-bit PCM WAV ``local`` (any length) to apps as
        if it reached the device microphone (experimental, Android 13+, or 10+ with
        ``adb root``); an app recording with ``preset`` hears it. Returns once apps hear it, so the
        next steps run while it plays. ``status``: how far it is. ``stop``: ends it now."""
        if action not in ("start", "stop", "status"):
            raise AgentError("mic action must be start, stop or status", EXIT_USAGE)
        if (action == "start") != (local is not None):
            raise AgentError("start takes a WAV file; stop and status take none", EXIT_USAGE)
        source = None if local is None else _wav(local)
        if preset not in MICROPHONE_PRESETS:
            raise AgentError(f"unknown preset {preset!r}; one of {', '.join(MICROPHONE_PRESETS)}", EXIT_USAGE)

        def step() -> str:
            d = self._device(device)
            if action == "status":
                return _microphone_text(d.microphone_status())
            if source is None:
                with sending():
                    return _microphone_text(d.stop_microphone())
            try:
                with sending():
                    status = d.start_microphone(source, preset)
            except ValueError as error:  # the file changed after the check
                raise AgentError(f"{source}: {error}", EXIT_USAGE) from None
            return f"playing {status.total:.2f}s into the microphone ({preset} preset); `mic status` follows it, `mic stop` ends it"

        return self._run(step)

    def play_microphone(self, local: str | os.PathLike[str], preset: str = "mic", device: str | None = None) -> str:
        """``microphone("start")``, then waits until all of it played (real time). Other steps of
        the session can run meanwhile; interrupting it stops the sound."""
        self.microphone("start", local, preset, device)

        def follow() -> str:
            d = self._device(device)
            try:
                status = d.microphone_status()
                started = status.started_monotonic_ns
                while status.playing and status.started_monotonic_ns == started:
                    time.sleep(min(max(status.total - status.played, 0.05), 0.5))
                    status = d.microphone_status()
                replaced = status.started_monotonic_ns != started
            except BaseException:
                with contextlib.suppress(Exception):
                    d.stop_microphone()
                raise
            if replaced:
                raise AgentError(f"another injection replaced {local} before it was played out")
            if status.state.name == "FAILED":
                raise AgentError(_microphone_text(status))
            return _microphone_text(status)

        return self._run(follow)

    def listen(self, action: str | None = None, *, seconds: float | None = None, source: str | None = None, device: str | None = None, out: str | os.PathLike[str] | None = None) -> str:
        """Records what the device plays, or its microphone, and says how loud it was: for
        ``seconds``, or from ``start`` until ``stop`` with other steps in between. ``start`` returns
        once the capture runs, so nothing after it is missed. Runs alongside a recording and
        ``mic``; the ``mic`` source hears audio injected with the mic preset."""
        if action not in (None, "start", "stop"):
            raise AgentError("listen action must be start or stop, or none with a duration", EXIT_USAGE)
        if source is not None and source not in AUDIO_SOURCES:
            raise AgentError(f"source must be one of {', '.join(AUDIO_SOURCES)}", EXIT_USAGE)
        if (action is None) != (seconds is not None):
            raise AgentError("give a duration, or start and later stop", EXIT_USAGE)
        if action == "stop" and source is not None:
            raise AgentError("the source is chosen at start", EXIT_USAGE)
        if action == "start" and out is not None:
            raise AgentError("the output is chosen at stop", EXIT_USAGE)
        if seconds is not None:
            _seconds(seconds, MAX_LISTEN_SECONDS)
        if out is not None and os.path.lexists(out):
            raise AgentError("local output already exists; choose a new path", EXIT_USAGE)

        def step() -> str:
            d = self._device(device)
            if action == "stop":
                saved, info = self._stop_recording(d, LISTENING, out)
                return f"saved what was heard to {saved}{_sound(info)}"
            name = LISTENING if seconds is None else f"{LISTENING}-{uuid.uuid4().hex[:8]}"
            chosen = self._start_recording(d, video=False, audio=source or "auto", seconds=seconds, name=name)
            if seconds is None:
                return f"listening{_capturing(chosen)}; `listen stop` ends it and saves what was heard"
            try:
                time.sleep(seconds)
            finally:  # also when interrupted: the recording must not go on
                saved, info = self._stop_recording(d, name, out)
            return f"heard {seconds:g}s of {chosen} audio, saved to {saved}{_sound(info)}"

        return self._run(step)
