"""Proto <-> model mapping. Enums map by name after the proto prefix, so a value added to the
schema needs a matching model constant; until then it maps to the model's "unknown" constant."""
# pyright: reportAttributeAccessIssue=false

from __future__ import annotations

import dataclasses
import datetime
import hashlib
from collections.abc import Mapping
from typing import cast

from google.protobuf import json_format

from . import _gen as pb
from .models import (
    AppDeath,
    AppDeathKind,
    AppProcess,
    AttachedDeviceEntry,
    AudioLevel,
    EvidencePolicy,
    Bounds,
    CommandEvidence,
    ConnectionEntry,
    DeviceEntry,
    DeviceProperties,
    DeviceInfo,
    ForegroundActivity,
    Notification,
    DeviceState,
    Direction,
    DisplayRotation,
    ElementSnapshot,
    ErrorCode,
    EventLog,
    FailureReason,
    FrontWindow,
    ImageFormat,
    CallOutcome,
    InputOutcome,
    LoggedEvent,
    Long,
    MatchMode,
    NodeChange,
    NodeFlag,
    Orientation,
    LocationAccuracy,
    PermissionChoice,
    PermissionPrompt,
    Range,
    RangeType,
    RecordingAnchor,
    RecordingInfo,
    RecordingTimeline,
    StandardAction,
    ScreenNode,
    ScreenSnapshot,
    Screenshot,
    ScreenshotGeometry,
    SelectorCandidate,
    SelectorKind,
    WindowKind,
    ConditionPart,
    SelectorNarrowing,
    NarrowingPart,
    ServerDefaults,
    ServerInfo,
    StabilitySignal,
    Toast,
    WaitReason,
)


def image_format(value: ImageFormat) -> int:
    return pb.ImageFormat.Value(f"IMAGE_FORMAT_{value.name}")


def screenshot(response: pb.ScreenshotResponse, serial: str, request: pb.ScreenshotRequest) -> Screenshot:
    from .errors import TapError

    if response.sha256:
        actual = hashlib.sha256(response.image).hexdigest()
        if actual != response.sha256.lower():
            raise TapError(f"screenshot of {serial} failed its checksum: sha256 {actual}, server said {response.sha256}")
    if not request.HasField("element") and not request.include_snapshot:
        return _image(response)
    if not response.HasField("geometry"):
        raise TapError("screenshot geometry is missing; use a daemon that supports cropped and paired screenshots")

    def bounds(rect: pb.Bounds) -> Bounds:
        return Bounds(rect.left, rect.top, rect.right, rect.bottom)

    frame = response.geometry
    region = bounds(frame.region)
    full = Bounds(0, 0, frame.display_width, frame.display_height)
    target = bounds(frame.target_bounds) if frame.HasField("target_bounds") else None
    snapshot = screen_snapshot(response.snapshot) if response.HasField("snapshot") else None
    shot = _image(
        response,
        geometry=ScreenshotGeometry(full.width, full.height, frame.rotation, region, target),
        snapshot=snapshot,
    )
    if (
        frame.rotation not in range(4)
        or not (0 <= region.left < region.right <= full.width and 0 <= region.top < region.bottom <= full.height)
        or (shot.width, shot.height) != (region.width, region.height)
        or (request.HasField("element") and (
            target is None or not (
                target.left <= region.left < region.right <= target.right
                and target.top <= region.top < region.bottom <= target.bottom
            )
        ))
        or (request.include_snapshot and (
            region != full or snapshot is None
            or (snapshot.display_width, snapshot.display_height, snapshot.rotation) != (full.width, full.height, frame.rotation)
        ))
    ):
        raise TapError("invalid screenshot frame: image, region and display geometry disagree")
    return shot


def _image(response: pb.ScreenshotResponse, **frame) -> Screenshot:
    # The daemon says what the driver encoded: an older driver answers any request with a PNG.
    if response.format == pb.IMAGE_FORMAT_JPEG:
        return Screenshot(response.image, ImageFormat.JPEG, response.width, response.height, **frame)
    return Screenshot._png(response.image, **frame)


def _named(enum_type, proto_enum, number: int, prefix: str, fallback):
    try:
        return enum_type[proto_enum.Name(number).removeprefix(prefix)]
    except (KeyError, ValueError):
        return fallback


def match_mode(mode: MatchMode) -> int:
    return pb.MatchMode.Value(f"MATCH_{mode.name}")


