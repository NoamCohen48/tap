from __future__ import annotations

import json
from unittest.mock import MagicMock
from uuid import UUID, uuid4

import pytest

from tap_e2e import EmulatorAction, EmulatorLaunch, EmulatorNetwork, EmulatorPosterSlot, ServerError

from tap_agent import cli
from tap_agent.core import EXIT_NO_DAEMON, Agent, AgentError


def test_agent_can_boot_the_first_avd_without_attach():
    client = MagicMock()
    connection = client.connect.return_value.__enter__.return_value
    launch_id = str(uuid4())
    connection.start_emulator.return_value = EmulatorLaunch(launch_id, "emulator-5654")
    connection.wait_emulator_ready.return_value = "emulator-5654"
    agent = Agent("agent-test", client=client)

    args = cli.parser().parse_args(["emulator-start", "Medium_Phone", "5654", launch_id, "--headless"])
    assert json.loads(cli.run(args, agent)) == {"id": launch_id, "serial": "emulator-5654"}
    connection.start_emulator.assert_called_once_with(
        "Medium_Phone", 5654, launch_id=launch_id, headless=True, no_snapshot=False,
    )
    cli.run(cli.parser().parse_args(["emulator-start", "Medium_Phone", "5654"]), agent)
    made = connection.start_emulator.call_args.kwargs["launch_id"]
    assert str(UUID(made)) == made != launch_id
    connection.start_emulator.side_effect = ServerError("DEADLINE_EXCEEDED", "late")
    with pytest.raises(AgentError) as info:
        cli.run(cli.parser().parse_args(["emulator-start", "Medium_Phone", "5654"]), agent)
    lost = connection.start_emulator.call_args.kwargs["launch_id"]
    assert info.value.exit_code == EXIT_NO_DAEMON and f"`emulator-stop {lost}`" in str(info.value)
    args = cli.parser().parse_args(["emulator-wait", launch_id, "--timeout", "2s"])
    assert cli.run(args, agent) == "emulator-5654"
    connection.wait_emulator_ready.assert_called_once_with(launch_id, timeout=2.0)
    assert cli.run(cli.parser().parse_args(["emulator-stop", launch_id]), agent) == "emulator stopped"
    connection.stop_emulator.assert_called_once_with(launch_id)
    connection.attach_device.assert_not_called()


def test_agent_routes_attached_emulator_controls(monkeypatch, tmp_path):
    device = MagicMock()
    device.set_emulator_network_speed.return_value = EmulatorNetwork(128000, 256000, 0, 0)
    device.emulator_action.return_value = ""
    agent = Agent("agent-test", client=MagicMock())
    monkeypatch.setattr(agent, "_held", lambda: None)
    selected = MagicMock(return_value=device)
    monkeypatch.setattr(agent, "_device", selected)
    parse = cli.parser().parse_args

    result = cli.run(parse(["emulator-network", "--device", "emulator-5654",
                           "--upload-bps", "128000", "--download-bps", "256000"]), agent)
    assert json.loads(result)["download_bps"] == 256000
    selected.assert_called_once_with("emulator-5654")
    device.set_emulator_network_speed.assert_called_once_with(128000, 256000)

    image = tmp_path / "poster.png"
    image.write_bytes(b"fixture bytes")
    cli.run(parse(["emulator-camera", "table", "--png", str(image), "--default-baseline"]), agent)
    device.set_emulator_camera_image.assert_called_once_with(
        EmulatorPosterSlot.TABLE, b"fixture bytes", default_baseline=True,
    )
    cli.run(parse(["emulator-camera", "table"]), agent)
    device.clear_emulator_camera_image.assert_called_once_with(EmulatorPosterSlot.TABLE)
    cli.run(parse(["emulator-action", "battery-ac", "--no-ac-connected"]), agent)
    assert device.emulator_action.call_args.args == (EmulatorAction.BATTERY_AC,)
    assert device.emulator_action.call_args.kwargs["ac_connected"] is False
