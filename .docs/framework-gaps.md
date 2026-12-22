# Framework Gaps

Last updated: 2026-11-08 (0.1.0, the first unified release)

This is the honest delta between what `.docs/android-e2e-framework-implementation-plan.md`
specifies and what the repository implements and proves on devices today. It is the
"what is still missing" companion to `.docs/phase-1-progress.md` (what is done) and
`.docs/project-architecture.md` (what exists and where). Items are grouped by plan section
and tagged with the phase the plan assigns them to. Nothing here is ticked in the progress
docs until it is implemented *and* covered by a JVM test, the device validation flow, or the
sample suite.

## What is usable now

A product team can write and run real tests today:

- `:host:daemon` (`tap serve`) — the one host process: ADB, journals, per-device locks, driver
  lifecycle, `AppLifecycle`, device list; JVM dist or native image.
- `:clients:kotlin:sdk` — `TapClient`/`TapConnection` (owned attach scope), `Device`, `App`,
  `Element`, `ElementWait` (all `suspend` over grpc-kotlin stubs), `tapScope` for scripts,
  selector DSL, typed exceptions; a gRPC client of the server.
- `:clients:kotlin:junit5` — `@TapTest`, mandatory `tapTest { ... }` bridge with per-test root
  job, `Device`/`Devices` parameter injection, named roles, roles mapped to serials and opened
  in serial order, structured `coroutineScope`/`async` fan-out with sibling cancellation,
  `DeviceBarrier` (reusable/one-shot) for simultaneous phases, failure artifacts, `tap.*`
  system-property / `TAP_*` env config.
- `clients/python` — the same API and a pytest plugin.
- `clients/agent` — `tap-agent` (experimental): CLI + MCP server for coding agents over held
  connections, screen snapshots with refs and the per-connection event log.
- `:samples:fixture-tests` — device tests (single-device journeys, ambiguity, text input,
  Compose list scrolling, app-owned idle sync, explicit screen-stability waits, lifecycle,
  opt-in device reuse, and two-device tests including sibling-cancellation without replay),
  plus a device-free JUnit discovery guard. Passes on API 29 and API 34 concurrently.

Everything below is what separates that from the production-grade framework the plan
describes.

## Driver operations (plan §11) — Phase 1 leftovers

| Gap | Impact | Notes |
|---|---|---|
| `session.shutdown` | Sessions end by closing the socket and `am force-stop` of the instrumentation. Works, but the driver never gets a graceful close and the journal cannot distinguish "host asked" from "connection died". | Small; add an operation + a driver-side clean exit. |
| `inspector.snapshot` | No JSON hierarchy with selector suggestions; `DUMP_HIERARCHY` returns raw UiAutomator XML only. | Phase 5 inspector UI depends on it; failure artifacts use the XML for now. |
| `AUT_NOT_INSTALLED` emission | A selector on an app that is not installed is `NOT_FOUND`. `AUT_CRASHED` / `AUT_ANR` are emitted by the server, not the driver (`AppDeaths`, which follows the crash log for the attachment's lifetime and keeps a record per death, `ListAppDeaths`; `AppDeathsServiceTest`, `AppDeathTest` on emulator-5554; design in `app-deaths.md`). Their limits: only watched apps count (started through the attachment or named by a selector), a death with no crash event (low-memory kill, `System.exit`) is not seen, and a hang with no input waiting is no ANR to Android, so it stays a plain timeout. | Needs a package to check against, which a selector need not name. |
| Occlusion check coverage | `OBSCURED` reads the window list, plus an open `DrawerLayout` drawer over the target's own window (`DrawerScrimTest`): any other view covering the target inside the same window (a floating bar, an in-window bottom sheet, a custom scrim) is not detected, only the default display is checked, and `set_text` / `clear_text` (accessibility actions, not touches) are not checked. | `.docs/app-and-screen.md` Limits. Same-window covering would need a hit test over the node tree. |
| Secondary-display pointer gestures | `double_tap` and `drag` inject on the default display even when their selector resolves on another display, so they can touch an unrelated view. Tap and long tap use `UiObject2` on secondary displays; a refresh failure after the mutation gate is conservatively `STALE_DURING_COMMAND`, even if no touch was sent. | Follow-up: route pointer events with the node's display id (as AndroidX `GestureController` does), validate drag endpoints are on the same display, and add secondary-display device coverage. Until then use these pointer gestures only on the default display. |
| Permission dialogs on API 26–28 and OEM builds | `wait_permission_prompt` / `choose_permission` match the permission controller's (and the older package installer's) button resource ids; proven on API 34 (emulator) and API 29 (Samsung SM-J810G), both showing the Google controller package. API 26–28 and other OEM controllers are not yet exercised on a device. | Add a device of that family to the matrix. |

