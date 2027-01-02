# Tap Protocol Contract

Date: 2026-10-01

Status: application protocol `5.3` (also negotiates `5.2` and `5.1`); Phase 1 contract is additive and not yet complete.

The client↔daemon gRPC API additionally reports a separate compatibility epoch in
`InfoResponse.api_compatibility`, generated from `contracts/proto/API_COMPATIBILITY`.
Clients require an equal nonzero epoch before connecting; it does not change the TAP1 frame
or server↔driver negotiation below. See `server-api.md` and `release-engineering.md`.

This document describes the implemented wire contract. Planned but unimplemented features
(typed element handles, multi-gesture input) are not part of protocol 5.3 yet.

Protocol 5.3 encodes every control payload as protobuf (3.0 introduced that; 4.0 removed
`scroll_until`, the `moved` result, the attach allowlist and `TypeText.selector`, and added
`ElementSnapshot.showing_hint`, `WaitVisible.exactly_one`, `Error.match_count` and the
wait-timeout details; 5.0 removed selector scopes and `ResourceId.aut_package` — package
ownership is a `PROPERTY_PACKAGE_NAME` predicate and every lookup searches all windows — made
gestures refuse a covered touch point (`NOT_INTERACTABLE` / `OBSCURED`), and moved the sync
package and authority from the session into `SyncBootstrap` / `SyncPoll`; 5.1 added `wait_state` with `Error.last_state` and `Error.condition_holds`, `Error.narrowing`, and the
`STALE_BEFORE_INPUT` error code; 5.2 added capability-gated clean instrumentation handoff; 5.3 adds accessibility events, [Device Events](#device-events)). The schema is the project's one schema,
`contracts/proto`: the frame payloads are `tap.wire.v1` (`wire/wire.proto`), whose `Request`
carries a public `tap.v1.Command` and whose `Response` carries a `tap.v1.CommandResult` — the
same messages the host server API (`server-api.md`) exposes, so the daemon forwards commands
and results unchanged. 2.0 was canonical JSON over a Kotlin model mirrored by the proto; 1.0 a
flat request/response. Neither is negotiated any more: the driver and the host ship together,
so nothing speaks them. The rationale is under [Design Rationale](#design-rationale).

A change to `tap.v1` therefore changes both the server API and the wire; it also updates the
committed Python stubs (`clients/python/scripts/gen_stubs.py`) and, when encodings move, the
golden bytes under `contracts/protocol/src/test/resources`.

## Framing

Every frame uses this big-endian header:

```text
magic       u32  0x54415031 ("TAP1")
framing     u8   1
frameType   u8
flags       u16  0
requestId   i64
length      i32
payload     length bytes
```

Control payloads are limited to 1 MiB and are protobuf messages of `tap.wire.v1` (see
[Payloads](#payloads)); `BLOB_CHUNK` and the driver's `CLOSE` reason are raw bytes. Connection frames use request ID zero; requests and responses
use a positive monotonically increasing ID. Both ends write each frame as one buffer in a single
`write` and set `TCP_NODELAY`, so a frame never waits on Nagle/delayed-ACK over adb forwarding.

Implemented frame types are `HELLO` (1), `CHALLENGE` (2), `AUTH` (3), `AUTH_RESULT` (4),
`REQUEST` (5), `RESPONSE` (6), `CLOSE` (7), `CANCEL` (8), `PING` (9), `PONG` (10),
`BLOB_START` (11), `BLOB_CHUNK` (12), `BLOB_END` (13), `PARK_RUNTIME` (14),
`RUNTIME_PARKED` (15), `DEVICE_EVENTS` (16) and `EVENT_FILTER` (17). Unknown framing versions, frame
types, flags, and invalid lengths fail the connection before payload decoding. After
authentication only `REQUEST`, `CANCEL`, `PING`, `CLOSE`, (when negotiated in 5.2)
`PARK_RUNTIME` and (when negotiated in 5.3) `EVENT_FILTER` are legal from the host; any other
type (including blob frames) fails the connection. `CANCEL` carries the target request ID
(positive) and an empty payload; `PING`/`PONG` use request ID zero and an empty payload.

The host's `CLOSE` has an empty payload. The driver sends `CLOSE` (request ID zero, payload a
UTF-8 reason of at most 512 characters) when the host violates the protocol after
authentication: a malformed frame header, an illegal frame type, a `CANCEL` with a non-positive
ID or a payload, a `PING` with a non-zero ID or a payload, or a duplicate/stale request ID
(reason prefixed `DUPLICATE_OR_STALE:`). Every driver frame, including rejections and this
`CLOSE`, leaves on the pipeline's single writer thread behind whatever it already queued, so
frames never interleave; after `CLOSE` nothing else is written and the socket is closed. The
host treats a driver `CLOSE` as transport loss with the reason as the cause: the client is
poisoned, in-flight mutations fail `INDETERMINATE` and queries `TRANSPORT_LOST`. Blob frames are
driver-to-host only and are described under [Artifacts](#artifacts). The one additional writer
case is `RUNTIME_PARKED`: it is sent directly only after the pipeline writer has terminated.

## Payloads

| Frame | Payload |
|---|---|
| `HELLO` | `Hello` |
| `CHALLENGE` | `Challenge` |
| `AUTH` | `Authentication` |
| `AUTH_RESULT` | `AuthenticationResult` |
| `REQUEST` | `Request` |
| `RESPONSE` | `Response` |
| `BLOB_START` / `BLOB_END` | `BlobStart` / `BlobEnd` |
| `BLOB_CHUNK` | raw (see [Artifacts](#artifacts)) |
| `CLOSE` (driver) | UTF-8 reason |
| `PARK_RUNTIME` / `RUNTIME_PARKED` | `ParkRuntime` / `RuntimeParked` (ID zero) |
| `EVENT_FILTER` / `DEVICE_EVENTS` | `DeviceEventFilter` / `tap.v1.DeviceEventBatch` (ID zero) |

Encoding is standard proto3 binary. Unknown fields are ignored by both sides, as protobuf does.
The handshake does not need a canonical encoding: the MAC covers the payload bytes exactly as
they were sent, and the negotiation the host authenticates travels inside `AUTH` as the
serialized bytes it MACed (`Authentication.negotiation`), so neither side ever re-encodes a
message to verify it. A payload that does not parse fails the handshake; a `REQUEST` that does
not parse is `INVALID_REQUEST` (below).

## Negotiation

The host sends `HELLO` with `host_build_id`, a 32-byte `host_nonce`, `session_generation`,
`session_id`, and ascending `supported_versions`. The driver validates the
instrumentation-provided (or cleanly handed-off) identity and nonce, and returns `CHALLENGE` containing the items
below. With no common application version it instead answers
`AUTH_RESULT{ok=false, error="UNSUPPORTED"}` and closes, so the host can say why.

`CHALLENGE` contains:

- Android API level;
- sorted capability names;
- driver APK, driver-test APK, and UiAutomator build IDs;
- driver instance ID and nonce;
- echoed host nonce, session, and generation;
- sorted supported operation names (`supported_operations`: the `op` values below); and
- sorted supported application-protocol versions.

The host selects the highest exact common `major.minor` version and a sorted subset of offered
capabilities. Protocol 5.3 currently enables:

```text
artifact.screenshot.geometry.v1
artifact.screenshot.v1
diagnostic.hierarchy.v1
events.accessibility.v1
evidence.capture.v1
input.key-events.v1
product.probe.v1
runtime.park.v1
synchronization.v1
```

The `Negotiation` contains `enabled_capabilities` and `selected_version`; the host serializes it
once and sends those bytes in `Authentication.negotiation`. `runtime.park.v1` is offered only
when instrumentation was explicitly started reusable; both the capability and version 5.2
must be negotiated to park.

## Authentication

All nonces and the per-session secret are 32 bytes; nonces and HMACs are raw `bytes` fields.
The authenticated transcript is:

```text
u32be(len(HELLO)) || HELLO ||
u32be(len(CHALLENGE)) || CHALLENGE ||
u32be(len(NEGOTIATION)) || NEGOTIATION
```

where each part is the payload bytes as sent (`NEGOTIATION` = `Authentication.negotiation`).

Host authentication is HMAC-SHA-256 over `TAP1-HOST-AUTH`, one zero byte, and the transcript.
Driver authentication uses the independent `TAP1-DRIVER-AUTH` domain. `AUTH_RESULT` must echo
the exact selected version and enabled capabilities and carry the valid driver transcript
HMAC. Any mismatch fails authentication.

After the driver's HMAC verifies, the host also requires the challenge's `driver_apk_build_id`
and `driver_test_apk_build_id` to equal its own `DRIVER_APK_BUILD_ID` / `DRIVER_TEST_APK_BUILD_ID` (all
three are the engine version the artifacts were built from). A driver of another build fails the
connection with `DriverBuildMismatchException` (a handshake failure, never retried) and the
session does not open; the remedy is reinstalling the driver APKs that ship with the host. The
check runs only after authentication, so the reported build is known to come from the driver.

## Clean runtime handoff

The daemon runtime cache sends `PARK_RUNTIME` only on a healthy authenticated session
with no pending commands. It uses ID zero and carries a different next session ID (1..128
nonblank characters), exactly `generation + 1`, a different 32-byte random secret, and an idle
timeout of 1000..310000 ms: the host's own (1000..300000) plus `RUNTIME_IDLE_GRACE_MS`. These credentials are provisioned over the authenticated connection;
there is no unauthenticated management endpoint or persistent management secret.

The driver stops accepting commands, drains and joins its executor, writer and watchdog,
stops/joins the mock-location emitter, drops adopted shell identity and accessibility listeners,
destroys UiAutomation, and discards UiDevice/engine caches. Only then does it acknowledge
`RUNTIME_PARKED`, echoing the next identity/generation without its secret, and close the old
connection. The old client is permanently closed. Every new connection authenticates afresh;
request IDs restart at one only under the new generation. Old generations/credentials are rejected.
Sessions that used synchronization cannot park: its deferred provider-call behavior is unchanged.

A reflected instrumentation-only `UiAutomation.destroy` bridge and AndroidX 2.4.0 singleton reset
provide the otherwise missing disconnect API. No hidden-API checks are disabled. This path was
exercised on API 29/API 34; an unsupported/reset-failing device falls back to verified cold
cleanup. Failure, lost acknowledgement, poison, nonempty pending work, inspection or startup
fault overrides never produce a reusable runtime. The host never retries a transmitted mutation.
A warm attach failure before exposure may discard that whole session and cold-open once under
a new generation; only authentication/health have run, never client input.

Idle runtimes have no UiAutomation connection, command pipeline or device lock. Their absolute
idle deadline is not renewed by bad handshakes, including trickled bytes. The host evicts first, at its
own timeout; the driver's deadline comes 10 s later, for a host that is gone. With one deadline for both,
a host that had to wait for the serial lock (`tap doctor` held it) found the driver gone, and doctor
reported the forward that was still to be removed as a leftover. On expiry they exit
without restoring an old rotation snapshot. The host retains the exact forward and identity in
a `CLOSED` journal with `runtimeIdle=true`; next-session secrets remain in memory only. Attach
and host eviction take the serial lock and recheck boot/PID/start token/instance/journal/forward
identity. Another process cold-recovers the idle runtime; it cannot adopt it. A changed rotation
baseline forces a new process so the platform's cached rotation snapshot cannot cross baselines.
Typed rotation changes and frozen/unknown baselines use full stable read-back/restore. Only a
complete, unchanged, explicitly unfrozen baseline with no rotation command uses readback alone:
a frozen platform snapshot may differ from `USER_ROTATION` under an app orientation request.

See `fast-attach.md` and `pool-and-leases.md` for ownership, fallback and device evidence.

## Requests

A request is an envelope around one operation:

```text
Request {
  session_id, generation     the authenticated identity
  timeout_ms                 0..120 000, from acceptance (a Command.timeout_ms is ignored)
                             (Command.responsive_ui: do not wait for UiAutomator idle first;
                             Command.fast: nor for anything else that can be left out)
  body: command (tap.v1.Command, `oneof op`) | health | screenshot | capture_evidence
        | sync_bootstrap | sync_poll
}
```

The request ID lives in the frame header. `command` is a public command, exactly one `op` case
below; the other `body` cases are host-internal operations clients cannot send. Optional fields
(`optional` in the proto, and the zero `UNSPECIFIED` value of `StabilitySignal`, `MatchMode`, and an unset `pick`) take their documented default on
the **driver**, the one place defaults are applied; host core and the daemon forward commands
as the client built them. The driver session names no app: a selector carries its package
predicate, and a sync request its package and authority. In Kotlin, `contracts/protocol` `Operations.kt` holds the catalogue
(`Command.op`, `isMutation`, `targetSelector`, the `Commands`/`Requests` factories) and the
driver's exhaustive `Request.dispatch(CommandHandler)`, which gives each operation its own
result type.

`Command.responsive_ui` runs a lookup, input or hierarchy read with UiAutomator's wait-for-idle
timeout at zero for that command only. It weakens nothing else: exactly one match, the obscured
check and every other precondition still hold. It is an additive field without a capability: a
driver that does not know it waits for idle, which is only slower. Operations that never wait for
idle ignore it.

`Command.fast` includes `responsive_ui` and trades certainty about the screen for time (`.docs/device-actions.md`,
*Fast commands*): a wait ends at the first look that satisfies it, presses and scrolls are shorter, a fling
does not wait for the content to stop (no edge evidence), and an input does not wait for the animation it starts.
Exactly one match, the obscured check and the ban on a second sending hold. It is additive too.

| `op` | Message | Fields | Result (`CommandResult.outcome`) |
|---|---|---|---|
| `health` | `Health` (host-internal) | – | `done` |
| `device_info` | `DeviceInfoQuery` | – | `device_info` = API level, manufacturer/model/product, `driver_uid` (`Process.myUid()` of the driver: how the host tells the driver's own log lines from an app's, see [Action log](#action-log)), display size and rotation (`Surface.ROTATION_*`, 0..3), focused package, `screen_on` (`PowerManager.isInteractive`), `keyguard_locked`, `keyguard_secure`, `keyboard_shown` (an `AccessibilityWindowInfo.TYPE_INPUT_METHOD` window is on screen, any IME), `auto_rotate` (`Settings.System.ACCELEROMETER_ROTATION` is 1: the sensor turns the display; 0 while a rotation is frozen), `animations_enabled` (any of the three `Settings.Global` animation scales is not 0; an unset scale counts as 1), `dark_mode` (the night bit of the system configuration's `uiMode`), `font_scale` (`Settings.System.FONT_SCALE`), `density_dpi` (the system configuration's `densityDpi`), `airplane_mode`, `wifi_enabled` (`wifi_on` 1, or 2 = on under airplane mode) and `mobile_data_enabled` (`Settings.Global`; false without telephony), `system_locales` (the system configuration's `LocaleList` as BCP-47 tags), `stay_awake` (`Settings.Global.STAY_ON_WHILE_PLUGGED_IN` is not 0), `high_contrast_text` / `color_inversion` (`Settings.Secure` `high_text_contrast_enabled` / `accessibility_display_inversion_enabled`; absent when Android does not let the driver read them), `bold_text` (`Settings.Secure` `font_weight_adjustment` > 0, API 31+; false below). `monotonic_ns` (28): the driver's `System.nanoTime()` (`CLOCK_MONOTONIC`, the clock gfxinfo framestats timestamps use) when it answered, so the host can map device frame times onto its own clock; absent from older drivers. Each is read where the host's change lands first, so a read straight after a change or a restore sees it: the system configuration is `IActivityManager.getConfiguration` (the driver's own configuration if Android refuses the call), never the driver process's copy, which Android updates later |
| `press_key` | `PressKey` (mutation) | `key_code` ≥ 0; oneof `hold`: `long_press` (true when set) or `duration_ms` 1..30000; `count?` 1..100 (default 1); `interval_ms?` 40..1000 (default 100, release to next press); the whole sequence at most 30000 ms, a long press counted at 1500 ms (`LONG_PRESS_WORST_CASE_MS`, the longest long-press timeout Android offers) | `done` after the presses (every code, HOME `3` and BACK `4` included: no idle wait, no check that the screen changed), injected in real time as a virtual keyboard: each press is a down; held past the device's long-press timeout it repeats there (repeat 1, `FLAG_LONG_PRESS`, as Android's key repeat and Appium's long key press send) and every key repeat delay after; then an up. `long_press` holds for exactly the long-press timeout. The sequence must fit the remaining deadline before input (`DEADLINE_EXCEEDED`). `ACTION_REJECTED` if the platform refused the first event, `ACTION_REJECTED` / `PARTIAL_INPUT` for a later one (the key is released first); a release that fails is `INDETERMINATE` / `KEY_RELEASE_FAILED` |
| `open_system_panel` | `OpenSystemPanel` (mutation) | `panel` = `SYSTEM_PANEL_NOTIFICATIONS` or `SYSTEM_PANEL_QUICK_SETTINGS` (`UNSPECIFIED`/unknown: `INVALID_REQUEST`) | `done` once `UiAutomation.performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS / _QUICK_SETTINGS)` returned true (not `UiDevice.openNotification`/`openQuickSettings`, which wait for idle first; no check that the panel opened); `ACTION_REJECTED` if the system refused the action |
| `set_orientation` | `SetOrientation` (mutation) | `orientation` = `PORTRAIT` or `LANDSCAPE` (`UNSPECIFIED`/unknown: `INVALID_REQUEST`) | already in that geometry: freezes the current rotation; otherwise freezes the quarter turn away from natural (`UiDevice.setOrientationPortrait/Landscape`'s choice, phone or tablet). `done` once `UiAutomation.setRotation` accepted it, after waiting up to 2 s (AndroidX `ROTATION_TIMEOUT`) for the display to report the rotation; the wait never fails. `ACTION_REJECTED` if `setRotation` returned false |
| `set_display_rotation` | `SetDisplayRotation` (mutation) | `rotation` = `NATURAL`, `LEFT`, `UPSIDE_DOWN`, or `RIGHT` (`UNSPECIFIED`/unknown: `INVALID_REQUEST`) | freezes that clockwise rotation relative to natural (`Surface.ROTATION_0/90/180/270`); same bounded settle wait and `ACTION_REJECTED` as `set_orientation`. An app that locks its own orientation may keep the display elsewhere: `device_info` shows what happened |
| `unfreeze_rotation` | `UnfreezeRotation` (mutation) | – | `done` once `setRotation(ROTATION_UNFREEZE)` accepted it; nothing is waited for |
| `dismiss_keyguard` | `DismissKeyguard` (mutation) | – | no keyguard showing: `done`, nothing sent. A secure keyguard (PIN/pattern/password): `ACTION_REJECTED` / `KEYGUARD_SECURE` before any input (Tap never unlocks one). Otherwise `done` after `wm dismiss-keyguard` ran; whether it went is for `device_info` or the screen to show |
| `wait_permission_prompt` | `WaitPermissionPrompt` | – | `permission_prompt` = the dialog window's package and the `PermissionChoice`s it offers, once a button with a known permission-controller resource id is showing (never by label or position); `WAIT_TIMEOUT` / `NO_PERMISSION_PROMPT` |
| `choose_permission` | `ChoosePermission` (mutation) | `choice` (`UNSPECIFIED`/unknown: `INVALID_REQUEST`), `accuracy` (`LOCATION_ACCURACY_UNSPECIFIED` = leave the radio as it is) | `done` after selecting the `PRECISE`/`APPROXIMATE` radio (API 31+ location dialog), when named, then clicking that choice's button; `NOT_FOUND` if no dialog offers the choice or the accuracy, `AMBIGUOUS` if several windows do, both before input. A named radio and the button must be in the same window. `permission_prompt.accuracies` lists the radios shown |
| `hide_keyboard` | `HideKeyboard` (mutation) | – | no input-method window: `done`, nothing sent (Back never reaches the app). Otherwise `done` after one Back key, which the IME consumes; not read back (`device_info.keyboard_shown`). Refusals as for `press_key` |
| `perform_ime_action` | `PerformImeAction` (mutation) | `selector` (exactly one match) | API 30+: `done` after accessibility `ACTION_IME_ENTER` on the node, which runs the field's configured editor action (Search, Go, Send, Done, …) as the keyboard's action key does. Below API 30: `UNSUPPORTED` / `REQUIRES_API_30` before input (no Enter fallback: `TextView` reports Enter as `IME_NULL`). A node that does not list the action (not an editable field, or one without input focus) is `ACTION_REJECTED` before input: `TextView` answers `true` to the action on any view, so the offered action is the signal |
| `set_clipboard` | `SetClipboard` (mutation) | `text` (≤ 4 096 chars, may be empty) | `done` after `ClipboardManager.setPrimaryClip` (plain text, label `tap`) on the driver's main thread |
| `get_clipboard` | `GetClipboard` | – | `text` = the primary clip's first item coerced to text; `""` when empty. API 29+ reads with the shell's `READ_CLIPBOARD_IN_BACKGROUND` adopted for the call (`UiAutomation.adoptShellPermissionIdentity`), so the focused app keeps focus. On API 31+ Android shows its "Tap Driver pasted from your clipboard" toast (seen on API 34). `ACTION_REJECTED` if Android refused the read |
| `await_toast` | `AwaitToast` | `text?` (≤ 1 024 chars; regex compiled up front) with `mode` (a `MatchMode`; needs `text`) and `ignore_case` (needs `text`), `package_name?` (not blank) | `toast` = `{text, package_name}` of the newest matching toast seen at most 3.5 s before the command started or arriving before its timeout; not consuming. Without `package_name` a toast of any package matches. Toasts come from `TYPE_NOTIFICATION_STATE_CHANGED` accessibility events without a `Notification` parcelable, kept in a 32-entry buffer from session start. `WAIT_TIMEOUT` / `NO_TOAST` |
| `read_toast_history` | `ReadToastHistory` | `after_sequence` ≥ 0 (exclusive), `stream_id` ≤ 128 chars (empty for initial read) | `toast_history`: last 128 value-only toast observations, oldest first, no age expiry, non-consuming and immediate. Each has a sequence, device epoch ms, `toast`, and `text_truncated` (text capped at 1024 UTF-16 units; package at 256). `next_sequence` is the observed high-water mark, `oldest_sequence` the first retained (high-water + 1 when empty). `gap` reports eviction after the cursor. A different nonempty stream or ahead cursor sets `reset` and `gap`, and reads the new stream from 0. The listener changes stream and clears history before runtime reuse; process loss also clears it. Read-only, selector-free; does not change refs |
| `perform_accessibility_action` | `PerformAccessibilityAction` (mutation) | `selector` (exactly one match), `oneof action`: `standard` (a `StandardAction`, not `UNSPECIFIED`) or `custom` (a label, not blank) | `done` once `AccessibilityNodeInfo.performAction` returned true; no touch, so no occlusion check. An action the node does not list is `ACTION_REJECTED` / `ACTION_NOT_OFFERED` before input; a custom label matches the node's non-standard actions only, and two with the label are also `ACTION_NOT_OFFERED`. Page actions below API 29 and press-and-hold below API 30: `UNSUPPORTED` / `REQUIRES_API_29` / `REQUIRES_API_30`. Android's `false`: `ACTION_REJECTED` |
| `set_progress` | `SetProgress` (mutation) | `selector` (exactly one match), `value` (finite) | `done` once `ACTION_SET_PROGRESS` with `value` (the node's RangeInfo units) returned true. No action or no RangeInfo: `ACTION_REJECTED` / `ACTION_NOT_OFFERED`; a value outside min..max: `ACTION_REJECTED` / `OUT_OF_RANGE`, both before input (never clamped) |
| `set_location` | `SetLocation` (mutation, no selector) | `latitude` -90..90, `longitude` -180..180, `accuracy_m?` > 0 (default 5), `altitude_m?` (finite) | `done` once the driver's LocationManager test providers (gps, network; fused on API 31+) report the fix; it is re-sent every second until the driver stops or the next `set_location`. A provider that is already a test provider is replaced; the host removes the test providers on detach (the driver app's `MockLocationReceiver`, not a protocol command). Needs the driver to be the mock-location app (the host grants the app-op first): otherwise `ACTION_REJECTED` |
| `await_notification` | `AwaitNotification` | `match`: `NotificationMatch` = `package_name?` (exact, not blank), `title?`, `text?` (≤ 1 024 chars each; regex compiled up front) under `mode` (a `MatchMode`) and `ignore_case` (each needs a title or text); every field given must match, none = any | `notification` = `{package_name, title?, text?, actions (button titles), clearable, posted_at_ms}` of the newest matching active notification, one already posted included; polled every 100 ms. Read from the driver app's `TapNotificationListener` (a `NotificationListenerService`), which the host gives notification access first; group summaries are left out. `WAIT_TIMEOUT` / `NO_NOTIFICATION` |
| `list_notifications` | `ListNotifications` | – | `notifications` = the active notifications (as `await_notification` describes them), newest first, group summaries left out |
| `open_notification` | `OpenNotification` (mutation, no selector) | `match` (as `await_notification`, exactly one active notification), `action?` (a button title, 1..1 024 chars) | `done` after sending the notification's content intent as a tap in the shade does (an auto-cancel notification is then cancelled, as SystemUI does), or, with `action`, the PendingIntent of the button with exactly that title (the notification stays). API 34+ sends it with background activity starts allowed. `NOT_FOUND` / `AMBIGUOUS` with `match_count` (`AMBIGUOUS` also for two buttons with that title), and no content intent or no such button `ACTION_REJECTED` / `ACTION_NOT_OFFERED`, all before anything is sent; a cancelled intent is `ACTION_REJECTED`. What the app does is for the test to observe |
| `dismiss_notification` | `DismissNotification` (mutation, no selector) | `match` (exactly one active notification) | `done` after `cancelNotification`, as a swipe does. `NOT_FOUND` / `AMBIGUOUS` with `match_count`, and an ongoing (not clearable) notification `ACTION_REJECTED` / `NOT_CLEARABLE`, before anything changes |
| `exists` | `Exists` | `selector` | `bool` = at least one match now; with an `at(i)` pick, at least i + 1 |
| `reachable` | `Reachable` | `selector` | `bool` = the selector resolves to one node and the occlusion check of a gesture passes at its visible centre; false when it is covered (`OBSCURED` for a tap) or absent. Several matches without a pick are `AMBIGUOUS`. A query: sends no input, not logged |
| `wait_reachable` | `WaitReachable` | `selector` | `done` once `reachable` holds. No match, several matches, a covered node and a stale read keep polling; `WAIT_TIMEOUT` carries the last poll's reason: `OBSCURED` with `message` naming the cover, `NO_MATCH`, or `AMBIGUOUS` with `match_count`. Also a `wait_stable` condition |
| `count` | `Count` | `selector` | `count` = matches on the screen, capped at 1 000 (ignores the match limit and the pick) |
| `snapshot` | `Snapshot` | `selector` (exactly one match) | `snapshot` = class, package, resource name, text (as Android reports it: an empty field's hint), `showing_hint`, description, hint, visible bounds, state flags, child count, the `StandardAction`s and custom action labels the node offers, and a range node's `range` {type, min, max, current} |
| `snapshots` | `Snapshots` | `selector` (no `first` / `at`; otherwise `INVALID_REQUEST`) | `snapshots` = `ElementSnapshotList.elements`, all exposed matches from one lookup in accessibility order, empty list on no match. At most 1000 matches and 1048576 serialized list bytes; overflow is `PAYLOAD_TOO_LARGE`, never truncation. No implicit wait or scroll. A stale lookup/read fails the whole command (`STALE_BEFORE_INPUT`), with no partial result or internal retry. Values are read sequentially, not an atomic UI transaction; no node survives the call |
| `wait_visible` | `WaitVisible` | `selector`, `exactly_one` (default false) | `done` once one or more nodes match (with an `at(i)` pick at least i + 1; exactly one with `exactly_one`, which refuses a `first` / `at` pick); `WAIT_TIMEOUT` with detail `NO_MATCH`, or `AMBIGUOUS` (only with `exactly_one`), and `match_count` from the last non-stale poll (no detail when every poll was stale) |
| `wait_gone` | `WaitGone` | `selector` | `done` once `exists` is false; `WAIT_TIMEOUT` with detail `STILL_PRESENT` and `match_count` counted once after the deadline (absent if that count was stale or zero) |
| `wait_state` | `WaitState` | `selector`, `condition` (a required `Node`: any selector predicate) | `done` once the one node the selector resolves to (its `first` / `at` applied first) satisfies `condition`, evaluated on that node alone by the traversal predicate (an absent property never matches; ancestors up to the root). No match and a stale read keep polling; several matches without a pick are `AMBIGUOUS` at once. After the deadline one lookup supplies `WAIT_TIMEOUT` / `STATE_NOT_REACHED` with `last_state` (the node's `ElementSnapshot`) and `condition_holds` (each operand of a top-level `all_of` / `any_of`, or the whole condition), or `NO_MATCH` when it finds no node. The condition gets the selector checks (`EMPTY_NODE` when absent, `EMPTY_VALUE`, `INVALID_REGEX`, depth); the selector and the condition share the 256-node limit |
| `wait_app_visible` | `WaitAppVisible` | `package_name` | `done` once that package owns the focused window; `WAIT_TIMEOUT` with detail `APP_NOT_VISIBLE` |
| `wait_screen_stable` | `WaitScreenStable` | `package_name`, `stable_for_ms` 1..30 000 (default 500), `signal` `TREE`/`PIXELS`/`ALL` (default `ALL`) | `done` once that package's focused window has not changed (per `signal`) for `stable_for_ms`; `WAIT_TIMEOUT` with detail `SCREEN_CHANGING` (never quiet long enough) or `APP_NOT_VISIBLE` (the package never owned the focused window) |
| `tap`, `long_tap` | `Tap`, `LongTap` (mutations) | `selector` (exactly one match) | `done` after the touch (long tap: held 1.5 × the long-press timeout), at the visible centre the occlusion check used; the node is not read again after the gate (a node on another display keeps `UiObject2.click`/`longClick`). `ACTION_REJECTED` if the touch was not injected. No enabled pre-check |
| `multi_tap` | `MultiTap` (mutation) | `selector`, `count` 1..100, `interval_ms?` 40..1000 (default 100) | `done` after all 50 ms taps at the initially resolved visible centre; release-to-press gap is `interval_ms`. Total at most 30000 ms and must fit remaining deadline before input. No re-resolution/replay. An injection failure after any input is `ACTION_REJECTED` / `PARTIAL_INPUT` |
| `tap_outside_panel` | `TapOutsidePanel` (mutation) | `selector` (any node inside the panel), `allow_reach_below` | `outside_touch` (`x`, `y`, `panel`: how the panel was found, its bounds and the side) after one 50 ms tap outside the panel. Panel: the nearest node from the match up offering `ACTION_DISMISS` or with a pane title and smaller than its window (touch in the middle of the free space beside it, inside its nearest ancestor that contains it and is larger; a point is accepted only when the deepest actionable node there that is important for accessibility is none or a scrim: clickable, covering the whole free strip, not an ancestor of the panel). When no side of it is accepted, or there is no such node, the match's window by its real frame (touch `scaledWindowTouchSlop` + 8 dp past the edge). Sides below, above, right, left; a point off the display, on the system bars' or gesture area's insets, on a non-application window or on an app window above the panel's is skipped. A match whose window is gone is `STALE_BEFORE_INPUT`. Before input: `NOT_INTERACTABLE` / `NO_OUTSIDE_POINT` when no side remains, `NOT_INTERACTABLE` / `TOUCH_REACHES_BELOW` when the only free points are in an app window below the panel's and `allow_reach_below` is false. Default display only (`UNSUPPORTED` elsewhere). Does not check that the panel closed |
| `hold` | `TimedPress` (mutation) | `selector`, `duration_ms` 1..30000 | `done` after a physical finger press for that duration and release, not an accessibility long-click. Must fit the remaining deadline before input. Partial input is reported as for multi-tap |
| `set_text` | `SetText` (mutation) | `selector`, `text` (≤ 256 chars) | `done`: `ACTION_SET_TEXT` accepted by the node (not read back) |
| `type_text` | `TypeText` (mutation) | `text` (≤ 256 chars); no selector (field 1 reserved) | `done`: every key event injected into whatever has input focus; no click, no settling, not read back. `INVALID_REQUEST`/`UNSUPPORTED_CHARACTERS` before input for a character the virtual key map cannot type |
| `clear_text` | `ClearText` (mutation) | `selector` | `done`: `ACTION_SET_TEXT` with "" accepted (not read back) |
| `swipe` | `Swipe` (mutation) | `selector`, `direction` (required), `distance_percent` 1..100 | `done` after one finger gesture across the element |
| `double_tap` | `DoubleTap` (mutation) | `selector` (exactly one match) | `done` after two injected touchscreen taps on the visible centre, 100 ms apart (inside the double-tap window), on the element's display. A failed second tap is `ACTION_REJECTED` / `PARTIAL_INPUT` |
| `drag` | `Drag` (mutation) | `selector` (source) and `target` (destination), each exactly one match, both resolved before input and on the same display (else `UNSUPPORTED`) | `done` after one stroke: press on the source's centre for 1.5 × the long-press timeout, move to the target's centre at 2 500 dp/s (0.3–2 s), hold 300 ms, release. An injection failure mid-stroke cancels the stroke: `ACTION_REJECTED` / `PARTIAL_INPUT`, or `INDETERMINATE` / `POINTER_RELEASE_FAILED` when the cancel is refused too |
| `pinch` | `Pinch` (mutation) | `selector`, `direction` = `PINCH_OPEN`/`PINCH_CLOSE` (required), `percent` 1..100 (default 80) | `done` after `UiObject2.pinchOpen`/`pinchClose` across the element |
| `fling` | `Fling` (mutation) | `selector`, `direction` (required) | `done` after one fast swipe (7 500 dp/s) across the whole element, plus the same `scroll_observation` as `scroll`. Returns once the target has sent no scroll event and its first and last child have not moved for 300 ms, at most 5 s after the swipe or 250 ms before the deadline; content still moving then has an unknown edge. The wait never fails the command |
| `scroll` | `Scroll` (mutation) | `selector`, `direction` (required), `distance_percent` | `done` after one scroll segment, plus optional `CommandResult.scroll_observation` (field 21 outside the outcome): independent movement UNKNOWN/MOVED/UNCHANGED and edge UNKNOWN/REACHED/NOT_REACHED. Only target-source scroll events and the target's directional scroll actions after the input contribute; missing/unusable evidence and old drivers remain unknown. Nonzero API 28+ directional deltas (except unset -1) report movement; latest usable offset/max reports an edge at that moment, never dataset completeness. The command's direction still offered (`ACTION_SCROLL_UP/DOWN/LEFT/RIGHT`) is NOT_REACHED, only the opposite one offered is REACHED, neither says nothing, and a disagreement with the offset is unknown. Zero max ranges and item indices alone remain unknown. No scrollable pre-check or input retry (the clients' `scrollUntil` remains `exists` + `scroll`) |
| `dump_hierarchy` | `DumpHierarchy` | – | `text` = accessibility XML (diagnostic only): UiAutomator's dump format plus `showing-hint`, `content-invalid`, `error`, `window-type` (`AccessibilityWindowInfo.type`, 0 unknown), `editable` (`isEditable`), `web` (Chromium set its role extra: part of a web page), `actions` (the `StandardAction` names Tap can perform that the node offers, space-separated) and `custom-actions` (custom action labels, newline-separated) per node, `full-bounds` on the root node of a window that lies partly outside the display together with its root (a page sliding in or out: all of it, while `bounds` is cut to the display), and on `<hierarchy>` the display's `width` and `height` (pixels, as rotated) and `density` (dpi) next to `rotation`; additive diagnostic attributes, no framing change |
| `screenshot` | `CaptureScreenshot` (host-internal) | optional `element` or `include_snapshot` (capability `artifact.screenshot.geometry.v1`); `format` PNG (default) or JPEG (quality 90) | `done`; image blob + `Response.artifact` metadata (capability `artifact.screenshot.v1`). `media_type` says what was encoded: a driver that does not know `format` answers with a PNG. The opt-in modes return display geometry and the image region. `include_snapshot` also returns the paired hierarchy XML. |
| `capture_evidence` | `CaptureEvidence` (host-internal) | `after_request_id` (0 = no command), `budget_ms` 1..10 000, `image`, `max_image_edge` (0 = 1280), `settle_ms` 0..5000, `image_last`, `packages` (empty = any), `keep_toasts` (capability `evidence.capture.v1`) | `done` + `Response.evidence` (`CapturedEvidence`): the picture as a JPEG (at most `max_image_edge` and 256 KiB) and the hierarchy XML, both inline, read in that order (`image_last`: the hierarchy first) on a thread of their own, plus the font scale, night mode, locales and `toasts`: the toasts heard since the last capture without `keep_toasts`, the newest 10, none when the hierarchy could not be read. With `settle_ms` it first waits up to that long, outside the budget, for the accessibility events to pause, and `settled` says whether they did. Each part is `CAPTURED` with its age and its delay after `after_request_id` ended, `OFF`, or `MISSING` with a reason: a part not read within the budget is `TIMED_OUT`, a black picture under a `FLAG_SECURE` window is `SECURE_WINDOW`. With `packages`, when the active window belongs to another app nothing is read: both parts are `OTHER_APP` and `package_name` says whose window it is; a window that cannot be told is read. An older driver ignores `packages`, and the host then drops what it did not want. While a read of an earlier capture still hangs, `DRIVER_BUSY`. It fails only when it cannot run at all; a part that is missing is a result. The host sends it after a failed response, before anything else, and around inputs when asked (`step-evidence.md`). |
| `sync_bootstrap` | `SyncBootstrap` (host-internal) | `observed_pid`, `observed_start_token`, `package_name`, `authority` | `done` + `Response.sync` |
| `sync_poll` | `SyncPoll` (host-internal) | `observed_pid`, `observed_start_token`, `expected_process_start_uuid`, `expected_session_identity`, `package_name`, `authority` | `done` + `Response.sync` |

`device_info` is a snapshot, not a settle operation: rotation is read from the default platform
display, and current package from one fresh active accessibility root. Neither uses
UiAutomator's idle-waiting metadata wrappers. No active root/package means the optional package
is absent; the temporary node is recycled even on read failure. Selector idle bounds and explicit
rotation settling/restoration are unchanged.

`direction` is the direction the content moves for scrolls and flings (DOWN reveals content below) and the finger for swipes.
`CommandResult.input_target` (field 25, outside the outcome) says what an input aimed at: the bounds
of the resolved element (of a drag, the one it starts on) and the touch point, from the nodes the
command had already read. Absent for input that aims at no element. Diagnostic: never a second lookup.
`distance_percent` (default 80) is the gesture length as a percentage of the element's size.
`CommandValidation` (`contracts/protocol`) holds the range and structure checks and runs three
times: on the daemon as a pre-flight, in host core before a request ID is allocated, and on the
driver, which trusts nothing on the wire. On the driver a payload that does not parse is
`INVALID_REQUEST`; a parsed request is checked for session identity, then against the request-ID
watermark, then validated: an out-of-range argument or an enum value this build does not know
is `INVALID_REQUEST`, a selector problem `INVALID_SELECTOR`, and a `Request` with no `body` or a
`Command` with no `op` (which is also what a newer host's unknown case decodes to) is
`UNSUPPORTED`. All of this is decided on the reader lane before any UI access, and the request
ID is consumed either way.

Text is passed through as Android reports it: an empty `EditText` reports its hint as
accessibility text with `isShowingHintText` set. `SNAPSHOT.text` carries that raw text and
`showing_hint` says so; text selectors match the same raw text (`By.text` and the traversal
predicate agree).

`Error.narrowing` (`SelectorNarrowing`) explains a `NOT_FOUND` of a targeted command other than
`snapshot` and a `WAIT_TIMEOUT` / `NO_MATCH` of `wait_visible` / `wait_state` / `wait_reachable`, unless input had
started. (`snapshot` is left out because host loops poll a node into existence with it.) After
the failure the driver takes the first of the command's selectors (`selector_index`: 0, or 1 for
drag's `target`) that has fewer matches than its pick needs. It reports `matches`, the count with
the pick ignored. When that is 0 and the node is an `all_of` of at most 8 operands, it adds one `NarrowingPart` per
operand: `alone` (that operand by itself), `without` (every other operand) and, for match and
resource operands with `without > 0`, up to 3 distinct `near_misses`. These are the values that
operand's property has on the first 50 nodes matching the rest, each at most 100 characters.
Every count is the ordinary capped lookup, run once. The whole narrowing has a 1 s budget, since
it runs after the failure, often past the deadline: near misses are read only in its first half,
and once it is spent the parts are left out and only `matches` is sent. A stale tree or any other
error leaves the field out. It is diagnostic only and never affects the outcome.

Waits (`wait_visible`, `wait_gone`, `wait_state`, `wait_reachable`, `wait_app_visible`) poll on the driver at 50 ms until the
condition holds or the request deadline passes, and honour cancellation between polls. A
timeout is a `WAIT_TIMEOUT` error response, never an exception path.

How a condition wait ends (`ConditionWait`, `ScreenSettling`; API 30+). Its polls run every 50 ms with
UiAutomator's wait-for-idle off, because that wait costs 500 ms at best and up to 1 s on a busy screen.

- A condition that was false and came true is believed once the screen is **at rest**: window animations
  are over (`UiAutomation.syncInputTransactions`, a test API that `injectInputEvent` itself uses) and all
  controls stood in the same places for 150 ms, as in `tap-agent`. Then it must hold again. Both signals are
  needed: the window manager reports a sliding window at one stale place for up to 300 ms, and content that
  slides inside a window has no window animation. The whole step is bounded (2 s for the animations, 1 s for
  the controls); a screen that never rests does not fail the wait.
- A condition that holds at the **first** look may be the screen before the input (a title both screens
  have). It is judged after the ordinary idle wait, unless the screen was at rest less than a second ago with
  no input or window change since, or another window took the place of the full-screen one that got the input.
- `AMBIGUOUS` is judged after the idle wait too: a transition shows two screens at once.
- An input to a node right after such a wait resolves its selector without the idle wait. If it is refused
  before anything was sent, the ordinary lookup after the idle wait decides.
- Nodes read before the screen was at rest are dropped from the accessibility cache. A sliding Compose
  drawer sends no event, so the next command would otherwise aim by its half-way place.

Below API 30, or where the call is refused, every poll waits for idle as before. One-shot reads,
`stable_for_ms` waits, `wait_app_visible` and `responsive_ui` or `fast` commands are unchanged.

`wait_screen_stable` is the wait for **lasting** quiet and it is explicit. The driver never retries
a command because the screen did not change. Given `package_name`, `stable_for_ms` and `signal`, the
driver samples that package's focused application window and succeeds once the chosen signal has not
changed for `stable_for_ms`. `TREE` (Maestro's "app settled") is a fingerprint of the accessibility tree
(class, id, text, description, bounds, state flags; capped at 4 000 nodes, no XML dump) and
takes no screenshots; `PIXELS` (Maestro's "animation ended") is a downscaled 48×96 grid of the
window's pixels, changed when more than 0.5 % of cells differ after colour quantisation; `ALL`
requires both. Between samples it blocks on
`TYPE_WINDOW_CONTENT_CHANGED`/`TYPE_WINDOW_STATE_CHANGED` accessibility events from that package
for at most 100 ms, so a change restarts the quiet period immediately while an idle screen still
costs one screenshot per 100 ms. The request deadline bounds the whole wait; the timeout detail
says whether the screen kept changing (`SCREEN_CHANGING`) or was never that package's
(`APP_NOT_VISIBLE`).

Independently, the driver bounds UiAutomator's implicit `waitForIdle` (run before every
`UiDevice`/`UiObject2` interaction) to 1 s instead of the 10 s default, so a permanently
animating screen slows a command by at most one second rather than pushing every request past
its deadline and poisoning the session.

A request ID at or below the accepted watermark (an ID consumed by a rejected payload is not
reusable either) is a protocol violation: the driver closes the connection with a
`DUPLICATE_OR_STALE:` `CLOSE` reason instead of answering, because a response on the reused ID
could complete the host's real pending command. A session-generation or session-ID mismatch returns
`SESSION_MISMATCH`. Mutating element targets and scroll containers require exactly one match.
Zero matches return `NOT_FOUND`; multiple matches return `AMBIGUOUS` before input is injected.

## Responses

A `Response` is a `tap.v1.CommandResult` plus, for a successful host-internal operation, its
data in the `internal` oneof:

```text
Response {
  result: CommandResult {
    duration_ms, request_id, session_generation     filled in by the driver
    outcome: done | bool | count | text | snapshot | snapshots | device_info | permission_prompt | toast | toast_history
             | notification | notifications | error
  }
  internal: artifact (ArtifactInfo, screenshot) | evidence (CapturedEvidence, capture_evidence) | sync (SyncState, sync_bootstrap/sync_poll)
}
```

Each operation produces exactly one `outcome` case on success (the table above) and `error`
(`code`, optional `detail`, optional `message`, optional `match_count` for the element waits,
optional `last_state` and `condition_holds` for `wait_state`, optional `narrowing` for a selector that resolved no node)
on failure. `Error.app_death` is set by the host server only (`AUT_CRASHED` / `AUT_ANR`); the
driver never sends it, so the wire bytes of a driver response do not change. The daemon hands `result` to the
client as it is.

### Selectors

A selector is a small versioned expression tree (`selector.proto`), never a string expression
or XPath. Every sum type is a `oneof`:

```text
Selector {
  node:  Node                    matched against every window on screen, any package
  pick:  exactly_one (default) | first | at {index ≥ 0}
}
Node.kind =
  | match    {property: TEXT | CONTENT_DESCRIPTION | HINT | CLASS_NAME | PACKAGE_NAME,
              value, mode (default EXACT), ignore_case (TEXT | CONTENT_DESCRIPTION | HINT only)}
  | flag     {property: ENABLED | CHECKED | CHECKABLE | CLICKABLE | FOCUSED | FOCUSABLE
                        | LONG_CLICKABLE | SCROLLABLE | SELECTED | EDITABLE, value}
  | resource {name, package_name?}   with package_name: exactly `pkg:id/name`; without: `name`
                                     in any package (`<any>:id/name`) or the bare name (a
                                     Compose testTag); `name` never contains `:id/`
  | related  {relation: PARENT | ANCESTOR | CHILD | DESCENDANT, node: Node}
  | all_of   {nodes: [Node, Node, …]}   conjunction, ≥ 2 operands
  | any_of   {nodes: [Node, Node, …]}   disjunction, ≥ 2 operands
mode: EXACT | CONTAINS | STARTS_WITH | ENDS_WITH | REGEX
```

`Nodes.allOf` / `Nodes.anyOf` (and the infix `and` / `or`) normalise: nested combinators of the
same kind are flattened and a single operand is returned as is, so a chain of refinements is
one flat `all_of`; the client DSLs do the same. An unset `pick` is the default. The
`UNSPECIFIED` value of `TextProperty`, `NodeFlag` and `Relation`, any unknown enum value, a
node with no `kind` and an `at` with a negative index are rejected by validation.

`ignore_case` composes with every mode and is never implied. A literal then compares as a quoted
`CASE_INSENSITIVE | UNICODE_CASE` pattern, on the native plan through `BySelector`'s `Pattern`
overloads (`literalPattern`, shared with the traversal plan's `TextMatcher`), and a `REGEX` as RE2
`CASE_INSENSITIVE`. Folding is Unicode's one-to-one mapping whatever the locale. On a class name
or a package it is `INVALID_REQUEST`: those are identifiers, and package ownership (`app(pkg)`,
watched packages) reads an exact match. Whitespace is never normalised: a selector that means
"any run of spaces" says so with a regex. `render` writes it as a trailing ` i`
(`text="Sign in" i`).

There is no scope. "This app's element" is `all_of(<node>, match{PACKAGE_NAME, "pkg"})`, which
the client SDKs build for `app("pkg").element(…)`; `screen.element(…)` sends the node alone. A
package predicate is a node property like any other, so it can also sit inside `any_of` or a
relation (a dialog button whose ancestor belongs to `android`).

Both sides validate the same limits before allocating a request ID or touching the UI: depth
≤ 32, ≤ 256 nodes, ≤ 1024 chars per string, no empty resource name or package, a combinator
needs at least two operands (`EMPTY_NODE`), a `match` with an empty `value` is only valid in
`EXACT` mode (`EMPTY_VALUE`: `CONTAINS ""` and the other modes would match every node, so a
`first` mutation would hit an arbitrary one), and `REGEX` must compile under RE2 (linear time; no
backreferences or lookaround). The rejection reason is returned as an `INVALID_SELECTOR`
detail (`UNSPECIFIED_VALUE` for an unset or unknown enum). A resource `name` containing `:id/`
is `QUALIFIED_RESOURCE_NAME`: the package goes in `package_name`, so one id has one spelling.

`CommandValidation.validate(command)` checks the command's arguments and the selector it
carries. On the device,
`CommandValidation.validateSelector(selector)` also returns the query plan. A selector compiles
to one `BySelector` (`ByBuilder`, run by `UiDevice.findObjects` over every window's root) unless it contains something `BySelector` cannot hold: a `REGEX` match, an
`any_of`, an `EDITABLE` flag (`BySelector` has no `editable`), or a conjunction that repeats one of `BySelector`'s single-valued slots (the same
text property twice, the same flag twice, two resources, two parents or two ancestors —
children and descendants are lists and stay native). Those take the traversal plan, which
walks the windows' object trees once, reading each node's `AccessibilityNodeInfo` once
however many predicates the tree holds; both plans return the same match set and neither
dumps the hierarchy. `ByMatcher` searches a parent or ancestor relation from the ancestor down
and returns a node once per matching ancestor (a button under nested `LinearLayout`s), so the
native plan de-duplicates the matches of a selector that has one (`UiObject2.equals`).
`exactly_one` fetches at most two matches to decide `AMBIGUOUS`; `first` and `at n` take
accessibility order and return `NOT_FOUND` when the index is absent. That order is the same on
both plans: windows in the order the accessibility service reports them, and within a window
post-order, a match after the matches inside it (`ByMatcher`'s order, which the traversal plan
reproduces), so a decor `LinearLayout` comes after the `LinearLayout` rows it holds.

## Execution Model

The driver runs one authenticated connection through independent lanes:

```text
socket reader -> bounded queue (16) -> single command executor -> writer -> socket
                                              ^
                                           watchdog
```

- The reader thread never runs UI work. It validates the request-ID watermark, then enqueues.
  `CANCEL`, `PING`, and connection closure are therefore observed while a command runs.
- `timeout_ms` starts when the request is accepted. Queue residence consumes the deadline; a
  command reaching the executor after expiry returns `DEADLINE_EXCEEDED` without running.
- A full queue returns `OVERLOADED` immediately; the request ID is still consumed.
- Every accepted request gets exactly one terminal `RESPONSE`, in whichever order commands
  terminate. Hosts must demultiplex by request ID.
- `PONG` is produced on the writer lane and does not wait for the executor; the writer also
  sends pending `PONG`s between blob chunks, so a ping is answered during a long artifact.

### Cancellation

| Driver state at `CANCEL` | Result |
|---|---|
| Queued | Removed; `CANCELLED` |
| Running, no mutation yet | Cooperative stop at the next checkpoint; `CANCELLED` |
| Running, mutation started | Ignored; the definitive action result is returned |
| Terminal or unknown ID | Ignored; never a second response |

Commands checkpoint before selector resolution and between wait polls. Immediately before the first irreversible platform call (`click`, text replacement,
key injection, a gesture) the command passes an atomic gate that refuses on
cancel, deadline, or a poisoned session and otherwise makes the command uncancellable. Once
open the gate stays open: passing it again never refuses. Waits that simply run out of time still report `WAIT_TIMEOUT`;
`DEADLINE_EXCEEDED` is reserved for expiry outside a normal condition result.

After the gate opened, a failure whose code is "may have mutated: no" would be a false promise,
so the pipeline rewrites it to `INDETERMINATE`: the `detail` keeps the original detail (or the
original code name when there was none) and the `message` starts with `<CODE>[/<DETAIL>] after
the mutation started`. Codes that already say "may have mutated: yes" pass through unchanged.

### Watchdog

If the running command is still executing more than the uninterruptible grace period
(`DRIVER_UNINTERRUPTIBLE_GRACE_MS`, 10 s; instrumentation argument `tapUninterruptibleGraceMs`)
after its deadline, the
pipeline is poisoned: the running command terminates with `INDETERMINATE` if it had started
mutating and `DRIVER_UNHEALTHY` otherwise, queued commands terminate with `DRIVER_UNHEALTHY`,
later requests are refused with `DRIVER_UNHEALTHY`, and the mutation gate refuses everything.
The driver emits a `TAP_POISONED` instrumentation status, stops listening, and kills its own
process after a short flush grace. The host must rebuild the session with a new generation.
Only the late-work fault scenario disables the self-kill, so the host's forced termination and
reboot quarantine path can be validated against a genuinely hung driver. The test-only
`CANCEL_AFTER_MUTATION` fault holds a fault-button tap open after its click so the host can prove
that a cancel arriving after the mutation gate is ignored.

### Heartbeat

The driver requires periodic host traffic: any authenticated inbound frame (`REQUEST`,
`CANCEL`, `PING`) resets the heartbeat timer. If the host stays silent for
`tapHeartbeatTimeoutMs` (default 30 000; must be positive) the watchdog poisons the session
with `DRIVER_UNHEALTHY` / `HEARTBEAT_EXPIRED`, emits `TAP_POISONED`, and self-kills as above.
The host client sends `PING` after `heartbeatIntervalMs` (default 5 000) of idle time on a
background thread; `PING` is serialized so a stale `PONG` can never satisfy a later ping.

### Action log

The driver writes two lines to the device log (`android.util.Log.i`, tag `Tap`) around every
command that acts on the device or waits for it: every mutation, and `wait_visible`,
`wait_gone`, `wait_state`, `wait_reachable`, `wait_app_visible`, `wait_screen_stable`, `wait_permission_prompt`,
`await_toast`, `await_notification`. Queries (`exists`, `count`, `snapshot`, `device_info`, …)
write nothing: a host polling a condition would bury the app's lines.

```
> #42 tap text="Pay"          just before the command starts running
< #42 tap ok 243ms            once its response is decided, before it is written
< #43 wait_visible WAIT_TIMEOUT 5000ms
```

`#N` is the request id, the word after it the command's `op` name, then the rendered selector
(several joined by ` -> `; control characters become spaces, at most 200 characters) on the
start line, and on the finish line `ok` or the error code's label and the result's
`duration_ms`. A line never carries an argument: typed text, clipboard contents, coordinates
and file data stay out of the device log. A command that never ran (cancelled or expired in
the queue) writes neither line; a poisoned pipeline writes no finish line for the command
that hung. `ActionLog` (`contracts/protocol`) builds and parses the lines for both sides.

The lines are on the device's clock and in the same stream as the app's own, so a reader of
logcat sees which command an app line follows. The host daemon reads them back as the
`LogAction` entries of the device log (`server-api.md`, DeviceLogService), trusting a `Tap`
line only when its uid is `DeviceInfo.driver_uid`. This is additive within protocol 5.1: a
driver without it reports `driver_uid` 0 and its commands are simply missing from the log.

Host-side retention is separate from this wire format: the daemon persists redacted entries
under its logging policy, keeps a connection's range past it in a history recording, and serves
both through the `tap.v1` HistoryService ([history and logging policy](history-and-logging-policy.md),
`server-api.md`). It keeps one source per attachment's device log (lines, these action lines as
`LogAction` entries, markers) and one per connection (its `LoggedEvent` calls with
`indeterminate` and the original `attached_device_id`, and the crashes and ANRs on its devices
as `HistoryDeath`), with capture interruptions as `gap` entries. Known crash message and stack
strings are redacted before they are stored. Reads order everything by host receipt time,
idle periods included; the device clock and the RPC start time stay separate fields. None of
this adds a device wire command or changes the action-line bytes.

### Artifacts

A command whose result is binary streams it on the writer lane *before* its terminal
`RESPONSE`, using the command's request ID:

```text
BLOB_START  BlobStart { blob_id (UUID), media_type, total_length, sha256 }
BLOB_CHUNK  16-byte blob id || u32be chunk index || data (1..262144 bytes)
BLOB_END    BlobEnd { blob_id, byte_count, sha256 }
RESPONSE    Response { result.done, artifact: ArtifactInfo { blob_id, media_type, byte_count, sha256, width?, height? } }
```

Chunks are contiguous from index 0. Artifacts larger than 64 MiB are refused before transfer
(`ARTIFACT_TRANSFER_FAILED` / `ARTIFACT_TOO_LARGE`); a capture failure is `CAPTURE_FAILED`.
Cancel and deadline are checked at chunk boundaries: an aborted transfer ends with
`CANCELLED` or `DEADLINE_EXCEEDED` and no `BLOB_END`, never a partial artifact. The host
verifies order, length, and SHA-256 and reports `ARTIFACT_TRANSFER_FAILED` with
`BLOB_UNEXPECTED`, `BLOB_MALFORMED` (an undecodable chunk), `BLOB_OUT_OF_ORDER`, `BLOB_LENGTH_MISMATCH`, `BLOB_CHECKSUM_MISMATCH`, or
`BLOB_INCOMPLETE`; a driver failure response after a partial blob is returned unchanged. The
session stays usable after a rejected artifact.

### Host client

The host writes each request ID and complete frame under one per-session transport mutex, so
IDs are strictly increasing on the socket even with concurrent callers. A dedicated reader
thread demultiplexes `RESPONSE`, `PONG`, and blob frames by request ID. `cancel` sends `CANCEL` only for a request in the
`WRITTEN` state; the caller still awaits the driver's single terminal response. A caller cancelled
while its `REQUEST` is being written waits up to 500 ms for the write to end: a request sent whole is
followed by `CANCEL` and its late response is consumed, while a write that does not end may have left
half a frame, so the client is poisoned. Each command's
private response budget is its timeout plus `HOST_RESPONSE_PADDING_MS` (the driver grace plus
5 s), so the driver's own watchdog verdict on a late command arrives before the host gives up.
A missing terminal response, an unknown response ID, or any read failure poisons the client: in-flight
mutating requests fail as `INDETERMINATE`, queries as `TRANSPORT_LOST`, and later submissions
fail before writing.

## Errors

An `error` outcome has exactly one `code` from the closed taxonomy below (`tap.v1.ErrorCode`,
`ERR_` prefix on the wire), an optional stable
`detail` sub-reason, and an optional free-text `message` that clients must not branch on. An
`ok` response never carries a code. A host that receives a code it does not know (or
the zero value) reads it as `UNKNOWN` (`normalized()`; treated as may-have-mutated, not
retryable); a driver never sends `UNKNOWN` or `UNSPECIFIED`. Adding a code is a minor protocol version change.

Two properties are defined per code. **May have mutated** means device state may have changed;
such a command must never be replayed blindly. **Retryable** is a hint for a caller-owned
policy; Tap itself never retries.

| Code | May have mutated | Retryable | Meaning / details |
|---|:-:|:-:|---|
| `INVALID_REQUEST` | no | no | Malformed or out-of-range request. `UNSUPPORTED_CHARACTERS`: text has no key-event mapping (rejected before input). |
| `INVALID_SELECTOR` | no | no | Selector rejected before any lookup. `QUALIFIED_RESOURCE_NAME`, `SELECTOR_TOO_DEEP`, `SELECTOR_TOO_LARGE`, `STRING_TOO_LONG`, `EMPTY_NODE`, `EMPTY_VALUE`, `INVALID_REGEX`, `UNSPECIFIED_VALUE`. |
| `UNSUPPORTED` | no | no | No operation set (or one this driver does not know). `REQUIRES_API_30`: `perform_ime_action` below API 30, before input. `NO_NOTIFICATION_ACCESS`: a notification op while the driver's notification listener is not bound (access taken away, or an older driver app); the host gives the access before the first one. |
| `UNAUTHENTICATED` | no | no | Handshake failure (`AUTH_RESULT.error`). |
| `SESSION_MISMATCH` | no | no | Wrong session ID or generation. |
| `DUPLICATE_OR_STALE` | no | no | Request ID at or below the watermark. Not sent as a response: it prefixes the driver's `CLOSE` reason. |
| `OVERLOADED` | no | yes | Command queue full; the ID is still consumed. |
| `AUT_MISMATCH` | no | no | Observed AUT identity differs. `PROCESS_RESTARTED`, `PROCESS_MISMATCH` from synchronization. |
| `NOT_FOUND` | no | yes | Zero matches. |
| `AMBIGUOUS` | no | no | More than one match; returned before any input. |
| `NOT_INTERACTABLE` | no | yes | `OBSCURED`: the gesture's touch point (a tap's, double tap's, drag's or pinch's visible centre, a swipe's, scroll's or fling's start) is in a window above the target's — the keyboard, a dialog, the shade, another app's overlay — so the input would reach that window; or the target is content under an open `DrawerLayout` drawer, whose scrim would take the touch; or another control of the same window is drawn over the point (the deepest node there that is important for accessibility and takes touches is not the target, an ancestor or a descendant of it). Only a partly covered node gets here: Android marks a node that windows above cover completely as not visible, and it is not found. Checked after resolving the target and before the mutation gate; nothing was sent. `tap_outside_panel` adds `NO_OUTSIDE_POINT` (no side of the node's panel leaves a point that is on the display, off the system bars and gesture area, not on a system window or an app window above, and, beside an in-window panel, not on a control of its own) and `TOUCH_REACHES_BELOW` (the only free points are in an app window below the panel's and `allow_reach_below` is false), both before input. The driver still does not pre-check enabled/scrollable. |
| `STALE_BEFORE_INPUT` | no | yes | The resolved node went stale (UiAutomator could not refresh it: its view was detached or replaced) before the mutation gate, or while a query (`snapshot`, `get_text`, …) read it; nothing was sent. A fresh lookup may succeed. |
| `STALE_DURING_COMMAND` | yes | no | Target changed after the mutation began. `TARGET_GONE`, `TARGET_AMBIGUOUS`; also `TARGET_GONE` when a node went stale after the gate: `swipe`, `scroll`, `fling` and `pinch`, a `tap`/`long_tap` on another display, and `choose_permission`'s clicks all let `UiObject2` refresh it once more (for `choose_permission` the accuracy radio may already have been clicked). |
| `ACTION_REJECTED` | yes | no | Android refused issued input (`ACTION_SET_TEXT` returned false, a key event was not injected) or refused a rotation. `PARTIAL_INPUT` (deadline mid-typing, or a key refused after others were typed; the second tap of a double tap or a drag stroke not injected), `KEYGUARD_SECURE` (`dismiss_keyguard` on a PIN/pattern/password keyguard, before input), `ACTION_NOT_OFFERED` (`perform_accessibility_action` / `set_progress` on a node that does not list the action, before input), `OUT_OF_RANGE` (`set_progress` outside the node's range, before input), `ACTION_NOT_OFFERED` also for `open_notification` (no content intent, or no button with that title) and `NOT_CLEARABLE` (`dismiss_notification` of an ongoing notification), both before anything is sent. `perform_ime_action` on a node that does not offer the action is refused before input, without a detail. Effects are never read back: text, rotation and gestures are for the test to observe. |
| `WAIT_TIMEOUT` | no | yes | The waited condition stayed false until the timeout. `NO_MATCH`, `AMBIGUOUS` (`wait_visible`), `STILL_PRESENT` (`wait_gone`), all with `match_count`; `STATE_NOT_REACHED` with `last_state` and `condition_holds`, or `NO_MATCH` (`wait_state`); `OBSCURED`, `NO_MATCH` or `AMBIGUOUS` (`wait_reachable`); `APP_NOT_VISIBLE` (`wait_app_visible`); `NO_PERMISSION_PROMPT` (`wait_permission_prompt`); `NO_TOAST` (`await_toast`); `NO_NOTIFICATION` (`await_notification`); `SCREEN_CHANGING`, `APP_NOT_VISIBLE` for `WAIT_SCREEN_STABLE`. |
| `CANCELLED` | no | yes | Stopped before mutation. `CANCELLED_IN_QUEUE`, `TRANSPORT_CLOSED`. |
| `DEADLINE_EXCEEDED` | no | yes | Deadline passed outside a normal wait result. `EXPIRED_IN_QUEUE`. |
| `AUT_NOT_INSTALLED` | no | no | Never sent by the driver, which cannot see most packages on Android 11+. The server replaces `NOT_FOUND`, or a `WAIT_TIMEOUT` that saw nothing (`NO_MATCH`, `APP_NOT_VISIBLE`, `NO_TOAST`, `NO_NOTIFICATION`, or a match count of 0), with it when a package the command names is not installed (`pm path`, asked only after that failure, at most 2 s; an unanswered question leaves the original). The detail is the replaced code; `Error.package_name` the package. |
| `AUT_CRASHED` | yes | no | Never sent by the driver. The server replaces `NOT_FOUND`, `WAIT_TIMEOUT`, `NOT_INTERACTABLE`, `STALE_BEFORE_INPUT`, `STALE_DURING_COMMAND` or `ACTION_REJECTED` with it when a package the attachment watches (started through it, or named by a command's selector) has a new `am_crash` event, and ends a running wait with it (after a `CANCEL`, detail `CANCELLED`) when one arrives during the wait. The detail is the replaced code; the message names the app and keeps the original; `Error.app_death` is the server's record of the death. Each death is reported once. It says "may have mutated" even when the replaced code does not, since the app's state is gone either way. |
| `AUT_ANR` | yes | no | The same for a new `am_anr` event. |
| `SYNC_PROVIDER_UNAVAILABLE` | no | yes | Synchronization provider unusable. `CERTIFICATE_MISMATCH`, `UNINITIALIZED`, `MALFORMED_STATE`, `PROVIDER_ERROR`, `PROVIDER_TIMEOUT`, `PROVIDER_POISONED`. |
| `DRIVER_UNHEALTHY` | no | no | Session poisoned by the watchdog (`WATCHDOG`, `HEARTBEAT_EXPIRED`); rebuild the session. |
| `TRANSPORT_LOST` | no | no | Host-side: no response and no mutation risk. |
| `INDETERMINATE` | yes | no | Mutation may have happened without a definitive result. `WATCHDOG`, `KEY_RELEASE_FAILED`, `POINTER_RELEASE_FAILED` (a finger that may still be down); after the gate, the rewritten code's detail or name. |
| `ARTIFACT_TRANSFER_FAILED` | yes | no | Blob capture or transfer failed. Driver: `CAPTURE_FAILED`, `ARTIFACT_TOO_LARGE`, `BLOB_INCOMPLETE`. Host verification: `BLOB_UNEXPECTED`, `BLOB_MALFORMED`, `BLOB_OUT_OF_ORDER`, `BLOB_LENGTH_MISMATCH`, `BLOB_CHECKSUM_MISMATCH`, `BLOB_INCOMPLETE`. |
| `PAYLOAD_TOO_LARGE` | yes | no | The command ran but its response exceeded the control payload limit. |
| `INTERNAL` | yes | no | Unexpected driver failure. |


### Host exceptions

`CommandException` is sealed: `RemoteCommandException` wraps a driver error response (code,
detail, remote message, duration) and `CommandTransportException` covers `TRANSPORT_LOST` and
`INDETERMINATE` with the transmission state. Both carry operation, request ID, session
generation, device serial, rendered selector, timeout, and the code's retryable/may-have-mutated
flags. `DriverClient.send` returns the `Response` as data; `execute` returns the successful
`CommandResult` (or, for a host-internal `Request`, the whole `Response`) and throws the typed
exception; `submit` validates before allocating a request ID and returns a `PendingCommand` for
cancellation.

## Compatibility Rules

- Framing and application versions are independent.
- Negotiation chooses the highest exact common version and cannot silently downgrade.
- Additive features require an authenticated capability.
- Existing field meanings do not change within a major version.
- Unknown fields are ignored; the schema is append-only (`buf breaking`), numbers are reserved,
  never reused.
- Unknown operations fail with `UNSUPPORTED`; unknown enum values in a command are rejected, never
  mapped to a default.
- Connection loss never causes automatic mutation replay.

Framing, negotiation, transcript-binding, incompatible-version, validation and golden-bytes
tests live under `contracts/protocol/src/test`. The golden bytes pin the encoding of
representative requests and responses, so an accidental wire change fails a test rather than a
device run.

## Design Rationale

Why the contract looks the way it does; the choices marked *judgment call* are the ones
worth revisiting, the last one is not optional.

**One persistent framed socket rather than HTTP** (*judgment call*). HTTP would serve the
request/response half — Appium UiAutomator2 runs NanoHTTPD inside its instrumentation — but
the driver needs more than that on one connection: cancellation of an in-flight command
(over HTTP a second request racing the first, correlated by an ID you invented anyway);
driver-initiated frames (`PONG`, blob chunks streamed before the terminal response,
poison notifications, events later), which HTTP only gets through long-polling or
WebSocket; and the ordering guarantees (strictly increasing IDs, old generation rejected,
one terminal response per accepted ID) that are trivial on one socket and awkward across
independent connections and keep-alive pools. An HTTP server inside the instrumentation is
also a dependency, startup time, and attack surface on a port every app on the device can
reach. The 20-byte header is roughly WebSocket framing without the upgrade. A *host-side*
server (`multi-language-bindings.md`) should nevertheless be HTTP/JSON-RPC; the trade-offs
flip there.

**One protobuf schema for the server API and the wire** (protocol 3.0, replacing 2.0's JSON).
2.0 kept a Kotlin model (kotlinx.serialization, canonical JSON) and a hand-mirrored copy of it in
`tap.v1`, with conversion code in the daemon and mirror/round-trip tests to catch drift; every
command existed three times. Now `tap.v1.Command`/`CommandResult` *are* the wire messages
(wrapped by `tap.wire.v1.Request`/`Response`), so the daemon forwards them, defaults live only on
the driver, and a new command is one proto change plus its driver handler. protobuf-javalite
runs on Android and the host alike. The canonical-JSON requirement disappears because the MAC
covers the bytes sent rather than a re-encoding. What is lost is readable payloads in logs and
fixtures; `Selector.render()` and the golden-bytes tests cover the two places that mattered.

**One message per command, a `oneof` on the wire** (since protocol 2.0). Protocol 1.0 had a
single `Request` with an `operation` enum and every field of every command as an optional,
and a single `Response` with `ok` and every result field as an optional. That shape needs a
hand-written table of which fields each operation requires and callers that read
`response.value` and hope it is the field their command fills. Each command is its own message
with only its own fields, and each `op` has one `outcome` case. The envelope (`session_id`,
`generation`, `timeout_ms`) stays separate from the command because it is the session layer's,
not the command's. The Kotlin catalogue (`Operations.kt`) and the driver's dispatch are
exhaustive `when`s over the generated case enums, so a new case does not compile until it is
classified.

**Selectors are a sum-type expression tree, with `any_of`** (*deliberate departure from plan
§10, approved 2026-09-20*). The same principle as commands: `Node.kind` and `pick` are
`oneof`s, so an `at` pick always has its
index, and the old shape-validation details (`SCOPE_PACKAGE_REQUIRED`, `INDEX_REQUIRED`,
`ORDER_NOT_ACCEPTED`, …) are unrepresentable rather than checked. The plan listed OR among
the deliberately absent operators; it is now `any_of`, because real screens need it (the
permission dialog's "Allow" / "Allow only while using the app" / "While using the app" variants
across Android versions) and the alternatives — several selectors racing `exists`, or a regex
over text only — are slower and less precise. The costs the plan worried about are contained:
`any_of` is a node predicate, not a separate search; it runs on the traversal
plan (one window walk, no dump), and the native `BySelector` fast path is unchanged for every
selector without it. `acceptAccessibilityOrder` is gone: choosing `first`/`at` *is* the opt-in,
a second flag confirming the same choice added nothing. NOT, sibling, nearest and nth-match
remain absent.

**Challenge/response authentication** (*not optional*). The driver listens on a TCP port on
the device and holds `UiAutomation`: it can inject input into any app and read any screen,
including system dialogs. Without authentication, anything that reaches `localhost:27183` —
any app on the device, anyone with ADB access to a shared lab device, a stale driver/host
pairing from a previous run — can drive the phone. The handshake settles three things:

1. *Host → driver*: only the process that launched this driver instance, and therefore
   knows the per-launch secret, can send commands. Challenge/response keeps the secret off
   the socket; nonces stop a recorded handshake from being replayed.
2. *Driver → host*: the host proves it is talking to its own driver — this instance, this
   session, this generation — not an orphan still listening on the port it just forwarded.
   That was a real Phase 0 failure mode, and generation checking is how "never replay a
   mutation" survives reconnects.
3. *Negotiation binding*: the MAC covers `HELLO || CHALLENGE || NEGOTIATION`, so the
   selected version and enabled capabilities cannot be downgraded in transit.

HMAC with one per-launch 32-byte secret was chosen over TLS because there is no PKI on the
device, self-signed certificates add key management for no gain in this threat model, and
the secret is delivered out of band through instrumentation arguments. The known weakness —
that argument is visible in `ps`/`dumpsys` on a rooted device for the process lifetime — is
recorded in `framework-gaps.md` for the security review.

## Device Events

Protocol 5.3 lets the host follow accessibility events without polling. Both ends use it only when the
negotiation enables the `events.accessibility.v1` capability and selects 5.3 or later. The driver's one
`UiAutomation` listener (shared with the toast record behind `await_toast`) turns each
`AccessibilityEvent` of a mapped type into a `tap.v1.DeviceEvent`: a per-connection sequence,
uptime and package, plus one typed `kind` per event type (`ToastShown`, `WindowChanged` with its
change flags, `ContentChanged` with its change types, `ViewClicked`, `ViewScrolled` with position,
deltas and list indices, `TextChanged` with before/after text and counts). It copies scalars only,
never the event or its node; text is cut at 512 characters, class names at 256. A
`TYPE_WINDOWS_CHANGED` below API 28 carries no change flags and is not forwarded.

- **Filter.** A connection starts forwarding nothing. The host sends `EVENT_FILTER` (ID zero,
  `DeviceEventFilter{types}`) whenever the union of its subscriptions' types changes; each
  replaces the last, an empty one stops forwarding. Because the driver reads frames in order, a
  `REQUEST` written after a filter has its events filtered by it. An `EVENT_FILTER` with a
  nonzero ID, an unparsable payload or an unknown type is a protocol violation (`CLOSE`); without
  that negotiation the frame type itself is illegal, so the host never sends it then.
- **Delivery.** `DEVICE_EVENTS` (driver → host, ID zero) carries a `DeviceEventBatch` of at most
  128 events in the order they fired. The listener never blocks: events queue in the driver (at
  most 1 024) behind whatever the single writer is sending, then go out in batches. When the
  queue is full the oldest is dropped, and the next batch's `dropped` counts them; the host
  then ends every subscription with an overflow rather than hide the gap. A `DEVICE_EVENTS` with
  a nonzero ID poisons the host's connection like any malformed frame.
- **Lifetime.** Events belong to one driver connection: a clean close or park ends the host's
  subscriptions normally, a poisoned connection ends them with its cause. Events are read-only
  and never take part in request IDs, replay or mutation state.

## Not Yet Implemented

Protocol 5.3 does not yet expose general multi-touch gestures (only `pinch`), `session.shutdown`, or
`inspector.snapshot`. See `.docs/framework-gaps.md` for the full list.
