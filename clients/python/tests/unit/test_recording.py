"""Device recording API: identity, validation and checksum without a physical device."""

import hashlib
import shutil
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
        self.level = None

    def StartRecording(self, request, timeout):
        self.media_started = (request, timeout)
        return pb.StartRecordingResponse(audio_source=request.audio_source)

    def StopRecording(self, request):
        self.media_stopped = request
        parts = [pb.StopRecordingResponse(chunk=data) for data in (self.payload[:3], self.payload[3:])]
        parts.append(pb.StopRecordingResponse(result=pb.RecordingResult(format="mkv", sha256=self.hash, timeline=self.timeline, audio_level=self.level)))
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
    device.start_recording(video=False, audio="mic")
    request = stub.media_started[0]
    assert (request.client_connection_id, request.attached_device_id) == ("owner", "device")
    assert request.video is False
    assert request.audio_source == pb.AUDIO_SOURCE_MIC
    assert request.max_duration_ms == 0
    device.start_recording(video=False, audio="mic", seconds=3_600)
    assert stub.media_started[0].max_duration_ms == 3_600_000
    assert Recording(b"x", "opus").media_type == "audio/ogg"


def test_recording_selects_tracks_and_checks_artifact():
    device, stub = attached()
    device.start_recording(audio="playback", seconds=0.25, max_size=512)
    assert stub.media_started[0].video is True
    assert stub.media_started[0].audio_source == pb.AUDIO_SOURCE_PLAYBACK
    assert stub.media_started[0].max_duration_ms == 250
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
        device.start_recording(video=False, audio="mic", seconds=0)
    with pytest.raises(ValueError):
        device.start_recording(video=False, audio="mic", max_size=512)
    with pytest.raises(ValueError):
        device.start_recording(audio="call")
    assert stub.media_started is None
    device.start_recording(max_size=0)
    assert stub.media_started[0].max_duration_ms == 0
    assert stub.media_started[0].HasField("max_size")
    target = tmp_path / "clip.mkv"
    saved = device.stop_recording(target)
    assert (saved.format, saved.path, saved.audio_level) == ("mkv", target, None)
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
    result = device.stop_recording(target)
    assert target.read_bytes() == stub.payload
    assert result.sha256 == stub.hash
    assert result.timeline is not None
    assert result.timeline.clock_id == "daemon-clock"
    assert result.timeline.video_interruptions == 1
    assert result.timeline.video_anchors[0].video_time_us == 30


def test_record_saves_the_block_under_the_recorded_format(tmp_path):
    device, stub = attached()
    stub.level = pb.AudioLevel(peak_dbfs=-100, rms_dbfs=-100)
    with device.record(tmp_path / "new" / "checkout", audio="mic", video=False) as recording:
        assert recording.path is None and recording.audio == "mic"
    assert recording.path == tmp_path / "new" / "checkout.mkv"  # what the server recorded, not what was guessed
    assert recording.path.read_bytes() == stub.payload
    assert recording.info.audio_level.is_silent()
    started, stopped = stub.media_started[0], stub.media_stopped
    assert started.name == stopped.name != ""
    with device.record(tmp_path / "v1.2.mp4") as second:
        pass
    assert second.path == tmp_path / "v1.2.mkv" and second.audio is None
    with device.record(tmp_path / "v1.2") as third:
        pass
    assert third.path == tmp_path / "v1.2.mkv"
    assert stub.media_started[0].name != started.name  # blocks can overlap


def test_record_saves_a_failing_block_and_keeps_its_exception(tmp_path, caplog):
    device, stub = attached()
    with pytest.raises(AssertionError, match="no confirmation"):
        with device.record(tmp_path / "failed") as recording:
            raise AssertionError("no confirmation")
    assert recording.path.read_bytes() == stub.payload
    stub.hash = "bad"
    with pytest.raises(AssertionError):
        with device.record(tmp_path / "lost"):
            raise AssertionError
    assert "was not saved" in caplog.text
    assert [p.name for p in tmp_path.iterdir()] == ["failed.mkv"]


@pytest.mark.parametrize("block", [
    lambda device, path: device.record(path),
    lambda device, path: device.system_trace(path),
    lambda device, path: device.cpu_profile("com.shop", path),
    lambda device, path: device.method_trace("com.shop", path),
])
def test_a_path_that_cannot_be_written_is_refused_before_anything_starts(tmp_path, block):
    device, stub = attached()  # it has no trace or profile calls: starting one would fail otherwise
    (tmp_path / "file").write_text("not a directory")
    with pytest.raises((NotADirectoryError, FileExistsError)):
        with block(device, tmp_path / "file" / "out"):
            raise AssertionError("the block must not run")
    assert stub.media_started is None


@pytest.mark.parametrize("taken, path", [("out.mp4", "out.mp4"), ("out.mkv", "out.mp4"), ("out.opus", "out")])
def test_a_recording_to_the_place_of_a_folder_is_refused_before_it_starts(tmp_path, taken, path):
    device, stub = attached()
    (tmp_path / taken).mkdir()
    with pytest.raises(IsADirectoryError):
        with device.record(tmp_path / path):
            raise AssertionError("the block must not run")
    assert stub.media_started is None and [p.name for p in tmp_path.iterdir()] == [taken]


def test_a_trace_to_an_existing_folder_is_refused_before_it_starts(tmp_path):
    device, _ = attached()
    with pytest.raises(IsADirectoryError):
        with device.system_trace(tmp_path):
            raise AssertionError("the block must not run")


def test_a_recording_can_have_the_name_of_a_folder_next_to_it(tmp_path):
    device, _ = attached()
    (tmp_path / "clip").mkdir()
    with device.record(tmp_path / "clip") as recording:
        pass
    assert recording.path == tmp_path / "clip.mkv"


def test_a_recording_is_saved_where_it_was_asked_even_when_the_block_changes_directory(tmp_path, monkeypatch):
    device, stub = attached()
    (tmp_path / "other").mkdir()
    monkeypatch.chdir(tmp_path)
    with device.record("clip") as recording:
        monkeypatch.chdir(tmp_path / "other")
    assert recording.path == tmp_path / "clip.mkv" and recording.path.read_bytes() == stub.payload


def test_a_recording_whose_place_is_gone_is_still_stopped(tmp_path):
    device, stub = attached()
    with pytest.raises(OSError):
        with device.record(tmp_path / "gone" / "clip"):
            shutil.rmtree(tmp_path / "gone")
    assert stub.media_stopped is not None


def test_a_recording_that_does_not_start_leaves_no_file(tmp_path, monkeypatch):
    device, stub = attached()

    def refuse(request, timeout):
        raise TapError("busy")

    monkeypatch.setattr(stub, "StartRecording", refuse)
    with pytest.raises(TapError, match="busy"):
        with device.record(tmp_path / "clip"):
            pass
    assert stub.media_stopped is None and not list(tmp_path.iterdir())
