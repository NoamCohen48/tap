"""Playing audio into the microphone, over a fake server."""
# pyright: reportMissingImports=false

from __future__ import annotations

import pytest  # type: ignore[import-not-found]

from tap_e2e import FailureReason, ServerError, TapError, text
from tap_e2e import _gen as pb


def test_inject_microphone_converts_wav_streams_pcm_and_keeps_the_failure_reason(fake, device, tmp_path):
    import array
    import wave

    from tap_e2e import MicrophonePreset

    mono = tmp_path / "tone.wav"
    with wave.open(str(mono), "wb") as wav:
        wav.setnchannels(1)
        wav.setsampwidth(2)
        wav.setframerate(24_000)
        wav.writeframes(array.array("h", [1000, -1000] * 2_400).tobytes())  # 0.2 s
    frames = device.inject_microphone(mono, MicrophonePreset.CAMCORDER)
    assert frames == 9_600  # 0.2 s at 48 kHz
    preset, chunks = fake.devices.microphone[-1]
    assert preset == pb.MICROPHONE_PRESET_CAMCORDER
    assert all(len(c) == 3_840 for c in chunks)  # 20 ms each
    pcm = array.array("h", b"".join(chunks))
    assert pcm[0] == pcm[1] == 1000  # mono duplicated to both channels

    assert device.inject_microphone(b"\x00" * 8) == 2
    assert fake.devices.microphone[-1][0] == pb.MICROPHONE_PRESET_MIC
    assert device.inject_microphone(iter([b"\x00" * 4, b"\x00" * 400])) == 101
    with pytest.raises(ValueError):
        device.inject_microphone(b"\x00" * 6)
    with pytest.raises(ValueError):
        device.inject_microphone(iter([b"\x00" * 6]))
    fake.devices.microphone_refused = True
    with pytest.raises(ServerError) as refused:
        device.inject_microphone(b"\x00" * 4)
    assert refused.value.reason is FailureReason.MICROPHONE_INJECTION


def _wav_bytes(channels=2, rate=48_000, bits=16, frames=4, tag=1, data_size=None):
    """A minimal RIFF/WAVE: fmt (16 bytes, or 40 for the extensible ``tag`` 0xFFFE) and data."""
    import struct

    block = channels * bits // 8
    data = bytes(frames * block)
    if tag == 0xFFFE:
        fmt = struct.pack("<HHIIHHHHI", tag, channels, rate, rate * block, block, bits, 22, bits, 3)
        fmt += bytes.fromhex("01000000 0000 1000 8000 00aa00389b71")
    else:
        fmt = struct.pack("<HHIIHH", tag, channels, rate, rate * block, block, bits)
    size = len(data) if data_size is None else data_size
    body = b"WAVE" + b"fmt " + struct.pack("<I", len(fmt)) + fmt + b"data" + struct.pack("<I", size) + data
    return b"RIFF" + struct.pack("<I", len(body)) + body


def test_wav_conversion_refuses_bad_files_with_value_error_and_reads_piped_and_extensible_ones():
    from tap_e2e import wav_to_microphone_pcm

    assert len(wav_to_microphone_pcm(_wav_bytes())) == 16
    assert len(wav_to_microphone_pcm(_wav_bytes(data_size=0xFFFFFFFF))) == 16  # written to a pipe
    extensible = bytearray(_wav_bytes(tag=0xFFFE))
    assert len(wav_to_microphone_pcm(extensible)) == 16
    extensible[59] = 0  # Same leading format tag, different GUID.
    with pytest.raises(ValueError, match="extensible PCM subformat"):
        wav_to_microphone_pcm(extensible)
    for bad in (b"not a wav", _wav_bytes(bits=8), _wav_bytes(bits=24), _wav_bytes(frames=0), _wav_bytes(channels=3),
                _wav_bytes()[:30]):
        with pytest.raises(ValueError):
            wav_to_microphone_pcm(bad)
    # No length limit: 61 s converts in full.
    assert len(wav_to_microphone_pcm(_wav_bytes(rate=8_000, frames=8_000 * 61))) == 48_000 * 61 * 4


