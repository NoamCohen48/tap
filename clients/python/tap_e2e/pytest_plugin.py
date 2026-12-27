"""pytest integration: per-test attached devices through the Tap server.

Configuration (ini option, or environment variable):

    tap_serials   / TAP_SERIALS    comma-separated serials to use; roles map to them in
                                   order, starting one device further on for each test
                                   (wrapping). Unset = whatever the server's device list offers.
    tap_execution / TAP_EXECUTION distribute (default) runs each test once; matrix runs each
                                   single-role device test on every explicit tap_serials serial.
                                   --tap-execution overrides both. Collection needs no server.
    tap_artifacts / TAP_ARTIFACTS  run records and failure artifact root (default tap-artifacts)
    tap_report    / TAP_REPORT     on (default) writes structured run records; off keeps legacy
                                   failure-artifact paths only
    tap_run_file  / TAP_RUN_FILE   failed = save one HTML file for each failed test that had a device:
                                   its steps, the screen before and after each, the code, the log
                                   and the error, for any browser and without Tap; all = for every
                                   test; off (default) = none. The screens around every step are
                                   then kept, which slows the steps down (see below)
    tap_capture   / TAP_CAPTURE    onFailure (default) = Device.capture() every device of a
                                   failed test into that directory, with the evidence of the
                                   failed step; off = capture nothing, on the server either
    tap_screens   / TAP_SCREENS    comma-separated app packages: the server keeps the screen of
                                   these apps before every input (EvidencePolicy.before_input),
                                   for tap-explorer's map; unset (default) = keep none
    tap_device_scope / TAP_DEVICE_SCOPE
                                   function (default) = attach before each test, detach after it;
                                   class / module / session = keep the devices for the next test of
                                   the same class / module / session (see below)
    tap_server     / TAP_SERVER      host:port of a running server (default: the one `tap start` recorded)
                   TAP_TOKEN       bearer token for an explicit TAP_SERVER (default: read from
                                   daemon.json in the state dir)
    tap_manage_daemon / TAP_MANAGE_DAEMON
                                   true = run `tap start` before the first test and `tap stop`
                                   after the last one if that start created the server
                                   (default false: a server must already be running)
    tap_acquire_timeout            seconds to wait for a device another session holds (default 300)
    tap_app_deaths / TAP_APP_DEATHS
                                   fail (default) = a test whose watched app crashed or stopped
                                   responding, with no client taking the death, fails with
                                   AppDiedError; off = no end-of-test check (see below)

Fixtures: ``tap_device`` (role "device") and ``tap_devices`` (dict role → Device).
Markers: ``@pytest.mark.tap_devices("left", "right")`` declares roles. A role given as a keyword
also says which devices may play it: ``@pytest.mark.tap_devices(left={"min_api": 30},
right={"emulator": False})`` (``device={...}`` for the single default role). Criteria:
``min_api``, ``max_api``, ``emulator`` (True / False), ``manufacturer`` (case-insensitive) and
``model_contains`` (case-insensitive), all from ``DeviceEntry.properties``. A test needing more
roles than available devices, or a role no available device can play, is skipped. In distribution
mode the starting device rotates from test to test, and a
single-role test moves on to the next device when one is held by another session (waiting only
when all are). Before each test one device per role is attached in sorted
serial order so concurrent multi-device tests cannot deadlock; after it, a failed test's
devices are captured: the screen the failing command left (``Device.evidence``; for a failed
assertion the screen right after it, before any fixture is torn down), then ``Device.capture()``
(screenshot, hierarchy, device info, driver log, device logs) while they remain attached, then they are detached. Each device's log
(``Device.logs``) gets a marker ``test <nodeid>`` when the test gets the device and
``test passed <nodeid>`` / ``test failed <nodeid>`` when it is done. Attachments never outlive a test, unless ``tap_device_scope`` says
otherwise: then consecutive tests of one class / module / the session that declare the same roles
reuse the devices, saving the driver start of each attach (about 1 s on an emulator, several on a
slow phone). Nothing is reset between them — the app keeps the previous test's state, so each test
brings it where it needs it (``cold_launch()``, ``clear_data()``). A reused device is probed
before each test; one that stopped working is detached and a fresh one attached. Failure artifacts
are still captured per test; the devices are detached when the scope ends.

``tap_run_file`` puts the file next to the test's other artifacts, named after the test
(``test_pay.html``). Its pictures show the screens as they were, passwords included: look
through a file before you share it. Text typed with ``sensitive=True`` is masked in the text of the
file, not in its pictures. Pictures of other apps than those of ``tap_screens`` are left out when
that is set. A file that cannot be made is noted in the run records and never fails a test.

After each test the plugin asks its devices for watched app deaths (crashes, ANRs) since they
were attached that no client has: no command failed with them and no ``guard()`` /
``allow_deaths()`` / ``expect_death()`` block took them. A passing test then fails with
``AppDiedError``; a failing one fails with ``AppDiedError`` instead, chained to its own failure.
Deaths during the setup of the test's other fixtures count as the test's; deaths during their
teardown fail the passing test's teardown. ``@pytest.mark.tap_allow_app_death`` turns the check
off for a test (or a class or module), ``tap_app_deaths=off`` for the run.
"""

from __future__ import annotations

import concurrent.futures
import contextlib
import itertools
import os
import pathlib
import re
import sys
import traceback
from collections.abc import Callable, Generator, Iterable
from dataclasses import dataclass, field, replace
from typing import Any

import pytest  # type: ignore[import-not-found]

from .device import Device
from .errors import AppDiedError, DeviceBusyError, DeviceQuarantinedError
from .client import TapConnection, TapClient, start_daemon, stop_daemon
from .evidence import EvidencePolicy, _chain
from .models import DeviceEntry
from .run_files import excerpts, file_name
from ._gen import event_log_pb2, test_pb2
from ._source import SourceRoot
from ._run_records import RunRecords

DEFAULT_ROLE = "device"

# Process-wide start index for role assignment; advanced once per test.
_ROTATION = itertools.count()

# Seconds to wait for a device another session holds (`InfoResponse.defaults.acquire_timeout_ms`).
DEFAULT_ACQUIRE_TIMEOUT = 300.0


