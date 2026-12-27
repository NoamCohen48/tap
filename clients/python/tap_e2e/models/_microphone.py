"""Playing audio into the microphone."""

from __future__ import annotations

import enum
from dataclasses import dataclass


class MicrophonePreset(enum.Enum):
    """Which recordings ``Device.microphone`` replaces: the capture preset (Android
    ``MediaRecorder.AudioSource``) an app opens its microphone stream with. Wherever one is
    taken its name works too, in any case: ``"voice-recognition"``."""

    MIC = "MIC"
    """``AudioSource.MIC``: what most recorders and ``SpeechRecognizer``-free apps use."""
    CAMCORDER = "CAMCORDER"
    VOICE_RECOGNITION = "VOICE_RECOGNITION"
    VOICE_COMMUNICATION = "VOICE_COMMUNICATION"
    """Calls and VoIP apps."""

    @classmethod
    def _missing_(cls, value: object) -> MicrophonePreset | None:
        if isinstance(value, str):
            return cls.__members__.get(value.replace("-", "_").upper())
        return None


class MicrophoneState(enum.Enum):
    """Where ``Device.start_microphone``'s playback is (``MicrophoneStatus.state``)."""

    IDLE = "IDLE"
    """``start_microphone`` was not called on this attachment."""
    PLAYING = "PLAYING"
    FINISHED = "FINISHED"
    """It played to its end."""
    STOPPED = "STOPPED"
    """By ``stop_microphone``."""
    FAILED = "FAILED"
    """See ``MicrophoneStatus.error``."""
    UNKNOWN = "UNKNOWN"
    """A state this client does not know: the server is newer."""


@dataclass(frozen=True)
class MicrophoneStatus:
    """The running, or else the last, playback of ``Device.start_microphone``."""

    state: MicrophoneState
    preset: MicrophonePreset | None
    frames_played: int
    frames_total: int
    clock_id: str
    """The clock of the ``*_monotonic_ns`` fields: the one event log entries and recording
    timelines use."""
    started_monotonic_ns: int | None
    ended_monotonic_ns: int | None
    """None while it plays."""
    error: str | None

    @property
    def playing(self) -> bool:
        return self.state is MicrophoneState.PLAYING

    @property
    def played(self) -> float:
        """Seconds played so far."""
        return self.frames_played / 48_000

    @property
    def total(self) -> float:
        """Seconds of audio in all."""
        return self.frames_total / 48_000
