# Pool, leases and the journal lock — what the daemon owns and why

Date: 2026-09-20. Decision record for the Phase 2 pool. It explains the pieces that existed
after the first cut, why two of them were removed, and why the third stays. The original design described a
host-side pool with roles and constraints; this record supersedes it, with the owner's approval.

## The three pieces the first cut had

| Piece | Where | What it was |
|---|---|---|
| **Roles + constraints** | `TapService.acquire`, proto `DeviceConstraints`/`RoleRequest`/`Assignment`/`DeviceFacts` | A test asked for named roles (`sender`, `receiver`), each with optional constraints (serial, API range, emulator, model substring); the service matched free devices to roles, most-constrained first, all-or-none. `Facts` (API level, manufacturer, model, emulator flag), gathered once per serial with `getprop`, existed to be matched against. |
| **Pool lease** | `TapService.leases: serial → Leased(run)`, proto `Acquire`/`Release` | An in-memory reservation: "run X owns this serial until it releases it or its liveness stream drops". `Open` refused a serial the run had not leased; `Release` refused a serial with an open session. |
| **Journal lock** | `SessionJournalStore.acquireLease()` in `:host:core` | `FileChannel.tryLock()` on `~/.tap/sessions/<serial>.lock`, taken by `DeviceSession.open` and held until close. |

## Decision 1 — roles and constraints leave the service (commit e7d6004)

The service should be a simple executor over **serials**. Which device plays which part in a
test is the runner's business, and the runners (JUnit extension, pytest plugin) already had
the role names; they now map roles to serials themselves: `tap.device.<role>` pins, then
`tap.serials` in declaration order, otherwise the service inventory (free devices first).

`DeviceFacts` first stayed in the device list (then `Inventory`, now `ListDevices`) as information, then went too (the commit after
4213140): with no matcher there is nothing to feed, the inventory's job is "which serials
exist and are they free or quarantined", and anything richer is in the driver's `DeviceInfo`
once a session is open. It also removes a `getprop` round trip per new serial. A client that
wants to choose by API level or emulator-ness reads `getprop` itself. The removed matcher and
facts are under `archive/pool-roles/`.

Amended (2026-11-02): the facts are back in `ListDevices` as information
(`DeviceEntry.properties`: API level, manufacturer, model, emulator), still without a matcher in
the service. "The client reads `getprop` itself" did not hold: every ADB call lives behind the
server (the layering invariant), so a client's only other way to learn a device's API level was
to attach it, a driver start per device, before it could choose. The pytest plugin matches its
role criteria (`tap_devices(left={"min_api": 30})`) client-side over that list. The cost is one
`getprop` dump per serial while it stays online, cached in the daemon; a device that does not
answer is listed without properties rather than failing the list.

Consequence to know about: with nothing configured, two processes starting at once may pick
the same free serial; the second waits for the first rather than being steered to another
device. Fixing that belongs in the client's selection, not the service.

## Decision 2 — the pool lease goes too (this change)

What the service must guarantee is "one session per device at a time, across every process on
the machine". The journal lock already guarantees exactly that, at the OS level, with no
bookkeeping. Measured against it the pool lease added:

| It added | Verdict |
|---|---|
| A reservation before the (slow) session open, so a busy device is refused at `Acquire` instead of mid-open | Marginal. `Open` takes the lock first and refuses the same way. |
| Waiting for a busy device | Useful — kept, as a bounded wait **inside `Open`** on the file lock (`AttachDeviceRequest.lease_timeout_ms`, `DEADLINE_EXCEEDED` when still held). No table, no run→serial state. |
| All-or-none for multi-device "so two tests each holding one of two devices cannot deadlock" | Not the only way. Clients open their devices in **sorted serial order**; with a global lock order deadlock is impossible. Cost: the first device idles for the seconds it takes to open the second. |
| Freeing devices when the client dies | Already covered: run close tears down sessions, and the OS drops the file lock with the process. |

So the pool lease was a second, softer copy of the lock plus scheduling rules the service had
to maintain and expose (`LEASED(run)`, "acquire before open", "close before release"). It is
gone: the device service only lists devices; the connection (then `Run`) has no leases;
`DisconnectResponse.devices_released` is reserved. `ListDevices` still reports `LEASED` — derived by probing the lock (`isLeased()`),
with `held_by_client_connection_id` set when the holder is one of this daemon's own sessions. The removed
code is under `archive/pool-leases/`.

## Decision 3 — the journal lock stays

It is a different kind of thing: not scheduling, but the guard that makes the **journal**
trustworthy, and several "must not regress" invariants are built on the journal:

- **Generation is monotonic per device across processes.** "Request IDs are strictly
  increasing per session generation; old generations are rejected" only holds if the
  generation never repeats. `open` reads `prior.generation + 1` from the journal. Without a
  durable record a fresh process would restart at 1 and a leftover driver from a crashed
  process would accept its requests.
