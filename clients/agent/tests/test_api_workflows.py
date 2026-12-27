"""Practical SDK adapters: parameter forwarding, bounded loops and private artifacts."""
# pyright: reportMissingImports=false, reportAttributeAccessIssue=false
from __future__ import annotations

import dataclasses
import hashlib
import json
import re
import pathlib
import stat

import grpc
import pytest
from mcp import Client
from tap_e2e._gen.engine_version import API_COMPATIBILITY
from tap_e2e import ElementSnapshot, ScreenNode, Selector, SelectorCandidate, TapError, res
from tap_e2e import _gen as pb, _proto as proto

from tap_agent import AgentError, cli, output
from tap_agent.core import EXIT_USAGE
from tap_agent.mcp_server import create_server
from tap_agent.output import json_text


def test_detach_preserves_other_devices_and_the_session(fake, agent):
    agent.attach("first")
    agent.attach("second")
    with pytest.raises(AgentError, match="several devices"):
        agent.detach()
    assert "first" in agent.detach("first")
    assert fake.devices.detaches == ["attached-first"]
    assert len(fake.connections.live) == 1
    assert "second" in agent.sessions()
    agent.snapshot()  # the remaining device no longer needs an explicit serial
    assert fake.devices.snapshot_requests[-1].attached_device_id == "attached-second"
    agent.detach()
    assert "no device" in agent.sessions()


def test_the_snapshot_as_json_has_no_text_of_a_password_field():
    selector = res("hunter2-pin")
    node = dataclasses.replace(
        proto.screen_node(pb.ScreenNode(ref="e1", text="hunter2-pin", password=True)),
        selector=selector, candidates=(SelectorCandidate(selector, "text"),), hint="hunter2-pin", error="hunter2-pin",
        content_description="hunter2-pin",
    )
    assert "hunter2" not in json_text(node)
    assert "hunter2" in json_text(dataclasses.replace(node, password=False))
    names = {field.name for field in dataclasses.fields(ScreenNode)} | {field.name for field in dataclasses.fields(ElementSnapshot)}
    assert set(output.PASSWORD_FIELDS) <= names  # a renamed field would no longer be blanked


def test_metadata_candidates_and_exported_calls(fake, agent):
    fake.devices.listed = [pb.DeviceEntry(serial="first", state=pb.DEVICE_FREE,
        properties=pb.DeviceProperties(api_level=34, manufacturer="Google", model="Phone", emulator=True))]
    assert "API 34  Google Phone  emulator" in agent.devices()
    assert isinstance(json.loads(agent.server_info(as_json=True)), dict)
    assert f"api compatibility  {API_COMPATIBILITY}" in agent.server_info()
    agent.attach("first")
    fake.devices.responder = lambda c: pb.CommandResult(device_info=pb.DeviceInfo(current_package="com.example")) if c.WhichOneof("op") == "device_info" else None
    assert json.loads(agent.device_info(as_json=True))["current_package"] == "com.example"
    assert re.search(r"^current-package +com\.example$", agent.device_info(), re.M)
    agent.snapshot(as_json=True)
    assert fake.devices.snapshot_requests[-1].selector_candidates
    agent.tap("id=save")
    agent.history("mark", "second")
    agent.tap("id=cancel")
    document = json.loads(agent.history(as_json=True))
    calls = [e["call"] for e in document["entries"] if e["kind"] == "call"]
    # Every call is in the history; the two made by steps carry their step ids.
    assert [c["step"] for c in calls if c.get("step")] == [step["id"] for step in document["steps"]]
    assert any("read_toast_history" in c.get("command", {}) for c in calls if not c.get("step"))  # the snapshot's, no step
    second = document["steps"][1]
    only = json.loads(agent.history(step=second["id"], as_json=True))
    assert [e["call"]["step"] for e in only["entries"] if e["kind"] == "call"] == [second["id"]]
    assert [s["id"] for s in only["steps"]] == [second["id"]]


def test_app_queries_and_visibility_reuse_sdk(fake, agent, client, monkeypatch):
    agent.attach("first")
    assert agent.app("installed", "com.example") == "com.example is installed"
    assert agent.app("installed", "com.example", as_json=True) == "true"
    with pytest.raises(AgentError, match="--json goes with the reads"):
        agent.app("stop", "com.example", as_json=True)
    calls = []
    def process(request, timeout):
        calls.append(request)
        return pb.ProcessResponse(process=pb.ProcessIdentity(pid=42, start_token="identity"))
    monkeypatch.setattr(client.apps, "Process", process)
    identity = json.loads(agent.app("process", "com.example", timeout=4, as_json=True))
    assert agent.app("process", "com.example") == "com.example pid 42 (start identity)"
    assert identity == {"pid": 42, "start_token": "identity", "launch_timing": None}
    assert calls[0].timeout_ms == 4000
    assert calls[0].app.client_connection_id in fake.connections.live
    assert calls[0].app.attached_device_id == "attached-first"
    agent.app("visible", "com.example", timeout=3)
    assert fake.devices.commands[-1].WhichOneof("op") == "wait_app_visible"
    assert fake.devices.commands[-1].timeout_ms == 3000
    agent.app("launch", "com.example", timeout=5)
    assert fake.apps.launches[-1].timeout_ms == 5000


def test_configurable_stability_uses_explicit_package(fake, agent):
    agent.attach("first")
    agent.settle(package="com.example", timeout=2, stable_for=0.2, signal="pixels")
    command, observation = fake.devices.commands
    assert observation.WhichOneof("op") == "read_toast_history"
    assert command.WhichOneof("op") == "wait_screen_stable"
    assert command.timeout_ms == 2000
    assert command.wait_screen_stable.package_name == "com.example"
    assert command.wait_screen_stable.stable_for_ms == 200
    assert command.wait_screen_stable.signal == pb.STABILITY_PIXELS


