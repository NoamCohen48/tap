"""Values of enums that a newer server can add: the rest of the answer is still read."""
from tap_e2e import ContentChange, MicrophoneState, WindowChange
from tap_e2e import _audio, _gen as pb, _microphone
from tap_e2e.events import _decode
from tap_e2e.performance import LaunchReport, LaunchReportKind, PerformanceCapture, PerformanceEventKind, PerformanceSource

NEW = 99


def test_values_this_client_does_not_know_are_unknown():
    capture = PerformanceCapture._from_proto(pb.PerformanceCapture(events=[pb.PerformanceEvent(kind=NEW, source=NEW, pid=7)]))
    (event,) = capture.events
    assert (event.kind, event.source, event.pid) == (PerformanceEventKind.UNKNOWN, PerformanceSource.UNKNOWN, 7)
    report = LaunchReport._from_proto(pb.LaunchReport(kind=NEW, package_name="com.shop"))
    assert (report.kind, report.package_name) == (LaunchReportKind.UNKNOWN, "com.shop")
    status = _microphone.status(pb.MicrophoneStatus(state=NEW, preset=NEW, frames_played=3))
    assert (status.state, status.preset, status.frames_played) == (MicrophoneState.UNKNOWN, None, 3)
    assert _audio.source_name(NEW) == "unknown"


def test_an_event_leaves_out_the_changes_this_client_does_not_know():
    window = _decode(pb.DeviceEvent(window_changed=pb.WindowChanged(changes=[NEW, pb.WINDOW_CHANGE_ADDED])))
    assert window.changes == {WindowChange.ADDED}
    content = _decode(pb.DeviceEvent(content_changed=pb.ContentChanged(changes=[pb.CONTENT_CHANGE_TEXT, NEW])))
    assert content.changes == {ContentChange.TEXT}