- **Serial-specific forward cleanup.** "Never `forward --remove-all`" means we must know which
  forward we own; the journal records the host port so recovery removes exactly that rule and
  force-stops exactly that driver PID.
- **Quarantine** must outlive the process that detected the problem.
- **Crash recovery**: a `CREATING`/`ACTIVE` record left behind is reconciled against the real
  device before anything starts.

All of that is read-modify-write on one file per device by whichever process opens next. Two
processes doing it concurrently would both read generation *n*, both write *n+1*, both start a
driver on the same port — the corruption the journal exists to prevent. The lock is the
cheapest guard: one `tryLock`, held for the session, released by the OS on death, nothing to
expire or reconcile. It is also the only thing that stops `host/validation` (which uses
`:host:core` directly, by design), a stray second `tap serve`, or a future client that bypasses the daemon
from stepping on a live session. Removing it would mean building a worse replacement.

## Decision 4 — no daemon-side device allow-list (September 2026)

`tap serve --serials a,b` (the former `ServiceConfig.allowedSerials`) is removed. It only filtered
`ListDevices`; `AttachDevice` never checked it, so it was an advertising knob that looked like
access control. Device choice is the client's (`tap.serials` / `tap_serials`, Decision 1), and
isolating two groups of devices on one machine is done with two daemons using different `--state-dir`s.
Daemons of different API epochs in one state dir share the journal lock (`daemon-startup.md`), so they take turns on a device.
The daemon offers every device ADB lists.

## Decision 5 — a bounded idle runtime is not a lease (November 2026)

Approved with the fast-attach work (`fast-attach.md`). The daemon keeps clean instrumentation available
between independent attachments for up to 60 seconds by default. Set
`--driver-idle-timeout-ms 0` to disable reuse. This does not restore the removed pool lease or extend a test's ownership.

- Each attachment still acquires the same serial file lock, advances the durable generation,
  authenticates with fresh one-use credentials and owns all saved state until restoration.
- A clean terminal wire handshake joins the command lanes and mock-location emitter, destroys
  UiAutomation, drops listener/shell identity, and invalidates the old credentials. No commands
  can run while idle. Host restoration finishes before releasing the serial lock.
- The resulting journal is `CLOSED`, `runtimeIdle=true`, with empty saved state and the exact
  runtime PID/start token/instance/boot/port identity. It contains no next-session secret. The
  cache is daemon-local memory; another process cannot adopt it and follows cold recovery.
- An idle runtime holds **no device lock** and the device is FREE. Bad handshakes cannot extend
  its absolute 1–300 second deadline. Exiting idle instrumentation cannot restore an earlier
  rotation snapshot because automation was already destroyed before the lock was released.
- Attach and host eviction take the serial lock before reading/modifying the journal or
  touching the device. Eviction checks the old entry against the live journal and process
  start token; it cannot kill a newer generation or a reused PID. An active foreign owner
  makes eviction defer, not force its way in. Cleanup removes only the exact owned forward.
  A device that cannot be reached then (unplugged, stopped, hanging) keeps its idle record: nothing of a test is
  left on it, and the next attach stops the driver and removes the forward before it starts. Only an ADB command or an
  instrumentation child of this host that cannot be reaped quarantines it (`DriverRuntimeCacheTest`).
- Cold policy, changed APKs/boot/identity/forward/rotation baseline, inspection, startup overrides,
  synchronization use, poison, incomplete work or failed restore refuse reuse. A warm setup
  failure before exposure may cold-open once; no client input has run and no mutation is replayed.
- Shutdown stops accepting cache entries first and starts idle eviction alongside active-session
  cleanup, within the existing shutdown budget. The driver deadline remains a backstop after a
  host crash. A known-clean identified idle runtime is not an abandoned session in `tap doctor`.

This deliberately changes process lifetime, not session lifetime or ownership. It uses a
narrow instrumentation-only disconnect bridge, exercised on API 29/API 34; failure takes the
verified cold cleanup path. Read-only sessions do not introduce settings writes when the
unchanged baseline is read back; typed rotation changes retain full stable restoration. A
baseline change forces a new process rather than reusing Android's cached rotation snapshot.

## Decision 6 — another device at the same serial is not a reboot (January 2027)

A serial such as `127.0.0.1:15564` or `emulator-5554` is an address. When a phone went away during a session, the
journal quarantined the address, so the next phone that got it was refused; had the server crashed instead, the
next attach would have written the old phone's settings to the new one.

- The journal now records which device the session ran on (`DeviceIdentity`, read in one shell during attach): boot id, the
  start time of Android's init, `ro.serialno` and user 0's `android_id`.
- An unfinished journal (quarantined, open, or with settings to put back) closes at attach, and its settings are dropped,
  only when **Android started again and** the hardware serial differs. Where the hardware serial says
  nothing (emulators of one release share it, containers have none) a different `android_id` decides instead.
- Everything else stays protected: a reboot, a value that could not be read, a journal of an older engine, and a phone whose
  `android_id` changed but whose hardware serial did not (a factory reset, or somebody wrote it).
