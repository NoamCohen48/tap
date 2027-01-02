# Tap Project Architecture

How the parts fit together. The public overview is `docs/development/architecture.md`; the wire
contract is [`protocol-contract.md`](protocol-contract.md), the server API
[`server-api.md`](server-api.md), and what is missing [`framework-gaps.md`](framework-gaps.md).
This file names no file-by-file layout and no test counts: both go stale, and the code has them.

## 1. Overview

Three components: language clients (the test-facing API), one host daemon per machine (ADB
control plane, client connections, attached devices) and a small driver on each Android device.

```text
Test process (any language)
+-- clients/kotlin   :clients:kotlin:sdk (Device / App / Element / waits / selectors), :clients:kotlin:junit5 (@TapTest)
+-- clients/python   tap-e2e (same API in Python), pytest plugin
+-- clients/agent    tap-agent: CLI + MCP server for coding agents, over tap-e2e (.docs/agent-surface.md)
+-- clients/studio   tap-studio (experimental): browser inspector + action recorder, over tap-e2e (.docs/recorder.md)
+-- clients/watcher  tap-watcher (experimental): read-only activity/video viewer, look-back, clips and recordings
+-- clients/explorer tap-explorer (experimental): map of an app's screens (.docs/app-explorer-redesign.md)
+-- clients/test     tap-test (experimental): lists, runs and shows a project's tests in the browser
+-- clients/companion tap-companion (experimental): Codex or Claude for Ask Tap on a phone; not a client of the server (.docs/ask-tap-design.md)
+-- web/parts        what the pages of tap-watcher and tap-test share: colours, words for a call
+-- web/run          the view of one test's run, for tap-test and for the file SaveTest makes (bundled in the daemon)
        |
        | gRPC over loopback  (contracts/proto/*.proto, package tap.v1)
        v
Host server `tap serve` (one per machine, JVM dist or GraalVM native image)
+-- :host:daemon    client connections (liveness via Observe), device list, attached devices, Execute/App RPCs
+-- :host:core       Adb, SessionJournal, DriverLifecycle, DeviceSession, DriverClient/DriverTransport, AppLifecycle
+-- :host:validation deviceTest JUnit suite (faults, fencing, recovery on real devices), tap-product-probe (uses :host:core directly)
        |
        | adb forward tcp:<host> tcp:27183   (one TAP1 socket per device session; contracts/protocol)
        v
Android driver instrumentation  (package io.github.noamcohen48.tap.driver, own UID/process)  device/driver
+-- TapDriverServer     loopback listener, session config, TAP_READY/TAP_POISONED markers
+-- DriverConnection    handshake, framing, reader lane, heartbeat
+-- CommandPipeline     bounded queue -> single executor -> writer, watchdog   (pure JVM, device/driver/command-engine)
+-- DriverCommandEngine request/selector validation, dispatch
+-- ScreenEngine        commands on what the screen shows, over `Screen` (device/driver/screen; Ask Tap runs it too)
+-- NativeSelectorCompiler AST -> BySelector | traversal predicate (all windows)
+-- UiObjectAccess      limit-aware resolution, no retained handles
+-- UiAutomationCommands taps, gestures, text, waits, scroll, screenshot
+-- SyncProviderClient  reads AUT busy state over ContentResolver.call
        |                                                  |
        | UiAutomation / accessibility                     | content://<aut>.tap-sync
        v                                                  v
Application under test  (any package)          device/sync-sdk: TapSynchronization + provider
```

ADB is used for setup, lifecycle, forwarding, and recovery. Ordinary UI commands travel over
the persistent RPC connection; Tap never launches an ADB process per action.

## 2. Design principles

These are the invariants the code is organized around (see `CONTRIBUTING.md` for the short list):