def test_gesture_distance_and_targeted_typing(fake, agent):
    agent.attach("first")
    agent.scroll("id=list", "down", percent=25, timeout=4)
    assert fake.devices.commands[-1].scroll.distance_percent == 25
    assert fake.devices.commands[-1].timeout_ms == 4000
    agent.swipe("id=item", "left", percent=35, timeout=3)
    assert fake.devices.commands[-1].swipe.distance_percent == 35
    agent.fling("id=list", "up", timeout=2)
    assert fake.devices.commands[-1].timeout_ms == 2000
    before = len(fake.devices.commands)
    agent.type("secret", target="id=input", timeout=5, focus_timeout=2, sensitive=True)
    commands = fake.devices.commands[before:]
    assert [c.WhichOneof("op") for c in commands] == ["tap", "wait_state", "type_text"]
    assert commands[1].wait_state.condition.flag.property == pb.FLAG_FOCUSED and commands[1].timeout_ms == 2000
    assert commands[0].tap.selector.node == res("input")._proto.node
    assert commands[-1].type_text.sensitive
    assert commands[0].timeout_ms == commands[-1].timeout_ms == 5000
    before = len(fake.devices.commands)
    agent.type("more", target="id=input", await_focus=False)
    assert [c.WhichOneof("op") for c in fake.devices.commands[before:]] == ["tap", "type_text"]


def test_scroll_until_has_count_and_deadline_bounds(fake, agent):
    agent.attach("first")
    checks = 0
    def respond(command):
        nonlocal checks
        if command.WhichOneof("op") == "exists":
            checks += 1
            return pb.CommandResult(bool=checks == 3)
    fake.devices.responder = respond
    assert "found" in agent.scroll_until("id=list", "text=Last", max_scrolls=2, percent=30, timeout=3)
    assert [c.WhichOneof("op") for c in fake.devices.commands] == ["exists", "scroll", "exists", "scroll", "exists"]
    assert all(c.scroll.distance_percent == 30 for c in fake.devices.commands if c.WhichOneof("op") == "scroll")
    fake.devices.responder = lambda c: pb.CommandResult(bool=False) if c.WhichOneof("op") == "exists" else None
    before = len(fake.devices.commands)
    with pytest.raises(AgentError):
        agent.scroll_until("id=list", "text=Missing", max_scrolls=1, timeout=1)
    assert len([c for c in fake.devices.commands[before:] if c.WhichOneof("op") == "scroll"]) == 1


def test_capture_saves_private_new_outputs_and_references_them(fake, agent, tmp_path):
    agent.attach("first")
    directory = tmp_path / "bundle"
    first, *rest = agent.capture(out=directory).splitlines()
    assert first.startswith("capture ") and first.endswith(f" saved to {directory}")
    paths = [pathlib.Path(path) for path in rest]
    assert paths and all(path.exists() and stat.S_IMODE(path.stat().st_mode) == 0o600 for path in paths)
    saved = json.loads(agent.history(as_json=True))["artifacts"]
    assert saved[0]["parts"] == [path.name for path in paths]
    assert saved[0]["storage"] == "external_local_files"


@pytest.fixture
def recorder(client, monkeypatch):
    class RecordingCall(list):
        def cancel(self):
            pass

    class Stub:
        payload = b"recording content"
        digest = hashlib.sha256(payload).hexdigest()
        starts = []
        stops = []
        failure = False
        start_failure = False
        def start(self, request, timeout):
            self.starts.append(request)
            if self.start_failure:
                raise TapError("lost start acknowledgement")
            return pb.StartRecordingResponse(audio_source=request.audio_source)
        def stop(self, request):
            self.stops.append(request)
            if self.failure:
                raise TapError("lost recording acknowledgement")
            return RecordingCall([
                pb.StopRecordingResponse(chunk=self.payload),
                pb.StopRecordingResponse(result=pb.RecordingResult(format="mkv", sha256=self.digest)),
            ])
    stub = Stub()
    monkeypatch.setattr(client.device_stub, "StartRecording", stub.start)
    monkeypatch.setattr(client.device_stub, "StopRecording", stub.stop)
    return stub


def test_recording_start_failure_is_not_replayed(agent, recorder):
    agent.attach("first")
    recorder.start_failure = True
    with pytest.raises(AgentError, match="do not repeat start automatically"):
        agent.recording("start")
    assert len(recorder.starts) == 1 and not recorder.stops


def test_targeted_typing_does_not_type_after_failed_focus(fake, agent):
    agent.attach("first")
    fake.devices.responder = lambda c: (
        pb.CommandResult(error=pb.Error(code=pb.ERR_WAIT_TIMEOUT, detail="STATE_NOT_REACHED", last_state=pb.ElementSnapshot()))
        if c.WhichOneof("op") == "wait_state"
        else None
    )
    with pytest.raises(AgentError, match="focused"):
        agent.type("not injected", target="id=input", focus_timeout=.02)
    assert sum(c.WhichOneof("op") == "tap" for c in fake.devices.commands) == 1
    assert all(c.WhichOneof("op") != "type_text" for c in fake.devices.commands)


