"""PCM for microphone injection: streaming WAV decoding to the wire format, chunking, and the
open microphone (``Device.microphone`` / ``AsyncDevice.microphone``)."""

from __future__ import annotations

import asyncio
import io
import os
import queue
import sys
import threading
from array import array
from collections.abc import AsyncIterable, Callable, Iterable, Iterator
from typing import IO, TYPE_CHECKING, Any

from . import _gen as pb

if TYPE_CHECKING:
    import grpc

SAMPLE_RATE = 48_000
"""Microphone injection's wire format: 48 kHz, 2 channels, signed 16-bit little-endian."""
FRAME_BYTES = 4
MAX_CHUNK_BYTES = 32_768
CHUNK_BYTES = SAMPLE_RATE * FRAME_BYTES // 50
"""20 ms per message: small enough that a cancelled call stops promptly."""
QUEUE_CHUNKS = 25
"""An open microphone's local queue (0.5 s of 20 ms chunks). Together with gRPC flow control it
bounds how far ``write`` runs ahead of the device's real-time playback."""
_READ_FRAMES = SAMPLE_RATE // 10
"""Input frames a WAV is read in: memory stays flat whatever its duration."""
_PCM_SUBFORMAT = bytes.fromhex("01000000 0000 1000 8000 00aa00389b71")
_END = object()


class WavReader:
    """A 16-bit PCM WAV read incrementally as 48 kHz stereo PCM16LE chunks: the header is checked
    when constructed (``ValueError``), the audio converted as it is read, so memory does not grow
    with the file's duration. Mono is duplicated to both channels; another sample rate is
    resampled linearly. A data size past the end of the file (a WAV written to a pipe) means "to
    the end". A stream that cannot seek must have its ``fmt`` chunk before ``data``."""

    def __init__(self, stream: IO[bytes], *, close: bool = False) -> None:
        self._stream = stream
        self._close = close
        try:
            self.channels, self.rate, self._remaining = _parse_header(stream)
            self._converter = _Converter(self.channels, self.rate)
            # The first block is read now, so a WAV without audio fails before anything is sent.
            self._first: bytes | None = self._read_block()
            if len(self._first) < 2 * self.channels:
                raise ValueError("the WAV has no audio")
        except BaseException:
            self.close()
            raise

    @classmethod
    def open(cls, source: str | os.PathLike[str] | bytes | bytearray | memoryview) -> WavReader:
        """A reader of the file at ``source``, or of a WAV's bytes."""
        if isinstance(source, (bytes, bytearray, memoryview)):
            return cls(io.BytesIO(bytes(source)))
        return cls(open(source, "rb"), close=True)

    def _read_block(self) -> bytes:
        size = _READ_FRAMES * 2 * self.channels
        if self._remaining is not None:
            size = min(size, self._remaining)
        data = self._stream.read(size) if size > 0 else b""
        if self._remaining is not None:
            self._remaining -= len(data)
        return data

    def chunks(self, size: int = CHUNK_BYTES) -> Iterator[bytes]:
        """The converted PCM in pieces of ``size`` bytes (the last may be shorter); closes the
        file when exhausted or closed."""
        pending = bytearray()
        try:
            leftover = b""
            while True:
                block = self._first if self._first is not None else self._read_block()
                self._first = None
                if not block:
                    break
                block = leftover + block
                whole = len(block) - len(block) % (2 * self.channels)
                leftover = block[whole:]
                pending += self._converter.feed(block[:whole])
                while len(pending) >= size:
                    yield bytes(pending[:size])
                    del pending[:size]
            pending += self._converter.flush()
            while pending:
                yield bytes(pending[:size])
                del pending[:size]
        finally:
            self.close()

    def close(self) -> None:
        if self._close:
            self._stream.close()


def _parse_header(stream: IO[bytes]) -> tuple[int, int, int | None]:
    """``(channels, rate, data bytes)`` of a RIFF/WAVE, leaving ``stream`` at the audio. The same
    rules as Kotlin's ``MicrophonePcm``."""
    riff = stream.read(12)
    if len(riff) < 12 or riff[0:4] != b"RIFF" or riff[8:12] != b"WAVE":
        raise ValueError("not a RIFF/WAVE file")
    seekable = _seekable(stream)
    total = stream.seek(0, io.SEEK_END) if seekable else None
    fmt: tuple[int, int, int, int] | None = None
    data: tuple[int, int] | None = None
    offset = 12
    while True:
        if seekable:
            stream.seek(offset)
        header = stream.read(8)
        if len(header) < 8:
            break
        chunk_id, size = header[0:4], int.from_bytes(header[4:8], "little")
        body = offset + 8
        if chunk_id == b"data":
            data = (body, size)
            if total is None or body + size > total:
                break
        elif total is not None and body + size > total:
            break  # a truncated chunk after the audio is ignored; before it, fmt or data is missing
        elif chunk_id == b"fmt ":
            fmt = _parse_fmt(stream.read(size), size)
            if not seekable and size & 1:
                stream.read(1)
        elif not seekable:
            _skip(stream, size + (size & 1))
        offset = body + size + (size & 1)
    if fmt is None:
        raise ValueError("no fmt chunk")
    tag, channels, rate, bits = fmt
    if tag != 1 or bits != 16 or channels not in (1, 2) or not 0 < rate < 2**31:
        raise ValueError(f"expected 16-bit PCM WAV with 1 or 2 channels, not format {tag}, {bits}-bit, {channels} channels")
    if data is None:
        raise ValueError("no data chunk")
    if seekable:
        stream.seek(data[0])
    return channels, rate, data[1]


