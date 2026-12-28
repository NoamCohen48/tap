"""``Device.shell``: what is sent, what comes back, and how failures are reported."""

from __future__ import annotations

import grpc
import pytest

from tap_e2e import CallOutcome, ServerError, ShellResult
from tap_e2e import _gen as pb


def test_a_string_is_sent_as_a_script_and_a_list_as_arguments(fake, device):
    device.shell("ls /sdcard | wc -l")
    device.shell(["rm", "-f", "/sdcard/it's here"], timeout=2.5)
    script, arguments = fake.devices.shells
    assert (script.WhichOneof("command"), script.script, script.timeout_ms) == ("script", "ls /sdcard | wc -l", 30_000)
    assert list(arguments.arguments.values) == ["rm", "-f", "/sdcard/it's here"]
    assert arguments.timeout_ms == 2_500
    assert arguments.attached_device_id == device.attached_device_id


def test_a_result_has_text_bytes_and_an_exit_code_that_does_not_raise(fake, device):
    fake.devices.shell_answer = pb.ShellResponse(exit_code=1, stdout=b"caf\xc3\xa9\r\n\xff", stderr=b"no\n")
    result = device.shell("grep x y")
    assert result == ShellResult(1, b"caf\xc3\xa9\r\n\xff", b"no\n")
    assert (result.stdout, result.stderr, result.ok) == ("caf\u00e9\r\n\ufffd", "no\n", False)
    fake.devices.shell_answer = pb.ShellResponse(stdout=b"35\n")
    assert device.shell("getprop ro.build.version.sdk").ok


@pytest.mark.parametrize("command", [b"ls", 7, ["ls", 7]])
def test_a_command_of_another_type_is_refused_before_any_call(fake, device, command):
    with pytest.raises(TypeError):
        device.shell(command)
    assert fake.devices.shells == []


def test_a_lost_connection_is_unknown_and_the_command_is_not_sent_again(fake, device):
    fake.devices.shell_answer = (grpc.StatusCode.UNAVAILABLE, pb.FAILURE_REASON_ADB_FAILED, "lost", "", pb.CALL_OUTCOME_UNKNOWN)
    with pytest.raises(ServerError) as raised:
        device.shell("reboot")
    assert raised.value.outcome == CallOutcome.UNKNOWN
    assert len(fake.devices.shells) == 1
