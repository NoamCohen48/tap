# Host daemon server (`tap serve`) and the `tap.v1` API

Status: implemented (`:host:daemon`, `contracts/proto/*.proto`). Revised 2026-09-26 for the
code-review fixes (token auth, `*Service` names, ownership checks, streamed install and
screenshot bytes, host-internal ops removed from the API). That revision passed the JVM suites,
the Kotlin fixture suite (13 tests) and the Python suite against the native image (49 tests),
and `host --no-reboot`, on emulator-5554 (API 34) and 85e49002 (API 29). The device wire protocol
is documented in `protocol-contract.md`.

## 1. Purpose

Every language binding needs the host session layer: the ADB control plane, driver install and
start, port forwarding, journals, machine-wide per-device locks, orphan recovery, quarantine
and the device list. That layer is implemented once, in Kotlin (`:host:core`), and exposed by a
small local daemon over gRPC. Every client, including the Kotlin SDK/JUnit extension, is a
generated client plus ergonomics. The server also owns the `DriverClient` connections, so
bindings never touch framing, HMAC, request IDs or blobs.

## API compatibility

`InfoResponse.api_compatibility` (field 9) reports the positive epoch from
`contracts/proto/API_COMPATIBILITY`, generated into both client bindings. Before opening a
connection (or resuming a held one), clients require an equal epoch, then apply the existing
minimum engine-version check. Zero/missing and different epochs fail with an actionable error,
even if the daemon is newer. `Info` itself remains available for diagnosis. Increment the epoch
for deliberate breaking server-API changes, not additive fields or ordinary releases. The
server-driver `protocol_version` is separate. Older clients predating the epoch check must be
upgraded alongside a breaking daemon.

## Daemon administration metadata

`ListConnections` is read-only: it does not renew held sessions. Each `ConnectionEntry` now
also reports creation and last-activity epoch milliseconds, in-flight calls and whether an
Observe stream is registered. "Sessions" in the daemon CLI means these client connections,
not the per-device wire session generations. Last activity is a call naming the connection
starting or finishing; an Observe heartbeat is not activity.

`DisconnectRequest.reason` is optional (empty retains `client request`), at most 512 characters
without control characters. The reason is delivered to observers and recorded in lifecycle
activity and daemon logs. Disconnect remains idempotent and uses the existing bounded,
concurrent cleanup path. `DisconnectResponse.cleanup_issues` maps serials to cleanup failures
or timeouts; a closed connection does not imply successful restoration or cleared quarantine.
`InfoResponse.administrative_disconnect_supported` advertises reason and cleanup reporting;
the CLI requires it before administrative closure, so an older daemon cannot silently drop
that information. Existing clients' plain Disconnect requests retain their behavior.

`InfoResponse.startup_options` and `startup_option_sources` expose only allowlisted daemon
startup configuration, never tokens. They are populated by the CLI launcher and allow
configuration inspection and preserving options across restart. Embedded/test daemons may
leave them empty. These additions do not change the compatibility epoch or device protocol.

## HistoryService: what happened, after detach and restart (`history.proto`)

The daemon keeps two kinds of **source** under `<server-dir>/history-logs` (0700 directories,
0600 files), redacted before they are written:

- a **device-log source** per attachment: the logcat lines, actions and markers of
  DeviceLogService below (`HistoryDeviceSource{connection_id, attached_device_id, serial}`);
- a **connection source** per connection: every call it made (`LoggedEvent`, with
  `indeterminate` for a call cancelled after admission and `attached_device_id` for the
  attachment it ran on) and every crash or ANR seen on its devices
  (`HistoryDeath{attached_device_id, serial, death: AppDeath}`), watched app or not, whether a
  call was running or not (`HistoryConnectionSource{connection_id}`), and, when an attachment asked
  for it, the screens around its inputs (`ScreenEvidence`, see EvidenceService).

Both follow one daemon-wide retention policy (`tap config logging-policy`: rolling age and
bytes, defaults 1 h / 256 MiB, a 1 GiB hard budget and a 256 MiB free-space reserve). Entries
are numbered per source (`sequence`) and stamped with the receipt time (`received_at_ms`) and
the daemon's monotonic clock (`received_monotonic_ns`, comparable within one
`HistorySource.clock_id`). A call's entry is written when it ends; `LoggedEvent.started_at_ms`
is when it began.

Calls are redacted with generated known-field-only copying (no reflection): unknown wire
fields, binary payloads and free-form failure text are not copied, sensitive text commands
redact their string selectors and arguments, clipboard strings are always withheld. A
`RedactLog` rule added later also rewrites that attachment's calls and deaths already kept, and
the structured screens (never the pictures). An attachment holds at most 4096 different literals;
a `RedactLog` or a sensitive text command past that is `FAILED_PRECONDITION` before anything is sent, because
the text would be readable in the log. Text is redacted before it is cut to a length limit.

Kept screens are files next to the segments, named by their SHA-256, so an unchanged screen or
picture is stored once per connection. They count in `retained_bytes` and in every limit. Outside
recordings they may use at most half of the policy's bytes, the least recently used going first;
their entries stay and say `EXPIRED`. At the hard budget or the free-space reserve the entry is
written without content and says `STORAGE_LIMIT`.

| RPC | Notes |
|---|---|
| `ListHistorySources(selection)` → `{sources[]}` | Kept sources, ended or not, with clock id, `closed`, `last_sequence` (the newest entry), bytes and `issues`. No ADB call, no session. |
| `ReadHistory(selection, from_time_ms \| from_marker \| from_entry, until_time_ms \| until_marker \| until_entry, step?, include_logs, log_filter, newest_first, limit, cursor?, include_learning)` → `{sources[], entries[], issues[], page}` | One page, oldest first unless `newest_first` (then with `limit` the most recent entries of the range). Order: `received_at_ms`, then `source_id`, then `sequence`. Selection lists AND together, values within a list OR; `serials` also limits calls and deaths to those serials; `recording_id` clips every source to the recording's spans. Times are inclusive / exclusive Unix ms. A marker bound is the exact position of a newest marker with that name (included), resolved within the selection: each serial contributes its newest one across its attachments (an old, detached attachment of the same device does not); with several devices the earliest of their newest markers starts the read and the latest ends it; `NOT_FOUND` / `UNKNOWN_LOG_MARKER` when no selected device has one. Only the stored, redacted spelling of a name matches; `from_entry` / `until_entry` (`source_id`, `sequence`) name one marker exactly, and its source need not be selected. Entries in the marker's millisecond are ordered by source id, then sequence, so some of them fall before it. Without an end the read ends at its first page's request time (`page.through_time_ms`). `step` keeps, within the read's bounds, the calls of that step, the deaths and gaps received from the start of its first call to the end of its last, and each device log from the step's first action to its last; a call or action of another step ends such a run, so a reused step name makes several runs without the steps between them. Without `include_logs` only calls, deaths and gaps are read; `log_filter` without it is `INVALID_ARGUMENT`. Line filters (`packages`, `min_priority`, `tags`, `message_regex`, `exclude_actions`, `include_driver_lines`) never drop gaps, calls or deaths; `packages` matches the names saved with each line while its device was attached, and lines saved without them are returned with a `PACKAGE_UNKNOWN` issue. `limit` 1..5000 (0 = 200), and a page is also cut at 3 MiB. Continue with `cursor` = `page.next_cursor` (empty: done), sent alone or with the first page's request unchanged, `limit` excepted; anything else is `INVALID_ARGUMENT`. Entries carry no cursor of their own, and a page has only `next_cursor`. Cursors (at most 64 KiB raw, so they fit one command-line argument; at most 512 sources) are AES-GCM sealed with a key in the state directory and bind the selection, filters and each source's end, so paging never sees entries that arrived later; a cursor of an older daemon is `INVALID_ARGUMENT`. Only the segment files that overlap the time range are read. Screens that were read only to learn an app (`ScreenEvidence.learning_only`) are left out unless `include_learning` is set. |
| `StartHistoryRecording(connection_id, name)` → `{recording}` | Keeps the connection's sources from now on past the rolling policy, including devices attached later (their span starts at their first entry). Name: 1..80 ASCII letters/digits/dots/dashes/underscores, unique per connection (two connections may both use `checkout`). An attachment opened with `capture_logs = false` has no device-log source, so the recording keeps only its calls and deaths. `NOT_FOUND` for a closed connection; a duplicate name or too little storage is `FAILED_PRECONDITION`. No capture restart. |
| `StopHistoryRecording(recording_id)` → `{recording}` | Ends every span, also after the connection ended. Calls still running get a `gap` entry in the connection source. Stopping again returns the same recording. |
| `ListHistoryRecordings(connection_ids[])` → `{recordings[]}` | Including open ones; empty = all. |
| `DeleteHistoryRecording(recording_id)` → `{}` | Only a stopped recording (`FAILED_PRECONDITION` otherwise). Retention may then remove its entries; separately saved files are untouched. |

`HistoryRecording` has its id (used by every control and by `HistorySelection.recording_id`),
connection, name, start and stop time, one `HistorySpan{source_id, after_sequence,
through_sequence?}` per source, `issues` and `retained_bytes` (segment bytes, possibly shared
with other sources, so deleting can free less). A missing id is `NOT_FOUND` /
`DAEMON_PRECONDITION` with detail `UNKNOWN_HISTORY_RECORDING`. A daemon restart stops an open
recording with an `INCOMPLETE` issue. Recordings bypass the rolling policy, never the hard
budget or the free-space reserve. A recording also stops when its connection closes, after the
connection's devices detached, so it can be deleted. A source whose capture already failed
joins a new recording anyway; its error is that source's `INCOMPLETE` issue, as for a device
that fails later. A recording's issues name their source (`source_id` empty only for the
recording's own, such as a restart).

Missing evidence is reported in exactly one of two ways. A **`gap` entry** sits in time order
where capture stopped and resumed: the device disconnected, logcat restarted, the crash
follower caught up, a connection closed or a recording stopped with calls running. A
**`HistoryIssue{source_id, kind, message, missing_entries}`** reports loss without a position:
`EXPIRED` (retention removed entries the read asked for: on the first page when a time or marker
start, or a recording's span, begins before the oldest kept entry and the source lost entries
received at or after that start, per source's `removed_at`; entries in the bounds hidden by the
age limit inside a still-kept file, with their count; entries removed while paging that the
read had not passed yet, with their count. A read without a start begins at the oldest kept
entry and reports none for that), `UNAVAILABLE` (a requested or recorded source is not kept or
could not be read), `INCOMPLETE` (the daemon could not keep everything: a storage limit or
failure, a torn write, or kept entries withheld because a redaction could not be applied to
them, which the read then leaves out) and `PACKAGE_UNKNOWN`. A read reports each issue once, in
`ReadHistoryResponse.issues`; its `sources[]` carry none, and their `last_sequence` is the read's
fixed end per source. Driver lines are recognised by package or, for lines saved without
packages, by the driver's `Tap` tag. Issue messages are short and redacted, never traces or command output.

**Access.** The daemon token grants every source and recording of the daemon. A connection id
selects whose activity to read; it is not the caller's identity. Names are scoped per
connection to keep parallel test workers apart, not to keep token holders apart.

The private file format (`host/daemon/src/main/proto/retention.proto`,
`tap.daemon.storage.v1`) is generated in `:host:daemon` only, so it is neither published with
`tap-schema` nor bundled in the driver. It embeds tap.v1 `LogLine`, `LogAction`, `LoggedEvent`
`HistoryDeath` and `ScreenEvidence`; a breaking change to one of those must keep decoding kept segments or
report their sources `UNAVAILABLE`. Remaining evidence boundaries:
[debugging gaps](history-debugging-gaps.md).

## Device capability discovery

`DeviceService.GetDeviceCapabilities` takes the owning `client_connection_id` and
`attached_device_id`. `capabilities.proto` defines 95 operation IDs, typed status/reason /
requirement enums and entries sorted by ID, including unsupported operations. A known ID
missing from a response maps to UNKNOWN in the SDKs; future numeric IDs remain in entries
with their raw IDs preserved. This additive RPC does not change the compatibility epoch or
device wire protocol.

The host-core catalog covers Command operations, DeviceService device actions and AppService
lifecycle operations, plus meaningful API-dependent variants. Control-plane calls,
synchronization, app-private-data discovery, event logs and watchers are explicitly outside
this catalog. Coverage tests compare the classifications with command/RPC definitions.

Statuses are SUPPORTED (known prerequisites met), CONDITIONAL (a named prerequisite remains),
UNSUPPORTED (known blocker) and UNKNOWN (required facts unavailable). They are eligibility,
not a guarantee of matching, reachability, Android acceptance or transport success. Reasons
and requirements are typed; detail is explanatory only. Execution guards remain authoritative;
no automatic preflight, fallback, retry or test skipping is introduced.

Discovery reads the authenticated driver's handshake API level and negotiated capabilities,
plus the recorder's configured host executable presence. No driver command, ADB call, hierarchy
dump, permission grant, setting mutation or child process is sent. Host executable presence is
refreshed per call, with PATH search capped at 128 entries. Missing scrcpy blocks recording;
inspection failure is UNKNOWN. Presence alone leaves recording CONDITIONAL: compatible
scrcpy, device encoders and capture access are not probed. Element action requirements and
permission choices are not inferred from Android version alone. See `device-capabilities.md`
and the public [guide](../docs/guide/capabilities.md).

Performance capture adds `CAPABILITY_PERFORMANCE_FRAMES` (104, CONDITIONAL on
`CAPABILITY_REQUIREMENT_ANDROID_RENDERED_UI`: SurfaceView/TextureView/GL content draws no gfxinfo
frames), `CAPABILITY_PERFORMANCE_MEMORY` (105), `CAPABILITY_PERFORMANCE_PROCESS` (106) and
`CAPABILITY_STOP_PERFORMANCE_CAPTURE` (107, CONDITIONAL on
`CAPABILITY_REQUIREMENT_PERFORMANCE_CAPTURE_ACTIVE`). Frames need API 23+, which every driver
already does.

System traces add `CAPABILITY_SYSTEM_TRACE` (108, API 29+) and `CAPABILITY_STOP_SYSTEM_TRACE`
(109, CONDITIONAL on `CAPABILITY_REQUIREMENT_SYSTEM_TRACE_ACTIVE`). `AppService.LaunchReports` is
`CAPABILITY_LAUNCH_REPORTS` (110). Heap profiles in a trace are `CAPABILITY_NATIVE_HEAP_PROFILE` (112, API
29+) and `CAPABILITY_JAVA_HEAP_GRAPH` (113, API 30+), both CONDITIONAL on
`CAPABILITY_REQUIREMENT_PROFILEABLE_APP`. `StartAppProfile` is `CAPABILITY_CPU_PROFILE` (114) and
`CAPABILITY_METHOD_TRACE` (115), API 29+, CONDITIONAL on `CAPABILITY_REQUIREMENT_PROFILEABLE_APP`;
`StopAppProfile` is `CAPABILITY_STOP_APP_PROFILE` (116), CONDITIONAL on
`CAPABILITY_REQUIREMENT_APP_PROFILE_ACTIVE`. `DumpHeap` is `CAPABILITY_HEAP_DUMP` (111, API 29+,
CONDITIONAL on `CAPABILITY_REQUIREMENT_DEBUGGABLE_APP`: Tap cannot tell before the dump whether
the app, or the build, allows it).

## Bulk element reads

`Command.snapshots` (field 51, `Snapshots`) is an additive read-only command through
`DeviceService.Execute`. Its selector must not use `first` / `at` (`INVALID_REQUEST`).
`CommandResult.snapshots` (field 19, `ElementSnapshotList`) contains repeated `elements` using
existing `ElementSnapshot` values, including `checkable`, `checked`, `enabled`, `selected`,
`editable` and `web` (part of a web page; also on `ScreenNode`).
Capability discovery lists `CAPABILITY_SNAPSHOTS` (91).

Each call resolves afresh once, in the same scope and accessibility order as singular reads:
service window order, then post-order inside each window, not visual or backing-dataset order.
No matches returns an empty list. There is no auto-scroll, wait for matches, hierarchy dump,
persistent handle or atomic-UI guarantee. Staleness fails the entire read with
`STALE_BEFORE_INPUT`; no partial success or internal retry. More than 1000 matches or a list
over 1048576 serialized bytes returns `PAYLOAD_TOO_LARGE`, never a truncated list. The timeout
bounds the read rather than waiting for content to appear.

## Scroll observations

`CommandResult.scroll_observation` (field 21, outside the outcome oneof) optionally accompanies
the `done` outcome of `scroll` and `fling`. `movement` is UNKNOWN / MOVED / UNCHANGED; `edge` is UNKNOWN /
REACHED / NOT_REACHED (zero is unknown for both). Older drivers omit it; SDKs map missing or
unrecognized evidence to unknown. No new command or mandatory capability is needed.
The SDKs read the edge as a tri-state `canScrollMore` / `can_scroll_more`; unknown is null.

