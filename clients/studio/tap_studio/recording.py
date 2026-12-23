"""``tap-recording/2``: Studio flows with explicit budgets; /1 is upgraded on open.

The document is ``tap.studio.v1.Recording`` (``clients/studio/proto/studio.proto``) in proto3 JSON
with the original field names, as ``tap-events/1``. The proto is the format's definition; this
module reads and writes it and checks the rules proto cannot state (``validate``).
``.docs/recorder.md`` describes the format.
"""

from __future__ import annotations

import math
import os
import pathlib
import re

from google.protobuf import json_format
from tap_e2e import proto as tap

from ._gen import studio_pb2 as studio

FORMAT = "tap-recording/2"
LEGACY_FORMAT = "tap-recording/1"

APP_OPERATIONS = (
    "cold_launch",
    "launch",
    "foreground",
    "force_stop",
    "clear_data",
    "grant_permission",
    "revoke_permission",
    "open_link",
    "set_locales",
)
"""The app calls a recording holds (``tap.v1.AppCall.operation``)."""

TARGETED_OPS = (
    "tap",
    "long_tap",
    "double_tap",
    "multi_tap",
    "hold",
    "tap_outside_panel",
    "set_text",
    "clear_text",
    "scroll",
    "swipe",
    "fling",
    "pinch",
    "drag",
    "perform_ime_action",
    "perform_accessibility_action",
    "set_progress",
)
"""The action ops on an element: each takes a selector and is recorded with its wait."""
UNTARGETED_OPS = (
    "press_key",
    "open_system_panel",
    "set_orientation",
    "set_display_rotation",
    "unfreeze_rotation",
    "dismiss_keyguard",
    "hide_keyboard",
    "set_clipboard",
    "choose_permission",
    "open_notification",
    "dismiss_notification",
)
"""The action ops on the device, without a selector, so without a wait or a selector origin."""
ACTION_OPS = TARGETED_OPS + UNTARGETED_OPS
"""The ``tap.v1.Command`` ops an action step holds."""

APP_WAIT_OPS = ("wait_app_visible", "wait_screen_stable")
"""The ``tap.v1.Command`` ops an app wait step holds."""

DEVICE_WAIT_OPS = ("await_toast", "await_notification", "wait_permission_prompt")
"""The ``tap.v1.Command`` ops a device wait step holds."""

DEVICE_OPERATIONS = (
    "set_animations",
    "set_dark_mode",
    "set_font_scale",
    "set_density",
    "set_network",
    "set_system_locales",
    "set_location",
    "set_stay_awake",
    "set_accessibility_display",
)
"""The device conditions a recording holds (``tap.v1.DeviceCall.operation``)."""

LONG_PRESS_WORST_CASE_MS = 1500
"""What the contract counts a ``long_press`` at: the longest long-press timeout Android offers."""
MAX_WAIT_COUNT = 1000
"""The largest count a wait can expect: the driver reports anything above it as "at least 1001"."""
MAX_SCROLLS = 1000
"""The most scrolls a scroll_until step may take."""

_TEXT_CONDITIONS = (studio.CONDITION_TEXT_EQUALS, studio.CONDITION_TEXT_CONTAINS)
_TEXT_CHECKS = (studio.CHECK_TEXT_EQUALS, studio.CHECK_TEXT_CONTAINS)
_DIRECTIONS = (tap.DIR_UP, tap.DIR_DOWN, tap.DIR_LEFT, tap.DIR_RIGHT)
_MAX_ID = 64
_PARAMETER_NAME = re.compile(r"[A-Za-z_][A-Za-z0-9_]{0,63}")
MAX_PARAMETERS = 256
MAX_PARAMETER_VALUE = 4096


class RecordingError(ValueError):
    """An invalid Studio document; ``problems`` lists every rule it breaks."""

    def __init__(self, problems: list[str]):
        super().__init__(f"not a valid {FORMAT} document:\n  " + "\n  ".join(problems))
        self.problems = problems


def loads(text: str | bytes) -> studio.Recording:
    """Parse and validate, upgrading legacy /1 before writing /2. Unknown fields are ignored.

    /2 prevents an older /1 reader from silently dropping the added execution budgets.
    """
    recording = studio.Recording()
    try:
        json_format.Parse(text, recording, ignore_unknown_fields=True)
    except json_format.ParseError as error:
        raise RecordingError([str(error)]) from None
    if recording.format == LEGACY_FORMAT:
        recording.format = FORMAT
    validate(recording)
    return recording


