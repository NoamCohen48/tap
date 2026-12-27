"""`evidence`: the screen a failed command left."""
import base64
import json

import pytest
from mcp import Client

from tap_agent import AgentError
from tap_agent.cli import main
from tap_agent.mcp_server import create_server
from tap_e2e import proto as pb

from .conftest import TOKEN


def captured(**fields) -> pb.GetEvidenceResponse:
    part = pb.EvidencePart(status=pb.EVIDENCE_STATUS_CAPTURED, captured_monotonic_ns=5, captured_at_epoch_ms=5, after_command_ms=60)
    defaults = {"evidence_id": "e1", "serial": "emulator-5554", "request_id": 41,
                "moment": pb.EVIDENCE_MOMENT_AFTER_FAILURE, "screen": part, "image": part}
    return pb.GetEvidenceResponse(
        evidence=pb.ScreenEvidence(**defaults | fields),
        screen=pb.EvidenceScreen(nodes=[
            pb.ScreenNode(window_package="com.shop", class_name="android.widget.TextView", text="Card declined", flags=[pb.FLAG_ENABLED]),
        ]),
        jpeg=b"jpeg",
    )


@pytest.fixture
def failed(fake, agent, monkeypatch):
    monkeypatch.setenv("TAP_SERVER", fake.address)
    monkeypatch.setenv("TAP_TOKEN", TOKEN)
    agent.attach("emulator-5554")
    fake.evidence.responses["e1"] = captured()
    fake.devices.responder = lambda command: pb.CommandResult(
        error=pb.Error(code=pb.ERR_NOT_FOUND), evidence=pb.CommandEvidence(after_evidence_id="e1"),
    )
    with pytest.raises(AgentError) as error:
        agent.tap("text=Pay")
    fake.devices.responder = None
    return str(error.value)


def test_a_failed_step_names_its_evidence_and_the_verb_shows_it(fake, failed, tmp_path, capsys):
    assert "`evidence e1` shows the screen as it was when this failed" in failed
    picture = tmp_path / "failed.jpg"
    assert main(["evidence", "e1", "-o", str(picture)]) == 0
    shown = capsys.readouterr().out
    assert "after a failed command on emulator-5554 (request 41), read 60 ms after it ended" in shown
    assert '"Card declined"' in shown and "@" not in shown  # no refs: they would not resolve
    assert str(picture) in shown and "not redacted" in shown
    assert picture.read_bytes() == b"jpeg"
    assert main(["evidence", "e1", "--json"]) == 0
    assert json.loads(capsys.readouterr().out)["screen"]["nodes"][0]["text"] == "Card declined"
    assert main(["evidence", "gone"]) == 1


def test_the_picture_is_kept_once_and_never_replaces_a_file(fake, agent, failed, tmp_path):
    first = agent.evidence("e1").path
    assert first is not None and agent.evidence("e1").path == first
    taken = tmp_path / "notes.jpg"
    taken.write_text("mine")
    with pytest.raises(AgentError, match="already exists"):
        agent.evidence("e1", taken)
    first.write_text("something else")
    with pytest.raises(AgentError, match="already exists"):
        agent.evidence("e1")
    assert taken.read_text() == "mine" and first.read_text() == "something else"


def test_missing_parts_and_other_commands_are_said(fake, agent, failed):
    missing = captured(commands_between=2, image=pb.EvidencePart(
        status=pb.EVIDENCE_STATUS_MISSING, reason=pb.EVIDENCE_MISSING_REASON_SECURE_WINDOW, detail="com.bank",
    ))
    missing.ClearField("jpeg")
    fake.evidence.responses["e1"] = missing
    result = agent.evidence("e1")
    assert result.path is None
    assert "picture: missing: SECURE_WINDOW (com.bank)" in result.text()
    assert "2 other command(s)" in result.text()


def test_the_policy_is_chosen_at_attach(fake, agent):
    agent.attach("emulator-5554")
    assert fake.devices.attach_requests[-1].evidence == pb.EvidencePolicy(on_failure=True, image=True)
    agent.attach("other", evidence="off", evidence_image=False)
    assert fake.devices.attach_requests[-1].evidence == pb.EvidencePolicy(on_failure=False, image=False)