A fling is observed until, for 300 ms, the target has sent no scroll event (views throttle them to
one per 100 ms and always send the last position) and its first and last child have not moved, at most 5 s and never past the deadline. Content
still moving then reports its movement and an unknown edge.

The driver shares the accessibility listener with toast capture and observes only scroll events
whose source equals the command-local resolved target and whose event timestamp is not older
than observation start. The latest usable directional offset/max establishes edge evidence;
nonzero API 28+ directional deltas (except Android's unset -1) establish movement. Zero/missing
deltas never establish unchanged. Zero max offsets remain unknown; item indices alone are not
used because reverse layouts and partial rows do not establish a physical edge. After the input the
target's directional scroll actions add edge evidence: the command's direction offered is
NOT_REACHED, only the opposite one offered is REACHED, neither is nothing; a position that
disagrees with them leaves the edge unknown. Nothing is inferred from UiAutomator's Boolean, absent
events, or `SCROLL_FORWARD`/`SCROLL_BACKWARD`, which name no axis. Evidence is best-effort:
event delivery can lag; nested/unattributable sources are ignored. Input mechanics are unchanged.

Python/Kotlin `Element.scan` compose existing snapshots and scroll commands on the client,
with mandatory item/scroll/time budgets, explicit deduplication keys and stop reasons. They
start at the current position, collect the final observed viewport, and never promise dataset
completeness. See `bounded-scanning.md` and the public gesture guide.

## Counted touch commands

`Command.multi_tap` (field 47, `MultiTap`) and `Command.hold` (field 48, `TimedPress`) are
additive mutations returning `done`. Multi-tap count is 1..100, release-to-press interval
40..1000 ms (default 100), including 50 ms per tap; total at most 30000 ms. Timed press
holds for 1..30000 ms. Both resolve one selector once, check reachability and the remaining
deadline before the mutation gate, and touch the element's own display. They never replay input.
New operations (not fields on old tap messages) ensure an old implementation rejects the
request rather than silently injecting a single/default-duration tap. See `protocol-contract.md`.

## Tap outside a panel

`Command.tap_outside_panel` (field 50, `TapOutsidePanel`) is an additive mutation returning
`CommandResult.outside_touch` (field 18, `OutsideTouch`: the point and a description of the
panel and side). A new operation rather than a field on `Tap`, so an older driver rejects it as
unsupported instead of tapping the node's centre. Refusals are `NOT_INTERACTABLE` with detail
`NO_OUTSIDE_POINT` or `TOUCH_REACHES_BELOW`, both before input; `GetDeviceCapabilities` lists it
as `CAPABILITY_TAP_OUTSIDE_PANEL`. Design and evidence:
`.docs/tap-outside-panel.md`; wire semantics: `protocol-contract.md`.

## 2. Process model

```text
pytest / script  --gRPC (loopback, bearer token)-->  tap serve  --ADB + TAP1-->  driver  -->  AUT
JUnit (Kotlin)   --gRPC (loopback, bearer token)-->  (same server, same devices)
```

- `tap serve [--port N] [--state-dir DIR] [--adb PATH] [--driver-apk APK --driver-test-apk APK] [--driver-idle-timeout-ms N]`
  - Its own files are in `<state-dir>/epoch-N/`, N being its API epoch; `<server-dir>` below. Servers of other epochs
    run beside it (`daemon-startup.md`).
  - Takes an exclusive lock on `<server-dir>/daemon.lock`. If another server holds it, `serve`
    exits 3. One server per state dir and epoch.
  - Binds `127.0.0.1` only.
  - Generates a random per-instance token (32 bytes, hex).
  - Writes `<server-dir>/daemon.json` = `{"port","pid","token","daemonVersion","adb"}`
    atomically, mode 0600.
  - On exit it removes the descriptor only if it still carries its own token.
  - The state dir defaults to `TAP_STATE_DIR` or `~/.tap`. Journals and device locks live in
    `<state-dir>/sessions`, the same root the `host` validation executable uses.
  - Options are validated per command, and unknown or repeated options are rejected. The two
    driver APK flags go together: they replace the bundled driver with a local build.
- `tap start [same options]` is the only thing that spawns a server; **clients never start one**
  (`daemon-startup.md`).
  - If a live, token-verified server is running, it prints `running 127.0.0.1:PORT pid=…` and
    spawns nothing. An older version is asked to `StopIfIdle` and replaced, or, in use, named with its clients (exit 1).
  - Otherwise it re-executes itself as `serve --port N` detached, with output to
    `<server-dir>/daemon.log` (0600). The re-exec forwards the JVM's own arguments.
  - It then polls an authenticated `Info` until that answers, the child exits, or 30 s pass.
  - If the child lost the lock race to another `start`, it waits for the winner and reports it.
- `tap status` prints `running 127.0.0.1:PORT pid= version= adb=` and never the token, or exits 1.
- `tap stop` signals the pid only after an `Info` authenticated with the descriptor's token
  answered. Otherwise nothing is signalled, so a recycled pid is never killed; the descriptor is
  removed only when `daemon.lock` is free. While a daemon holds the lock (stopped, stuck, slow) it
  stays, and `tap stop` exits 1.
- `tap version` / `--version`; root and per-command help are side-effect-free stdout/0.
- `tap devices [show SERIAL]`, `tap sessions [show ID]`: direct authenticated, passive RPC
  inspection. No dependency on or forwarding to `tap-agent`. `sessions close ID --force`
  sends an administrative Disconnect reason and reports cleanup issues, including exit 1
  after a completed close with failed cleanup. No retry on transport loss.
- `tap restart [startup flags] [--force]`: refuses active connections without force,
  preserves the running startup options and accepts explicit overrides. Its guard is a
  preflight rather than an admission fence; coordinate with other clients. It refuses older
  daemons that do not report startup settings rather than silently losing configuration.
- `tap status|devices|sessions --watch [--interval SECONDS]`: repeated independent passive
  snapshots, including failures; `--json` emits newline-delimited objects with `observed_at`.
  Non-watch inspection, details, administrative closure, doctor and config support JSON too.
- `tap logs [--tail N] [--follow]`, `tap config show`, `tap diagnostics --out PATH`,
  `tap completion bash|zsh|fish`: local log inspection, allowlisted configuration provenance,
  a new owner-only diagnostic ZIP, and static completions. Diagnostics excludes descriptors,
  environment dumps, journals and arbitrary log payloads; it copies only recognized lifecycle
  timing lines from a bounded tail. It works with a stopped daemon. Public behavior and
  examples: `docs/guide/server.md`; parser decision: `.docs/cli-parsing.md`.
- Like the ADB server, a started daemon stays up until `tap stop` and every client may share
  it. The clients expose the pair as `TapDaemonProcess.start()/stop()` (Kotlin) and
  `tap.start_daemon()/stop_daemon()` (Python). The test runners run it around a whole run when
  told to (`tap.manageDaemon` / `tap_manage_daemon`), and stop only a server they started.
- **Authentication:**
  - Every RPC must carry `authorization: Bearer <token>`. `TokenAuthInterceptor` rejects
    anything else with `UNAUTHENTICATED`, comparing in constant time.
  - Clients read the token from `epoch-N/daemon.json` in the same state dir, or from `TAP_TOKEN` /
    `tap.token` together with an explicit endpoint.
  - The descriptor is owner-only, so another local user cannot drive the devices. The
    per-session driver secret never leaves the server.
- **Driver APKs:**
  - The driver APKs are embedded as resources and extracted at start to
    `<state-dir>/driver/<DRIVER_APK_BUILD_ID>-<first 12 hex of the SHA-256 of both APKs' digests>/`
    (`DriverApks.extractBundled`), so daemons of different builds sharing a state directory
    never write to each other's files. A file already there with the right digest is kept; any
    other is replaced by an atomic move. Old build directories are retained, since another
    daemon may still use them; after stopping all daemons using that state directory, `driver/`
    is safe to delete and is recreated at the next start.
  - Every attachment, unless the client passes `skip_driver_install`, compares the SHA-256 of
    the APKs installed on the device with the daemon's (bundled, or `--driver-apk` /
    `--driver-test-apk` hashed from disk at each attach) and installs them within that
    attachment when either differs, is missing, is split, or cannot be read. There is no
    per-daemon "already installed" cache. The check runs under the per-serial lock
    (`DeviceSessionConfig.installDriver`), so it sees the device the session then uses.
  - The device digests come from `pm path` + `sha256sum` for both packages in one serial-specific
    shell (`AdbPackages.installedApksSha256`), with independent status/framing for each package; where
    `sha256sum` is missing or fails (older Android), each APK is pulled and hashed on the
    host. Both `isInstalled` and the digest check accept a blank exit-1 `pm path` as absence;
    any other nonzero listing status is an error that triggers the install. The reason is logged
    (`installing the driver on <serial>: …`). Cancellation, an uncertain ADB reap and a gated
    runner instead abort startup unchanged: reap uncertainty must reach the session's quarantine
    handler, never trigger an install beside an unreaped child.
  - A version string cannot do this: a different build of the same version (an emulator
    snapshot restored with an older driver, another daemon's build) reports the same
    `versionName` and handshake build id.
  - Clients never send host paths: there is no per-attach APK override.
- **Bounded driver reuse:** `--driver-idle-timeout-ms N` defaults to 60000 ms. Set 0 to disable
  reuse or choose 1000..300000 ms. Restart the daemon to change it: `start` never changes an already-running
  server's configuration. AUTO attachments may reuse only this daemon's verified clean runtime;
  COLD attachments start fresh and stop on detach, independently of APK checks. Inspection,
  startup overrides, poison, unresolved work, failed restore and synchronization sessions do
  not park. Every attachment still gets a fresh generation/secret and holds the serial lock
  only until its complete restoration. The idle process has no automation connection or input
  pipeline and exits by itself 10 s after the server's deadline, in case the server is gone. Host eviction and shutdown honor the serial
  lock and exact process/forward identity. `runtimeIdle` in a CLOSED empty journal identifies
  this state; credentials are never persisted. A changed rotation baseline forces cold startup.
  See `fast-attach.md`, `pool-and-leases.md` and protocol 5.2's authenticated PARK handshake.
  `tap doctor` does not call a verified clean idle process/forward an abandoned session.
- `adb` is resolved from `--adb`, `TAP_ADB`, or `PATH`. Every ADB call is serial-specific.
- **Builds:**
  - `:host:daemon:installDist` produces the JVM distribution (`host/daemon/build/install/tap/bin/tap`).
  - `:host:daemon:nativeCompile` produces the GraalVM native image
    (`host/daemon/build/native/nativeCompile/tap`). `--install-exit-handlers` makes SIGTERM
    (`tap stop`) run the same bounded restoration/cache-cleanup hook as the JVM. Native CI and
    release smoke assert that stop removes the owned descriptor; device validation also checks
    idle processes/forwards, rather than accepting process exit alone.
  - Reachability metadata lives under `host/daemon/src/main/resources/META-INF/native-image/`.

## 3. API (`contracts/proto/`, package `tap.v1`)

The proto files are the single source of truth. Kotlin stubs are generated at build time, and
Python stubs are generated by `clients/python/scripts/gen_stubs.py` and committed. The file map
is in `contracts/api/README.md`. Every RPC has its own `<Rpc>Request`/`<Rpc>Response` messages
(buf `STANDARD` lint; only `ENUM_VALUE_PREFIX` and `PACKAGE_DIRECTORY_MATCH` are excepted).

### ClientConnectionService: client identity and liveness

| RPC | Semantics |
|---|---|
| `Connect(name, hold?)` → `client_connection_id` | A connection is one client process. Every attached device belongs to it. With `hold{idle_timeout_ms}` (1 s..24 h) it is a **held** connection (`agent-surface.md`): no Observe stream (opening one is `FAILED_PRECONDITION`), not reaped by the 30 s observe grace, ends on `Disconnect`, daemon shutdown, or `idle_timeout_ms` after the last call that named it; a recording with a `max_duration_ms` counts as use until its duration has passed, one without does not. A held connection's name must be non-blank and unique among held connections (`FAILED_PRECONDITION`, `DAEMON_PRECONDITION`). |
| `Observe(client_connection_id)` → stream `ObserveResponse` | Liveness. Events are a `oneof`: `observing` first, then `heartbeat` every 15 s (idle-proxy traffic, not a death detector). A daemon-side disconnect (Disconnect, reaping, shutdown) sends `closing{reason}` and completes the stream normally. **When the stream ends for any reason, the client is disconnected** and every owned device is detached. A second concurrent Observe is `FAILED_PRECONDITION`. |
| `Disconnect(client_connection_id)` → `{attached_devices_detached}` | Explicit teardown. |
| `Info()` | Daemon version, host build id, protocol version, adb path, state dir, `driver_available`, `pid`. |
| `StopIfIdle()` → `{stopping, connections}` | Without connections the daemon refuses new ones from that moment and ends after the answer; otherwise it returns them and nothing changes. `tap start` of a newer version takes over with it. |
| `ListConnections()` → `repeated ConnectionEntry` | Every live connection: id, name, `hold` when held, `idle_ms` since the last call naming it, and its attached devices (id, serial, generation, evidence policy). How a later process (`tap` CLI) finds a held connection by name. |
| `Events(client_connection_id, after_seq)` → `{repeated LoggedEvent events, dropped}` | The connection's event log (`event_log.proto`), events with `seq > after_seq`, oldest first. Kept for every connection while it lives, the last 2000 (`dropped` counts evictions). Logged: every `Execute` except `device_info` / `dump_hierarchy` (the command as sent, except that a `sensitive` `SetText` / `TypeText` is logged without its `text`), and install / uninstall / force-stop / clear-data / grant / revoke / launch / cold launch / foreground / open link (`AppCall{operation, package_name, activity?, permission?, timeout_ms?, uri?, any_app?, extras}`), each with serial, start, duration, and `error` (driver `Error`) or `failure` (the RPC's `Failure`). Calls rejected before admission (invalid argument, unknown or foreign device) are not logged. Admitted cancelled calls remain indeterminate. Renews a held connection. Unknown connection: `NOT_FOUND`. |

