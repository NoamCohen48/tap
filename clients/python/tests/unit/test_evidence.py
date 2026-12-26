"""Evidence of a failed step, against the fake daemon."""
# pyright: reportAttributeAccessIssue=false, reportMissingImports=false

import asyncio
import json

import grpc
import pytest

from tap_e2e import (
    AppVersion, AsyncTapClient, Bounds, CommandError, EvidenceMissingReason, EvidenceMoment, EvidencePolicy, EvidenceStatus,
    FailureReason, ServerError, TapClient, TapError, Toast, WaitTimeoutError, evidence_policy, text,
)
from tap_e2e import _gen as pb
from tap_e2e.client import _map_rpc_error

from .conftest import TOKEN

pytest_plugins = ["pytester"]


@pytest.fixture
def connection(fake):
    with TapClient.create(fake.address, TOKEN) as client, client.connect("evidence") as connection:
        yield connection


@pytest.fixture
def device(connection):
    return connection.attach_device("emulator-5554")


def captured(evidence_id="e1", **overrides) -> pb.GetEvidenceResponse:
    part = pb.EvidencePart(
        status=pb.EVIDENCE_STATUS_CAPTURED, captured_monotonic_ns=5, captured_at_epoch_ms=2500, after_command_ms=40,
    )
    fields = {
        "evidence_id": evidence_id, "serial": "emulator-5554", "session_generation": 3, "request_id": 9, "step": "pay",
        "moment": pb.EVIDENCE_MOMENT_AFTER_FAILURE, "screen": part, "image": part, "image_width": 20, "image_height": 10,
    } | overrides
    return pb.GetEvidenceResponse(
        evidence=pb.ScreenEvidence(**fields),
        screen=pb.EvidenceScreen(nodes=[pb.ScreenNode(text="Card declined")], display_width=200, display_height=100,
                                 toasts=[pb.ToastEvent(toast=pb.Toast(text="Try again", package_name="com.shop"))]),
        jpeg=b"jpeg",
    )


def failing(fake, code, evidence_id: str | None = "e1"):
    evidence = pb.CommandEvidence(after_evidence_id=evidence_id)
    fake.devices.responder = lambda command: pb.CommandResult(error=pb.Error(code=code), evidence=evidence)


def test_a_failed_command_leads_to_the_screen_it_left(fake, device, tmp_path):
    failing(fake, pb.ERR_NOT_FOUND)
    fake.evidence.responses["e1"] = captured()
    with pytest.raises(CommandError) as failed:
        device.screen.element(text("Pay")).tap()
    evidence = device.evidence(failed.value)
    assert (evidence.evidence_id, evidence.request_id, evidence.step) == ("e1", 9, "pay")
    assert evidence.moment is EvidenceMoment.AFTER_FAILURE
    assert evidence.screen.nodes[0].text == "Card declined"
    assert evidence.screen.toasts == (Toast("Try again", "com.shop"),)
    assert (evidence.image.bytes, evidence.image.media_type, evidence.image.width) == (b"jpeg", "image/jpeg", 20)
    assert (evidence.screen_part.after_command_ms, evidence.screen_part.captured_at) == (40, 2.5)
    saved = evidence.save_to(tmp_path)
    assert [path.name for path in saved] == ["emulator-5554.evidence.json", "emulator-5554.evidence.jpg"]
    document = json.loads(saved[0].read_text())
    assert document["screen"]["nodes"][0]["text"] == "Card declined" and "jpeg" not in document
    # An error that wraps the failure leads to it too, as does the id alone.
    wrapped = RuntimeError("checkout failed")
    wrapped.__cause__ = failed.value
    assert device.evidence(wrapped).evidence_id == device.evidence("e1").evidence_id


def test_a_missing_part_says_why_and_a_missing_picture_is_not_a_picture(fake, device):
    response = captured(image=pb.EvidencePart(
        status=pb.EVIDENCE_STATUS_MISSING, reason=pb.EVIDENCE_MISSING_REASON_SECURE_WINDOW, detail="com.bank",
    ))
    response.ClearField("jpeg")
    fake.evidence.responses["e1"] = response
    evidence = device.evidence("e1")
    assert evidence.image is None and evidence.screen is not None
    assert evidence.image_part.status is EvidenceStatus.MISSING
    assert evidence.image_part.reason is EvidenceMissingReason.SECURE_WINDOW
    assert evidence.image_part.captured_at is None
    assert "secure_window" in repr(evidence)