def direction(value: Direction) -> pb.Direction:
    return cast(pb.Direction, pb.Direction.Value(f"DIR_{value.name}"))


def orientation(value: Orientation) -> int:
    return pb.Orientation.Value(f"ORIENTATION_{value.name}")


def display_rotation(value: DisplayRotation) -> int:
    return pb.DisplayRotation.Value(f"DISPLAY_ROTATION_{value.name}")


def permission_choice(value: PermissionChoice) -> int:
    return pb.PermissionChoice.Value(f"PERMISSION_{value.name}")


def permission_prompt(prompt: pb.PermissionPrompt) -> PermissionPrompt:
    """Choices this client version does not know are left out."""
    known = (_named(PermissionChoice, pb.PermissionChoice, c, "PERMISSION_", None) for c in prompt.choices)
    accuracies = (_named(LocationAccuracy, pb.LocationAccuracy, a, "LOCATION_", None) for a in prompt.accuracies)
    return PermissionPrompt(
        package_name=prompt.package_name,
        choices=tuple(c for c in known if c is not None),
        accuracies=tuple(a for a in accuracies if a is not None),
    )


def location_accuracy(value: LocationAccuracy) -> int:
    return pb.LocationAccuracy.Value(f"LOCATION_{value.name}")


def standard_action(value: StandardAction) -> pb.StandardAction:
    return cast(pb.StandardAction, pb.StandardAction.Value(f"A11Y_{value.name}"))


def stability_signal(signal: StabilitySignal) -> int:
    return pb.StabilitySignal.Value(f"STABILITY_{signal.name}")


def error_code(number: int) -> ErrorCode:
    return _named(ErrorCode, pb.ErrorCode, number, "ERR_", ErrorCode.UNKNOWN)


def failure_reason(number: int) -> FailureReason:
    return _named(FailureReason, pb.FailureReason, number, "FAILURE_REASON_", FailureReason.UNSPECIFIED)


def call_outcome(number: int) -> CallOutcome:
    return _named(CallOutcome, pb.CallOutcome, number, "CALL_OUTCOME_", CallOutcome.UNKNOWN)


def device_state(number: int) -> DeviceState:
    return _named(DeviceState, pb.DeviceState, number, "DEVICE_", DeviceState.UNKNOWN)


def node_flag(number: int) -> NodeFlag | None:
    return _named(NodeFlag, pb.NodeFlag, number, "FLAG_", None)


def node_change(number: int) -> NodeChange:
    return _named(NodeChange, pb.NodeChange, number, "NODE_", NodeChange.NONE)


def window_kind(number: int) -> WindowKind:
    return _named(WindowKind, pb.WindowKind, number, "WINDOW_KIND_", WindowKind.UNKNOWN)


def selector_kind(number: int) -> SelectorKind:
    return _named(SelectorKind, pb.SelectorKind, number, "SELECTOR_KIND_", SelectorKind.UNKNOWN)


def wait_reason(detail: str) -> WaitReason | None:
    try:
        return WaitReason[detail]
    except KeyError:
        return None


_PROPERTY_BUILDERS = {
    pb.PROPERTY_TEXT: "text",
    pb.PROPERTY_CONTENT_DESCRIPTION: "desc",
    pb.PROPERTY_HINT: "hint",
    pb.PROPERTY_CLASS_NAME: "class_name",
    pb.PROPERTY_PACKAGE_NAME: "package",
}
_RELATION_BUILDERS = {
    pb.RELATION_PARENT: "has_parent",
    pb.RELATION_ANCESTOR: "has_ancestor",
    pb.RELATION_CHILD: "has_child",
    pb.RELATION_DESCENDANT: "has_descendant",
}