**Tests** (`test.proto`, `TestService`). A runner's plugin calls `BeginTest(client_connection_id,
attached_device_ids, test{id, display_name, project, run_id})` when a test has its devices and gets a
`test_attempt_id`; `EndTest(…, test_attempt_id, outcome, failure?)` when it gives them back. Calls on
these devices that start in between carry `LoggedEvent.test_attempt_id`, and `Watch` reports
`test_started` and `test_finished`. A device that begins another test leaves the first, and a test
whose connection ends is ended by the server; both end as `INCOMPLETE`. The outcome is the runner's.
Reporting is best effort: a plugin never fails a test over it.

`SaveTest(test_attempt_id, outcome?, failure?, failure_text, sources)` streams an ended test as one HTML file: the
calls, the kept screens and their trees, the log of its apps, the failure, and the code the runner sends,
since the daemon reads no project files. The page (`web/run`) is bundled in the daemon like the driver, and the
file is that page with a gzipped `TestRecord` in it. Its content security policy allows no request. At most
25 MB: the pictures of the oldest calls go first, and `TestRecord.omitted` says so. Pictures are not redacted, so the file warns
about passwords; texts are masked as in the history, with the secrets of all the test's devices together, before they are cut. `NOT_FOUND`: the daemon does not know the test (it
remembers the newest 500 until it stops). `FAILED_PRECONDITION`: the test still runs, or the daemon was built without the page.

**Source lines.** A client may send the header `tap-source-bin`, a serialized `SourceStack`: up to 8
lines of the caller's project that made the call, innermost first, relative to the project. The daemon
copies it to `LoggedEvent.source`. `LoggedEvent.result` is what a read returned, in one line; `LoggedEvent.target` is what an input aimed at,
for clients that follow a run live (`ScreenEvidence.target` is set only in history).

**Steps.** A client may send the header `tap-step: <id>` (1 to 64 of `A-Z a-z 0-9 . _ -`; a
malformed one is `INVALID_ARGUMENT` before anything runs) with any call. The daemon copies it to
`LoggedEvent.step` and to the `LogAction.step` of the device log entries the call caused, so a
client that keeps its own record of steps (an agent's commands, a test's lines) stores the same
id and matches the three by it. For a driver command the daemon learns the request id when the
command is sent and stamps the driver's `>` / `<` lines by it; a line that arrived before that
is stamped in place, so a read is exact while a follower may have got that one entry without
its step.

`LoggedEvent` also carries optional `started_monotonic_ns` / `finished_monotonic_ns`
and a `clock_id`. Start is measured at logging-wrapper entry, after validation and before constructing
the event/invoking its block. End is measured after outcome classification, immediately
before appending the event, not after gRPC response delivery. These include the block's
queue/transport waits in `:host:core`'s process-local `MediaClock`; duration is their
nanosecond difference rounded down to milliseconds. They are **not** device execution
or capture times. Compare them with video receipt only when clock ids match. Older
daemons omit these fields; never infer monotonic alignment from epoch start/duration.
A restarted process has a new clock id. Cancelled calls remain unlogged.

A connection whose Observe is not open 30 s after `Connect` is reaped. A client that crashes
between Connect and Observe therefore cannot leak a connection.

### DeviceService: inventory and attached devices

There is no lease RPC. A device is in use exactly while an attached device's `DeviceSession`
holds its per-serial file lock (`<state-dir>/sessions/<serial>.lock`, `pool-and-leases.md`).
Roles, device choice and multi-device ordering are client concerns.

Every call on an attached device names the owning `client_connection_id`. A call from another
connection is `PERMISSION_DENIED`, and an unknown id is `NOT_FOUND`.

| RPC | Semantics |
|---|---|
| `ListAvds` | Lists the Android Virtual Devices provisioned on the daemon host. |
| `StartEmulator`, `WaitEmulatorReady`, `StopEmulator` | Explicit lifecycle for an existing AVD and an explicit even console port. A caller-generated UUID identifies the launch. Readiness requires Android boot completion and the package manager. Stop targets only the process launched under that UUID and acquires the attachment's serial lock. |
| `ListDevices()` → `repeated DeviceEntry` | Every device ADB lists. Its `state` is one of: <br>• `DEVICE_FREE` <br>• `DEVICE_LEASED`, with `client_connection_id` when the holder is this daemon <br>• `DEVICE_QUARANTINED`, with `quarantine_reason`, and `retry_on_attach` when the only problem is saved device settings that did not read back (attach writes them again first); an unreadable journal is quarantined with reason `journal unreadable: …`, which for an open session's journal with fields this engine does not know (another Tap engine wrote it) says `written by another Tap engine (fields …)`; a closed one with such fields reads as usual <br>• `DEVICE_UNAUTHORIZED` <br>• `DEVICE_OFFLINE`, which also covers any other non-`device` ADB state <br>An online device also has `properties` (`api_level`, `manufacturer`, `model`, `emulator`), from one `adb shell getprop` read the first time the daemon lists the serial and kept while it stays online (a serial that drops off the online list is read again when it returns); a device that does not answer is listed without them and read again on the next call |
| `Unquarantine(serial)` → `{was_quarantined, quarantine_reason, cleaned, remaining}` | Puts a `DEVICE_QUARANTINED` device back in service, for a person who has checked it (or an agent acting for one); needs no client connection. Under the per-serial lock, taken without waiting (another holder: `FAILED_PRECONDITION` / `DEVICE_BUSY`), it reads the boot id (an unreachable device fails here, unchanged), retries the cleanup (driver force-stop and verify, removal of every forward to the reserved device ports, the journal's saved state written back), then writes a CLOSED journal whatever the retry managed: `remaining` lists what it could not put right. An unreadable journal, or an open one another Tap engine wrote, is preserved as `.corrupt-<ms>.json` first. A device that is not quarantined is left alone (`was_quarantined=false`). `tap unquarantine --serial S` runs the same in-process. |
| `Attach(client_connection_id, serial, skip_driver_install?, default_timeout_ms?, lease_timeout_ms?, inspect_quarantined?, capture_logs?, driver_start, evidence?, learn?, alternative_serials[])` → `{attached_device_id, serial, generation, device_info, quarantine_reason?, driver_reused?, learned_packages[]}` | A quarantined device is refused (`DEVICE_QUARANTINED`) unless it is `retry_on_attach` and its restore now reads back, or `inspect_quarantined` is set: then recovery stops its driver and drops its forward, and the attachment works as usual (screenshots, snapshots, commands, settings), starting with the quarantine's unrestored saved state so detach puts back the values from before it. The journal records `inspectedQuarantine` while it runs (ListDevices: `DEVICE_QUARANTINED`, `under_inspection`, the holder's `client_connection_id`), `quarantine_reason` in the response says why, and detach (or recovery after a crash) writes QUARANTINED again with that reason; a new cleanup failure is quarantined with both. Only `Unquarantine` lifts it. A retryable quarantine whose retry still fails attaches as an ordinary session over the same saved state; a quarantine waiting for a reboot reset is still refused. Takes the per-serial lock. If it is held, the call fails `FAILED_PRECONDITION` at once, or waits up to `lease_timeout_ms` and then fails `DEADLINE_EXCEEDED`. With `alternative_serials` it takes the first free one of all of them, passes over quarantined ones and, when none is free, waits for whichever comes free first (`TapDaemon.attachFirstFree`). It checks/installs the driver if needed, starts it or verifies and reuses a clean runtime, and returns `DEVICE_INFO`. `driver_start` is UNSPECIFIED/AUTO (daemon default, reuse only when enabled) or COLD (fresh process, stopped on detach); unknown enum values are INVALID_ARGUMENT. `driver_reused` is explicitly true/false for a new attachment; absent on older servers and on client-side resumed handles. An attached device names no app: app calls carry their `package_name`, and selectors their package predicate. If that first query fails, it detaches before returning. `default_timeout_ms` (absent = 10 s) applies when a `Command.timeout_ms` is absent. |
| `Execute(…, command, evidence?)` → `{result: CommandResult}` | One protocol request. **Driver failures are data**: `outcome = error {code, detail?, message?, match_count?, last_state?, condition_holds[], narrowing?, app_death?, package_name?}`. Transport loss after transmission is also data: `TRANSPORT_LOST`, or `INDETERMINATE` for a transmitted mutation. Nothing is ever replayed. Cancelling the gRPC call forwards a protocol `CANCEL`; the driver honours it only before the mutation gate. A failure a watched app's death explains becomes `AUT_CRASHED` / `AUT_ANR` with the death in `error.app_death`, and a wait (`wait_visible`, `wait_gone`, `wait_app_visible`, `wait_screen_stable`, `wait_state`, `wait_reachable`, `wait_permission_prompt`, `await_toast`, `await_notification`) is ended by a watched death logged while it runs (`CANCEL`, then detail `CANCELLED`); see `ListAppDeaths`. A `NOT_FOUND`, or a `WAIT_TIMEOUT` that saw nothing, becomes `AUT_NOT_INSTALLED` with `error.package_name` when a package the command names (as below, or the package filter of a toast or notification command) is not installed; the server runs `pm path` only after such a failure, for at most 2 s, and after `AUT_CRASHED` was ruled out. A command whose selector names a package (an exact `PROPERTY_PACKAGE_NAME` match at the top level or in its `all_of`), or a `wait_app_visible` / `wait_screen_stable`, watches that package from then on. |
| `ListAppDeaths(…, after_sequence, package_name?, sequence_only?, settle_ms?, wait_ms?)` → `{deaths[], last_sequence}` | The crashes and ANRs Android logged since the attachment opened (`AppDeath`: sequence, kind, package, process, pid, device time, exception class, message, stack trace, `watched`, `handled`), oldest first, the newest 256 kept. The daemon follows `logcat -v epoch -b events -b crash` (`am_crash`, `am_anr`, `AndroidRuntime`, `DEBUG`, `libc`) for the attachment's lifetime, so this reads its record, not the device; while that child is down (it restarts from its last line, backing off to 30 s) the call first reads the same lines once, within 2 s. A package is watched from an app call that starts it (`launch`, `cold_launch`, `foreground`, `open_link`) or the first command whose selector names it; watching catches up on the log first, so earlier deaths are not `watched`. `sequence_only` returns only `last_sequence`, for a client marking "from here". `settle_ms` (0 to 5000) first waits until that long after the attachment's latest input ended (a mutating `Execute` or an app call), because Android logs a crash 10–200 ms after the input that caused it; no wait when that has passed or nothing is watched. `wait_ms` (0 to 600000) first waits, when no death after `after_sequence` is recorded yet, until one is (of any app) or the attachment ends (the call then fails as for an unknown device); a waiting call does not count as use of a held connection, so a background waiter (`tap-agent deaths --wait`) never keeps an idle session alive. Readable after the driver is lost. Not logged in the event log. |
| `AcknowledgeAppDeaths(…, sequences[])` → `{}` | Marks those deaths `handled`: a client took them (a block that caught or expected them, an end-of-test check), so they explain no later failure and end no wait, like one an error already carried. Unknown sequences are ignored. Readable after the driver is lost. |
| `Screenshot(…, timeout_ms?, element?, include_snapshot, format)` → `{image, format, sha256, width?, height?, geometry?, snapshot?}` | The verified image bytes: a PNG, or a JPEG when `format` asks for one. The answer's `format` is what the driver encoded. `element` uses Tap's single-target selector rules and crops on the driver. `include_snapshot` returns the full image with a new ref snapshot from its paired hierarchy. Choose at most one option. Both return current-orientation default-display geometry with exclusive right and bottom edges. A crop includes the unclipped target bounds. A frame with an empty crop, incompatible geometry, or an observed change between the pre- and post-capture observations fails with `ARTIFACT_TRANSFER_FAILED / INVALID_SCREENSHOT_FRAME`. Android supplies the hierarchy and pixels separately, so the check detects changes visible in the observations. The server takes no host path. |
| `DriverLog(…)` | The instrumentation's stdout ring buffer (last 2 000 lines). |
| `DeviceLogs(…)` → `{logcat, logcat_truncated, crashes, activities, windows}` | Failure evidence from the device itself, each part within 20 s or three quarters of the call's remaining deadline, whichever is shorter (a part that fails or runs out of time holds `<unavailable: …>`). `logcat` is the attachment's captured device log (DeviceLogService below) as text, one entry a line: a log line as `<device epoch s.ms> <uid> <pid> <tid> <P> <tag>: <message>`, a marker, action or gap after `──`; newest 4 MiB, `logcat_truncated` also when the buffer had already forgotten its start. With `capture_logs = false` it is `logcat -d -v threadtime` of `main`/`system`/`crash` since the attachment opened (the device's `date +%s` read at attach, minus 1 s; whole buffers when that read failed). `crashes` = the `crash` buffer plus `events` `am_crash`/`am_anr` since then, empty when both hold only their banners; `dumpsys activity activities` and `dumpsys window windows` now. Every part is redacted like the device log. Not logged in the event log. |
| `StartRecording(…, video, audio_source?, max_duration_ms?, max_size?, name?)` → `{audio_source}` | An opt-in capture; the driver encodes nothing. Video only, audio only (`video=false`, Opus) or both. **With `--scrcpy-server`** video joins the daemon's shared capture of the device (`SharedVideo`, the producer `WatchVideo` uses; producers are keyed by serial and settings, so a recording at the watcher's size costs no second encoder), audio joins the daemon's shared audio capture (`SharedAudio`, the producer `ListenAudio` uses; one scrcpy audio launch per device and source, as a lossless reader so the file has no gap a slow disk made), and the host muxes both into one fragmented MP4 (`Mp4Writer`, H.264 + Opus, no re-encode). It returns once the first frame is in the file and the audio has sent its config (`FAILED_PRECONDITION` / `RECORDING` after 15 s without a frame, or when the device cannot capture the audio source); the timeline follows host receipt, so a still screen lasts as long as it did and the file runs until Stop; audio packets follow each other by their own length. A stream that fails after it started is re-joined (video) or relaunched (audio) into the same file. Stop returns without waiting for the audio server's device cleanup; the next Start and detach wait for it. The server JAR may be scrcpy 4.1–5.1 (identical video wire); a refused version is relaunched once with the version the server names. **Otherwise** a host-owned scrcpy child records (H.264 MP4, Opus, or H.264/Opus Matroska) (`tap serve --scrcpy`, default `scrcpy` on `PATH`, run with `ADB=<--adb>`) and Start returns after a fixed 500 ms start check, not on readiness (`.docs/audio-recording.md`). `audio_source` (`AudioSource`): `OUTPUT` (Android 11+, redirects local playback away from the speakers), `PLAYBACK` (Android 13+, keeps local playback; apps can opt out), `MIC`, or `AUTO` (`PLAYBACK` on Android 13+, `OUTPUT` on 11 and 12; the response names the choice) (`output` is post-volume: it follows the media volume of the remote-submix route; `playback` is pre-volume); an unsupported API level fails `FAILED_PRECONDITION` / `UNSUPPORTED_API` before capture starts. Video and audio only run until stopped (`max_duration_ms` ends them earlier); there is no other duration limit, and the scrcpy child gets `--time-limit` only from `max_duration_ms`, rounded up to seconds. A recording runs alongside `InjectMicrophone` (separate locks); `mic` records the `MIC` capture preset, so while an injection with `MICROPHONE_PRESET_MIC` runs it records the injected audio, otherwise the real microphone. `max_size`: long edge, default 1024 px, 0 = native; below 1024 the 2 Mbps target scales down (≥ 500 kbit/s); ≤ 15 fps. Up to 4 recordings per attached device, told apart by `name` (at most 64 characters, may be empty): a name already recording, or a fifth, fails `RECORDING_ACTIVE`. |
| `StopRecording(…, name?)` → stream of `{chunk}` then one `{result: {format, sha256, timeline?, audio_level?}}` | Finalizes the recording and sends the file in chunks; the client verifies the SHA-256 of the chunks it wrote. `format` is `mp4`, `mkv` or `opus`. A capture failure, a missing file or a `name` that is not recording fails `FAILED_PRECONDITION` / `RECORDING`. `audio_level` is the audio's peak and RMS in dBFS, measured while muxing (host-muxed recordings only). Detach, owner loss and daemon shutdown stop capture and discard an unfinished recording before releasing the device lock. This is an artifact, not a low-latency screen-stream RPC. |
| `StartPerformanceCapture(…, package_name, frames, frame_interval_ms?, memory_interval_ms?, process_interval_ms?, max_seconds?)` → `{clock_id, started_monotonic_ns}` | Starts sampling one package with nothing on the device but `adb shell` (`.docs/performance-capture.md`). `frames`: `dumpsys gfxinfo <pkg> framestats` every `frame_interval_ms` (0 = 500, else 100..2000); `memory_interval_ms`: `dumpsys meminfo <pid>` (0 = off, else 250..60000); `process_interval_ms`: `/proc/<pid>/stat` + `status` (0 = off, else 50..60000); `max_seconds` (0 = 600, else 1..3600) ends sampling by itself. At least one source must be on; anything else, an invalid package name or the driver package is `INVALID_ARGUMENT`. Each source is one long-lived `adb shell` loop outside the serial's command lane (like logcat), reading the pid with `pidof` on every iteration. Start reads the device's `CLOCK_MONOTONIC` through `DEVICE_INFO.monotonic_ns` three times (the reading with the smallest round trip maps device frame times onto the server clock) and takes a baseline gfxinfo read so frames drawn before Start are left out. A second capture on the same attachment is `FAILED_PRECONDITION`. Detach, owner loss and shutdown stop the loops and discard the capture. |
| `StopPerformanceCapture(…)` → `{capture: PerformanceCapture}` | Stops the loops, takes a final gfxinfo read and a second clock reading (drift), and returns everything: `frames` (one `FrameTiming` per frame, deduplicated by pid + window + intended vsync, columns a release does not print absent, Android 12+'s swapped `FrameStartTime`/`FrameInterval` labels corrected), `windows`, `frame_counters` (gfxinfo's summary, first and last read per pid), `display_refresh` (the display's refresh period from `dumpsys SurfaceFlinger --latency`, read at start and stop when `frames` is on; a failed read is left out), `memory`, `process`, `events` (`PROCESS_STARTED`/`PROCESS_GONE`, `FRAMES_MAYBE_MISSED` when two reads share no frame of a window, `READ_FAILED`, `LIMIT_REACHED` at 100 000 frames / 20 000 memory / 100 000 process samples) and `device_clock`. Every `host_monotonic_ns` is on `clock_id`, the event-log clock. No capture running is `FAILED_PRECONDITION`. Works after the driver is lost. |
| `StartSystemTrace(…, built_in{app_packages, atrace_categories, buffer_size_kb, max_seconds, native_heap_packages, native_heap_sampling_bytes, java_heap_packages} \| config_text)` → `{clock_id, started_monotonic_ns, config_text}` | Starts the device's `perfetto --txt` on a whole-device trace (API 29+), in one long-lived `adb shell` outside the command lane; perfetto writes the trace to the shell's stdout (`-o -`), which the server copies into a host file, so nothing is written on the device (Android 10 does not let the shell remove files from `/data/misc/perfetto-traces`). `built_in` is Tap's config: sched/freq/idle ftrace events, `atrace_categories` (empty = am, wm, gfx, view, input, dalvik, binder_driver, res) and `atrace_apps`, process stats, the frame timeline on API 31+, a ring buffer of `buffer_size_kb` (1024..524288, 0 = 32768) and `duration_ms` = `max_seconds` (1..3600, 0 = 60). `native_heap_packages` adds an `android.heapprofd` data source (malloc sampled every `native_heap_sampling_bytes` on average, 1..16777216, 0 = 4096; shared memory 8 MiB with `block_client`; the profile is written as the trace ends) and `java_heap_packages` an `android.java_hprof` one (a heap graph taken as the trace starts; API 30+, else `FAILED_PRECONDITION`), both into a third 128 MiB DISCARD buffer. On user builds Android profiles only profileable or debuggable apps; heapprofd gives any other an empty profile. `config_text` (at most 64 KiB) replaces it and is passed unchanged; it needs exactly one top-level `duration_ms` of 1..3600000, else `INVALID_ARGUMENT`. On API 29 the server sets `persist.traced.enable=1` (and `persist.heapprofd.enable=1` when the trace samples native heaps: `native_heap_packages`, or a `config_text` naming `android.heapprofd`) through the journal and restores them at detach. Returns once perfetto reports it connected to `traced`; perfetto exiting first is `FAILED_PRECONDITION` with its output, as is a second trace on the attachment or API < 29. Detach, owner loss and shutdown kill perfetto and drop the trace. |
| `StopSystemTrace(…)` → stream of `{chunk}` then `{result: SystemTraceResult}` | Sends perfetto `SIGTERM` (unless it already ended at `duration_ms`: `ended_before_stop`), waits up to 120 s for it to exit and its stdout to drain, and streams the trace with its `size_bytes`, `sha256`, `format` (`perfetto-trace`), perfetto's own output, host `started/finished_monotonic_ns` on `clock_id` and the `device_clock` mapping. No trace running, or an empty trace, is `FAILED_PRECONDITION`. |
| `DumpHeap(…, package_name, collect_garbage)` → stream of `{chunk}` then `{result: HeapDumpResult}` | Dumps the Java heap of the package's running process (the lowest pid) with `am dumpheap [-g] <pid> /data/local/tmp/tap-<random>.hprof` (API 29+, where `am dumpheap` waits until the file is written; at most 180 s). The file is journaled as absent before the dump, pulled, removed, and streamed with `pid`, `size_bytes`, `sha256`, `format` (`android-hprof`, convert with `hprof-conv` for other tools) and host `started/finished_monotonic_ns` on `clock_id`. `collect_garbage` runs a GC first. Android refuses a non-debuggable app on a user build (`Process not debuggable`): that, no running process, or an empty file is `FAILED_PRECONDITION`; an invalid package or the driver package is `INVALID_ARGUMENT`. Needs no driver. The app is paused while the heap is written. |
| `StartAppProfile(…, package_name, cpu_sampling \| method_trace)` → `{clock_id, started_monotonic_ns, pid}` | One CPU profile of an app per attachment (API 29+; on user builds a profileable or debuggable app). `cpu_sampling`: `simpleperf record --app <pkg> -e <event> -f <frequency_hz> [--call-graph dwarf\|fp] --duration <max_seconds> --size-limit 512M --start_profiling_fd 1 -o /data/local/tmp/tap-<random>.perf.data` in a long-lived `adb shell`; Start returns once simpleperf reports `STARTED` (at most 15 s). Defaults: 1000 Hz, `cpu-clock`, DWARF, 60 s (1..20000, 1..3600). `method_trace`: `am profile start --sampling <sampling_interval_us> <pid> <file>` (default 1000, 100..1000000), or `--streaming` without sampling for `every_call`, on the package's lowest pid (`pid` in the response). The file is journaled as absent first. Refusals (simpleperf's `doesn't exist or isn't debuggable/profileable`, `Process not debuggable, and not profileable by shell`, no running process) and a second Start are `FAILED_PRECONDITION`; bad values, an invalid or the driver package, no profiler are `INVALID_ARGUMENT`. Needs no driver; detach drops an unfinished profile and removes the file. |
| `StopAppProfile(…)` → stream of `{chunk}` then `{result: AppProfileResult}` | simpleperf: SIGINT (unless it already ended: `ended_before_stop`), waits up to 120 s for it to exit 0. Method trace: `am profile stop <pid>`, then waits until the file size holds for 500 ms; a process that ended first is `FAILED_PRECONDITION` (ART kept the samples in it). The file is pulled, removed and streamed with `package_name`, `size_bytes`, `sha256`, `format` (`simpleperf-perf-data` / `art-method-trace`), `profiler_output` (last 16 KiB) and host `started/finished_monotonic_ns`. No profile running: `FAILED_PRECONDITION`. |
| `ScreenSnapshot(…, timeout_ms?, selector_candidates, responsive_ui, peek)` → `{snapshot_id, nodes, removed, rotation, display_width, display_height, density_dpi, front?}` | `front` (`FrontWindow{package_name, popup, title, text, moving}`) is the window over the others: the smallest application window of any package (at least 4% of the display, `popup` when under 90%) or a system window over it; System UI's own windows count only over the whole display, so a heads-up notification or the volume panel never does (`appmap/ScreenLook.front`). Its `title` is a dialog's or page's heading or a menu's first entries, empty when none stands out; `text` has a popup's other plain texts, one per line. It goes by size, not by focus, so a split screen or picture-in-picture window counts as a popup. `moving`: it lies partly outside the display, as a page does while it slides in or out; its size is then taken from the root's `full_bounds`, so it is still a page. The display fields are the display at dump time, as rotated (pixels, dpi), 0 when the driver did not report them; with a window root's bounds they say how big a window is on this screen. A compact outline parsed from the diagnostic hierarchy dump (every window root, visible nodes, pre-order). Each `ScreenNode` has a ref `eN`, depth, window package, `window_index` (one-based ordinal in this dump, not a persistent Android ID), `window_kind` (`WindowKind`: Android's window types 1..6 (application, input method, system, …) plus `STATUS_BAR` and `NAVIGATION_BAR`, which the server finds by geometry: a `com.android.systemui` system window along one whole display edge, at most 64 dp thick (`snapshot/WindowKinds.kt`); `UNSPECIFIED` when the driver did not say), class, resource name, text, description, hint, bounds, the true flags (`FLAG_EDITABLE` for editable text, `isEditable`, whatever the class), `actions` (the `StandardAction`s it offers that Tap can perform) and `custom_actions` (labels), `interactive` (editable, clickable, long-clickable, checkable or scrollable, or offering a custom action or a standard one that acts on the node: focus, selection, copy and show-on-screen alone do not count; never decided from the class name), the field state (`showing_hint`, `content_invalid`, `error`), `full_bounds` (only on the root of a window partly outside the display: all of it, while `bounds` is the part on the display), and a selector the daemon synthesised that matched only this node in the dump (absent when none; `by_index` when it needed an `At` pick). With `selector_candidates` each node also carries `candidates`: every `SelectorCandidate{selector, kind}` that matched only it, best first (the first is `selector`); a candidate that only adds predicates to an earlier one is left out, and a `SELECTOR_KIND_BY_INDEX` pick appears only when nothing else is unique. Off by default: it costs more synthesis and a bigger reply, and only an inspector needs it. Refs are aligned with the device's previous snapshot: unchanged nodes keep their ref and are `NODE_UNCHANGED`, new ones get fresh numbers and are `NODE_ADDED`, gone ones are listed in `removed`. A ref is never reused for another node. `responsive_ui` reads the hierarchy as it is now, without UiAutomator's idle wait. `peek` only looks: nodes come without refs or changes, `snapshot_id` is 0, and the latest snapshot, which refs name and the next one is compared with, stays what it was. |
| `ResolveRef(…, ref)` → `{selector, by_index, snapshot_id}` | The selector a ref of the latest snapshot names; the caller sends it in an ordinary `Execute`, where the driver still demands exactly one match. Unknown ref: `NOT_FOUND` / `UNKNOWN_REF`. A node without a selector: `FAILED_PRECONDITION` / `REF_NOT_ADDRESSABLE`. |
| `WatchDeviceEvents(…, types[], package_name?)` → stream `{ready \| batch{events[]}}` | Live accessibility events (`device_event.proto`): toasts, window and content changes, clicks, scrolls and text edits, each a `DeviceEvent` (sequence, uptime, package and one typed `kind`: `toast_shown`, `window_changed`, `content_changed`, `view_clicked`, `view_scrolled`, `text_changed`; text ≤ 512 characters). `types` names at least one known `DeviceEventType`; `package_name` keeps one package's (exact); anything else is `INVALID_ARGUMENT`. The first response is `ready=true`, sent once the driver was told to forward the union of the attachment's subscribed types (`EVENT_FILTER`, `protocol-contract.md`): every command sent after it has its events delivered. Batches (≤ 128 events) follow; nothing from before `ready` is replayed. The stream completes when the device is detached, ends `ABORTED` / `SESSION_UNUSABLE` when the driver connection is lost, and `RESOURCE_EXHAUSTED` when events were lost (the stream fell 1 024 events behind, or the driver's own buffer overflowed) and beyond 64 streams per attached device. Cancelling it unsubscribes. Read-only: not in the event log. A driver connection that did not negotiate events (protocol 5.3 with `events.accessibility.v1`) is `FAILED_PRECONDITION`; `GetDeviceCapabilities` reports it as `CAPABILITY_DEVICE_EVENTS`. |
| `Detach(…)` → `{clean, detail?}` | `clean=false` means cleanup timed out or the session was quarantined, and `detail` says why. |
| `SetAnimations(…, enabled)` / `SetDarkMode(…, enabled)` / `SetFontScale(…, scale)` / `SetDensity(…, dpi?)` → `{}` | Device conditions, held until detach (see *Saved device state* below). Animations: the three `Settings.Global` animation scales all `0` or all `1`. Dark mode: `cmd uimode night yes|no`, API 29+ (below: `FAILED_PRECONDITION` / `UNSUPPORTED_API`, detail `REQUIRES_API_29`, nothing changed); a device that locks the day/night mode (`mNightModeLocked=true`, Samsung One UI) ignores it, which fails the read-back (`DEVICE_SETTING`, the message names the lock). Font scale: `settings put system font_scale`, 0.5..2.0. Density: `wm density <dpi>` (100..1000) or, with `dpi` absent, `wm density reset`. Out-of-range or non-finite arguments are `INVALID_ARGUMENT` before the device is looked up. Every change is read back over ADB; a value the device did not take is `FAILED_PRECONDITION` / `DEVICE_SETTING`. Logged as `DeviceCall{operation, enabled? / font_scale? / density_dpi?}`. |
| `GetEmulatorNetwork`, `SetEmulatorNetworkSpeed`, `SetEmulatorNetworkLatency` | Attachment-scoped QEMU Ethernet/cellular shaping in bits per second and milliseconds. Setters return the emulator's configuration readback. The original settings are journaled for cleanup. |
| `SetEmulatorCameraImage`, `ClearEmulatorCameraImage` | Wall or table VirtualScene poster. Set takes a bounded PNG and confirmation of a caller-owned default slot. Clear and detach restore its default. The app's camera result validates rendering. |
| `EmulatorAction` | Named fold/posture, sensor, battery, fingerprint, call, and SMS controls over the local emulator console. Persistent effects such as SMS delivery remain in the guest. |
| `SetNetwork(…, airplane_mode?, wifi?, mobile_data?)` → `{}` | Real switches, held until detach: `cmd connectivity airplane-mode`, `svc wifi`, `svc data`; API 29+ (`UNSUPPORTED_API` below). At least one must be set (`INVALID_ARGUMENT`). Airplane mode is written first and restored first. Read back from `Settings.Global` (`DEVICE_SETTING` on a mismatch). A serial reached over the network refuses Wi-Fi off / airplane on (`DEVICE_SETTING`) before anything changes. Logged with `airplane_mode`/`wifi`/`mobile_data`. |
| `SetSystemLocales(…, locales)` → `{}` | The device's languages until detach: 1..16 BCP-47 tags (validated, canonicalised, no repeats; else `INVALID_ARGUMENT`), applied by the driver app's `SystemLocaleReceiver` (an `am broadcast` that only shell/system may send; the host grants it `CHANGE_CONFIGURATION` and the `WRITE_SETTINGS` app-op) and read back (`settings get system system_locales`, else `persist.sys.locale`, else `ro.product.locale`). Logged with `locales`. |
| `SetLocation(…, latitude, longitude, accuracy_m?, altitude_m?)` → `{}` | A mock location until detach: the host makes the driver the mock-location app (`appops set … android:mock_location allow`), turns location on (`location_mode` 3) if it was off — both captured and restored — then runs the driver's `set_location`. The driver's test providers outlive it and the app-op, so they are captured too (`mock-location-providers`) and removed first on detach (the driver app's `MockLocationReceiver`). Out-of-range or non-finite arguments are `INVALID_ARGUMENT`. Logged with `latitude`/`longitude` and the `accuracy_m`/`altitude_m` it gave. |
| `SetStayAwake(…, enabled)` → `{}` | The screen stays on while plugged in (USB, AC or wireless; a device on ADB over USB is plugged in) until detach: `Settings.Global` `stay_on_while_plugged_in` `7`, or `0` — what Developer options › Stay awake sets. Read back over ADB (`DEVICE_SETTING` on a mismatch). Logged with `enabled`. |
| `SetShowImeWithHardKeyboard(…, enabled)` → `{}` | Whether the soft keyboard shows while a hardware keyboard is connected, until detach (input methods that follow the setting honour it; Gboard on an API 34 emulator shows the keyboard either way): `Settings.Secure` `show_ime_with_hard_keyboard` `1`, or `0` — Settings › Physical keyboard › Show on-screen keyboard. Captured first, read back over ADB (a value the device did not take is `DEVICE_SETTING`) and restored on detach like the other conditions. `DeviceInfo.show_ime_with_hard_keyboard` (27) is the driver's read, absent when Android refuses it. Capability `CAPABILITY_DEVICE_SET_SHOW_IME_WITH_HARD_KEYBOARD`. |
| `SetAccessibilityDisplay(…, high_contrast_text?, color_inversion?, bold_text?)` → `{}` | The accessibility display settings until detach, as Settings › Accessibility writes them: `Settings.Secure` `high_text_contrast_enabled`, `accessibility_display_inversion_enabled` (`1`/`0`) and `font_weight_adjustment` (`300`/`0`, API 31+; below: `FAILED_PRECONDITION` / `UNSUPPORTED_API` before anything changes). An absent field is left as it is; none set is `INVALID_ARGUMENT`. Read back over ADB. Logged with the fields set. |
| `GetForegroundActivity(…)` → `{package_name?, activity?}` | The resumed activity on top, from `dumpsys activity activities` (`topResumedActivity` on API 29+, the focused one in multi-window; `mResumedActivity` before), `activity` fully qualified. Both absent when none is resumed (a keyguard, or between activities). Changes nothing; not logged. |
| `Shell(…, script \| arguments{values[]}, timeout_ms?)` → `{exit_code, stdout, stderr}` | A command of the caller's own. `script` runs in the device's `sh`; `arguments` are quoted by the server. A non-zero exit code is a result. 1..600 000 ms (default 30 000), command ≤ 16 KiB, output ≤ 16 MiB together (`RESOURCE_EXHAUSTED`). Sent once; on a timeout, too much output, cancellation or detach its process group is killed. Logged as `shell` with the exit code, never the command or its output. Restores nothing. See `shell-commands.md`. |
| `PushFile(stream {header{…, device_path, size_bytes} \| chunk})` → `{}` | Copies the streamed bytes (≤ 512 MiB, spooled to an owner-only file under the state dir, size checked against the header) to `device_path` with `adb push`. The path must be absolute and normalised, its directory must exist; a file already there is refused unless this attached device pushed it; the size is read back (`stat`). Captured as absent first, so detach (or the next attach after a crash) deletes it. A malformed upload or path is `INVALID_ARGUMENT`; a device-side refusal `FAILED_PRECONDITION` / `DEVICE_FILE`. Logged with `device_path`/`size_bytes`. |
| `PullFile(…, device_path)` → `stream {size_bytes (first), chunk}` | The regular file at `device_path` (≤ 512 MiB), pulled into an owner-only spool file and streamed in 256 KiB chunks. No file, not a regular file or too large: `DEVICE_FILE`. |
| `AddMedia(stream {header{…, file_name, size_bytes} \| chunk})` → `{device_path}` | A photo or video for the gallery: `file_name` (1..127 of letters, digits, `.`, `_`, `-`, space, with a photo or video extension; else `INVALID_ARGUMENT`) is written to `/sdcard/Pictures/Tap/` or `/sdcard/Movies/Tap/`, indexed by the media scanner (`content call … scan_file` on API 30+, the scan broadcast on API 29 and below, polled until indexed for up to 10 s) and read back from MediaProvider (`DEVICE_FILE` when it is not indexed). Same no-overwrite rule and detach removal as `PushFile`; removal also rescans and removes an empty `Tap` folder. |
| `InjectMicrophone(stream {header{…, preset} \| pcm})` → stream `{started \| played \| finished}` | Experimental, Android 13+; Android 10 to 12 only when `adb shell` runs as root (`adb root`: the host checks `id -u` first; Android 10 to 12 grant `MODIFY_AUDIO_ROUTING` only to system apps), `UNSUPPORTED_API` otherwise and below Android 10. Plays the streamed PCM (48 kHz stereo signed 16-bit little-endian; each chunk 4..32768 bytes of whole frames, else `INVALID_ARGUMENT`; no total limit) to apps recording with `preset` (`MIC`, `CAMCORDER`, `VOICE_RECOGNITION`, `VOICE_COMMUNICATION`) in place of the microphone, for the whole call: silence whenever no PCM is queued, so a pause in a live source never lets the real microphone through. The header comes first; the host starts a shell-uid `app_process` helper from the installed driver APK (`MicrophoneInjectionMain`) on the header alone, which registers a hidden-API AudioPolicy loopback mix with an injector role (`.docs/microphone-injection.md`). No duration limit: the device paces the stream in real time (each chunk is written to the helper's pipe before the next is read, so gRPC flow control holds a fast client back). `started{clock_id, started_monotonic_ns}` comes once apps hear this input, `played{frames, monotonic_ns}` about every 100 ms while PCM plays, and after a half-close, when everything drained, `finished` with the frames the device confirmed. A client that wants to stop promptly keeps what it sends only a little ahead of `played` (the SDKs: 0.5 s); cancelling, detach, connection loss or daemon shutdown stops it and the device microphone comes back. The host sends the helper a keepalive every second; a helper that hears nothing for 5 s (a wedged ADB connection) stops itself. One per attached device, `PlayMicrophone` included. The helper's token is journaled before launch so a crashed daemon's helper is killed on the next attach (quarantine `MICROPHONE_CLEANUP_UNCERTAIN` when that cannot be proven). A refused policy or a helper failure is `FAILED_PRECONDITION` / `MICROPHONE_INJECTION`. Logged as `inject_microphone` with `microphone_preset`, from the header to the call's end, failures included. A helper that stops on its own (5 s without hearing from the host, or a crash) fails the call at once, without waiting for the client's next chunk. Capability `CAPABILITY_INJECT_MICROPHONE` (minimum API 29), requirement `AUDIO_POLICY_ACCEPTED`, plus `ROOT_ADB_SHELL` below API 33. |
| `PlayMicrophone(stream {header \| pcm})` → `{status}`, `StopMicrophone(…)` → `{status}`, `GetMicrophoneStatus(…)` → `{status}` | `InjectMicrophone` owned by the daemon, for callers that do not live as long as the audio (a CLI, an MCP tool). The PCM is spooled to a file under the daemon's state directory as fast as the client sends it; after the half-close the helper starts and the call returns once apps hear it. The daemon plays it until its end, `StopMicrophone` (at once; a no-op when nothing plays) or detach. `MicrophoneStatus` has `state` (`IDLE`, `PLAYING`, `FINISHED`, `STOPPED`, `FAILED` with `error`), `preset`, `frames_played`, `frames_total` and the start and end on `clock_id`; it stays readable after the end. While one plays, a second is refused with `MICROPHONE_INJECTION`. Logged as `play_microphone`. |
| `ListenAudio(…, source, pcm?, max_duration_ms?)` → stream `ListenAudioResponse{header \| packet}` | Live device audio for as long as the caller reads, or for `max_duration_ms` after the header (then it completes OK, also when the device was silent). `source` is an `AudioSource`, with the meaning and Android versions of `StartRecording` (`output` redirects local playback away from the speakers while anything captures it). Needs `--scrcpy-server` (`FAILED_PRECONDITION` / `CAPTURE_BACKEND_MISSING` otherwise); no source is `INVALID_ARGUMENT`, an API level below the source's minimum `FAILED_PRECONDITION` / `UNSUPPORTED_API` before capture starts. The first message is `AudioStreamHeader{stream_id, clock_id, source, opus_head, sample_rate, channels, started_monotonic_ns}`, `source` being what `AUTO` chose; every following one is `AudioStreamPacket{seq, pts_us, data, duration_us, received_monotonic_ns, received_epoch_ms, dropped_before}`: with `pcm{sample_rate (8000, 12000, 16000, 24000 or 48000), channels (1 or 2)}` set, 16-bit little-endian PCM the daemon decoded (`OpusPcm`, a decoder per listener; an error is `INVALID_ARGUMENT`), otherwise one raw Opus packet (no container; `opus_head` is the RFC 7845 identification header the clients put in Ogg). `seq` counts from 1 per listener with dropped packets included, `pts_us` the device encoder's time, and `received_monotonic_ns` the host receipt on `clock_id`, the `MediaClock` that history entries, device-log lines and recordings use. Listeners, and the attachment's recording of the same source, share one capture (`SharedAudio`; at most 8 readers per capture, 16 captures per daemon, `UNAVAILABLE` past them). Each listener has its own queue of 250 packets (about 5 s): a listener further behind loses the packets that do not fit, and the next packet it gets carries how many in `dropped_before`; nothing buffers without bound, and a slow listener never holds back the capture or a recording. A capture that fails ends every listener with `UNAVAILABLE` / `AUDIO_CAPTURE` (listen again: a new `stream_id`); detach ends the stream with `NOT_FOUND` (`UNKNOWN_ATTACHED_DEVICE`). Owner-only, like recordings; runs alongside `StartRecording` and `InjectMicrophone` (`mic` follows the same preset rule as a `mic` recording). Not in the event log. Capabilities `CAPABILITY_LISTEN_AUDIO_OUTPUT` / `_PLAYBACK` / `_MIC` (requirement `RECORDING_RUNTIME`, `_PLAYBACK` also `CAPTURE_NOT_EXCLUDED`; `MISSING_HOST_TOOL` without a scrcpy server). |

`Command`:

- It is `optional timeout_ms` (absent = the attachment's default; outside 1 ms..120 s is `INVALID_ARGUMENT`) plus a `oneof op` with one
  message per **public** protocol command.
- The host-internal ops — `health`, `screenshot`, `sync_bootstrap`, `sync_poll` — are not
  `Command` cases: they exist only in the internal `tap.wire.v1.Request` body. Their old field
  numbers are free, and the `artifact`/`sync` outcomes likewise. Screenshot has its own RPC,
  and sync is driven by `AwaitIdle`.
- `Command` and `CommandResult` are the device wire messages themselves
  (`.docs/protocol-contract.md`): `Execute` validates the command (`CommandValidation`, the same
  code the driver runs; a failure is `INVALID_ARGUMENT`), wraps it in a wire `Request` and
  returns the driver's `CommandResult` unchanged. No conversion layer exists.
- `read_toast_history` (Command field 52) returns `toast_history` (result field 20), a
  non-consuming read of the driver's last 128 accessibility toast observations. Cursor pairs
  (`stream_id`, exclusive `after_sequence`) provide ordered incremental reads; `gap` reports
  eviction and `reset` reports a lost stream or ahead cursor. Device wall timestamps are
  informational; sequences define order. No age expiry, no disk persistence; history clears
  before runtime reuse. `CAPABILITY_READ_TOAST_HISTORY` (92) reflects driver negotiation.
  Text is capped at 1024 UTF-16 units with `text_truncated`; package names at 256. The
  existing `await_toast` lookback and wait behavior are unchanged.
- Optional fields take their default on the driver only (`distance_percent` = 80, …); the server never fills them in.

`CommandResult` is `duration_ms`, the driver's `request_id`/`session_generation`, and a
`oneof outcome` of the public result kinds or `error`.

`Selector`, `Node`, `ResourceId`, `ElementSnapshot`, `DeviceInfo` and the enums are likewise the
wire types:

- The sum types are `oneof`s.
- Enum values carry a prefix (`ERR_`, `DIR_`, …) plus a `*_UNSPECIFIED` zero value. Validation
  rejects that zero value (`INVALID_ARGUMENT`) where the field has no default, and any value this
  build does not know.
- `Match.ignore_case` (4), `AwaitToast.ignore_case` (4) and `NotificationMatch.ignore_case` (5)
  match a text, content description, hint, toast or notification string in any case, under any
  mode. Never implied; `INVALID_REQUEST` on a class name or package, or without a string.
- A selector has no scope: it matches every window, and `PROPERTY_PACKAGE_NAME` (a `Match`
  property) restricts it to one app's nodes, which is what the SDKs' `app("pkg").element(…)`
  adds. `ResourceId{name, package_name?}`: with a package exactly `pkg:id/name`, without it
  `name` in any package or a bare testTag; a `name` containing `:id/` is `INVALID_ARGUMENT`
  (`QUALIFIED_RESOURCE_NAME`).
- A gesture (`Tap`, `LongTap`, `Swipe`, `Scroll`) whose touch point lies in a window above the
  target's fails `ERR_NOT_INTERACTABLE` / `OBSCURED` before any input. That needs a partly
  covered target: one covered completely is reported not visible, hence `ERR_NOT_FOUND`.
- Protocol 5.2 / API additions (2026-11-14, additive): capability-gated runtime parking on the
  internal wire, `DriverStartPolicy` / `AttachRequest.driver_start` and optional
  `AttachResponse.driver_reused`. No new leases, runtime handles, automatic daemon startup,
  session resume or mutation retry. Both SDKs expose cold policy independently of installation;
  tap-agent's CLI/MCP forward it and refuse to replace an already-attached held session.
- Protocol 5.1 (2026-10-09, additive): `ERR_STALE_BEFORE_INPUT` (28): a command's resolved node went stale before
  any input. It promises no mutation and is retryable; the same staleness after input started is
  `ERR_STALE_DURING_COMMAND` / `TARGET_GONE`. Before it, both were `ERR_INTERNAL`.
- Protocol 5.0 (2026-10-01, deliberately incompatible, no `reserved` placeholders) removed the
  selector scopes (`AutScope`/`SystemScope`/`AnyWindowScope`), `ResourceId.aut_package`,
  `AttachRequest.aut_package`/`sync_authority`, `AttachedDeviceEntry.aut_package` and
  `LoggedEvent.aut_package`, and added `PROPERTY_PACKAGE_NAME`, `QUALIFIED_RESOURCE_NAME` and
  `OBSCURED`. `AwaitIdle` reaches the sync provider at `<package_name>.tap-sync` of its
  `AppTarget`.
- Protocol 4.0 (2026-09-28) removed `ScrollUntil` (`Command` field 21), `CommandResult.moved`
  (6), `AttachRequest.allowed_system_packages` (6) and `TypeText.selector` (1); all are
  since deleted. `TypeText` types into the current focus; the SDKs' element `typeText` taps,
  waits for focus, then sends it. It added the
  `AnyWindowScope any_window` selector scope (gone in 5.0) and `ElementSnapshot.showing_hint`. The clients'
  `scrollUntil` / `scroll_until` are client-side loops of `Exists` + `Scroll`.
- `OpenSystemPanel` (`Command` field 24, `SystemPanel` enum) opens the notification shade or
  quick settings; `SYSTEM_PANEL_UNSPECIFIED` is `INVALID_ARGUMENT`. Added within protocol 4.0
  (additive; a driver without it does not advertise `open_system_panel`).
- The device actions were added with protocol 5.0 (they were never released under 4.0).
  Rotation: `SetOrientation` (25) chooses portable
  portrait/landscape geometry, `SetDisplayRotation` (26) chooses an exact natural-relative
  rotation, and `UnfreezeRotation` (27) releases the sensor lock. The host lazily captures the
  two Android rotation settings before the first such mutation and restores them during detach;
  a failed restoration makes cleanup visible and quarantines the session rather than silently
  releasing a device with changed state. The driver reports only whether Android accepted the
  rotation (after a bounded 2 s settle wait); what the display did is in `DeviceInfo`.
- Also in the device-actions set: `DismissKeyguard` (28), `DoubleTap` (29),
  `Drag` (30, a source `selector` and a `target`, both exactly one match before input), `Pinch`
  (31, `PinchDirection`, `percent`), `Fling` (32), `WaitPermissionPrompt` (33, result
  `CommandResult.permission_prompt` = `PermissionPrompt{package_name, choices}`) and
  `ChoosePermission` (34, `PermissionChoice`). `DeviceInfo` gained `screen_on` (9),
  `keyguard_locked` (10) and `keyguard_secure` (11). Waking and sleeping the screen are
  `PressKey` 224 / 223 (the SDKs' `wake`/`sleep`); there is no command for them. (`PressKey` later
  gained a `hold` oneof of `long_press` (2) or `duration_ms` (3), `count` (4) and `interval_ms` (5):
  long, held and counted presses, named as `MultiTap` and `TimedPress` name them; `Execute` passes
  them through.) Errors:
  `ACTION_REJECTED`/`KEYGUARD_SECURE`, `WAIT_TIMEOUT`/`NO_PERMISSION_PROMPT`
  (`.docs/protocol-contract.md`).
- Device actions groups 1–3 (also protocol 5.0, additive): `HideKeyboard` (35),
  `PerformImeAction` (36), `SetClipboard` (37), `GetClipboard` (38), `AwaitToast` (39),
  `PerformAccessibilityAction` (40, `StandardAction` or a custom label), `SetProgress` (41) and
  `SetLocation` (42, no selector). `ChoosePermission.accuracy` and
  `PermissionPrompt.accuracies` (`LocationAccuracy`); `ElementSnapshot.actions`,
  `custom_actions` and `range` (`Range`, `RangeType`); `DeviceInfo.airplane_mode` (18),
  `wifi_enabled` (19), `mobile_data_enabled` (20) and `system_locales` (21). Errors:
  `ACTION_REJECTED`/`ACTION_NOT_OFFERED`, `ACTION_REJECTED`/`OUT_OF_RANGE`.
- Device actions group 4 (protocol 5.0, additive): `AwaitNotification` (43),
  `ListNotifications` (44), `OpenNotification` (45, mutation, optional `action`) and
  `DismissNotification` (46, mutation), each with a `NotificationMatch{package_name?, title?,
  text?, mode, ignore_case}`; results `CommandResult.notification` (16, `DeviceNotification`) and
  `notifications` (17, `NotificationList`). Before the session's first notification command the
  server gives the driver app's `TapNotificationListener` notification access (`cmd
  notification allow_listener`, read back from `dumpsys notification`'s allowed listeners; saved
  state `driver-notification-listener`), which detach takes back. Detach unbinds the listener
  before it closes the driver (Android 10 binds a listener killed while bound again, whatever its
  access), and every driver force-stop first unbinds a bound one (`.docs/device-actions.md`). `DeviceInfo.stay_awake` (22),
  `high_contrast_text` (23), `color_inversion` (24) and `bold_text` (25). Errors:
  `WAIT_TIMEOUT`/`NO_NOTIFICATION`, `ACTION_REJECTED`/`NOT_CLEARABLE`,
  `UNSUPPORTED`/`NO_NOTIFICATION_ACCESS`.

### AppService: AUT lifecycle

Each request carries an `AppTarget{client_connection_id, attached_device_id, package_name}` and has
its own response message. `package_name` may be any package except Tap's driver packages
(`io.github.noamcohen48.tap.driver` and its `.test`), which are `INVALID_ARGUMENT` before the
device is looked up: stopping, clearing or uninstalling them would end the session. The RPCs are:

- `Install` is client-streaming.
  - The first message is an `InstallHeader{app, timeout_ms?, size_bytes}`; every later message
    is a `chunk`.
  - The server spools the upload to an owner-only file under `<server-dir>/uploads` and rejects
    a missing or repeated header, a size outside 1 B..1 GiB, and any mismatch with `size_bytes`.
  - It reads the package name in the APK's manifest and refuses another app's APK (`INVALID_ARGUMENT`) before
    it installs anything, then installs the file and deletes it.
- `Uninstall`, `IsInstalled`, `ForceStop`, `ClearData`, `GrantPermission`.
- `GetVersion` → `version` (`AppVersion{name, code}`), absent when the app is not installed: a read, not logged.
- `RevokePermission(permission)`: `pm revoke`, then proof from `dumpsys package` that the
  permission no longer reads as granted (`APP_LIFECYCLE` otherwise); a blank permission is
  `INVALID_ARGUMENT`. Android kills the app's process when a runtime permission is revoked.
- `IsPermissionGranted(permission)` → `granted`: whether `dumpsys package` lists the permission
  as `granted=true` for the package (the check grant and revoke use). A read: not logged; a
  blank permission is `INVALID_ARGUMENT`.
- `SetLocales(locales)` / `GetLocales()` → `locales`: the app's own languages (`cmd locale
  set-app-locales|get-app-locales <pkg> --user current`, API 33+; below, `FAILED_PRECONDITION`
  / `UNSUPPORTED_API` with detail `REQUIRES_API_33`). Tags are checked and canonicalized on the
  server (`Locale.Builder().setLanguageTag(…).toLanguageTag()`, at most 16, no repeats; anything
  else is `INVALID_ARGUMENT`, because Android accepts ill-formed tags); an empty list makes the
  app follow the system. The change is read back (`DEVICE_SETTING` otherwise) and held until
  detach like the device conditions. `SetLocales` is logged as `set_locales` with `locales`;
  `GetLocales` is a read and not logged.
- `Launch` and `ColdLaunch` take an optional `activity`, where absent means the launcher, and
  `extras`: `IntentExtra{key, string | bool | int32 | int64 | float}` sent as `am start
  --es/--ez/--ei/--el/--ef` (shell-quoted). At most 64, distinct keys of 1..256 characters
  without whitespace or control characters, a value set, strings ≤ 4 096 characters without
  NUL, floats finite; anything else is `INVALID_ARGUMENT` before the device is looked up.
  `ColdLaunch` returns `ProcessIdentity{pid, start_token}`, a verified new process, started in an
  emptied task (a stopped app's task survives while another package's activity is in it). Both
  return once `am start -W` does, with `timing: LaunchTiming` (what `am start -W` printed:
  `status`, `launch_state` (API 29+), `total_time_ms`, `wait_time_ms`, `this_time_ms` (before
  API 29), each absent when not printed, and the server-clock start and end of the call); they do not wait for the app's window (a client that needs
  it calls `WAIT_APP_VISIBLE` / `WAIT_SCREEN_STABLE`).
- `Foreground` sends the launcher intent (`am start -W -a MAIN -c LAUNCHER -f 0x10200000 -n
  <launcher activity>`), as the home screen does: an existing task comes back as it was left,
  back stack included; with no task the launcher activity starts. `APP_LIFECYCLE` when `am
  start` reports a failure. Returns the same `LaunchTiming`.
- `OpenLink(uri, any_app)` sends a VIEW intent for `uri` (`am start -W -a VIEW -d`), limited to
  the package (`-p`) unless `any_app`, and returns the `activity` `am start` reports
  (`package/class`), or none. The `uri` must be absolute (a scheme), 1..2048 characters, with no
  whitespace or control characters (`INVALID_ARGUMENT`); no app handling it is `APP_LIFECYCLE`.
  With `any_app` a chooser may appear; Tap never taps it.
- `LaunchReports(since_monotonic_ns, await_fully_drawn_ms)` → `{clock_id, reports, device_clock}`:
  the launch times Android logged for the package (`ActivityTaskManager`/`ActivityManager`
  `Displayed <pkg>/<activity>: +…ms` and `Fully drawn …`, the latter only when the app calls
  `reportFullyDrawn()`), read with `logcat -d -v monotonic` from the system and main buffers and
  oldest first. Each `LaunchReport` has `kind` (`DISPLAYED`, `FULLY_DRAWN`), `package_name`,
  `activity`, `duration_ms`, `device_monotonic_ns` (when the line was logged, `CLOCK_MONOTONIC`)
  and `host_monotonic_ns` on `clock_id` when the driver's clock reading maps it. Only lines
  logged at or after `since_monotonic_ns` on the server clock are returned (a launch's
  `LaunchTiming.started_monotonic_ns` keeps that launch's lines; a non-zero value with no device
  clock reading is `FAILED_PRECONDITION`). `await_fully_drawn_ms` (0..120 000) polls until a `FULLY_DRAWN` line appears or the
  time runs out; the reports are returned either way. Old lines leave the log as it rotates.
- `Process`, `IsRunning`.
- `AwaitIdle(stable_for_ms?)`, where the default is 200 ms.

All of them delegate to `AppLifecycle` in `:host:core`.

### EvidenceService: the screen when a command failed, and around inputs (`evidence.proto`)

Design, default and cost: [step-evidence.md](step-evidence.md).

| RPC | Semantics |
|---|---|
| `GetEvidence(evidence_id)` → `{evidence, screen?, jpeg}` | Waits for a capture that is still running (4.5 s at most). `evidence` (`ScreenEvidence`) says for each part, structured screen and picture, `CAPTURED`, `OFF` or `MISSING` with a typed reason, and when it was read. `screen` has the nodes of `ScreenSnapshot` without refs, redacted when read; the JPEG (1280 px, 256 KiB at most) is not redacted. `screen.toasts` has the toasts shown since the screen before the previous input (without `before_input`: since the previous evidence), masked like the nodes. A connection keeps its newest 16, at most 16 MiB, in memory; they outlive the attachment and end with the connection. Evidence kept in history is found by its id too, after that and after a restart; content retention removed since is `MISSING` / `EXPIRED`. Neither: `NOT_FOUND` / `UNKNOWN_EVIDENCE`. Any token holder may read, as with history. |
| `CaptureEvidence(client_connection_id, attached_device_id, image?)` → `{evidence_id}` | For a failure the server cannot see. Returns once the driver has the request (250 ms at most), so later commands run after the capture. |
| `SetEvidencePolicy(client_connection_id, attached_device_id, policy)` → `{policy}` | Replaces the attachment's policy from the next command on; a field left out takes its default. Returns the policy in force, every field set (`history_image` only when it was). Switching `before_input` off first takes the `CLOSING` capture; switching it, `after_input` or `after_wait` off returns when history has every screen of ended calls. |

`EvidencePolicy{on_failure, image, before_input, after_input, after_wait, settle_ms, packages, history_image}` on `AttachRequest.evidence` (absent: `on_failure` and `image` on, the rest off) and, field by
field on top, on `ExecuteRequest.evidence`. A failed `Execute` names its capture in
`CommandEvidence.after_evidence_id`; a host wait that ran out names it in `Failure.evidence_id`.
Not captured: `snapshot`, `device_info` and `dump_hierarchy`, and commands refused before the
device looked at its screen (`INVALID_REQUEST`, `INVALID_SELECTOR`, `UNSUPPORTED`,
`UNAUTHENTICATED`, `SESSION_MISMATCH`, `DUPLICATE_OR_STALE`). `ListConnections` returns each
attached device's policy in force. While a capture runs the device's next command is held back,
so its own timeout does not pay for it. Detach waits up to 2.5 s for a running capture, which
then ends `DETACHED`.

With `before_input` the daemon reads the screen before each command that sends input or changes
the device, and before the app calls that replace the screen (install, uninstall, force-stop,
clear-data, launch, cold launch, foreground, open link, app locales, revoked permission, activity
intent); the call is sent once the read ended. `after_input` reads it after each of them that
succeeded, first waiting up to `settle_ms` (at most 5000) for the accessibility events to pause.
`after_wait` reads it after each wait command that succeeded (`wait_*`, `await_toast`,
`await_notification`), as `AFTER_WAIT`. While any of them is on, every capture of the attachment, those of failures and requests included, is
kept as a `HistoryEntry.evidence` of the connection source: a `ScreenEvidence` with `call_seq`
(`LoggedEvent.seq` of the call it belongs to), `target` (`CommandResult.input_target`: element
bounds and touch point), `package_name`, its installed `app_version` (`dumpsys package`, read once per
attachment and again after an install, off the capture's path), `image_sha256` and its parts' states. The entries of an
attachment are in capture order, so what belongs to a call is there before the entry of the next
input. `packages` (at most 64) keeps only those apps' screens; another app's is `MISSING` /
`OTHER_APP` and still names the package. `history_image` says whether the screens around inputs and
after waits have a picture; absent, `image` decides for them too. The content is read with `GetEvidence`.

An app that is learned (`AppMapService.SetLearning`) has its screens read before inputs and at the end
whatever the policy says; `EvidencePolicy` in every response stays the client's own, and
`CommandEvidence` names no such screen. Such an entry has `learned_packages`, and `learning_only` when the
client's policy did not ask for it. The driver looks whose window is in front before it reads anything,
so other apps' screens cost next to nothing.

### AppMapService: an app's screens as a map (`app_map.proto`)

Design: [app-explorer-redesign.md](app-explorer-redesign.md).

`GetMap(selection, package_name?)` → `AppMap` draws one app from the calls and before-input screens
history kept. It is read-only and unsaved: the same history gives the same map and ids. Without
`package_name` it takes the app launched most often, else the one seen most often.

- `screens`: joined `looks` (a text-free structure hash, `look/1:<hash>`), a suggested unique name,
  `over_screen_id` for a dialog or menu, and `exits` to other apps. When joining is uncertain the
  looks stay separate screens. Two dialogs, or two screens that name almost no element, can have the same
  look and be told apart by their texts.
- `screens[].states` (design: [app-map-states.md](app-map-states.md)): what the screen showed after an action that
  led to no other screen, or as a message after one that did. `signs` say what is different from the
  screen before (`MESSAGE`, `ERROR`, `SHOWS`, `HIDES`, `ENABLED`, `DISABLED`, `CHECKED`, `UNCHECKED`, `SELECTED`), each with a
  `summary` in words; `causes` say which action on which screen, with the names of the fields that were `filled`, never
  their values. Rows, numbers, typed values and texts that differ nearly every time are no state. States
  change neither the screens nor their ids.
- `arrows`: from the screen before one call to the screen before the next. A call that was `NOT_SENT`
  draws none; one whose dispatch is unknown gives an `uncertain` passage. An empty `from_screen_id`
  is a launch or link; `through_package` names another app the way led through.
- `lanes`: one per attached device, with each visit, its action, target box and touch point.
- `issues`: history's own issues, and the steps without a screen, where the path is broken. An activity that
  has drawn nothing yet (`android:id/content` is empty) is not a screen: it has no visit, and an input made
  on it breaks the path, because it may have reached the screen that came next.

An invalid selection is `INVALID_ARGUMENT`. Pictures are read with `EvidenceService.GetEvidence`.
With `map_name` instead of a selection, `GetMap` draws a saved map; its `name` and `edits` are set and
its pictures are read with `GetMapPicture`.

| RPC | Semantics |
|---|---|
| `AddToMap(map_name, selection, package_name?, crawl?, read_screens?)` → `{map, added_visits, unread_screens}` | Copies the selection's steps of the map's app; creates the map. `read_screens` first keeps the screen each device of the selection's connections shows, when it records screens before inputs, and leaves the recording on; `unread_screens` tells which could not be kept, and why. A step is known by its attachment and history sequence, so adding again, or a running session, adds what is new. Not copied: typed text, links, intent extras, structured screens of other apps, attachments that never showed the app. One picture per look and per state of a screen and attachment; a screen between two inputs is copied only when a state is read from it. `crawl` says that a crawler took these paths (`MapLane.crawled`) and what it did not open, each control named by a step made on its screen; the newest crawl that came to a screen gives its `unopened`, without the controls that a later path opened (an arrow from that screen whose target has the control's name) and without the values one gave. |
| `ListMaps()` | Name, app, times, paths, visits, bytes. |
| `EditMap(map_name, merge / separate / rename / hide / merge_states / hide_state / undo_edit_id)` → `{map}` | One correction, kept as a rule on step ids and applied each time the map is drawn, so it holds for steps added later. |
| `DeleteMap`, `GetMapPicture(map_name, evidence_id)` | `DeleteMap` also switches off learning into the map. |
| `SetLearning(package_name, on, map_name?, pictures?)` → `{app?}` | Every session that uses the app, of any client, then adds itself to the map: while it runs and when it ends. Remembered over a restart. `map_name` defaults to the map it is learned into, else the package name. `FAILED_PRECONDITION` when the map is of another app or another app is learned into it. Never changes the result of a call. |
| `ListLearning()` → `{apps[]}` | Per app: map, options, since when, when a session last brought something new, learned steps in the map, and why nothing is learned now (`stopped`). |
| `ExportMap(map_name)` → chunks, `ImportMap(name, chunks…)` | One gzipped file of `ExportedMapPart`. Import trims and checks everything in it again; nothing in it names a path. |

Learned paths have `MapLane.learned`. Past 5000 learned steps the oldest that show nothing new go;
`MapVisit.after_cut` marks where, and no arrow joins the two ends. `AttachRequest.learn = false` keeps an
attachment out of every map; `AttachResponse` and `ListConnections` name the apps that are learned from it
(`learned_packages`). Design: [learn-app-maps.md](learn-app-maps.md).

`LocateScreen(client_connection_id, attached_device_id, snapshot_id, selection + package_name | map_name)`
→ `{screen_id, known, look, other_package}` says which screen of a map the attachment's latest
`ScreenSnapshot` shows (`FAILED_PRECONDITION` when that snapshot is not the latest). For a selection the
daemon keeps the map it drew and adds only new steps, after the screens of finished inputs are written, so
a crawler can ask after every input. The id is the one `GetMap` of the same selection gives; a screen seen for the first
time gets the id it will have, with `known` false.

`FindWay(selection + package_name | map_name, from_screen_id?, to_screen_id)` → `{found, steps}` gives the
shortest way that was taken, over the arrows of the map; without `from_screen_id`, from the app's launch. An
arrow whose every passage is uncertain, or that led through another app, costs four instead of one. A step has
its arrow with one passage (a certain one, then the one that needed the fewest actions, then the newest) and
`before`: what was done on that screen since the path came to it, at most 50 actions. No way is `found = false`; an
unknown screen is `NOT_FOUND`. States are left out: a step says how to come to a screen, not what it will say.

`CompareMaps(before, after)` → `{map, before_lane_ids, after_lane_ids, changes}`. A side is a selection
(with `package_name`, or the app of the other side) or a `map_name`, and with `app_version` only the
paths of that version name or code. Both sides are drawn as one map with the edits of both, so a screen
of both has one id. The path of one device can be on both sides, as a session and the map it was saved to: it is
drawn once and is in both id lists when it is the same, and otherwise the after side's is a lane of its own,
`<device>/after` (`MapComparison.of`, `SavedMapsTest`). A screen only one side has and a like one only the other has are joined when they
share enough elements, more of them when their titles differ. `changes` lists the screens that differ:
`NEW`, `NOT_REACHED` (never "gone") and `CHANGED`, whose `added` and `removed` are controls on every visit
of one side and on no visit of the other. `new_state_ids` and `not_seen_state_ids` name the states that one side
showed every time after an action, while the other side took that action with the same fields filled and never
showed them. Rows of lists are not compared, and without a language both
sides have only controls with a resource name are. States are then not compared. Two apps are `INVALID_ARGUMENT`; a side without a
screen, or without the version, is `FAILED_PRECONDITION`.

Storage: `<server-dir>/app-maps/<name>/` (0700, files 0600): `map.pb` (written last, atomically),
`lane-<n>.pb.gz` per attachment and `pictures/<sha256>.jpg`. A path that changes is written to a new file
(`lane-<n>-<revision>.pb.gz`) that only the new `map.pb` names, so a save that fails or is interrupted at any point
leaves the map as it was; the files no `map.pb` names are deleted then or at the next start (`SavedMapsTest`). The maps are redrawn by the current rule,
never stored drawn. Limits: 512 MiB together with 256 MiB left free on the disk, 5000 attachments and
1000 edits per map, 10,000 visits drawn. What a stopped daemon left half-written is dropped on the
first use. Redaction rules made after a step was added do not reach the saved map.

### DeviceLogService: the device log of an attachment (`device_log.proto`)

While a device is attached the daemon runs one `adb -s <serial> logcat -v threadtime -v epoch
-v uid -b main -b system -b crash -T <attach time>` child for it and keeps what it prints, in
order, with two more kinds of entry in between: the **actions** Tap ran and the **markers** a
client wrote. `AttachRequest.capture_logs = false` turns the capture off for that attachment
(absent = on); per-device log operations then fail `FAILED_PRECONDITION` /
`DAEMON_PRECONDITION`, and the attachment has no device-log history. Every RPC here needs
the attachment to be live; HistoryService above reads what was kept after it ended.

- **Storage.** Redacted entries persist under `<server-dir>/history-logs` (0700 directories,
  0600 files), surviving detach/restart. `tap config logging-policy` configures global rolling
  age/bytes (defaults 1 h / 256 MiB), a hard log-storage budget (1 GiB) and free-space reserve
  (256 MiB). History recordings bypass rolling eviction, not hard limits. Entry frames and
  atomic manifests recover a valid prefix after a torn write.
  Long reads stream bounded segments; a 16 MiB hot buffer serves followers and failure previews.
  Entries are numbered 1, 2, 3, … per attachment (`cursor`) in the order the
  daemon got them and stamped with the host clock (`host_time_ms`) and the daemon's monotonic
  clock (`host_monotonic_ns`, the clock of `LoggedEvent.started_monotonic_ns` and
  `VideoFrame.received_monotonic_ns`, so a watcher can place an entry in a video); a log line also carries the
  device clock, uid, pid, tid, priority, tag and message. A message of several lines is several
  entries. Each app line is saved with `packages`, the apps installed under its uid (app id
  10000–19999, any user; several for a shared uid), and `packages_observed_at_ms`, when that
  list was read; without it the app was not known. The daemon reads `pm list packages -U` once
  per attachment and again when a line of an app id it does not know arrives, at most every
  5 s; a failed read keeps the last list.
- **Capture.** The logcat child is outside the ADB admission lanes (it lives as long as the
  attachment). When it ends or the device disconnects, the log gets a `gap` entry saying why
  and the capture starts again from the last line's time with a growing delay (0.5 s doubling
  to 5 s), dropping the lines it already has. It is killed at detach, owner loss and shutdown,
  before the device lock is released.
- **Actions.** A command the driver runs that acts on the device or waits for it (every
  mutation, `wait_*`, `await_toast`, `await_notification`) is logged *by the driver* into
  logcat (tag `Tap`: `> #42 tap text="Pay"` before it starts, `< #42 tap ok 243ms` once its
  response is decided; `.docs/protocol-contract.md`), so it is ordered exactly among the app's
  lines. The daemon turns a `Tap` line into a `LogAction` only when its uid is the driver's
  (`DeviceInfo.driver_uid`, read at attach): another app writing the same tag stays a plain
  line. Queries (`exists`, `count`, `snapshot`, …) are not logged. AppService calls and the
  DeviceService calls that change the device run on the host over ADB, so the daemon writes
  their start and finish entries itself (`operation` = the call in snake_case, `target` = the
  package). An action never carries an argument: no typed text, clipboard or file contents.