def _parse_fmt(body: bytes, size: int) -> tuple[int, int, int, int]:
    if size < 16 or len(body) < 16:
        raise ValueError("fmt chunk shorter than 16 bytes")
    tag = int.from_bytes(body[0:2], "little")
    if tag == 0xFFFE:  # WAVE_FORMAT_EXTENSIBLE
        if size < 40 or len(body) < 40:
            raise ValueError("extensible fmt chunk shorter than 40 bytes")
        if body[24:40] != _PCM_SUBFORMAT:
            raise ValueError("expected the extensible PCM subformat")
        tag = 1
    return (
        tag,
        int.from_bytes(body[2:4], "little"),
        int.from_bytes(body[4:8], "little"),
        int.from_bytes(body[14:16], "little"),
    )


def _seekable(stream: IO[bytes]) -> bool:
    try:
        return stream.seekable()
    except (AttributeError, ValueError, OSError):
        return False


def _skip(stream: IO[bytes], size: int) -> None:
    while size > 0:
        read = stream.read(min(size, 1 << 16))
        if not read:
            return
        size -= len(read)


class _Converter:
    """Interleaved 16-bit input frames to 48 kHz stereo PCM16LE, block by block. Resampling is
    linear interpolation, exactly as converting the whole file at once would give: output frame
    ``i`` sits at input position ``i * rate / 48000``, and there are ``frames * 48000 // rate`` of
    them (at least one)."""

    def __init__(self, channels: int, rate: int) -> None:
        self.channels = channels
        self.rate = rate
        self.step = rate / SAMPLE_RATE
        self.window = array("h")  # stereo input frames from global index ``base`` on
        self.base = 0
        self.total = 0  # input frames seen
        self.out = 0  # output frames produced

    def feed(self, pcm: bytes) -> bytes:
        samples = array("h", pcm)
        if sys.byteorder == "big":
            samples.byteswap()
        if self.channels == 1:
            stereo = array("h", bytes(len(samples) * 4))
            stereo[0::2] = samples
            stereo[1::2] = samples
            samples = stereo
        self.total += len(samples) // 2
        if self.rate == SAMPLE_RATE:
            self.out += len(samples) // 2
            return self._bytes(samples)
        self.window += samples
        return self._emit(final=False)

    def flush(self) -> bytes:
        if self.rate == SAMPLE_RATE:
            return b""
        return self._emit(final=True)

    def _emit(self, final: bool) -> bytes:
        window, base, step, total, rate = self.window, self.base, self.step, self.total, self.rate
        if final:
            limit = max(1, total * SAMPLE_RATE // rate) if total else 0
        else:
            limit = total * SAMPLE_RATE // rate
        last = total - 1
        out = array("h")
        i = self.out
        while i < limit:
            position = i * step
            j = int(position)
            if not final and j + 1 > last:
                break
            j = min(j, last)
            k = min(j + 1, last)
            t = position - j
            a, b = 2 * (j - base), 2 * (k - base)
            left, right = window[a], window[a + 1]
            out.append(int(left + (window[b] - left) * t))
            out.append(int(right + (window[b + 1] - right) * t))
            i += 1
        self.out = i
        keep = min(int(i * step), last if last >= 0 else 0)
        if keep > base:
            del window[: 2 * (keep - base)]
            self.base = keep
        return self._bytes(out)

    @staticmethod
    def _bytes(samples: array) -> bytes:
        if sys.byteorder == "big":
            samples.byteswap()
        return samples.tobytes()


def wav_to_microphone_pcm(source: str | os.PathLike[str] | bytes | bytearray | memoryview) -> bytes:
    """The PCM of a 16-bit PCM WAV file (a path, or its bytes), as 48 kHz stereo PCM16LE: what
    ``Device.inject_microphone`` sends. Convert first to refuse a bad file before a call;
    ``inject_microphone`` itself converts a path as it streams it, without holding the whole
    file in memory.

    Mono is duplicated to both channels; another sample rate is resampled linearly. Anything
    but 1 or 2 channels of 16-bit integer PCM (``WAVE_FORMAT_PCM`` or its extensible form) is
    refused with ``ValueError``. A data size past the end of the file (a WAV written to a pipe)
    means "to the end". There is no length limit.
    """
    return b"".join(WavReader.open(source).chunks(1 << 20))


def chunks(pcm: bytes | bytearray | memoryview) -> Iterator[bytes]:
    """``pcm`` (whole frames) in 20 ms pieces; checked before the first piece is asked for."""
    view = memoryview(pcm).cast("B")
    if len(view) == 0 or len(view) % FRAME_BYTES:
        raise ValueError(f"pcm must be a non-empty run of whole {FRAME_BYTES}-byte frames, not {len(view)} bytes")
    return (bytes(view[offset : offset + CHUNK_BYTES]) for offset in range(0, len(view), CHUNK_BYTES))


def pieces(pcm: bytes | bytearray | memoryview) -> list[bytes]:
    """One ``write``'s PCM split into wire chunks; ``ValueError`` unless it is whole frames."""
    view = memoryview(pcm).cast("B")
    if len(view) % FRAME_BYTES:
        raise ValueError(f"pcm must be whole {FRAME_BYTES}-byte frames, not {len(view)} bytes")
    return [bytes(view[offset : offset + CHUNK_BYTES]) for offset in range(0, len(view), CHUNK_BYTES)]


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


def header(device: Any, preset: Any) -> pb.InjectMicrophoneRequest:
    from .models import MicrophonePreset

    return pb.InjectMicrophoneRequest(header=pb.InjectMicrophoneHeader(
        client_connection_id=device.owner_connection.id,
        attached_device_id=device.attached_device_id,
        preset=pb.MicrophonePreset.Value(f"MICROPHONE_PRESET_{MicrophonePreset(preset).value}"),
    ))


def _stopped(serial: str) -> Exception:
    from .errors import TapError

    return TapError(f"microphone injection on {serial} was stopped")


class Microphone:
    """An open microphone injection on one device (``Device.microphone``): ``write`` PCM as it
    becomes available, for as long as needed, then leave the ``with`` block (or ``close()``) to
    play out what was written. Between writes the device plays silence, and the app keeps
    hearing this input, not the real microphone, until the call ends.

    ``write`` blocks while the device is behind: gRPC flow control and a 0.5 s local queue hold
    a faster producer back to real time, so nothing buffers without bound. An exception in the
    ``with`` block, ``abort()``, ``detach()`` or a lost connection stops the audio at once and
    drops what was not played yet.
    """

    def __init__(self, serial: str, start: Callable[[Iterator[pb.InjectMicrophoneRequest]], grpc.Future],
                 first: pb.InjectMicrophoneRequest, mapped: Callable[[], Any]) -> None:
        self.serial = serial
        self.frames: int | None = None
        """Frames the device played, once the microphone was closed normally."""
        self._queue: queue.Queue[object] = queue.Queue(maxsize=QUEUE_CHUNKS)
        self._closed = threading.Event()
        self._written = 0
        self._mapped = mapped
        self._future: grpc.Future | None = None
        self._future = start(self._requests(first))

    def _requests(self, first: pb.InjectMicrophoneRequest) -> Iterator[pb.InjectMicrophoneRequest]:
        yield first
        while True:
            try:
                item = self._queue.get(timeout=0.1)
            except queue.Empty:
                if self._future is not None and self._future.done():
                    return
                continue
            if item is _END:
                return
            yield pb.InjectMicrophoneRequest(pcm=item)

    def write(self, pcm: bytes | bytearray | memoryview) -> None:
        """Queue ``pcm`` (48 kHz stereo signed 16-bit little-endian, whole 4-byte frames, any
        length) to play after what was written before. Blocks while the device is behind real
        time. Raises the call's error once it failed, ``ValueError`` for a partial frame."""
        if self._closed.is_set():
            raise ValueError("the microphone is closed")
        for piece in pieces(pcm):
            self._put(piece)
            self._written += len(piece) // FRAME_BYTES

    def _put(self, item: object) -> None:
        assert self._future is not None
        while True:
            if self._future.done():
                self._result()
                raise ValueError("the microphone call ended")
            try:
                self._queue.put(item, timeout=0.1)
                return
            except queue.Full:
                continue

    def close(self) -> int:
        """End the input, wait until every written frame played, and return the frame count
        (0, and nothing started on the device, when nothing was written). Idempotent."""
        if self.frames is not None:
            return self.frames
        if self._closed.is_set():
            raise _stopped(self.serial)
        self._closed.set()
        assert self._future is not None
        if self._written == 0:
            self._future.cancel()
            self.frames = 0
            return 0
        self._put(_END)
        self.frames = int(self._result().frames)
        return self.frames

    def abort(self) -> None:
        """Stop at once and drop what was not played yet. Idempotent."""
        self._closed.set()
        if self._future is not None:
            self._future.cancel()

    def _result(self) -> Any:
        import grpc

        assert self._future is not None
        with self._mapped():
            try:
                return self._future.result()
            except grpc.FutureCancelledError:
                raise _stopped(self.serial) from None

    def __enter__(self) -> Microphone:
        return self

    def __exit__(self, kind: object, error: object, traceback: object) -> None:
        if kind is not None:
            self.abort()
        else:
            self.close()


class AsyncMicrophone:
    """``Microphone`` for ``AsyncDevice.microphone``: ``await mic.write(pcm)`` inside
    ``async with``. The same rules: silence between writes, ``write`` waits while the device is
    behind real time, leaving the block normally plays out what was written, an exception or
    cancellation stops at once."""

    def __init__(self, serial: str, call: Any, queue_: asyncio.Queue[object], on_done: Callable[[], None]) -> None:
        self.serial = serial
        self.frames: int | None = None
        """Frames the device played, once the microphone was closed normally."""
        self._call = call
        self._queue = queue_
        self._task: asyncio.Future[Any] = asyncio.ensure_future(call)
        self._task.add_done_callback(lambda _: on_done())
        self._written = 0
        self._closed = False

    @staticmethod
    async def requests(first: pb.InjectMicrophoneRequest, queue_: asyncio.Queue[object]):
        yield first
        while True:
            item = await queue_.get()
            if item is _END:
                return
            yield pb.InjectMicrophoneRequest(pcm=item)

    async def write(self, pcm: bytes | bytearray | memoryview) -> None:
        """Queue ``pcm`` (whole 4-byte frames, any length) after what was written before; waits
        while the device is behind real time. Raises the call's error once it failed."""
        if self._closed:
            raise ValueError("the microphone is closed")
        for piece in pieces(pcm):
            await self._put(piece)
            self._written += len(piece) // FRAME_BYTES

    async def _put(self, item: object) -> None:
        if self._task.done():
            await self._result()
            raise ValueError("the microphone call ended")
        put = asyncio.ensure_future(self._queue.put(item))
        try:
            await asyncio.wait({put, self._task}, return_when=asyncio.FIRST_COMPLETED)
        finally:
            if not put.done():
                put.cancel()
        if not put.done() or put.cancelled():
            await self._result()
            raise ValueError("the microphone call ended")

    async def close(self) -> int:
        """End the input, wait until every written frame played, and return the frame count (0
        when nothing was written). Idempotent."""
        if self.frames is not None:
            return self.frames
        if self._closed:
            raise _stopped(self.serial)
        self._closed = True
        if self._written == 0:
            self._call.cancel()
            self.frames = 0
            return 0
        await self._put(_END)
        self.frames = int((await self._result()).frames)
        return self.frames

    def abort(self) -> None:
        """Stop at once and drop what was not played yet. Idempotent."""
        self._closed = True
        self._call.cancel()

    async def _result(self) -> Any:
        import grpc

        from .client import _map_rpc_error

        try:
            return await asyncio.shield(self._task)
        except asyncio.CancelledError:
            if self._task.cancelled():
                raise _stopped(self.serial) from None
            raise
        except grpc.aio.AioRpcError as error:
            raise _map_rpc_error(error, self.serial) from error

    async def __aenter__(self) -> AsyncMicrophone:
        return self

    async def __aexit__(self, kind: object, error: object, traceback: object) -> None:
        if kind is not None:
            self.abort()
        else:
            await self.close()


async def feed(mic: AsyncMicrophone, audio: Any) -> None:
    """Writes ``audio`` (a WAV path, PCM bytes, or a sync/async iterable of chunks) to ``mic``;
    a WAV is read and converted on a worker thread, chunk by chunk."""
    if isinstance(audio, (str, os.PathLike)):
        reader = await asyncio.to_thread(WavReader.open, audio)
        stream = reader.chunks()
        try:
            while (chunk := await asyncio.to_thread(next, stream, None)) is not None:
                await mic.write(chunk)
        finally:
            await asyncio.to_thread(stream.close)
    elif isinstance(audio, (bytes, bytearray, memoryview)):
        for chunk in chunks(audio):
            await mic.write(chunk)
    elif isinstance(audio, AsyncIterable):
        async for chunk in audio:
            await mic.write(next(checked((chunk,))))
    else:
        for chunk in checked(audio):
            await mic.write(chunk)
