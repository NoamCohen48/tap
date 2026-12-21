"""Live device audio (``listen_audio``) and the Ogg Opus writer."""

from __future__ import annotations

import io
import struct
import threading

import pytest  # type: ignore[import-not-found]

from tap_e2e import AudioStreamHeader, AudioStreamPacket, OggOpusWriter, TapClient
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


def test_listen_audio_returns_the_header_then_packets_with_their_losses(fake, device):
    with device.listen_audio("mic") as listener:
        assert listener.header.source == "mic"
        assert listener.header.opus_head == OPUS_HEAD
        assert (listener.header.sample_rate, listener.header.channels, listener.header.clock_id) == (48_000, 2, "clock-1")
        packets = list(listener)
    assert [p.seq for p in packets] == [1, 2, 3, 4, 7, 8]
    assert packets[4].dropped_before == 2 and listener.dropped == 2
    assert packets[0].data == bytes([0xFC, 1]) and packets[0].received_epoch_ms == 1_001
    assert fake.devices.listens == ["mic"]
    assert any(rpc == "listen_audio" for rpc, _ in fake.devices.owners)


def test_listen_audio_checks_the_source_before_a_call(fake, device):
    with pytest.raises(ValueError, match="output, playback, mic"):
        device.listen_audio("speaker")  # type: ignore[arg-type]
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


def test_listening_runs_alongside_a_recording_and_an_open_microphone(fake, device):
    fake.devices.audio_hold = True
    with device.listen_audio("mic") as listener, device.microphone() as mic:
        device.start_recording(video=False, audio_source="mic")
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