@pytest.mark.parametrize("verb,arguments", [
    ("fill", ["id=input", "text"]), ("clear", ["id=input"]),
    ("submit", ["id=input"]), ("action", ["id=input", "expand"]),
    ("progress", ["id=input", "4"]),
])
def test_element_input_budgets_are_forwarded(fake, agent, verb, arguments):
    agent.attach("first")
    cli.run(cli.parser().parse_args([verb, *arguments, "--timeout", "2s", "--no-settle"]), agent)
    assert fake.devices.commands[-1].timeout_ms == 2000


def test_recording_tracks_identity_checksum_and_private_outputs(agent, recorder, tmp_path):
    agent.attach("first")
    assert agent.recording("start", video=False, audio="mic", seconds=1.5) == "recording started with mic audio"
    request = recorder.starts[0]
    assert not request.video and request.audio_source == pb.AUDIO_SOURCE_MIC and request.max_duration_ms == 1_500
    assert request.attached_device_id == "attached-first"
    output = tmp_path / "out.mkv"
    assert str(output) in agent.recording("stop", out=str(output))
    canonical = list(agent.out_dir.glob("recording-*/recording.mkv"))
    assert len(canonical) == 1
    for path in [output, canonical[0]]:
        assert path.read_bytes() == recorder.payload
        assert stat.S_IMODE(path.stat().st_mode) == 0o600
    assert stat.S_IMODE(canonical[0].parent.stat().st_mode) == 0o700
    assert recorder.stops[0].client_connection_id == request.client_connection_id
    with pytest.raises(AgentError, match="already exists"):
        agent.recording("stop", out=str(output))
    assert len(recorder.stops) == 1


def test_recording_failures_never_replay_and_custom_copy_keeps_canonical(agent, recorder, tmp_path):
    agent.attach("first")
    recorder.failure = True
    with pytest.raises(AgentError, match="lost recording acknowledgement"):
        agent.recording("stop")
    assert len(recorder.stops) == 1 and not recorder.starts
    recorder.failure = False
    invalid = tmp_path / "not-a-directory"
    invalid.write_text("preserve")
    with pytest.raises(AgentError, match="artifact is saved at"):
        agent.recording("stop", out=str(invalid / "capture.mkv"))
    assert len(recorder.stops) == 2 and not recorder.starts
    assert list(agent.out_dir.glob("recording-*/recording.mkv"))[0].read_bytes() == recorder.payload
    recorder.digest = "bad"
    with pytest.raises(AgentError, match="checksum"):
        agent.recording("stop")
    assert len(recorder.stops) == 3


@pytest.mark.parametrize("method,kwargs", [
    ("scroll", {"target": "id=list", "direction": "down", "percent": True}),
    ("swipe", {"target": "id=list", "finger": "down", "percent": 101}),
    ("scroll_until", {"target": "id=list", "destination": "id=end", "max_scrolls": 0}),
    ("scroll_until", {"target": "id=list", "destination": "id=end", "timeout": 121}),
    ("type", {"text": "x", "await_focus": False}),
    ("type", {"text": "x", "target": "id=input", "await_focus": False, "focus_timeout": 1}),
    ("fill", {"target": "id=input", "text": "x", "timeout": .0001}),
    ("settle", {"stable_for": 31}), ("settle", {"stable_for": .0001}),
    ("settle", {"stable_for": 2, "timeout": 1}), ("settle", {"signal": "unknown"}),
    ("snapshot", {"as_json": True, "level": "all"}),
    ("history", {"start": "invalid"}), ("history", {"limit": 0}), ("history", {"as_json": 1}),
    ("history", {"action": "keep", "value": "stop"}), ("history", {"action": "keep", "value": "export", "name": "x"}), ("history", {"action": "read", "name": "x"}), ("history", {"action": "driver"}), ("history", {"value": "x"}),
    ("history", {"step": "1", "last_action": True}),
    ("wait", {"target": "id=input", "state": "count", "value": "²"}),
    ("wait", {"target": "id=input", "state": "count", "value": "9" * 5000}),
    ("wait", {"target": "id=input", "state": "count", "value": 10**5000}),
    ("recording", {"action": "start", "video": False}),
    ("recording", {"action": "start", "video": False, "audio": "mic", "seconds": 0}),
    ("recording", {"action": "stop", "audio": "mic"}),
    ("recording", {"action": "start", "audio": "speaker"}),
    ("listen", {}), ("listen", {"seconds": 0}), ("listen", {"seconds": 1, "source": "speaker"}), ("listen", {"action": "pause"}),
    ("listen", {"action": "start", "seconds": 1}), ("listen", {"action": "start", "out": "x.opus"}), ("listen", {"action": "stop", "source": "mic"}),
    ("app", {"action": "installed", "package": "com.example", "timeout": 2}),
])
def test_invalid_workflows_fail_before_connection_lookup(agent, method, kwargs):
    with pytest.raises(AgentError) as error:
        getattr(agent, method)(**kwargs)
    assert error.value.exit_code == EXIT_USAGE