def describe_node(node: pb.Node) -> str:
    """``node`` in the builder syntax a test writes (``text("Pay")``, ``clickable()``,
    ``has_ancestor(res("list"))``). An exact package predicate reads as the ``app(...)`` it came
    from."""
    kind = node.WhichOneof("kind")
    if kind == "match":
        match = node.match
        if match.property == pb.PROPERTY_PACKAGE_NAME and match.mode in (pb.MATCH_EXACT, pb.MATCH_UNSPECIFIED):
            return f"app({_quoted(match.value)})"
        name = _PROPERTY_BUILDERS.get(match.property, "match")
        mode = "" if match.mode in (pb.MATCH_EXACT, pb.MATCH_UNSPECIFIED) else ", " + pb.MatchMode.Name(match.mode).removeprefix("MATCH_")
        ignore_case = ", ignore_case=True" if match.ignore_case else ""
        return f"{name}({_quoted(match.value)}{mode}{ignore_case})"
    if kind == "flag":
        name = pb.NodeFlag.Name(node.flag.property).removeprefix("FLAG_").lower()
        return f"{name}()" if node.flag.value else f"{name}(False)"
    if kind == "resource":
        resource = node.resource
        if resource.HasField("package_name"):
            return f"res_id({_quoted(resource.package_name)}, {_quoted(resource.name)})"
        return f"res({_quoted(resource.name)})"
    if kind == "related":
        return f"{_RELATION_BUILDERS.get(node.related.relation, 'related')}({describe_node(node.related.node)})"
    if kind in ("all_of", "any_of"):
        joiner = " & " if kind == "all_of" else " | "
        operands = getattr(node, kind).nodes
        return joiner.join(
            f"({describe_node(n)})" if n.WhichOneof("kind") in ("all_of", "any_of") else describe_node(n) for n in operands
        )
    return "?"


def describe_selector(selector: pb.Selector) -> str:
    """``selector`` in builder syntax, with its pick."""
    pick = selector.WhichOneof("pick")
    suffix = ".first()" if pick == "first" else f".at({selector.at.index})" if pick == "at" else ""
    base = describe_node(selector.node)
    return f"({base}){suffix}" if suffix and selector.node.WhichOneof("kind") in ("all_of", "any_of") else base + suffix


def _quoted(value: str) -> str:
    return '"' + value.replace("\\", "\\\\").replace('"', '\\"') + '"'


_SNAPSHOT_PROPERTIES = {
    pb.PROPERTY_TEXT: "text",
    pb.PROPERTY_CONTENT_DESCRIPTION: "content_description",
    pb.PROPERTY_HINT: "hint",
    pb.PROPERTY_CLASS_NAME: "class_name",
    pb.PROPERTY_PACKAGE_NAME: "package_name",
}


def condition_parts(condition: pb.Node, holds, state: pb.ElementSnapshot | None) -> tuple[ConditionPart, ...]:
    """``Error.condition_holds`` against the condition the wait sent, with what ``state`` (the
    same node) had for each property or flag part; empty when they do not fit."""
    kind = condition.WhichOneof("kind")
    operands = list(getattr(condition, kind).nodes) if kind in ("all_of", "any_of") else [condition]
    if len(holds) != len(operands):
        return ()
    return tuple(ConditionPart(describe_node(node), bool(held), _observed(node, state)) for node, held in zip(operands, holds))


def _observed(node: pb.Node, state: pb.ElementSnapshot | None) -> str | None:
    if state is None:
        return None
    kind = node.WhichOneof("kind")
    if kind == "match" and node.match.property in _SNAPSHOT_PROPERTIES:
        field = _SNAPSHOT_PROPERTIES[node.match.property]
        return _quoted(getattr(state, field)) if state.HasField(field) else "None"
    if kind == "flag":
        name = pb.NodeFlag.Name(node.flag.property).removeprefix("FLAG_").lower()
        return repr(getattr(state, name)) if hasattr(state, name) else None
    if kind == "resource":
        return _quoted(state.resource_name) if state.HasField("resource_name") else "None"
    return None


def selector_narrowing(error: pb.Error, selectors) -> SelectorNarrowing | None:
    """``error.narrowing`` described against the command's selectors (``selector``, then drag's
    ``target``); None when absent or when it names a selector the command did not send."""
    if not error.HasField("narrowing"):
        return None
    narrowing = error.narrowing
    if not 0 <= narrowing.selector_index < len(selectors):
        return None
    selector = selectors[narrowing.selector_index]
    operands = selector.node.all_of.nodes if selector.node.HasField("all_of") else []
    if narrowing.parts and len(narrowing.parts) != len(operands):
        return None
    return SelectorNarrowing(
        selector=describe_selector(selector),
        matches=narrowing.matches,
        needed=selector.at.index + 1 if selector.WhichOneof("pick") == "at" else 1,
        parts=tuple(
            NarrowingPart(describe_node(operand), part.alone, part.without, tuple(part.near_misses))
            for operand, part in zip(operands, narrowing.parts)
        ),
    )


def command_selectors(op: Mapping[str, object]) -> list[pb.Selector]:
    """The selectors of a one-entry ``{name: message}`` command: ``selector``, then ``target``."""
    (message,) = op.values()
    return [getattr(message, f) for f in ("selector", "target") if _has(message, f)]


