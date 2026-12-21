"""Device recording API: identity, validation and checksum without a physical device."""

import hashlib
from types import SimpleNamespace

import pytest
from tap_e2e import Recording
from tap_e2e import _gen as pb
from tap_e2e.device import Device, Timeouts
from tap_e2e.errors import TapError


class Stub:
    def __init__(self):
        self.payload = b"opus test bytes"
        self.hash = hashlib.sha256(self.payload).hexdigest()
        self.media_started = None
        self.media_stopped = None
        self.timeline = None

    def StartRecording(self, request, timeout):
        self.media_started = (request, timeout)
        return pb.StartRecordingResponse()

    def StopRecordingStream(self, request):
        self.media_stopped = request
        parts = [pb.StopRecordingStreamResponse(chunk=data) for data in (self.payload[:3], self.payload[3:])]
        parts.append(pb.StopRecordingStreamResponse(result=pb.StopRecordingResponse(format="mkv", sha256=self.hash, timeline=self.timeline)))
        return RecordingCall(parts)


class RecordingCall:
    def __init__(self, parts):
        self.parts = parts

    def __iter__(self):
        return iter(self.parts)

    def cancel(self):
        pass


def attached():
    stub = Stub()
    owner = SimpleNamespace(
        id="owner", client=SimpleNamespace(device_stub=stub), ensure_usable=lambda _: None
    )
    device = Device(owner, pb.AttachResponse(attached_device_id="device", serial="emulator-5554"), Timeouts())
    return device, stub


def test_audio_only_recording_sends_no_video_and_runs_until_stopped():
    device, stub = attached()
    device.start_recording(video=False, audio_source="mic")
    request = stub.media_started[0]
    assert (request.client_connection_id, request.attached_device_id) == ("owner", "device")
    assert request.video is False
    assert request.audio_source == "mic"
    assert request.max_seconds == 0
    device.start_recording(video=False, audio_source="mic", max_seconds=3_600)
    assert stub.media_started[0].max_seconds == 3_600
    assert Recording(b"x", "opus").media_type == "audio/ogg"


def test_recording_selects_tracks_and_checks_artifact():
    device, stub = attached()
    device.start_recording(audio_source="playback", max_seconds=120, max_size=512)
    assert stub.media_started[0].video is True
    assert stub.media_started[0].audio_source == "playback"
    assert stub.media_started[0].max_seconds == 120
    assert stub.media_started[0].max_size == 512
    result = device.stop_recording()
    assert isinstance(result, Recording)
    assert result.extension == "mkv"
    assert result.media_type == "video/x-matroska"
    assert result.bytes == stub.payload
    assert stub.media_stopped.client_connection_id == "owner"


def test_recording_validation_and_corrupt_checksum(tmp_path):
    device, stub = attached()
    with pytest.raises(ValueError):
        device.start_recording(video=False)
    with pytest.raises(ValueError):
        device.start_recording(video=False, audio_source="mic", max_seconds=0)
    with pytest.raises(ValueError):
        device.start_recording(video=False, audio_source="mic", max_size=512)
    with pytest.raises(ValueError):
        device.start_recording(audio_source="call")
    assert stub.media_started is None
    device.start_recording(max_size=0)
    assert stub.media_started[0].max_seconds == 0
    assert stub.media_started[0].HasField("max_size")
    target = tmp_path / "clip.mkv"
    assert device.stop_recording(target) == "mkv"
    assert target.read_bytes() == stub.payload
    stub.hash = "bad"
    with pytest.raises(TapError, match="checksum"):
        device.stop_recording(target)
    assert list(tmp_path.iterdir()) == [target]
    assert target.read_bytes() == stub.payload


def test_recording_file_exposes_timeline_without_loading_media(tmp_path):
    device, stub = attached()
    stub.timeline = pb.RecordingTimeline(
        clock_id="daemon-clock", attached_device_id="device",
        started_monotonic_ns=10, finished_monotonic_ns=40, video_interruptions=1,
        video_anchors=[pb.RecordingAnchor(host_monotonic_ns=40, video_time_us=30)],
    )
    target = tmp_path / "clip.mkv"
    result = device.stop_recording_with_info(target)
    assert target.read_bytes() == stub.payload
    assert result.sha256 == stub.hash
    assert result.timeline is not None
    assert result.timeline.clock_id == "daemon-clock"
    assert result.timeline.video_interruptions == 1
    assert result.timeline.video_anchors[0].video_time_us == 30