## Sync SDK visibility (plan §16)

The driver manifest's `<queries>` lists only the fixture's authorities
(`io.github.noamcohen48.tap.fixture.tap-sync`, `io.github.noamcohen48.tap.fixture.fault`). On API 30+ a product
AUT's `${applicationId}.tap-sync` provider is invisible to the driver, so `App.awaitIdle`
fails with `SYNC_*` details for any app other than the fixture. Options, in order of
preference: `<queries><intent>` with a Tap-specific provider action declared by
`:device:sync-sdk`; `QUERY_ALL_PACKAGES` on the debug-only driver; or generating the driver APK per
AUT. This blocks "idling-integrated journeys" for real products and must be decided before
the CI pilot.

## Host SDK (plan §12–13) — Phase 2 deviations

Delivered 2026-09-21 (client 0.2.0, breaking): the Kotlin SDK is `suspend` throughout
(`TapClient`/`TapConnection`/`Device`/`App`/`Element`/`ElementWait` over grpc-kotlin
`CoroutineStub`s, `delay`-based polling, `tapScope` for scripts) and multi-device fan-out is
structured (`tapTest` + `coroutineScope`/`async`, `DeviceBarrier` for simultaneous phases).
Proving tests: `TapClientTest` (in-process attach lifetime/close ordering, Execute
cancellation, sibling-cancellation shape, scope enforcement), `DeviceBarrierTest`
(release/reuse/one-shot with waiting reset/cancellation), `TapTestBridgeTest`
(binding/nesting incl. child coroutines, root cancellation, accepted-`Execute` sibling
cancellation without replay, duplicate-role rejection, sorted opens, teardown preservation
incl. interrupted-`tapTest` → `AfterEach` closing every device), `ConnectionMemoTest`
(generations, reopen, shutdown-vs-connection race), and the
device fixture `MultiDeviceTest.siblingFailureCancelsWaitWithoutReplay` (failing sibling
cancels the other's in-flight wait without replaying the pre-scope mutation; the accepted-
`Execute` half is proven in-process, the prompt-cancel/no-replay half on hardware).

| Gap | Impact | Notes |
|---|---|---|
| `WaitOptions.stableFor` | Host-polled waits (`enabled`, `textEquals`, `count`, …) have `timeout` and `pollInterval` only; no "condition held for N ms". | Small. |
| Wait diagnostics | `WaitTimeoutException` carries description, serial, selector, elapsed, poll count and last observation; it does not attach a bounded hierarchy/screenshot snapshot at timeout. | The JUnit extension captures those on failure, so the information exists per test but not per wait. |
| `Element.getProperty` | Covered by `snapshot()`; there is no single-property accessor beyond `text/isEnabled/isChecked`. | Convenience only. |
| Device constraints | The daemon leases nothing (decided 2026-09-20, `pool-and-leases.md`: exclusive use is the per-serial journal lock a device session holds; roles and constraints are a client concern). Clients map roles to `tap.serials`, pins, or the inventory; no API-range/emulator/model/locale/orientation filtering exists in any client. The earlier daemon-side matcher and lease table are archived under `archive/pool-roles/` and `archive/pool-leases/`. | Client-side selection (`getprop` per serial, or `DeviceInfo` after open); a `@TapDevice(minApi = …)` style annotation. |
| Remaining fake-ADB lifecycle coverage | `AdbTest` (17), `DeviceSessionTest` (20), `DriverClientTest` (27), `SessionJournalTest` (6) and `TapDaemonLifecycleTest` (12) now cover typed ADB parsing/process ownership, session open/cleanup/quarantine, transport races and daemon lifecycle with fakes. Dedicated `AppLifecycle` failure/postcondition tests and artifact-capture failure paths remain. | Highest-value remaining JVM testing gap; extend the existing `FakeAdb` rather than introducing another abstraction. |
| Localization / text normalisation | `text(...)` is exact and case-sensitive; Material buttons expose all-caps accessibility text, so `text("Sign in")` misses `SIGN IN`. | Document (done in the samples) or add a case-insensitive match mode. |