- **Redaction** happens before persistence and again on read, for lines, action targets, markers and gaps.
  `ReadLog(marker)` looks for the name as it was given, which only memory has (the newest 8 192 names), then for a marker that shows
  with it. It never masks the name it is asked for: two different names can mask to the same text. Late rules rewrite retained
  segments; an unsuccessful rewrite is explicit and blocks retained reads of that archive.
  Earlier unrecognized values may already have existed on disk; no secure-erasure guarantee.
  Always replaced by `<redacted>`: the value of `Authorization` / `Proxy-Authorization` /
  `Cookie` / `Set-Cookie` / `X-Api-Key` / `X-Auth-Token` / `X-CSRF-Token` headers (the rest of
  the line), the value of any name that ends in `password` / `passwd` / `pwd` /
  `passcode` / `secret` / `token` / `api_key` / `session_id` (`accessToken`, `client_secret`, `newPassword`)
  in `key=value` and `"key":"value"` form (a quoted value whole, also in JSON inside a JSON string), `Bearer …` tokens, JWTs, and the text of every `sensitive`
  `set_text` / `type_text` of the attachment (4 characters or longer). `RedactLog` adds caller
  patterns (java.util.regex; at most 64 per attachment, 512 characters each, none may match
  the empty string): a match is replaced whole, a pattern with a capturing group has only
  group 1 replaced. Every rule looks at the original text, so one never hides what another needs. `message_regex` filters are tested after redaction.