def load(path: str | os.PathLike[str]) -> studio.Recording:
    return loads(pathlib.Path(path).read_bytes())


def dumps(recording: studio.Recording) -> str:
    """The document as indented JSON in canonical form (enums by name, defaults left out).
    Refuses to write an invalid recording."""
    validate(recording)
    return json_format.MessageToJson(recording, preserving_proto_field_name=True, indent=2)


def dump(recording: studio.Recording, path: str | os.PathLike[str]) -> None:
    text = dumps(recording)
    target = pathlib.Path(path)
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(text + "\n", encoding="utf-8")


def validate(recording: studio.Recording) -> None:
    """Raises ``RecordingError`` with every rule of ``studio.proto`` the recording breaks."""
    problems: list[str] = []
    if recording.format != FORMAT:
        problems.append(f"format must be {FORMAT!r}, not {recording.format!r}")
    if not recording.HasField("recorded_at"):
        problems.append("recorded_at is required")
    if not recording.recorder:
        problems.append("recorder is required")
    if not recording.device.serial:
        problems.append("device.serial is required")

    ids: set[str] = set()
    used: set[str] = set()
    for index, step in enumerate(recording.steps):
        where = f"steps[{index}]" + (f" ({step.id})" if step.id else "")
        if not step.id or len(step.id) > _MAX_ID:
            problems.append(f"{where}: id is required, at most {_MAX_ID} characters")
        elif step.id in ids:
            problems.append(f"{where}: id is used twice")
        ids.add(step.id)
        problems += [f"{where}: {problem}" for problem in _step(step, used)]

    if len(set(recording.secrets)) != len(recording.secrets):
        problems.append("secrets lists a name twice")
    listed = set(recording.secrets)
    if used != listed:
        problems.append(
            "secrets must list exactly the names the steps use "
            f"(missing {sorted(used - listed)}, unused {sorted(listed - used)})"
        )
    problems += parameter_problems(recording)
    if problems:
        raise RecordingError(problems)


def parameter_problems(recording: studio.Recording) -> list[str]:
    """The rules of ``Recording.parameters``, and that every step's parameter is one of them."""
    problems: list[str] = []
    names = [parameter.name for parameter in recording.parameters]
    if len(names) > MAX_PARAMETERS:
        problems.append(f"at most {MAX_PARAMETERS} parameters")
    if len(set(names)) != len(names):
        problems.append("parameters lists a name twice")
    for parameter in recording.parameters:
        if not _PARAMETER_NAME.fullmatch(parameter.name):
            problems.append(f"parameter name {parameter.name!r} must be a letter or _, then letters, digits or _ (at most 64)")
        if len(parameter.value) > MAX_PARAMETER_VALUE:
            problems.append(f"parameter {parameter.name!r} is over {MAX_PARAMETER_VALUE} characters")
        if parameter.name in recording.secrets:
            problems.append(f"{parameter.name!r} is both a parameter and a secret")
    for step in recording.steps:
        name = parameter_name(step)
        if name is not None and name not in names:
            problems.append(f"step {step.id or '?'} uses the parameter {name!r}, which is not declared")
    return problems


def validate_step(step: studio.Step) -> None:
    """Raises ``RecordingError`` with every rule one step breaks, apart from its id."""
    problems = _step(step, set())
    if problems:
        raise RecordingError(problems)


def secret_name(step: studio.Step) -> str | None:
    """The secret a step types, if any."""
    kind = step.WhichOneof("kind")
    if kind == "action" and step.action.HasField("secret"):
        return step.action.secret
    if kind == "type" and step.type.WhichOneof("input") == "secret":
        return step.type.secret
    return None


def parameter_name(step: studio.Step) -> str | None:
    """The parameter a step types or expects, if any."""
    kind = step.WhichOneof("kind")
    if kind == "action" and step.action.HasField("parameter"):
        return step.action.parameter
    if kind == "type" and step.type.WhichOneof("input") == "parameter":
        return step.type.parameter
    if kind == "wait" and step.wait.WhichOneof("value") == "parameter":
        return step.wait.parameter
    if kind == "assertion" and step.assertion.WhichOneof("value") == "parameter":
        return step.assertion.parameter
    return None