def pytest_addoption(parser: pytest.Parser) -> None:
    parser.addini("tap_serials", "comma-separated device serials")
    parser.addini("tap_execution", "distribute or matrix", default="distribute")
    parser.getgroup("tap").addoption(
        "--tap-execution", choices=("distribute", "matrix"), default=None,
        help="distribute tests once (default), or run each device test on every configured serial",
    )
    parser.addini("tap_run_file", "off, failed or all: save tests as one HTML file each", default="off")
    parser.addini("tap_report", "on or off: write structured run records", default="on")
    parser.addini(
        "tap_artifacts", "failure artifact directory", default="tap-artifacts"
    )
    parser.addini(
        "tap_capture", "onFailure or off: capture failed tests' devices", default="onFailure"
    )
    parser.addini("tap_screens", "comma-separated app packages whose screens are kept before every input")
    parser.addini(
        "tap_device_scope",
        "function, class, module or session: how long attached devices are kept",
        default="function",
    )
    parser.addini("tap_server", "host:port of a running tap server")
    parser.addini(
        "tap_manage_daemon",
        "start the daemon before the run and stop it afterwards if started here",
        default="false",
    )
    parser.addini(
        "tap_app_deaths",
        "fail or off: fail a test whose watched app died unhandled",
        default="fail",
    )
    parser.addini(
        "tap_acquire_timeout",
        "seconds to wait for a device another session holds",
        default=str(DEFAULT_ACQUIRE_TIMEOUT),
    )


def pytest_configure(config: pytest.Config) -> None:
    TapConfig.from_pytest(config)  # Validate policies before collection, without contacting devices.
    config.addinivalue_line(
        "markers",
        "tap_devices(*roles, **role_criteria): device roles this test needs (default: one "
        "'device'); role={'min_api': 30, 'emulator': False, ...} limits which devices play it",
    )
    config.addinivalue_line(
        "markers",
        "tap_allow_app_death: no end-of-test check for watched app crashes and ANRs in this test",
    )


@dataclass
class TapConfig:
    """The plugin's settings, read from ``pytest.ini`` (``tap_*`` keys) or ``TAP_*`` environment
    variables; the environment wins, except ``--tap-execution`` overrides both.

    Attributes:
        serials: Devices to use, in order (``tap_serials`` / ``TAP_SERIALS``, comma-separated).
            Empty means every device the server lists.
        artifacts: Root for run records and failure evidence (``tap_artifacts`` / ``TAP_ARTIFACTS``,
            default ``tap-artifacts``).
        server: ``host:port`` of the server (``tap_server`` / ``TAP_SERVER``). ``None`` finds
            the one ``tap start`` recorded.
        acquire_timeout: Seconds to wait for a device another session holds
            (``tap_acquire_timeout`` / ``TAP_ACQUIRE_TIMEOUT``).
        manage_daemon: Start the server before the session and stop it afterwards if this run
            started it (``tap_manage_daemon`` / ``TAP_MANAGE_DAEMON``).
        capture_on_failure: Save screenshot, hierarchy, device info and driver log when a test
            fails (``tap_capture`` / ``TAP_CAPTURE``: ``onFailure`` or ``off``).
        screens: Packages of the apps whose screen the server keeps before every input
            (``tap_screens`` / ``TAP_SCREENS``); empty, the default, keeps none.
        report: Write run metadata, lifecycle JSONL and an artifact manifest (``tap_report`` /
            ``TAP_REPORT``: ``on`` or ``off``, default ``on``).
        run_file: Which tests are saved as one HTML file that shows the run without Tap
            (``tap_run_file`` / ``TAP_RUN_FILE``: ``off``, the default, ``failed`` or ``all``).
        device_scope: How long attached devices are kept: ``function`` (default), ``class``,
            ``module`` or ``session`` (``tap_device_scope`` / ``TAP_DEVICE_SCOPE``).
        execution: ``distribute`` (default) runs each test once; ``matrix`` runs each single-role
            device test on every explicit serial. CLI overrides environment, then ini.
        app_deaths: Fail a test whose watched app crashed or stopped responding unhandled
            (``tap_app_deaths`` / ``TAP_APP_DEATHS``: ``fail``, the default, or ``off``).
    """

    serials: list[str]
    artifacts: pathlib.Path
    server: str | None
    acquire_timeout: float
    manage_daemon: bool
    capture_on_failure: bool = True
    device_scope: str = "function"
    report: bool = True
    """Write tap-run/1 metadata, lifecycle JSONL and artifact manifests (tap_report / TAP_REPORT)."""
    execution: str = "distribute"
    app_deaths: bool = True
    """Run the end-of-test app death check (tap_app_deaths / TAP_APP_DEATHS)."""
    run_file: str = "off"
    screens: tuple[str, ...] = ()
    """Apps whose screen is kept before every input (tap_screens / TAP_SCREENS)."""

    @classmethod
    def from_pytest(cls, config: pytest.Config) -> TapConfig:
        """Read the settings from the pytest configuration and the environment."""
        def option(name: str, env: str, default: str = "") -> str:
            return os.environ.get(env) or str(config.getini(name) or default)

        serials = [
            s.strip()
            for s in option("tap_serials", "TAP_SERIALS").split(",")
            if s.strip()
        ]
        execution = str(
            config.getoption("tap_execution")
            or option("tap_execution", "TAP_EXECUTION", "distribute")
        ).strip().lower()
        if execution not in ("distribute", "matrix"):
            raise pytest.UsageError("tap_execution must be distribute or matrix")
        if execution == "matrix":
            if not serials:
                raise pytest.UsageError("matrix execution requires explicit tap_serials / TAP_SERIALS")
            if len(set(serials)) != len(serials):
                raise pytest.UsageError("matrix execution requires unique serials (duplicate tap_serials)")
        run_file = option("tap_run_file", "TAP_RUN_FILE", "off").strip().lower()
        if run_file not in ("off", "failed", "all"):
            raise pytest.UsageError("tap_run_file must be off, failed or all")
        return cls(
            serials=serials,
            run_file=run_file,
            execution=execution,
            report=_report_mode(option("tap_report", "TAP_REPORT", "on")),
            artifacts=pathlib.Path(
                option("tap_artifacts", "TAP_ARTIFACTS", "tap-artifacts")
            ),
            server=option("tap_server", "TAP_SERVER") or None,
            acquire_timeout=float(
                option(
                    "tap_acquire_timeout",
                    "TAP_ACQUIRE_TIMEOUT",
                    str(DEFAULT_ACQUIRE_TIMEOUT),
                )
            ),
            manage_daemon=option(
                "tap_manage_daemon", "TAP_MANAGE_DAEMON", "false"
            ).lower()
            in ("1", "true", "yes"),
            capture_on_failure=_capture_mode(option("tap_capture", "TAP_CAPTURE", "onFailure")),
            screens=tuple(p.strip() for p in option("tap_screens", "TAP_SCREENS").split(",") if p.strip()),
            device_scope=_device_scope(option("tap_device_scope", "TAP_DEVICE_SCOPE", "function")),
            app_deaths=_app_deaths_mode(option("tap_app_deaths", "TAP_APP_DEATHS", "fail")),
        )