| RPC | Notes |
|---|---|
| `ReadLog(…, from?: after_cursor \| marker \| tail \| last_action, follow, packages[], min_priority?, tags[], message_regex?, exclude_actions, step?)` → stream `{entries[], dropped, capture_error, clock_id}` | Entries oldest first in batches of at most 1 000. Start: absent = the oldest entry kept; `after_cursor`; `marker` = the newest marker with that name, included (`NOT_FOUND` / `UNKNOWN_LOG_MARKER` when none); `tail` = the newest N entries that pass the filters (1..100 000); `last_action` = the start of the newest action (everything when there is none). The filters apply to log lines only (markers, actions and gaps always pass): `packages` by the uid of each package (`pm list packages -U`; a package that is not installed is `INVALID_ARGUMENT`), `min_priority`, exact `tags`, `message_regex` (≤ 512 characters). `step` keeps only the entries from the first action of that step to its last, both included (nothing when the log has no action of it; `INVALID_ARGUMENT` with `follow`). The first response always arrives with capture/clock metadata. Sum `dropped` over all batches: entries of the requested range retention already removed, before filtering (0 for `tail`). A selected tail over 16 MiB is `RESOURCE_EXHAUSTED` rather than a silent truncation. With `follow` the stream stays open for new entries until the caller cancels or the device is detached (the stream then ends normally); a follower more than 8 192 entries behind is ended with `RESOURCE_EXHAUSTED` and reads again after its last cursor. Works on an attachment whose driver session is broken. Not in the event log. |
| `MarkLog(…, name)` → `{cursor, name, received_at_ms}` | Writes a marker entry at the time the daemon gets the call. The answer identifies that marker for good (`HistoryEntryId`: the attached device id and `cursor`); `name` is redacted. `name` is 1..200 characters without control characters. A later marker with the same name becomes the one `ReadLog(marker)` starts from. Storage failure refuses acknowledgment rather than returning an unretained marker as durable. |
| `RedactLog(…, patterns[])` → `{}` | Adds redaction patterns; all or none (`INVALID_ARGUMENT` names the bad one). |