def test_cli_forwards_new_parameters(fake, agent):
    agent.attach("first")
    def run(args):
        return cli.run(cli.parser().parse_args(args), agent)
    run(["scroll", "id=list", "down", "--percent", "40", "--timeout", "4s", "--no-settle"])
    assert fake.devices.commands[-1].scroll.distance_percent == 40
    assert fake.devices.commands[-1].timeout_ms == 4000
    run(["type", "id=input", "hello", "--no-await-focus", "--sensitive", "--no-settle"])  # target first, as for fill
    assert fake.devices.commands[-1].type_text.text == "hello"
    assert fake.devices.commands[-1].type_text.sensitive
    assert [c.WhichOneof("op") for c in fake.devices.commands[-2:]] == ["tap", "type_text"]
    run(["type", "id=input", "--no-settle"])  # one word is the text, typed into the focused field
    assert fake.devices.commands[-1].type_text.text == "id=input"
    assert fake.devices.commands[-2].WhichOneof("op") != "tap"
    with pytest.raises(SystemExit):
        cli.parser().parse_args(["type", "hello", "--target", "id=input"])
    run(["settle", "--package", "com.example", "--signal", "all", "--stable-for", "100ms"])
    assert fake.devices.commands[-2].wait_screen_stable.stable_for_ms == 100
    assert fake.devices.commands[-2].wait_screen_stable.signal == pb.STABILITY_ALL
    assert fake.devices.commands[-1].WhichOneof("op") == "read_toast_history"
    assert json.loads(run(["app", "installed", "com.example", "--json"])) is True
    events = [e["call"] for e in json.loads(run(["history", "--json"]))["entries"] if e["kind"] == "call"]
    assert any("wait_screen_stable" in event.get("command", {}) for event in events)
    assert events[-1]["command"].get("read_toast_history") == {}
    assert "detached" in run(["detach"])


@pytest.mark.anyio
async def test_mcp_workflow_schema_and_forwarding(fake, agent):
    agent.attach("first")
    server = create_server(lambda _: agent, default_session="agent", every_tool=True)
    async with Client(server, mode="legacy") as client:
        tools = {t.name: t for t in (await client.list_tools()).tools}
        assert "installed" in tools["app"].input_schema["properties"]["action"]["enum"]
        result = await client.call_tool("scroll", {"target": "id=list", "direction": "down", "percent": 45, "timeout_seconds": 4})
        assert not result.is_error
        assert _last(fake, "scroll").scroll.distance_percent == 45
        assert _last(fake, "scroll").timeout_ms == 4000
        result = await client.call_tool("settle", {"package": "com.example", "signal": "pixels", "stable_for_seconds": .1})
        assert not result.is_error
        assert fake.devices.commands[-2].wait_screen_stable.signal == pb.STABILITY_PIXELS
        assert _last(fake, "read_toast_history") is not None
        result = await client.call_tool("type", {"text": "hello", "target": "id=input", "await_focus": False})
        assert not result.is_error
        assert _last(fake, "type_text") is not None
        result = await client.call_tool("detach", {})
        assert not result.is_error and fake.devices.detaches == ["attached-first"]


def test_private_outputs_appear_whole_or_not_at_all(tmp_path, monkeypatch):
    from tap_agent import output

    target = tmp_path / "out" / "history.json"
    assert output.save_private(target, b"data") == target
    assert target.read_bytes() == b"data" and stat.S_IMODE(target.stat().st_mode) == 0o600
    with pytest.raises(FileExistsError):
        output.save_private(target, b"other")
    assert target.read_bytes() == b"data"
    link = tmp_path / "out" / "link.json"
    link.symlink_to(tmp_path / "elsewhere")
    with pytest.raises(FileExistsError):
        output.save_private(link, b"other")
    assert not (tmp_path / "elsewhere").exists()

    def full_disk(descriptor):
        raise OSError(28, "No space left on device")
    monkeypatch.setattr(output.os, "fsync", full_disk)
    with pytest.raises(OSError, match="No space"):
        output.save_private(tmp_path / "out" / "partial.json", b"data")
    assert sorted(p.name for p in (tmp_path / "out").iterdir()) == ["history.json", "link.json"]


def test_device_info_includes_the_top_activity_in_text_and_json(fake, agent, monkeypatch, client):
    agent.attach("first")
    fake.devices.foreground = ("com.shop", "com.shop.CheckoutActivity")
    text = agent.device_info()
    assert re.search(r"^foreground-activity +com\.shop/com\.shop\.CheckoutActivity$", text, re.M)
    # The conditions read as `condition` prints them: its names, on/off.
    assert re.search(r"^dark-mode +off$", text, re.M) and re.search(r"^animations +(on|off)$", text, re.M)
    assert not re.search(r"^(dark mode|animations enabled) ", text, re.M)
    document = json.loads(agent.device_info(as_json=True))
    assert document["foreground_activity"] == {"package_name": "com.shop", "class_name": "com.shop.CheckoutActivity"}
    assert document["foreground_activity_error"] is None
    fake.devices.foreground = None
    assert re.search(r"^foreground-activity +none$", agent.device_info(), re.M)
    document = json.loads(agent.device_info(as_json=True))
    assert document["foreground_activity"] is None and document["foreground_activity_error"] is None
    def broken(request, timeout=None):
        raise TapError("activity read lost")
    monkeypatch.setattr(client.device_stub, "GetForegroundActivity", broken)
    assert re.search(r"^foreground-activity +unavailable \(TapError: .*activity read lost", agent.device_info(), re.M)
    document = json.loads(agent.device_info(as_json=True))
    assert document["foreground_activity"] is None and "activity read lost" in document["foreground_activity_error"]


def test_media_record_and_listen_take_a_duration():
    parser = cli.parser()
    assert parser.parse_args(["media-record", "start", "--for", "20s"]).duration == 20
    assert parser.parse_args(["media-record", "start", "--for", "1m"]).duration == 60
    assert parser.parse_args(["media-record", "start", "--for", "1500ms"]).duration == 1.5
    assert parser.parse_args(["listen", "--for", "500ms"]).duration == 0.5
    for bad in (["--max-seconds", "20"], ["--max", "20s"]):
        with pytest.raises(SystemExit):
            parser.parse_args(["media-record", "start", *bad])