## JUnit 5 integration (plan §18) — Phase 3

Implemented: `BeforeEachCallback` (per-test root job + sorted-serial opens), `AfterEachCallback`
(cancel root, capture artifacts while live when possible, bounded non-cancellable teardown),
`ParameterResolver`, `TestExecutionExceptionHandler`, `InvocationInterceptor` (binds the
`tapTest` context; records user lifecycle failures), all-or-none acquisition with timeout,
per-method store, failure artifacts, cleanup failures preserved as secondary and rethrown only
for passing tests, missing-devices → assumption (skipped, not failed). Duplicate serials
across pins/assignment are rejected before any session opens. `tapTest` is mandatory
for suspending calls (nesting rejected, including from child coroutines); `Device` access
outside it fails with `TapUsageException`, so plain
metadata-only tests stay possible. JUnit timeout/interruption cancels the root job and is
consumed so `AfterEach` teardown still closes every device; sibling
failure in `coroutineScope`/`async` cancels the other's in-flight RPC (`DeviceBarrier` for
simultaneous phases).

Missing:

- `@RequireDevice` skips a test no device fits before anything is attached, from `beforeEach`
  (`DeviceCriteriaTest` in the extension and in the samples). What it does not cover: an
  `ExecutionCondition`, which would report the skip without opening a server connection.
- Per-test deadline: `tapTest` runs on the root job so JUnit `@Timeout`/interruption cancels
  in-flight RPCs, but there is no extension-owned wall-clock deadline beyond that; a hung
  test still relies on JUnit's own `@Timeout` and the driver watchdog.
- Run-level `TestExecutionListener`. A `@BeforeEach` / `@AfterEach` failure is captured with
  device artifacts like a test failure (`executionException`; `TapTestBridgeTest`), and those
  methods can use the devices (`LifecycleMethodsTest`). `@BeforeAll` / `@AfterAll` have no devices.
- `CloseableResource` fallback when another extension aborts callback execution.
- Quarantine metadata (owner, expiry) surfaced to the test report; the journal marks
  `QUARANTINED` but nothing reads it back into JUnit output.
- Standard `@Tag` vocabulary and composed annotations (smoke, destructive, multi-device,
  physical, WebView).
- Suite-scoped sessions (one driver start per class/suite) — every test currently opens and
  closes its own session (~4–6 s per device per test on the local matrix).
- Rejection of `PER_CLASS` instances that retain live `Device` fields; field injection is not
  offered at all (parameters only), which is the plan's preferred form.

## Artifacts, events, reports (plan §19) — Phase 3

Implemented on failure: screenshot, hierarchy XML, device info JSON, driver instrumentation
log, failure stack, logcat and dumpsys. The JUnit listener and pytest plugin now write
client-owned `tap-run/1` metadata, incrementally flushed lifecycle JSONL and an atomically
published manifest with artifact identities, sizes, SHA-256 and collection errors under
`RUN_ID/tests/TEST_ID/ATTEMPT/DEVICE_ID/GENERATION` (`run-records.md`; Kotlin `RunRecordsTest`,
bridge capture test, Python `test_run_records.py`). IDs hash unsafe test/role/serial names.
Reporting-off retains the old artifact layout. Each worker/launcher has its own run ID.

Missing:

- The device log is captured for the whole attachment (`DeviceLogService`, `.docs/app-logs.md`:
  streamed logcat with Tap's actions, markers and redaction; `LogcatTest`, `DeviceLogTest`,
  `DeviceLogServiceTest`, `LogRedactorTest`, the Kotlin and Python client suites) and is what
  `DeviceLogs` and every failure capture hold, so a long test no longer loses its oldest lines
  to the device's ring buffers (the daemon keeps the newest 16 MiB). Not yet checked on the
  device matrix: the order of the driver's action lines among an app's own. `dumpsys
  window/activity` and crash/ANR *evidence* are in the same capture, and a command failing
  after the crash or ANR says so with `AUT_CRASHED` / `AUT_ANR`. Parsing the log into typed
  records (HTTP exchanges an app logs) is not there (`feature-todo.md`). A redacted protocol event log is not there.
- Live accessibility events (`WatchDeviceEvents`, protocol 5.3 `EVENT_FILTER` / `DEVICE_EVENTS`,
  Python `device.events`) are covered by host and client tests (`DeviceEventsTest`,
  `DeviceEventsServiceTest`, `CommandPipelineTest`, `test_events.py`) and by the device test
  `clients/python/tests/test_device_events.py` (window, click, toast, content/text, scroll), which
  passed on 85e49002 (SM-J810G, API 29) on 2026-11-20 together with the whole Python device
  suite. Seen there: `set_text` raises a content change and typing a text change per key; click
  labels are as displayed (all caps); window-list changes name only a window id; a RecyclerView
  scroll reports items, not pixels or deltas. Not yet run on emulator-5554 (API 34): the machine
  had no hardware virtualisation that day. How many content changes an animation raises is not
  measured. No Kotlin SDK surface yet; `tap-agent`'s (`--events`/`--expect`, `wait-event`,
  `watch`) is covered by `clients/agent/tests/test_events.py` and was exercised by hand on
  85e49002. MCP `watch` is bounded (a tool call returns once): no MCP-held background watcher.
- Per-command JSONL events (v1 records runner lifecycle, device assignments and evidence only),
  cross-worker aggregation and automatic indexing of manually saved artifacts. JUnit XML is
  whatever the build tool writes; no HTML report or Flowdeck adapter.
- App performance (`performance-capture.md`): tier 1 (gfxinfo frame timings, meminfo and `/proc`
  samples, launch timing, on the server clock, nothing in the app), tier 2 (Perfetto system
  traces streamed from the device, `Displayed` / `Fully drawn` launch reports, the display refresh
  rate) and tier 3 (Java heap dumps of debuggable apps, native and Java heap profiles in a trace,
  simpleperf CPU profiles and ART method traces) are implemented, with tap-agent `perf`, `trace`,
  `profile`, `heap` and `app launch-times`. Covered by `PerformanceParsersTest`,
  `PerformanceSamplerTest`, `SystemTraceTest`, `LaunchReportsTest`, `HeapDumpTest`, `AppProfileTest`, the SDK
  fake-daemon tests and the tap-agent tests, and on emulator-5554 (API 34) and emulator-5556
  (API 29 emulator, including `persist.traced.enable` off) by `PerformanceTest`,
  `clients/python/tests/test_performance.py` and the tap-agent device tests (2026-12-19; app
  profiles 2026-12-21). Tier 4, analysis in the server (`AnalysisService`: Trace Processor
  startups, frames, heap classes and SQL; simpleperf reports; Shark leaks), is covered by
  `TraceAnalyzerTest`, `CpuProfileAnalyzerTest`,
  `HeapLeakFinderTest`, `AnalysisServiceTest`, the SDK and tap-agent tests, and on both emulators
  by `AnalysisTest` and `test_performance.py` (2026-12-21). Not run on a physical device
  (85e49002 not connected).
- Optional rotating **automatic failure-capture** video. Opt-in `Device.startRecording` /
  `start_recording` now records bounded scrcpy MP4/MKV on demand, but does not rotate files,
  start with each test, or attach video to JUnit/pytest failure artifacts.

## AUT lifecycle (plan §14)