def test_an_error_without_evidence_and_an_id_no_longer_kept_are_errors(fake, device):
    failing(fake, pb.ERR_NOT_FOUND, None)
    with pytest.raises(CommandError) as failed:
        device.press_back()
    assert failed.value.evidence_id is None
    with pytest.raises(TapError, match="has no evidence"):
        device.evidence(failed.value)
    with pytest.raises(ServerError) as unknown:
        device.evidence("old")
    assert unknown.value.reason is FailureReason.UNKNOWN_EVIDENCE


def test_the_policy_is_set_at_attach_and_overridden_in_a_block(fake, connection):
    device = connection.attach_device("emulator-5554", evidence=EvidencePolicy(image=False))
    assert fake.devices.attach_requests[-1].evidence == pb.EvidencePolicy(image=False)
    policies = fake.devices.policies
    device.press_back()
    with evidence_policy(on_failure=False):
        device.press_back()
        with evidence_policy(image=True):
            device.press_back()
    device.press_back()
    assert policies == [
        None, pb.EvidencePolicy(on_failure=False), pb.EvidencePolicy(on_failure=False, image=True), None,
    ]


def test_the_screens_around_inputs_are_a_policy_too(fake, connection):
    device = connection.attach_device("emulator-5554")
    now = device.set_evidence_policy(EvidencePolicy(before_input=True, settle=1.5, packages=("com.shop",)))
    sent = fake.evidence.policies[-1]
    assert sent.attached_device_id == device.attached_device_id
    assert sent.policy == pb.EvidencePolicy(before_input=True, settle_ms=1500, packages=["com.shop"])
    assert now == device.evidence_policy == EvidencePolicy(True, True, True, False, False, 1.5, ("com.shop",))
    with evidence_policy(after_input=True, after_wait=True, settle=0, packages=["com.shop", "com.pay"]), evidence_policy(packages=[]):
        device.press_back()
    assert fake.devices.policies[-1] == pb.EvidencePolicy(after_input=True, after_wait=True, settle_ms=0, packages=["com.shop", "com.pay"])
    pictures = EvidencePolicy(before_input=True, image=False, history_image=True)
    assert device.set_evidence_policy(pictures) == EvidencePolicy(True, False, True, False, False, 0, None, True)
    with evidence_policy(history_image=False):
        device.press_back()
    assert fake.devices.policies[-1] == pb.EvidencePolicy(history_image=False)
    with pytest.raises(ValueError, match="settle"):
        EvidencePolicy(settle=6)
    with pytest.raises(TypeError, match="packages"):
        EvidencePolicy(packages="com.shop")


def test_history_has_the_screens_around_inputs_and_exports_them(fake, connection, tmp_path):
    part = pb.EvidencePart(status=pb.EVIDENCE_STATUS_CAPTURED)
    before = captured("b1", moment=pb.EVIDENCE_MOMENT_BEFORE_INPUT, call_seq=4, package_name="com.shop",
        image_sha256="ab", target=pb.InputTarget(bounds=[pb.Bounds(left=1, top=2, right=3, bottom=4)], touch_x=0, touch_y=3),
        app_version=pb.AppVersion(name="1.2", code=12))
    gone = pb.ScreenEvidence(evidence_id="b2", serial="emulator-5554", moment=pb.EVIDENCE_MOMENT_CLOSING, screen=part,
        image=pb.EvidencePart(status=pb.EVIDENCE_STATUS_MISSING, reason=pb.EVIDENCE_MISSING_REASON_EXPIRED))
    fake.evidence.responses["b1"] = before
    fake.history.extra[connection.id] = [
        pb.HistoryEntry(received_at_ms=1000, evidence=before.evidence), pb.HistoryEntry(received_at_ms=2000, evidence=gone),
    ]
    page = connection.client.history.read(connections=[connection])
    first, second = page.entries
    assert (first.kind, first.serial, first.evidence.call_seq) == ("evidence", "emulator-5554", 4)
    assert first.evidence.target.bounds == (Bounds(1, 2, 3, 4),) and first.evidence.target.touch == (0, 3)
    assert first.summary == "screen before call 4: com.shop, picture  [b1]"
    assert first.evidence.app_version == AppVersion("1.2", 12) and second.evidence.app_version is None
    assert second.evidence.target is None and second.evidence.call_seq is None and second.evidence.package_name is None
    assert second.summary == "screen (closing): structure, no picture (expired)  [b2]"
    assert json.loads(page.to_json())["entries"][0]["evidence"]["evidence_id"] == "b1"
    assert connection.client.evidence(first.evidence).screen.nodes[0].text == "Card declined"
    # The second screen is no longer kept at all: left out, not an error.
    saved = page.save_evidence(tmp_path)
    assert [path.suffix for path in saved] == [".json", ".jpg"]
    assert saved[0].name.startswith("19700101T000001000Z-") and "before_input" in saved[0].name