def _last(fake, op):
    """The newest command of ``op``: an MCP action settles by default, so commands follow it."""
    return next((c for c in reversed(fake.devices.commands) if c.WhichOneof("op") == op), None)


@pytest.fixture
def tracer(client, monkeypatch):
    class TraceCall(list):
        def cancel(self):
            pass

    class Stub:
        payload = b"perfetto trace bytes"
        digest = hashlib.sha256(payload).hexdigest()
        ended_before_stop = False
        starts = []
        stops = []
        failure = False

        def start(self, request, timeout):
            self.starts.append(request)
            return pb.StartSystemTraceResponse(config_text="duration_ms: 60000")

        def stop(self, request):
            self.stops.append(request)
            if self.failure:
                raise TapError("lost trace acknowledgement")
            return TraceCall([
                pb.StopSystemTraceResponse(chunk=self.payload),
                pb.StopSystemTraceResponse(result=pb.SystemTraceResult(
                    attached_device_id=request.attached_device_id, size_bytes=len(self.payload),
                    sha256=self.digest, format="perfetto-trace", ended_before_stop=self.ended_before_stop)),
            ])
    stub = Stub()
    monkeypatch.setattr(client.device_stub, "StartSystemTrace", stub.start)
    monkeypatch.setattr(client.device_stub, "StopSystemTrace", stub.stop)
    return stub


def test_trace_forwards_the_built_in_config_and_saves_privately(agent, tracer, tmp_path):
    agent.attach("first")
    assert "after 30s" in agent.trace("start", app_packages=["com.shop"], categories=["gfx"], buffer_size_kb=2048, max_seconds=30)
    built = tracer.starts[0].built_in
    assert list(built.app_packages) == ["com.shop"] and list(built.atrace_categories) == ["gfx"]
    assert (built.buffer_size_kb, built.max_seconds) == (2048, 30)
    assert tracer.starts[0].attached_device_id == "attached-first"
    output = tmp_path / "out.perfetto-trace"
    tracer.ended_before_stop = True
    message = agent.trace("stop", out=str(output))
    assert str(output) in message and "time limit" in message and "ui.perfetto.dev" in message
    canonical = list(agent.out_dir.glob("trace-first-*/trace.perfetto-trace"))
    assert len(canonical) == 1
    for path in [output, canonical[0]]:
        assert path.read_bytes() == tracer.payload
        assert stat.S_IMODE(path.stat().st_mode) == 0o600
    assert stat.S_IMODE(canonical[0].parent.stat().st_mode) == 0o700


def test_trace_config_file_replaces_the_built_in_options(agent, tracer, tmp_path):
    agent.attach("first")
    config = tmp_path / "trace.pbtxt"
    config.write_text("duration_ms: 5000\n")
    with pytest.raises(AgentError, match="replaces"):
        agent.trace("start", config=str(config), max_seconds=5)
    with pytest.raises(AgentError, match="only for start"):
        agent.trace("stop", max_seconds=5)
    with pytest.raises(AgentError, match="cannot read"):
        agent.trace("start", config=str(tmp_path / "missing"))
    assert not tracer.starts
    agent.trace("start", config=str(config))
    assert tracer.starts[0].config_text == "duration_ms: 5000\n"
    args = cli.parser().parse_args(["trace", "start", "--app", "a", "--app", "b", "--for", "2m"])
    assert args.app_packages == ["a", "b"] and args.duration == 120


def test_trace_records_native_and_java_heap_profiles(agent, tracer):
    agent.attach("first")
    with pytest.raises(AgentError, match="for --native-heap"):
        agent.trace("start", java_heap=["com.shop"], heap_sampling_bytes=1024)
    with pytest.raises(AgentError, match="lists of names"):
        agent.trace("start", native_heap="com.shop")
    assert not tracer.starts
    agent.trace("start", native_heap=["com.shop"], heap_sampling_bytes=1024, java_heap=["com.shop"])
    built = tracer.starts[0].built_in
    assert list(built.native_heap_packages) == ["com.shop"] and built.native_heap_sampling_bytes == 1024
    assert list(built.java_heap_packages) == ["com.shop"]
    args = cli.parser().parse_args(["trace", "start", "--native-heap", "a", "--java-heap", "b", "--heap-sampling-bytes", "512"])
    assert (args.native_heap, args.java_heap, args.heap_sampling_bytes) == (["a"], ["b"], 512)


def test_trace_stop_failures_are_never_replayed(agent, tracer, tmp_path):
    agent.attach("first")
    tracer.failure = True
    with pytest.raises(AgentError, match="do not repeat stop automatically"):
        agent.trace("stop")
    assert len(tracer.stops) == 1
    tracer.failure = False
    invalid = tmp_path / "not-a-directory"
    invalid.write_text("preserve")
    with pytest.raises(AgentError, match="it is saved at"):
        agent.trace("stop", out=str(invalid / "trace.perfetto-trace"))
    assert len(tracer.stops) == 2
    tracer.digest = "bad"
    with pytest.raises(AgentError, match="checksum"):
        agent.trace("stop")
    assert len(tracer.stops) == 3


