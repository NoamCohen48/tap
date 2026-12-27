"""PCM for microphone injection: streaming WAV decoding to the wire format, chunking, and the
open microphone (``Device.microphone`` / ``AsyncDevice.microphone``)."""

from __future__ import annotations

import asyncio
import contextlib
import io
import os
import stat
import sys
import threading
from array import array
from collections import deque
from collections.abc import AsyncIterable, AsyncIterator, Callable, Coroutine, Iterable, Iterator
from typing import IO, Any, Union

from . import _gen as pb

SAMPLE_RATE = 48_000
"""Microphone injection's wire format: 48 kHz, 2 channels, signed 16-bit little-endian."""
FRAME_BYTES = 4
MAX_CHUNK_BYTES = 32_768
CHUNK_BYTES = SAMPLE_RATE * FRAME_BYTES // 50
"""20 ms per message: small enough that a cancelled call stops promptly."""
LEAD_FRAMES = SAMPLE_RATE // 2
"""How far writers run ahead of what the device reported as played: enough to hide the report's
own delay (about 100 ms plus ADB), little enough that a stop is heard within half a second."""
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


Audio = Union[str, "os.PathLike[str]", bytes, bytearray, memoryview, Iterable[bytes]]
"""What ``Microphone.play`` and ``Device.inject_microphone`` take: a 16-bit PCM WAV file (its path),
48 kHz stereo PCM16LE bytes, or an iterable of such chunks."""


def open_audio(audio: Any) -> Iterator[bytes]:
    """The wire chunks of ``audio``. A WAV's header and PCM bytes are checked now (``ValueError``),
    a live iterable's chunks as they come."""
    if isinstance(audio, (str, os.PathLike)):
        return WavReader.open(audio).chunks()
    if isinstance(audio, (bytes, bytearray, memoryview)):
        return chunks(audio)
    return checked(audio)


def checked(stream: Iterable[bytes]) -> Iterator[bytes]:
    """A caller's live chunks in wire-size pieces, refused when one is not whole frames."""
    for chunk in stream:
        yield from pieces(chunk)


async def async_pieces(audio: Any) -> AsyncIterator[bytes]:
    """``open_audio`` for the event loop: an async iterable is awaited; a file and a caller's own
    iterator, which may block, are read on a worker thread."""
    if isinstance(audio, AsyncIterable):
        async for chunk in audio:
            for piece in pieces(chunk):
                yield piece
        return
    if isinstance(audio, (bytes, bytearray, memoryview)):
        for piece in open_audio(audio):
            yield piece
        return
    source: Any = None
    left = False

    def read() -> bytes | None:
        nonlocal source
        if source is None:
            source = open_audio(audio)
        try:
            return next(source, None)
        finally:
            if left:  # nobody waits for it any more
                source.close()

    try:
        while (piece := await asyncio.to_thread(read)) is not None:
            yield piece
    finally:
        left = True
        if source is not None:
            with contextlib.suppress(ValueError):  # still running on its thread, which closes it
                source.close()


def check(audio: Any) -> None:
    """``ValueError`` (or ``OSError``) now for a WAV or PCM bytes ``play`` could not use. A pipe is
    read once only, and opening it waits for its writer: that one fails while it plays."""
    if isinstance(audio, (str, os.PathLike)):
        if not stat.S_ISFIFO(os.stat(audio).st_mode):
            WavReader.open(audio).close()
    elif isinstance(audio, (bytes, bytearray, memoryview)):
        chunks(audio)


def preset(value: Any) -> int:
    """The wire value of a ``MicrophonePreset`` or its name (``"voice-recognition"``)."""
    from .models import MicrophonePreset

    return pb.MicrophonePreset.Value(f"MICROPHONE_PRESET_{MicrophonePreset(value).value}")


def header(device: Any, value: Any) -> pb.InjectMicrophoneHeader:
    return pb.InjectMicrophoneHeader(
        client_connection_id=device.owner_connection.id,
        attached_device_id=device.attached_device_id,
        preset=preset(value),
    )