def _step(step: studio.Step, used: set[str]) -> list[str]:
    problems = []
    kind = step.WhichOneof("kind")
    if kind is None:
        problems.append(
            "kind is required (app, action, type, wait, assertion, scroll_until, app_wait, device_wait, device or device_assertion)"
        )
    else:
        check = {
            "app": _app,
            "action": _action,
            "type": _type,
            "wait": _wait,
            "assertion": _assertion,
            "scroll_until": _scroll_until,
            "app_wait": _app_wait,
            "device_wait": _device_wait,
            "device": _device,
            "device_assertion": _device_assertion,
        }[kind]
        problems += check(getattr(step, kind), used)
    results = [step.outcome.HasField("error"), step.outcome.HasField("failure"), bool(step.outcome.mismatch)]
    if sum(results) > 1:
        problems.append("outcome has at most one of error, failure and mismatch")
    problems += _budget_problems(step)
    problems += _selector_problems(step)
    return problems


def _budget_problems(step: studio.Step) -> list[str]:
    kind = step.WhichOneof("kind")
    messages = []
    if kind == "action":
        messages = [step.action.command, step.action.wait]
    elif kind == "app":
        messages = [step.app]
    elif kind in ("type", "wait", "assertion", "scroll_until"):
        messages = [getattr(step, kind)]
    elif kind in ("app_wait", "device_wait"):
        messages = [getattr(step, kind).command]
    problems = []
    for message in messages:
        for name in ("timeout_ms", "precondition_timeout_ms", "focus_timeout_ms"):
            if name in message.DESCRIPTOR.fields_by_name and message.HasField(name) and not 1 <= getattr(message, name) <= 120000:
                problems.append(f"{kind}.{name} must be 1..120000")
    if kind == "type" and step.type.skip_focus_wait and step.type.HasField("focus_timeout_ms"):
        problems.append("type.focus_timeout_ms requires a focus wait")
    return problems


def _selector_problems(step: studio.Step) -> list[str]:
    # Iterative traversal: typed/imported predicates must not consume an unbounded call stack.
    if step.ByteSize() > 1024 * 1024:
        return ["step exceeds 1 MiB"]
    messages = [step]
    while messages:
        message = messages.pop()
        # A bare Node is a wait's until condition: bounded like a selector's tree.
        if isinstance(message, (tap.Selector, tap.Node)):
            if message.ByteSize() > 65536:
                return ["selector exceeds 64 KiB"]
            if isinstance(message, tap.Selector) and message.WhichOneof("pick") == "at" and message.at.index > 2147483647:
                return ["selector index must be 0..2147483647"]
            nodes = [(message.node if isinstance(message, tap.Selector) else message, 1)]
            count = 0
            while nodes:
                node, depth = nodes.pop()
                count += 1
                if depth > 32 or count > 256:
                    return ["selector exceeds 32 levels or 256 nodes"]
                which = node.WhichOneof("kind")
                if which in ("all_of", "any_of"):
                    nodes.extend((n, depth + 1) for n in getattr(node, which).nodes)
                elif which == "related":
                    nodes.append((node.related.node, depth + 1))
                elif (
                    (which == "match" and len(node.match.value.encode("utf-16-le")) > 2048)
                    or (which == "resource" and max(len(node.resource.name.encode("utf-16-le")), len(node.resource.package_name.encode("utf-16-le"))) > 2048)
                ):
                    return ["selector string exceeds 1024 UTF-16 units"]
            continue
        for field, value in message.ListFields():
            if field.message_type is not None:
                messages.extend(value if field.is_repeated else [value])
    return []