def pytest_generate_tests(metafunc: pytest.Metafunc) -> None:
    if "tap_devices" not in metafunc.fixturenames:
        return
    config = TapConfig.from_pytest(metafunc.config)
    if config.execution != "matrix":
        return
    roles, _ = _declared(metafunc.definition)
    if len(roles) != 1:
        raise pytest.UsageError(
            f"{metafunc.definition.nodeid}: matrix execution supports one role; "
            "use distribute for multi-role tests"
        )
    metafunc.parametrize(
        "_tap_matrix_serial", config.serials, indirect=True,
        ids=[f"{roles[0]}={serial}" for serial in config.serials],
    )


@pytest.fixture
def _tap_matrix_serial(request: pytest.FixtureRequest) -> str | None:
    return getattr(request, "param", None)


_DEVICE_SCOPES = ("function", "class", "module", "session")


def _device_scope(value: str) -> str:
    """``tap_device_scope``: one of ``_DEVICE_SCOPES`` (case-insensitive)."""
    scope = value.strip().lower()
    if scope not in _DEVICE_SCOPES:
        raise pytest.UsageError(f"tap_device_scope must be one of {list(_DEVICE_SCOPES)}, was {value!r}")
    return scope


def _scope_key(item: pytest.Item, scope: str) -> str | None:
    """Which tests share devices under ``scope``: None for none (``function``, or ``class`` for a
    test outside a class)."""
    if scope == "session":
        return "session"
    if scope == "module":
        return str(item.path)
    if scope == "class" and getattr(item, "cls", None) is not None:
        return f"{item.path}::{item.cls.__qualname__}"  # type: ignore[attr-defined]
    return None


@dataclass
class _Held:
    """Devices kept across the tests of one scope (``tap_device_scope``)."""

    scope: str
    key: str
    roles: list[str]
    devices: dict[str, Device]
    criteria: dict[str, DeviceCriteria] = field(default_factory=dict)


_HELD = pytest.StashKey[_Held | None]()


def _detach_all(devices: dict[str, Device]) -> list[Exception]:
    errors: list[Exception] = []
    for device in devices.values():
        try:
            quarantine = device.detach()
            if quarantine:
                errors.append(
                    DeviceQuarantinedError(device.serial, f"{device.serial} quarantined: {quarantine}")
                )
        except Exception as error:  # noqa: BLE001
            errors.append(error)
    return errors


def _reusable(
    config: pytest.Config,
    key: str | None,
    roles: list[str],
    criteria: dict[str, DeviceCriteria] | None = None,
    serial: str | None = None,
) -> dict[str, Device] | None:
    """The held devices when they belong to ``key``, serve ``roles`` and all still answer
    (``info()``, a few ms); otherwise None, after detaching whatever was held. A detach failure of
    a device that already stopped working is dropped: the attach that follows reports the
    device's state (quarantined, offline) itself. One of devices this test has no use for is
    raised: the attach may pick another device, and nothing else would report it."""
    held = config.stash.get(_HELD, None)
    if held is None:
        return None
    broken = False
    if (
        held.key == key and held.roles == roles and held.criteria == (criteria or {})
        and (serial is None or all(device.serial == serial for device in held.devices.values()))
    ):
        try:
            for device in held.devices.values():
                device.info()
            return held.devices
        except Exception:  # noqa: BLE001 - a broken session is replaced, not reported here
            broken = True
    config.stash[_HELD] = None
    errors = _detach_all(held.devices)
    if errors and not broken:
        raise errors[0]
    return None


@pytest.hookimpl(trylast=True)
def pytest_runtest_teardown(item: pytest.Item, nextitem: pytest.Item | None) -> None:
    """Ends a ``tap_device_scope``: after the last test of the scope, detach the held devices."""
    held = item.config.stash.get(_HELD, None)
    if held is None:
        return
    if nextitem is not None and _scope_key(nextitem, held.scope) == held.key:
        return
    item.config.stash[_HELD] = None
    errors = _detach_all(held.devices)
    if errors:
        raise errors[0]


def _app_deaths_mode(value: str) -> bool:
    """``tap_app_deaths``: True for ``fail``, False for ``off`` (case-insensitive)."""
    modes = {"fail": True, "off": False}
    try:
        return modes[value.strip().lower()]
    except KeyError:
        raise pytest.UsageError(f"tap_app_deaths must be one of ['fail', 'off'], was {value!r}") from None


def _death_marks(devices: dict[str, Device]) -> dict[str, int]:
    """Each device's latest death sequence before the test; a device that cannot answer is left out."""
    marks: dict[str, int] = {}
    for role, device in devices.items():
        with contextlib.suppress(Exception):
            marks[role] = device.death_sequence()
    return marks


def _app_death_failure(
    devices: dict[str, Device], marks: dict[str, int], failure: BaseException | None
) -> AppDiedError | None:
    """The end-of-test check: the ``AppDiedError`` to raise (chained to the test's own
    ``failure``) when a device's watched app died with no client taking the death, else None.
    Each device first waits until 0.3 s after its latest input, since Android logs a crash shortly
    after it. A skip, an xfail and an interrupt are never replaced; a device that cannot answer is
    left out."""
    if isinstance(failure, (pytest.skip.Exception, pytest.xfail.Exception, KeyboardInterrupt, SystemExit)):
        return None
    if not marks:
        return None
    deaths = []
    for role, mark in marks.items():
        with contextlib.suppress(Exception):
            deaths += devices[role].take_unhandled_deaths(mark)
    if not deaths:
        return None
    return AppDiedError(sorted(deaths, key=lambda d: d.at), failure)


@pytest.hookimpl(wrapper=True)
def pytest_runtest_call(item: pytest.Item):
    """Runs the end-of-test app death check after the test body (``tap_app_deaths``), from the
    marks the device fixture took when it attached the devices."""
    state = item.stash.get(_STATE, None)
    marks = state.death_marks if state is not None else None
    if state is None or marks is None:
        return (yield)
    try:
        result = yield
    except BaseException as failure:
        died = _app_death_failure(state.devices, marks, failure)
        if died is None:
            raise
        raise died from failure
    died = _app_death_failure(state.devices, marks, None)
    if died is not None:
        raise died
    return result


def _capture_mode(value: str) -> bool:
    """``tap_capture``: True for ``onFailure``, False for ``off`` (case-insensitive)."""
    modes = {"onfailure": True, "off": False}
    try:
        return modes[value.strip().lower()]
    except KeyError:
        raise pytest.UsageError(f"tap_capture must be one of ['onFailure', 'off'], was {value!r}") from None