def test_heap_saves_a_verified_dump_privately_and_reports_refusals(agent, client, monkeypatch, tmp_path):
    payload = b"JAVA PROFILE 1.0.3\0heap"
    requests = []
    refusal = []

    class Parts(list):
        def cancel(self):
            pass

    def dump(request):
        requests.append(request)
        if refusal:
            raise TapError("Android did not dump the heap: java.lang.SecurityException: Process not debuggable")
        return Parts([
            pb.DumpHeapResponse(chunk=payload),
            pb.DumpHeapResponse(result=pb.HeapDumpResult(
                attached_device_id=request.attached_device_id, package_name=request.package_name, pid=4321,
                size_bytes=len(payload), sha256=hashlib.sha256(payload).hexdigest(), format="android-hprof")),
        ])
    monkeypatch.setattr(client.device_stub, "DumpHeap", dump)
    agent.attach("first")
    output = tmp_path / "shop.hprof"
    message = agent.heap("com.shop", collect_garbage=True, out=str(output))
    assert str(output) in message and "pid 4321" in message and "hprof" in message
    assert (requests[0].package_name, requests[0].collect_garbage) == ("com.shop", True)
    canonical = list(agent.out_dir.glob("heap-first-*/heap.hprof"))
    assert len(canonical) == 1
    for path in [output, canonical[0]]:
        assert path.read_bytes() == payload
        assert stat.S_IMODE(path.stat().st_mode) == 0o600
    with pytest.raises(AgentError, match="already exists"):
        agent.heap("com.shop", out=str(output))
    refusal.append(True)
    with pytest.raises(AgentError, match="not debuggable"):
        agent.heap("com.shop")
    assert len(requests) == 2
    args = cli.parser().parse_args(["heap", "com.shop", "--gc", "-o", "x.hprof"])
    assert (args.package, args.collect_garbage, args.out) == ("com.shop", True, "x.hprof")


def test_profile_samples_or_traces_and_saves_the_file_privately(agent, client, monkeypatch, tmp_path):
    payload = b"PERFILE2profile"
    starts = []
    stops = []

    class Parts(list):
        def cancel(self):
            pass

    def start(request, timeout):
        starts.append(request)
        return pb.StartAppProfileResponse(clock_id="clock", pid=77 if request.HasField("method_trace") else 0)

    def stop(request):
        stops.append(request)
        fmt = "art-method-trace" if starts[-1].HasField("method_trace") else "simpleperf-perf-data"
        return Parts([
            pb.StopAppProfileResponse(chunk=payload),
            pb.StopAppProfileResponse(result=pb.AppProfileResult(
                attached_device_id=request.attached_device_id, package_name=starts[-1].package_name,
                size_bytes=len(payload), sha256=hashlib.sha256(payload).hexdigest(), format=fmt,
                profiler_output="simpleperf I cmd_record.cpp:891] Samples recorded: 812. Samples lost: 0.\n")),
        ])
    monkeypatch.setattr(client.device_stub, "StartAppProfile", start)
    monkeypatch.setattr(client.device_stub, "StopAppProfile", stop)
    agent.attach("first")
    with pytest.raises(AgentError, match="needs the app's package"):
        agent.profile("start")
    with pytest.raises(AgentError, match="for --method-trace"):
        agent.profile("start", "com.shop", every_call=True)
    with pytest.raises(AgentError, match="simpleperf options"):
        agent.profile("start", "com.shop", method_trace=True, frequency_hz=100)
    with pytest.raises(AgentError, match="only for start"):
        agent.profile("stop", "com.shop")
    assert not starts
    assert "simpleperf ends it by itself after 20s" in agent.profile("start", "com.shop", frequency_hz=500, call_graph="none", max_seconds=20)
    sampling = starts[0].cpu_sampling
    assert (sampling.frequency_hz, sampling.event, sampling.max_seconds) == (500, "cpu-clock", 20)
    assert sampling.call_graph == pb.CpuSamplingConfig.CALL_GRAPH_NONE
    output = tmp_path / "shop.perf.data"
    message = agent.profile("stop", out=str(output))
    assert str(output) in message and "Samples recorded: 812" in message and "simpleperf report" in message
    canonical = list(agent.out_dir.glob("profile-first-*/profile.perf.data"))
    assert len(canonical) == 1
    for path in [output, canonical[0]]:
        assert path.read_bytes() == payload
        assert stat.S_IMODE(path.stat().st_mode) == 0o600
    assert "pid 77" in agent.profile("start", "com.shop", method_trace=True, sampling_interval_us=250)
    assert starts[1].method_trace.sampling_interval_us == 250
    assert "ui.perfetto.dev" in agent.profile("stop")
    assert list(agent.out_dir.glob("profile-first-*/profile.trace"))
    args = cli.parser().parse_args(["profile", "start", "com.shop", "--method-trace", "--every-call"])
    assert (args.package, args.method_trace, args.every_call) == ("com.shop", True, True)


def test_app_launch_times_prints_android_logged_times(agent, client, monkeypatch):
    requests = []

    def reports(request, timeout):
        requests.append(request)
        return pb.LaunchReportsResponse(clock_id="clock", reports=[
            pb.LaunchReport(kind=pb.LAUNCH_REPORT_KIND_DISPLAYED, package_name="com.shop", activity=".Main", duration_ms=812),
            pb.LaunchReport(kind=pb.LAUNCH_REPORT_KIND_FULLY_DRAWN, package_name="com.shop", activity=".Main", duration_ms=1430,
                            host_monotonic_ns=9),
        ])
    monkeypatch.setattr(client.apps, "LaunchReports", reports)
    agent.attach("first")
    text = agent.app("launch-times", "com.shop", timeout=5)
    assert text == "com.shop launch times (oldest first):\nDisplayed .Main +812 ms\nFully drawn .Main +1430 ms"
    assert requests[0].await_fully_drawn_ms == 5000 and requests[0].app.package_name == "com.shop"
    value = json.loads(agent.app("launch-times", "com.shop", as_json=True))
    assert [r["kind"] for r in value] == ["DISPLAYED", "FULLY_DRAWN"] and value[1]["host_monotonic_ns"] == 9
    assert requests[1].await_fully_drawn_ms == 0
    with pytest.raises(AgentError, match="at most 120 seconds"):
        agent.app("launch-times", "com.shop", timeout=121)