| Principle | Where it is enforced |
|---|---|
| Driver is a separate package from the AUT and survives AUT force-stop/clear-data | `device/driver/` manifest; lifecycle checks in `AutLifecycleTest` (validation deviceTest) and `LifecycleTest` |
| No hierarchy dump or XPath on the selector hot path | `NativeSelectorCompiler` + `UiObjectAccess` use `BySelector`/tree walk only; `DUMP_HIERARCHY` is diagnostic |
| No persistent `UiObject2` handles across commands | every command resolves its selector again (`UiObjectAccess`) |
| Mutations require exactly one match; `AMBIGUOUS`/`NOT_FOUND` before input | `UiObjectAccess.resolve(EXACTLY_ONE)` fetches two matches; checked before the mutation gate |
| Never replay a transmitted mutation; transport loss after acceptance is `INDETERMINATE` | `PendingCommand` transmission state + `DriverTransport` failure routing; `CommandTransportException` |
| Request IDs strictly increasing per generation; old generations rejected | `DriverTransport` admission mutex; `DriverConnection` watermark; `SESSION_MISMATCH` |
| Every ADB call is serial-specific; never `forward --remove-all` | `Adb` API takes `serial` on every method; `removeExactForward` |
| Elements are lazy selectors; creating one performs no I/O | client `Element` holds a proto `Selector`; every terminal call is one `Execute` that resolves again on the driver |
| One device is never assigned to two tests | the per-serial file lock (`SessionJournalStore.acquireLease`) held by every live `DeviceSession`, across processes; `Attach` waits for it or fails; nothing else to acquire (`pool-and-leases.md`) |
| Clients hold no lifecycle logic; the host daemon never depends on a client | `clients/*` depend on `:contracts:api` only; `:host:daemon` depends on `:host:core` + `:contracts:api` |
| Bounded everything: payload 1 MiB, text 256 chars, timeout 120 s, selector depth/nodes/strings, artifact 64 MiB, queue 16 | constants in `protocol/Messages.kt`, `Selector.kt`, `Blob.kt`; `CommandPipeline` |
| Both sides validate the same selector rules | `CommandValidation` dispatches by command type on the host before an ID is allocated; `SelectorCompiler` applies the same selector validation before device lookup |
| Failure taxonomy is closed and typed, with may-have-mutated/retryable flags | `ErrorCode` enum, `ErrorDetail` constants, `Response.failure` |

## 3. Modules

| Directory | What it is |
|---|---|
| `contracts/proto` | The one protobuf schema: `tap.v1` (server API), `tap.wire.v1` (device) |
| `contracts/schema`, `api`, `protocol` | Generated messages; gRPC stubs; TAP1 framing, handshake and validation shared by host and driver |
| `device/driver`, `driver/core`, `driver/command-engine` | The instrumentation APKs; the Android driver code on UiAutomation and UiAutomator; its pure-JVM command pipeline |
| `device/driver/screen` | Every command on what the screen shows, over the `Screen` interface. `driver/core` implements it with UiAutomation, Ask Tap (`host/companion`) with an accessibility service, so selectors, checks and gestures exist once |
| `device/sync-sdk`, `bounds-sdk` | Optional libraries an app ships in its test build |
| `host/core` | ADB, journals, device locks, driver and app lifecycle, the driver client |
| `host/daemon` | The `tap` server and CLI (JVM distribution and native image) |
| `host/validation` | Fault-injection device suite; never a product dependency |
| `clients/kotlin` | `sdk` and `junit5` |
| `clients/python`, `agent`, `studio`, `watcher`, `explorer`, `test` | Python SDK and pytest plugin, and the clients built on it |
| `web/parts`, `web/run` | What the browser pages share; the view of one test's run |
| `fixture-app`, `samples/fixture-tests` | The app under test for the device suites, and the Kotlin sample suite |
| `build-logic`, `packaging`, `scripts`, `.github` | Gradle conventions, the bundle installer, build scripts, CI and releases |

Nothing under `host/` references `clients/`, and the clients know the server only through
`contracts/api` (the Python ones through committed stubs). `contracts:protocol` and
`command-engine` have no Android types. `host:core` and the daemon are coroutine-based.

## 4. Protocol

A length-prefixed frame (`TAP1` magic, framing version, type, flags, request ID, length) carries a
protobuf `tap.wire.v1` payload. `Request` wraps the public `tap.v1.Command` and `Response` the
public `CommandResult`, so the daemon forwards both unchanged. The handshake MACs the payload bytes
as sent. `CommandValidation` checks arguments and selectors on both sides and picks the selector
plan. Details: `protocol-contract.md`.

