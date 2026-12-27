"""Live device audio (``Device.listen_audio`` / ``Device.hear`` and their async forms) and the files
it is saved to."""

from __future__ import annotations

import asyncio
import math
import os
import pathlib
import struct
import sys
import threading
import time
import wave
from array import array
from collections import deque
from collections.abc import AsyncIterator, Iterator
from dataclasses import dataclass
from functools import cached_property
from typing import IO, TYPE_CHECKING, Any, Literal

import grpc

from . import _gen as pb
from .errors import TapError
from .models import AudioLevel

if TYPE_CHECKING:
    from typing_extensions import Self

AudioSource = Literal["auto", "output", "playback", "mic"]
"""What is captured: ``playback`` (what apps play; the device stays audible, apps may opt out;
Android 13+), ``output`` (everything the device plays; its speakers go quiet meanwhile; Android
11+), ``mic`` (the microphone, or the injected audio while ``microphone`` runs with
``MicrophonePreset.MIC``; Android 11+), or ``auto``: ``playback`` where the device has it, else
``output``."""

Encoding = Literal["pcm", "opus"]

SOURCES = ("auto", "output", "playback", "mic")
SAMPLE_RATES = (8_000, 12_000, 16_000, 24_000, 48_000)
READ_AHEAD_PACKETS = 50
"""Packets (1 s) a listener's reader holds for its consumer; past that the server's own 5 s
buffer fills, then packets are dropped and counted."""


@dataclass(frozen=True)
class AudioStreamHeader:
    """What a listener's packets hold: ``encoding`` audio at ``sample_rate`` Hz."""

    stream_id: str
    clock_id: str
    """The clock of every ``*_monotonic_ns`` here: the one event log entries, recording timelines
    and ``microphone`` use, so audio lines up with what the test did."""
    source: str
    """What is captured; the source ``auto`` chose."""
    opus_head: bytes
    """The OpusHead identification header (RFC 7845 section 5.1); empty for ``pcm``."""
    sample_rate: int
    channels: int
    started_monotonic_ns: int = 0
    """When this listener started."""

    @property
    def encoding(self) -> str:
        """``pcm`` or ``opus``."""
        return "opus" if self.opus_head else "pcm"


@dataclass(frozen=True)
class AudioStreamPacket:
    """20 ms of audio, usually, as the server received it."""

    seq: int
    """1, 2, 3, ... per listener, dropped packets included: a jump is a loss."""
    pts_us: int
    """The device's capture time; a jump beyond the previous packet's duration is a pause or a loss."""
    data: bytes
    """Interleaved signed 16-bit little-endian samples, or one raw Opus packet (no container)."""
    duration_us: int
    received_monotonic_ns: int
    """Host receipt on the ``AudioStreamHeader.clock_id`` clock."""
    received_epoch_ms: int
    dropped_before: int
    """Packets this listener lost right before this one because it read too slowly. The server
    never buffers without bound: a slow reader loses packets, it does not slow the capture."""


@dataclass(frozen=True)
class HeardAudio:
    """PCM heard from a device (``Device.hear`` / ``AudioListener.hear``)."""

    pcm: bytes
    """Interleaved signed 16-bit little-endian samples. Pauses and lost packets inside it are
    silence of the same length, so positions in it are times; it is shorter than asked for when
    the device sent nothing at its end."""
    sample_rate: int
    channels: int
    source: str
    clock_id: str
    started_monotonic_ns: int
    """When its first sample was received, on the ``clock_id`` clock; when listening started for
    empty audio."""
    dropped: int
    """Packets lost in it because this client read too slowly."""

    @property
    def duration(self) -> float:
        """Seconds."""
        return len(self.pcm) / (2 * self.channels * self.sample_rate)

    @cached_property
    def level(self) -> AudioLevel:
        """How loud it was."""
        samples = array("h", self.pcm)
        if sys.byteorder == "big":
            samples.byteswap()
        if not samples:
            return AudioLevel(_SILENCE_DBFS, _SILENCE_DBFS)
        return AudioLevel(
            _dbfs(max(max(samples), -min(samples))),
            _dbfs(math.sqrt(sum(sample * sample for sample in samples) / len(samples))),
        )

    @property
    def peak_dbfs(self) -> float:
        """Its loudest sample: 0 is full scale, -100 digital silence."""
        return self.level.peak_dbfs

    @property
    def rms_dbfs(self) -> float:
        """Its average loudness."""
        return self.level.rms_dbfs

    def is_silent(self, threshold_dbfs: float = -60.0) -> bool:
        """Nothing in it was as loud as ``threshold_dbfs``."""
        return self.level.is_silent(threshold_dbfs)

    def save(self, path: str | os.PathLike[str]) -> pathlib.Path:
        """Writes it as a WAV file (parent folders are created) and returns the path."""
        target = pathlib.Path(path)
        target.parent.mkdir(parents=True, exist_ok=True)
        with _WavWriter(target, self.sample_rate, self.channels) as wav:
            wav.append(self.pcm)
        return target


