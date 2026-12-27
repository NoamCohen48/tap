from __future__ import annotations

import io
import json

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
    (["list"], '"Lab Wi-Fi"  wpa2/wpa3  -50 dBm  2437 MHz  02:15:b2:00:00:01  0.2s ago\n'
               "(hidden)  open  -50 dBm  2437 MHz  02:15:b2:00:00:01  age unknown", {}),
    (["list", "--saved"], '"Lab Wi-Fi"  wpa2/other', {}),
    (["scan"], "Wi-Fi scan requested", {}),
    (["scan", "--wait", "--timeout", "1s"], '"Lab Wi-Fi"  wpa2/wpa3  -50 dBm  2437 MHz  02:15:b2:00:00:01  0.0s ago', {"wait_timeout_ms": 1000}),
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


def test_wifi_lists_print_as_json(wifi_cli, capsys):
    assert cli.main(["wifi", "list", "--saved", "--json"]) == 0
    assert json.loads(capsys.readouterr().out) == [{"network_id": 4, "ssid": "Lab Wi-Fi", "security": ["WPA2_PERSONAL", "OTHER"]}]
    assert cli.main(["wifi", "scan", "--wait", "--json"]) == 0
    assert json.loads(capsys.readouterr().out)[0]["age_ms"] == 20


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
    assert request.password == password and request.security == pb.WIFI_SECURITY_WPA2_PERSONAL
    assert code == (EXIT_FAILED if failure else 0)
    assert password not in captured.out + captured.err
    if failure:
        assert "outcome is unknown" in captured.err


@pytest.mark.parametrize("args", [["scan", "--timeout", "1s"], ["list", "--wait"], ["scan", "--json"], ["connect"]])
def test_wifi_rejects_flags_for_other_actions(wifi_cli, capsys, args):
    assert cli.main(["wifi", *args]) == EXIT_USAGE
    assert not wifi_cli.wifi_requests
    assert capsys.readouterr().err.startswith("error:")
