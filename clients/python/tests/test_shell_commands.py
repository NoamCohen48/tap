# pyright: reportMissingImports=false
"""Exercise the shell RPC on an attached device."""

import time

import pytest  # type: ignore[import-not-found]
from tap_e2e import CallOutcome, FailureReason, ServerError

COUNT = "/data/local/tmp/tap-shell-count"


@pytest.fixture
def shell(tap_device):
    yield tap_device.shell
    tap_device.shell(["rm", "-f", COUNT])


def test_output_and_exit_code_are_the_commands_own(shell, tap_device):
    assert int(shell("getprop ro.build.version.sdk").stdout) == tap_device.info().api_level
    failed = shell("echo out; echo err >&2; exit 3")
    assert (failed.exit_code, failed.stdout, failed.stderr) == (3, "out\n", "err\n")
    assert [shell(f"exit {code}").exit_code for code in (1, 255)] == [1, 255]
    assert shell("cat").stdout == ""
    assert shell(["echo", "it's  $HOME", "*"]).stdout == "it's  $HOME *\n"
    assert shell("printf '\\000\\r\\n\\377'").stdout_bytes == b"\x00\r\n\xff"
    assert shell("screencap -p").stdout_bytes.startswith(b"\x89PNG\r\n\x1a\n")


def test_a_timeout_ends_the_command_with_its_children(shell):
    with pytest.raises(ServerError) as late:
        shell(f"(while :; do echo x >> {COUNT}; sleep 0.1; done) & wait", timeout=1.5)
    assert (late.value.reason, late.value.outcome) == (FailureReason.ADB_TIMEOUT, CallOutcome.UNKNOWN)
    size = shell(f"wc -c < {COUNT}").stdout
    assert int(size) > 0
    time.sleep(1)
    assert shell(f"wc -c < {COUNT}").stdout == size
