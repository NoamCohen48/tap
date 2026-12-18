# Framework Gaps

Tap capability inventory reviewed against `origin/main` at `e2d607be` on 2026-12-16.
Earlier device evidence retains its original dates.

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
| Snapshot follow-ups | Structured screen snapshots, refs and optional selector candidates now exist (`ScreenSnapshot`, `ResolveRef`; `ScreenSnapshotServiceTest`, `SelectorSynthesisTest`). XML dumps remain diagnostic artifacts, not the only inspection surface. | Do not treat the original `inspector.snapshot` proposal as missing; see `agent-surface.md` and `recorder.md` for current inspector scope. |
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
| Wait diagnostics | Timeout exceptions carry the last observation. Opt-in visual checkpoints can include a frame for supported waits when the command budget allows. | A guaranteed hierarchy or screenshot at the timeout boundary remains unavailable. See [visual checkpoints](../docs/guide/artifacts.md#caller-owned-visual-checkpoints). |
| `Element.getProperty` | Covered by `snapshot()`; there is no single-property accessor beyond `text/isEnabled/isChecked`. | Convenience only. |
| Device constraints beyond current criteria | pytest role criteria and JUnit `@RequireDevice` now filter by API range, emulator/physical, manufacturer and model (`test_plugin.py`, `DeviceCriteriaTest`). Locale/orientation criteria and a JUnit `ExecutionCondition` remain absent. | Selection stays client-side; the daemon leases nothing (`pool-and-leases.md`). Device choice is not automatic test sharding. |
| Remaining fake-ADB lifecycle coverage | `AdbTest` (17), `DeviceSessionTest` (20), `DriverClientTest` (27), `SessionJournalTest` (6) and `TapDaemonLifecycleTest` (12) now cover typed ADB parsing/process ownership, session open/cleanup/quarantine, transport races and daemon lifecycle with fakes. Dedicated `AppLifecycle` failure/postcondition tests and artifact-capture failure paths remain. | Highest-value remaining JVM testing gap; extend the existing `FakeAdb` rather than introducing another abstraction. |
| Localization / text normalisation | `text(...)` is exact and case-sensitive; Material buttons expose all-caps accessibility text, so `text("Sign in")` misses `SIGN IN`. | Document (done in the samples) or add a case-insensitive match mode. |

Explicit condition holds are available in Kotlin, Python and the agent for visibility, count
and node-state waits. See [waits](../docs/guide/waits.md#require-a-condition-to-hold).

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

The daemon streams logcat for the attachment with action entries, markers and redaction.
Durable retention follows the daemon's logging policy. A 16 MiB hot buffer serves live
followers and failure previews. See [app logs](app-logs.md). Failure artifacts include
`dumpsys window/activity` and crash/ANR evidence.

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

Tap exposes recording start/stop, media download and visual checkpoint callbacks. Test
runners and other consumers choose when to capture and which artifacts to keep, combine or
publish. The remaining API question is whether a caller can reliably correlate media,
checkpoints, logs and command outcomes using their timestamps, request IDs and device
identities. See [recordings](../docs/guide/artifacts.md#recordings) and
[caller-owned visual checkpoints](../docs/guide/artifacts.md#caller-owned-visual-checkpoints).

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

Not started: a physical-device / API 29 CI lane, soak lane, benchmark gates (per-command latency, session start time), the confidence-based reliability gate,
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
| No aggregated per-run command stream | A report cannot yet correlate every command across connections/workers from one run stream | Per-connection `Events` and passive `Watch` streaming exist, and the runners write `tap-run/1` lifecycle records. Cross-worker aggregation and per-command run JSONL remain missing (`run-records.md`). Agent raw event export is now `history`; named step `record`/`export` is a separate feature (`agent-step-recordings.md`). |
| Synchronous Python API only | Multi-device tests use threads | `asyncio` façade later; the Kotlin coroutine façade landed in client 0.2.0. |

## User-facing capability inventory

This inventory adds user needs beyond the original plan. **Missing** means no built-in Tap
API/workflow, not that a test cannot use an external tool. **Partial** means an existing
capability has a specific limit. **Scope decision** means the current boundary is deliberate:
listing it is not approval to change that boundary. Synchronization remains deferred and is
not part of this audit. These are backlog/research items, not promised APIs or a delivery order.

### App delivery and failure diagnosis

- **Missing — split APK / app bundle installation.** Users need to install release-like builds
  containing a base APK plus configuration or dynamic-feature splits. `App.install` and
  `InstallRequest` upload one APK; there is no install-multiple/session workflow, APK-set
  selection or `.aab` conversion. Bundletool integration would be a separate dependency and
  device-targeting decision. A future implementation needs transactional failure/cleanup tests
  and verification of the expected package and split set, not just package presence.
- **Partial — crash/ANR reporting.** `AppDeaths` keeps crash/ANR records and can end
  in-flight waits early for watched packages. An app becomes watched when the attachment
  starts it or a selector explicitly targets it. Remaining limits include process exits
  without Android crash events, hangs Android never classifies as ANRs, and selectors
  without the package needed to report `AUT_NOT_INSTALLED`. See [app deaths](app-deaths.md).

### Network and system scenarios

- **Missing — packet recording and live network monitoring.** Users need to see which endpoints
  a device contacts, record sent/received traffic and correlate it with UI steps. No Tap
  capture API exists. See the feasibility/options section below; passive packet evidence is
  different from HTTP decoding and from modifying network behavior.
- **Partial — network fault simulation and request-level testing.** Airplane-mode, Wi-Fi
  and mobile-data switches cover offline transitions, and emulator speed and latency controls
  landed with #93 (on supported routes; Emulator 36.5+ Wi-Fi takes a different path).
  Physical phones still have no bandwidth, latency, jitter or loss control, and no device has
  DNS failures, selected connection drops, HTTP error injection, request assertions or
  response mocking. A controlled gateway and an opt-in on-device VPN have different coverage.
  Changes must be scoped and restored and must not break Tap's control connection.
- **Partial — biometric and clock controls.** Emulator fingerprint touch and removal landed
  with the emulator controls (#93). Controlled date/time/timezone is still missing and stays in
  the `device-actions.md` backlog; changing a device clock can break TLS and other apps, so
  capability checks and restoration are prerequisites. Real biometric hardware cannot be
  assumed to accept simulated input.
- **Partial — hybrid/WebView testing.** Nodes exposed through Android accessibility can be
  selected, but Tap has no DOM selectors, JavaScript execution, frame handling or web-context
  switching. Users with embedded checkout/login flows may need these. A full web automation
  surface is outside the current no-WebDriver design; document unsupported content and decide
  on a separate integration rather than quietly adding a second driver model.
- **Partial — Compose-specific semantics.** Exposed semantics text/descriptions and
  `testTagsAsResourceId` work. There is no direct semantics-tree API, `useUnmergedTree`, or
  lazy-list scrolling by item key; selector-driven scrolling only sees exposed nodes. Users
  needing unmerged child state or stable off-screen item identity would need an explicitly
  designed app-side integration, not assumptions about UiAutomator visibility.
- **Scope decision — custom canvas/game UI and image-based targeting.** Content without
  accessibility nodes has no general element-targeting path. OCR/image matching or coordinate
  input would help some users, but coordinate actions are deliberately excluded. Prefer app
  accessibility/test hooks; any broader adapter needs approval and must preserve unambiguous
  mutations. Inspecting a screenshot is not an image locator implementation.
- **Scope decision — visual regression assertions.** Tap can export bounded visual
  checkpoints and per-test image timelines. Baseline management, pixel comparisons, masks,
  tolerances and approval workflows remain external. These would catch layout/theme
  regressions that semantic assertions miss. Visual testing is explicitly a non-goal in
  `docs/development/architecture.md`; evaluate an external integration before expanding Tap.
- **Missing — accessibility auditing.** Accessibility inspection/actions and display-condition
  controls are not a rules engine for unlabeled controls, small touch targets, reading order
  or contrast. Users may want a bounded report attached to each screen/test. Any audit needs
  defined rule coverage and platform limits: a successful UiAutomator action is not proof of
  TalkBack usability or accessibility compliance.
- **Partial — timeout evidence.** Explicit condition holds cover visibility, count and node
  state. Opt-in checkpoints save frames for supported commands when time remains. A frame
  or hierarchy at the timeout boundary would explain failures that later test-level captures
  cannot reconstruct. See the host SDK gaps above.

### Evidence and device coordination

- **Landed — raw evidence APIs.** Command dispatch outcomes and command-to-recording
  correlation (#90), view bounds alongside video (#89) and caller-owned visual checkpoints
  (#88) let a caller line up an action with its media, frame and logs. Retrieving partial
  media after an interrupted capture remains open.
- **Caller-owned — failure video and reports.** A caller can start a recording, stop it
  when the job ends, and retain the result according to its own outcome and storage policy.
  It can use `tap-run/1` manifests and visual timelines to build a report in its preferred
  format. See [run records](run-records.md) and
  [visual reports](../docs/guide/artifacts.md#visual-reports-for-junit-and-pytest).
- **Caller-owned — suite scheduling.** External runners can use device inventory and
  selection criteria to assign work. Tap supplies per-device locks and coordination for
  tests that need multiple devices. Evaluate any missing inventory or ownership information
  that external schedulers need.
- **Partial — device selection.** Both pytest and JUnit now support API/device-kind/vendor/model
  criteria; the earlier JUnit-parity gap is resolved (`DeviceCriteriaTest`). Locale/orientation
  criteria and JUnit prerequisite reporting before connecting to the server remain follow-ups.
- **Landed — asynchronous Python facade.** The Python SDK has a native `asyncio` facade
  (#91) for concurrent device journeys; see `docs/sdk/python.md`.
- **Partial — toast/notification match modes.** Agent helpers still expose exact/contains,
  while the SDK supports additional modes such as regex. Dynamic message IDs or variable
  counters may need regex matching. This is a narrow parameter-parity gap, distinct from the
  now-supported richer element selector language.
- **Existing mechanism — snackbars.** There is no snackbar-specific helper or dedicated
  snackbar regression scenario found in this audit. Accessible snackbars use ordinary element
  waits and action selectors; unlike buffered toast events, the wait must catch the snackbar
  while its node exists. A Material/Compose fixture covering message, action and dismissal
  would prove that workflow. A new helper is optional ergonomics, not a missing locator engine.
- **Intentional exclusions.** Passive `Watch`/`WatchVideo` belong to Tap watcher; arbitrary
  Python callbacks remain SDK-only. Synchronization is deferred. Coordinate input, XPath,
  persistent element handles, implicit retry/settling, iOS and a YAML flow runner are not
  accidental gaps; changing those boundaries requires an explicit scope decision.

## Comparison with other mobile automation tools

Reviewed 2026-12-19 against current `origin/main` and each tool's public README or
documentation. No side-by-side device runs were made. "Gap" means Tap has no built-in API
for the job; whether to close it is a separate decision. Tap's boundary throughout is a raw,
caller-owned API: Tap exposes primitives and evidence, and the caller owns CI, scheduling,
reports, retention and generated code.

### The tools

| Tool | What it is | Who drives it | Platforms | Where the automation runs |
|---|---|---|---|---|
| **Tap** | Host daemon + on-device driver; Kotlin/JUnit and Python/pytest SDKs, `tap-agent` (CLI + MCP), Studio, watcher | Test code or an agent | Android | Loopback gRPC daemon on the host, instrumentation driver on the device |
| [androidx UiAutomator](https://developer.android.com/training/testing/other-components/ui-automator) | Google's on-device UI testing library (2.4.1); Kotlin DSL `uiAutomator { onElement { … } }` | Instrumented test code | Android | Inside the instrumentation process on the device |
| [openatx/uiautomator2](https://github.com/openatx/uiautomator2) | Python wrapper over an on-device UiAutomator JSON-RPC agent, plus the uiautodev inspector | Python scripts | Android | Persistent agent on the device, host Python over a forwarded port |
| [Appium UiAutomator2](https://appium.github.io/appium-uiautomator2-driver/latest/overview/) | WebDriver driver with native and WebView contexts and many `mobile:` extensions | WebDriver clients in any language | Android (other drivers for iOS) | Appium server on the host, UiAutomator2 server on the device |
| [Maestro](https://docs.maestro.dev/) | YAML flow runner with implicit waits, Studio, MCP, cloud | Authored or recorded flows | Android, iOS, web | Host CLI, driver app on the device |
| [agent-device](https://agent-device.dev/docs/commands) | CLI, MCP and Node API for coding agents | Agents and scripts | Android, iOS | Host daemon, device helpers |
| [Mobilerun](https://github.com/droidrun/mobilerun) | Sync/async Python, CLI, MCP, local and cloud devices, recordings and macros | Agents or Python | Android, iOS | Host or hosted, portal app on the device |
| [Mobile Next / Mobilewright](https://mobilewright.dev/) | Playwright-style mobile tests plus hosted real devices | Test code or agents | Android, iOS | Local or hosted device sessions |
| [Android Harness](https://github.com/yang1ming/android-harness) | Python helpers and CLI over ADB, UiAutomator XML and optional OCR | Agent skills or scripts | Android | Host, direct ADB or a daemon |
| [phonedriver](https://github.com/hridaya423/phonedriver) | Rust MCP server and CLI, plus TypeScript/Python SDKs | Agents or test code | Android, iOS (Simulator and devices, also from Windows) | Host daemon; Java helper pushed over ADB that streams H.264 for settle detection |
| [mobile-agent-testers](https://github.com/pierridotite/mobile-agent-testers) | Up to 20 persona agents (Claude Code) on emulators/Simulators in GitHub Actions, bug reports, screen map, ECR trace → Maestro replay | Persona agents | Android, iOS | GitHub Actions runners |
| [droidpod](https://github.com/HyunSeob/droidpod) | APK that turns a spare phone into a remote MCP server (Tailscale + OAuth), notifications and webhooks | Remote agents | Android 9+ | Entirely on the phone, no PC and no ADB |

Three groups: **test libraries** (androidx UiAutomator, openatx/uiautomator2, Appium, Maestro,
Mobilewright), **agent device surfaces** (agent-device, Mobilerun, Android Harness, phonedriver,
droidpod), and **an agent test service** (mobile-agent-testers). Tap is a test library with an
agent surface on the same daemon.

### Capability comparison

Status: **Have** = built in; **Partial** = built in with a stated limit; **Gap** = missing;
**Scope** = deliberately outside Tap today. Every Scope row is also listed under
[Done by other tools but excluded by decision](#done-by-other-tools-but-excluded-by-decision)
so the decision can be revisited.

#### Target a control and act

| Capability | Tap | Who else has it | Status |
|---|---|---|---|
| Lazy selectors, exactly-one match before input | Selector AST resolved on-device; `AMBIGUOUS` / `NOT_FOUND` before input | androidx (`onElement`), uiautomator2 (`d(text=…)`), Mobilewright locators, phonedriver (`Ambiguous`) | Have |
| Structured input outcome | `input_outcome`: `not_sent` / `completed` / unknown, on SDK errors and agent results | agent-device error reasons | Have (landed #90) |
| Covered-target refusal | `OBSCURED` for another window, `DrawerLayout`, Compose drawer and a control drawn on top in the same window | not documented by the other tools | Have |
| Settle, then return what changed | `--settle` / MCP default returns a tree diff | phonedriver (H.264-driven settle, `+ - ~` diff), agent-device, Maestro (implicit) | Have (explicit, not implicit) |
| Multi-step path in one call | `tap-agent run` executes a Python script for a bounded time | phonedriver (`tap {"then":[…]}`, `batch`) | Have |
| Multi-finger gestures beyond pinch | `pinch_open` / `pinch_close` only | agent-device, androidx legacy `UiObject.performMultiPointerGesture` | **Gap** |
| Unicode through the typing path | `set_text` handles Unicode; key-event `type_text` is limited to the keyboard's key map | uiautomator2 (`send_keys` through its own IME) | **Partial** |
| Gestures on secondary displays | Tap and long tap route by display; double-tap and drag are default-display only | androidx `By.displayId`, `setDefaultDisplayId` | **Partial** |
| Coordinate input, OCR targets | — | Maestro, uiautomator2, Mobilerun, Android Harness (OCR), phonedriver (OCR, tap text by name) | Scope |
| Background dialog watchers | Explicit permission-prompt API, nothing acts between commands | androidx `watchFor(PermissionDialog)`, uiautomator2 watchers | Scope (DO NOT COPY) |

#### Observe the screen

| Capability | Tap | Who else has it | Status |
|---|---|---|---|
| Snapshot with refs | `tap-agent snapshot` `@eN` refs, adapter-side only | agent-device, phonedriver, Android Harness, droidpod (compact text tree) | Have |
| Element crop and ref overlay | `screenshot --crop-on`, ref-labeled PNG | agent-device, androidx element `takeScreenshot()` | Have (landed #92) |
| WebView / browser content | Only what accessibility exposes | Appium (full DOM context), Mobilewright (Playwright page), phonedriver (page text through the DevTools socket, read-only) | **Gap** (read-only first) |
| Accessibility findings | Inspection and display settings, no rules | phonedriver (unnamed controls, small tap targets), mobile-agent-testers (model-judged) | **Gap** |
| Screens without nodes (canvas, games) | — | phonedriver and Android Harness (OCR) | Scope |

#### Evidence for a failed step

| Capability | Tap | Who else has it | Status |
|---|---|---|---|
| Video with the actions on its timeline | Recording start/stop, command-to-recording correlation, view bounds export | phonedriver (MP4 + timed action list), Mobilewright (retain-on-failure) | Have (landed #89, #90) |
| Crash or ANR in the action's result | `AppDeaths`, waits end early, per-step deaths in `tap-agent` | phonedriver (exception and throwing line in the reply) | Have |
| Device log | Streamed logcat with markers, redaction, retained history | most tools (snapshot of recent lines) | Have |
| Before/after frames per action | One checkpoint frame per supported command | Mobilerun `ScreenRecording` | Partial |
| Frame timing, memory, traces | — | agent-device (`perf frames`, Perfetto), Appium `getPerformanceData`, androidx with Macrobenchmark | **Gap** |

#### Device and environment

| Capability | Tap | Who else has it | Status |
|---|---|---|---|
| Emulator boot, readiness, stop | `start_emulator` / `wait_emulator_ready` / `stop_emulator` | agent-device, Maestro, phonedriver | Have (landed #93) |
| Emulator network, camera, foldable, sensors, battery, fingerprint, calls, SMS | `set_emulator_network_*`, camera poster fixture, `emulator_action` | Appium, agent-device, phonedriver (fingerprint) | Have (landed #93) |
| Persona conditions (locale, font scale, density, dark mode, a11y display settings) | Individual device-condition calls, restored on detach | mobile-agent-testers (combined into personas) | Have |
| Degraded network on physical phones | Online/offline switches only | — (none of the reviewed tools) | **Gap** |
| Agent works on a hidden display | — | phonedriver (`--display hidden`, Android 13+) | **Gap** |
| Notification inline reply | Open a notification or press an action button; no `RemoteInput` text | droidpod (inline reply, webhook for new notifications) | **Gap** |
| Remote devices without a host PC | Loopback daemon, ADB serials (an `adb connect` device works) | droidpod (on-phone MCP over Tailscale/OAuth), phonedriver (Wi-Fi, SSH farm hosts), Mobile Next (hosted) | Scope |
| iOS | — | Maestro, agent-device, Mobilerun, Mobilewright, phonedriver, mobile-agent-testers | Scope |

#### Agent safety and control

| Capability | Tap | Who else has it | Status |
|---|---|---|---|
| Secrets kept out of logs | `--sensitive`, history redaction | phonedriver (`secret`, refuses plain text in password fields) | Have |
| Activity record | Event log and retained history | droidpod (recent activity on the phone) | Have |
| Ask a human before a sensitive tap | — | phonedriver (Pay, Buy, Delete account… held until a human answers in the client), droidpod (protected apps) | **Gap** (tap-agent) |
| Pause agent mutations for a human | — | droidpod (Pause, Revoke All) | **Gap** (tap-agent) |
| Restrict an agent to one app | Selectors are unscoped by decision; `app(pkg)` is client-side | phonedriver `PHONEDRIVER_APP_SCOPE` (refuses `shell`) | **Gap** (tap-agent opt-in) |

#### Reuse and scale

| Capability | Tap | Who else has it | Status |
|---|---|---|---|
| Raw step export | `tap-agent history --json` with selectors, waits and outcomes | all agent tools | Have |
| Native async Python | `asyncio` facade | Mobilerun, phonedriver (TS SDK) | Have (landed #91) |
| Replay or codegen from an exploration | Caller builds on the JSON export | phonedriver (`save` / `replay`, screen-text check), Mobilerun macros, agent-device `.ad`, mobile-agent-testers (ECR → Maestro flow) | Scope (no code generator) |
| CI swarms, sharding, HTML reports | Device locks, roles, run records, visual timelines for the caller | mobile-agent-testers, Maestro, Mobilewright | Scope (caller-owned) |
| Built-in model-driven agent loop and personas | Tap is driven by an external agent through `tap-agent`; it runs no model | Mobilerun, mobile-agent-testers, Maestro (cloud) | Scope |

#### Explore the app and map its screens

[mobile-agent-testers' dashboard](https://github.com/pierridotite/mobile-agent-testers/blob/main/docs/dashboard.md)
draws every screen of an app as a card with its screenshots, arrows between screens with one
colored lane per tester, a tap heat map per screen and a device filter. A model-free crawler
(`scripts/android/crawl.py`) finds the screens no tester reached: it fills empty fields with
test values, taps each control once depth first, returns with Back or a clean restart, and
skips controls named delete, pay, buy or sign out. `map_diff.py` compares two app versions
by the same screen grouping (shared controls ≥ 60 %) and lists new and changed screens.

Tap's start on this is **App Explorer** (`clients/explorer`, `tap-explorer`, draft PR #23,
last updated 2026-11-07): a separate client with a persistent observed-state graph, versioned
structural screen identity with a labeled identity benchmark, an unattended mode
(`tap-explorer auto`) with a hold/allow/deny action policy, fill values per field kind,
clear-data or snapshot resets and resume, a graph-first web workbench for review, and
verified robot (Page Object) drafts. Its open work is in `.docs/app-explorer-open-work.md` on
that branch.

| Capability | Tap | Who else has it | Status |
|---|---|---|---|
| Model-free crawler that discovers screens | `tap-explorer auto` on the draft branch, run on an emulator, no phone run yet | mobile-agent-testers (robot, optional model for stuck forms); agent tools explore with a model instead | **Partial** (draft client) |
| Screen identity grouped across languages, text sizes and devices | Explorer's structural identity; nothing exposed by the daemon (settle's tree fingerprint is internal and text-sensitive) | mobile-agent-testers (element IDs, else layout without text) | **Partial** |
| Screen map: cards, arrows, per-run lanes, unreached screens | Explorer workbench is graph-first review, not a multi-run map | mobile-agent-testers | **Gap** |
| Tap heat map per screen and per device | Targets and bounds are in history and checkpoints; nothing draws them | mobile-agent-testers | **Gap** |
| Map diff between two app versions | — | mobile-agent-testers (`map_diff.py`) | **Gap** |
| Per-step screen evidence (tree + screenshot after each action) | Settle computes the tree but does not keep it; history keeps screenshots and trees only from `screenshot` / `capture` | mobile-agent-testers (`NN.png` + `NN.xml` per step), Mobilerun `ScreenRecording` | **Gap** (daemon/tap-agent) |

### Gaps worth closing, ranked

1. **Performance capture.** Timestamped frame timings and app memory samples over a
   caller-chosen interval, with units and device capability; optional Perfetto trace bytes
   later. The caller sets budgets and compares runs. Three of the eleven tools have this and
   it is the largest test-coverage gap left.
2. **App Explorer and the screen map.** Revive the App Explorer client (draft PR #23) and add
   what mobile-agent-testers shows: a multi-run screen map with lanes, unreached screens, tap
   heat maps, a device filter, and a map diff between app versions. Two primitives below the
   client would help it and any other consumer: opt-in per-step screen evidence in history
   (after-settle tree and screenshot, linked to the step) and an exposed text-independent
   screen signature that stays the same across locales and font scales. The crawler policy
   stays in the client, not the daemon.
3. **Gestures on secondary displays.** Route double-tap and drag to the target's display and
   refuse a drag whose endpoints are on different displays before input. A correctness fix,
   not a feature.
4. **Human control in `tap-agent`.** An explicit pause/resume for agent mutations while
   inspection keeps working, and an opt-in confirmation hook before mutations whose target
   matches caller-supplied rules (labels, packages). Tap supplies the hook; the caller or the
   MCP client decides what needs confirmation. phonedriver and droidpod show the demand.
5. **Read-only WebView observation.** Page text and element bounds for debuggable WebViews
   and Chrome over the DevTools socket, as phonedriver does. DOM actions stay a separate
   decision.
6. **Agent on a hidden display.** Run an app on a virtual display (Android 13+) so a person
   can keep using the phone. Needs a design for selectors, screenshots and gestures on that
   display; depends on item 3.
7. **Accessibility findings.** A bounded, rule-named list per snapshot (unlabeled actionable
   nodes, touch targets under 48 dp). Findings, not a compliance verdict.
8. **Smaller primitives.** Unicode typing through an IME path, timed multi-pointer gestures,
   notification inline reply (`RemoteInput`), physical-phone network shaping (separate backend
   with explicit traffic coverage).

### Done by other tools but excluded by decision

Each row is something a compared tool does and Tap deliberately does not. They stay listed so
the decision can be revisited with the competitor evidence in view; a row here is not approval
to build it.

| Capability | Who does it | Tap's current decision and where it is recorded | What revisiting would mean |
|---|---|---|---|
| Coordinate input | Maestro, uiautomator2, Appium, Mobilerun, Android Harness, agent-device | Element interactions only, exactly one match before input (`CLAUDE.md` invariants, `.docs/recorder.md`) | A coordinate action breaks "mutations need one match"; it would need its own refusal rules (obscured point, screen bounds) |
| OCR and image targeting for screens without nodes | phonedriver, Android Harness | No general targeting without accessibility nodes (capability inventory above) | A text-from-pixels locator still needs one unambiguous match and a capability flag |
| XPath and hierarchy-dump selectors | Appium, uiautomator2 | Dumps are diagnostic only (`upstream-reference-audit.md`: DO NOT COPY) | Performance and staleness cost on the hot path |
| Persistent element handles / WebDriver surface | Appium, androidx `UiObject2` | Lazy selectors only (`upstream-reference-audit.md`) | Stale handles across commands |
| Background watchers that dismiss dialogs | androidx `watchFor(PermissionDialog)`, uiautomator2 watchers | Nothing mutates between commands; explicit permission-prompt API (`upstream-reference-audit.md`) | An opt-in, logged watcher whose actions appear in history |
| Implicit settle after every command | Maestro, phonedriver | Settling is explicit; `tap-agent` settles by default only at the agent layer (`upstream-reference-audit.md`) | Cost on every action, never converges on live screens |
| Retry a tap when nothing changed | Maestro `retryTapIfNoChange` | Never replay a transmitted mutation (`CLAUDE.md` invariants) | Only for `not_sent` outcomes, which are already retryable |
| YAML or other declarative flows | Maestro, agent-device (`.ad`), mobile-agent-testers (ECR → Maestro) | Tests are Kotlin or Python (`upstream-reference-audit.md`) | A flow format would be another client of `tap.v1` |
| Replay and code generation from an exploration | phonedriver `save` / `replay`, Mobilerun macros, agent-device `.ad`, mobile-agent-testers ECR | Tap exports raw history JSON; no code generator (decided 2026-12) | A replay client on the JSON export, without retrying uncertain steps |
| Visual baseline comparison | Maestro `assertScreenshot`, phonedriver screen-text check on replay | Visual testing is a non-goal; images and bounds are exported (`docs/development/architecture.md`) | An external or client-side comparator with caller thresholds |
| Built-in model-driven agent and personas | Mobilerun, mobile-agent-testers, Maestro cloud | Tap runs no model; agents drive `tap-agent` (`.docs/agent-surface.md`) | A separate client that runs a model, as App Explorer's AI proposals do |
| CI swarms, sharding, HTML reports, failure-video retention | mobile-agent-testers, Maestro, Mobilewright | Caller-owned (decided 2026-12; capability inventory above) | A runner client over device inventory and locks |
| Hosted device cloud | Mobile Next, Mobilerun, Maestro cloud | Local devices over ADB | Out of product scope |
| Remote access without a host PC | droidpod (on-phone MCP over Tailscale/OAuth), phonedriver (Wi-Fi, SSH farm hosts) | Loopback daemon with token auth (`.docs/daemon-startup.md`, `.docs/pool-and-leases.md`) | Authenticated remote transport and a threat model |
| iOS | Maestro, Appium, agent-device, Mobilerun, Mobilewright, phonedriver, mobile-agent-testers | Android only (capability inventory, intentional exclusions) | A second driver behind the same `tap.v1` API |
| Split APK / app bundle install | Appium (`mobile: installMultipleApks`) | Deprioritised 2026-12 (capability inventory above) | Session install with split verification |
| Redaction of screenshots and hierarchies | — (Tap redacts logs; none of the compared tools mask images) | Deprioritised 2026-12 | Region masks on exported evidence |

### Landed since the previous comparison

Structured input outcomes and recording correlation (#90), view bounds with video (#89),
caller-owned visual checkpoints (#88), native async Python (#91), element crops and ref
overlays (#92), and explicit emulator lifecycle and hardware controls including network,
camera, foldable, sensors, battery, fingerprint, calls and SMS (#93). Same-window obstruction,
crash/ANR outcomes, streamed logcat, bounded scroll outcomes and fast attach landed earlier.

## Packet capture and monitoring: proposed capability

**Status: VPN implementation requested first (2026-11-08); not implemented yet.** Emulator
capture and privileged device capture remain explicit alternative-backend backlog items.
The VPN forwarding engine, packaging and public API still need design. The goal is
opt-in recording of traffic sent/received by a device, plus bounded live flow/packet summaries
that can be correlated with test steps. Export PCAP/PCAPNG for Wireshark or tshark; decoded
HTTP assertions are a separate layer. No rooting, VPN takeover, CA installation or TLS
interception should happen implicitly.

### Feasible backends and their limits

| Backend | What it could provide | Prerequisites and boundaries |
|---|---|---|
| Emulator host capture | Device traffic without changing the AUT or installing a VPN. | Capture depends on emulator version and network path. Android's console `network capture` covers legacy cellular/WAN through QEMU slirp; Emulator 36.5+ defaults Wi-Fi to netsim, which has separate per-radio PCAP capture (`-netsim-args="--pcap"`). Detect capabilities and identify the captured path rather than promising one command captures every interface. |
| Privileged device `tcpdump`/libpcap | Broad interface-level send/receive evidence, including a physical test phone. | Requires a suitable capture binary and privileges allowed by the build, capabilities and SELinux policy; ordinary production `adb shell` is insufficient. A rooted/userdebug test device may work, but root alone is not a guarantee. Never root/reboot a shared device automatically. Capture selected interfaces or `any` where supported; report filters, truncation and drops. |
| No-root `VpnService` helper | IP traffic routed through a local TUN, either selected apps or the supported profile-wide route set. | Requires explicit VPN permission and a service that forwards traffic, not just reads it. Only one VPN is active per user/profile, so it conflicts with an existing VPN/always-on policy. IPv4/IPv6 routes, UDP/TCP forwarding, DNS, excluded/protected sockets and revocation must be handled. It sees routed IP traffic, not raw Wi-Fi frames, every profile or all bypass paths. |
| Controlled router/gateway or mirrored network | Traffic crossing that network boundary, without changing the phone. | Requires infrastructure access. Wi-Fi capture does not include cellular, loopback or traffic on other paths; an ordinary USB ADB connection does not route all phone internet traffic through the host. VPN/TLS traffic remains encrypted at this point. |
| Explicit HTTP(S) proxy | Readable requests/responses and potential request assertions or fault injection for cooperating apps. | Not an all-packet recorder: apps may ignore proxies and arbitrary TCP/UDP/QUIC needs other handling. HTTPS interception needs deliberate trust configuration; pinning/custom TLS can prevent it. Use an opt-in debug build or instrumentation, never silent certificate/pinning bypass. |

### What "all packets" must not imply

- Coverage must name the interface(s), profile/app scope, capture point and start/stop interval.
  Device-wide IP capture is not modem/baseband, Bluetooth or raw over-the-air Wi-Fi capture.
  Loopback, tethering, other profiles, VPN bypass and hardware offload need separate validation.
- TLS/HTTPS and QUIC remain encrypted in a raw capture, even with root. IP addresses, ports,
  sizes, timing and some handshake/DNS metadata can be useful; encrypted DNS/ECH can hide
  names too. Full URLs, headers and bodies require an additional authorized decryption or
  application-instrumentation strategy. A user-installed CA is not trusted by every Android
  app; debug-only Network Security Configuration is one controlled option for an owned AUT.
- No backend should promise lossless capture under all loads. Record captured/dropped counts
  when available, packet-size limits, filters, byte/time caps and incomplete-stop conditions.
  Interface capture also does not automatically identify the originating Android package;
  per-app attribution needs a supported mechanism or must be marked unknown.

### Proposed Tap integration and acceptance evidence

These are design requirements to evaluate, not new callable method names:

1. **Explicit lifecycle and capabilities.** Probe the selected backend, fail clearly when
   unsupported, then start/stop/query a bounded capture and optionally subscribe to bounded
   summaries. Define the readiness boundary so a test knows when triggering network activity
   is safe. Never retry a transmitted start/stop mutation automatically.
2. **Host-owned supervision.** Keep process/device lifecycle, serial-specific ADB and journal
   cleanup in `host/core`, exposed through contracts/server and both SDKs, then thin CLI/MCP
   adapters. A VPN helper belongs on-device, but clients must not spawn their own ADB/capture
   processes. Account for device exclusivity and cleanup after disconnect, cancellation,
   process death and host restart. Do not silently displace or claim to restore a third-party
   VPN session.
3. **Evidence and monitoring.** Stream/download artifacts without exposing arbitrary server
   paths; include backend/version, serial, interface/scope, timestamps, filters, counts/drops,
   truncation and SHA-256 in the artifact metadata. Relate capture times to run/step IDs with
   known clock offsets. Bound live summary queues and report subscriber gaps/backpressure.
4. **Privacy.** Capture can include unrelated apps, tokens, messages and personal data. Require
   explicit opt-in and scope, private artifact permissions, size/time/retention limits and no
   raw payloads in default logs or MCP responses. Prefer per-app filtering where supported.
   Raw PCAP is not made safe by the existing sensitive-input flag; define any derived redacted
   view separately and disclose what the original artifact still contains.
5. **Proving tests.** Use an owned endpoint to exercise outbound/inbound TCP and UDP, IPv4/IPv6,
   DNS and HTTPS/QUIC where supported. Verify readable cleartext versus encrypted payloads,
   capture readiness, counts/limits, unsupported privileges, VPN refusal/conflict/revocation,
   detach/crash cleanup, control-channel survival and artifact integrity. Prove each advertised
   backend on its actual device/network path; do not infer physical-device support from an
   emulator-only pass. Device tests require explicit user approval.

### Selected first backend and alternative-backend backlog

The user selected **no-root VPN capture first**, for sent/received IP packet evidence on
physical phones. It must forward traffic while recording it; merely reading a TUN interface
would break connectivity. Start with raw encrypted packet evidence, not implicit HTTPS
interception. Forwarding-library/helper packaging still needs an explicit decision.

Keep the other two implementation paths on the backlog behind the same eventual capture API:

- **Emulator-native capture — not implemented.** Prefer this for emulator/CI runs where it
  avoids occupying Android's VPN slot and changing AUT routing. Detect the emulator version
  and actual network path; cover legacy QEMU cellular/WAN and netsim Wi-Fi separately. Record
  capability/coverage metadata and collect private, bounded PCAP artifacts. Prove inbound and
  outbound traffic on each advertised path before claiming support.
- **Privileged device `tcpdump`/libpcap — not implemented.** An optional backend for an already
  privileged physical test phone, useful when VPN conflicts make no-root capture unsuitable.
  Probe binary availability and actual capture permission, select interfaces explicitly,
  supervise the process per serial and collect bounded private artifacts plus drop statistics.
  Never root/reboot automatically or infer all-interface coverage from one successful capture.

A controlled gateway and an explicit HTTP proxy remain research alternatives, not additional
backends promised by this request. Keep API capability reporting honest: an unsupported VPN
must not silently fall back to root capture or change the device's network configuration.

### Primary references

- [Android VPN guide](https://developer.android.com/develop/connectivity/vpn): TUN packets,
  permission, per-app routing, lifecycle and the single-active-VPN constraint.
- [Android Emulator console](https://developer.android.com/studio/run/emulator-console#network):
  capture commands and the legacy cellular/WAN versus netsim Wi-Fi boundary.
- [Advanced emulator networking](https://developer.android.com/studio/run/emulator-networking-advanced#capture-network):
  netsim per-radio PCAP and artifact locations.
- [Network Security Configuration](https://developer.android.com/privacy-and-security/security-config):
  CA trust defaults, debug-only trust anchors and certificate pinning.
- [tcpdump manual](https://man7.org/linux/man-pages/man1/tcpdump.1.html): capture interfaces,
  snapshot length, filters, output files and drop statistics.

These are feasibility references, not borrowed implementations. Before adapting an upstream
capture tool, pin its commit and record the adopt/adapt/license decision in
`upstream-reference-audit.md`.

## Suggested next evaluations

Not an approved implementation sequence:

1. Implement the requested no-root VPN capture after selecting forwarding/packaging; keep
   emulator-native and privileged `tcpdump` capture on the alternative-backend backlog.
   Encrypted packet evidence stays distinct from HTTP decoding and network fault injection.
2. Prioritize raw evidence APIs for caller-owned failure workflows. Verify recording,
   checkpoints, logs and command outcomes can be retrieved and correlated across a capture,
   including interrupted captures. Let consumers set capture windows, retention and report format.
3. Evaluate an export from agent exploration to runnable Kotlin or Python tests, alongside
   the remaining narrow agent match-mode parity.
4. Improve crash/ANR coverage, same-window occlusion and secondary-display gesture safety.
   Track device-matrix coverage separately from implementation gaps.
5. Address the remaining fake-ADB lifecycle/failure-capture coverage and JUnit contracts.
   Synchronization stays deferred; quarantine/reboot validation requires explicit approval.