_SILENCE_DBFS = -100.0


def _dbfs(value: float) -> float:
    return max(_SILENCE_DBFS, 20 * math.log10(value / 32_768)) if value > 0 else _SILENCE_DBFS


class _Pcm:
    """Joins PCM packets, with silence where the device's capture time jumps."""

    def __init__(self, header: AudioStreamHeader) -> None:
        self._header = header
        self._next_pts: int | None = None
        self.dropped = 0
        self.started_ns = 0

    def add(self, packet: AudioStreamPacket) -> bytes:
        silence = b""
        if self._next_pts is None:
            self.started_ns = packet.received_monotonic_ns
        else:
            gap = min(packet.pts_us - self._next_pts, _MAX_FILL_US)
            if gap >= 20_000:
                silence = bytes(gap * self._header.sample_rate // 1_000_000 * 2 * self._header.channels)
        self.dropped += packet.dropped_before
        self._next_pts = packet.pts_us + packet.duration_us
        return silence + packet.data

    def heard(self, pcm: bytes) -> HeardAudio:
        header = self._header
        return HeardAudio(
            pcm, header.sample_rate, header.channels, header.source, header.clock_id,
            self.started_ns or header.started_monotonic_ns, self.dropped,
        )


class _WavWriter:
    """A PCM WAV file written as it comes; its sizes are filled in when closed."""

    def __init__(self, path: pathlib.Path, sample_rate: int, channels: int, pcm: _Pcm | None = None) -> None:
        self._wav: wave.Wave_write = wave.open(str(path), "wb")
        self._wav.setnchannels(channels)
        self._wav.setsampwidth(2)
        self._wav.setframerate(sample_rate)
        self._pcm = pcm

    def append(self, pcm: bytes) -> None:
        self._wav.writeframesraw(pcm)

    def write(self, packet: AudioStreamPacket) -> None:
        assert self._pcm is not None
        self.append(self._pcm.add(packet))

    def __enter__(self) -> Self:
        return self

    def __exit__(self, *exc) -> None:
        self._wav.close()


def _writer(path: str | os.PathLike[str], header: AudioStreamHeader) -> _WavWriter | OggOpusWriter:
    """The file writer for what ``header`` describes; ``ValueError`` when the name says another format."""
    target = pathlib.Path(path)
    allowed = (".wav",) if header.encoding == "pcm" else (".opus", ".ogg")
    if target.suffix.lower() not in allowed:
        raise ValueError(f"{header.encoding} audio is saved as {' or '.join(allowed)}, not {target.name!r}")
    if header.encoding == "opus":
        return OggOpusWriter(target, header)
    target.parent.mkdir(parents=True, exist_ok=True)
    return _WavWriter(target, header.sample_rate, header.channels, _Pcm(header))


def _header(message: pb.AudioStreamHeader) -> AudioStreamHeader:
    return AudioStreamHeader(
        stream_id=message.stream_id,
        clock_id=message.clock_id,
        source=source_name(message.source),
        opus_head=bytes(message.opus_head),
        sample_rate=message.sample_rate,
        channels=message.channels,
        started_monotonic_ns=message.started_monotonic_ns,
    )


def _packet(message: pb.AudioStreamPacket) -> AudioStreamPacket:
    return AudioStreamPacket(
        seq=message.seq,
        pts_us=message.pts_us,
        data=bytes(message.data),
        duration_us=message.duration_us,
        received_monotonic_ns=message.received_monotonic_ns,
        received_epoch_ms=message.received_epoch_ms,
        dropped_before=message.dropped_before,
    )


def source_value(source: str) -> int:
    """The wire value of a source's name; ``ValueError`` for another."""
    if source not in SOURCES:
        raise ValueError(f"the audio source must be one of {', '.join(SOURCES)}, not {source!r}")
    return pb.AudioSource.Value(f"AUDIO_SOURCE_{source.upper()}")


def source_name(value: int) -> str:
    """The name of a source; ``unknown`` for one of a newer server."""
    try:
        return pb.AudioSource.Name(value).removeprefix("AUDIO_SOURCE_").lower()
    except ValueError:
        return "unknown"


def milliseconds(seconds: float | None) -> int:
    """A time limit on the wire: 0 for none, at least 1; ``ValueError`` unless it is positive."""
    if seconds is None:
        return 0
    if not 0 < seconds < 2**31:
        raise ValueError(f"seconds must be positive, not {seconds}")
    return math.ceil(seconds * 1000)


def request(
    identity: dict[str, str], source: str, seconds: float | None = None, encoding: str = "pcm",
    sample_rate: int = 48_000, channels: int = 2,
) -> pb.ListenAudioRequest:
    if encoding not in ("pcm", "opus"):
        raise ValueError(f"encoding must be pcm or opus, not {encoding!r}")
    if encoding == "opus" and (sample_rate, channels) != (48_000, 2):
        raise ValueError("opus is always 48000 Hz stereo; ask for pcm to choose")
    if sample_rate not in SAMPLE_RATES:
        raise ValueError(f"sample_rate must be one of {', '.join(map(str, SAMPLE_RATES))}, not {sample_rate}")
    if channels not in (1, 2):
        raise ValueError(f"channels must be 1 or 2, not {channels}")
    return pb.ListenAudioRequest(
        source=source_value(source),
        max_duration_ms=milliseconds(seconds),
        pcm=pb.PcmFormat(sample_rate=sample_rate, channels=channels) if encoding == "pcm" else None,
        **identity,
    )


def _first_header(response: pb.ListenAudioResponse) -> AudioStreamHeader:
    if response.WhichOneof("part") != "header":
        raise TapError("the server sent audio before its header")
    return _header(response.header)


_ENDED = object()


class AudioListener:
    """Live audio from an attached device (``Device.listen_audio``): ``hear`` the next seconds,
    ``save`` it to a file, or iterate it for packets as the server gets them. All of them read the
    same stream: each takes what the one before left.

    It ends after the ``seconds`` it was opened for or ``close()`` (from any thread; use it as a
    context manager). Detach raises ``ServerError`` with ``FailureReason.UNKNOWN_ATTACHED_DEVICE``,
    a capture that failed ``AUDIO_CAPTURE``."""

    def __init__(self, call, serial: str, mapped):
        self._call = call
        self._serial = serial
        self._mapped = mapped
        self._closed = False
        self._changed = threading.Condition()
        self._packets: deque[AudioStreamPacket] = deque()
        self._end: object = None  # _ENDED, or why the stream failed
        self.dropped = 0
        """Packets lost so far because this listener read too slowly."""
        try:
            with mapped():
                self.header = _first_header(next(call))
        except StopIteration:
            raise TapError(f"audio from {serial} ended before it started") from None
        except BaseException:
            call.cancel()
            raise
        threading.Thread(target=self._receive, name=f"tap-listen-{serial}", daemon=True).start()

    def _receive(self) -> None:
        end: object = _ENDED
        try:
            with self._mapped():
                for response in self._call:
                    with self._changed:
                        self._changed.wait_for(lambda: self._closed or len(self._packets) < READ_AHEAD_PACKETS)
                        self._packets.append(_packet(response.packet))
                        self._changed.notify_all()
        except Exception as error:
            end = error
        with self._changed:
            self._end = end
            self._changed.notify_all()

    def _next(self, deadline: float | None) -> AudioStreamPacket | None:
        """The next packet; None at the end of the stream or at ``deadline`` (``time.monotonic``)."""
        with self._changed:
            timeout = None if deadline is None else max(0.0, deadline - time.monotonic())
            self._changed.wait_for(lambda: self._closed or self._packets or self._end is not None, timeout)
            # A closed listener ends quietly: the cancellation is its own doing.
            if self._closed:
                return None
            if self._packets:
                packet = self._packets.popleft()
                self._changed.notify_all()
                self.dropped += packet.dropped_before
                return packet
            if isinstance(self._end, BaseException):
                raise self._end
            return None

    def _until(self, seconds: float | None) -> Iterator[AudioStreamPacket]:
        deadline = None if seconds is None else time.monotonic() + milliseconds(seconds) / 1000
        while deadline is None or time.monotonic() < deadline:
            packet = self._next(deadline)
            if packet is None:
                return
            yield packet

    def __iter__(self) -> Iterator[AudioStreamPacket]:
        return self._until(None)

    def hear(self, seconds: float | None = None) -> HeardAudio:
        """What the device played since listening started, or since the last read, up to
        ``seconds`` from now; without ``seconds``, up to the end of the stream::

            with device.listen_audio() as listener:
                app.element(res("play")).tap()
                assert not listener.hear(3).is_silent()

        It holds all of it in memory: use ``save`` for hours of audio. Between reads the last
        five seconds or so are kept; what came before is counted in ``dropped``."""
        if self.header.encoding != "pcm":
            raise ValueError('hear needs PCM: listen_audio(encoding="pcm")')
        joined, pcm = _Pcm(self.header), bytearray()
        for packet in self._until(seconds):
            pcm += joined.add(packet)
        return joined.heard(bytes(pcm))

    def save(self, path: str | os.PathLike[str], seconds: float | None = None) -> pathlib.Path:
        """Writes what it hears to ``path`` as it comes, for ``seconds`` or else until the stream
        ends or another thread closes the listener: a ``.wav`` file, or ``.opus`` with
        ``encoding="opus"``. Pauses are kept, as silence. Returns the path; memory stays flat."""
        milliseconds(seconds)
        with _writer(path, self.header) as writer:
            for packet in self._until(seconds):
                writer.write(packet)
        return pathlib.Path(path)

    def close(self) -> None:
        """Stops listening; a read in progress ends."""
        with self._changed:
            self._closed = True
            self._changed.notify_all()
        self._call.cancel()

    def __enter__(self) -> Self:
        return self

    def __exit__(self, *exc) -> None:
        self.close()


class AsyncAudioListener:
    """``AudioListener`` for ``AsyncDevice.listen_audio``: ``async for packet in listener``,
    ``await listener.hear(3)``, ``await listener.save("heard.wav")``."""

    def __init__(self, call: grpc.aio.UnaryStreamCall, serial: str, header: AudioStreamHeader, mapped):
        self._call = call
        self._serial = serial
        self._map = mapped
        self._closed = False
        self._packets: asyncio.Queue[Any] = asyncio.Queue(READ_AHEAD_PACKETS)
        self._end: object = None
        self.header = header
        self.dropped = 0
        # Cancelling a grpc read cancels the call, so a timed read waits on this task's queue.
        self._reader = asyncio.ensure_future(self._receive())

    async def _receive(self) -> None:
        end: object = _ENDED
        try:
            while (response := await self._call.read()) is not grpc.aio.EOF:
                await self._packets.put(_packet(response.packet))
        except grpc.aio.AioRpcError as error:
            end = self._map(error)
            end.__cause__ = error
        except asyncio.CancelledError:
            if not self._closed:
                end = TapError(f"listening to {self._serial} was stopped")
        except Exception as error:
            end = error
        self._end = end
        if not self._closed:
            await self._packets.put(_ENDED)

    async def _next(self, deadline: float | None) -> AudioStreamPacket | None:
        if self._closed:
            return None
        if self._end is None or not self._packets.empty():
            timeout = None if deadline is None else max(0.0, deadline - time.monotonic())
            try:
                packet = await asyncio.wait_for(self._packets.get(), timeout)
            except asyncio.TimeoutError:
                return None
            if self._closed:
                return None
            if packet is not _ENDED:
                self.dropped += packet.dropped_before
                return packet
        if isinstance(self._end, BaseException):
            raise self._end
        return None

    async def _until(self, seconds: float | None) -> AsyncIterator[AudioStreamPacket]:
        deadline = None if seconds is None else time.monotonic() + milliseconds(seconds) / 1000
        while deadline is None or time.monotonic() < deadline:
            packet = await self._next(deadline)
            if packet is None:
                return
            yield packet

    def __aiter__(self) -> AsyncIterator[AudioStreamPacket]:
        return self._until(None)

    async def hear(self, seconds: float | None = None) -> HeardAudio:
        """What the device played since listening started, or since the last read, up to
        ``seconds`` from now; see ``AudioListener.hear``."""
        if self.header.encoding != "pcm":
            raise ValueError('hear needs PCM: listen_audio(encoding="pcm")')
        joined, pcm = _Pcm(self.header), bytearray()
        async for packet in self._until(seconds):
            pcm += joined.add(packet)
        return joined.heard(bytes(pcm))

    async def save(self, path: str | os.PathLike[str], seconds: float | None = None) -> pathlib.Path:
        """Writes what it hears to ``path`` as it comes; see ``AudioListener.save``."""
        milliseconds(seconds)
        with _writer(path, self.header) as writer:
            async for packet in self._until(seconds):
                writer.write(packet)
        return pathlib.Path(path)

    def close(self) -> None:
        """Stops listening; a read in progress ends."""
        self._closed = True
        self._call.cancel()
        self._reader.cancel()
        while not self._packets.empty():
            self._packets.get_nowait()
        self._packets.put_nowait(_ENDED)


_SILENT_FRAME = bytes([0xFC])
"""A 20 ms 48 kHz stereo CELT TOC with no frame data: decoders conceal it (RFC 6716 §3.2.1)."""
_MAX_FILL_US = 600_000_000


def _crc_table() -> list[int]:
    table = []
    for byte in range(256):
        crc = byte << 24
        for _ in range(8):
            crc = ((crc << 1) ^ 0x04C11DB7) if crc & 0x80000000 else crc << 1
        table.append(crc & 0xFFFFFFFF)
    return table


_CRC = _crc_table()


def _ogg_crc(data: bytes) -> int:
    crc = 0
    for byte in data:
        crc = ((crc << 8) & 0xFFFFFFFF) ^ _CRC[((crc >> 24) ^ byte) & 0xFF]
    return crc


class OggOpusWriter:
    """Writes what a listener heard as an Ogg Opus file (RFC 7845) any player opens::

        with device.listen_audio(encoding="opus") as listener, OggOpusWriter(stream, listener.header) as ogg:
            for packet in listener:
                ogg.write(packet)

    ``AudioListener.save`` does this for a path.

    Pauses and lost packets (a jump in the device's capture time) are filled with concealed
    20 ms frames, so the file keeps the stream's timing; at most 10 minutes per jump.
    """

    def __init__(self, target: str | os.PathLike[str] | IO[bytes], header: AudioStreamHeader):
        if not header.opus_head.startswith(b"OpusHead") or len(header.opus_head) < 19:
            raise ValueError('header.opus_head is not an OpusHead; listen with encoding="opus"')
        self._own = isinstance(target, (str, os.PathLike))
        if isinstance(target, (str, os.PathLike)):
            pathlib.Path(target).parent.mkdir(parents=True, exist_ok=True)
        self._file: IO[bytes] = open(target, "wb") if isinstance(target, (str, os.PathLike)) else target  # noqa: SIM115
        self._serial = int.from_bytes(header.stream_id.encode()[:4].ljust(4, b"\0"), "little")
        self._sequence = 0
        self._granule = 0
        self._held: tuple[bytes, int] | None = None
        self._next_pts: int | None = None
        self.packets = 0
        """Packets written, fill frames included."""
        self._page(header.opus_head, 0, 0x02)
        vendor = b"tap"
        self._page(b"OpusTags" + struct.pack("<I", len(vendor)) + vendor + struct.pack("<I", 0), 0, 0)

    def write(self, packet: AudioStreamPacket) -> None:
        """Appends one packet, after filling any gap since the previous one."""
        if self._next_pts is not None:
            gap = min(packet.pts_us - self._next_pts, _MAX_FILL_US)
            while gap >= 20_000:
                self._append(_SILENT_FRAME, 960)
                gap -= 20_000
        self._append(packet.data, max(1, packet.duration_us * 48 // 1000))
        self._next_pts = packet.pts_us + packet.duration_us

    def _append(self, data: bytes, samples: int) -> None:
        if self._held is not None:
            self._granule += self._held[1]
            self._page(self._held[0], self._granule, 0)
        self._held = (data, samples)
        self.packets += 1

    def close(self) -> None:
        """Writes the last page (end of stream) and closes a file this writer opened."""
        if self._file.closed:
            return
        try:
            if self._held is not None:
                self._granule += self._held[1]
                self._page(self._held[0], self._granule, 0x04)
                self._held = None
            else:
                self._page(b"", self._granule, 0x04)
            self._file.flush()
        finally:
            if self._own:
                self._file.close()

    def _page(self, data: bytes, granule: int, flags: int) -> None:
        lacing = [255] * (len(data) // 255) + [len(data) % 255]
        if not data:
            lacing = []
        if len(lacing) > 255:
            raise ValueError("an Opus packet larger than one Ogg page")
        head = struct.pack("<4sBBqIII", b"OggS", 0, flags, granule, self._serial, self._sequence, 0) + bytes([len(lacing), *lacing])
        page = bytearray(head + data)
        struct.pack_into("<I", page, 22, _ogg_crc(bytes(page)))
        self._file.write(page)
        self._sequence += 1

    def __enter__(self) -> Self:
        return self

    def __exit__(self, *exc) -> None:
        self.close()