## 5. Driver

The driver is an instrumentation test (`TapDriverServerTest`) that never finishes: it binds a
loopback socket, prints `TAP_READY` and serves one authenticated connection at a time. Its
instrumentation arguments become an immutable `SessionConfig`.

### Command lifecycle

```text
socket -> DriverConnection.reader ---enqueue---> CommandPipeline.queue(16)
              |  (watermark, CANCEL, PING,           |
              |   heartbeat())                        v
              |                             single executor thread
              |                                       |  DriverCommandEngine.execute(context, request)
              |                                       |    validate -> validateSelectors -> dispatch
              |                                       |    *Commands.* (checkpoint, resolve, gate, act)
              |                                       v
              +<---- writer lane <---- Response / Pong / BlobStart|Chunk|End
                          ^
                     watchdog thread: deadline + grace, heartbeat silence -> poison -> TAP_POISONED -> self-kill
```

- `CommandContext` gives a command its acceptance-relative deadline, `checkpoint()` (throws
  `CommandInterrupted` on cancel/deadline/poison), `sleep()`, `markMutationStarted()` (the
  atomic gate: refuses on cancel/deadline/poison, otherwise makes the command uncancellable),
  and `transferBlob()`.
- Every accepted request produces exactly one terminal `Response`; `Command.complete` is a
  compare-and-set so late work can never emit a second one.
- `FaultHooks` is the only test seam in the driver; each fault is armed by an
  instrumentation argument and targets the fixture's `fault_button`.

### Selector execution

```text
Selector ---NativeSelectorCompiler.compile---> CompiledSelector.Native(pick, BySelector)
                                       | CompiledSelector.Traversal(pick, NodePredicate)
UiObjectAccess.findObjects (every window; PACKAGE_NAME is By.pkg / a node predicate):
  Native    -> device.findObjects(by)
  Traversal -> walk the roots of device.findObjects(By.depth(0)) once, evaluate predicate per node
               (reads AccessibilityNodeInfo once)
UiObjectAccess.resolve(pick):
  ExactlyOne -> fetch up to 2 -> 0: NOT_FOUND, 2: AMBIGUOUS
  First      -> first in accessibility order
  At(n)      -> nth or NOT_FOUND
```