def _app(call, used: set[str]) -> list[str]:
    problems = []
    if call.operation not in APP_OPERATIONS:
        problems.append(f"app.operation must be one of {', '.join(APP_OPERATIONS)}, not {call.operation!r}")
    if not call.package_name:
        problems.append("app.package_name is required")
    op = call.operation
    if call.HasField("permission") != (op in ("grant_permission", "revoke_permission")):
        problems.append("app.permission is required by grant_permission and revoke_permission and only there")
    if call.HasField("timeout_ms") and op not in ("launch", "cold_launch", "foreground", "open_link", "force_stop", "clear_data"):
        problems.append(f"app.{op} takes no timeout_ms")
    launches = ("launch", "cold_launch")
    if call.HasField("activity") and op not in launches:
        problems.append("app.activity applies to launch and cold_launch only")
    if call.extras and op not in launches:
        problems.append("app.extras apply to launch and cold_launch only")
    for extra in call.extras:
        if not extra.key or extra.WhichOneof("value") is None:
            problems.append("app.extras: every extra has a key and a value")
        elif extra.WhichOneof("value") == "float_value" and not math.isfinite(extra.float_value):
            problems.append(f"app.extras: {extra.key} must be finite")
    if bool(call.uri) != (op == "open_link"):
        problems.append("app.uri is required by open_link and only there")
    if call.HasField("any_app") and op != "open_link":
        problems.append("app.any_app applies to open_link only")
    if call.locales and op != "set_locales":
        problems.append("app.locales apply to set_locales only")
    return problems


def picks(selector: tap.Selector) -> bool:
    """Whether the selector picks among several matches (``first`` or ``at``). The driver's
    waits count every match whatever the pick, so such a selector waits for at least one match
    and the action then picks; any other waits for exactly one."""
    return selector.WhichOneof("pick") in ("first", "at")


def _action(action: studio.ActionStep, used: set[str]) -> list[str]:
    op = action.command.WhichOneof("op")
    if op not in ACTION_OPS:
        return [f"action.command must be one of {', '.join(ACTION_OPS)}, not {op or 'empty'}"]
    problems = []
    if op in UNTARGETED_OPS:
        if action.HasField("wait") or action.selector_origin:
            problems.append(f"{op} has no selector, so no wait or selector_origin")
        if action.command.HasField("timeout_ms"):
            problems.append(f"{op} takes no timeout_ms")
        problems += _device_command(action.command)
    else:
        selector = getattr(action.command, op).selector
        if not selector.HasField("node"):
            problems.append(f"action.command.{op}.selector has no node")
        if not action.HasField("wait"):
            problems.append(f"action {op} is recorded with its wait (wait_visible)")
        elif action.wait.WhichOneof("op") != "wait_visible":
            problems.append("action.wait must be wait_visible")
        elif action.wait.wait_visible.exactly_one == picks(selector):
            problems.append(
                "action.wait must not be exactly_one: the selector has a pick, and waits count every match"
                if picks(selector)
                else "action.wait must be exactly_one: the selector has no pick"
            )
        elif action.wait.wait_visible.selector != selector:
            problems.append(f"action.wait's selector differs from command.{op}.selector")
        problems += _element_command(action.command)
    if op == "set_text" and action.command.set_text.sensitive and not action.HasField("secret"):
        # The recording would hold the value it asks to keep out of every log.
        problems.append("a sensitive set_text names a secret: a recording never holds the value")
    if action.HasField("secret"):
        used.add(action.secret)
        if op != "set_text":
            problems.append("action.secret applies to set_text only")
        elif action.command.set_text.text:
            problems.append("a secret set_text carries no text")
        if not action.secret:
            problems.append("action.secret names a secret")
    if action.HasField("parameter"):
        if op != "set_text":
            problems.append("action.parameter applies to set_text only")
        elif action.command.set_text.text:
            problems.append("a parameter set_text carries no text")
        if not action.parameter:
            problems.append("action.parameter names a parameter")
        if action.HasField("secret"):
            problems.append("action has a secret or a parameter, not both")
    return problems


def _type(step: studio.TypeStep, used: set[str]) -> list[str]:
    problems = [] if step.selector.HasField("node") else ["type.selector has no node"]
    which = step.WhichOneof("input")
    if which is None:
        problems.append("type needs text, secret or parameter")
    elif which == "secret":
        used.add(step.secret)
        if not step.secret:
            problems.append("type.secret names a secret")
    elif which == "parameter" and not step.parameter:
        problems.append("type.parameter names a parameter")
    return problems