- The boot id alone would not do. It changes with every reboot, and containers on one kernel (DroidForge) share it:
  two leases at one address had the same boot id, and differed in init start time and `android_id`.
- A quarantine over a process of this host that could not be reaped (`hostProcessUncertain`) stays: that process could
  still reach whatever device is at the serial.
- Emulator controls are kept, because the emulator process can outlive the Android in it; `restoreStateGroups` decides.
- `ListDevices` reports such a device as free, `tap doctor` reports the old session and `--fix` closes it, and detach, when the
  connection to the driver was lost, checks the identity before it writes settings back.
- Known limit: on an emulator or container, a test that overwrites `android_id` and then reboots looks like another device.
- Accepted cost: once another device was used at the serial, the old device's settings are forgotten. If that device comes
  back, it keeps what the interrupted session had set. The journal is kept per serial, as with `tap unquarantine`.

Tests: `ReplacedDeviceTest`, `TapDaemonLifecycleTest`.

## A forward that is already gone (January 2027)

Detach counts a forward that no longer exists as removed. The ADB server drops a device's forwards when its
connection ends, so after adbd restarted, removing ours failed and quarantined a healthy device. `Adb.removeForward` checks the list
after a failed removal; a forward still listed is a failure. Tests: `ForwardRemovalTest`.

## Why the lock and the journal at all — compared with Appium and Maestro

Asked in September 2026: why not just kill and reinstall the driver when a connection opens,
like other tools? The honest answer separates the two mechanisms.

**The lock is essential and cheap.** Tap's model is several independent processes (a Gradle
test JVM and a pytest run, or two JVMs) sharing one machine's devices through one daemon.
Two processes driving one device is garbage — a second `am instrument` kills the first, and
interleaved input corrupts both tests — so something must say "this serial is taken". An OS
file lock is the smallest possible arbiter: no lease table, no expiry, no heartbeat, released
by the kernel when the holder dies.

Appium and Maestro do not have this lock because they do not have this problem: they are
**single-owner by convention**. Appium runs one session per UDID and a second session on the
same device simply kills the previous UiAutomator2 server and takes over; allocation across
processes is pushed up to Selenium Grid / DeviceFarmer / the CI's device pool. Maestro is one
CLI process that picks a device and never coordinates with another Maestro. If Tap ever became
"one process per machine", the lock would be redundant; as long as the shared daemon is the
model, it is the minimum.

**The journal is more than the minimum.** "Reconcile by force on open" — kill any running
driver instrumentation, remove our forward, reinstall the driver APK only when its
version/checksum differs, start fresh, remember nothing — is exactly what Appium and Maestro
do, and it works. Tap already does most of that (`recoverJournal` → `forceStopDriverAndVerify`,
forward cleanup; each attach checks both installed APK digests under the serial lock and
reinstalls only on a mismatch, missing package, split install or unreadable digest — reinstalling
every session would cost ~3–5 s each, prohibitive with per-test sessions). What
the journal adds beyond reconcile-on-open, ranked by how much it earns its keep:

1. **The generation counter.** The invariant "request IDs strictly increasing per generation;
   old generations rejected" needs the next session to know the previous generation. This is
   the one thing that genuinely must survive across processes. (A random 64-bit per-session
   nonce would give the same rejection property without persistence; the plan chose monotonic.)
2. **Quarantine memory.** "The previous host died mid-reset / its cleanup could not be verified"
   is something Appium cannot remember — it hands the device out and the next test fails
   mysteriously. Tap refuses the device and says why in `ListDevices`. Real value on a
   long-lived shared pool; near-zero on a CI runner whose emulator is discarded after the job.
3. **Driver identity** (`pid` / start token / instance id) distinguishes "same driver still
   running, reuse" from "stale, kill". Reconcile-by-killing reaches the same state at the cost
   of a restart.
4. **`bootId`** — a reboot makes all prior state moot; cheap and useful.

All of it descends from the implementation plan's "a crashed host must not leave a device
half-used", which is a device-farm requirement.

**Standing position.** Keep it as is — it works and the device validation flow exercises it —
but do not grow it. If the real deployment turns out to be "ephemeral CI emulators plus a
developer's local phone", the honest simplification is: keep the lock and the generation
counter (a ~50-line file), drop quarantine / reset recovery, and reconcile by force on open like
Appium. That would be a deliberate departure from the plan and needs the user's approval and a
note here before it happens.

## Resulting model

- **Daemon**: client connections, attached devices, commands, app lifecycle, journals. `ListDevices` is a view.
- **Exclusive use** = the per-serial file lock, held by a live device session. `Attach` may wait for it.
- **Roles / device choice / ordering** = the client. Runners attach in sorted serial order and
  skip a test when the inventory has fewer usable devices than roles.
- **Deadlock freedom** comes from lock ordering, not from an atomic multi-acquire.
- `tap.acquireTimeoutSeconds` / `tap_acquire_timeout` keep their names; they now bound the wait
  in `Attach` for a device another session holds.
