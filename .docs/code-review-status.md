# Code review — what is left

A full review of the code (171 findings, 2026-09-26) is closed except for the items below, which are
parked by decision. Fixed findings and the review text are in git history. Update a row in the same
change that fixes it, and remove it once a test or device check proves the fix.

`Backlog`: hygiene, performance or fixture coverage, not pursued now. `Deferred`: synchronization,
which is unfinished. `Won't fix`: a risk accepted under the trusted-host threat model.

## Decisions

- **Driver assumes nothing about the app (2026-09-26, user).** The driver reports what it did
  and what Android returned; it does not verify effects. Consequences for text input
  (resolves DR-3, DR-4 and the verification half of DR-6):
  - `set_text` / `clear_text`: resolve exactly one node, perform `ACTION_SET_TEXT` on that
    node, report `ACTION_REJECTED` only when Android refuses the action. No `isEditable`
    pre-check, no read-back of the field's text.
  - `type_text`: inject the key events, report whether each was accepted. No `isEditable`
    pre-check, no read-back (since 2026-09-28 also no click or settle; see below).
  - Nothing is re-resolved after the action, so a selector that matches differently after
    the edit (the edited text, another element that now shows it, several matches) cannot
    affect the result. Tests assert outcomes with a selector that survives the edit
    (`element(resourceId("email")).waitUntil.textEquals(…)`).
  - Any other driver behaviour change is proposed to the user first.
- **Driver-assumption pass (2026-09-28, user; protocol 4.0).** Ten proposals reviewed one by
  one:
  - `tap` / `long_tap`: no `isEnabled` pre-check. `scroll`: no `isScrollable` pre-check.
    `swipe` / `scroll` return `done` (`moved` removed).
  - `scroll_until` removed from the driver; `scrollUntil` / `scroll_until` are client loops of
    `exists` + `scroll` in both SDKs (resolves DR-11, DM-15, P-15).
  - Key-up events carry their press's `downTime` (DR-6).
  - Snapshots and selectors use Android's raw text; `showing_hint` flags a displayed hint
    (DR-10: observations and selectors now agree).
  - Launch returns after `am start -W`; waiting for the window is the client's explicit
    `awaitAppVisible` / `awaitScreenStable`.
  - `type_text` has no target: it injects key events into the current focus, with no click
    and no settle (`TypeText.selector` and `DEADLINE_AFTER_FOCUS` are gone). Element
    `typeText` in both SDKs is `tap` → `await().focused()` (opt out with `awaitFocus = false`)
    → `device.typeText`. `set_text` stays the accessibility action; both are kept.
- **App and screen, no scopes; occlusion (2026-09-30, user; protocol 5.0).** Supersedes the
  scope half of the pass above; the record is `app-and-screen.md`.
- **Synchronization is WIP (2026-09-28, user).** The sync SDK/provider path is ignored for
  now; its findings (DR-12, DR-13, DR-14, SY-1, SY-2, SY-4, H-15) are Deferred, not Open.
  Protocol 5.0 only moved its inputs: the session no longer carries an AUT or sync authority
  (`DeviceOptions.syncAuthority` / `sync_authority` removed); `SyncBootstrap` / `SyncPoll`
  name `package_name` and `authority`, and the host sends `<package>.tap-sync` for the
  `AwaitIdle` target. The driver manifest's fixed `<queries>` authority (DR-12) is unchanged,
  so sync still works only for the fixture.
- **Threat model: the host and the devices belong to the tester (2026-09-28, user).** Tap
  runs in a development or CI environment where the machine and every attached device are the
  user's own. The per-launch secret and HMAC handshake exist to bind a host to *its* driver
  session (fencing stale generations, never talking to the wrong driver), not to defend
  against other local users or hostile apps. Hardening that only matters against those is
  not done; revisit before Tap runs on shared multi-user hosts or device farms.
  - DR-16 (secret visible in host `ps` via `am instrument` argv): accepted. The review's
    0600-file fix also does not work as written: the driver runs as its own app UID and
    cannot read a shell-owned 0600 file in `/data/local/tmp` (SELinux blocks app reads of
    shell data too). If it is ever needed, feed the `am instrument` command through
    `adb shell`'s stdin so the secret never appears in a host argv; on the device only
    shell and root can read another process's argv (Android 7+ `hidepid`).
  - DR-15 (an app on the device can keep the host out of the driver's accept loop by
    connecting and staying silent through the 10 s handshake timeout): accepted. It is a
    denial of service only; without the secret the app cannot authenticate. If it is ever
    needed, the stronger fix is a `localabstract:` socket whose accept checks the peer UID
    (adbd is shell 2000, or root) and closes anything else before reading, making each
    rejection immediate; concurrent handshakes with a short timeout only raise the bar.
- **Focus on logic, API and functionality (2026-09-28, user).** Findings that are hygiene,
  internal refactors or theoretical hardening are parked as **Backlog**: kept on record, not
  worked on unless they block a functional change. Security hardening beyond the trusted-host
  model is Won't fix (above).
  - P-9 / DR-22 / P-7: the per-code `mayHaveMutated` / `retryable` flags and the negotiated
    capabilities are consumed by nothing outside the driver. The only functional use,
    `CommandPipeline.afterGate` rewriting a "nothing changed" code to `INDETERMINATE` once the
    mutation gate opened, is correct; the remaining inaccuracies (`PAYLOAD_TOO_LARGE` on the
    read-only hierarchy dump, `CANCELLED` flagged retryable) err on the safe side and reach no
    client. Neither SDK exposes the flags.
  - H-9, H-19, H-22, K-1, B-3: refactors with no behaviour change. H-23: remaining unit
    coverage for deadline splitting that the device suite already exercises.