def _wait(step: studio.WaitStep, used: set[str]) -> list[str]:
    problems = [] if step.selector.HasField("node") else ["wait.selector has no node"]
    if step.condition == studio.CONDITION_UNSPECIFIED:
        return [*problems, "wait.condition is required"]
    if step.condition == studio.CONDITION_UNTIL:
        if step.WhichOneof("value") != "until" or step.until.WhichOneof("kind") is None:
            return [*problems, "CONDITION_UNTIL needs an until condition"]
        if _node_count(step.selector.node) + _node_count(step.until) > 256:
            return [*problems, "wait.selector and wait.until exceed 256 nodes together"]
        return problems
    takes = "text" if step.condition in _TEXT_CONDITIONS else "count" if step.condition == studio.CONDITION_COUNT else None
    return problems + _value(step, studio.Condition.Name(step.condition), takes)


def _node_count(node: tap.Node) -> int:
    """The nodes in ``node``'s tree, counted iteratively (stops past 256: only the bound matters)."""
    nodes, count = [node], 0
    while nodes and count <= 256:
        current = nodes.pop()
        count += 1
        which = current.WhichOneof("kind")
        if which in ("all_of", "any_of"):
            nodes.extend(getattr(current, which).nodes)
        elif which == "related":
            nodes.append(current.related.node)
    return count


def _assertion(step: studio.AssertionStep, used: set[str]) -> list[str]:
    problems = [] if step.selector.HasField("node") else ["assertion.selector has no node"]
    if step.check == studio.CHECK_UNSPECIFIED:
        return [*problems, "assertion.check is required"]
    takes = "text" if step.check in _TEXT_CHECKS else "count" if step.check == studio.CHECK_COUNT else None
    return problems + _value(step, studio.Check.Name(step.check), takes)


def _value(step: studio.WaitStep | studio.AssertionStep, name: str, takes: str | None) -> list[str]:
    """The value a wait's condition or an assertion's check takes: text, a count ≥ 0, or none."""
    value = step.WhichOneof("value")
    if value == "parameter" and not step.parameter:
        return [f"{name}: parameter names a parameter"]
    if takes == "text" and value not in ("text", "parameter"):
        return [f"{name} needs a text value"]
    if takes == "count" and (value != "count" or step.count < 0):
        return [f"{name} needs a count ≥ 0"]
    if takes == "count" and isinstance(step, studio.WaitStep) and step.count > MAX_WAIT_COUNT:
        return [f"{name} needs a count of at most {MAX_WAIT_COUNT}"]
    if takes is None and value is not None:
        return [f"{name} takes no value"]
    return []


def _scroll_until(step: studio.ScrollUntilStep, used: set[str]) -> list[str]:
    problems = []
    if not step.container.HasField("node"):
        problems.append("scroll_until.container has no node")
    if not step.target.HasField("node"):
        problems.append("scroll_until.target has no node")
    if step.direction not in _DIRECTIONS:
        problems.append("scroll_until.direction is required")
    if step.HasField("max_scrolls") and not 0 <= step.max_scrolls <= MAX_SCROLLS:
        problems.append(f"scroll_until.max_scrolls must be 0..{MAX_SCROLLS}")
    if step.HasField("distance_percent") and not 1 <= step.distance_percent <= 100:
        problems.append("scroll_until.distance_percent must be 1..100")
    return problems


def _app_wait(step: studio.AppWaitStep, used: set[str]) -> list[str]:
    op = step.command.WhichOneof("op")
    if op not in APP_WAIT_OPS:
        return [f"app_wait.command must be one of {', '.join(APP_WAIT_OPS)}, not {op or 'empty'}"]
    wait = getattr(step.command, op)
    problems = [] if op == "wait_screen_stable" or wait.package_name else [f"app_wait.command.{op}.package_name is required"]
    if op == "wait_screen_stable" and wait.signal not in (tap.STABILITY_UNSPECIFIED, tap.STABILITY_ALL, tap.STABILITY_TREE, tap.STABILITY_PIXELS):
        problems.append("wait_screen_stable.signal is invalid")
    if op == "wait_screen_stable" and wait.HasField("stable_for_ms") and not 1 <= wait.stable_for_ms <= 30000:
        problems.append("wait_screen_stable.stable_for_ms must be 1..30000")
    return problems


