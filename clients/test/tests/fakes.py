"""A Tap daemon without a device: one phone (``phone-1``) with a small shop app on it. The SDK's
pytest plugin really runs against it, so what the page is given is what a real run gives it."""

from __future__ import annotations

import itertools
import threading
import time
from collections.abc import Callable, Iterator
from concurrent import futures

import grpc
from tap_e2e import proto as pb
from tap_e2e.proto import event_log_pb2 as event_log
from tap_e2e.proto import (
    app_pb2_grpc,
    client_connection_pb2_grpc,
    device_log_pb2,
    device_log_pb2_grpc,
    device_pb2_grpc,
    evidence_pb2_grpc,
    history_pb2_grpc,
    test_pb2_grpc,
    watch_pb2_grpc,
)

TOKEN = "cd" * 32
APP = "com.example.shop"
WIDTH, HEIGHT = 1080, 2160
Box = tuple[int, int, int, int]


def resources(node: pb.Node) -> tuple[str, str]:
    """The resource name and the text a selector asks for."""
    kind = node.WhichOneof("kind")
    if kind == "resource":
        return node.resource.name.split("/")[-1], ""
    if kind == "match" and node.match.property == pb.PROPERTY_TEXT:
        return "", node.match.value
    if kind == "all_of":
        found = [resources(part) for part in node.all_of.nodes]
        return next((r for r, _ in found if r), ""), next((t for _, t in found if t), "")
    return "", ""


class Shop:
    """The app's screen: a voucher field, Apply, a message, Pay, then Paid."""

    def __init__(self) -> None:
        self.voucher = self.message = ""
        self.paid = False

    def elements(self) -> list[tuple[str, str, Box, bool]]:
        """Resource name, text, bounds and whether it is enabled."""
        found = [
            ("title", "Checkout", (60, 160, 700, 280), True),
            ("voucher", self.voucher or "Voucher", (60, 420, 760, 560), True),
            ("apply", "Apply", (800, 420, 1020, 560), True),
            ("total", "Total 27.00" if self.message.startswith("10") else "Total 30.00", (60, 760, 700, 860), True),
            ("pay", "Pay", (60, 1800, 1020, 1960), self.message != "Voucher expired"),
        ]
        if self.message:
            found.insert(3, ("message", self.message, (60, 590, 1020, 680), True))
        return [("receipt", "Paid", (360, 960, 720, 1080), True)] if self.paid else found

    def find(self, selector: pb.Selector) -> tuple[str, str, Box, bool] | None:
        resource, text = resources(selector.node)
        return next((e for e in self.elements() if (resource and e[0] == resource) or (text and e[1] == text)), None)

    def tap(self, name: str) -> None:
        if name == "apply":
            self.message = "Voucher expired" if self.voucher == "SUMMER" else "10 % off"
        elif name == "pay" and self.message != "Voucher expired":
            self.paid = True