def _has(message, field: str) -> bool:
    try:
        return message.HasField(field)
    except ValueError:
        return False


def _optional(message, field: str):
    return getattr(message, field) if message.HasField(field) else None


def element_snapshot(snapshot: pb.ElementSnapshot) -> ElementSnapshot:
    b = snapshot.bounds
    return ElementSnapshot(
        class_name=_optional(snapshot, "class_name"),
        package_name=_optional(snapshot, "package_name"),
        resource_name=_optional(snapshot, "resource_name"),
        text=_optional(snapshot, "text"),
        content_description=_optional(snapshot, "content_description"),
        hint=_optional(snapshot, "hint"),
        bounds=Bounds(b.left, b.top, b.right, b.bottom),
        checkable=snapshot.checkable,
        checked=snapshot.checked,
        clickable=snapshot.clickable,
        enabled=snapshot.enabled,
        focusable=snapshot.focusable,
        focused=snapshot.focused,
        long_clickable=snapshot.long_clickable,
        scrollable=snapshot.scrollable,
        selected=snapshot.selected,
        child_count=snapshot.child_count,
        showing_hint=snapshot.showing_hint,
        editable=snapshot.editable,
        web=snapshot.web,
        # Actions this client version does not know are left out.
        actions=tuple(
            a for a in (_named(StandardAction, pb.StandardAction, n, "A11Y_", None) for n in snapshot.actions) if a is not None
        ),
        custom_actions=tuple(snapshot.custom_actions),
        range=(
            Range(
                type=_named(RangeType, pb.RangeType, snapshot.range.type, "RANGE_", RangeType.UNKNOWN),
                min=round(snapshot.range.min, 6),
                max=round(snapshot.range.max, 6),
                current=round(snapshot.range.current, 6),
            )
            if snapshot.HasField("range")
            else None
        ),
    )


def device_info(info: pb.DeviceInfo) -> DeviceInfo:
    return DeviceInfo(
        api_level=info.api_level,
        manufacturer=info.manufacturer,
        model=info.model,
        product=info.product,
        display_width=info.display_width,
        display_height=info.display_height,
        display_rotation=list(DisplayRotation)[info.display_rotation & 3],
        current_package=_optional(info, "current_package"),
        screen_on=info.screen_on,
        keyguard_locked=info.keyguard_locked,
        keyguard_secure=info.keyguard_secure,
        keyboard_shown=info.keyboard_shown,
        auto_rotate=info.auto_rotate,
        animations_enabled=info.animations_enabled,
        dark_mode=info.dark_mode,
        font_scale=round(info.font_scale, 6),
        density_dpi=info.density_dpi,
        airplane_mode=info.airplane_mode,
        wifi_enabled=info.wifi_enabled,
        mobile_data_enabled=info.mobile_data_enabled,
        system_locales=tuple(info.system_locales),
        stay_awake=info.stay_awake,
        high_contrast_text=_optional(info, "high_contrast_text"),
        color_inversion=_optional(info, "color_inversion"),
        bold_text=info.bold_text,
        show_ime_with_hard_keyboard=_optional(info, "show_ime_with_hard_keyboard"),
    )


def notification(value: pb.DeviceNotification) -> Notification:
    return Notification(
        package_name=value.package_name,
        title=_optional(value, "title"),
        text=_optional(value, "text"),
        actions=tuple(value.actions),
        clearable=value.clearable,
        posted_at=datetime.datetime.fromtimestamp(value.posted_at_ms / 1000, tz=datetime.timezone.utc),
    )


def foreground_activity(response: pb.GetForegroundActivityResponse) -> ForegroundActivity | None:
    if not response.HasField("package_name") or not response.HasField("activity"):
        return None
    return ForegroundActivity(package_name=response.package_name, class_name=response.activity)


def toast(value: pb.Toast) -> Toast:
    return Toast(text=value.text, package_name=value.package_name)


def intent_extras(extras: Mapping[str, object]) -> list[pb.IntentExtra]:
    """``am start`` extras: ``str``, ``bool``, ``int`` (32-bit), ``float`` (32-bit) or ``Long``;
    anything else, or an ``int`` outside 32 bits, fails before the call."""
    out = []
    for key, value in extras.items():
        extra = pb.IntentExtra(key=key)
        if isinstance(value, str):
            extra.string_value = value
        elif isinstance(value, bool):
            extra.bool_value = value
        elif isinstance(value, Long):
            extra.long_value = value.value
        elif isinstance(value, int):
            if not -(2**31) <= value < 2**31:
                raise ValueError(f"intent extra {key!r} = {value} does not fit in 32 bits; use tap_e2e.Long({value})")
            extra.int_value = value
        elif isinstance(value, float):
            extra.float_value = value
        else:
            raise TypeError(
                f"intent extra {key!r} is a {type(value).__name__}; use str, bool, int, float or tap_e2e.Long"
            )
        out.append(extra)
    return out