def _device_command(command: tap.Command) -> list[str]:
    """The rules of an action op on the device that proto cannot state."""
    op = command.WhichOneof("op")
    message = getattr(command, op)
    if op == "press_key":
        return _press_key(message)
    if op == "open_system_panel" and message.panel not in (tap.SYSTEM_PANEL_NOTIFICATIONS, tap.SYSTEM_PANEL_QUICK_SETTINGS):
        return ["open_system_panel.panel must be SYSTEM_PANEL_NOTIFICATIONS or SYSTEM_PANEL_QUICK_SETTINGS"]
    if op == "set_orientation" and message.orientation == tap.ORIENTATION_UNSPECIFIED:
        return ["set_orientation.orientation is required"]
    if op == "set_display_rotation" and message.rotation == tap.DISPLAY_ROTATION_UNSPECIFIED:
        return ["set_display_rotation.rotation is required"]
    if op == "choose_permission" and message.choice == tap.PERMISSION_CHOICE_UNSPECIFIED:
        return ["choose_permission.choice is required"]
    if op == "set_clipboard" and len(message.text) > 4096:
        return ["set_clipboard.text is at most 4096 characters"]
    if op in ("open_notification", "dismiss_notification"):
        return _notification_match(message.match, op)
    return []


def _press_key(press: tap.PressKey) -> list[str]:
    """The limits of the wire contract, which the SDK would refuse only once the steps before it ran."""
    problems = []
    if press.key_code < 0:
        problems.append("press_key.key_code must be ≥ 0")
    hold = press.WhichOneof("hold")
    if hold == "long_press" and not press.long_press:
        problems.append("press_key.long_press is true when set")
    if hold == "duration_ms" and not 1 <= press.duration_ms <= 30000:
        problems.append("press_key.duration_ms must be 1..30000")
    count = press.count if press.HasField("count") else 1
    interval = press.interval_ms if press.HasField("interval_ms") else 100
    if not 1 <= count <= 100 or not 40 <= interval <= 1000:
        problems.append("press_key needs count 1..100 and interval_ms 40..1000")
    held = LONG_PRESS_WORST_CASE_MS if hold == "long_press" else press.duration_ms
    if not problems and held * count + interval * (count - 1) > 30000:
        problems.append("press_key sequence exceeds 30000 ms (a long press counts 1500 ms)")
    return problems


def _notification_match(match: tap.NotificationMatch, where: str, required: bool = True) -> list[str]:
    worded = match.HasField("title") or match.HasField("text")
    if required and not (worded or match.HasField("package_name")):
        return [f"{where}.match needs a title, a text or a package_name"]
    # The SDKs send a mode exactly when there is a title or a text to match.
    if worded == (match.mode == tap.MATCH_UNSPECIFIED):
        return [f"{where}.match.mode is set with a title or text, and only then"]
    if match.ignore_case and not worded:
        return [f"{where}.match.ignore_case needs a title or text"]
    return []


def _element_command(command: tap.Command) -> list[str]:
    """The rules of an action op on an element that proto cannot state."""
    op = command.WhichOneof("op")
    message = getattr(command, op)
    if op == "multi_tap":
        interval = message.interval_ms if message.HasField("interval_ms") else 100
        if not 2 <= message.count <= 100 or not 40 <= interval <= 1000:
            return ["multi_tap needs count 2..100 (use tap for 1) and interval_ms 40..1000"]
        if message.count * 50 + (message.count - 1) * interval > 30000:
            return ["multi_tap sequence exceeds 30000 ms"]
    if op == "hold" and not 1 <= message.duration_ms <= 30000:
        return ["hold.duration_ms must be 1..30000"]
    if op in ("scroll", "swipe") and message.HasField("distance_percent") and not 1 <= message.distance_percent <= 100:
        return [f"{op}.distance_percent must be 1..100"]
    if op in ("scroll", "swipe", "fling") and message.direction not in _DIRECTIONS:
        return [f"{op}.direction is required"]
    if op == "pinch":
        problems = [] if message.direction in (tap.PINCH_OPEN, tap.PINCH_CLOSE) else ["pinch.direction is required"]
        if message.HasField("percent") and not 1 <= message.percent <= 100:
            problems.append("pinch.percent must be 1..100")
        return problems
    if op == "drag" and not message.target.HasField("node"):
        return ["drag.target has no node"]
    if op == "perform_accessibility_action":
        which = message.WhichOneof("action")
        if which is None or (which == "standard" and message.standard == tap.STANDARD_ACTION_UNSPECIFIED) or (which == "custom" and not message.custom):
            return ["perform_accessibility_action needs a standard action or a custom label"]
    if op == "set_progress" and not math.isfinite(message.value):
        return ["set_progress.value must be finite"]
    return []