def test_a_wait_the_client_polls_asks_for_evidence_and_keeps_its_timeout(fake, connection):
    device = connection.attach_device("emulator-5554", evidence=EvidencePolicy(image=False))
    with pytest.raises(WaitTimeoutError) as timeout:
        device.await_until("the order", lambda: False, timeout=0)
    assert timeout.value.evidence_id == "asked-1"
    assert fake.evidence.captures[0].image is False
    with evidence_policy(on_failure=False), pytest.raises(WaitTimeoutError) as quiet:
        device.await_until("the order", lambda: False, timeout=0)
    assert quiet.value.evidence_id is None and len(fake.evidence.captures) == 1
    device.await_until("nothing", lambda: True, timeout=0)
    assert len(fake.evidence.captures) == 1
    fake.evidence.capture_failure = (grpc.StatusCode.NOT_FOUND, pb.FAILURE_REASON_UNKNOWN_ATTACHED_DEVICE, "gone")
    with pytest.raises(WaitTimeoutError, match="the order") as unanswered:
        device.await_until("the order", lambda: False, timeout=0)
    assert unanswered.value.evidence_id is None and "gone" in unanswered.value.evidence_missing
    with pytest.raises(TapError, match="gone"):
        device.evidence(unanswered.value)


def test_a_wait_the_server_runs_carries_its_evidence():
    failure = pb.Failure(reason=pb.FAILURE_REASON_HOST_WAIT_TIMEOUT, serial="s", waited_ms=5, evidence_id="e7")

    class Refused(grpc.RpcError):
        def code(self): return grpc.StatusCode.DEADLINE_EXCEEDED
        def details(self): return "waited"
        def trailing_metadata(self): return (("tap-failure-bin", failure.SerializeToString()),)

    assert _map_rpc_error(Refused()).evidence_id == "e7"


def test_async_clients_read_and_ask_for_evidence(fake):
    failing(fake, pb.ERR_NOT_FOUND)
    fake.evidence.responses["e1"] = captured()

    async def run():
        async with AsyncTapClient(fake.address, TOKEN) as client, client.connect("async") as connection:
            async with connection.attach_device("emulator-5554", evidence=EvidencePolicy(on_failure=True)) as device:
                with pytest.raises(CommandError) as failed:
                    await device.press_back()
                evidence = await device.evidence(failed.value)
                asked = await device.capture_evidence(image=False)
                changed = await device.set_evidence_policy(EvidencePolicy(before_input=True))
                assert device.evidence_policy == changed and changed.before_input
            return evidence, asked

    evidence, asked = asyncio.run(run())
    assert evidence.screen.nodes[0].text == "Card declined" and asked == "asked-1"
    assert fake.devices.attach_requests[-1].evidence.on_failure


