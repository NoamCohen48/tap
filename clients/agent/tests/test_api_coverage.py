"""Fail on unclassified RPCs, operations, SDK APIs or a CLI/MCP argument difference nobody meant."""
# pyright: reportMissingImports=false
from __future__ import annotations

import importlib
import inspect
import json
from pathlib import Path

import pytest
from tap_e2e import (
    Analysis,
    App,
    AppData,
    CalendarEvents,
    Contacts,
    Device,
    Element,
    Elements,
    History,
    PhoneCalls,
    Selector,
    TapClient,
    TapConnection,
    TextMessages,
)
from tap_e2e import _gen as pb
from tap_e2e.element import ElementWait
from tap_e2e.screen import Screen

from tap_agent import cli
from tap_agent.commands import COMMANDS, build_cli
from tap_agent.core import APP_ACTIONS, WAIT_STATES

from .test_reference import _generator

ROOT = Path(__file__).resolve().parents[3]
REGISTRY = json.loads((ROOT / "clients/agent/api-coverage.json").read_text())
SDK = (TapClient, TapConnection, Analysis, Device, Contacts, CalendarEvents, PhoneCalls, TextMessages, App, AppData, Element, Elements, ElementWait, Screen, Selector, History)


@pytest.fixture(scope="module")
def tools():
    return _generator().mcp_tools()


def _check_tools(names, tools):
    assert names and set(names) <= set(tools), names


def test_every_rpc_and_execute_operation_is_classified(tools):
    actual = set()
    for path in (ROOT / "contracts/proto").glob("*.proto"):
        module = importlib.import_module(f"tap_e2e._gen.{path.stem}_pb2")
        actual.update(f"{service.full_name}.{method.name}"
            for service in module.DESCRIPTOR.services_by_name.values() for method in service.methods)
    covered = set()
    for service, methods in REGISTRY["rpcs"].items():
        for name, via in methods.items():
            covered.add(f"{service}.{name}")
            _check_tools(via, tools)
    excluded = REGISTRY["excluded_rpcs"]
    assert set(excluded) == {
        "tap.v1.ClientConnectionService.Observe", "tap.v1.ClientConnectionService.Events", "tap.v1.ClientConnectionService.StopIfIdle", "tap.v1.AppService.AwaitIdle",
        "tap.v1.TestService.BeginTest", "tap.v1.TestService.EndTest",
        "tap.v1.TestService.SaveTest",
        "tap.v1.DeviceService.InjectMicrophone", "tap.v1.DeviceService.ListenAudio",
        "tap.v1.AppMapService.EditMap", "tap.v1.AppMapService.DeleteMap", "tap.v1.AppMapService.GetMapPicture",
        "tap.v1.AppMapService.ExportMap", "tap.v1.AppMapService.ImportMap",
        "tap.v1.AppMapService.CompareMaps", "tap.v1.AppMapService.SetLearning", "tap.v1.AppMapService.ListLearning",
        "tap.v1.WatchService.Watch", "tap.v1.WatchService.WatchVideo",
        "tap.v1.WatchService.WatchLog", "tap.v1.WatchService.WatchHierarchy",
        "tap.v1.WatchService.WatchPerformance",
        "tap.v1.DeviceService.Shell",
        "tap.v1.DeviceService.ConnectWifi", "tap.v1.DeviceService.ListWifiAccessPoints", "tap.v1.DeviceService.ListSavedWifiNetworks", "tap.v1.DeviceService.ScanWifi",
    }
    assert all(excluded.values()) and not covered.intersection(excluded)
    assert covered | set(excluded) == actual
    assert set(REGISTRY["operations"]) == {f.name for f in pb.Command.DESCRIPTOR.oneofs_by_name["op"].fields}
    for via in REGISTRY["operations"].values():
        _check_tools(via, tools)


@pytest.mark.parametrize("cls", SDK, ids=lambda cls: cls.__name__)
def test_operational_sdk_methods_and_properties_do_not_silently_drift(cls, tools):
    actual = {name for name, member in inspect.getmembers(cls)
        if not name.startswith("_") and (inspect.isroutine(member) or isinstance(member, property))}
    classified = []
    for row in REGISTRY["sdk"][cls.__name__]:
        classified.extend(row["methods"])
        if row["tools"]:
            _check_tools(row["tools"], tools)
        else:
            assert row.get("reason"), row
    assert len(classified) == len(set(classified)), "duplicate SDK classifications"
    assert set(classified) == actual


# The arguments that only one surface has. Everything else is on both, built from one declaration.
ONE_SURFACE = {
    "devices": ({"action", "serial"}, set()),
    "deaths": ({"wait", "timeout"}, set()),
    "watch": ({"as_json"}, set()),
    "history": ({"name", "long"}, set()),
    "capture": ({"target", "older_than", "all_captures"}, set()),
    "screenshot": ({"as_json"}, {"save"}),
    "evidence": ({"as_json"}, {"save"}),
    "mic": (set(), {"action"}),
    "run": ({"script_args"}, {"path", "args"}),
}


def test_cli_and_mcp_take_the_same_arguments_but_for_a_few_on_purpose(tools):
    verbs = build_cli.verbs(cli.parser())
    differences = {}
    for name, command in COMMANDS.items():
        if "cli" in command.entries:
            dests = {action.dest for action in verbs[name]._actions}
            assert {param.name for param in command.entries["cli"].params} <= dests, name
        if "mcp" in command.entries:
            fields = set(tools[command.tool].input_schema["properties"])
            assert {param.mcp_name for param in command.entries["mcp"].params} <= fields, name
        if len(command.entries) == 2:
            on_cli, on_mcp = ({param.name for param in command.entries[surface].params} for surface in ("cli", "mcp"))
            if on_cli != on_mcp:
                differences[name] = (on_cli - on_mcp, on_mcp - on_cli)
    assert differences == ONE_SURFACE
    assert set(REGISTRY["sdk"]) == {cls.__name__ for cls in SDK}
    assert set(tools["app"].input_schema["properties"]["action"]["enum"]) == set(APP_ACTIONS)
    assert set(tools["wait"].input_schema["properties"]["state"]["enum"]) == set(WAIT_STATES)


def test_mcp_command_budgets_match_protocol_bound(tools):
    for tool in tools.values():
        for name, field in tool.input_schema["properties"].items():
            if name == "timeout" or name.endswith("timeout_seconds"):
                branches = field.get("anyOf", [field])
                numeric = [branch for branch in branches if branch.get("type") in ("number", "integer")]
                assert len(numeric) == 1, (tool.name, name)
                assert numeric[0].get("maximum") == 120, (tool.name, name)
                assert numeric[0].get("minimum") == .001, (tool.name, name)