def status(message: pb.MicrophoneStatus) -> Any:
    from .models import MicrophonePreset, MicrophoneState, MicrophoneStatus

    name = pb.MicrophonePreset.Name(message.preset).removeprefix("MICROPHONE_PRESET_")
    return MicrophoneStatus(
        state=MicrophoneState(pb.MicrophoneState.Name(message.state).removeprefix("MICROPHONE_STATE_")),
        preset=None if name == "UNSPECIFIED" else MicrophonePreset(name),
        frames_played=message.frames_played,
        frames_total=message.frames_total,
        clock_id=message.clock_id,
        started_monotonic_ns=message.started_monotonic_ns or None,
        ended_monotonic_ns=message.ended_monotonic_ns or None,
        error=message.error or None,
    )


def _stopped(serial: str) -> Exception:
    from .errors import TapError

    return TapError(f"microphone injection on {serial} was stopped")


class _Playback:
    """What ``Playback`` and ``AsyncPlayback`` share; written under the microphone's lock."""

    def __init__(self) -> None:
        self._first = self._last = -1  # stream positions in frames; -1 until known
        self._stopping = False
        self._turn: object | None = None  # its place among the writers, until nothing more of it is sent
        self._failure: BaseException | None = None
        self.frames = 0
        """Frames sent to the device so far."""
        self.started_monotonic_ns: int | None = None
        """When its first frame played, on the ``clock_id`` clock of the microphone; None before."""
        self.finished_monotonic_ns: int | None = None
        """When its last frame played; None before."""

    @property
    def done(self) -> bool:
        """It played to its end, was stopped, or failed."""
        return self._failure is not None or self.finished_monotonic_ns is not None


class _Injection:
    """The state of one open microphone, without any waiting: which writer is next, how much was
    written and played."""

    def __init__(self, serial: str) -> None:
        self.serial = serial
        self.frames: int | None = None
        """Frames the device played in total, once the microphone was closed normally."""
        self.clock_id = ""
        """The clock of every ``*_monotonic_ns`` here: the one event log entries, recording
        timelines and ``listen_audio`` use."""
        self.started_monotonic_ns = 0
        """When apps started hearing this input."""
        self._written = 0
        self._played = 0
        self._played_ns = 0
        self._turns: deque[object] = deque()  # writers in calling order; the first one writes
        self._playbacks: list[_Playback] = []
        self._live = False
        self._closed = False
        self._aborted = False
        self._ended = False
        self._error: BaseException | None = None
        self._source_failure: BaseException | None = None

    @property
    def frames_played(self) -> int:
        """Frames the device played so far; reported about every 100 ms."""
        return self._played

    def _received(self, response: pb.InjectMicrophoneResponse) -> None:
        part = response.WhichOneof("part")
        if part == "started":
            self.clock_id = response.started.clock_id
            self.started_monotonic_ns = response.started.started_monotonic_ns
            self._live = True
        elif part in ("played", "finished"):
            update = response.played if part == "played" else response.finished
            self._played = max(self._played, update.frames)
            self._played_ns = update.monotonic_ns
            if part == "finished":
                self.frames = update.frames
            self._mark(update.monotonic_ns)

    def _mark(self, now_ns: int) -> None:
        for playback in list(self._playbacks):
            first, last = playback._first, playback._last
            if playback.started_monotonic_ns is None and playback.frames and self._played > first:
                since = (self._played - first) * 1_000_000_000 // SAMPLE_RATE
                playback.started_monotonic_ns = max(self.started_monotonic_ns, now_ns - since)
            if last >= 0 and self._played >= last:
                playback.finished_monotonic_ns = now_ns
                self._playbacks.remove(playback)

    def _finish(self, playback: _Playback, failure: BaseException | None = None) -> None:
        """Nothing more of ``playback`` is sent: it ends with what was, and the next writer goes on.
        Once only, so what a stopped source still gives or raises changes nothing."""
        turn, playback._turn = playback._turn, None
        if turn is None:
            return
        self._turns.remove(turn)
        if self._ended:
            return
        if playback._first < 0:
            playback._first = self._written
        if failure is not None:
            playback._failure = failure
            self._source_failure = self._source_failure or failure
            self._playbacks.remove(playback)
            return
        # Its own last frame: another writer may be ahead of one that was stopped before its turn.
        playback._last = playback._first + playback.frames
        if self._played >= playback._last:  # no later report will say so
            playback.finished_monotonic_ns = max(self._played_ns, self.started_monotonic_ns)
            self._playbacks.remove(playback)

    def _fail(self, error: BaseException | None) -> None:
        """The call ended; ``error`` unless it finished normally."""
        self._ended = True
        if self._aborted or (error is None and self.frames is None):
            error = _stopped(self.serial)
        self._error = error
        for playback in self._playbacks:
            playback._failure = playback._failure or error or _stopped(self.serial)
        self._playbacks.clear()

    def _check(self) -> None:
        if self._error is not None:
            raise self._error
        if self._ended:
            raise ValueError("the microphone is closed")

    def _writable(self) -> None:
        if self._aborted:
            raise _stopped(self.serial)
        if self._closed and self._error is None:
            raise ValueError("the microphone is closed")
        self._check()

    @property
    def _room(self) -> bool:
        return self._ended or self._written - self._played < LEAD_FRAMES