There are no scopes (protocol 5.0): "this app's node" is a `PROPERTY_PACKAGE_NAME` predicate the
clients add for `app(pkg).element`. Before a gesture's mutation gate, `TouchReachability` checks
that the touch point (`TouchPoints`: a click's visible centre, a swipe's or scroll's start) lies in
the target's own window by the accessibility window list (topmost touchable window by layer);
otherwise `NOT_INTERACTABLE` / `OBSCURED`, before any input.

### Synchronization (unfinished, see `framework-gaps.md`)

`SyncProviderClient` calls `content://<authority>` method `state` on a daemon thread with a
timeout, both named by the request (`SyncBootstrap` / `SyncPoll` carry `package_name` and
`authority`; the host sends `<package>.tap-sync`), verifies the provider belongs to that package
and shares the driver's
signing certificate, and validates every field of the returned bundle. `SYNC_BOOTSTRAP`
records identity; `SYNC_POLL` fails with `AUT_MISMATCH/PROCESS_RESTARTED` when the process
start UUID or session identity changes.

`device/sync-sdk` is what an app adds to its test build (`TapSynchronization.busy().use { … }`); it
declares a signature permission and a provider at `${applicationId}.tap-sync`.

## 6. Host

### Session journal and lease

`SessionJournalStore(root=~/.tap/sessions, serial)` takes a machine-wide file lock per serial
and writes an fsync'd, atomically replaced JSON journal with `JournalState`
(`CREATING → ACTIVE → READY → CLOSED`, or `BROKEN`/`QUARANTINED`), boot ID, session ID,
generation, device/host port, driver PID + start token, driver instance ID, and `savedState`
(device values the session changed, as they were before; omitted when empty). Startup
recovery (`recoverJournal`) removes only exact journal-owned forwards after proving the old
driver identity is gone; anything it cannot prove is quarantined. `restorePriorState` then writes back the `savedState`
a dead session left (quarantine `DEVICE_STATE_RESTORE_FAILED` if it does not read back).

### Driver lifecycle and DeviceSession

`DriverLifecycle.kt` holds the start/observe/cleanup procedures that were extracted from the
validation flow: `startDriverWithRetry` (instrumentation launch with the session secret,
port range `27183..27187`, `TAP_READY` marker parsing, port-occupied retry, one more start
on the same port when an attempt exits or prints no marker within 10 s),
`observeProcess`/`processStartToken` (PID + `/proc` start token identity), `connectWithRetry`,
`removeExactForward`, `cleanupInstrumentation`, `forceStopDriverAndVerify`, and
`recoverJournal` (journal-driven orphan cleanup with the `ResetRecoveryAction` decision table
tested in `SessionJournalTest`).

`DeviceSession.open(DeviceSessionConfig)` is the reusable session state machine on top of it:

```text
lease(serial) -> bootId -> recoverJournal -> [install driver APKs] -> journal CREATING
  -> startDriverWithRetry -> forward tcp:0 -> journal ACTIVE(pid, startToken, instanceId)
  -> connectWithRetry -> HEALTH -> journal READY
close(): client.close -> remove exact forward -> cleanupInstrumentation
  -> journal CLOSED, or QUARANTINED(SESSION_CLEANUP_UNCERTAIN) -> release lease
```

With the default `DriverRuntimeCache`, AUTO may instead verify a CLOSED idle runtime under the
serial lock, recheck installed APK digests, and authenticate with pre-provisioned fresh credentials.
Clean detach drains/joins command lanes and the location emitter, destroys UiAutomation, restores
state and records `CLOSED(runtimeIdle=true)` before unlocking. The idle process has no input
pipeline/automation and cannot reserve a device; bounded expiry and host eviction clean it up.
Other processes cold-recover it. Changed rotation baselines, cold policy, startup overrides,
synchronization, inspection and uncertainty refuse reuse. `DriverRuntimeReset.kt` contains the
narrow Android/AndroidX disconnect bridge; protocol 5.2 adds the terminal PARK handshake. See
`fast-attach.md` and pool decision 5 for the exact invariants and matrix evidence.

Any failure during `open` runs the same cleanup and journals `CLOSED` or `QUARANTINED`
(`SESSION_START_CLEANUP_UNCERTAIN`); `close()` throws after releasing when cleanup could not
be verified, so a test's teardown failure is visible rather than silently leaving state.

### Host daemon server (`:host:daemon`)

`tap serve` (started by `tap start`) exposes `:host:core` over loopback gRPC (`contracts/proto/*.proto`,
package `tap.v1`) so every client — Kotlin and Python alike — reuses the same ADB control
plane, journals, device locks, driver lifecycle and app operations. Its generated grpc-kotlin
servers use suspend unary methods and a `Flow` for `Observe`; the shared suspend reply wrapper
preserves caller cancellation and keeps the established exception/status mapping. It lists the
devices (`adb devices`, `LEASED` by probing the per-serial lock, quarantine read from the
journal) but leases nothing itself: exclusive use is the lock a live `DeviceSession` holds, and
`Attach` can wait for it (`pool-and-leases.md`). `DeviceService` proxies `Execute` to the attached
device's `DriverClient` (driver failures and transport loss are returned as `CommandResult`
data, never gRPC errors; gRPC cancellation forwards a protocol `CANCEL`).

One short synchronized lifecycle boundary owns client-connection closed state, the sole
Observe registration, in-flight device attachment, and the global attached-device registry; no
monitor crosses suspension. `AttachedDevice.ownerConnectionId` is the only ownership index. If
disconnect wins while attachment is suspended, the completed `DeviceSession` is closed before
exposure. Observe loss, explicit `Disconnect`, explicit `Detach`, and daemon shutdown all
remove each attached device once before bounded cleanup. The shutdown hook divides one total
deadline across connection/device cleanup and gRPC termination; timed-out core cleanup
continues under its own `DeviceSession.close(timeoutMs)` deadline so quarantine/lease
finalization can finish without preventing later attempts. The driver APKs are embedded. The
full contract is `server-api.md`.