def device_entry(entry: pb.DeviceEntry) -> DeviceEntry:
    return DeviceEntry(
        serial=entry.serial,
        state=device_state(entry.state),
        client_connection_id=_optional(entry, "client_connection_id"),
        quarantine_reason=_optional(entry, "quarantine_reason"),
        properties=(
            DeviceProperties(
                api_level=entry.properties.api_level,
                manufacturer=entry.properties.manufacturer,
                model=entry.properties.model,
                emulator=entry.properties.emulator,
            )
            if entry.HasField("properties")
            else None
        ),
        retry_on_attach=entry.retry_on_attach,
        under_inspection=entry.under_inspection,
    )


def app_process(identity: pb.ProcessIdentity) -> AppProcess:
    return AppProcess(identity.pid, identity.start_token)


def server_info(info: pb.InfoResponse) -> ServerInfo:
    d = info.defaults
    return ServerInfo(
        daemon_version=info.daemon_version,
        host_build_id=info.host_build_id,
        protocol_version=info.protocol_version,
        adb_executable=info.adb_executable,
        state_dir=info.state_dir,
        driver_available=info.driver_available,
        pid=info.pid,
        api_compatibility=info.api_compatibility,
        defaults=ServerDefaults(
            action=d.action_timeout_ms / 1000,
            wait=d.wait_timeout_ms / 1000,
            lifecycle=d.lifecycle_timeout_ms / 1000,
            idle_stable=d.idle_stable_ms / 1000,
            acquire=d.acquire_timeout_ms / 1000,
        ),
    )


def evidence_policy_message(policy: EvidencePolicy) -> pb.EvidencePolicy:
    values = {f.name: v for f in dataclasses.fields(policy) if (v := getattr(policy, f.name)) is not None}
    if (settle := values.pop("settle", None)) is not None:
        values["settle_ms"] = round(settle * 1000)
    return pb.EvidencePolicy(**values)


def evidence_policy(message: pb.EvidencePolicy) -> EvidencePolicy:
    values = {field.name: value for field, value in message.ListFields()}
    if (settle_ms := values.pop("settle_ms", None)) is not None:
        values["settle"] = settle_ms / 1000
    return EvidencePolicy(**values)


def connection_entry(entry: pb.ConnectionEntry) -> ConnectionEntry:
    return ConnectionEntry(
        id=entry.client_connection_id,
        name=entry.name,
        hold=entry.hold.idle_timeout_ms / 1000 if entry.HasField("hold") else None,
        idle=entry.idle_ms / 1000,
        attached_devices=tuple(
            AttachedDeviceEntry(
                d.attached_device_id, d.serial, d.generation, evidence_policy(d.evidence) if d.HasField("evidence") else None,
                tuple(d.learned_packages), d.learn,
            )
            for d in entry.attached_devices
        ),
    )


def app_death(death: pb.AppDeath, serial: str) -> AppDeath:
    return AppDeath(
        sequence=death.sequence,
        kind=AppDeathKind.ANR if death.kind == pb.AppDeath.KIND_ANR else AppDeathKind.CRASH,
        package_name=death.package_name,
        process_name=death.process_name,
        pid=death.pid,
        at=death.at_epoch_ms / 1000,
        exception_class=death.exception_class,
        message=death.message,
        stack_trace=death.stack_trace,
        watched=death.watched,
        handled=death.handled,
        serial=serial,
    )


def _json(message) -> dict:
    return json_format.MessageToDict(message, preserving_proto_field_name=True)


def command_evidence(result: pb.CommandResult) -> CommandEvidence | None:
    if not result.HasField("evidence"):
        return None
    evidence = result.evidence
    return CommandEvidence(
        evidence.clock_id, evidence.attached_device_id, evidence.session_generation,
        evidence.request_id if evidence.HasField("request_id") else None,
        evidence.started_monotonic_ns, evidence.finished_monotonic_ns,
        _named(InputOutcome, pb.InputOutcome, evidence.input_outcome, "INPUT_OUTCOME_", InputOutcome.UNKNOWN),
        evidence.after_evidence_id if evidence.HasField("after_evidence_id") else None,
        evidence.before_evidence_id if evidence.HasField("before_evidence_id") else None,
    )