@dataclass
class TestDevices:
    devices: dict[str, Device]
    serials: list[str]
    failure: BaseException | None = None
    reports: dict[str, pytest.TestReport] = field(default_factory=dict)
    # Each role's death sequence when the devices were attached; None when the check is off.
    death_marks: dict[str, int] | None = None
    capture: bool = True
    evidence: dict[str, str] = field(default_factory=dict)
    """Serial → evidence id of the failure (``_note_evidence``)."""


# The attached devices of the running test, shared by the fixture and the report hook.
_STATE = pytest.StashKey[TestDevices]()
_RUN = pytest.StashKey[RunRecords]()
_RUN_DISABLED = pytest.StashKey[bool]()
_RUN_KEY = pytest.StashKey[str]()
_OUTCOMES = pytest.StashKey[list[str]]()
_ATTEMPT_FINISHED = pytest.StashKey[bool]()
_ERROR_TYPE = pytest.StashKey[str | None]()
_RUN_FILE = pytest.StashKey["_RunFile | None"]()
# The file that is not written yet. The last test's is written before the client closes.
_UNSAVED = pytest.StashKey["_RunFile | None"]()
# pytest-xdist controller: whether its `tap start` created the daemon its workers share.
_MANAGED = pytest.StashKey[bool]()


def _report_mode(value: str) -> bool:
    if value.strip().lower() not in ("on", "off"):
        raise pytest.UsageError("tap_report must be on or off")
    return value.strip().lower() == "on"


def _record(config: pytest.Config, action) -> None:
    # Reporting never replaces the real test result, even with warnings treated as errors.
    try:
        action()
    except Exception as error:
        if not config.stash.get(_RUN_DISABLED, False):
            print(f"Tap run records incomplete: {type(error).__name__}", file=sys.stderr)
        config.stash[_RUN_DISABLED] = True
        records = config.stash.get(_RUN, None)
        if records is not None:
            records.mark_incomplete()


@pytest.hookimpl(hookwrapper=True, tryfirst=True)
def pytest_runtest_protocol(item: pytest.Item, nextitem: pytest.Item | None):
    if any(name in getattr(item, "fixturenames", ()) for name in ("tap_device", "tap_devices", "tap_connection", "tap_client")):
        config = TapConfig.from_pytest(item.config)
        if config.report and not item.config.stash.get(_RUN_DISABLED, False):
            def start() -> None:
                if _RUN not in item.config.stash:
                    item.config.stash[_RUN] = RunRecords(config.artifacts)
                item.stash[_RUN_KEY] = item.config.stash[_RUN].start_test(item.nodeid)
                item.stash[_OUTCOMES] = []
                item.stash[_ATTEMPT_FINISHED] = False
                item.stash[_ERROR_TYPE] = None
            _record(item.config, start)
    yield
    _finish_attempt(item, incomplete=True)


@pytest.hookimpl(tryfirst=True)
def pytest_runtest_setup(item: pytest.Item) -> None:
    # Retry plugins may loop runtestprotocol internally without repeating the outer hook.
    if item.stash.get(_ATTEMPT_FINISHED, False):
        def start() -> None:
            item.stash[_RUN_KEY] = item.config.stash[_RUN].start_test(item.nodeid)
            item.stash[_OUTCOMES] = []
            item.stash[_ATTEMPT_FINISHED] = False
            item.stash[_ERROR_TYPE] = None
        _record(item.config, start)


@dataclass
class _RunFile:
    """The file of one test, from the moment the test has its devices until the file is written."""

    client: TapClient
    root: SourceRoot
    item: pytest.Item
    only_failed: bool
    test_attempt_id: str | None = None
    outcomes: list[str] = field(default_factory=list)
    failure: test_pb2.TestFailure | None = None
    failure_text: list[str] = field(default_factory=list)
    policies: list[tuple[Device, EvidencePolicy]] = field(default_factory=list)
    """The devices whose screens are kept for it, and what they kept before."""

    after: Callable[[], None] | None = None
    """Closes the client, and stops the server this run started, once this last file is written."""

    def finish(self) -> None:
        after, self.after = self.after, None
        try:
            if after is not None:
                after()
        except Exception as error:  # noqa: BLE001 - every test has its result by now
            print(f"Tap could not end the run: {error}", file=sys.stderr)

    def begin(self, devices: Iterable[Device]) -> None:
        """From here on the server keeps the screen around every input and after every wait."""
        self.root.seen.clear()
        for device in devices:
            before = device.evidence_policy or EvidencePolicy()
            device.set_evidence_policy(replace(before, before_input=True, after_wait=True))
            self.policies.append((device, before))

    def end(self) -> None:
        """Switching it off keeps the last screen of each device, and waits until the history has it."""
        while self.policies:
            device, before = self.policies.pop()
            try:
                device.set_evidence_policy(replace(before, before_input=False, after_wait=False))
                if before.before_input or before.after_wait:
                    device.set_evidence_policy(before)
            except Exception:
                self.end()  # A lost device must not leave the others recording.
                raise

    def failed(self, error: BaseException | None, text: str) -> None:
        self.outcomes.append("failed")
        text = text.encode("utf-8", "replace").decode()
        if error is not None and self.failure is None:
            self.failure = _failure(error, self.root)
        if text:
            self.failure_text.append(text)

    def save(self) -> None:
        """Asks the server for the file and writes it next to the test's other artifacts."""
        outcome = "failed" if "failed" in self.outcomes else "skipped" if "skipped" in self.outcomes else "passed"
        if self.test_attempt_id is None or (self.only_failed and outcome != "failed"):
            return
        places = [*(self.failure.source if self.failure else ()), *self.root.seen.values()]
        file, line, _ = self.item.location
        if line is not None:
            places.insert(0, event_log_pb2.SourceLocation(file=file.replace(os.sep, "/"), line=line + 1))
        texts = {name: text for name in {at.file for at in places} if (text := self.root.text(name)) is not None}
        parts = self.client._tests.SaveTest(
            test_pb2.SaveTestRequest(
                test_attempt_id=self.test_attempt_id,
                outcome=test_pb2.TestOutcome.Value(f"TEST_OUTCOME_{outcome.upper()}"),
                failure=self.failure, failure_text="\n\n".join(self.failure_text), sources=excerpts(texts, places),
            ),
            timeout=_SAVE_TIMEOUT,
        )
        data = b"".join(part.html for part in parts)
        name = file_name(self.item.name)
        key = self.item.stash.get(_RUN_KEY, None)
        if key is not None:
            self.item.config.stash[_RUN].artifact(key, "run", data, "html", "text/html", name=name)
        else:
            directory = _legacy_directory(TapConfig.from_pytest(self.item.config), self.item)
            directory.mkdir(parents=True, exist_ok=True)
            (directory / name).write_bytes(data)