## 7. Clients

Every client is a gRPC client of the server and holds no ADB, journal, lease or driver lifecycle
code. The Kotlin and Python SDKs have the same shape. The Kotlin SDK is `suspend` throughout, and
device work runs inside `tapScope` or `tapTest`. Both find the server from `TAP_SERVER` (Kotlin also
`tap.server`) or `<state dir>/epoch-N/daemon.json`, and never start one unless the test runner is told to
manage it. `tap-agent` is in `agent-surface.md`, Tap Studio in `recorder.md`.

`Device` is the one class users call, so it holds the public methods and their documentation. The work
behind them is in internal collaborators: in Kotlin `DeviceLifecycle` (which calls may run, and detach),
`DeviceFiles`, `DeviceAudio`, `DeviceRecordings` and `DeviceProfiling`; in Python the private modules
of `tap_e2e` (`_files.py`, `_profiling.py`, `_settings.py`, …).

### Standalone watcher (`clients/watcher/`)

Python/Connect loopback back end and React/Bun page, talking `tap.watcher.v1`
(`clients/watcher/proto/watcher.proto`). The back end reads the daemon through
`WatchService.Watch` (daemon-wide activity: connections, attachments, logged calls) and
`WatchVideo`, `WatchLog` and `WatchPerformance`, plus `Info` / `ListDevices`; it creates no connection or attachment.

`host/core` owns passive scrcpy 4.1 framing/capture and the shared process clock;
`host/daemon/core/SharedVideo` owns per-serial bounded producers/readers and preroll;
`host/daemon/core/ActivityLog` the daemon-wide activity log behind `Watch`.
Public usage/limits: `docs/watcher/`; design/evidence: `.docs/shared-video.md`.

### Explorer (`clients/explorer/`)

Python/Connect loopback back end and React/Bun page like the watcher, talking `tap.explorer.v1`
(`clients/explorer/proto/explorer.proto`). The page calls `ReadHistory`, `GetEvidence` and `AppMapService`; only the crawler reaches a device. Record: `app-explorer-redesign.md`.

### Tests in the browser (`clients/test/`)

`tap-test ui` serves a page for the project in the current folder (`clients/test/proto/test_ui.proto`).
The page names tests, never commands: what is run is fixed at the start.

- A runner lists and runs the tests as a process of its own and appends events, one JSON object per
  line, to the file `TAP_TEST_EVENTS` names (`events.py`). `runner.py` holds the interface and the
  process; `pytest_runner.py` is the built-in one, with `_plugin/tap_test_reporter.py`; `config.py` reads
  `tap-test.toml`, which names the project's own command (`docs/test/runners.md`).
- Decided 2026-12-25: no JUnit support inside `tap-test`. A framework is an adapter outside the page. A
  server per framework was left out, because it must be started and kept alive; it can come later behind
  the same events if starting a runner proves too slow. `tap-test.toml` is read from the current folder
  only, since it names a command.
- `project.py` holds the list, the queue and the file watching.
- `attempts.py` builds a test's steps from `WatchService.Watch` and pairs each with the screens kept
  around it; `ReadHistory` gives the captures no event names. A step without a screen of its own
  shows the nearest kept one, marked as such.
- Runs started elsewhere in the same project appear too, since the pytest plugin reports them.

- One view of a run, `web/run`, serves the page and the file. `tap-test` compiles it into its page; its own build is
  one HTML file, which the daemon bundles and `SaveTest` fills (`TestFile.kt`, `TestRecords.kt`). So every client
  can save a run without carrying a page. The pytest plugin does it with `tap_run_file`, `tap-test` with **Save as file**.
- Decided 2026-12-25: the file's pictures are kept as they are, passwords included. The file says so and is not
  described as safe to share. Left out: covering password fields in the driver, and video in the file.

Not there yet: a JUnit runner (it also needs `BeginTest`/`EndTest` and source lines in the Kotlin SDK for
steps), and live video during a run.