class FakeDaemon(
    client_connection_pb2_grpc.ClientConnectionServiceServicer,
    device_pb2_grpc.DeviceServiceServicer,
    app_pb2_grpc.AppServiceServicer,
    device_log_pb2_grpc.DeviceLogServiceServicer,
    evidence_pb2_grpc.EvidenceServiceServicer,
    history_pb2_grpc.HistoryServiceServicer,
    test_pb2_grpc.TestServiceServicer,
    watch_pb2_grpc.WatchServiceServicer,
):
    def __init__(self, paint: Callable[[Shop], bytes] = lambda shop: b"\xff\xd8 picture", pace_s: float = 0.0) -> None:
        self.paint = paint
        self.pace_s = pace_s
        """How long each call takes."""
        self.shop = Shop()
        self.activities: list[pb.Activity] = []
        self.evidence: dict[str, pb.GetEvidenceResponse] = {}
        self.entries: list[tuple[str, pb.HistoryEntry]] = []
        self.policy: pb.EvidencePolicy = pb.EvidencePolicy()
        self.attempt = ""
        self.closed: list[str] = []
        self.tests: dict[str, pb.TestIdentity] = {}
        self.saved: list[pb.SaveTestRequest] = []
        self._changed = threading.Condition()
        self._numbers = itertools.count(1)
        self._calls = itertools.count(1)
        self.stop = threading.Event()
        self.server = grpc.server(futures.ThreadPoolExecutor(max_workers=24))
        for add in (
            client_connection_pb2_grpc.add_ClientConnectionServiceServicer_to_server,
            device_pb2_grpc.add_DeviceServiceServicer_to_server, app_pb2_grpc.add_AppServiceServicer_to_server,
            device_log_pb2_grpc.add_DeviceLogServiceServicer_to_server,
            evidence_pb2_grpc.add_EvidenceServiceServicer_to_server,
            history_pb2_grpc.add_HistoryServiceServicer_to_server, test_pb2_grpc.add_TestServiceServicer_to_server,
            watch_pb2_grpc.add_WatchServiceServicer_to_server,
        ):
            add(self, self.server)
        self.address = f"127.0.0.1:{self.server.add_insecure_port('127.0.0.1:0')}"
        self.server.start()

    def close(self) -> None:
        self.stop.set()
        self.server.stop(0).wait()

    # -- the activity log

    def publish(self, connection_id: str, **kind) -> None:
        with self._changed:
            self.activities.append(
                pb.Activity(
                    seq=len(self.activities) + 1, at_epoch_ms=now(), client_connection_id=connection_id, **kind
                )
            )
            self._changed.notify_all()

    def Watch(self, request, context) -> Iterator[pb.WatchResponse]:
        after = request.after_seq
        first = True
        while context.is_active() and not self.stop.is_set():
            with self._changed:
                if len(self.activities) <= after and not first:
                    self._changed.wait(0.05)
                batch = self.activities[after:]
            if batch or first:
                yield pb.WatchResponse(activities=batch)
            after, first = after + len(batch), False

    # -- connections, attachments and tests

    def Info(self, request, context):
        return pb.InfoResponse(pid=1, host_build_id="fake", api_compatibility=_epoch(), attach_cancellation_safe=True)

    def Connect(self, request, context):
        connection_id = f"connection-{next(self._numbers)}"
        self.publish(connection_id, connection_opened=pb.ConnectionOpened(name=request.name))
        return pb.ConnectResponse(client_connection_id=connection_id)

    def Observe(self, request, context):
        yield pb.ObserveResponse(observing=pb.Observing(client_connection_id=request.client_connection_id))
        while context.is_active() and request.client_connection_id not in self.closed and not self.stop.is_set():
            time.sleep(0.02)

    def Disconnect(self, request, context):
        self.closed.append(request.client_connection_id)
        self.publish(request.client_connection_id, connection_closed=pb.ConnectionClosed(reason="disconnect"))
        return pb.DisconnectResponse()

    def ListDevices(self, request, context):
        return pb.ListDevicesResponse(devices=[pb.DeviceEntry(serial="phone-1", state="device")])

    def Attach(self, request, context):
        self.policy = request.evidence
        self.shop = Shop()
        attached = f"attached-{next(self._numbers)}"
        self.publish(request.client_connection_id, device_attached=pb.DeviceAttached(
            attached_device_id=attached, serial=request.serial, generation=1))
        return pb.AttachResponse(attached_device_id=attached, serial=request.serial, generation=1)

    def Detach(self, request, context):
        if self.policy.before_input:
            self.capture(request, pb.EVIDENCE_MOMENT_CLOSING)
        self.publish(request.client_connection_id, device_detached=pb.DeviceDetached(
            attached_device_id=request.attached_device_id, serial="phone-1", reason="detached"))
        return pb.DetachResponse(clean=True)

    def MarkLog(self, request, context):
        self.keep(request.client_connection_id, marker=request.name)
        return device_log_pb2.MarkLogResponse(cursor=1, name=request.name, received_at_ms=1)

    def BeginTest(self, request, context):
        self.attempt = f"attempt-{next(self._numbers)}"
        self.tests[self.attempt] = request.test
        self.publish(request.client_connection_id, test_started=pb.TestStarted(
            test_attempt_id=self.attempt, test=request.test,
            attached_device_ids=request.attached_device_ids, serials=["phone-1"]))
        return pb.BeginTestResponse(test_attempt_id=self.attempt)

    def EndTest(self, request, context):
        self.attempt = ""
        self.publish(request.client_connection_id, test_finished=pb.TestFinished(
            test_attempt_id=request.test_attempt_id, test=self.tests[request.test_attempt_id],
            outcome=request.outcome, failure=request.failure if request.HasField("failure") else None))
        return pb.EndTestResponse(ended=True)

    def SaveTest(self, request, context):
        self.saved.append(request)
        if request.test_attempt_id not in self.tests:
            context.abort(grpc.StatusCode.NOT_FOUND, "No such test")
        yield pb.SaveTestResponse(html=b"<!doctype html>")
        yield pb.SaveTestResponse(html=self.tests[request.test_attempt_id].id.encode())

    # -- calls

    def Execute(self, request, context):
        command = request.command
        operation = command.WhichOneof("op")
        body = getattr(command, operation)
        element = self.shop.find(body.selector) if hasattr(body, "selector") else None
        call = self.begin(request, context, command=command)
        result, before = pb.CommandResult(done=pb.Done()), ""
        if operation in ("exists", "count"):
            call.result = str(element is not None).lower() if operation == "exists" else str(int(element is not None))
            result = pb.CommandResult(bool=element is not None) if operation == "exists" else pb.CommandResult(count=int(element is not None))
        elif element is None and operation != "press_key":
            time.sleep(self.pace_s)
            code = pb.ERR_WAIT_TIMEOUT if operation.startswith("wait") else pb.ERR_NOT_FOUND
            result = pb.CommandResult(error=pb.Error(code=code, message="nothing on the screen matched"))
        elif operation in ("tap", "set_text"):
            assert element is not None
            call.target.CopyFrom(_target(element[2]))
            if self.policy.before_input:
                before = self.capture(request, pb.EVIDENCE_MOMENT_BEFORE_INPUT, call.seq, element[2])
            if operation == "set_text":
                self.shop.voucher = body.text
            else:
                self.shop.tap(element[0])
            self.log(request, "I", "Shop", f"{operation} {element[0]}")
        evidence = pb.CommandEvidence(attached_device_id=request.attached_device_id)
        if before:
            evidence.before_evidence_id = before
        if result.HasField("error"):
            call.error.CopyFrom(result.error)
            evidence.after_evidence_id = self.capture(request, pb.EVIDENCE_MOMENT_AFTER_FAILURE, call.seq)
        result.evidence.CopyFrom(evidence)
        call.evidence.CopyFrom(evidence)
        self.end(request, call)
        return pb.ExecuteResponse(result=result)

    def ColdLaunch(self, request, context):
        target = request.app
        call = self.begin(target, context, app=pb.AppCall(operation="cold_launch", package_name=target.package_name))
        self.shop = Shop()
        self.log(target, "I", "ActivityManager", f"Start proc {target.package_name}", app="system")
        self.end(target, call)
        if self.policy.before_input:
            self.capture(target, pb.EVIDENCE_MOMENT_BEFORE_INPUT, call.seq, None, call.started_monotonic_ns)
        return pb.ColdLaunchResponse(process=pb.ProcessIdentity(pid=4242, start_token="t"))

    def begin(self, target, context, **what) -> event_log.LoggedEvent:
        source = dict(context.invocation_metadata()).get("tap-source-bin")
        call = event_log.LoggedEvent(
            at_epoch_ms=now(), started_monotonic_ns=time.monotonic_ns(), clock_id="fake", serial="phone-1",
            attached_device_id=target.attached_device_id, test_attempt_id=self.attempt,
            source=event_log.SourceStack.FromString(source).frames if source else [], **what,
        )
        self.publish(target.client_connection_id, call_started=pb.CallStarted(call=call))
        call.seq = next(self._calls)
        time.sleep(self.pace_s)
        return call

    def end(self, target, call: event_log.LoggedEvent) -> None:
        call.finished_monotonic_ns = time.monotonic_ns()
        call.duration_ms = (call.finished_monotonic_ns - call.started_monotonic_ns) // 1_000_000
        self.publish(target.client_connection_id, event=call)

    # -- screens and logs

    def capture(self, target, moment, seq: int | None = None, aimed: Box | None = None, at_ns: int = 0) -> str:
        identifier = f"evidence-{next(self._numbers)}"
        part = pb.EvidencePart(
            status=pb.EVIDENCE_STATUS_CAPTURED, captured_monotonic_ns=at_ns or time.monotonic_ns(), captured_at_epoch_ms=now(),
        )
        info = pb.ScreenEvidence(
            evidence_id=identifier, client_connection_id=target.client_connection_id,
            attached_device_id=target.attached_device_id, serial="phone-1", moment=moment, clock_id="fake",
            screen=part, image=part, image_width=320, image_height=640, call_seq=seq, package_name=APP,
        )
        if aimed is not None:
            info.target.CopyFrom(_target(aimed))
        nodes = [
            pb.ScreenNode(
                ref=f"e{index}", depth=1, window_package=APP, class_name="android.widget.TextView", text=text,
                resource_name=f"{APP}:id/{name}", bounds=_bounds(box), interactive=name in ("voucher", "apply", "pay"),
                flags=[pb.FLAG_ENABLED] if enabled else [],
                selector=pb.Selector(node=pb.Node(resource=pb.ResourceId(name=name))),
            )
            for index, (name, text, box, enabled) in enumerate(self.shop.elements(), 1)
        ]
        # As the daemon does: only history knows the call and its target.
        asked = pb.ScreenEvidence.FromString(info.SerializeToString())
        asked.ClearField("call_seq")
        asked.ClearField("target")
        self.evidence[identifier] = pb.GetEvidenceResponse(
            evidence=asked, jpeg=self.paint(self.shop),
            screen=pb.EvidenceScreen(nodes=nodes, display_width=WIDTH, display_height=HEIGHT, density_dpi=420),
        )
        self.keep(target.client_connection_id, evidence=info)
        return identifier

    def CaptureEvidence(self, request, context):
        return pb.CaptureEvidenceResponse(evidence_id=self.capture(request, pb.EVIDENCE_MOMENT_ON_REQUEST))

    def GetEvidence(self, request, context):
        if request.evidence_id not in self.evidence:
            context.abort(grpc.StatusCode.NOT_FOUND, "not kept")
        return self.evidence[request.evidence_id]

    def log(self, target, priority: str, tag: str, message: str, app: str = APP) -> None:
        self.keep(target.client_connection_id, line=pb.LogLine(
            priority=getattr(pb, {"I": "LOG_PRIORITY_INFO", "E": "LOG_PRIORITY_ERROR"}[priority]), tag=tag, message=message,
            packages=[app]))

    def keep(self, connection_id: str, **kind) -> None:
        self.entries.append((connection_id, pb.HistoryEntry(source_id=connection_id, received_at_ms=now(), **kind)))

    def ReadHistory(self, request, context):
        packages = set(request.log_filter.packages)
        found = [
            entry for connection_id, entry in self.entries
            if connection_id in request.selection.connection_ids and entry.received_at_ms >= request.from_time_ms
            and (not request.until_time_ms or entry.received_at_ms < request.until_time_ms)
            and (request.include_logs or not entry.HasField("line") and not entry.HasField("marker"))
            and (not entry.HasField("line") or not packages or packages & set(entry.line.packages))
        ]
        return pb.ReadHistoryResponse(entries=found)


def _target(box: Box) -> pb.InputTarget:
    return pb.InputTarget(bounds=[_bounds(box)], touch_x=(box[0] + box[2]) // 2, touch_y=(box[1] + box[3]) // 2)


def _bounds(box: Box) -> pb.Bounds:
    return pb.Bounds(left=box[0], top=box[1], right=box[2], bottom=box[3])


def _epoch() -> int:
    from tap_e2e._gen.engine_version import API_COMPATIBILITY

    return API_COMPATIBILITY


def now() -> int:
    return int(time.time() * 1000)