### AppDataService: debuggable private files and SQLite (`app_data.proto`)

Every unary request/header carries the same owner-scoped `AppTarget` as lifecycle calls.
Each RPC has a distinct request/response envelope. Stream envelopes contain `AppDataPart`,
whose oneof is `header{app, path, size_bytes, overwrite}` or `chunk`. Headers identify the
requested app/path on downloads too. No root, shell text from the client, SQL execution or client-side ADB.

| RPC | Semantics |
|---|---|
| `GetCapabilities(app)` → `{available, reason?}` | Probe actual `run-as` for the current Android user. Safe while running; no debug-label assumption/root fallback. |
| `ListFiles(app, path)` → `{entries}` | Immediate children, at most 1024. Empty path lists the private root. Entries expose basename, regular-file size, directory/symlink flags; symlinks are not followed. |
| `ReadFile(app, path)` → stream `{part}` | One header then chunks, regular files only; ≤ 64 MiB, server size/SHA-256 verified before streaming. |
| `WriteFile(stream {part})` → `{}` | One header then exactly its declared bytes. Create parents; refuse an existing destination unless `overwrite`. Stage/hash-check then rename; toybox `mv -n` handles no-clobber writes (no `-T`: Android 10's toybox lacks it) (production `run_as_app` SELinux denies hard links). |
| `DeleteFile(app, path)` → `{}` | One regular file only; no root/directory/recursive deletion. |
| `ExportDatabase(app, name)` → stream `{part}` | Base `databases/name` first, then existing `-wal` and `-journal`; omit rebuildable SHM. Preserve committed WAL after force-stop. |
| `ImportDatabase(stream {part})` → `{}` | Base first, then optional WAL/journal; ≤ 3 distinct files / 64 MiB total, same app/overwrite policy. Stage/hash-check all bytes, replace bundle, remove old sidecars including SHM. No restart or SQLite binary required. |

Chunks are at most 1 MiB. Unsafe paths, malformed envelopes/headers/sizes/duplicates and
inconsistent upload targets are `INVALID_ARGUMENT`. Paths are normalized UTF-8, relative to
credential-encrypted private data: ≤ 1024 bytes, no absolute/traversal/empty components,
control/replacement characters, backslashes or reserved `.tap-private-` components. Reject
symlink parents/leaves on every access. Database names are basenames, never sidecar names.
The driver/instrumentation packages remain protected, including capability probes.

Other than the probe, require stopped app-UID processes (secondary/native/shared UID included)
before and after access. Explicit lifecycle mutations and data calls share a device-wide mutex;
UI/notifications/outside actors are not an OS-locked transaction and must not run concurrently.
No implicit stop, relaunch, clear, or app-data restoration on detach. A post-check failure can
follow a completed write; never infer that an error makes a mutation safe to replay.

Data refusal is `FAILED_PRECONDITION` / `APP_DATA`, with stable `detail`:
`RUN_AS_UNAVAILABLE`, `APP_RUNNING`, `SYMLINK`, `EXISTS`, `NOT_FOUND`, `NOT_REGULAR`, `LIMIT`,
`IO_ERROR`, `INCONSISTENT_SNAPSHOT`, `INCOMPLETE_IMPORT`, `UNSUPPORTED_PROCESS_SCAN`.
Kotlin/Python map these to `AppDataException` / `AppDataError` carrying detail and serial.
Transport/ADB uncertainty retains the existing status/reason, never retries a mutation.

Database replacement is not atomic across files. Definite commit-script failure rolls back;
process/device loss can leave a partial import. Retain `.tap-private-backup-*` recovery data
and refuse another import until explicitly repaired/cleared. Never silently launch into that
state or discard a retained backup. All this is app/schema/key dependent, not decryption.

Host spools use owner-only temporary directories; shell transfers are mode 0600, bounded and
journaled as initially absent before creation, so detach/recovery removes them. Stage uploads
through an owner-only host copy because adb push transmits source permissions. Private app
changes are not journal-restored. A host crash can leave owner-only host spools or private app
staging; do not treat those as portable backups. Events contain only package/operation
(`app_data_*`), never private paths or bytes. See [app-data.md](app-data.md) for decisions.

### DeviceDataService: contacts, calendar, call log, text messages (`device_data.proto`)

Every request carries `client_connection_id` and `attached_device_id`. Runs for the Android user on screen.

| RPC | Semantics |
|---|---|
| `CreateContact`, `CreateCalendarEvent`, `CreateCall`, `CreateTextMessage` | Create one record and return it as read back. Its removal is journaled before the first row is written; detach or the next attach removes every record the attachment created. Limits: 10 phones, 10 emails, 5 reminders, 1000 characters for a text, 10 000 for a note, description or message body. A wrong value is `INVALID_ARGUMENT` before anything is sent, and names the field only. |
| `ListContacts`, `ListCalendarEvents`, `ListCalls`, `ListTextMessages` | The last 1000 records on the device, the last added first, whoever added them; `added_by_tap` marks this attachment's. |
| `UpdateContact`, `UpdateCalendarEvent`, `UpdateCall`, `UpdateTextMessage` | Change the `fields` named (proto field names) of one record that this attachment created, starting from what is on the device now, and return it as read back. The id stays. An event stays in its calendar, a message in its folder and conversation. An unnamed `end_ms` follows `start_ms`. No fields, or an unknown one, is `INVALID_ARGUMENT`. |
| `DeleteDeviceData(kind, id)` | Delete one record that this attachment created. Updating or deleting any other is `DEVICE_DATA`. |

Contacts and the calendar need API 26, text messages 29, the call log 31 (`UNSUPPORTED_API`). A refusal by Android, or a
record that does not read back, is `FAILED_PRECONDITION` / `DEVICE_DATA`. A lost connection during a change is
`UNAVAILABLE` with an unknown effect, and never repeated. Events have only the operation, never the data. Reasons: [device-data.md](device-data.md).

### AnalysisService: traces, profiles and heap dumps the caller has (`analysis.proto`)

Analysis of files the caller already holds (a system trace, an ART method trace, a simpleperf profile, an
`am dumpheap` hprof), with no device or driver. Every RPC is an upload like `AppService.Install`: the first
message is the header, then `chunk`s (the clients send 1 MiB) until `size_bytes` (1 B..4 GiB)
arrived; the server spools them to an owner-only file (a mapping, `mapping_chunk`s until the
header's `mapping_size_bytes`, up to 1 GiB, to a second one) under `<state>/uploads` and deletes it when
the call ends. The header is checked before any chunk is read: `client_connection_id` must name a
live connection (`NOT_FOUND`), the size must fit and the query must ask for something
(`INVALID_ARGUMENT`); a chunk first, missing or extra bytes are `INVALID_ARGUMENT`. `timeout_ms`
(unset or 0 = 10 minutes) covers loading and every query, or the leak search: past it the work is
stopped and the call is `DEADLINE_EXCEEDED` (`HOST_WAIT_TIMEOUT`, `waited_ms` = the timeout).
At most two analyses of each kind run at once; others wait. A response over 48 MiB, or a
trace analysis over 2,000,000 values (rows times columns), is `RESOURCE_EXHAUSTED`: ask a narrower query. Cancelling the call stops the work.

| RPC | Semantics |
|---|---|
| `AnalyzeTrace(stream {header: TraceAnalysisHeader \| chunk \| mapping_chunk})` → `{startups, frames, heap_classes, sql, trace_processor_version}` | Loads the file into one Perfetto Trace Processor (`DaemonConfig.traceProcessor`: `tap start/serve --trace-processor PATH`, `TAP_TRACE_PROCESSOR`, default `trace_processor_shell` on `PATH`; run as `PATH -D --http-port <loopback port> --no-ftrace-raw <file>` and stopped with its children afterwards) and answers what the header asks: `startups` (stdlib `android_startups` + `android_startup_time_to_display`: package, type, `ts_ns`, `duration_ns`, optional TTID / TTFD), `frame_packages` (per package, `actual_frame_timeline_slice` rows with the expected duration, layer, jank types (empty when on time), present type, on-time finish, GPU composition; Android 12+ traces), `heap_classes` (`heap_graph_object` per class and heap: instances, shallow and native bytes, largest first; `heap` default app, `include_unreachable`, one `package_name`; original class names with a mapping) and `sql` (each statement's last result, cells as long / double / string / bytes / unset for NULL). An SQL error or a file Trace Processor cannot load is `INVALID_ARGUMENT` with its message; a binary that cannot run is `FAILED_PRECONDITION` (`DAEMON_PRECONDITION`) naming the start option. |
| `AnalyzeCpuProfile(stream {header: CpuProfileHeader \| chunk \| mapping_chunk})` → `{functions, threads, stacks, event, events, samples, event_count, lost_samples, package_name, android_api, simpleperf_version}` | Runs the host simpleperf (`DaemonConfig.simpleperf`: `tap start/serve --simpleperf PATH`, `TAP_SIMPLEPERF`, default `simpleperf` on `PATH`) as `report-sample --protobuf --show-callchain` over a `perf.data` file and sums the samples of one event (`event`, default the first recorded): per function (name, file, self and total samples and event counts, largest self first), per thread and, with `stacks`, per distinct call stack (indexes into `functions`, innermost first). `main_thread_only` keeps samples whose thread id is its process id. `android_api` is absent when the profile does not say (Android 10). A file simpleperf cannot read or an event the profile lacks is `INVALID_ARGUMENT`; a binary that cannot run is `FAILED_PRECONDITION` (`DAEMON_PRECONDITION`) naming the start option. |
| `FindLeaks(stream {header: FindLeaksHeader \| chunk \| mapping_chunk})` → `{application_leaks, library_leaks, unreachable_objects, metadata, analysis_duration_ms}` | Shark 2.14 (under the original names when the upload has a mapping) with LeakCanary's Android defaults (reference matchers, object inspectors, leaking-object filters, metadata extractor) over an Android hprof: each leak's signature, short description, a library leak's description, retained bytes and objects (unless `skip_retained_size`) and every reference path as Shark prints it, plus the unreachable object count and Shark's metadata (`Build.VERSION.SDK_INT`, ...). A file Shark cannot read, a JVM heap dump included, is `INVALID_ARGUMENT`. |

### WatchService: read-only watching (`watch.proto`)

A watcher owns nothing: it names no client connection, never claims Observe, never renews a held
connection's idle time, and its streams ending changes nothing for what it watches. Anyone with
the daemon token can watch, typed text and screens included (the trust boundary is the token, as
for every RPC).

| RPC | Semantics |
|---|---|
| `Watch(after_seq)` → stream `WatchResponse{connections, activities, dropped}` | The daemon-wide activity log (`ActivityLog`, last 10000): `connection_opened{name, held}`, `connection_closed{reason}`, `device_attached{attached_device_id, serial, generation}`, `device_detached{…, reason}`, every logged call as it starts (`call_started{call}`: the `LoggedEvent` before it ran, without seq, duration, outcome or finish) and when it ends (`event`, the same `LoggedEvent` as `Events`), `test_started` and `test_finished` (Tests, above), each with a daemon-lifetime `seq`. A watcher pairs the two by connection, serial and `started_monotonic_ns`; a cancelled call ends with an `event` marked `indeterminate`. The first response carries the live connections (sorted by name) and the backlog after `after_seq`; later ones carry live activity. Backlog and live registration are atomic (no gap, no repeat). `dropped` counts evictions since the daemon started. Each reader has a bounded queue (1024); a slow reader gets `RESOURCE_EXHAUSTED` and resumes after its last seq. Negative cursor: `INVALID_ARGUMENT`. |
| `WatchVideo(serial)` → stream `{header | frame}` | One device's screen as H.264 (below). |
| `WatchLog(attached_device_id, after_cursor)` → stream `WatchLogResponse{entries, dropped, clock_id}` | One attachment's device log (`LogEntry`, as `ReadLog` with `follow` and no filter, redacted the same way): what the daemon still has after `after_cursor`, then live. The first response carries `dropped` and the `clock_id` of `LogEntry.host_monotonic_ns`. The stream ends normally when the device is detached. Unknown attachment: `NOT_FOUND`; capture off: `FAILED_PRECONDITION`; a reader that falls too far behind: `RESOURCE_EXHAUSTED` (read again after the last cursor). The attachment id comes from `Watch` (`device_attached`, or the snapshot). |
| `WatchPerformance(attached_device_id)` → stream `WatchPerformanceResponse{capture_number, samples}` | The performance capture a test runs on the attachment (`StartPerformanceCapture`), polled from the sampler every 250 ms (`DevicePerformance.watch`); it starts none. `capture_number` counts captures per attachment from 1; a first response with 0 says none has run. A stream starts at the first sample of the running (or last) capture, at most 2 000 samples of a kind per response, each once: responses of one number are concatenated. `windows` is always the whole list, `finished_monotonic_ns` is 0 until everything of an ended capture is sent. Without the stop-time parts: `frame_counters`, the clock drift, and the exact cut at start and stop. Later captures follow; the stream ends normally at detach. Unknown attachment: `NOT_FOUND`. |

`WatchVideo` checks the inventory (blank, unknown or offline serial: `INVALID_ARGUMENT`) but never attaches, enables screenshots, wakes the display or sends
input. One optional scrcpy 4.1 producer serves all readers for that serial; its server JAR is
`DaemonConfig.scrcpyServer` (`tap start/serve --scrcpy-server JAR`, or `TAP_SCRCPY_SERVER`; not
bundled). Without one the call is `FAILED_PRECONDITION` / `DAEMON_PRECONDITION`; a server of
another version is reported as a version mismatch. Source details and evidence are in
[shared-video.md](shared-video.md).

`WatchVideoResponse` contains a `VideoHeader` or `VideoFrame`. Header: stream and clock
identity, encoded dimensions, Annex B SPS/PPS. Frame: sequence, original device PTS in
microseconds, key flag, Annex B access unit, full-packet host receipt monotonic nanoseconds
and epoch milliseconds. These are not device input/capture timestamps. A changed header
resets decoding/retention; clocks are comparable only within the same clock identity (the
same `clock_id` as `LoggedEvent`).

Subscriptions atomically register and snapshot the header and the current GOP (the latest
key frame and the frames since), then receive live packets. The daemon keeps no other video
history: looking back is the reader's job (the watcher keeps its own). A GOP over 16 MiB
(`VIDEO_JOIN_BYTES`) is not kept; a reader joining then waits for the next key frame. Limits: four producers, eight readers per producer; each reader queue is 128
updates / 4 MiB. Slow readers receive `RESOURCE_EXHAUSTED` (`VideoReaderOverflowException`),
never blocking the producer or owner. Cancellation removes only that reader; last-reader exit
stops capture. A stopping producer cannot be replaced before cleanup ends; after a cleanup that
failed, the next capture on that serial repeats it first and is refused until it succeeds (`CaptureGate`, video and audio). Daemon shutdown stops all producers within its existing deadline. Optional
capture failures are `UNAVAILABLE` with `DAEMON_PRECONDITION`. No owner or journal state is
changed.

### Failures (`failure.proto`, `daemon/grpc/common.kt` `Throwable.toStatus()`)

Every non-OK status carries a serialized `tap.v1.Failure` in the binary trailer
`tap-failure-bin`: a `FailureReason`, the `serial` when the failure is about one device,
`waited_ms` for a busy lock or a host wait, `evidence_id` when the screen of that moment is kept
(`EvidenceService`), and the driver `error_code`/`detail` for a failed
host-issued command. Clients switch on `reason`; the status message is for humans and may
change. A status without the trailer did not come from the daemon (a proxy, a transport
failure, a client-side deadline).

`outcome` says what the call had done to the device when it failed. `reply { }` installs a `DeviceEffect` in the call's
coroutine context; `AdbProcessRunner` and `DriverClient` count each command they send that is not known to only read
(`isDeviceRead`, an allowlist: a command nobody recognises is a change) and each answer. Nothing sent: `NOT_STARTED`;
all answered: `FAILED_AFTER_START`; one unanswered: `UNKNOWN`. An adb command that failed without output, was killed by a signal or
ended with adb's own `error:` is unanswered (`isDeviceAnswer`). Failures of processes the counters do not see (the
driver's start, recordings, traces, profiles, the emulator, the microphone), uncertain effects the host core names
itself, and `INTERNAL` are `UNKNOWN`. Response streams do the same (`Flow.replies()`). Clients take `UNSPECIFIED`, and a
status without the trailer, for `UNKNOWN`. For a driver command answered with an error result, clients derive the same from
`CommandEvidence.input_outcome`. An event's `indeterminate` is `outcome` `UNKNOWN` or `UNSPECIFIED`.

| Condition | gRPC status | `FailureReason` |
|---|---|---|
| Missing or wrong token | `UNAUTHENTICATED` | `UNAUTHENTICATED` |
| Unknown client connection / attached device | `NOT_FOUND` | `UNKNOWN_CLIENT_CONNECTION` / `UNKNOWN_ATTACHED_DEVICE` |
| Attached device owned by another connection | `PERMISSION_DENIED` | `NOT_OWNER` |
| Invalid argument (`InvalidArgumentException` from servicer checks, `InvalidCommandException` from pre-flight command validation) | `INVALID_ARGUMENT` | `INVALID_ARGUMENT` |
| Lock held: no wait / after `lease_timeout_ms` | `FAILED_PRECONDITION` / `DEADLINE_EXCEEDED` | `DEVICE_BUSY` |
| Host wait timeout / ADB timeout | `DEADLINE_EXCEEDED` | `HOST_WAIT_TIMEOUT` / `ADB_TIMEOUT` |
| Device quarantined | `FAILED_PRECONDITION` | `DEVICE_QUARANTINED` |
| App lifecycle postcondition | `FAILED_PRECONDITION` | `APP_LIFECYCLE` |
| Debuggable private data refused/failed (stable `detail`) | `FAILED_PRECONDITION` | `APP_DATA` |
| Contacts, calendar, calls or messages: Android refused, a record did not read back, or the one to remove is not this attachment's | `FAILED_PRECONDITION` | `DEVICE_DATA` |
| Driver build mismatch | `FAILED_PRECONDITION` | `DRIVER_BUILD_MISMATCH` |
| ADB reap uncertain | `FAILED_PRECONDITION` | `ADB_REAP_UNCERTAIN` |
| Host-issued driver command failed | `FAILED_PRECONDITION` | `DRIVER_COMMAND` |
| Duplicate Observe, daemon closing | `FAILED_PRECONDITION` | `DAEMON_PRECONDITION` |
| Ref not in the latest snapshot / ref without a selector | `NOT_FOUND` / `FAILED_PRECONDITION` | `UNKNOWN_REF` / `REF_NOT_ADDRESSABLE` |
| Evidence no longer kept, or never captured | `NOT_FOUND` | `UNKNOWN_EVIDENCE` |
| No device-log marker with the name a read starts from | `NOT_FOUND` | `UNKNOWN_LOG_MARKER` |
| Device-log call on an attachment with `capture_logs = false` | `FAILED_PRECONDITION` | `DAEMON_PRECONDITION` |
| Device-log follower too far behind | `RESOURCE_EXHAUSTED` | `DAEMON_PRECONDITION` |
| Device events lost (a stream fell behind, the driver's buffer overflowed), more than 64 event streams | `RESOURCE_EXHAUSTED` | `DAEMON_PRECONDITION` |
| Device events on a driver connection that did not negotiate them | `FAILED_PRECONDITION` | `DAEMON_PRECONDITION` |
| Device below the call's API level | `FAILED_PRECONDITION` | `UNSUPPORTED_API` (detail `REQUIRES_API_<n>`) |
| A device setting did not read back as written | `FAILED_PRECONDITION` | `DEVICE_SETTING` |
| A device file exists and is not this session's, its directory is missing, it is not a regular file, or it did not read back | `FAILED_PRECONDITION` | `DEVICE_FILE` |
| Shell command over the output limit | `RESOURCE_EXHAUSTED` | `DAEMON_PRECONDITION` |
| Device lost before a shell command's exit code (outcome `UNKNOWN`) | `UNAVAILABLE` | `ADB_FAILED` |
| A recording of that name is running, or 4 already are | `FAILED_PRECONDITION` | `RECORDING_ACTIVE` |
| A recording did not start, produced nothing or was never started | `FAILED_PRECONDITION` | `RECORDING` |
| Live audio without a scrcpy server on the daemon | `FAILED_PRECONDITION` | `CAPTURE_BACKEND_MISSING` |
| Live audio capture did not start, or ended | `UNAVAILABLE` | `AUDIO_CAPTURE` |
| Saved map: no such map, screen, edit or picture / name taken by an import / change that does not apply, selection without the app / storage limit or full disk | `NOT_FOUND` / `ALREADY_EXISTS` / `FAILED_PRECONDITION` / `RESOURCE_EXHAUSTED` | `APP_MAP` |
| The device refused the microphone audio policy, the injection helper failed or stopped, or an injection already runs | `FAILED_PRECONDITION` | `MICROPHONE_INJECTION` |
| Analysis input the tool rejects (file does not load, SQL error, not an Android hprof) / no runnable Trace Processor or simpleperf / result over 48 MiB / past `timeout_ms` | `INVALID_ARGUMENT` / `FAILED_PRECONDITION` / `RESOURCE_EXHAUSTED` / `DEADLINE_EXCEEDED` | `INVALID_ARGUMENT` / `DAEMON_PRECONDITION` / `DAEMON_PRECONDITION` / `HOST_WAIT_TIMEOUT` |
| Session unusable (poisoned driver connection) | `ABORTED` | `SESSION_UNUSABLE` |
| Driver start failure | `UNAVAILABLE` | `DRIVER_START_FAILED` |
| ADB command failure, gated ADB runner | `UNAVAILABLE` | `ADB_FAILED` |
| Command transport failure | `UNAVAILABLE` | `DRIVER_TRANSPORT` |
| Anything else, including a bare `IllegalArgumentException`/`IllegalStateException` | `INTERNAL`; the stack goes to the daemon log | `INTERNAL` |

### Defaults

`Info` returns `defaults` (`action_timeout_ms` 10 s, `wait_timeout_ms` 10 s,
`lifecycle_timeout_ms` 30 s, `idle_stable_ms` 200 ms, `acquire_timeout_ms` 300 s), the values
the daemon applies to an omitted timeout (`daemon/grpc/common.kt` `Defaults`). The clients' own
defaults are pinned to the same numbers by `contracts/conformance/client-conformance.json`,
which the daemon, Kotlin and Python unit suites all load.

Driver-level outcomes never become gRPC errors; they are `CommandResult` values.

## 4. Implementation notes

`TapDaemon` (`host/daemon/.../daemon/`) holds all state:

- client connections;
- attached devices, each with an `ownerConnectionId`;
- the once-per-serial driver install memo.

It has no gRPC types. The three `*Service` classes in `io.github.noamcohen48.tap.daemon.grpc` extend the
grpc-kotlin `*CoroutineImplBase` classes. They only unwrap the request, call `TapDaemon` or
`:host:core` and wrap the reply, through `reply { … }`, which keeps cancellation intact.

- **Observe:**
  - `observeAcquire` claims the sole observer and registers a close callback that completes the
    stream with `closing`.
  - The stream's `finally` calls `disconnectObservedClient`, which ignores a stale token.
  - Disconnect removes the connection and its devices under the lifecycle lock, then closes
    those devices concurrently outside it.
- **Held connections:**
  - `connectClient(name, holdIdleMs)` registers one and launches its idle reaper instead of the
    observe-grace reaper; `observeAcquire` refuses it.
  - Every lookup that names the connection (`attachDevice`, `attachedDevice`, `detachDevice`)
    counts the call as running until the calling coroutine's job completes — for a servicer,
    the gRPC call — so a call longer than the idle timeout never has its connection ended
    under it. The idle clock restarts when the last running call finishes.
  - Expiry is an ordinary `disconnectClient(…, "idle for Nms")`.
- **Saved device state:**
  - Rotation, the device conditions and app languages share one mechanism. Before the session's
    first change of a value, the server reads it (`settings get`, `cmd uimode night`, `wm
    density`, `cmd locale get-app-locales`) and appends it to the journal's `savedState`
    (`{key, value}`; keys `setting:<namespace>/<name>`, `uimode:night`, `wm:density`,
    `locale:<package>`, `network:airplane|wifi|mobile_data`, `system-locales`, `mock-location-providers`, `appop:<package>/<op>`, `driver-notification-listener`,
    `file:<path>`, `media:<path>`; a null value = absent). Later changes of the same value
    capture nothing. Pushed files and added media are only ever captured as absent: restoring
    deletes what the session created.
  - Detach writes the values back newest first (locking auto-rotate first when rotation is
    among them), reads every one back, then clears `savedState`. A value that does not come
    back fails the detach and quarantines the device.
  - When the daemon died before detach, the next attach restores the journaled values right
    after journal recovery; one that does not come back quarantines with reason
    `DEVICE_STATE_RESTORE_FAILED: …`. A journal without saved state omits the field.
  - A quarantine whose only failure was such a restore (no unreaped ADB child, no driver that
    may still run, no timeout) is journaled `restoreRetryable` and listed with
    `retry_on_attach`. The next attach, or `tap doctor --fix`, stops any leftover driver, drops
    the journal's forward and writes the values again; once they read back the journal is
    CLOSED and the attach goes ahead. Otherwise it stays quarantined, still retryable, and the
    attach fails `DEVICE_QUARANTINED`. Every other quarantine reason is unproven device state
    and is never lifted on its own.
- **Detach / close:**
  - Each device close has a bounded budget. The `DeviceSession` gets that budget minus a small
    margin, so its own cleanup finishes before the daemon gives up on it.
  - A session poisoned before close reports the poison as the detach `detail`.
- **Shutdown:**
  - One total deadline (30 s) covers `TapDaemon.close` and gRPC termination, with 10 s per
    attached device.
  - Once it is exhausted, the remaining cleanup is launched without being awaited. A
    non-terminal journal is recovered by the next attachment.

## 5. Client expectations

A conforming client:

1. Reads the endpoint and token from `daemon.json`, or is given both, and sends the token on
   every call.
2. Connects and starts `Observe` within 30 s, before attaching any device, and keeps the stream
   open for the connection's life. It treats `closing` as the end of the connection.
3. Attaches several devices in sorted serial order (a global lock order) and detaches every
   device it attached.
4. Treats an `error` outcome as a typed failure keyed on `error.code`, and never retries a
   mutation on `INDETERMINATE`, nor a call whose `Failure.outcome` is not `NOT_STARTED`,
   whatever its reason: the device may have carried it out. Maps RPC failures by that trailer's reason, never by
   the status message.
5. Puts a client-side deadline on every call that is longer than the command's own timeout.

## 6. Not implemented

- No remote (non-loopback) mode.

## AndroidSystemService

Attachment-owned Android system-server reads. The activity stack returns ordered display and
task IDs with activity components, lifecycle states and user IDs. `FragmentStack`,
`ListServices`, `ListJobs` and `ListAlarms` take an `AppTarget`. These reads use AOSP dump layouts from API 29
onward. `ListExitReasons` takes an `AppTarget` and requires API 30. Android's retained exit
history is independent of attachment crash and ANR tracking. See the
[Android system controls decision](system-controls.md) for coverage and source tags.
`ListWakeLocks`, `AudioUsage` (players, recorders and focus), `ListLocationRequests`,
`ListSensorListeners` and `ListAppOps` take an `AppTarget` too (API 29+) and report what the app
uses now. An entry that cannot be read fails the call, so an empty list means the app has none.
Unrecognized layouts fail with `FAILED_PRECONDITION`. Calls record their operation name in
the attachment event log.

`FragmentStack` returns the AndroidX fragment managers of a package's activities, top activity
first, with nested child managers and back stack operations. An activity without an instance
(`loaded` false) or without AndroidX fragments has no `fragment_manager`. An app that does not
answer the dump fails the call with `FAILED_PRECONDITION`; there is no partial result.

The same service exposes `KillBackgroundApp`, `RunJob`, `SetDoze`,
`SetStandbyBucket`, `UnplugBattery`, `SetBatteryLevel` and `SendTrimMemory`.
Background kill returns named package process identities observed before the request and
the subset still alive after the observation window. RunJob success means Android accepted
the request. Job namespaces require API 34. Standby buckets require API 28, with RESTRICTED
from API 31. The remaining controls are available from Tap's API 26 floor. Tap journals
the original Doze force mode, standby bucket per user and package, and live battery state.
A lost mutation reply has `outcome` `UNKNOWN`.

`StartIntentActivity`, `SendBroadcast`, `StartIntentService` and `StopIntentService` take
the same structured `AndroidIntent` on an attachment. An explicit service component is
required. Android may return a resolver activity for an implicit activity launch. A broadcast's
result code is the shell broadcast result, not a delivery count. Android's component export,
URI permission and protected-action rules apply. Logs contain the operation name only.