def _run_file(item: pytest.Item, action: Callable[[_RunFile], None]) -> None:
    """``action`` on the test's file, if it gets one. What fails is noted and never fails the test."""
    run_file = item.stash.get(_RUN_FILE, None)
    if run_file is None:
        return
    try:
        action(run_file)
    except Exception as error:  # noqa: BLE001
        print(f"Tap could not save {item.nodeid} as a file: {type(error).__name__}", file=sys.stderr)
        if (key := item.stash.get(_RUN_KEY, None)) is not None:
            _record(item.config, lambda error=error: item.config.stash[_RUN].error(key, "run", error))


def _save_run_file(item: pytest.Item) -> None:
    _run_file(item, _RunFile.save)
    if (run_file := item.stash.get(_RUN_FILE, None)) is not None:
        item.stash[_RUN_FILE] = None
        item.config.stash[_UNSAVED] = None
        run_file.finish()


def _finish_attempt(item: pytest.Item, incomplete: bool = False) -> None:
    key = item.stash.get(_RUN_KEY, None)
    if key is not None and not item.stash.get(_ATTEMPT_FINISHED, False):
        outcomes = item.stash.get(_OUTCOMES, [])
        status = "incomplete" if incomplete else "failed" if "failed" in outcomes else "skipped" if "skipped" in outcomes else "passed" if "passed" in outcomes else "incomplete"
        _record(item.config, lambda: item.config.stash[_RUN].finish_test(key, status, item.stash.get(_ERROR_TYPE, None)))
        item.stash[_ATTEMPT_FINISHED] = True


@pytest.hookimpl(trylast=True)  # after pytest-xdist has ended its workers
def pytest_sessionfinish(session: pytest.Session, exitstatus: int) -> None:
    # Only a run that was interrupted in its last cleanup still has one.
    if (run_file := session.config.stash.get(_UNSAVED, None)) is not None:
        session.config.stash[_UNSAVED] = None
        run_file.finish()
    records = session.config.stash.get(_RUN, None)
    if records is not None:
        status = "passed" if exitstatus == 0 else "interrupted" if exitstatus == 2 else "failed"
        _record(session.config, lambda: records.finish(status))
    if session.config.stash.get(_MANAGED, False):
        session.config.stash[_MANAGED] = False
        stop_daemon()


def pytest_terminal_summary(terminalreporter, exitstatus: int, config: pytest.Config) -> None:
    records = config.stash.get(_RUN, None)
    if records is not None:
        terminalreporter.write_line(f"Tap run: {records.directory}")


@pytest.fixture(scope="session")
def tap_config(pytestconfig: pytest.Config) -> TapConfig:
    """The plugin's [TapConfig][tap_e2e.pytest_plugin.TapConfig] for the session."""
    return TapConfig.from_pytest(pytestconfig)


@pytest.fixture(scope="session")
def tap_client(tap_config: TapConfig, pytestconfig: pytest.Config) -> Generator[TapClient, None, None]:
    """The server channel. With ``tap_manage_daemon`` the daemon is started here and, if
    that start created it, stopped after the session; one already running is left alone. Under
    pytest-xdist the controller does this once, around all workers."""
    started = False
    client: TapClient | None = None

    def close() -> None:
        try:
            if client is not None:
                client.close()
        finally:
            if started:
                stop_daemon()

    client = TapClient.create(tap_config.server) if tap_config.server else None
    if client is None:
        # Under pytest-xdist the workers share the daemon, so their controller manages it.
        if tap_config.manage_daemon and not hasattr(pytestconfig, "workerinput"):
            started = start_daemon().started
    try:
        if client is None:
            client = TapClient.create()
        yield client
    finally:
        # The last test's cleanup is still running: its file is written, with how that went, after it.
        if (run_file := pytestconfig.stash.get(_UNSAVED, None)) is not None:
            run_file.after = close
        else:
            close()


@pytest.hookimpl(optionalhook=True)
def pytest_configure_node(node: Any) -> None:
    """pytest-xdist, on the controller before each worker starts."""
    config = node.config
    if _MANAGED in config.stash:
        return
    tap_config = TapConfig.from_pytest(config)
    if tap_config.manage_daemon and not tap_config.server:
        config.stash[_MANAGED] = start_daemon().started


@pytest.fixture(scope="session")
def tap_connection(
    tap_client: TapClient, request: pytest.FixtureRequest
) -> Generator[TapConnection, None, None]:
    """One ``TapConnection`` per pytest session (observing from the start); the server tears
    everything down if this process dies."""
    # The server's event log then names the lines of the project behind each call.
    tap_client._headers.source_root = SourceRoot(request.config.rootpath)
    connection = tap_client.connect(
        f"pytest {os.getpid()} {request.config.rootpath.name}"
    )
    try:
        yield connection
    finally:
        # Session fixtures close before the trylast teardown hook on the final item.
        # Release scoped attachments while their connection/channel is still alive.
        held = request.config.stash.get(_HELD, None)
        request.config.stash[_HELD] = None
        try:
            errors = _detach_all(held.devices) if held is not None else []
            if errors:
                raise errors[0]
        finally:
            connection.close()


@dataclass(frozen=True)
class DeviceCriteria:
    """Which devices may play a role (``@pytest.mark.tap_devices(left={...})``). Every field
    that is set must hold; a device whose properties the server could not read matches only
    the empty criteria."""

    min_api: int | None = None
    max_api: int | None = None
    emulator: bool | None = None
    manufacturer: str | None = None
    model_contains: str | None = None

    def matches(self, entry: DeviceEntry | None) -> bool:
        """Whether the device ``entry`` describes may play the role."""
        if self == DeviceCriteria():
            return True
        props = entry.properties if entry else None
        if props is None:
            return False
        return (
            (self.min_api is None or props.api_level >= self.min_api)
            and (self.max_api is None or props.api_level <= self.max_api)
            and (self.emulator is None or props.emulator == self.emulator)
            and (self.manufacturer is None or props.manufacturer.lower() == self.manufacturer.lower())
            and (self.model_contains is None or self.model_contains.lower() in props.model.lower())
        )

    def __str__(self) -> str:
        return ", ".join(f"{name}={value!r}" for name, value in vars(self).items() if value is not None)


_CRITERIA_TYPES: dict[str, type] = {
    "min_api": int,
    "max_api": int,
    "emulator": bool,
    "manufacturer": str,
    "model_contains": str,
}


def _criteria(role: str, value: object) -> DeviceCriteria:
    """``role={...}`` of a ``tap_devices`` marker as ``DeviceCriteria``; a usage error otherwise."""
    if not isinstance(value, dict):
        raise pytest.UsageError(f"tap_devices({role}=...) takes a dict of criteria, got {value!r}")
    for name, given in value.items():
        expected = _CRITERIA_TYPES.get(name)
        if expected is None:
            raise pytest.UsageError(
                f"tap_devices({role}=...): unknown criterion {name!r}; use {sorted(_CRITERIA_TYPES)}"
            )
        # bool is an int: min_api=True is a mistake, emulator=1 too.
        if not isinstance(given, expected) or (expected is int and isinstance(given, bool)):
            raise pytest.UsageError(f"tap_devices({role}=...): {name} must be {expected.__name__}, got {given!r}")
    return DeviceCriteria(**value)