def _capture() -> pb.PerformanceCapture:
    def frame(host, ms, flags=0):
        return pb.FrameTiming(pid=7, window=0, flags=flags, intended_vsync_ns=host, frame_completed_ns=host + ms * 1_000_000, host_monotonic_ns=host)
    return pb.PerformanceCapture(
        clock_id="clock", attached_device_id="attached-first", package_name="com.shop",
        started_monotonic_ns=0, finished_monotonic_ns=2_000_000_000, windows=["main"],
        frames=[frame(1, 50, flags=1), frame(2, 8), frame(3, 30), frame(4, 9)],
        memory=[pb.MemorySample(host_monotonic_ns=1, pid=7, total_pss_kb=100), pb.MemorySample(host_monotonic_ns=2, pid=7, total_pss_kb=140),
                pb.MemorySample(host_monotonic_ns=3, pid=7, total_pss_kb=120)],
        process=[
            pb.ProcessSample(host_monotonic_ns=0, pid=7, user_ticks=0, system_ticks=0, ticks_per_second=100, threads=9, rss_kb=1),
            pb.ProcessSample(host_monotonic_ns=1_000_000_000, pid=7, user_ticks=50, system_ticks=0, ticks_per_second=100, threads=12, rss_kb=1),
            pb.ProcessSample(host_monotonic_ns=2_000_000_000, pid=7, user_ticks=60, system_ticks=0, ticks_per_second=100, threads=10, rss_kb=1),
        ],
        events=[pb.PerformanceEvent(kind=pb.PERFORMANCE_EVENT_PROCESS_STARTED, source=pb.PERFORMANCE_SOURCE_PROCESS, pid=8)],
        device_clock=pb.DeviceClockMapping(device_minus_host_ns=5, uncertainty_ns=310_000),
    )


@pytest.fixture
def sampler(client, monkeypatch):
    class Stub:
        starts = []
        stops = 0
        failure = False

        def start(self, request, timeout):
            self.starts.append(request)
            return pb.StartPerformanceCaptureResponse(clock_id="clock")

        def stop(self, request, timeout):
            self.stops += 1
            if self.failure:
                raise TapError("lost capture acknowledgement")
            return pb.StopPerformanceCaptureResponse(capture=_capture())
    stub = Stub()
    monkeypatch.setattr(client.device_stub, "StartPerformanceCapture", stub.start)
    monkeypatch.setattr(client.device_stub, "StopPerformanceCapture", stub.stop)
    return stub


def test_perf_forwards_options_and_summarises_the_saved_capture(agent, sampler, tmp_path):
    agent.attach("first")
    started = agent.perf("start", "com.shop", memory_interval=2, process_interval=.5, max_seconds=30)
    assert "memory every 2s" in started and "after 30s" in started
    request = sampler.starts[0]
    assert (request.package_name, request.frames, request.frame_interval_ms) == ("com.shop", True, 500)
    assert (request.memory_interval_ms, request.process_interval_ms, request.max_seconds) == (2000, 500, 30)
    output = tmp_path / "capture.json"
    text = agent.perf("stop", out=str(output))
    assert "frames  3 (1 flagged, left out) in 1 window  p50 9 ms  p90 30 ms" in text
    assert "first 100 KB, last 120 KB, peak 140 KB" in text
    assert "average 30%, max 50% of one core, up to 12 threads" in text
    assert "PROCESS_STARTED 1" in text and "uncertainty 0.31 ms" in text
    canonical = list(agent.out_dir.glob("perf-first-*/capture.json"))
    assert len(canonical) == 1
    for path in [output, canonical[0]]:
        assert json.loads(path.read_text())["package_name"] == "com.shop"
        assert len(json.loads(path.read_text())["frames"]) == 4
        assert stat.S_IMODE(path.stat().st_mode) == 0o600
    agent.perf("start", "com.shop")
    summary = json.loads(agent.perf("stop", as_json=True))
    assert summary["frames"]["p99_ms"] == 30 and summary["memory"]["peak_pss_kb"] == 140
    assert summary["path"] == summary["canonical_path"]


def test_perf_validates_before_sending_and_never_replays(agent, sampler, tmp_path):
    agent.attach("first")
    for kwargs, message in [
        ({"action": "start"}, "needs the package"),
        ({"action": "start", "package": "com.shop", "frames": False}, "sample frames"),
        ({"action": "start", "package": "com.shop", "memory_interval": .1}, "memory_interval"),
        ({"action": "stop", "package": "com.shop"}, "only for start"),
        ({"action": "start", "package": "com.shop", "as_json": True}, "only for stop"),
    ]:
        with pytest.raises(AgentError, match=message):
            agent.perf(**kwargs)
    assert not sampler.starts
    sampler.failure = True
    with pytest.raises(AgentError, match="do not repeat stop automatically"):
        agent.perf("stop")
    assert sampler.stops == 1
    sampler.failure = False
    invalid = tmp_path / "not-a-directory"
    invalid.write_text("preserve")
    with pytest.raises(AgentError, match="the capture is saved at"):
        agent.perf("stop", out=str(invalid / "capture.json"))
    assert sampler.stops == 2
    args = cli.parser().parse_args(["perf", "start", "com.shop", "--memory-interval", "500ms", "--for", "1m", "--no-frames"])
    assert (args.package, args.memory_interval, args.duration, args.frames) == ("com.shop", .5, 60, False)