@pytest.mark.parametrize("report", ["on", "off"])
def test_the_plugin_saves_the_evidence_of_the_failed_step(fake, pytester, monkeypatch, report):
    monkeypatch.setenv("PYTEST_DISABLE_PLUGIN_AUTOLOAD", "1")
    monkeypatch.setenv("TAP_SERVER", fake.address)
    monkeypatch.setenv("TAP_TOKEN", TOKEN)
    monkeypatch.setenv("TAP_SERIALS", "emulator-5554")
    monkeypatch.setenv("TAP_REPORT", report)
    monkeypatch.setenv("TAP_ARTIFACTS", str(pytester.path / "artifacts"))
    fake.evidence.responses |= {"e1": captured(), "asked-1": captured("asked-1", moment=pb.EVIDENCE_MOMENT_ON_REQUEST)}
    ok = pb.CommandResult(device_info=pb.DeviceInfo())
    fake.devices.responder = lambda command: ok if command.HasField("device_info") else pb.CommandResult(
        error=pb.Error(code=pb.ERR_NOT_FOUND), evidence=pb.CommandEvidence(after_evidence_id="e1"),
    )
    pytester.makepyfile("""
def test_passes(tap_device): pass
def test_command(tap_device): tap_device.press_back()
def test_assertion(tap_device): assert False
""")
    pytester.runpytest_subprocess("-p", "tap_e2e.pytest_plugin", "-q").assert_outcomes(passed=1, failed=2)
    # Only the assertion had no evidence of its own, and only then did the plugin ask.
    assert len(fake.evidence.captures) == 1
    found = sorted((pytester.path / "artifacts").rglob("*evidence*json"))
    assert {json.loads(path.read_text())["evidence"]["evidence_id"] for path in found} == {"e1", "asked-1"}
    assert len(list((pytester.path / "artifacts").rglob("*evidence*jpg"))) == 2


def test_the_plugin_keeps_the_screens_of_the_named_apps(fake, pytester, monkeypatch):
    monkeypatch.setenv("PYTEST_DISABLE_PLUGIN_AUTOLOAD", "1")
    monkeypatch.setenv("TAP_SERVER", fake.address)
    monkeypatch.setenv("TAP_TOKEN", TOKEN)
    monkeypatch.setenv("TAP_SERIALS", "emulator-5554")
    monkeypatch.setenv("TAP_SCREENS", "com.shop, com.shop.debug")
    pytester.makepyfile("def test_attached(tap_device): pass")
    pytester.runpytest_subprocess("-p", "tap_e2e.pytest_plugin", "-q").assert_outcomes(passed=1)
    policy = fake.devices.attach_requests[-1].evidence
    assert policy.before_input and list(policy.packages) == ["com.shop", "com.shop.debug"]
    assert not policy.HasField("on_failure"), "failures keep the server's default"


def test_capture_off_turns_evidence_off(fake, pytester, monkeypatch):
    monkeypatch.setenv("PYTEST_DISABLE_PLUGIN_AUTOLOAD", "1")
    monkeypatch.setenv("TAP_SERVER", fake.address)
    monkeypatch.setenv("TAP_TOKEN", TOKEN)
    monkeypatch.setenv("TAP_SERIALS", "emulator-5554")
    monkeypatch.setenv("TAP_CAPTURE", "off")
    pytester.makepyfile("def test_assertion(tap_device): assert False")
    pytester.runpytest_subprocess("-p", "tap_e2e.pytest_plugin", "-q").assert_outcomes(failed=1)
    assert fake.devices.attach_requests[-1].evidence.on_failure is False
    assert fake.devices.attach_requests[-1].evidence.HasField("on_failure")
    assert fake.evidence.captures == []


def test_an_exception_that_cannot_be_printed_does_not_end_the_run(fake, pytester, monkeypatch):
    # What a terminal gets of such text depends on the locale; this test reads it as UTF-8.
    monkeypatch.setenv("PYTHONIOENCODING", "utf-8:backslashreplace")
    monkeypatch.setenv("PYTEST_DISABLE_PLUGIN_AUTOLOAD", "1")
    monkeypatch.setenv("TAP_SERVER", fake.address)
    monkeypatch.setenv("TAP_TOKEN", TOKEN)
    monkeypatch.setenv("TAP_SERIALS", "emulator-5554")
    monkeypatch.setenv("TAP_RUN_FILE", "failed")
    pytester.makepyfile("""
class Broken(Exception):
    def __str__(self): raise RuntimeError("no text")
def test_broken(tap_device): raise Broken()
def test_surrogate(tap_device): raise ValueError("caf\\udce9")
def test_next(tap_device): pass
""")
    pytester.runpytest_subprocess("-p", "tap_e2e.pytest_plugin", "-q").assert_outcomes(passed=1, failed=2)