def _declared(item: pytest.Item) -> tuple[list[str], dict[str, DeviceCriteria]]:
    """The roles a test declares, positional ones first, and the criteria of those given as
    keywords."""
    marker = item.get_closest_marker("tap_devices")
    if marker is None or not (marker.args or marker.kwargs):
        return [DEFAULT_ROLE], {}
    criteria = {role: _criteria(role, value) for role, value in marker.kwargs.items()}
    return list(dict.fromkeys([*marker.args, *criteria])), criteria


def _declared_roles(item: pytest.Item) -> list[str]:
    return _declared(item)[0]


def _choose(
    roles: list[str],
    criteria: dict[str, DeviceCriteria],
    available: list[str],
    entries: dict[str, DeviceEntry],
) -> dict[str, str] | None:
    """One distinct serial per role from ``available`` (already rotated), in its order, that
    each role's criteria accept; None when there is no such assignment. Roles with the fewest
    candidates are placed first, and placements are undone when a later role is left without
    a device."""
    candidates = {
        role: [s for s in available if criteria.get(role, DeviceCriteria()).matches(entries.get(s))]
        for role in roles
    }
    order = sorted(roles, key=lambda role: len(candidates[role]))
    chosen: dict[str, str] = {}

    def place(index: int) -> bool:
        if index == len(order):
            return True
        role = order[index]
        for serial in candidates[role]:
            if serial not in chosen.values():
                chosen[role] = serial
                if place(index + 1):
                    return True
                del chosen[role]
        return False

    return {role: chosen[role] for role in roles} if place(0) else None


def _describe(serial: str, entry: DeviceEntry | None) -> str:
    props = entry.properties if entry else None
    if props is None:
        return f"{serial} (properties unknown)"
    kind = "emulator" if props.emulator else f"{props.manufacturer} {props.model}"
    return f"{serial} (API {props.api_level}, {kind})"


def _rotate(serials: list[str], start: int) -> list[str]:
    """``serials`` starting at index ``start`` (modulo the length), wrapping around."""
    if not serials:
        return serials
    offset = start % len(serials)
    return serials[offset:] + serials[:offset]


def _spread(groups: Iterable[list[str]], start: int) -> list[str]:
    """The serials of ``groups``, each group rotated by ``start`` but never ahead of the group
    before it: a free device goes before a held or a quarantined one for every test."""
    return [serial for group in groups for serial in _rotate(group, start)]


def _attach_options(config: TapConfig) -> dict[str, EvidencePolicy]:
    """``tap_capture=off`` means the devices capture no failure either; ``tap_screens`` keeps the inputs' screens."""
    if config.capture_on_failure and not config.screens:
        return {}
    return {
        "evidence": EvidencePolicy(
            on_failure=None if config.capture_on_failure else False,
            before_input=True if config.screens else None,
            packages=config.screens or None,
        )
    }


def _attach_single(
    connection: TapConnection, config: TapConfig, candidates: list[str]
) -> Device:
    """Attaches the first of ``candidates`` that is free right now, trying the next when one is
    busy or quarantined; when none is free, waits for the first busy one (up to
    ``tap_acquire_timeout``). Fails with ``DeviceQuarantinedError`` when all are quarantined."""
    busy = candidates[0]
    if len(candidates) > 1:
        waiting: list[str] = []
        quarantined: DeviceQuarantinedError | None = None
        for serial in candidates:
            try:
                return connection.attach_device(serial, **_attach_options(config))
            except DeviceBusyError:
                waiting.append(serial)  # held by another session right now: try the next device
            except DeviceQuarantinedError as error:
                quarantined = quarantined or error
        if not waiting:
            assert quarantined is not None
            raise quarantined
        busy = waiting[0]
    return connection.attach_device(
        busy, wait_for_device=config.acquire_timeout, **_attach_options(config)
    )


def _attach_all(
    connection: TapConnection, config: TapConfig, assignment: dict[str, str]
) -> dict[str, Device]:
    """Attaches devices one at a time in sorted serial order. Every process takes device locks
    in the same order, so two tests wanting the same two devices cannot deadlock; the second
    waits (up to ``tap_acquire_timeout``) for the first to finish."""
    opened: dict[str, Device] = {}
    try:
        for role, serial in sorted(assignment.items(), key=lambda item: item[1]):
            opened[role] = connection.attach_device(
                serial, wait_for_device=config.acquire_timeout, **_attach_options(config)
            )
    except BaseException:
        for device in opened.values():
            with contextlib.suppress(Exception):
                device.detach()
        raise
    return {role: opened[role] for role in assignment}