def _device_wait(step: studio.DeviceWaitStep, used: set[str]) -> list[str]:
    op = step.command.WhichOneof("op")
    if op not in DEVICE_WAIT_OPS:
        return [f"device_wait.command must be one of {', '.join(DEVICE_WAIT_OPS)}, not {op or 'empty'}"]
    if op == "await_notification":
        return _notification_match(step.command.await_notification.match, op, required=False)
    toast = step.command.await_toast
    if op == "await_toast" and toast.HasField("text") == (toast.mode == tap.MATCH_UNSPECIFIED):
        # The SDKs send a mode exactly when there is a text, so a replay sends this one as recorded.
        return ["await_toast.mode is set with a text, and only then"]
    if op == "await_toast" and toast.ignore_case and not toast.HasField("text"):
        return ["await_toast.ignore_case needs a text"]
    return []


_DEVICE_FIELDS = {
    "set_animations": {"enabled"},
    "set_dark_mode": {"enabled"},
    "set_font_scale": {"font_scale"},
    "set_density": {"density_dpi"},
    "set_network": {"airplane_mode", "wifi", "mobile_data"},
    "set_system_locales": {"locales"},
    "set_location": {"latitude", "longitude", "accuracy_m", "altitude_m"},
    "set_stay_awake": {"enabled"},
    "set_accessibility_display": {"high_contrast_text", "color_inversion", "bold_text"},
}
"""The ``DeviceCall`` fields each condition may set; the rest must be absent."""


def _device(call: tap.DeviceCall, used: set[str]) -> list[str]:
    op = call.operation
    if op not in DEVICE_OPERATIONS:
        return [f"device.operation must be one of {', '.join(DEVICE_OPERATIONS)}, not {op!r}"]
    present = {field.name for field, _ in call.ListFields()} - {"operation"}
    problems = [f"device.{name} does not apply to {op}" for name in sorted(present - _DEVICE_FIELDS[op])]
    required = {
        "set_animations": ("enabled",),
        "set_dark_mode": ("enabled",),
        "set_stay_awake": ("enabled",),
        "set_font_scale": ("font_scale",),
        "set_location": ("latitude", "longitude"),
    }.get(op, ())
    problems += [f"{op} needs device.{name}" for name in required if name not in present]
    if op in ("set_network", "set_accessibility_display", "set_system_locales") and not present:
        problems.append(f"{op} sets at least one of {', '.join(sorted(_DEVICE_FIELDS[op]))}")
    if op == "set_font_scale" and "font_scale" in present and not 0.5 <= call.font_scale <= 2.0:
        problems.append("set_font_scale.font_scale must be 0.5..2.0")
    if op == "set_density" and "density_dpi" in present and not 100 <= call.density_dpi <= 1000:
        problems.append("set_density.density_dpi must be 100..1000 (absent: the physical density)")
    if op == "set_location":
        if not -90 <= call.latitude <= 90 or not -180 <= call.longitude <= 180:
            problems.append("set_location takes a latitude -90..90 and a longitude -180..180")
        if call.HasField("accuracy_m") and not (math.isfinite(call.accuracy_m) and call.accuracy_m > 0):
            problems.append("set_location.accuracy_m must be a positive number of meters")
        if call.HasField("altitude_m") and not math.isfinite(call.altitude_m):
            problems.append("set_location.altitude_m must be finite")
    return problems


def _device_assertion(step: studio.DeviceAssertionStep, used: set[str]) -> list[str]:
    if step.check == studio.DEVICE_CHECK_UNSPECIFIED:
        return ["device_assertion.check is required"]
    takes = step.check in (studio.DEVICE_CHECK_FOREGROUND_ACTIVITY, studio.DEVICE_CHECK_CLIPBOARD_EQUALS)
    name = studio.DeviceCheck.Name(step.check)
    if takes and not step.HasField("text"):
        return [f"{name} needs a text value"]
    if not takes and step.HasField("text"):
        return [f"{name} takes no value"]
    if step.check == studio.DEVICE_CHECK_FOREGROUND_ACTIVITY and "/" not in step.text.strip("/"):
        return [f"{name} takes package/class, not {step.text!r}"]
    return []
