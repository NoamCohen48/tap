"""App lifecycle, executed by the server (ADB + verified process identity)."""
# pyright: reportAttributeAccessIssue=false

from __future__ import annotations

import dataclasses
import os
from collections.abc import Iterator, Mapping, Sequence
from contextlib import contextmanager
from typing import TYPE_CHECKING, Literal

from . import _gen as pb
from . import _deaths, _proto
from ._deaths import AllowedDeaths, DeathGuard, ExpectedDeath
from .app_data import AppData
from .client import mapped_errors
from .evidence import AppVersion
from .models import AppDeath, AppDeathKind, AppProcess, Long, MatchMode, Notification, StabilitySignal, Toast
from .performance import AppProfileRun, HeapDump, LaunchReport, LaunchReportKind, LaunchTiming, PerformanceRun
from .element import Element, ElementWait
from .elements import Elements
from .selectors import Selector

# Size of each streamed ``InstallRequest.chunk``.
INSTALL_CHUNK_BYTES = 1 << 20

# Same deadline slack as Device commands (see device.RPC_DEADLINE_SLACK).
RPC_DEADLINE_SLACK = 60.0

if TYPE_CHECKING:
    from .device import Device


class App:
    """One app on a device: its elements, its lifecycle and the waits on it. Obtain with
    ``device.app(package_name)``, which performs no I/O.

    ``element``, ``elements`` and ``wait`` add the package as a selector predicate, so only this app's
    nodes match (in any of its windows); ``device.screen`` matches anywhere. Lifecycle calls are
    executed by the server over ADB and verified against a postcondition; failures are
    ``AppLifecycleError``.

    Example::

        app = device.app("com.example.shop")
        app.cold_launch()
        app.element(res("search")).set_text("socks")
        app.wait(text("3 results")).visible()

    Timeouts left as None use the device's client-side defaults (``Timeouts``) where the call
    has one, else the server's default.
    """

    def __init__(self, device: Device, package_name: str):
        self.device: Device = device
        """The device the app runs on."""
        self.package_name: str = package_name
        """The app's package name."""
        self._apps = device.client.apps
        self.data = AppData(self)
        """Debuggable-app private files/SQLite bundles; no implicit stop or relaunch."""

    def element(self, selector: Selector) -> Element:
        """A lazy element: ``selector`` restricted to this package's nodes. Nothing is looked
        up until an action or query runs."""
        return Element(self.device, selector._in_package(self.package_name))

    def elements(self, selector: Selector) -> Elements:
        """A lazy read-only collection restricted to this package's nodes.

        ``snapshots()`` / ``texts()`` each read all exposed matches in one device command;
        no lookup until a read runs. ``first()`` / ``at()`` are not accepted.
        """
        return Elements(self.device, selector._in_package(self.package_name))

    def wait(self, selector: Selector, timeout: float | None = None) -> ElementWait:
        """A wait on ``selector`` restricted to this package's nodes; ``timeout`` (seconds)
        defaults to ``device.timeouts.wait``."""
        return ElementWait(
            self.device,
            selector._in_package(self.package_name),
            self.device.timeouts.wait if timeout is None else timeout,
        )

    def deaths(self, after: int = 0) -> list[AppDeath]:
        """This app's crashes and ANRs since the attachment opened (``Device.app_deaths``),
        after ``after``."""
        return _deaths.list_deaths(self.device, after, self.package_name)[0]

    def guard(self) -> DeathGuard:
        """``Device.guard()`` for this app only: another app's death neither raises nor is
        taken."""
        return DeathGuard(self.device, self.package_name)

    def allow_deaths(self) -> AllowedDeaths:
        """``Device.allow_deaths()`` for this app only: another app's death still fails the test."""
        return AllowedDeaths(self.device, self.package_name)

    def expect_death(self, kind: AppDeathKind | None = None, timeout: float | None = None) -> ExpectedDeath:
        """A block that should make this app crash or stop responding (``Device.expect_death``);
        for crash-recovery and process-death tests::

            with app.expect_death() as expected:
                app.element(desc("crash")).tap()
            assert expected.death.exception_class == "java.lang.IllegalStateException"
        """
        return ExpectedDeath(self.device, self.package_name, kind, self.device.timeouts.wait if timeout is None else timeout)

    def _target(self) -> pb.AppTarget:
        return pb.AppTarget(
            client_connection_id=self.device.owner_connection.id,
            attached_device_id=self.device.attached_device_id,
            package_name=self.package_name,
        )

    @staticmethod
    def _ms(seconds: float) -> int:
        return int(seconds * 1000)

    @staticmethod
    def _or(value: float | None, default: float) -> float:
        return default if value is None else value

    def _call(self, method, request, timeout: float | None):
        self.device._ensure_usable(f"app {self.package_name}")
        if timeout is None:
            timeout = self.device.timeouts.lifecycle
        with mapped_errors(self.device.serial):
            return method(request, timeout=timeout + RPC_DEADLINE_SLACK)

    def is_installed(self) -> bool:
        """Whether the package is installed."""
        request = pb.IsInstalledRequest(app=self._target())
        return self._call(self._apps.IsInstalled, request, None).installed

    def version(self) -> AppVersion | None:
        """The installed version; None when the app is not installed."""
        response = self._call(self._apps.GetVersion, pb.GetVersionRequest(app=self._target()), None)
        return AppVersion(response.version.name, response.version.code) if response.HasField("version") else None

    def install(self, apk_path: str | os.PathLike[str], timeout: float | None = None) -> None:
        """``adb install -r -t`` of the APK at ``apk_path``, verified. ``apk_path`` is a file on
        *this* machine: its bytes are streamed to the server in 1 MiB chunks, so the server may
        run elsewhere."""
        timeout = self._or(timeout, self.device.timeouts.lifecycle)
        size = os.path.getsize(apk_path)  # raises for a missing file before any RPC
        self._call(self._apps.Install, self._install_parts(apk_path, size, timeout), timeout + 120)

    def _install_parts(
        self, apk_path: str | os.PathLike[str], size: int, timeout: float
    ) -> Iterator[pb.InstallRequest]:
        yield pb.InstallRequest(
            header=pb.InstallHeader(
                app=self._target(), timeout_ms=self._ms(timeout), size_bytes=size
            )
        )
        with open(apk_path, "rb") as apk:
            while chunk := apk.read(INSTALL_CHUNK_BYTES):
                yield pb.InstallRequest(chunk=chunk)

    def uninstall(self) -> None:
        """``pm uninstall``, verified."""
        self._call(self._apps.Uninstall, pb.UninstallRequest(app=self._target()), 120)

    def force_stop(self, timeout: float | None = None) -> None:
        """``am force-stop`` plus proof that no process and no activity of the package remain."""
        timeout = self._or(timeout, self.device.timeouts.action)
        request = pb.ForceStopRequest(app=self._target(), timeout_ms=self._ms(timeout))
        self._call(self._apps.ForceStop, request, timeout)

    def clear_data(self, timeout: float | None = None) -> None:
        """``pm clear``: data, cache and runtime permissions are gone; the app is left stopped."""
        timeout = self._or(timeout, self.device.timeouts.action)
        request = pb.ClearDataRequest(app=self._target(), timeout_ms=self._ms(timeout))
        self._call(self._apps.ClearData, request, timeout)

    def grant_permission(self, permission: str) -> None:
        """``pm grant`` a runtime permission, e.g. ``android.permission.CAMERA``."""
        request = pb.GrantPermissionRequest(app=self._target(), permission=permission)
        self._call(self._apps.GrantPermission, request, None)

    def is_permission_granted(self, permission: str) -> bool:
        """Whether ``permission`` is granted to the package now, as ``dumpsys package`` lists it:
        the read-back for ``grant_permission``, ``revoke_permission``, ``clear_data`` and the
        permission dialog."""
        request = pb.IsPermissionGrantedRequest(app=self._target(), permission=permission)
        return self._call(self._apps.IsPermissionGranted, request, None).granted

    def set_locales(self, locales: Sequence[str]) -> None:
        """The app's own languages (Android's per-app language, API 33+), as BCP-47 tags in
        preference order (``"fr-FR"``, ``"en"``); an empty list makes it follow the system again.

        The server checks and canonicalizes the tags (``INVALID_ARGUMENT`` for a malformed one)
        and reads the change back. Like the device conditions, the app's languages before the
        session's first change come back on ``Device.detach()``. Below API 33: ``ServerError``
        (reason ``UNSUPPORTED_API``). Android applies it as a configuration change: the app's
        activities are recreated unless it handles the change itself.
        """
        if isinstance(locales, str):
            raise TypeError("locales is a list of tags, not a string")
        request = pb.SetLocalesRequest(app=self._target(), locales=list(locales))
        self._call(self._apps.SetLocales, request, None)

    def locales(self) -> list[str]:
        """The app's own languages now (canonical BCP-47 tags); empty when it follows the
        system. API 33+."""
        request = pb.GetLocalesRequest(app=self._target())
        return list(self._call(self._apps.GetLocales, request, None).locales)

    def revoke_permission(self, permission: str) -> None:
        """``pm revoke`` a runtime permission, proven by ``dumpsys package``. Android kills the
        app's process when one of its runtime permissions is revoked."""
        request = pb.RevokePermissionRequest(app=self._target(), permission=permission)
        self._call(self._apps.RevokePermission, request, None)

    def launch(
        self,
        activity: str | None = None,
        timeout: float | None = None,
        *,
        extras: Mapping[str, str | bool | int | float | Long] | None = None,
    ) -> LaunchTiming:
        """Starts the activity with ``am start -W`` and returns Android's timing of the launch
        once it reports the launch complete (``total_time_ms`` is the time to the first frame).
        Nothing about the UI is assumed: wait for what the test needs (``await_visible``,
        ``await_screen_stable``, an element wait).

        ``extras`` are put on the intent (``am start --es/--ez/--ei/--el/--ef``): ``str``,
        ``bool``, ``int`` (32-bit, ``getIntExtra``), ``float`` (32-bit, ``getFloatExtra``) or
        ``tap_e2e.Long(n)`` for ``getLongExtra``. Anything else raises before the call."""
        timeout = self._or(timeout, self.device.timeouts.lifecycle)
        request = pb.LaunchRequest(
            app=self._target(), timeout_ms=self._ms(timeout), extras=_proto.intent_extras(extras or {})
        )
        if activity:
            request.activity = activity
        return LaunchTiming._from_proto(self._call(self._apps.Launch, request, timeout).timing)

    def await_visible(self, timeout: float | None = None) -> None:
        """Waits on the device until this package owns the focused window. Raises
        ``WaitTimeoutError`` only when the device reports ``WAIT_TIMEOUT``; any other failure
        (driver unhealthy, transport lost, ...) is a ``CommandError``."""
        self.device._await_app_visible(self.package_name, timeout)

    def await_toast(
        self,
        text: str | None = None,
        mode: MatchMode = MatchMode.EXACT,
        *,
        ignore_case: bool = False,
        timeout: float | None = None,
    ) -> Toast:
        """``Device.await_toast`` for this package's toasts only: on Android 11+ a text toast is
        drawn by SystemUI but still reported under the app that posted it."""
        return self.device.await_toast(text, mode, ignore_case=ignore_case, package_name=self.package_name, timeout=timeout)

    def await_notification(
        self,
        title: str | None = None,
        text: str | None = None,
        mode: MatchMode = MatchMode.EXACT,
        *,
        ignore_case: bool = False,
        timeout: float | None = None,
    ) -> Notification:
        """``Device.await_notification`` for this package's notifications only."""
        return self.device.await_notification(title, text, mode, ignore_case=ignore_case, package_name=self.package_name, timeout=timeout)

    def await_screen_stable(
        self,
        stable_for: float = 0.5,
        timeout: float | None = None,
        signal: StabilitySignal = StabilitySignal.ALL,
    ) -> None:
        """Waits on the device until this package's focused window has stopped changing for
        ``stable_for`` seconds according to ``signal``: the accessibility tree
        (``StabilitySignal.TREE``), the window pixels (``StabilitySignal.PIXELS``, 0.5 %
        tolerance) or both (default). Call it explicitly after an action that starts an animation
        or transition; nothing waits for this implicitly. A screen that keeps changing times out
        with detail ``SCREEN_CHANGING``. ``await_settled`` / ``await_animation_end`` are the
        shorthands. Only a device ``WAIT_TIMEOUT`` becomes ``WaitTimeoutError``; other failures
        are ``CommandError``."""
        self.device._await_screen_stable(self.package_name, stable_for, timeout, signal)

    def await_settled(self, stable_for: float = 0.5, timeout: float | None = None) -> None:
        """Maestro's ``waitForAppToSettle``, on request only: this package's accessibility
        hierarchy has not changed for ``stable_for`` seconds. Cheap (no screenshots); misses pure
        drawing."""
        self.await_screen_stable(stable_for, timeout, StabilitySignal.TREE)

    def await_animation_end(self, stable_for: float = 0.5, timeout: float | None = None) -> None:
        """Maestro's ``waitForAnimationToEnd``, on request only: this package's window pixels
        have not changed (beyond 0.5 %) for ``stable_for`` seconds. One screenshot per 100 ms."""
        self.await_screen_stable(stable_for, timeout, StabilitySignal.PIXELS)

    def foreground(self, timeout: float | None = None) -> LaunchTiming:
        """Bring the app to the front the way the launcher does: its launcher intent with
        ``NEW_TASK | RESET_TASK_IF_NEEDED``, so a running task resumes where it was instead of
        gaining a second copy of the launcher activity, and a stopped app starts. Returns
        Android's timing once ``am start -W`` reports the launch complete; wait for the screen
        you need."""
        timeout = self._or(timeout, self.device.timeouts.lifecycle)
        request = pb.ForegroundRequest(app=self._target(), timeout_ms=self._ms(timeout))
        return LaunchTiming._from_proto(self._call(self._apps.Foreground, request, timeout).timing)

    def background(self) -> None:
        """Inject Home, as a user would; this is not a force-stop. Android may still reclaim the
        background process. Bring the task back with ``foreground``; wait for its UI explicitly."""
        self.device.press_home()

    def open_link(self, uri: str, any_app: bool = False, timeout: float | None = None) -> str | None:
        """Open ``uri`` (a deep link or app link, e.g. ``myapp://orders/42`` or
        ``https://example.com/x``) with an ``ACTION_VIEW`` intent restricted to this package, so
        no chooser or browser can take it; ``any_app=True`` lets Android resolve it like a tap on
        a link elsewhere would. Returns the activity Android reported starting
        (``package/.Activity``) when it reported one. Nothing about the screen is checked: wait
        for what the link should show."""
        timeout = self._or(timeout, self.device.timeouts.lifecycle)
        request = pb.OpenLinkRequest(app=self._target(), uri=uri, any_app=any_app, timeout_ms=self._ms(timeout))
        response = self._call(self._apps.OpenLink, request, timeout)
        return response.activity if response.HasField("activity") else None

    def cold_launch(
        self,
        activity: str | None = None,
        timeout: float | None = None,
        *,
        extras: Mapping[str, str | bool | int | float | Long] | None = None,
    ) -> AppProcess:
        """Force-stops, launches (with ``extras``, as ``launch``) and returns the verified new
        process identity, with Android's timing of the launch in ``launch_timing``."""
        timeout = self._or(timeout, self.device.timeouts.lifecycle)
        request = pb.ColdLaunchRequest(
            app=self._target(), timeout_ms=self._ms(timeout), extras=_proto.intent_extras(extras or {})
        )
        if activity:
            request.activity = activity
        response = self._call(self._apps.ColdLaunch, request, timeout)
        timing = LaunchTiming._from_proto(response.timing) if response.HasField("timing") else None
        return dataclasses.replace(_proto.app_process(response.process), launch_timing=timing)

    @contextmanager
    def capture_performance(
        self,
        *,
        frames: bool = True,
        frame_interval: float = 0.5,
        memory_interval: float | None = None,
        process_interval: float | None = None,
        max_seconds: int = 600,
    ) -> Iterator[PerformanceRun]:
        """Captures this app's performance while the ``with`` block runs
        (``Device.start_performance_capture`` with the same options); the yielded run's
        ``capture`` is set when the block ends. The capture is stopped even when the block
        raises; then the block's exception propagates and the capture is discarded::

            with app.capture_performance(memory_interval=2) as run:
                screen.element(text("Feed")).swipe("up")
            print(run.capture.frame_summary())
        """
        self.device.start_performance_capture(
            self.package_name,
            frames=frames,
            frame_interval=frame_interval,
            memory_interval=memory_interval,
            process_interval=process_interval,
            max_seconds=max_seconds,
        )
        run = PerformanceRun()
        try:
            yield run
        except BaseException:
            try:
                self.device.stop_performance_capture()
            except Exception:  # the block's failure is the one to report
                pass
            raise
        run.capture = self.device.stop_performance_capture()

    def launch_reports(self, *, since_monotonic_ns: int = 0, await_fully_drawn: float = 0) -> list[LaunchReport]:
        """The launch times Android logged for this app (logcat's activity manager lines), oldest
        first: ``Displayed`` (an activity drew its first frame, however it was started) and
        ``Fully drawn`` (the app called ``Activity.reportFullyDrawn()``). ``since_monotonic_ns``
        keeps only lines logged from that server-clock time on, such as
        ``LaunchTiming.started_monotonic_ns`` of a launch; 0 keeps all logcat still holds.
        ``await_fully_drawn`` waits up to that many seconds (at most 120) for a ``Fully drawn``
        line when there is none yet; not finding one is not an error."""
        if since_monotonic_ns < 0:
            raise ValueError("since_monotonic_ns must not be negative")
        if not 0 <= await_fully_drawn <= 120:
            raise ValueError("await_fully_drawn must be 0 to 120 seconds")
        request = pb.LaunchReportsRequest(
            app=self._target(),
            since_monotonic_ns=since_monotonic_ns,
            await_fully_drawn_ms=round(await_fully_drawn * 1000),
        )
        response = self._call(self._apps.LaunchReports, request, await_fully_drawn + self.device.timeouts.action)
        return [LaunchReport._from_proto(r) for r in response.reports]

    def await_fully_drawn(self, launch: LaunchTiming, timeout: float = 10) -> LaunchReport | None:
        """Waits up to ``timeout`` seconds for Android's ``Fully drawn`` line of the launch timed
        by ``launch`` (``AppProcess.launch_timing`` of ``launch``, ``cold_launch`` or
        ``foreground``) and returns it, or ``None`` when the app did not call
        ``reportFullyDrawn()`` in time::

            process = app.cold_launch(".MainActivity")
            drawn = app.await_fully_drawn(process.launch_timing)
        """
        reports = self.launch_reports(since_monotonic_ns=launch.started_monotonic_ns, await_fully_drawn=timeout)
        drawn = [r for r in reports if r.kind is LaunchReportKind.FULLY_DRAWN]
        return drawn[-1] if drawn else None

    def dump_heap(self, to: str | os.PathLike[str], *, collect_garbage: bool = False) -> HeapDump:
        """Dumps this app's Java heap into ``to`` (``Device.dump_heap``): Android 10+, a
        debuggable app or a debuggable device build."""
        return self.device.dump_heap(self.package_name, to, collect_garbage=collect_garbage)

    @contextmanager
    def cpu_profile(
        self,
        to: str | os.PathLike[str],
        *,
        frequency_hz: int = 1000,
        event: str = "cpu-clock",
        call_graph: Literal["dwarf", "frame_pointer", "none"] = "dwarf",
        max_seconds: int = 60,
    ) -> Iterator[AppProfileRun]:
        """Samples this app's CPU with simpleperf while the ``with`` block runs
        (``Device.cpu_profile``); a profileable or debuggable app."""
        with self.device.cpu_profile(
            self.package_name, to, frequency_hz=frequency_hz, event=event, call_graph=call_graph, max_seconds=max_seconds
        ) as run:
            yield run

    @contextmanager
    def method_trace(
        self, to: str | os.PathLike[str], *, sampling_interval_us: int = 1000, every_call: bool = False
    ) -> Iterator[AppProfileRun]:
        """Traces this app's methods while the ``with`` block runs (``Device.method_trace``); a
        profileable or debuggable app."""
        with self.device.method_trace(
            self.package_name, to, sampling_interval_us=sampling_interval_us, every_call=every_call
        ) as run:
            yield run

    def process(self, timeout: float | None = None) -> AppProcess:
        """The single current process identity; waits briefly for it to exist."""
        timeout = self._or(timeout, self.device.timeouts.action)
        request = pb.ProcessRequest(app=self._target(), timeout_ms=self._ms(timeout))
        return _proto.app_process(self._call(self._apps.Process, request, timeout).process)

    def is_running(self) -> bool:
        """Whether any process of the package is alive."""
        request = pb.IsRunningRequest(app=self._target())
        return self._call(self._apps.IsRunning, request, None).running

    def await_idle(self, timeout: float | None = None, stable_for: float = 0.2) -> None:
        """Waits until the app's own sync contract reports idle for ``stable_for`` seconds.

        Experimental: synchronization is still being designed; this may change in any release."""
        timeout = self._or(timeout, self.device.timeouts.wait)
        request = pb.AwaitIdleRequest(
            app=self._target(),
            timeout_ms=self._ms(timeout),
            stable_for_ms=self._ms(stable_for),
        )
        self._call(self._apps.AwaitIdle, request, timeout)

    def __repr__(self) -> str:
        return f"App({self.package_name} on {self.device.serial})"