def recording_info(result: pb.RecordingResult) -> RecordingInfo:
    timeline = result.timeline
    return RecordingInfo(
        result.format, result.sha256,
        RecordingTimeline(
            timeline.clock_id, timeline.attached_device_id,
            timeline.started_monotonic_ns, timeline.finished_monotonic_ns,
            tuple(RecordingAnchor(a.host_monotonic_ns, a.video_time_us) for a in timeline.video_anchors),
            timeline.video_interruptions, timeline.audio_interruptions,
        ) if result.HasField("timeline") else None,
        AudioLevel(result.audio_level.peak_dbfs, result.audio_level.rms_dbfs) if result.HasField("audio_level") else None,
    )


def logged_event(event: pb.LoggedEvent) -> LoggedEvent:
    return LoggedEvent(
        seq=event.seq,
        at=event.at_epoch_ms / 1000,
        duration=event.duration_ms / 1000,
        serial=event.serial,
        command=_json(event.command) if event.HasField("command") else None,
        app=_json(event.app) if event.HasField("app") else None,
        error=_json(event.error) if event.HasField("error") else None,
        failure=_json(event.failure) if event.HasField("failure") else None,
        step=event.step if event.HasField("step") else None,
        device=_json(event.device) if event.HasField("device") else None,
        indeterminate=event.indeterminate,
        clock_id=event.clock_id,
        attached_device_id=event.attached_device_id,
        evidence=_json(event.evidence) if event.HasField("evidence") else None,
        started_monotonic_ns=event.started_monotonic_ns if event.HasField("started_monotonic_ns") else None,
        finished_monotonic_ns=event.finished_monotonic_ns if event.HasField("finished_monotonic_ns") else None,
    )


def event_log(response: pb.EventsResponse) -> EventLog:
    return EventLog(tuple(logged_event(e) for e in response.events), response.dropped)


def screen_node(node: pb.ScreenNode) -> ScreenNode:
    from .selectors import Selector  # selectors imports this module

    b = node.bounds
    return ScreenNode(
        ref=node.ref,
        depth=node.depth,
        window_package=node.window_package,
        window_index=node.window_index,
        window_kind=window_kind(node.window_kind),
        class_name=_optional(node, "class_name"),
        resource_name=_optional(node, "resource_name"),
        text=_optional(node, "text"),
        content_description=_optional(node, "content_description"),
        hint=_optional(node, "hint"),
        bounds=Bounds(b.left, b.top, b.right, b.bottom),
        flags=frozenset(f for f in map(node_flag, node.flags) if f is not None),
        password=node.password,
        interactive=node.interactive,
        selector=Selector(node.selector) if node.HasField("selector") else None,
        by_index=node.by_index,
        change=node_change(node.change),
        candidates=tuple(SelectorCandidate(Selector(c.selector), selector_kind(c.kind)) for c in node.candidates),
        showing_hint=node.showing_hint,
        content_invalid=node.content_invalid,
        error=_optional(node, "error"),
        actions=tuple(a for a in (_named(StandardAction, pb.StandardAction, n, "A11Y_", None) for n in node.actions) if a is not None),
        custom_actions=tuple(node.custom_actions),
        web=node.web,
    )


def screen_snapshot(response: pb.ScreenSnapshotResponse) -> ScreenSnapshot:
    front = response.front
    return ScreenSnapshot(
        snapshot_id=response.snapshot_id,
        nodes=tuple(map(screen_node, response.nodes)),
        removed=tuple(map(screen_node, response.removed)),
        rotation=response.rotation,
        display_width=response.display_width,
        display_height=response.display_height,
        density_dpi=response.density_dpi,
        front=FrontWindow(front.package_name, front.popup, front.title or None, front.text or None, front.moving) if response.HasField("front") else None,
    )


def notification_match(
    title: str | None, text: str | None, mode: MatchMode, package_name: str | None, ignore_case: bool
) -> pb.NotificationMatch:
    match = pb.NotificationMatch()
    if title is not None:
        match.title = title
    if text is not None:
        match.text = text
    if title is not None or text is not None:
        match.mode = match_mode(mode)
        match.ignore_case = ignore_case
    if package_name is not None:
        match.package_name = package_name
    return match
