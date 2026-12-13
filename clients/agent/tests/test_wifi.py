from __future__ import annotations

import io

import grpc
import pytest

from tap_e2e import _gen as pb

from tap_agent import cli
from tap_agent.core import EXIT_FAILED, EXIT_USAGE

from .conftest import TOKEN


@pytest.fixture
def wifi_cli(fake, monkeypatch, capsys):
    monkeypatch.setenv("TAP_SERVER", fake.address)
    monkeypatch.setenv("TAP_TOKEN", TOKEN)
    assert cli.main(["attach", "emulator-5554"]) == 0
    capsys.readouterr()
    return fake.devices


@pytest.mark.parametrize(("args", "output", "fields"), [
    (["list"], "Lab Wi-Fi (nearby)", {"saved": False}),
    (["list", "--saved"], "Lab Wi-Fi (saved)", {"saved": True}),
    (["scan"], "Wi-Fi scan requested", {}),
    (["scan", "--wait", "--timeout", "1s"], "Lab Wi-Fi (fresh)", {"wait_timeout_ms": 1000}),
    (["connect", "Lab Wi-Fi"], "connected to Wi-Fi 'Lab Wi-Fi'", {"ssid": "Lab Wi-Fi"}),
])
def test_wifi_cli_routes_actions_to_the_daemon(wifi_cli, capsys, args, output, fields):
    assert cli.main(["wifi", *args]) == 0
    assert capsys.readouterr().out == output + "\n"
    [request] = wifi_cli.wifi_requests
    assert request.attached_device_id == "attached-emulator-5554"
    for field, value in fields.items():
        assert getattr(request, field) == value
    if args == ["scan"]:
        assert not request.HasField("wait_timeout_ms")


@pytest.mark.parametrize("failure", [False, True])
def test_wifi_password_from_stdin_is_omitted_from_cli_output(wifi_cli, monkeypatch, capsys, failure):
    password = "secret '$name' with spaces"
    monkeypatch.setattr("sys.stdin", io.StringIO(password + "\n"))
    if failure:
        wifi_cli.wifi_failure = (grpc.StatusCode.UNAVAILABLE, pb.FAILURE_REASON_DEVICE_SETTING,
                                 "Wi-Fi connection outcome is unknown")
    code = cli.main(["wifi", "connect", "Lab Wi-Fi", "--security", "wpa2", "--password-stdin"])
    captured = capsys.readouterr()
    [request] = wifi_cli.wifi_requests
    assert request.password == password and request.security == "wpa2"
    assert code == (EXIT_FAILED if failure else 0)
    assert password not in captured.out + captured.err
    if failure:
        assert "outcome is unknown" in captured.err


@pytest.mark.parametrize("args", [["scan", "--timeout", "1s"], ["list", "--wait"], ["connect"]])
def test_wifi_rejects_flags_for_other_actions(wifi_cli, capsys, args):
    assert cli.main(["wifi", *args]) == EXIT_USAGE
    assert not wifi_cli.wifi_requests
    assert capsys.readouterr().err.startswith("error:")