def test_analyze_uses_the_session_or_a_short_lived_connection_and_summarises(agent, fake, tmp_path):
    trace = tmp_path / "checkout.perfetto-trace"
    trace.write_bytes(b"trace")
    fake.analysis.trace_response = pb.AnalyzeTraceResponse(
        startups=[pb.AppStartup(package_name="com.shop", startup_type="cold", duration_ns=512_300_000, time_to_initial_display_ns=498_100_000)],
        frames=[pb.PackageFrames(package_name="com.shop", frames=[
            pb.TraceFrame(duration_ns=16_000_000),
            pb.TraceFrame(duration_ns=48_200_000, jank_types=["App Deadline Missed"]),
        ])],
        sql=[pb.SqlResult(columns=["n"], rows=[pb.SqlRow(values=[pb.SqlValue(long_value=7)])])],
        trace_processor_version="Perfetto v60.0",
    )
    # No session: a connection only for the call.
    text = agent.analyze("trace", str(trace), startups=True, frames_of=["com.shop"], sql=["SELECT 7 AS n"])
    assert "startup  com.shop cold 512.3 ms (initial display 498.1 ms, full display -)" in text
    assert "frames  com.shop: 2 frames, 1 janky (App Deadline Missed 1); slowest 48.2 ms" in text
    assert "sql 1  1 rows: n" in text and "  7" in text
    assert fake.analysis.uploads == [b"trace"]
    assert fake.analysis.headers[0].client_connection_id not in fake.connections.live  # closed again
    # With a session: its held connection.
    agent.attach("first")
    agent.analyze("trace", str(trace), heap_classes=True, heap="all", heap_package="com.shop")
    query = fake.analysis.headers[1].heap_classes
    assert (query.heap, query.package_name) == (pb.JAVA_HEAP_ALL, "com.shop")
    assert fake.analysis.headers[1].client_connection_id == agent._held().id

    dump = tmp_path / "shop.hprof"
    dump.write_bytes(b"hprof")
    fake.analysis.leaks_response = pb.FindLeaksResponse(
        application_leaks=[pb.HeapLeak(signature="abc", short_description="CheckoutActivity leaked", traces=["┬───\n│ GC Root: System class\n╰→ CheckoutActivity"],
                                       retained_heap_bytes=48216, retained_object_count=812)],
        metadata={"Build.VERSION.SDK_INT": "34"},
    )
    text = agent.analyze("leaks", str(dump), retained_size=False)
    assert text.splitlines()[0].startswith("1 application leaks, 0 library leaks") and "(API 34)" in text
    assert "application leak  CheckoutActivity leaked (1 traces, retains 48216 bytes in 812 objects; signature abc)" in text
    assert "  │ GC Root: System class" in text
    assert fake.analysis.headers[2].skip_retained_size
    mapping = tmp_path / "mapping.txt"
    mapping.write_bytes(b"com.shop.Cart -> a.b:\n")
    assert '"application_leaks"' in agent.analyze("leaks", str(dump), mapping=str(mapping), as_json=True)
    assert fake.analysis.mappings[-1] == mapping.read_bytes()

    profile = tmp_path / "feed.perf.data"
    profile.write_bytes(b"PERFILE2")
    fake.analysis.profile_response = pb.AnalyzeCpuProfileResponse(
        functions=[pb.CpuProfileFunction(name="com.shop.Cart.total", file="base.apk", self_event_count=30, total_event_count=60),
                   pb.CpuProfileFunction(file="libart.so", self_event_count=10, total_event_count=10)],
        threads=[pb.CpuProfileThread(thread_id=7, process_id=7, name="com.shop", event_count=100)],
        event="cpu-clock", samples=9, event_count=100, package_name="com.shop", android_api=34, simpleperf_version="1.build.1",
    )
    text = agent.analyze("profile", str(profile), main_thread=True, event="cpu-clock")
    assert "9 samples of cpu-clock in com.shop, 0 lost (API 34, simpleperf 1.build.1)" in text
    assert "thread  100.0%  com.shop (7, main)" in text
    assert "  30.0%  60.0%  com.shop.Cart.total (base.apk)\n  10.0%  10.0%  [no symbol] (libart.so)" in text
    header = fake.analysis.headers[-1]
    assert (header.main_thread_only, header.event, header.stacks) == (True, "cpu-clock", False)
    agent.analyze("profile", str(profile), as_json=True)
    assert fake.analysis.headers[-1].stacks

    with pytest.raises(AgentError, match="analyze profile takes no trace queries"):
        agent.analyze("profile", str(profile), startups=True)
    with pytest.raises(AgentError, match="are for analyze profile"):
        agent.analyze("leaks", str(dump), main_thread=True)
    with pytest.raises(AgentError, match="needs --startups"):
        agent.analyze("trace", str(trace))
    with pytest.raises(AgentError, match="--heap-classes names only"):
        agent.analyze("trace", str(trace), startups=True, mapping=str(mapping))
    with pytest.raises(AgentError, match="mapping .* is not a readable file"):
        agent.analyze("leaks", str(dump), mapping=str(tmp_path / "missing.txt"))
    with pytest.raises(AgentError, match="not a readable file"):
        agent.analyze("leaks", str(tmp_path / "missing.hprof"))
    fake.analysis.error = (grpc.StatusCode.FAILED_PRECONDITION, "Cannot run Trace Processor: start the server with --trace-processor PATH")
    with pytest.raises(AgentError, match="--trace-processor"):
        agent.analyze("trace", str(trace), startups=True)