def test_an_attached_device_keeps_its_policy_and_says_so(fake, agent):
    agent.attach("emulator-5554", evidence="off", evidence_image=False)
    assert "already attached" in agent.attach("emulator-5554")
    assert "already attached" in agent.attach("emulator-5554", evidence="off", evidence_image=False)
    for other in ({"evidence": "on-failure"}, {"evidence_image": True}):
        with pytest.raises(AgentError, match="already attached with evidence off, without pictures; detach it first"):
            agent.attach("emulator-5554", **other)
    assert len(fake.devices.attach_requests) == 1


def test_recording_screens_is_switched_on_a_live_device_and_keeps_the_failure_policy(fake, agent):
    agent.attach("emulator-5554", evidence="off")
    said = agent.record_screens("on", after=True, waits=True, settle=1, packages=["com.shop"])
    assert "before and after every input and after every wait on emulator-5554" in said and "not redacted" in said
    sent = fake.evidence.policies[-1].policy
    assert (sent.on_failure, sent.before_input, sent.after_input, sent.after_wait, sent.settle_ms) == (False, True, True, True, 1000)
    assert list(sent.packages) == ["com.shop"]
    assert "stopped" in agent.record_screens("off")
    sent = fake.evidence.policies[-1].policy
    assert (sent.on_failure, sent.before_input, sent.after_input, sent.after_wait, list(sent.packages)) == (False, False, False, False, [])
    for wrong in ({"state": "off", "after": True}, {"state": "off", "waits": True}, {"state": "on", "settle": 1}, {"state": "maybe"}):
        with pytest.raises(AgentError):
            agent.record_screens(**wrong)


def test_recording_screens_never_changes_the_pictures_of_failures(fake, agent):
    agent.attach("emulator-5554", evidence_image=False)
    agent.record_screens("on")
    sent = fake.evidence.policies[-1].policy
    assert (sent.image, sent.history_image) == (False, True)
    agent.record_screens("off")
    sent = fake.evidence.policies[-1].policy
    assert not sent.image and not sent.HasField("history_image")


def test_history_lists_and_saves_recorded_screens(fake, agent, tmp_path):
    agent.attach("emulator-5554")
    screen = captured(moment=pb.EVIDENCE_MOMENT_BEFORE_INPUT, call_seq=2, package_name="com.shop",
        target=pb.InputTarget(bounds=[pb.Bounds(left=1, top=2, right=3, bottom=4)], touch_x=2, touch_y=3))
    fake.evidence.responses["e1"] = screen
    connection = fake.devices.attach_requests[-1].client_connection_id
    fake.history.extra[connection] = [pb.HistoryEntry(received_at_ms=1_790_000_000_000, evidence=screen.evidence)]
    assert "screen before call 2: com.shop, picture  [e1]" in agent.history()
    assert "saved 2 files" in agent.history(save_screens=tmp_path / "screens")
    document = json.loads(agent.history(save_screens=tmp_path / "again", as_json=True))
    assert len(document["saved_screens"]) == 2 and len(list((tmp_path / "again").iterdir())) == 2
    shown = agent.evidence("e1", save=False).text()
    assert "The screen the next input was made on, on emulator-5554" in shown
    assert "the input aimed at [1,2][3,4], touched 2,3" in shown


@pytest.mark.anyio
async def test_mcp_returns_the_picture_with_the_outline(fake, agent, failed):
    async with Client(create_server(lambda _: agent, every_tool=True), mode="legacy") as client:
        result = await client.call_tool("evidence", {"evidence_id": "e1", "save": False})
        unknown = await client.call_tool("evidence", {"evidence_id": "gone"})
    assert not result.is_error and "Card declined" in result.content[0].text
    assert base64.b64decode(result.content[1].data) == b"jpeg" and result.content[1].mime_type == "image/jpeg"
    assert not list(agent.out_dir.glob("evidence-*"))
    assert unknown.is_error
