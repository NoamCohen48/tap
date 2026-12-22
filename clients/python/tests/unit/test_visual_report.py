"""The visual report: the steps of a test and the screens kept around them, from the history."""
# pyright: reportAttributeAccessIssue=false, reportMissingImports=false
from __future__ import annotations

import hashlib
import io
import json
from zipfile import ZIP_STORED, ZipFile

import pytest

from tap_e2e import CommandError, EvidencePolicy, TapClient, res
from tap_e2e import _gen as pb
from tap_e2e import _visual_report
from tap_e2e._visual_report import VisualReport

from .conftest import TOKEN

pytest_plugins = ["pytester"]


class Screens:
    """Plays the server's part: every input logged gets a screen in the connection's history."""

    def __init__(self, fake) -> None:
        self.fake = fake
        fake.devices.log = fake.connections
        fake.devices.responder = self.respond

    def respond(self, command: pb.Command) -> pb.CommandResult | None:
        (cid,) = self.fake.connections.live
        seq = len(self.fake.connections.logs.get(cid, [])) + 1
        if command.HasField("tap"):
            self.keep(cid, f"before-{seq}", pb.EVIDENCE_MOMENT_BEFORE_INPUT, seq, pb.InputTarget(
                bounds=[pb.Bounds(left=20, top=40, right=60, bottom=80)], touch_x=40, touch_y=60,
            ))
            if command.tap.selector.SerializeToString().find(b"gone") >= 0:
                self.keep(cid, f"after-{seq}", pb.EVIDENCE_MOMENT_AFTER_FAILURE, seq, None)
                return pb.CommandResult(error=pb.Error(code=pb.ERR_NOT_FOUND))
        if command.HasField("wait_visible"):
            self.keep(cid, f"after-{seq}", pb.EVIDENCE_MOMENT_AFTER_WAIT, seq, None)
        return None

    def keep(self, cid: str, id: str, moment, seq: int | None, target: pb.InputTarget | None, expired: bool = False) -> None:
        captured = pb.EvidencePart(status=pb.EVIDENCE_STATUS_CAPTURED)
        jpeg = b"same picture"
        info = pb.ScreenEvidence(evidence_id=id, serial="emulator-5554", moment=moment, call_seq=seq, target=target,
            screen=captured, image=captured, image_sha256=hashlib.sha256(jpeg).hexdigest())
        self.fake.history.extra.setdefault(cid, []).append(pb.HistoryEntry(received_at_ms=1_800_000_000_000, evidence=info))
        if not expired:
            self.fake.evidence.responses[id] = pb.GetEvidenceResponse(
                evidence=info, screen=pb.EvidenceScreen(display_width=100, display_height=200), jpeg=jpeg,
            )


def read(data: bytes | None) -> tuple[dict, dict[str, bytes]]:
    assert data is not None
    with ZipFile(io.BytesIO(data)) as archive:
        assert {item.compress_type for item in archive.infolist()} == {ZIP_STORED}
        files = {name: archive.read(name) for name in archive.namelist()}
    return json.loads(files.pop("timeline.json")), files