Implemented: install, uninstall, `isInstalled`, `forceStop` (verified), `clearData`
(verified), `grantPermission`, `launch` (launcher resolution + `am start -W`; the window wait is the
client's explicit `awaitAppVisible` / `awaitScreenStable`), `coldLaunch` returning a new process identity, `process()`,
`isRunning()`, `awaitIdle` with process-identity guards.

Implemented device rotation: portable portrait/landscape, exact natural-relative rotation,
sensor unlock, a bounded settle wait (the driver reports Android's acceptance, not the app's
reaction), and session teardown restoration (`RotationTest`, `DeviceActionsTest` rotation
hold/restore, host cleanup tests). `foreground` / `background` and `openLink` (deep links),
screen wake/sleep/keyguard, runtime-permission dialogs, and double tap / drag / pinch / fling
(`GestureTest`, `ScreenTest`, `PermissionTest`, `DeviceActionsTest`, Python
`test_device_actions.py`). Launch with typed intent extras, `revokePermission`, keyboard state /
hide / IME action, clipboard set/get and `awaitToast` (`KeyboardTest`, `ClipboardTest`,
`ToastTest`, `DeviceActionsTest` 7–9). Device conditions (animations, dark mode, font scale,
density) and per-app languages (API 33+), each read back and restored on detach or by the next
attach after a crash (`DeviceConditionsTest`, `DeviceActionsTest` 10–11,
`test_conditions_hold_until_detach_then_are_restored`; crash restore in `RecoverJournalTest`).
Group 3 (`device-actions.md`) is implemented with unit and fake-device tests — network
switches, the device-wide locale, mock location, accessibility actions and slider progress,
the location-accuracy choice, push/pull files and gallery media — and its device tests are
written (`SystemLocaleTest`, `MockLocationTest`, `AccessibilityActionTest`, `DeviceFilesTest`,
`DeviceActionsTest` 12–15, Python `test_device_actions.py`). They pass on the Samsung (API 29,
2026-10-02); the emulator (API 34) run is pending, so the device-wide locale stays listed below
until it passes there too.
Group 4 is implemented with unit and fake-device tests — notifications as data (await, list,
open, dismiss through the driver app's notification listener), stay awake, the accessibility
display settings and the foreground activity — and its device tests are written
(`NotificationListenerTest`, `DeviceActionsTest` 16–17, Python `test_device_actions.py`). They
pass on the Samsung (API 29, 2026-10-02); the emulator (API 34) run is pending, so notifications
stay listed below until they pass there too.

Missing: activity-result assertions, the device-wide
locale (implemented, passing on API 29, API 34 run pending; see above), and
the plan's "AUT restarted during a command" fault scenario, and group 4 on API 34
(opening a notification's intent with background-start options, the display settings'
read-back; passing on API 29, emulator run pending).

## Compose and WebView (plan §15, §17)

- Compose: supported only through `testTagsAsResourceId` → `res(tag)` and standard
  semantics text/description. No semantics-tree access, no `useUnmergedTree`, no Compose
  lazy-list item scrolling by key (only by visible selector via the clients' `scrollUntil` loop).
- Observed once on emulator-5554 (2026-09-20): `MainScreenTest.scrollsComposeListUntilItemIsVisible`
  failed on `item.exists()` immediately after `scrollUntil` returned, with the item visible in
  the failure screenshot — a Compose semantics-update race between the scroll's match and the
  next resolve. Passed on rerun. Since protocol 4.0 `scrollUntil` is a client loop whose
  exit condition is that same `exists`, so the race no longer applies in that form.
- WebView: nothing. The plan's boundary (no WebDriver surface; accessibility-only within
  WebViews, explicit "not supported" for the rest) is not yet enforced or documented in the
  SDK.

## Lifecycle, ADB control plane, cleanup (plan §6–7)

- The late-mutation quarantine scenario (device reboot recovery) has not been re-run since
  the watchdog/heartbeat changes; the deviceTest suite excludes its `reboot` tag unless `-Ptap.reboot=true`. Needs an explicit go-ahead
  because it reboots both devices.
- `tap doctor [--fix]` reports and cleans what ended sessions left (unclosed journal, driver
  process, forwards to the device port range, unrestored settings) on devices nobody holds,
  through the attach recovery (`DeviceDoctorTest`, `CliTest`; on emulator-5554 after killing
  the daemon with SIGKILL mid-session). It never clears a quarantine.
- ADB server supervision (restart on `adb` daemon death, `ADB_SERVER_SOCKET` pinning per CI
  worker) is not implemented; every call assumes a healthy default server.

## Observability and security (plan §20–21)

- Driver `Log` output is only captured through the instrumentation stdout; no structured
  driver event log, no metrics (queue depth, command latency percentiles).
- Redaction of typed text in logs/artifacts is not implemented. Exceptions render the
  selector but not `inputText`; the driver log would need an explicit redaction rule before
  secrets are typed in tests. The per-connection event log (`Events`, `Watch`, `tap-agent
  export`) withholds the text of a `sensitive` `set_text` / `type_text`
  (`EventLogServiceTest`, `test_sensitive_text_is_sent_with_its_flag`); text typed without the
  flag is still logged verbatim, and nothing marks a password field as sensitive on its own.
- Session secret is passed as an instrumentation argument (visible in the host's `ps` through
  the `adb shell` argv, and to shell/root on the device). Accepted under the trusted-host
  threat model (`code-review-status.md`, decisions; DR-16), with the stdin alternative noted
  there for shared hosts.

## CI, benchmarks, reliability gates (plan §23–24, Phase 3–4)

Done (2026-09-19, `release-engineering.md`): GitHub Actions CI (API contract lint/breaking +
stub check, JVM unit tests and artifacts, Python build, API 34 emulator sample suites, native
image on `main`). Releases: per-family tags from 0.0.1 (2026-09-28); from 0.1.0
(2026-11-08) one `vX.Y.Z` release of every component and the platform bundles, created by
`release.yml` after main CI passes.

Not started: sharding across devices at the JUnit platform level (device locks handle
concurrency; nothing distributes classes across devices), a physical-device / API 29 CI lane, soak lane, benchmark
gates (per-command latency, session start time), the confidence-based reliability gate,
upgrade/rollback procedure. Runtime client↔daemon checks require an equal explicit API
compatibility epoch and a sufficiently new engine (`ServerVersionTest`, Python connection
tests). A deliberate breaking edit must increment `contracts/proto/API_COMPATIBILITY`;
clients predating the epoch check still need a coordinated upgrade.

## Second-language binding (design doc §8)

Implemented (2026-09-19): the host daemon (`:host:daemon`, `server-api.md`),
its native image, and the Python client + pytest plugin (`clients/python/`), with the sample suite
passing on API 29 and API 34 through the server. The daemon leases nothing (2026-09-20,
`pool-and-leases.md`): an attached device's `DeviceSession` holds the file lock, which the OS drops on daemon death. The Kotlin
SDK/JUnit extension is a gRPC client of the same server (2026-09-19): one daemon serves both
languages and nothing under `host/` depends on `clients/`. Remaining:

| Gap | Impact | Notes |
|---|---|---|
| Server has no per-run structured event stream | Bindings cannot build reports from server events | Partly there: every connection has an event log of its device calls (`Events` RPC, `event_log()` in Python, `tap-agent export`; experimental). No streaming, no run-level events, not in the Kotlin client. |
| Synchronous Python API only | Multi-device tests use threads | `asyncio` façade later; the Kotlin coroutine façade landed in client 0.2.0. |

## Suggested order

1. Finish fake-ADB JVM coverage for `AppLifecycle` failure/postcondition paths and artifact
   capture; `DeviceSession` and `TapDaemon` lifecycle coverage has landed.
2. Provider visibility decision + `session.shutdown` (small protocol
   additions; update `protocol-contract.md` and golden fixtures in the same change).
3. Logcat + `dumpsys` in failure artifacts, run layout, JSONL events, then JUnit XML/HTML.
4. Quarantine re-run and the remaining Phase 3 JUnit contracts. The coroutine façade and its
   13-device-test API 29/API 34 matrix are complete (`coroutines.md`).

## Android system server

Typed task, service, job, alarm and exit-history observations and typed Android controls
are described in [Android system controls](system-controls.md). Intent entry points carry
structured arguments and Android's result. OEM format and delivery verification remains pending
on the device matrix. A raw shell RPC, clock changes and alarm firing are excluded.
