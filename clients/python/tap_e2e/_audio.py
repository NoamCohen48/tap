"""Live device audio (``Device.listen_audio`` / ``AsyncDevice.listen_audio``) and an Ogg Opus
writer for what was heard."""

from __future__ import annotations

import asyncio
import os
import struct
from collections.abc import AsyncIterator, Iterator
from dataclasses import dataclass
from typing import IO, TYPE_CHECKING, Literal

import grpc

from . import _gen as pb
from .errors import TapError

if TYPE_CHECKING:
    from typing_extensions import Self

AudioSource = Literal["output", "playback", "mic"]
"""What ``listen_audio`` and ``start_recording`` capture: ``output`` (everything the device plays,
Android 11+), ``playback`` (apps' playback capture, Android 13+, which apps may exclude) or ``mic``
(the microphone; while ``inject_microphone`` runs with ``MicrophonePreset.MIC`` it hears the
injected audio)."""

SOURCES = ("output", "playback", "mic")


@dataclass(frozen=True)
class AudioStreamHeader:
    """The decoder setup a listener gets first: Opus at ``sample_rate`` Hz, ``channels`` channels."""

    stream_id: str
    clock_id: str
    """The clock of ``AudioStreamPacket.received_monotonic_ns``: the one event log entries,
    recording timelines and history use, so audio lines up with what the test did."""
    source: str
    opus_head: bytes
    """The OpusHead identification header (RFC 7845 section 5.1)."""
    sample_rate: int
    channels: int


@dataclass(frozen=True)
class AudioStreamPacket:
    """One raw Opus packet (no container) as the server received it."""

    seq: int
    """1, 2, 3, ... per stream, dropped packets included: a jump is a loss."""
    pts_us: int
    """The device's capture time; a jump beyond the previous packet's duration is a pause or a loss."""
    data: bytes
    duration_us: int
    received_monotonic_ns: int
    """Host receipt on the ``AudioStreamHeader.clock_id`` clock."""
    received_epoch_ms: int
    dropped_before: int
    """Packets this listener lost right before this one because it read too slowly. The server
    never buffers without bound: a slow reader loses packets, it does not slow the capture."""


def _header(message: pb.AudioStreamHeader) -> AudioStreamHeader:
    return AudioStreamHeader(
        stream_id=message.stream_id,
        clock_id=message.clock_id,
        source=message.source,
        opus_head=bytes(message.opus_head),
        sample_rate=message.sample_rate,
        channels=message.channels,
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


def check_source(source: str) -> str:
    if source not in SOURCES:
        raise ValueError(f"source must be one of {', '.join(SOURCES)}, not {source!r}")
    return source


def request(identity: dict[str, str], source: str) -> pb.ListenAudioRequest:
    return pb.ListenAudioRequest(source=check_source(source), **identity)


def _first_header(response: pb.ListenAudioResponse) -> AudioStreamHeader:
    if response.WhichOneof("part") != "header":
        raise TapError("the server sent audio before its header")
    return _header(response.header)


class AudioListener:
    """Live audio from an attached device (``Device.listen_audio``): ``header`` is known when it
    is returned, iterating it yields packets as the server gets them. Iteration ends when
    ``close()`` is called (from any thread); detach raises ``ServerError`` with
    ``FailureReason.UNKNOWN_ATTACHED_DEVICE``. Use it as a context manager to close it."""

    def __init__(self, call, serial: str, mapped):
        self._call = call
        self._serial = serial
        self._mapped = mapped
        self._closed = False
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

    def __iter__(self) -> Iterator[AudioStreamPacket]:
        try:
            with self._mapped():
                for response in self._call:
                    packet = _packet(response.packet)
                    self.dropped += packet.dropped_before
                    yield packet
        except Exception:
            # A closed listener ends quietly: the cancellation is its own doing.
            if not (self._closed or self._call.code() is grpc.StatusCode.CANCELLED):
                raise

    def close(self) -> None:
        """Stops listening; an iteration in progress ends."""
        self._closed = True
        self._call.cancel()

    def __enter__(self) -> Self:
        return self

    def __exit__(self, *exc) -> None:
        self.close()


class AsyncAudioListener:
    """``AudioListener`` for ``AsyncDevice.listen_audio``: ``async for packet in listener``."""

    def __init__(self, call: grpc.aio.UnaryStreamCall, serial: str, header: AudioStreamHeader, mapped):
        self._call = call
        self._serial = serial
        self._map = mapped
        self._closed = False
        self.header = header
        self.dropped = 0

    async def __aiter__(self) -> AsyncIterator[AudioStreamPacket]:
        while True:
            try:
                response = await self._call.read()
            except asyncio.CancelledError:
                if self._closed:
                    return
                raise
            except grpc.aio.AioRpcError as error:
                if self._closed or error.code() is grpc.StatusCode.CANCELLED:
                    return
                raise self._map(error) from error
            if response is grpc.aio.EOF:
                return
            packet = _packet(response.packet)
            self.dropped += packet.dropped_before
            yield packet

    def close(self) -> None:
        """Stops listening; an iteration in progress ends."""
        self._closed = True
        self._call.cancel()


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

        with device.listen_audio("output") as listener, OggOpusWriter("heard.opus", listener.header) as ogg:
            for packet in listener:
                ogg.write(packet)
                if done():
                    break

    Pauses and lost packets (a jump in the device's capture time) are filled with concealed
    20 ms frames, so the file keeps the stream's timing; at most 10 minutes per jump.
    """

    def __init__(self, target: str | os.PathLike[str] | IO[bytes], header: AudioStreamHeader):
        if not header.opus_head.startswith(b"OpusHead") or len(header.opus_head) < 19:
            raise ValueError("header.opus_head is not an OpusHead")
        self._own = isinstance(target, (str, os.PathLike))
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
