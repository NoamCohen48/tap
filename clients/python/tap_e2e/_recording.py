"""What ``Device`` and ``AsyncDevice`` share to record: requests, verified downloads and file names."""

from __future__ import annotations

import dataclasses
import hashlib
import pathlib
import uuid
from collections.abc import Callable
from typing import Any

from . import _gen as pb
from . import _audio, _proto
from ._downloads import Destination
from .errors import TapError
from .models import RecordingInfo

FORMATS = ("mp4", "mkv", "opus")


def start_request(
    identity: dict[str, str], video: bool, audio: str | None, seconds: float | None, max_size: int | None, name: str,
) -> pb.StartRecordingRequest:
    if not video and audio is None:
        raise ValueError("nothing to record: keep video or choose an audio source")
    if max_size is not None and (not video or not 0 <= max_size <= 2**31 - 1):
        raise ValueError("max_size must be a nonnegative 32-bit integer and requires video")
    return pb.StartRecordingRequest(
        video=video,
        audio_source=pb.AUDIO_SOURCE_UNSPECIFIED if audio is None else _audio.source_value(audio),
        max_duration_ms=_audio.milliseconds(seconds),
        max_size=max_size,
        name=name,
        **identity,
    )


def chosen_source(response: pb.StartRecordingResponse) -> str | None:
    return _audio.source_name(response.audio_source) if response.audio_source else None


class Download:
    """The parts of one ``StopRecording``, checked against their digest."""

    def __init__(self, serial: str, write: Callable[[bytes], object]) -> None:
        self._serial = serial
        self._write = write
        self._digest = hashlib.sha256()
        self._result: Any = None

    def add(self, part: pb.StopRecordingResponse) -> None:
        if self._result is not None:
            raise TapError(f"unexpected data after recording checksum for {self._serial}")
        if part.HasField("result"):
            self._result = part.result
        else:
            self._digest.update(part.chunk)
            self._write(part.chunk)

    def info(self) -> RecordingInfo:
        result = self._result
        if result is None or self._digest.hexdigest() != result.sha256:
            raise TapError(f"recording of {self._serial} failed its checksum")
        if result.format not in FORMATS:
            raise TapError(f"unknown recording format: {result.format}")
        return _proto.recording_info(result)


def finish(destination: Destination, info: RecordingInfo, fit_name: bool) -> RecordingInfo:
    """``fit_name``: the path gets the recording's own extension, whatever format the server recorded."""
    path = destination.finish(info.format, FORMATS) if fit_name else destination.finish()
    return dataclasses.replace(info, path=path)


class ActiveRecording:
    """The recording of a ``with device.record(path)`` block."""

    def __init__(self, audio: str | None) -> None:
        self.name = f"record-{uuid.uuid4().hex[:12]}"
        self.audio = audio
        """The audio source being recorded (the one ``auto`` chose); None without audio."""
        self.info: RecordingInfo | None = None
        """Its format, audio level and timeline; None until the block ended."""

    @property
    def path(self) -> pathlib.Path | None:
        """The saved file; None until the block ended."""
        return self.info.path if self.info is not None else None