class Playback(_Playback):
    """Audio playing in the background (``Microphone.play``)."""

    def __init__(self, microphone: Microphone) -> None:
        super().__init__()
        self._microphone = microphone

    def wait(self, timeout: float | None = None) -> bool:
        """Blocks until every frame of it played; False when ``timeout`` seconds passed first.
        Raises why it could not play to its end."""
        microphone = self._microphone
        with microphone._changed:
            finished = microphone._changed.wait_for(lambda: self.done, timeout)
        if self._failure is not None:
            raise self._failure
        return finished

    def stop(self) -> None:
        """Sends no more of it, also while its source has nothing to give. What the device already
        has (up to half a second) still plays; ``Microphone.abort`` cuts that too, and ends the
        microphone.

        Python cannot interrupt your iterator: one that is waiting goes on in its background thread
        until it gives its next chunk, which is dropped, and is closed then."""
        microphone = self._microphone
        with microphone._changed:
            self._stopping = True
            microphone._finish(self)
            microphone._changed.notify_all()


class Microphone(_Injection):
    """An open microphone injection on one device (``Device.microphone``): apps hear it from the
    moment it is returned until it is closed. ``play`` audio in the background, or ``write`` PCM
    as it becomes available; both play in the order they were called, and between them the device
    plays silence: the app keeps hearing this input, not the real microphone.

    Leaving the ``with`` block (or ``close()``) plays out everything first. An exception in the
    block, ``abort()``, ``detach()`` or a lost connection stops the audio at once and drops what
    was not played yet. Safe to use from several threads.
    """

    def __init__(self, serial: str, start: Callable[[Iterator[pb.InjectMicrophoneRequest]], Any],
                 first: pb.InjectMicrophoneHeader, mapped: Callable[[], Any]) -> None:
        super().__init__(serial)
        self._changed = threading.Condition()
        self._queue: deque[object] = deque()
        self._mapped = mapped
        self._call: Any = None
        with mapped():
            self._call = start(self._requests(first))
        threading.Thread(target=self._receive, name=f"tap-microphone-{serial}", daemon=True).start()
        try:
            with self._changed:
                self._changed.wait_for(lambda: self._live or self._ended)
                self._check()
        except BaseException:
            self.abort()
            raise

    def _requests(self, first: pb.InjectMicrophoneHeader) -> Iterator[pb.InjectMicrophoneRequest]:
        yield pb.InjectMicrophoneRequest(header=first)
        while True:
            with self._changed:
                self._changed.wait_for(lambda: self._queue or self._ended)
                item = self._queue.popleft() if self._queue else _END
            if item is _END:
                return
            yield pb.InjectMicrophoneRequest(pcm=item)

    def _receive(self) -> None:
        error: BaseException | None = None
        try:
            with self._mapped():
                for response in self._call:
                    with self._changed:
                        self._received(response)
                        self._changed.notify_all()
        except Exception as failure:
            error = failure
        with self._changed:
            self._fail(error)
            self._changed.notify_all()

    def write(self, pcm: bytes | bytearray | memoryview) -> None:
        """Plays ``pcm`` (48 kHz stereo signed 16-bit little-endian, whole 4-byte frames, any
        length) after everything given before. Returns once the device is within half a second
        of its end, so a producer is held to real time. Raises the failure of a microphone
        that ended, ``ValueError`` for a partial frame."""
        parts = pieces(pcm)
        turn = self._turn()
        try:
            for piece in parts:
                self._send(turn, piece)
        finally:
            self._leave(turn)

    def play(self, audio: Audio) -> Playback:
        """Plays ``audio`` in the background, after everything given before, and returns at once:

            with device.microphone() as mic:
                mic.play("turn-on-the-lights.wav")
                app.element(res("search")).tap()  # while it plays

        ``audio`` is a 16-bit PCM WAV file on this machine (mono or stereo, any sample rate,
        any length: it is converted as it plays), 48 kHz stereo PCM16LE ``bytes``, or an iterable
        of such chunks, which may pause as long as it likes. ``ValueError`` now for a WAV or
        bytes it cannot use. Wait for its end with ``Playback.wait``, cut it with
        ``Playback.stop``."""
        with self._changed:
            self._writable()
        source = open_audio(audio)
        playback = Playback(self)
        turn = self._turn(playback)
        threading.Thread(target=self._feed, args=(source, playback, turn), name=f"tap-play-{self.serial}", daemon=True).start()
        return playback

    def _feed(self, source: Iterator[bytes], playback: Playback, turn: object) -> None:
        failure: BaseException | None = None
        try:
            for piece in source:
                if not self._send(turn, piece, playback):
                    break
        except BaseException as error:  # noqa: BLE001 - reported by wait() and close()
            failure = error
        finally:
            close = getattr(source, "close", None)
            if close is not None:
                close()
        with self._changed:
            self._changed.wait_for(lambda: self._ended or playback._turn is None or self._turns[0] is turn)
            self._finish(playback, failure)
            self._changed.notify_all()
        failure = None  # its traceback holds this frame, and so the caller's source

    def _turn(self, playback: Playback | None = None) -> object:
        turn = object()
        with self._changed:
            self._writable()
            self._turns.append(turn)
            if playback is not None:
                playback._turn = turn
                self._playbacks.append(playback)
        return turn

    def _leave(self, turn: object) -> None:
        with self._changed:
            self._turns.remove(turn)
            self._changed.notify_all()

    def _send(self, turn: object, piece: bytes, playback: Playback | None = None) -> bool:
        """Queues ``piece`` when it is this writer's turn and the device has room; False when the
        playback was stopped."""
        with self._changed:
            self._changed.wait_for(
                lambda: self._ended or (playback is not None and playback._stopping) or (self._turns[0] is turn and self._room),
            )
            if playback is not None and playback._stopping:
                return False
            self._check()
            if playback is not None:
                if playback._first < 0:
                    playback._first = self._written
                playback.frames += len(piece) // FRAME_BYTES
            self._queue.append(piece)
            self._written += len(piece) // FRAME_BYTES
            self._changed.notify_all()
            return True

    def wait_played(self, timeout: float | None = None) -> bool:
        """Blocks until everything given so far has played; False when ``timeout`` seconds
        passed first."""
        with self._changed:
            played = self._changed.wait_for(
                lambda: self._ended or (not self._turns and self._played >= self._written), timeout,
            )
            if self._error is not None:
                raise self._error
            return played

    def close(self) -> int:
        """Plays out everything given so far, gives the app its real microphone back and returns
        the frames played. Interrupting it (Ctrl-C) stops the audio at once. Idempotent."""
        if self.frames is not None:
            return self.frames
        try:
            with self._changed:
                if self._aborted:
                    raise _stopped(self.serial)
                self._closed = True
                self._changed.wait_for(lambda: self._ended or not self._turns)
                if self._source_failure is not None:
                    raise self._source_failure
                self._queue.append(_END)
                self._changed.notify_all()
                self._changed.wait_for(lambda: self._ended)
                if self._error is not None:
                    raise self._error
        except BaseException:
            self.abort()
            raise
        assert self.frames is not None
        return self.frames

    def abort(self) -> None:
        """Stops at once and drops what was not played yet. Idempotent."""
        with self._changed:
            if self.frames is None:
                self._aborted = True
            self._closed = True
            self._changed.notify_all()
        if self._call is not None:
            self._call.cancel()

    def __enter__(self) -> Microphone:
        return self

    def __exit__(self, kind: object, error: object, traceback: object) -> None:
        if kind is not None:
            self.abort()
        elif not self._aborted:  # stopped on purpose in the block: nothing to play out
            self.close()