@pytest.fixture
def tap_devices(
    request: pytest.FixtureRequest,
    tap_connection: TapConnection,
    tap_config: TapConfig,
    _tap_matrix_serial: str | None,
) -> Generator[dict[str, Device], None, None]:
    """The test's devices by role, attached before the test and detached after it.

    Roles come from ``@pytest.mark.tap_devices("sender", "receiver")``; without the marker
    there is one role, ``"device"``. Each role gets a different serial, and the test is skipped
    when there are fewer devices than roles. If the test fails, failure artifacts are saved for
    every device under ``tap_artifacts/<run id>/tests/<test id>/<attempt>/``, indexed in the
    run manifest. Reporting-off keeps the legacy ``tap_artifacts/<nodeid>/`` layout.
    With ``--tap-execution=matrix``, each single-role test is parametrized over explicit
    serials at collection and attaches only its named device (no fallback).
    """
    roles, criteria = _declared(request.node)
    # Roles → serials is decided here (declaration order over a rotated device list); the
    # server only knows serials.
    groups = (
        [[_tap_matrix_serial]] if _tap_matrix_serial is not None
        else [tap_config.serials] if tap_config.serials
        else tap_connection._serials_by_use()
    )
    available = _spread(groups, 0)
    if len(roles) > len(available):
        where = (
            f"tap_serials lists {tap_config.serials}"
            if tap_config.serials
            else f"the server lists {available}"
        )
        pytest.skip(f"{request.node.name} needs {len(roles)} devices but {where}")
    key = _scope_key(request.node, tap_config.device_scope)
    reused = _reusable(request.config, key, roles, criteria, _tap_matrix_serial)
    ordered = _spread(groups, next(_ROTATION))
    if reused is not None:
        devices = reused
    elif criteria:
        devices = _attach_matching(request, tap_connection, tap_config, roles, criteria, ordered)
    elif len(roles) == 1:
        devices = {roles[0]: _attach_single(tap_connection, tap_config, ordered)}
    else:
        devices = _attach_all(tap_connection, tap_config, dict(zip(roles, ordered, strict=False)))
    if key is not None and reused is None:
        request.config.stash[_HELD] = _Held(tap_config.device_scope, key, roles, devices, criteria)
    state = TestDevices(devices, [device.serial for device in devices.values()], capture=tap_config.capture_on_failure)
    request.node.stash[_STATE] = state
    if tap_config.app_deaths and request.node.get_closest_marker("tap_allow_app_death") is None:
        state.death_marks = _death_marks(devices)
    run_key = request.node.stash.get(_RUN_KEY, None)
    if run_key is not None:
        for role, device in devices.items():
            _record(request.config, lambda role=role, device=device: request.config.stash[_RUN].device(run_key, role, device.serial, device.generation))
    _mark_logs(devices, f"test {request.node.nodeid}")
    root = tap_connection.client._headers.source_root
    if tap_config.run_file != "off" and root is not None:
        request.node.stash[_RUN_FILE] = _RunFile(tap_connection.client, root, request.node, tap_config.run_file == "failed")
        request.config.stash[_UNSAVED] = request.node.stash[_RUN_FILE]
        _run_file(request.node, lambda run_file: run_file.begin(devices.values()))
    attempt = _begin_test(tap_connection, request.node, devices)
    if (run_file := request.node.stash.get(_RUN_FILE, None)) is not None:
        run_file.test_attempt_id = attempt
    yield devices
    failed = any(report.failed for report in state.reports.values())
    skipped = any(report.skipped for report in state.reports.values())  # an xfail too
    # Deaths during the teardown of the test's other fixtures fail a passing test's teardown.
    died = None if failed or skipped or state.death_marks is None else _app_death_failure(devices, state.death_marks, None)
    outcome = "failed" if failed or died is not None else "skipped" if skipped else "passed"
    _mark_logs(devices, f"test {outcome} {request.node.nodeid}")
    if died is not None:
        _run_file(request.node, lambda run_file: run_file.failed(died, str(died)))
    _run_file(request.node, _RunFile.end)
    if attempt is not None:
        _end_test(tap_connection, request.config, attempt, outcome, died or (state.failure if failed else None))
    try:
        if failed and tap_config.capture_on_failure:
            _capture_artifacts(request.node, tap_config, state)
    finally:
        # Held devices stay for the next test of the scope; pytest_runtest_teardown ends it.
        close_errors = [] if key is not None else _detach_all(devices)
        # A cleanup failure after a passing test is a real failure: the device may be quarantined.
        if died is not None:
            raise died
        if close_errors and not failed:
            raise close_errors[0]


# A server that does not answer must not hold the test up for long.
_TEST_REPORT_TIMEOUT = 5.0
# The server reads every picture and log line of the test for its file.
_SAVE_TIMEOUT = 60.0


def _begin_test(connection: TapConnection, item: pytest.Item, devices: dict[str, Device]) -> str | None:
    """Tells the server which test has the devices, so whoever watches sees their calls as the
    test's (``TestService``). Best effort: None when it could not, and the test runs the same."""
    records = item.config.stash.get(_RUN, None)
    with contextlib.suppress(Exception):
        return connection.client._tests.BeginTest(
            test_pb2.BeginTestRequest(
                client_connection_id=connection.id,
                attached_device_ids=[device.attached_device_id for device in devices.values()],
                test=test_pb2.TestIdentity(
                    id=item.nodeid,
                    display_name=item.name,
                    project=str(item.config.rootpath),
                    run_id=records.run_id if records is not None else "",
                ),
            ),
            timeout=_TEST_REPORT_TIMEOUT,
        ).test_attempt_id
    return None


def _failure(error: BaseException, root: SourceRoot) -> test_pb2.TestFailure:
    return test_pb2.TestFailure(type=type(error).__name__, message=_message(error), source=root.raised(error))


def _message(error: BaseException) -> str:
    """``str(error)`` as a protobuf string, whatever the test's own exception class does."""
    try:
        # More than the server keeps, which hides secrets first and then cuts: a secret cut in two is not recognized.
        return str(error)[:262_144].encode("utf-8", "replace").decode()
    except Exception as broken:  # noqa: BLE001
        return f"<{type(error).__name__}.__str__ raised {type(broken).__name__}>"


def _end_test(
    connection: TapConnection, config: pytest.Config, attempt: str, outcome: str, error: BaseException | None
) -> None:
    """How the test that ``_begin_test`` announced ended, as far as its devices know: a fixture
    torn down after them can still fail it. Best effort."""
    with contextlib.suppress(Exception):
        failure = _failure(error, SourceRoot(config.rootpath)) if error is not None else None
        connection.client._tests.EndTest(
            test_pb2.EndTestRequest(
                client_connection_id=connection.id,
                test_attempt_id=attempt,
                outcome=test_pb2.TestOutcome.Value(f"TEST_OUTCOME_{outcome.upper()}"),
                failure=failure,
            ),
            timeout=_TEST_REPORT_TIMEOUT,
        )


def _attach_matching(
    request: pytest.FixtureRequest,
    connection: TapConnection,
    config: TapConfig,
    roles: list[str],
    criteria: dict[str, DeviceCriteria],
    available: list[str],
) -> dict[str, Device]:
    """Attaches devices for roles with criteria: a single role moves past busy matching
    devices as usual; several roles get one matching assignment, attached in serial order.
    Skips the test when no available device (or no combination of them) fits."""
    entries = {entry.serial: entry for entry in connection.client.devices()}
    if len(roles) == 1:
        role = roles[0]
        matching = [s for s in available if criteria[role].matches(entries.get(s))]
        if matching:
            return {role: _attach_single(connection, config, matching)}
        assignment = None
    else:
        assignment = _choose(roles, criteria, available, entries)
        if assignment is not None:
            return _attach_all(connection, config, assignment)
    wanted = "; ".join(f"{role}: {criteria[role]}" for role in roles if role in criteria)
    listed = ", ".join(_describe(s, entries.get(s)) for s in available)
    raise pytest.skip.Exception(f"{request.node.name} needs {wanted}; no fit among {listed}")


def _mark_logs(devices: dict[str, Device], name: str) -> None:
    """Writes ``name`` into each device's log (``Device.logs.mark``), so a reader of the log
    sees where a test begins and ends. Best effort: a test never fails over a marker (the log
    capture may be off, the device gone)."""
    name = "".join(" " if not ch.isprintable() else ch for ch in name)[:200]
    for device in devices.values():
        with contextlib.suppress(Exception):
            device.logs.mark(name, timeout=5.0)