- **DR-5 is a performance TODO (2026-09-28, user).** Too large for now and performance only.
  Plan when picked up:
  1. Read `UiObject2` / `ByMatcher` at the pinned AndroidX uiautomator version: does each
     `getAccessibilityNodeInfo()` / `getChildren()` refresh the node or wait for idle?
  2. Add a device timing test: one element found through the native path and through a
     traversal selector (regex, and a relation), on the fixture's long list and its animating
     screen, on both matrix devices.
  3. Only if traversal is clearly slower: walk raw `AccessibilityNodeInfo` roots and create a
     `UiObject2` only for the final match; selector semantics unchanged, proven by the existing
     selector tests and the device suite. Otherwise record the numbers and close DR-5.
- **SY-3 is a fixture TODO (2026-09-28, user).** One fixture screen per case plus a device
  test on both matrix devices; fix or document what each finds (driver behaviour changes go
  to the user first):
  - Password field: does typing work, and what do `text()` and selectors see (`""`, bullets)?
  - Popup / spinner dropdown: its items live in a separate window; since protocol 5.0 every
    lookup searches all windows, so check they are found (with `app(pkg)`: is the popup
    window's package the app's?) and that `OBSCURED` does not fire on them.
  - Text that changes after an action ("Save" → "Saved"): the action reports success and a
    follow-up wait sees the new text, per "the driver assumes nothing".
  - WebView (local page, no network): find and tap an HTML button by text once loaded.

## Open items

### Driver (device/driver, device/sync-sdk, fixture-app)

| ID | Sev | Status | What remains | Size |
|---|---|---|---|---|
| DR-12 | H | Deferred | Driver `<queries>` names only the fixture's sync provider; a real AUT's provider is invisible, so idle sync cannot work outside the fixture | S |
| DR-5 | H | Backlog | `NodePredicate` reads node info once per node, but traversal still walks `UiObject2` (unverified cost). TODO plan in decisions above | M–L |
| DR-13 | M | Deferred | Signature permission defined only in sync-sdk; install order can drop the grant (unverified) | S |
| DR-14 | M | Deferred | One provider timeout poisons sync for the session; call thread leaks; `SecurityException` in the generic catch | S |
| DR-15 | M | Won't fix | `ServerSocket(port, 1)`, serialized accept, 10 s handshake timeout: an app on the device can hold the accept loop. Accepted under the trusted-host threat model (decisions above) | — |
| DR-16 | M | Won't fix | Session secret passed as `-e tapSecret` in `am instrument` argv. Accepted under the trusted-host threat model (decisions above) | — |
| DR-22 | L | Backlog | `dumpHierarchy` → `PAYLOAD_TOO_LARGE`, a may-have-mutated code (see P-9) | S |
| DR-25 | L | Backlog | `AccessibilityNodeInfoDumper` writes a control character (C0 but tab/LF/CR, C1, U+FDD0–FDDF) as `.`, so a synthesised `text`/`desc`/`hint` selector of such a value never matches on the device. Needs the driver's own dumper | M |
| SY-1 | L | Deferred | `processStartUuid` and `sessionIdentity` have the same lifetime | S |
| SY-2 | N | Deferred | `require(method == "state")` throws IAE across binder | S |
| SY-3 | M | Backlog | No password, WebView, popup/spinner or text-changing-selector fixtures. TODO plan in decisions above | M |
| SY-4 | L | Deferred | `FixtureFaultProvider` reuses the sync signature permission | S |

### Protocol and command engine (contracts/protocol, device/driver/command-engine)

| ID | Sev | Status | What remains | Size |
|---|---|---|---|---|
| P-9 | M | Backlog | Error flags per code (`ErrorCode.kt:51-74`); need per-response `may_have_mutated` | M |
| P-7 | M | Backlog | `enabledCapabilities` negotiated, MAC'd, stored, never read: gate on it or delete it | S |

### Host core (host/core)

| ID | Sev | Status | What remains | Size |
|---|---|---|---|---|
| H-15 | M | Deferred | `awaitIdle` runs `process()` before and after every poll (`AppLifecycle.kt:221-229`). Synchronization is WIP | S |
| H-19 | M | Backlog | `DeviceSession.open` ≈190 lines with a `suspendCancellableCoroutine` handoff | L |
| H-22 | M | Backlog | Primitives shared; HELLO/CHALLENGE/AUTH state machine still hand-written in driver, client and fake | M |
| H-23 | M | Backlog | `BlobReceiverTest`, lease timeout/probe tests and every `recoverJournal` branch (`RecoverJournalTest`) added; AppLifecycle deadline splitting is still only covered on devices | M |
| H-9 | L | Backlog | `lastWriteNanos` is set after a completed write and the ping budget is clamped, not truncated. Still one `async` per write: it is how a cancelled caller tells "not started" from "started" (`INDETERMINATE`); a channel writer needs the same handshake | S |

### Kotlin client (clients/kotlin)

| ID | Sev | Status | What remains | Size |
|---|---|---|---|---|
| K-1 | M | Backlog | Mutex + 5 atomics; `established` write-only; `register()` unused; events capped at 200 | M |

### Build

| ID | Sev | Status | What remains | Size |
|---|---|---|---|---|
| B-3 | M | Backlog | bundleDriver, fixture-tests and validation deviceTest wire APKs by `dependsOn` + hardcoded path; no consumable configuration | M |