class AsyncPlayback(_Playback):
    """Audio playing in the background (``AsyncMicrophone.play``)."""

    def __init__(self, microphone: AsyncMicrophone) -> None:
        super().__init__()
        self._microphone = microphone
        self._feeding: asyncio.Task[None] | None = None

    async def wait(self) -> None:
        """Waits until every frame of it played; raises why it could not. Bound it with
        ``asyncio.timeout``: the audio plays on."""
        await self._microphone._until(lambda: self.done)
        if self._failure is not None:
            raise self._failure

    def stop(self) -> None:
        """Sends no more of it; what the device already has (up to half a second) still plays. An
        async source is cancelled; one that is not runs on in its thread until its next chunk,
        which is dropped."""
        self._stopping = True
        self._microphone._finish(self)
        self._microphone._wake()
        if self._feeding is not None:
            self._feeding.cancel()


class AsyncMicrophone(_Injection):
    """``Microphone`` for ``AsyncDevice.microphone``, open inside ``async with``: ``mic.play(...)``
    plays in the background, ``await mic.write(pcm)`` waits while the device is behind real time.
    Leaving the block normally plays out everything; an exception or cancellation, also while it
    plays out, stops at once."""

    def __init__(self, serial: str, call: Callable[[Any], Any], first: pb.InjectMicrophoneHeader, on_done: Callable[[], None]) -> None:
        super().__init__(serial)
        self._start = call
        self._first = first
        self._on_done = on_done
        self._call: Any = None
        self._queue: deque[object] = deque()
        self._waiting: set[asyncio.Future[None]] = set()
        self._tasks: set[asyncio.Task[None]] = set()

    def _wake(self) -> None:
        for waiter in self._waiting:
            if not waiter.done():
                waiter.set_result(None)
        self._waiting.clear()

    async def _until(self, ready: Callable[[], Any]) -> None:
        while not ready():
            waiter: asyncio.Future[None] = asyncio.get_running_loop().create_future()
            self._waiting.add(waiter)
            try:
                await waiter
            finally:
                self._waiting.discard(waiter)

    async def _requests(self) -> AsyncIterator[pb.InjectMicrophoneRequest]:
        yield pb.InjectMicrophoneRequest(header=self._first)
        while True:
            await self._until(lambda: self._queue or self._ended)
            item = self._queue.popleft() if self._queue else _END
            if item is _END:
                return
            yield pb.InjectMicrophoneRequest(pcm=item)

    async def _receive(self) -> None:
        import grpc

        from .client import _map_rpc_error

        error: BaseException | None = None
        try:
            async for response in self._call:
                self._received(response)
                self._wake()
        except grpc.aio.AioRpcError as failure:
            error = _map_rpc_error(failure, self.serial)
            error.__cause__ = failure
        except asyncio.CancelledError:
            error = _stopped(self.serial)
        except Exception as failure:
            error = failure
        feeding = [playback._feeding for playback in self._playbacks if isinstance(playback, AsyncPlayback)]
        self._fail(error)
        self._wake()
        # Nobody plays what the sources still give, and one that waits would never end.
        for task in feeding:
            if task is not None:
                task.cancel()
        self._on_done()

    def _spawn(self, work: Coroutine[Any, Any, None]) -> asyncio.Task[None]:
        task = asyncio.ensure_future(work)
        self._tasks.add(task)
        task.add_done_callback(self._tasks.discard)
        return task

    async def open(self) -> AsyncMicrophone:
        """Starts it and returns once apps hear it; ``async with`` does this."""
        if self._call is None:
            self._call = self._start(self._requests())
            self._spawn(self._receive())
        try:
            await self._until(lambda: self._live or self._ended)
            self._check()
        except BaseException:
            self.abort()
            raise
        return self

    async def write(self, pcm: bytes | bytearray | memoryview) -> None:
        """Plays ``pcm`` (whole 4-byte frames, any length) after everything given before; waits
        until the device is within half a second of its end. Raises the failure of a microphone
        that ended."""
        parts = pieces(pcm)
        turn = self._turn()
        try:
            for piece in parts:
                await self._send(turn, piece)
        finally:
            self._leave(turn)

    def play(self, audio: Any) -> AsyncPlayback:
        """Plays ``audio`` in the background, as ``Microphone.play``; an async iterable of PCM
        chunks works too. Not a coroutine: it returns at once."""
        if self._call is None:
            raise ValueError("open the microphone first: async with device.microphone() as mic")
        self._writable()
        check(audio)
        playback = AsyncPlayback(self)
        playback._feeding = self._spawn(self._feed(audio, playback, self._turn(playback)))
        return playback

    async def _feed(self, audio: Any, playback: AsyncPlayback, turn: object) -> None:
        failure: BaseException | None = None
        parts = async_pieces(audio)
        try:
            async for piece in parts:
                if not await self._send(turn, piece, playback):
                    break
        except BaseException as error:  # noqa: BLE001 - reported by wait() and close()
            failure = error
        finally:
            await parts.aclose()  # type: ignore[attr-defined]
        await self._until(lambda: self._ended or playback._turn is None or self._turns[0] is turn)
        self._finish(playback, failure)
        self._wake()
        failure = None  # its traceback holds this frame, and so the caller's source

    def _turn(self, playback: AsyncPlayback | None = None) -> object:
        if self._call is None:
            raise ValueError("open the microphone first: async with device.microphone() as mic")
        self._writable()
        turn = object()
        self._turns.append(turn)
        if playback is not None:
            playback._turn = turn
            self._playbacks.append(playback)
        return turn

    def _leave(self, turn: object) -> None:
        self._turns.remove(turn)
        self._wake()

    async def _send(self, turn: object, piece: bytes, playback: AsyncPlayback | None = None) -> bool:
        await self._until(
            lambda: self._ended or (playback is not None and playback._stopping) or (self._turns[0] is turn and self._room),
        )
        if playback is not None and playback._stopping:
            return False
        self._check()
        if playback is not None:
            if playback._first < 0:
                playback._first = self._written
            playback.frames += len(piece) // FRAME_BYTES
        self._queue.append(piece)
        self._written += len(piece) // FRAME_BYTES
        self._wake()
        return True

    async def wait_played(self) -> None:
        """Waits until everything given so far has played."""
        await self._until(lambda: self._ended or (not self._turns and self._played >= self._written))
        if self._error is not None:
            raise self._error

    async def close(self) -> int:
        """Plays out everything given so far, gives the app its real microphone back and returns
        the frames played. Cancelling it stops the audio at once. Idempotent."""
        if self.frames is not None:
            return self.frames
        try:
            if self._aborted:
                raise _stopped(self.serial)
            self._closed = True
            await self._until(lambda: self._ended or not self._turns)
            if self._source_failure is not None:
                raise self._source_failure
            self._queue.append(_END)
            self._wake()
            await self._until(lambda: self._ended)
            if self._error is not None:
                raise self._error
        except BaseException:
            self.abort()
            raise
        assert self.frames is not None
        return self.frames

    def abort(self) -> None:
        """Stops at once and drops what was not played yet. Idempotent."""
        if self.frames is None:
            self._aborted = True
        self._closed = True
        if self._call is not None:
            self._call.cancel()
        self._wake()

    def _halt(self) -> None:
        """The device is detached or its connection lost: ends the call, which ``close`` reports."""
        if self._call is not None:
            self._call.cancel()

    async def __aenter__(self) -> AsyncMicrophone:
        return await self.open()

    async def __aexit__(self, kind: object, error: object, traceback: object) -> None:
        if kind is not None:
            self.abort()
        elif not self._aborted:  # stopped on purpose in the block: nothing to play out
            await self.close()