@pytest.fixture
def tap_device(tap_devices: dict[str, Device]) -> Device:
    """The test's single device: ``tap_devices["device"]``."""
    if DEFAULT_ROLE not in tap_devices:
        pytest.fail(
            f"tap_device needs role '{DEFAULT_ROLE}' but the test declared {list(tap_devices)}",
            pytrace=False,
        )
    return tap_devices[DEFAULT_ROLE]


@pytest.hookimpl(hookwrapper=True, tryfirst=True)
def pytest_runtest_makereport(item: pytest.Item, call: pytest.CallInfo):
    outcome = yield
    report = outcome.get_result()
    if (run_file := item.stash.get(_RUN_FILE, None)) is not None:
        # An app's death at the end is known already, from the devices.
        # A test that passed against its strict xfail fails without an exception.
        error = call.excinfo.value if call.excinfo is not None else None
        if report.failed and not (call.when == "teardown" and isinstance(error, AppDiedError)):
            _run_file(item, lambda file: file.failed(error, report.longreprtext))
        elif not report.failed:
            run_file.outcomes.append(report.outcome)
        if call.when == "teardown":
            _save_run_file(item)
    if _OUTCOMES in item.stash:
        item.stash[_OUTCOMES].append(report.outcome)
        if report.failed and call.excinfo is not None and item.stash.get(_ERROR_TYPE, None) is None:
            item.stash[_ERROR_TYPE] = type(call.excinfo.value).__name__
        if call.when == "teardown":
            _finish_attempt(item)
    state = item.stash.get(_STATE, None)
    identities = {role: device.serial for role, device in state.devices.items()} if state else {}
    callspec = getattr(item, "callspec", None)
    serial = callspec.params.get("_tap_matrix_serial") if callspec is not None else None
    if serial is not None and not identities:
        roles, _ = _declared(item)
        identities = {roles[0]: serial}
    for role, identity in identities.items():
        report.user_properties.append((f"tap.device.{role}", identity))
    if report.failed and identities:
        report.sections.append((
            "Tap devices", "\n".join(f"{role}: {identity}" for role, identity in identities.items())
        ))
    if state is not None and call.when in ("setup", "call"):
        state.reports[call.when] = report
        if report.failed and call.excinfo is not None:
            state.failure = call.excinfo.value
            if state.capture:
                _note_evidence(state)


def _note_evidence(state: TestDevices) -> None:
    """The evidence of a failure, one id per device: what the failing command carries, and for the
    other devices (every one of them when the test's own assertion failed) the screen now, before
    any fixture is torn down. Only asks: ``_capture_artifacts`` reads it."""
    state.evidence.clear()
    for error in _chain(state.failure):
        evidence_id, serial = getattr(error, "evidence_id", None), getattr(error, "serial", None)
        if isinstance(evidence_id, str) and isinstance(serial, str):
            state.evidence.setdefault(serial, evidence_id)
    for device in state.devices.values():
        if device.serial not in state.evidence:
            with contextlib.suppress(Exception):
                state.evidence[device.serial] = device.capture_evidence()


def _capture_artifacts(
    item: pytest.Item, config: TapConfig, state: TestDevices
) -> None:
    """``failure.txt`` with the traceback, then ``Device.capture()`` of every device in parallel,
    saved as ``<role>-<serial>.<part>.<ext>``. Never masks the test failure: a part or file that
    cannot be produced is simply missing."""
    key = item.stash.get(_RUN_KEY, None)
    if key is not None:
        _capture_run_artifacts(item, state, item.config.stash[_RUN], key)
        return
    directory = _legacy_directory(config, item)
    directory.mkdir(parents=True, exist_ok=True)
    if state.failure is not None:
        _capture(
            directory / "failure.txt",
            lambda: "".join(traceback.format_exception(state.failure)).encode("utf-8", "replace"),
        )
    if not state.devices:
        return
    with concurrent.futures.ThreadPoolExecutor(
        max_workers=len(state.devices), thread_name_prefix="tap-artifacts"
    ) as pool:
        for role, device in state.devices.items():
            pool.submit(_capture_device, directory, role, device, state.evidence.get(device.serial))


def _legacy_directory(config: TapConfig, item: pytest.Item) -> pathlib.Path:
    """Where a test's artifacts go with ``tap_report=off``."""
    return config.artifacts / re.sub(r"[^A-Za-z0-9._-]", "_", item.nodeid)


def _capture_run_artifacts(item: pytest.Item, state: TestDevices, records: RunRecords, key: str) -> None:
    if state.failure is not None:
        _record(item.config, lambda: records.artifact(
            key, "failure", "".join(traceback.format_exception(state.failure)).encode("utf-8", "replace"), "txt", "text/plain"
        ))

    def capture(role: str, device: Device) -> None:
        identity = {"role": role, "serial": device.serial, "generation": device.generation}
        if (evidence_id := state.evidence.get(device.serial)) is not None:
            try:
                evidence = device.evidence(evidence_id)
                records.artifact(key, "evidence", evidence.bytes, evidence.extension, evidence.media_type, **identity)
                if (image := evidence.image) is not None:
                    records.artifact(key, "evidence-image", image.bytes, image.extension, image.media_type, **identity)
            except Exception as error:
                _record(item.config, lambda error=error: records.error(key, "evidence", error, **identity))
        try:
            captured = device.capture()
        except Exception as error:
            _record(item.config, lambda: records.error(key, "capture", error, **identity))
            return
        for part, error in captured.failures.items():
            _record(item.config, lambda part=part, error=error: records.error(key, part, error, **identity))
        for part, artifact in captured.artifacts.items():
            try:
                records.artifact(key, part, artifact.bytes, artifact.extension, artifact.media_type, **identity)
            except Exception as error:
                _record(item.config, lambda: records.error(key, part, error, **identity))

    if state.devices:
        with concurrent.futures.ThreadPoolExecutor(max_workers=len(state.devices), thread_name_prefix="tap-artifacts") as pool:
            futures = [pool.submit(capture, role, device) for role, device in state.devices.items()]
            for future in futures:
                _record(item.config, future.result)


def _capture_device(directory: pathlib.Path, role: str, device: Device, evidence_id: str | None) -> None:
    if evidence_id is not None:
        with contextlib.suppress(Exception):
            device.evidence(evidence_id).save_to(directory, f"{role}-{device.serial}")
    with contextlib.suppress(Exception):
        device.capture().save_to(directory, f"{role}-{device.serial}")


def _capture(path: pathlib.Path, produce) -> None:
    # Artifact capture must never mask the test failure or block cleanup.
    with contextlib.suppress(Exception):
        path.write_bytes(produce())
