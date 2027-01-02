# Framework gaps

Last checked: 2026-12-25, against the code, the tests and the CI device run on `main`.

What Tap does not do yet, why it matters, and what to do first. Finished work is not listed: remove
a row in the change that closes it, together with the test that proves it. What other tools do, and
what Tap leaves out on purpose, is in [Competitor comparison](competitor-comparison.md). Smaller
ideas are in [Feature TODO](feature-todo.md).

Size: **S** is one small change in one or two modules, **M** crosses the server and the clients,
**L** needs a design record first. The order is a suggestion, not approved work.

## Ranked gaps

| # | Gap | Why it matters | Size |
|---|---|---|---|
| 1 | **Not on PyPI or Maven Central.** Python wheels come from the GitHub release, Kotlin from GitHub Packages, which needs a token. `release.yml` has a PyPI step that stays off until `PUBLISH_TO_PYPI` is set; Maven Central has no step. | The first thing every new user meets. | S for PyPI, M for Maven Central |
| 2 | **CI covers one device: an API 34 emulator.** It runs the driver tests, the Kotlin and Python fixture suites and the agent and Studio smoke tests. See [what CI does not run](#what-ci-does-not-run). | Every other Android version, and every real phone, can break without anyone noticing. Step evidence has never run on API 29. | M |
| 3 | **No control of an app's network traffic.** Tap turns networks on and off, joins Wi-Fi and limits an emulator's speed. It cannot show the requests an app made, answer them with a fake response, or make one fail. See [Network](#network). | Error, empty and slow states are hard to test without changing the backend. | L |
| 4 | **`tap-agent` has no guard rails.** It cannot be limited to chosen apps, paused by a person, or made to ask before a risky action. `tap-explorer run` does hold back harmful controls, but only in its own crawl. | An agent on a real phone can buy, delete or send something. | M |
| 5 | **`tap-test` is for pytest first.** Kotlin tests show no steps, because the Kotlin SDK never calls `BeginTest`. There is no ready-made JUnit setup, and no live video during a run. | Kotlin users do not get the new test page. | M |
| 6 | **WebView content is only what accessibility exposes.** What that gives is tested (`test_web.py`) and in `docs/guide/web-views.md`. Left out: CSS selectors, attributes, the address, JavaScript, whether a checkbox is on, and what covers an element inside the page (`web-views.md`). | Hybrid apps are common, and four of the compared tools read web content. A tap on a covered web element presses the cover. | L: needs the page's DevTools socket, so a debuggable app |
| 7 | **No time zone control.** The device clock is a separate matter, excluded by decision. | Wrong dates across time zones are a common bug, and the setting can be restored on detach like the others. | S |
| 8 | **No accessibility checks.** A snapshot does not report controls without a name or touch targets that are too small. | Cheap to compute from a snapshot Tap already takes, and three compared tools have it. | M |
| 9 | **Lists: no scrolling to a Compose item by key, and `RecyclerView` never says whether it is at its end.** Compose is read through accessibility only: no semantics tree, no unmerged tree. `ScrollView`, `ListView` and Compose lists do report their end. | Long lists need a scroll limit and a visible target. | M |
| 10 | **Reports stop at one test.** A failed pytest test can be saved as one HTML file (`tap_run_file`), but not a JUnit test and not a whole run. Failure artifacts hold no video, and nothing joins the run records of several workers. | A CI failure still takes several files to understand. | M |
| 11 | **JUnit extension leftovers**, [listed below](#junit-extension). | Mostly clearer reports and earlier errors. | S each |
| 12 | **Kotlin has no live accessibility events.** `WatchDeviceEvents` has a Python surface (`device.events`) and a `tap-agent` one. Kotlin has toasts, history and the device log. | The two SDKs should offer the same. | S |

**In progress elsewhere**

| Gap | Impact | Notes |
|---|---|---|
| Secondary-display pointer gestures | From API 30 every element gesture touches the element's own display or is refused with `UNSUPPORTED` before input, as is a drag between displays (`TouchDisplays`; `SecondDisplayGestureTest` on API 35). Left: `tap_outside_panel` is refused on another display, and recordings show no contact there. Below API 30 Android does not name a window's display: with several displays connected, a node without a listed window is refused (rule unit-tested, not checked on a device). Tap and long tap use `UiObject2` on secondary displays; a refresh failure after the mutation gate is conservatively `STALE_DURING_COMMAND`, even if no touch was sent. | Move tap and long tap to `PointerGestures` there too, which now can name a display. Check API 29 with a second display. |

**On hold: `App.awaitIdle`.** On API 30+ it works only with the fixture app. The driver's manifest
names the fixture's sync provider in `<queries>`, so Android hides the provider of any other app.
Synchronization is deliberately left unfinished; do not work on it unless asked. When it resumes,
prefer a `<queries><intent>` with a provider action that `sync-sdk` declares.

## Smaller gaps

- **Drag** needs a target element; nothing can be dropped into empty space. Proposed:
  `drag_by`, a distance in screen percentages or dp (`drag-displacement.md`).
- **Gestures** with several fingers: only pinch.
- **`type_text`** sends keys, so it is limited to the keyboard's key map (`UNSUPPORTED_CHARACTERS`).
  `set_text` handles all Unicode text.
- **Notifications** can be read, opened, dismissed and their buttons pressed, but not answered
  inline (`RemoteInput`).
- **Install** takes one APK: no split APKs and no `.aab`.
- **Screenshots** have no scale option. Element crops exist in `tap-agent` only.
- **The status bar** cannot be fixed to a set time and battery for stable pictures (demo mode).
- **An app's string resources** cannot be read, so tests in several languages keep their own texts.
- **HTTP calls in the device log** are not parsed into records (`feature-todo.md`).
- **The ADB server** is assumed healthy: nothing restarts a dead one. Only the emulator controls
  look at `ADB_SERVER_SOCKET`.
- **Server metrics**: no queue depth and no command latency percentiles.
- **`session.shutdown`**: a session ends by closing the socket and stopping the driver, so the journal
  cannot tell a requested end from a lost connection.
- **Host tests**: `AppLifecycle` has no failure tests of its own against the fake ADB. The daemon's
  `AppServiceTest` covers it from above.

### JUnit extension

- `@RequireDevice` skips in `beforeEach`, after connecting to the server. An `ExecutionCondition`
  would skip without a connection.
- Device criteria cover API range, emulator, manufacturer and model, not language or orientation.
  This also applies to pytest.
- No deadline of its own per test: a hung test relies on JUnit's `@Timeout` and the driver watchdog.
- No `CloseableResource` fallback for when another extension aborts the callbacks.
- A device's quarantine is not in the test report.
- `PER_CLASS` test instances that keep a live `Device` in a field are not rejected.
- No shared `@Tag` names (smoke, destructive, physical).

## What CI does not run

The lanes are in `.github/scripts/device-tests.sh`.

- Most device tests, on an ordinary PR or merge: those run the smoke lane. The full suites run when
  `tap.version` has no tag yet, and on a manual run.
- Any API level but 34, and any physical device.
- `:host:validation`, the fault-injection device suite.
- The two-device tests, which are skipped with one emulator.
- Audio and video recording, live listening and microphone injection: the emulator has no audio and
  no scrcpy server. Microphone injection has been tried only on an API 34 emulator.
- Trace, CPU profile and heap analysis (`AnalysisTest`): the analysis tools are not installed there.
  Performance capture has no recorded run on a physical device.
- `tap-watcher`, `tap-explorer` and `tap-test` against a device.

Not run anywhere recently:

- The scenario that reboots a device to clear a quarantine. It is behind `-Ptap.reboot=true` and
  needs the owner's permission.
- Permission dialogs on API 26 to 28, and with controllers other than Google's.
- The end-of-list answer (`canScrollMore`) on API 29.

There is no soak lane, no limit on slower commands or session starts, and no spreading of JUnit
classes over devices. For Python, pytest-xdist and the device locks do that.

## Known limits that stay

These come from Android or from a decision. They are here so nobody reports them as new.

- **App deaths** (`app-deaths.md`): only apps started through the attachment or named by a selector
  are watched. A low-memory kill and `System.exit` leave no crash event. A hang with no input
  waiting is no ANR to Android.
- **Covered targets** (`app-and-screen.md`): covers are found from the window list and the drawing order
  inside a window, on the default display only. A cover that takes touches without saying so to
  accessibility is not seen, nor is any cover inside a web page (`web-views.md`). `set_text` and `clear_text` are not touches and are not checked.
- **Private data**: text typed without `sensitive` is written to history and logs unless a redaction
  pattern matches. Sensitive values under four characters are not searched for elsewhere. Pictures
  and video are never redacted.
- **The session secret** is an instrumentation argument, visible in the host's process list
  (`code-review-status.md`, DR-16).

## Network

Three separate jobs that are easy to mix up:

1. **Show an app's HTTP requests, fake them, make them fail.** This is what tests need most.
   `mobilecli` does it for debuggable apps by hooking OkHttp inside the app, with no proxy or
   certificate. That keeps HTTPS readable, but sees no `HttpURLConnection`, Cronet, Flutter or WebView
   traffic. A proxy sees more stacks, but needs an app that trusts its certificate.
2. **Record packets.** On 2026-11-08 the owner asked for a capture without root first, through an
   Android `VpnService` that forwards the traffic it records. Not designed yet. Limits to state: one
   VPN is active at a time, so it can displace another; TLS and QUIC stay encrypted; it sees routed
   IP traffic, not every path. Emulator capture (its console, or netsim for Wi-Fi from Emulator 36.5) and
   `tcpdump` on privileged devices are later backends.
3. **Slow or lossy networks on a real phone.** Only emulators have this today.

For all three: opt-in, with limits on size and time, kept private, and never installing a certificate or
taking over a VPN silently.
