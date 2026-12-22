"""Live device audio (``listen_audio``) and the Ogg Opus writer."""

from __future__ import annotations

import io
import struct
import threading
import time
import wave

import pytest  # type: ignore[import-not-found]

from tap_e2e import AudioStreamHeader, AudioStreamPacket, FailureReason, OggOpusWriter, ServerError, TapClient
from tap_e2e import _gen as pb
from tap_e2e._audio import _ogg_crc

from .conftest import TOKEN

OPUS_HEAD = b"OpusHead" + bytes([1, 2, 0x38, 1, 0x80, 0xBB, 0, 0, 0, 0, 0])


@pytest.fixture
def device(fake):
    server = TapClient.create(fake.address, TOKEN)
    connection = server.connect("test")
    yield connection.attach_device("emulator-5554")
    fake.devices.audio_hold = False
    connection.close()
    server.close()


def test_opus_listener_returns_the_header_then_packets_with_their_losses(fake, device):
    with device.listen_audio("mic", encoding="opus") as listener:
        assert (listener.header.source, listener.header.encoding) == ("mic", "opus")
        assert listener.header.opus_head == OPUS_HEAD
        assert (listener.header.sample_rate, listener.header.channels, listener.header.clock_id) == (48_000, 2, "clock-1")
        packets = list(listener)
        with pytest.raises(ValueError, match="pcm"):
            listener.hear(1)
    assert [p.seq for p in packets] == [1, 2, 3, 4, 7, 8]
    assert packets[4].dropped_before == 2 and listener.dropped == 2
    assert packets[0].data == bytes([0xFC, 1]) and packets[0].received_epoch_ms == 1_001
    assert any(rpc == "listen_audio" for rpc, _ in fake.devices.owners)


def test_hear_returns_pcm_with_losses_as_silence_and_its_level(fake, device, tmp_path):
    heard = device.hear(seconds=0.5, sample_rate=16_000, channels=1)
    request = fake.devices.listens[-1]
    assert (request.source, request.max_duration_ms) == (pb.AUDIO_SOURCE_AUTO, 500)
    assert (request.pcm.sample_rate, request.pcm.channels) == (16_000, 1)
    assert (heard.source, heard.sample_rate, heard.channels, heard.clock_id) == ("playback", 16_000, 1, "clock-1")
    # Six packets of 20 ms, and the two lost ones as silence where they were.
    assert heard.duration == pytest.approx(0.16) and heard.dropped == 2
    samples = struct.unpack(f"<{len(heard.pcm) // 2}h", heard.pcm)
    assert samples == (8_192,) * 1_280 + (0,) * 640 + (8_192,) * 640
    assert heard.started_monotonic_ns == 20_000_000
    assert heard.peak_dbfs == pytest.approx(-12.04, abs=0.01) and heard.rms_dbfs < heard.peak_dbfs
    assert not heard.is_silent() and heard.is_silent(threshold_dbfs=-10)
    path = heard.save(tmp_path / "new" / "heard.wav")
    with wave.open(str(path)) as wav:
        assert (wav.getframerate(), wav.getnchannels(), wav.readframes(10_000)) == (16_000, 1, heard.pcm)


def test_nothing_heard_is_silence(fake, device):
    fake.devices.audio_packets = 0
    heard = device.hear("output", 0.05)
    assert heard.pcm == b"" and heard.duration == 0 and heard.is_silent()
    assert (heard.peak_dbfs, heard.rms_dbfs, heard.started_monotonic_ns) == (-100, -100, 5_000)
    fake.devices.audio_packets, fake.devices.audio_sample = 3, 0
    assert device.hear("output", 0.05).peak_dbfs == -100


def test_an_open_listener_hears_again_and_again_even_when_the_device_goes_quiet(fake, device):
    fake.devices.audio_hold = True
    with device.listen_audio() as listener:
        started = time.monotonic()
        first = listener.hear(0.3)  # everything since listening started; then nothing comes
        assert 0.3 <= time.monotonic() - started < 3
        assert first.duration == pytest.approx(0.16)
        assert listener.hear(0.05).pcm == b""
    with pytest.raises(ValueError, match="positive"):
        device.hear(seconds=0)


def test_save_writes_wav_or_opus_by_encoding(fake, device, tmp_path):
    with device.listen_audio(seconds=0.05) as listener:
        with pytest.raises(ValueError, match=r"\.wav"):
            listener.save(tmp_path / "heard.opus")
        path = listener.save(tmp_path / "a" / "heard.wav")
    with wave.open(str(path)) as wav:
        assert wav.getnframes() == 48_000 * 160 // 1_000
    with device.listen_audio("mic", encoding="opus") as listener:
        with pytest.raises(ValueError, match=r"\.opus or \.ogg"):
            listener.save(tmp_path / "heard.wav")
        opus = listener.save(tmp_path / "b" / "heard.opus")
    pages = _pages(opus.read_bytes())
    assert len(pages) == 2 + 8 and pages[-1][0] == 0x04