def _whole_file_conversion(channels, rate, pcm):
    """The conversion as one pass over the whole file (the pre-streaming algorithm): the
    reference the streaming reader must match sample for sample."""
    import array

    samples = array.array("h", pcm)
    if channels == 1:
        stereo = array.array("h", bytes(len(samples) * 4))
        stereo[0::2] = samples
        stereo[1::2] = samples
        samples = stereo
    if rate == 48_000:
        return samples.tobytes()
    frames = len(samples) // 2
    out_frames = max(1, frames * 48_000 // rate)
    out = array.array("h", bytes(out_frames * 4))
    step = rate / 48_000
    last = frames - 1
    for i in range(out_frames):
        position = i * step
        j = min(int(position), last)
        k = min(j + 1, last)
        t = position - j
        for c in (0, 1):
            a = samples[2 * j + c]
            out[2 * i + c] = int(a + (samples[2 * k + c] - a) * t)
    return out.tobytes()


@pytest.mark.parametrize("channels,rate,frames", [
    (1, 44_100, 44_100 * 3 + 17), (2, 22_050, 9_001), (2, 96_000, 30_011), (1, 144_000, 8), (2, 48_000, 12_345),
    (1, 96_001, 1),
])
def test_streaming_wav_conversion_matches_converting_the_whole_file(channels, rate, frames):
    import array
    import random
    import struct

    from tap_e2e._microphone import WavReader

    rng = random.Random(rate + frames)
    pcm = array.array("h", (rng.randint(-32768, 32767) for _ in range(frames * channels))).tobytes()
    fmt = struct.pack("<HHIIHH", 1, channels, rate, rate * 2 * channels, 2 * channels, 16)
    body = b"WAVE" + b"fmt " + struct.pack("<I", 16) + fmt + b"data" + struct.pack("<I", len(pcm)) + pcm
    wav = b"RIFF" + struct.pack("<I", len(body)) + body
    streamed = b"".join(WavReader.open(wav).chunks())
    assert streamed == _whole_file_conversion(channels, rate, pcm)
    assert all(len(c) == 3_840 for c in list(WavReader.open(wav).chunks())[:-1])


def test_a_long_wav_is_read_in_bounded_blocks_and_data_before_fmt_still_works(tmp_path):
    import io
    import struct

    from tap_e2e._microphone import WavReader

    # A minute of 8 kHz mono: the reader never asks for more than one block at a time.
    frames = 8_000 * 60
    path = tmp_path / "long.wav"
    fmt = struct.pack("<HHIIHH", 1, 1, 8_000, 16_000, 2, 16)
    with open(path, "wb") as out:
        body_size = 4 + 8 + 16 + 8 + frames * 2
        out.write(b"RIFF" + struct.pack("<I", body_size) + b"WAVE" + b"fmt " + struct.pack("<I", 16) + fmt)
        out.write(b"data" + struct.pack("<I", frames * 2))
        for _ in range(60):
            out.write(bytes(16_000))

    reads = []

    class Counting(io.FileIO):
        def read(self, size=-1):
            data = super().read(size)
            reads.append(len(data))
            return data

    total = sum(len(c) for c in WavReader(Counting(str(path)), close=True).chunks())
    assert total == 48_000 * 60 * 4
    assert max(reads) <= 48_000 // 10 * 2  # one 100 ms block of input

    # A seekable file may put data before fmt; a pipe must not.
    pcm = bytes(8)
    late_fmt = b"WAVE" + b"data" + struct.pack("<I", 8) + pcm + b"fmt " + struct.pack("<I", 16) + struct.pack("<HHIIHH", 1, 2, 48_000, 192_000, 4, 16)
    late = b"RIFF" + struct.pack("<I", len(late_fmt)) + late_fmt
    assert b"".join(WavReader.open(late).chunks()) == pcm

    class Pipe(io.RawIOBase):
        def __init__(self, data):
            self._data = io.BytesIO(data)

        def readable(self):
            return True

        def readinto(self, buffer):
            return self._data.readinto(buffer)

    with pytest.raises(ValueError, match="no fmt chunk"):
        WavReader(io.BufferedReader(Pipe(late)))
    assert b"".join(WavReader(io.BufferedReader(Pipe(_wav_bytes(data_size=0xFFFFFFFF)))).chunks()) == bytes(16)


def test_inject_microphone_has_no_length_limit_and_no_deadline(fake, device):
    seconds = 61
    assert device.inject_microphone(bytes(48_000 * 4 * seconds)) == 48_000 * seconds
    chunks = fake.devices.microphone[-1][1]
    assert sum(len(c) for c in chunks) == 48_000 * 4 * seconds


def test_open_microphone_streams_live_writes_with_gaps_and_plays_them_out(fake, device):
    import time

    from tap_e2e import MicrophonePreset

    with device.microphone(MicrophonePreset.VOICE_RECOGNITION) as mic:
        mic.write(bytes(3_840))
        time.sleep(0.3)  # a pause: nothing to send, the device plays silence
        mic.write(bytes(40_000))  # split into wire-sized chunks
    assert mic.frames == (3_840 + 40_000) // 4
    preset, chunks = fake.devices.microphone[-1]
    assert preset == pb.MICROPHONE_PRESET_VOICE_RECOGNITION
    assert b"".join(chunks) == bytes(43_840) and max(len(c) for c in chunks) <= 32_768
    with pytest.raises(ValueError):
        with device.microphone() as mic:
            mic.write(bytes(6))
    with device.microphone() as idle:
        pass
    assert idle.frames == 0


def test_a_microphone_recording_runs_alongside_an_open_microphone(fake, device):
    with device.microphone() as mic:
        mic.write(bytes(400))
        assert device.start_recording(video=False, audio="mic") == "mic"
        mic.write(bytes(400))
        recording = device.stop_recording()
    assert mic.frames == 200
    assert recording.bytes == b"opus bytes" and recording.extension == "opus"
    assert recording.info.audio_level.peak_dbfs == -6
    assert (fake.devices.recordings[-1].audio_source, fake.devices.recordings[-1].max_duration_ms) == (pb.AUDIO_SOURCE_MIC, 0)


def test_open_microphone_aborts_on_an_exception_and_reports_a_failed_call(fake, device):
    import threading

    gate = fake.devices.microphone_gate = threading.Event()
    try:
        with pytest.raises(RuntimeError):
            with device.microphone() as mic:
                mic.write(bytes(400))
                assert fake.devices.microphone_received.wait(5)
                raise RuntimeError("producer failed")
        assert fake.devices.microphone_ended.wait(5)  # cancelled, never played out
    finally:
        gate.set()
    assert fake.devices.microphone_finished == []
    with device.microphone() as mic:
        mic.abort()  # on purpose: leaving the block is quiet
    assert mic.frames is None
    with pytest.raises(TapError, match="stopped"):
        mic.write(bytes(4))
    fake.devices.microphone_refused = True
    with pytest.raises(ServerError) as refused:
        device.microphone()  # refused right here, before anything is said
    assert refused.value.reason is FailureReason.MICROPHONE_INJECTION


def test_open_microphone_is_held_back_by_a_device_that_takes_nothing(fake, device):
    import threading

    gate = threading.Event()
    fake.devices.microphone_gate = gate
    written = []
    mic = device.microphone()

    def produce():
        for _ in range(5_000):  # 100 s of 20 ms chunks, 18 MiB
            mic.write(bytes(3_840))
            written.append(1)

    producer = threading.Thread(target=produce, daemon=True)
    producer.start()
    try:
        producer.join(2.0)
        held = len(written)
    finally:
        gate.set()
    # Half a second ahead of what the device played, so a stop is heard soon.
    assert held == 25, f"{held} chunks were taken while the device played nothing"
    producer.join(10)
    assert mic.close() == 5_000 * 960


def test_play_runs_in_the_background_in_calling_order_and_knows_when_it_was_heard(fake, device, tmp_path):
    import threading

    gate = fake.devices.microphone_gate = threading.Event()
    wav = tmp_path / "hello.wav"
    wav.write_bytes(_wav_bytes(frames=48_000))
    with device.microphone("voice-recognition") as mic:
        assert (mic.clock_id, mic.started_monotonic_ns) == ("clock-1", 1_000)
        hello = mic.play(wav)  # returns at once although nothing plays yet
        live = mic.play(iter([b"\x01" * 400, b"\x02" * 400]))
        assert not hello.wait(0.05) and not hello.done and not mic.wait_played(0.01)
        device.screen.element(text("Search")).exists()  # the test goes on meanwhile
        gate.set()
        mic.write(b"\x03" * 8)
        assert live.wait(5) and hello.done
        assert mic.wait_played(5)
        assert mic.frames_played == 48_000 + 200 + 2
        assert (hello.frames, live.frames) == (48_000, 200)
        # When each was heard, on the clock of the event log.
        assert hello.started_monotonic_ns == 1_000
        assert hello.finished_monotonic_ns == pytest.approx(1_000 + 10**9, abs=10)
        assert live.started_monotonic_ns == pytest.approx(hello.finished_monotonic_ns, abs=20)
    assert mic.frames == 48_202
    preset, chunks = fake.devices.microphone[-1]
    assert preset == pb.MICROPHONE_PRESET_VOICE_RECOGNITION
    assert b"".join(chunks)[48_000 * 4:] == b"\x01" * 400 + b"\x02" * 400 + b"\x03" * 8


def test_stopping_a_playback_drops_the_rest_of_it_only(fake, device):
    import itertools
    import threading

    gate = fake.devices.microphone_gate = threading.Event()
    closed = []

    def endless():
        try:
            yield from itertools.repeat(bytes(3_840))
        finally:
            closed.append(True)

    with device.microphone() as mic:
        song = mic.play(endless())
        after = mic.play(b"\x07" * 400)
        assert not song.wait(0.2)
        song.stop()
        gate.set()
        assert after.wait(5) and song.wait(5)
        assert song.frames <= 24_960  # what was already on its way: half a second
    assert mic.frames == song.frames + 100
    assert closed == [True]


def test_stopping_a_playback_whose_source_waits_lets_everything_go_on(fake, device):
    import threading

    thinking, answer, closed = threading.Event(), threading.Event(), threading.Event()

    def paused():
        try:
            yield b"\x01" * 400
            thinking.set()
            answer.wait(20)
            yield b"\x02" * 400
        finally:
            closed.set()

    try:
        with device.microphone() as mic:
            assistant = mic.play(paused())
            after = mic.play(b"\x07" * 400)
            waiting = mic.play(b"\x08" * 400)
            assert thinking.wait(5)
            waiting.stop()  # before its turn
            assistant.stop()
            assert assistant.wait(5) and after.wait(5) and waiting.wait(5)
            assert (assistant.frames, waiting.frames, waiting.started_monotonic_ns) == (100, 0, None)
            assert not closed.is_set()
            assistant.stop()
            answer.set()
            assert closed.wait(5)  # by its own thread, when it came back
            mic.write(b"\x03" * 8)
    finally:
        answer.set()
    assert mic.frames == 202
    assert b"".join(fake.devices.microphone[-1][1]) == b"\x01" * 400 + b"\x07" * 400 + b"\x03" * 8


def test_a_playback_that_cannot_be_read_fails_its_wait_and_the_block(fake, device, tmp_path):
    def broken():
        yield bytes(400)
        raise RuntimeError("synthesizer died")

    with pytest.raises(RuntimeError, match="synthesizer died"):
        with device.microphone() as mic:
            assert mic.play(b"\x01" * 4).wait(5)
            playback = mic.play(broken())
            with pytest.raises(RuntimeError, match="synthesizer died"):
                playback.wait(5)
            assert mic.play(bytes(4)).wait(5)  # the microphone itself still works
    with device.microphone() as mic:
        for bad in (b"\x00" * 6, b"", tmp_path / "missing.wav"):
            with pytest.raises((ValueError, OSError)):
                mic.play(bad)
    assert mic.frames == 0
    with pytest.raises(ValueError, match="closed"):
        mic.play(bytes(4))


def test_ctrl_c_while_audio_plays_out_stops_it(fake, device, monkeypatch):
    import threading

    gate = fake.devices.microphone_gate = threading.Event()
    mic = device.microphone()
    mic.write(bytes(4_000))
    # Cancelled while it waits for audio, the server may take the call for one that ended normally.
    assert fake.devices.microphone_received.wait(5)
    wait_for = mic._changed.wait_for

    def interrupted(*args):  # Ctrl-C reaches the main thread, never the one sending the audio
        if threading.current_thread() is threading.main_thread():
            raise KeyboardInterrupt
        return wait_for(*args)

    monkeypatch.setattr(mic._changed, "wait_for", interrupted)
    try:
        with pytest.raises(KeyboardInterrupt):
            mic.close()
        assert fake.devices.microphone_ended.wait(5)
    finally:
        gate.set()
    assert mic._call.cancelled() and fake.devices.microphone_finished == []


def test_the_server_can_own_a_playback(fake, device):
    from tap_e2e import MicrophonePreset, MicrophoneState

    assert device.microphone_status().state is MicrophoneState.IDLE
    status = device.start_microphone(bytes(48_000 * 4), "camcorder")
    assert status.playing and status.total == 1.0 and status.ended_monotonic_ns is None
    assert status.preset is MicrophonePreset.CAMCORDER
    assert sum(map(len, fake.devices.microphone[-1][1])) == 48_000 * 4
    assert device.microphone_status() == status
    stopped = device.stop_microphone()
    assert stopped.state is MicrophoneState.STOPPED and stopped.played == 0.001
    assert device.stop_microphone() == stopped
    with pytest.raises(ValueError):
        device.start_microphone(b"\x00" * 6)
    with pytest.raises(ValueError):
        device.start_microphone(bytes(4), "speaker")