def test_a_report_holds_the_attempts_steps_with_their_screens(fake):
    screens = Screens(fake)
    with TapClient.create(fake.address, TOKEN) as client, client.connect("report") as connection:
        device = connection.attach_device("emulator-5554")
        device.screen.element(res("earlier")).tap()
        report = VisualReport()
        report.start(connection, {"device": device})
        assert device.evidence_policy.before_input and device.evidence_policy.after_wait
        # In the fake the calls come before the screens: count the ones of an earlier test out.
        report._after = 0
        device.screen.element(res("pay")).tap()
        device.screen.element(res("pay")).exists()
        device.screen.wait(res("paid")).visible()
        with pytest.raises(CommandError):
            device.screen.element(res("gone")).tap()
        screens.keep(connection.id, "closing", pb.EVIDENCE_MOMENT_CLOSING, None, None, expired=True)
        report.collect({"device": device})
        assert [(p.policy.before_input, p.policy.after_wait) for p in fake.evidence.policies] == [(True, True), (False, False)]
        timeline, files = read(report.archive("test", "failed"))
    assert (timeline["schema"], timeline["identity"], timeline["outcome"]) == ("tap-visual/2", "test", "failed")
    assert [step["operation"] for step in timeline["steps"]] == ["tap", "tap", "wait_visible", "tap"]  # a read is no step
    pay, paid, gone = timeline["steps"][1:]
    assert [(frame["moment"], frame["touch"]) for frame in paid["frames"]] == [("after_wait", None)]
    (frame,) = pay["frames"]
    assert (frame["moment"], frame["missing"], frame["display"]) == ("before_input", None, {"width": 100, "height": 200})
    assert frame["targets"] == [{"left": 20, "top": 40, "right": 60, "bottom": 80}] and frame["touch"] == {"x": 40, "y": 60}
    assert "pay" in json.dumps(pay["call"]) and pay["ok"] and pay["error"] is None
    assert gone["error"] == "ERR_NOT_FOUND" and not gone["ok"]
    assert [frame["moment"] for frame in gone["frames"]] == ["before_input", "after_failure"]
    # Equal pictures are in the archive once; one the history no longer has is named without a path.
    assert files == {frame["path"]: b"same picture"}
    assert [(frame["moment"], frame["path"]) for frame in timeline["closing"]] == [("closing", None)]
    assert report.archive("test", "failed") is None


def test_a_report_keeps_the_newest_steps_and_the_policy_of_the_device(fake, monkeypatch):
    monkeypatch.setattr(_visual_report, "LIMIT", 2)
    Screens(fake)
    with TapClient.create(fake.address, TOKEN) as client, client.connect("report") as connection:
        device = connection.attach_device("emulator-5554", evidence=EvidencePolicy(before_input=True, image=False))
        report = VisualReport()
        report.start(connection, {"device": device})
        for name in ("one", "two", "three"):
            device.screen.element(res(name)).tap()
        report.collect({"device": device})
        timeline, _ = read(report.archive("test", "passed"))
        assert device.evidence_policy.before_input and not device.evidence_policy.after_wait
        assert device.evidence_policy.image is False
    assert timeline["omitted_steps"] == 1 and timeline["step_limit"] == 2
    assert [(step["index"], step["seq"]) for step in timeline["steps"]] == [(1, 2), (2, 3)]


@pytest.mark.parametrize("visual", ["on", "off"])
def test_the_plugin_saves_a_report_per_test(fake, pytester, monkeypatch, visual):
    Screens(fake)
    monkeypatch.setenv("PYTEST_DISABLE_PLUGIN_AUTOLOAD", "1")
    monkeypatch.setenv("TAP_SERVER", fake.address)
    monkeypatch.setenv("TAP_TOKEN", TOKEN)
    monkeypatch.setenv("TAP_SERIALS", "emulator-5554")
    monkeypatch.setenv("TAP_REPORT", "on")
    monkeypatch.setenv("TAP_VISUAL_REPORT", visual)
    monkeypatch.setenv("TAP_ARTIFACTS", str(pytester.path / "artifacts"))
    pytester.makepyfile("""
from tap_e2e import res
def test_taps(tap_device): tap_device.screen.element(res("pay")).tap()
""")
    pytester.runpytest_subprocess("-p", "tap_e2e.pytest_plugin", "-q").assert_outcomes(passed=1)
    (run,) = (pytester.path / "artifacts").iterdir()
    manifest = json.loads((run / "manifest.json").read_text())
    assert not manifest.get("errors")
    if visual == "off":
        assert not manifest["artifacts"] and not fake.evidence.policies
        return
    (entry,) = manifest["artifacts"]
    assert entry["media_type"] == "application/zip"
    timeline, files = read((run / entry["path"]).read_bytes())
    assert timeline["outcome"] == "passed" and timeline["identity"].endswith("::test_taps")
    (step,) = timeline["steps"]
    assert files[step["frames"][0]["path"]] == b"same picture"