def test_listen_audio_checks_its_options_before_a_call(fake, device):
    for bad in (
        {"source": "speaker"}, {"seconds": 0}, {"seconds": float("nan")}, {"encoding": "wav"}, {"sample_rate": 44_100},
        {"channels": 3}, {"encoding": "opus", "sample_rate": 16_000},
    ):
        with pytest.raises(ValueError):
            device.listen_audio(**bad)
    assert fake.devices.listens == []


def test_closing_a_listener_from_another_thread_ends_its_iteration_quietly(fake, device):
    fake.devices.audio_hold = True
    listener = device.listen_audio()
    heard = []
    reader = threading.Thread(target=lambda: heard.extend(listener))
    reader.start()
    while len(heard) < 6:
        reader.join(0.01)
    listener.close()
    reader.join(5)
    assert not reader.is_alive()
    assert len(heard) == 6


def test_a_capture_that_fails_raises_after_what_was_heard(fake, device):
    fake.devices.audio_failure = "the capture stopped"
    with device.listen_audio() as listener:
        heard = []
        with pytest.raises(ServerError) as failed:
            for packet in listener:
                heard.append(packet)
    assert len(heard) == 6 and failed.value.reason is FailureReason.AUDIO_CAPTURE


def test_listening_runs_alongside_a_recording_and_an_open_microphone(fake, device):
    fake.devices.audio_hold = True
    with device.listen_audio("mic") as listener, device.microphone() as mic:
        device.start_recording(video=False, audio="mic")
        mic.write(bytes(400))
        first = next(iter(listener))
        recording = device.stop_recording()
    assert first.seq == 1
    assert mic.frames == 100
    assert recording.extension == "opus"


def _pages(data: bytes) -> list[tuple[int, int, int, bytes]]:
    """(flags, granule, sequence, payload) per page, checking each page's CRC."""
    pages, offset = [], 0
    while offset < len(data):
        assert data[offset:offset + 4] == b"OggS"
        flags, granule, _serial, sequence, crc, count = struct.unpack_from("<BqIIIB", data, offset + 5)
        lacing = data[offset + 27:offset + 27 + count]
        size = 27 + count + sum(lacing)
        page = bytearray(data[offset:offset + size])
        struct.pack_into("<I", page, 22, 0)
        assert _ogg_crc(bytes(page)) == crc
        pages.append((flags, granule, sequence, bytes(data[offset + 27 + count:offset + size])))
        offset += size
    return pages


def test_ogg_opus_writer_writes_rfc7845_pages_and_fills_gaps():
    header = AudioStreamHeader("stream-1", "clock", "output", OPUS_HEAD, 48_000, 2)
    out = io.BytesIO()
    out.close = lambda: None  # type: ignore[method-assign]
    with OggOpusWriter(out, header) as ogg:
        for seq, pts in ((1, 0), (2, 20_000), (3, 100_000)):  # 60 ms missing before the third
            ogg.write(AudioStreamPacket(seq, pts, bytes([0xFC, seq]), 20_000, 0, 0, 0))
    pages = _pages(out.getvalue())
    assert pages[0][0] == 0x02 and pages[0][3] == OPUS_HEAD
    assert pages[1][3].startswith(b"OpusTags")
    audio = pages[2:]
    assert [p[3] for p in audio] == [b"\xfc\x01", b"\xfc\x02", b"\xfc", b"\xfc", b"\xfc", b"\xfc\x03"]
    assert [p[1] for p in audio] == [960 * n for n in range(1, 7)]
    assert audio[-1][0] == 0x04 and all(p[0] == 0 for p in audio[:-1])
    assert [p[2] for p in pages] == list(range(len(pages)))
    assert ogg.packets == 6


def test_ogg_opus_writer_ends_an_empty_stream_and_refuses_a_bad_header(tmp_path):
    path = tmp_path / "empty.opus"
    with OggOpusWriter(path, AudioStreamHeader("s", "c", "mic", OPUS_HEAD, 48_000, 2)):
        pass
    pages = _pages(path.read_bytes())
    assert len(pages) == 3 and pages[-1][0] == 0x04 and pages[-1][3] == b""
    with pytest.raises(ValueError, match="OpusHead"):
        OggOpusWriter(tmp_path / "bad.opus", AudioStreamHeader("s", "c", "mic", b"nope", 48_000, 2))
