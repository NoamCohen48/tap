"""PCM for microphone injection: WAV decoding to the wire format, and chunking."""

from __future__ import annotations

import os
import sys
from array import array
from collections.abc import Iterable, Iterator

SAMPLE_RATE = 48_000
"""Microphone injection's wire format: 48 kHz, 2 channels, signed 16-bit little-endian."""
FRAME_BYTES = 4
MAX_CHUNK_BYTES = 32_768
MAX_SECONDS = 60
CHUNK_BYTES = SAMPLE_RATE * FRAME_BYTES // 50
"""20 ms per message: small enough that a cancelled call stops promptly."""
_PCM_SUBFORMAT = bytes.fromhex("01000000 0000 1000 8000 00aa00389b71")


def wav_to_microphone_pcm(source: str | os.PathLike[str] | bytes | bytearray | memoryview) -> bytes:
    """The PCM of a 16-bit PCM WAV file (a path, or its bytes), as 48 kHz stereo PCM16LE: what
    ``Device.inject_microphone`` sends. Convert first to refuse a bad file before a call.

    Mono is duplicated to both channels; another sample rate is resampled linearly. Anything
    but 1 or 2 channels of 16-bit integer PCM (``WAVE_FORMAT_PCM`` or its extensible form), or
    more than 60 s, is refused with ``ValueError``. A data size past the end of the file (a WAV
    written to a pipe) means "to the end".
    """
    if isinstance(source, (bytes, bytearray, memoryview)):
        data = bytes(source)
    else:
        with open(source, "rb") as stream:
            data = stream.read()
    channels, rate, pcm = _parse_wav(data)
    frames = len(pcm) // (2 * channels)
    if frames > rate * MAX_SECONDS:
        raise ValueError(f"the WAV is longer than {MAX_SECONDS} s")
    samples = array("h", pcm[: frames * 2 * channels])
    if sys.byteorder == "big":
        samples.byteswap()
    if channels == 1:
        stereo = array("h", bytes(len(samples) * 4))
        stereo[0::2] = samples
        stereo[1::2] = samples
        samples = stereo
    if rate != SAMPLE_RATE:
        samples = _resample(samples, rate)
    if sys.byteorder == "big":
        samples.byteswap()
    return samples.tobytes()


def _parse_wav(data: bytes) -> tuple[int, int, bytes]:
    """``(channels, rate, pcm)`` of a RIFF/WAVE file; the same rules as Kotlin's ``MicrophonePcm``."""
    if len(data) < 12 or data[0:4] != b"RIFF" or data[8:12] != b"WAVE":
        raise ValueError("not a RIFF/WAVE file")
    fmt: tuple[int, int, int, int] | None = None
    pcm: bytes | None = None
    offset = 12
    while offset + 8 <= len(data):
        chunk_id = data[offset : offset + 4]
        size = int.from_bytes(data[offset + 4 : offset + 8], "little")
        body = offset + 8
        if chunk_id == b"data":
            pcm = data[body : min(body + size, len(data))]
            if body + size > len(data):
                break
        elif body + size > len(data):
            break  # a truncated chunk after the audio is ignored; before it, fmt or data is missing
        elif chunk_id == b"fmt ":
            if size < 16:
                raise ValueError("fmt chunk shorter than 16 bytes")
            tag = int.from_bytes(data[body : body + 2], "little")
            if tag == 0xFFFE:  # WAVE_FORMAT_EXTENSIBLE
                if size < 40:
                    raise ValueError("extensible fmt chunk shorter than 40 bytes")
                if data[body + 24 : body + 40] != _PCM_SUBFORMAT:
                    raise ValueError("expected the extensible PCM subformat")
                tag = 1
            fmt = (
                tag,
                int.from_bytes(data[body + 2 : body + 4], "little"),
                int.from_bytes(data[body + 4 : body + 8], "little"),
                int.from_bytes(data[body + 14 : body + 16], "little"),
            )
        offset = body + size + (size & 1)
    if fmt is None:
        raise ValueError("no fmt chunk")
    tag, channels, rate, bits = fmt
    if tag != 1 or bits != 16 or channels not in (1, 2) or not 0 < rate < 2**31:
        raise ValueError(f"expected 16-bit PCM WAV with 1 or 2 channels, not format {tag}, {bits}-bit, {channels} channels")
    if pcm is None:
        raise ValueError("no data chunk")
    if len(pcm) < 2 * channels:
        raise ValueError("the WAV has no audio")
    return channels, rate, pcm


def _resample(stereo: array, rate: int) -> array:
    """Linear interpolation of interleaved stereo ``stereo`` from ``rate`` to 48 kHz."""
    frames = len(stereo) // 2
    if frames == 0:
        return stereo
    out_frames = max(1, frames * SAMPLE_RATE // rate)
    out = array("h", bytes(out_frames * 4))
    step = rate / SAMPLE_RATE
    last = frames - 1
    for i in range(out_frames):
        position = i * step
        j = min(int(position), last)
        k = min(j + 1, last)
        t = position - j
        for c in (0, 1):
            a = stereo[2 * j + c]
            out[2 * i + c] = int(a + (stereo[2 * k + c] - a) * t)
    return out


def chunks(pcm: bytes | bytearray | memoryview) -> Iterator[bytes]:
    """``pcm`` (whole frames) in 20 ms pieces; checked before the first piece is asked for."""
    view = memoryview(pcm).cast("B")
    if len(view) == 0 or len(view) % FRAME_BYTES:
        raise ValueError(f"pcm must be a non-empty run of whole {FRAME_BYTES}-byte frames, not {len(view)} bytes")
    if len(view) > SAMPLE_RATE * FRAME_BYTES * MAX_SECONDS:
        raise ValueError(f"pcm is longer than {MAX_SECONDS} s")
    return (bytes(view[offset : offset + CHUNK_BYTES]) for offset in range(0, len(view), CHUNK_BYTES))


class Source:
    """Wraps the chunks gRPC pulls on its own thread: the first failure is kept for the caller,
    who sees it instead of the call's cancellation."""

    def __init__(self, stream: Iterator[bytes]) -> None:
        self._stream = stream
        self.failure: Exception | None = None

    def __call__(self) -> Iterator[bytes]:
        try:
            yield from self._stream
        except Exception as failure:
            self.failure = failure
            raise


def checked(stream: Iterable[bytes]) -> Iterator[bytes]:
    """A caller's live chunks, refused before sending when one is not 4..32768 whole-frame bytes."""
    for chunk in stream:
        if not FRAME_BYTES <= len(chunk) <= MAX_CHUNK_BYTES or len(chunk) % FRAME_BYTES:
            raise ValueError(f"each chunk must be {FRAME_BYTES}..{MAX_CHUNK_BYTES} bytes of whole frames, not {len(chunk)}")
        yield bytes(chunk)
