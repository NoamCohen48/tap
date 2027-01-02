# Changelog

From 0.1.0, every Tap component shares one version (`docs/reference/releases.md`); entries
name the components affected. Earlier releases used independent version lines. Tap is alpha:
0.x minor releases may change the API, and experimental parts may change in any release.

## Unreleased

### Added, changed and fixed

- **Ask Tap** is an experimental Android voice assistant that uses your phone for you. Say **“Hey Tap”** and a
  request while the phone is unlocked, and go on talking, also while it works, until **“Bye Tap”**. Tap works in
  the apps you allow, asks out loud when it needs a decision, and says what it did. A card over the other app shows what it hears, and a bubble what it is doing. Setup covers phone control, ChatGPT sign-in
  and allowed apps; settings has the model, speech recognition and spoken answers.
  You let it control the phone once, in Android's Accessibility settings. That lasts through network changes and restarts and needs
  no debugging. Wireless debugging with the bundled Tap driver is the other way. It thinks **Direct**ly
  with an eligible ChatGPT plan, **Remote** with Codex or Claude on your computer through the new program
  `tap-companion`, or with a **Custom** server that has the OpenAI chat API.
  On the computer, start or stop the backend, check its status and logs, diagnose setup with `doctor`, and
  list, rename or remove paired phones.
  A log page shows why a request failed and can be copied into a report.
  Tap says so when it can't control the phone, such as with phone control off, and when another app has the microphone.
  [Ask Tap](docs/guide/companion.md).

- **Server, SDKs and tap-agent**: `device.data` puts contacts, calendar events, calls and text messages on the device for
  the app under test to find, and detach deletes them. What the device had is never changed. If the test or
  the server crashes, the next attach deletes what was created.
    - `data.contacts`, `data.calendar_events`, `data.calls` and `data.messages` each have `create`, `list`, `update` and `delete`.
      An update keeps the record's id and whatever it does not name.
    - Contacts and calendar events need Android 8, text messages Android 10 and the call log Android 12. No root is needed.
    - Lists show what is on the device, whoever made it. Nothing is called or sent.
    - In `tap-agent`: `create-contact`, `update-contact` and the same for `calendar-event`, `call` and `message`; `list-device-data` and
      `delete-device-data`.
- **Server and SDKs**: `device.shell("getprop ro.build.version.sdk")` runs any `adb shell` command and returns its output and
  exit code, in Kotlin and in Python (also `AsyncDevice`). Tap does not restore what a command changes and keeps
  neither the command nor its output in the history. Tap agent and Studio have no command or tool for it. See
  `docs/guide/shell.md`.
- **Server and SDKs**: tools that need different versions of Tap work on one machine, for example two virtual environments
  with their own `tap-daemon`. Before, the server that started first was the only one, and tools it did not fit were refused.
    - Versions with different API epochs run side by side in one state directory. They share the device locks, so
      a device still has one user at a time.
    - `tap start` of a newer version with the same epoch replaces an older server that no client uses, and keeps its
      options. If it is in use, `tap start` exits 1 and names the clients. It used to print `running` and leave the old server.
    - `tap status`, `tap doctor` and `tap stop` name the servers of other versions; `tap stop --all` stops them too.
    - A client that finds only servers of other versions names them, and a device in use through another server says which process has it.
- **Server** (breaking for scripts that read its files): `daemon.json`, `daemon.log`, the history, saved maps and log settings moved from the state
  directory into `epoch-N/` in it, where N is the API epoch. The first start copies the saved maps, learned apps and log
  settings there; the history stays behind. Stop a 0.5.0 server with `tap stop --all`; until then it keeps running beside the new one.
- **Server**: detaching from a device with auto-rotate off is about one second faster when the driver is kept for the
  next session. A test that did not touch rotation no longer writes the rotation settings back and waits for them to
  settle; they are checked twice instead, and restored as before when they changed.
- **Server, SDKs and tap-agent**: `fast=True` (Kotlin `fast = true`, tap-agent `--fast`, MCP `fast`) on any call that looks at or
  touches the screen leaves out the waits around it. On an Android 14 emulator a tap takes 0.1 s instead of 0.6, or instead
  of 2.4 on a screen that keeps changing; `tap-agent tap` takes 0.4 s instead of 1.4, and six taps in `tap-agent do` 2 s instead of 6.6.
    - Off by default. An input still needs exactly one match that nothing covers, and is never sent twice.
    - The app gets no time to react to the step before: after one that opens a page or slides something in, wait for
      the new screen first, without `fast`. See `docs/guide/waits.md`.
- **Server**: an element of a web page that is scrolled out of its box, such as a row further down a scrolling `<div>`, is no longer found
  until it is scrolled to, as in native lists. Before, it counted as on screen, `scroll_until` stopped at once, and a tap
  on it pressed whatever else the page shows at that place.
- **Server, SDKs, tap-agent and Studio**: snapshots say which elements are part of a web page: `web` on `ElementSnapshot` and `ScreenNode`, in
  Kotlin and Python, a `web` word in `tap-agent snapshot` and a tag in Studio. Whether such an element is checked is not known.
- **Docs**: a guide to web pages in an app, `docs/guide/web-views.md`: which selectors find what in the HTML, and what Tap cannot see there.
- **Server**: a command no longer stalls now and then, for up to a second, while the history is written to disk.
- **Server**: `tap doctor` no longer exits 1 with `port forward … has no session` or `the driver is running with no session`
  when it runs just as the server ends an idle driver (`--driver-idle-timeout-ms`).
- **Server**: detaching no longer quarantines a healthy device whose `adbd` restarted during the session (`adb root`, a network device
  that reconnected). The port forward it could not remove was already gone.
- **Server**: a phone or emulator that gets the serial of one that went away during a session, such as `127.0.0.1:5555`, can be
  attached. It was refused as quarantined until `tap unquarantine`, and after a server crash it could get the old device's
  settings. The same device after a reboot stays quarantined, as before.

## 0.5.0 — 2026-12-27

All components use 0.5.0. Install the server and clients from this release together: the
`tap.v1` API compatibility epoch is now 4, so 0.5.0 clients refuse a 0.4.0 server and 0.4.0
clients refuse a 0.5.0 one, with an error that says so. Tap agent, Studio, watcher, explorer and
Tap test require `tap-e2e>=0.5.0`. The internal device protocol is unchanged (5.3, also negotiating
5.2 and 5.1). Downloads are published only after main CI and the release pipeline succeed.

### Breaking

Compared with 0.4.0:

- **Server API**: `StopRecording` streams the recording, as `StopRecordingStream` did, which is gone. The old
  `StopRecording` answered in one message and lost a recording over 16 MiB. The SDKs already used the stream. API epoch 4: upgrade the server
  and every client together.
- **Server, SDKs and tap-agent**: `device.logs.mark(name)` returns the marker (`LogMarker`: name, cursor, log, time)
  instead of its cursor. `logs.read(since=marker)` and `history.read(since_marker=marker)` (Kotlin `LogStart.From`,
  `HistoryBound.Entry`) start at exactly that one, also after detach and when its name has a secret in it.
  A name that no marker was given is an error, also when it looks the same as another one once both are redacted: a check
  could read the wrong lines and pass. `tap-agent history mark` with a secret in the name failed after it had written the
  marker, and left the other devices without one. `history redact` also hides the names of earlier markers in the agent's own history.
- **tap-agent**: the MCP tool `capture_clean` refuses `null` for `device`, `name` and `older_than`. It meant "every
  one", so a caller whose serial was missing deleted the captures of every device.
- **Server, Python SDK and tap-agent**: the Wi-Fi calls return objects instead of the text Android prints.
  `wifi_access_points()` and `saved_wifi_networks()` replace `list_wifi_networks(saved=)`, `scan_wifi(wait=True)` returns access points,
  and `connect_wifi` takes a `WifiSecurity` instead of a word. `tap-agent wifi list` has one line for each network, or `--json`.
- **Driver** (changes results): `exists` and the waits for visible and gone now honour `at(n)`: they ask for that match, as
  `tap` does. `count` still counts all matches.
- **Driver** (changes results): opening a notification by a button title that two of its buttons have fails with
  `AMBIGUOUS` before anything is sent. It pressed the first one.
- **Python and Kotlin SDKs**: the second positional argument of an element's `type_text` / `typeText` is now the
  timeout, as everywhere else; in Python `await_focus` is keyword-only. New: `focus_timeout` / `focusTimeout`.
- **Driver, Python and Kotlin SDKs**: waiting for `one()` refuses an element picked with `first()` or `at(n)`. The
  wait ignored the pick, so with one row on the screen `row.at(2)` passed and the element it returned was not there. Use `visible()`.
- **Python SDK**: `tap_e2e.bounds` is now `tap_watcher.bounds_capture`, next to the `tap-record-bounds`
  command that uses it.
- **tap-agent**: MCP tools have the names of the CLI commands: `key`, `type`, `wait`, `map`, `mic`, `listen`, `push`,
  `pull`, `media`, `panel`, `action`, `progress`, `location` and `activity` replace `press_key`, `type_text`, `wait_for`,
  `app_map`, `inject_microphone`, `listen_audio`, `push_file`, `pull_file`, `add_media`, `open_panel`,
  `accessibility_action`, `set_progress`, `set_location` and `foreground_activity`. Durations end in `_seconds`,
  an app is always `package`, and a file on this machine `local_path`. Tools marked read-only
  no longer mark a crash as seen: they name it, and the next step reports it.
- **tap-agent**: the CLI and the MCP server are now built from one definition of each command, and the differences
  nobody meant are gone:
    - MCP `panel` takes `quick-settings`, as the CLI does, instead of `quick_settings`. `permission` lists its choices.
      Whole numbers must be sent as whole numbers everywhere.
    - The MCP `screenshot` tool names an app death it finds; `analyze`, which needs no device, no longer reports one.
    - CLI: `watch --until-first` reports app deaths like other commands (exit code 4). `history` takes only one starting point and
      checks `--priority` at once. `emulator-camera` with a file it cannot read is a usage error (exit code 2).
    - CLI: `attach --evidence-image` exists next to `--no-evidence-image`. `--help` shows the range and default of every number.
- **tap-agent**: each project has a session of its own (`agent-<folder>-<hash>`) instead of one named `agent` for all.
  Agents of two projects shared that one, and could press buttons in each other's app without a word. `attach` prints the name, and
  says when the device was attached already and last used. `--session` and `TAP_AGENT_SESSION` work as before.
- **tap-agent**: `tap-agent mcp` lists the 23 everyday tools instead of 95, which took about 30,000 tokens of the model's
  context. Two new ones reach the rest: `more_tools` lists and describes them, `use_tool` runs one. `--tools all` lists every tool as before.
- **tap-agent**: an MCP tool refuses an argument it does not have. A misspelled one was ignored, so `sensitve=true`
  left a password in the history and `capture_clean` with `serial` instead of `device` cleaned every device's captures.
- **Python SDK, JUnit**: `visual-report.zip` and its settings `tap_visual_report` and
  `tap.visualReport` are gone; nothing read the file. In pytest, use `tap_run_file` instead.

### Added, changed and fixed

- **Server**: `tap status`, `tap stop` and the other commands of the native server work right after the computer
  has booted. For the first minutes they said that a healthy server does not answer; 0.4.0 did so too.
- **Tap server as a Python package**: each release now has a `tap-daemon` wheel for Linux x86-64 and one for macOS on
  Apple silicon with the native `tap` in it, so pip can install the server into your virtual environment. The Python
  client finds it by itself (`TAP_BIN`, then this package, then `PATH`). It is not on PyPI: install it from the
  release, next to `tap-e2e`. `tap-e2e[daemon]` names the matching version.
- **Security, server**: a secret could be readable in the logs in three cases, all fixed: at the point where a long text was
  cut short, after the first 256 texts typed with `sensitive`, and in the failure message of a test.
  A quoted secret with a space or one of `& , ; }` in it (`"password": "correct horse"`) was readable from there on.
  Past 4,096 such texts, typing one more now fails before input.
- **Security, server**: names of log markers are redacted like the lines, also in the history. The pytest plugin puts test
  names, with their parameters, in them.
- **Security, server**: the failure message and text of a test no longer show part of a secret where they are cut to their
  limit, or when the test used two devices and one's secret was part of the other's.
- **Security, server**: `device_logs()`, and so `logcat.txt`, `activities.txt` and `windows.txt` of a failure, hide what
  you typed with `sensitive` also on a device attached with `capture_logs=False`, and in the activity and window dumps.
- **Security, server**: logs also hide the value of a longer name that ends in a known one, such as `accessToken` or
  `user_password`, and one redaction rule no longer hides from another what that one needs to see a secret.
- **Security, server**: app learning no longer puts screens of apps your evidence rules leave out into the history,
  and a test saved as a file no longer has screens the history withheld.
- **Security, server**: a saved app map, and its export, no longer keep what was typed into a field where another text
  repeats it: the text inside a Compose field, "No results for …", a toast, or the selector of an action. This is a best
  effort; type a real secret with `sensitive`. Maps that you saved
  earlier keep what they have: delete them and save them again if that matters. Pictures still show what was on the screen.
- **Server**:
    - A command cancelled at the moment it is sent to the device no longer costs the device connection: the server cancels
      it on the device, as it does a moment later, and the next command works.
    - A device-event watch that is cancelled as it starts no longer costs the device connection either.
    - An emulator that was restarted after its server died can be attached again: the controls a session had changed ended
      with the old emulator, but restoring them was tried, and refused, at every attach.
    - A call that takes longer than a held connection's idle timeout, uploads (`install`, `push_file`, `add_media`)
      included, no longer ends that connection. An upload for a device the caller may not use is refused before its bytes are sent.
    - A device that is unplugged, or an emulator that is stopped, within a minute after a clean detach can be attached again.
      The server put it out of service until someone repaired it by hand.
    - A trace query with a huge result no longer takes the server's memory: an analysis returns at most 2,000,000 values
      (rows times columns), and is stopped when it reaches that. An analysis that times out while the trace loads stops at once.
    - An app map can be drawn when an error changed a screen for a moment and another screen came right after it. It failed as
      an internal error, also for a saved map that had such a step.
    - Comparing a saved map with a session that is in it tells what the session did since. It left the second path of the
      same device out, and so said that nothing differs. A comparison can now have two lanes of one device.
    - A save into an app map that fails half-way, or is interrupted, leaves the map as it was. It could keep some of the new
      paths and not others. An export holds only the pictures that the map uses.
    - A viewer that leaves as the shared video or audio starts no longer blocks that device's stream for everyone after it.
    - The driver log and the device log can be read after the driver died.
    - A session closes on time while long ADB work runs, so the device's settings are restored.
    - A crash read again from the log hours later is no longer reported as a new one.
    - A timeout over 120 s for a command says so (`INVALID_ARGUMENT`) instead of failing as an internal error.
    - A system trace or app profile that starts during a detach is stopped, uploads leave no temporary file when they are
      cancelled, a cancelled download closes the file it had just opened, a full screen cache no longer holds up the
      history, and a test saved as a file no longer misses log lines written while the list of apps was read.
- **SDKs, server and tap-agent**: every Tap exception has `outcome` (`CallOutcome`): `NOT_STARTED` when nothing that could
  change the device was sent, `FAILED_AFTER_START`, or `UNKNOWN`. The server now records what each call sent and reports it
  with the failure (`Failure.outcome`). `tap-agent` guessed it from the error code, so it called some calls refused that
  had already changed the device, such as a `clear_data` that timed out after the clear, and a retry could repeat them.
  It is about the whole call: `type_text`, `scroll_until` and `scan` that fail after their first input are never `NOT_STARTED`,
  and a timeout of `await_until`, whose condition is your code, is `UNKNOWN`.
  So is a call whose `adb` on your computer was killed, failed without a word or lost the device half-way.
- **tap-agent**: `history` shows a step on one page only. A step of several calls, such as typing into a field that is tapped
  first, was on every page with one of them, and a saved capture had it twice. Later pages keep to `--step`, `--last` and
  the kept range; they could add other steps.
- **tap-agent**: `history --since-marker` in a project without history says so. It searched the markers of every project.
- **Security, server and tap-agent**: a snapshot no longer shows a password that the label, hint or error of its own field
  repeats, and no selector the server suggests looks for one, also not as the parent of another element.
- **Server, Python and Kotlin SDKs, pytest and JUnit**: `attach_device` takes several serials and attaches the first that is free, or
  the one that comes free first. A test whose devices were all in use waited for one of them, also when another came free.
- **Security, server**: kept logs stay hidden when the server ends, or the disk is full, while a new redaction is applied to
  them. After a restart the parts not yet rewritten could be read with the secret in them.
- **Security, driver**: with `EvidencePolicy(packages=...)` a picture is dropped when the app in front changed while the screen was
  read. It could show the other app.
- **Server**: a history read reports entries that were deleted between kept ones, as when a recording holds what came before them.
  It said so only for entries deleted before the oldest kept one, so a missing crash looked like none.
- **Server**: a comparison of a running session with its saved map leaves out the steps made while it is compared. They could
  show as steps of both.
- **tap-agent**: `map save` no longer switches `record-screens` off and on to read the last screen, which left it off when the
  second call failed. The server reads that screen (`AddToMapRequest.read_screens`), and the answer says when it could not.
- **Python SDK**: an `AsyncMicrophone` that ends, as when the server or the device is lost, cancels the async sources it plays.
  They ran on, and one that waited never ended.
- **Python SDK**: a value that a newer server adds no longer fails the whole answer. Performance events, launch reports and
  `MicrophoneState` say `UNKNOWN`, an audio source `"unknown"`, and a window or content event leaves that change out.
- **Python SDK**: a cancelled read or wait of an `AsyncDevice` no longer refuses every later command until the device is attached
  again. Only a command that can change the device does.
- **Server**: `app("A").install(...)` refuses the APK of another app, and a file whose package it cannot read, before it
  installs anything.
- **Server**: on Android 15, a link no app opens and an activity that does not start give the documented error again
  (`AppLifecycleException`, Python `AppLifecycleError`) instead of a failed ADB command.
- **Driver**: `tap_outside_panel` looks at the control drawn on top of its point. Between overlapping ones with the same drawing
  order it looked at the covered one, and could press the other.
- **Driver**: device events that arrive without a pause no longer hold back the answers to commands and heartbeats.
- **Driver**: `is_reachable` and gestures see what covers an element on another display (Android 11 and later).
  A location permission's accuracy and choice must be in the same dialog.
- **Python and Kotlin SDKs**: `scroll_until` / `scrollUntil` refuses a container picked with `first()` or `at(n)`; it
  could return an element outside it.
- **Python and Kotlin SDKs**: `stop_daemon` (Kotlin `TapDaemonProcess.stop`) waits as long as `tap stop` does. It gave
  up 5 s earlier and failed on a slow, clean stop.
- **Python SDK**: a recording, system trace, app profile or heap dump whose file cannot be written is refused
  before it starts, also when a folder is in its place. It was found out at the end, and could leave the recording
  running on the device.
- **Server**: a recording, live view or listener whose scrcpy server does not start fails with what scrcpy said, at once
  when it exited. It looked like a cancelled call after 5 s.
- **Python SDK**: `stop()` on a microphone playback works while its source has nothing to give, such as an assistant that
  is thinking: the next audio plays and the microphone closes. Both hung until the source gave its next chunk.
  `AsyncMicrophone.play` opens a named pipe once, and off the event loop.
- **Python SDK**: `tap_run_file` saves a test that passed against its strict `xfail` as failed, as pytest reports it. It was
  saved as passed, and with `failed` not at all.
- **Python SDK**: `guard()` and `allow_deaths()` no longer hide the error of their block when the check for app deaths
  fails after it.
- **Python SDK**: an exception whose text cannot be read no longer ends the whole pytest run, and a
  test file whose name is not UTF-8 no longer fails its calls.
- **SDKs**: `AttachedDevice` tells whether learning is allowed on it (`learn`), also while no app is learned.
  `tap-agent attach --no-learn` refuses a device that is already attached with learning on.
- **tap-agent**: a saved goal is found by its exact words. Two goals that differed only in case or spacing shared their steps,
  so one could type the other's value. Goals saved before are worked out again.
- **tap-agent**: `goal` is marked experimental: its options, its output and what it keeps may change in any release.
- **tap-agent**: a saved goal sends a kept input only in the same app and window, on a screen that says exactly what it said
  then, in the same places. It could press a button of another app with the same controls, or confirm a dialog about
  another amount or with two names the other way round.
  Anything else goes back to the model. Goals saved before are worked out again.
- **tap-agent**: a replay (`replay`, `goal`) sends nothing when the screen cannot be read just before an input, when another
  window came to the front, or when the dialog (for `goal`, the screen) says something else by then, also with `--no-settle`.
- **tap-agent**: `capture clean` deletes only folders that belong to the bundle it removes, and with `--device` only that
  device's. It could delete another bundle that had taken the folder's place. Bundles taken before this release stay
  on disk. On MCP it is a tool of its own, `capture_clean`, marked as destructive.
  An empty `--device ""` is refused; it cleaned the captures of every device.
- **tap-agent**: `snapshot --json` no longer shows the text of a password field in the selectors it lists for it.
- **tap-agent**: `do` checks every step's arguments before the first one runs, and an error about a line with
  `--sensitive` never shows the line.
- **tap-agent**: `wait` and `scroll-until` (MCP `wait`, `scroll_until`) now print what changed on the screen when
  they succeed, or the whole new screen, as inputs do, so no `snapshot` is needed after them. `--no-settle`
  (MCP `settle=false`) leaves it out.
- **tap-agent**: the skill `tap-agent skill` prints is a fraction of its old length: the everyday loop
  and its rules, and a list of short reference topics the agent reads with `tap-agent skill TOPIC`. A new
  `tap-agent skill install` writes it to `.claude/skills` (`--user` for every project, `--dir` for another
  agent's folder); run it again to replace a copy you saved. The MCP server's instructions are shorter too.
- **Server:** notifications an app posted right after `cold_launch` could disappear on a busy device, because
  Android delivered the notice of the force-stop late. On Android 14 and later, force-stop, cold launch and
  clear data now wait up to 10 seconds for that notice.
- **tap-agent**: when an input's outcome is unknown, or the daemon does not answer it, the error says that it may
  have reached the device and to look before repeating it. After an ANR it says to stop the app first.
- **tap-agent**: `emulator-start` makes the launch id itself when you give none.
- **Tap test** (`tap-test`, new and experimental): your pytest tests in the browser. Run all, some or one, or
  have a test run again when you save a file. Each step shows the screen before and after it, the line
  of code that made the call, the elements with their selectors, and the device log. A `tap-test.toml` names
  the command that lists and runs the tests of any other framework. A ready-made runner for JUnit and live
  video are not there yet.
- **A test as one file**: **Save as file** in Tap test, or `tap_run_file = failed` in a pytest project, makes one
  HTML file of a run: its steps, the screen before and after each, the elements, the code, the device log and the
  error. It opens in any browser without Tap or a network. Its pictures can show passwords, so look through
  a file before you give it to someone. In the server it is `TestService.SaveTest`.
  For it, the server's history on disk now also keeps the screens of a pytest test's failed steps.
- **Daemon**: `TestService` lets a test runner's plugin say which test each call belongs to, and `Watch`
  reports when a test starts and ends. A logged call also names the source line that made it, when the
  client sends it, and what a read returned.
- **Python SDK**: the pytest plugin reports each test and the lines behind each call. It never fails a
  test over this.
- **Daemon** now keeps clean instrumentation available for up to 60 seconds after
  detach by default. Each attachment still has fresh credentials and a fresh session.
  Use `--driver-idle-timeout-ms 0` to stop instrumentation after every attachment.
- **Driver**: a double tap or a drag on an element of another display no longer touches the main
  display. Every gesture now touches the display its element is on (Android 11 and later), counted taps
  and timed presses included, or fails with `UNSUPPORTED` before any input. A drag between two
  displays is refused the same way.
- **Driver**: waits for an element return sooner on Android 11 and newer, and so does an input right
  after one. A wait no longer needs half a second without accessibility events: it ends when window
  animations are over and the controls stand still. On Android 15 a tap, a wait, back and
  a wait took 10 to 18 % less time with animations on and 34 to 42 % less with them off.
- **Daemon, driver, Kotlin and Python SDKs**: `device.screenshot(format=ImageFormat.JPEG)` takes a
  lossy picture in less time. PNG stays the default. On the wire `ScreenshotResponse.png`
  is now `image`, next to its `format`.
- **Driver** scrolls on the default display no longer wait up to an extra second
  for AndroidX to report the end of a list. Tap still reports movement and edge evidence.
- **Daemon** overlaps APK verification with independent attachment checks and reads
  the initial rotation settings in one ADB call. Reused attachments read the device
  clock alongside the final driver identity check.
- **Watcher**: a new page. **Devices** shows every device at once, each with its live screen, the step it
  runs, how it goes and its last calls; a failure stays marked until you open its device. An opened
  device keeps the others beside it.
- **Watcher**: the screen **before and after every action** is kept as pictures, long after its video left
  the two-minute history. See one action's pair large, with where it touched, or the whole run as
  a **Storyboard**. A failed command shows the picture the driver took.
- **Watcher**: a failed action shows **why it failed** in one place: the error, the screens before and
  after, and the warnings and errors the device logged around it. Replay plays it in place, Clip
  proposes the part around it, and Copy failure puts it all in the clipboard as text.
- **Daemon**: `WatchService.Watch` also reports a call when it starts (`call_started`), so a watcher can
  show what a test is doing now.
- **Daemon, driver, SDKs and tap-agent**: `wait(sel).reachable()` (Kotlin `await(sel).reachable()`) and
  `element.is_reachable()` (`isReachable()`) tell whether a tap would land on a node: one match, with
  nothing covering its centre. A screen behind a dialog or sheet stays `visible()` but is not
  reachable, so a page object can check that its screen is on top. A timeout says what covers the
  node (`OBSCURED`). In tap-agent: `exists --reachable` and `wait --state reachable`. Needs a server
  and driver from this release; an older one rejects the operation.
- Fixed: on Android 12 and newer **the driver** glued the app's name to a toast's text
  ("Saved 1Shop"), so an exact `await_toast("Saved 1")` timed out for most apps. `on_toast` events
  had the same.
- **App usage reads** (daemon, Kotlin and Python SDKs, tap-agent): what an app uses now, on
  `device.android`: `list_wake_locks`, `audio_usage` (players, recorders and focus),
  `list_location_requests`, `list_sensor_listeners` and `list_app_ops` (camelCase in Kotlin). API 29+.
- **Tap explorer** (`tap-explorer`, experimental, new) draws the screens of an app as a map in the
  browser, from any session that kept its step screens: a card per screen, an arrow per action,
  dialogs folded into the screen they open from, and how to reach each one. The **daemon** draws it
  (`AppMapService.GetMap`) from structure, so language, font size and data do not split a screen, and
  calls no model. Screens without resource names (Compose, Flutter) are told apart by the texts around
  their lists, which is less sure. `TAP_SCREENS=com.example.shop` (`tap_screens`, `tap.screens`) keeps
  the screens of a whole pytest or JUnit run. A map can be saved to collect many sessions, devices
  and app versions (`tap-explorer save`), filtered, and corrected: merge, separate, rename or hide a
  screen, with undo; corrections also hold for sessions added later. `export` and `import` move it.
  `tap-explorer run com.example.shop` walks through an app on an emulator, leaves alone what looks like
  deleting, paying, sending or signing out, and lists what it did not open and why.
  `tap-explorer compare` and the page show what changed between two versions: new screens, controls
  that came or went, and screens not reached; as JSON and with an exit code for CI.
  `tap-agent map` (MCP `map`) lets an agent ask a map how to reach a screen and where the device is,
  see what a crawl left alone, and save its own session to it (`FindWay`).
- **App maps that learn** (experimental): switch an app on with `tap learn com.example.shop`
  or "Keep learning…" on the map page, and every session that uses it, a test, an
  agent or a person, adds the screens and ways it saw to the app's saved map by itself (`SetLearning`,
  `ListLearning`). Off by default; `--no-pictures` keeps the
  structure and texts alone. Before each input on a learned app the server reads the screen, which takes
  time (0.31 s at the median on an API 34 emulator; phones are not measured); other apps cost next to
  nothing. A full map drops the oldest repeats, never a screen, way or correction. `attach --no-learn`
  (`learn=False`, `DeviceOptions.learn`) keeps a session out, and `Device.learned_packages` /
  `learnedPackages` tells what is learned from a device.
- **Daemon**: `EvidencePolicy.packages` no longer reads the screens of other apps to throw them away.
- Fixed: in a kept screen, **the daemon** masked a password only where a text equalled the field's. Just after "show
  password", a Compose field can draw the value while it still says dots, and then the value was kept.
- **App maps say what a screen showed** (daemon, tap-explorer, tap-agent): after an action that stayed on the
  screen, the map tells the message, the error or the control that changed, and what led to it: "says
  “Wrong password”, after Tap “Log in” with a value in “Password”". Values are never named. List rows,
  numbers and typed text make no state, and a state never makes a second card. A state can be hidden or
  merged with another one. `tap-explorer compare` lists states that only one version showed after the
  same action, `tap-agent map show SCREEN` lists those of a screen.
- **Daemon, driver and SDKs**: a captured screen has the toasts shown since the one before
  (`evidence.screen.toasts`), so the history of a run tells what a toast said.
- **Daemon and SDKs**: a screen kept in history says which version of the app it shows
  (`evidence.app_version` / `appVersion`).
- **Daemon**: a cold launch starts the app in an emptied task (`am start --activity-clear-task`). When
  another package's activity was on top of the app's task, such as the Settings search page, the app
  was never started and the launch failed after 30 s.
- **Daemon, driver and Python SDK**: `Command.responsive_ui` and `screen_snapshot(responsive=True)`
  send an input or read the screen without first waiting for UiAutomator's idle state, which a screen
  with a running clock never reaches. `screen_snapshot(peek=True)` only looks: refs and the next
  comparison stay as they were. Off by default.
- **tap-agent** shows what an action did in about half the time, and says when nothing changed or the
  page is still loading. It looks for 2.5 s before it says that nothing changed. A page, dialog or
  menu that replaced the screen is printed whole. CLI inputs now print the screen by default, as the
  MCP tools did; `--no-settle` returns at once. A step is recorded without waiting for the disk, so a
  power loss can drop the last ones.
- **tap-agent** `do` (CLI and MCP) runs several known steps in one call and prints a line per step and
  the screen they led to. It stops at the first step that fails, changes nothing, finds the app dead or
  meets a permission dialog, and says which steps did not run.
- **tap-agent** saves a task that was worked out once and runs it again in one call: `do --save NAME` keeps
  steps that ran from a cold launch to a final `wait`, and `replay NAME` repeats them (MCP `do(save=…)` and
  `replay`). Routines are JSON files in the project's `tap-routines/`; `attach` lists them. A replay stops
  before an input whose window, target or switch is not as it was, and shows the screen to go on from.
  Values can be changed for each replay, and secrets are never written to the file. Experimental.
- **Daemon and SDKs**: `App.version()` (Kotlin and Python) reads the installed app's version name and code,
  and Python's `ScreenSnapshot.front` says which window is in front, whether it is a dialog or menu over
  another screen, its title, and whether it is still sliding in or out.
- **tap-agent** `goal 'Turn on dark theme' --app com.android.settings` (CLI) does a whole
  task with a model and has the result checked separately. `--harness codex` (the default) uses the
  installed Codex CLI, 0.179 or newer, with its ChatGPT sign-in; `--harness claude` uses the Claude
  Agent SDK (`pip install 'claude-agent-sdk>=0.2.205,<0.3'`) with an API key or a
  cloud provider, or your own claude.ai plan when you set `TAP_GOAL_CLAUDE_LOGIN=1`. Steps that worked
  are kept and run again without a model while the screens say the same.
- **tap-agent** no longer reports or acts on a page that is still sliding in, on a device with animations on:
  Android can report such a page at one place for most of the slide, so it looked still.
- **Fragment stack** (`device.android.fragment_stack(package)`, Kotlin `fragmentStack`, tap-agent
  `fragment-stack`): an app's AndroidX fragments, child fragments and back stack entries, top first,
  with no change to the app (API 29+).

## 0.4.0 — 2026-12-23

All components use 0.4.0. Install the server and clients from this release together: the
`tap.v1` API compatibility epoch is now 3, so 0.4.0 clients refuse a 0.3.0 server and 0.3.0
clients refuse a 0.4.0 one, with an error that says so. Tap agent, Studio and watcher require
`tap-e2e>=0.4.0`. The internal device protocol is unchanged (5.3, also negotiating 5.2 and 5.1).
Downloads are published only after main CI and the release pipeline succeed.

### Breaking

Compared with 0.3.0:

- **API epoch 3.** Upgrade the server and every client together.
- **Daemon and SDKs** drop visual checkpoints (`capture_visual_checkpoints` /
  `captureVisualCheckpoints`, `Command.visual_checkpoint`, `checkpoint_status`): the screens kept
  around inputs and after waits replace them and need no callback. The runners' visual report is built from those
  screens: every input and wait is in it, not only taps, and it holds the newest 100 steps instead of the
  first 40. Its timeline is a new format, `tap-visual/2`. Update clients and server together.
- **Device audio:** `start_recording(audio_source=, max_seconds=)` is now `audio=`,
  `seconds=` (Kotlin `audio: AudioSource?`, `maxDuration`), `stop_recording_with_info` is
  `stop_recording(to=path)`, and tap-agent `media-record --audio-source` is `--audio`. Refusals
  have their own reasons (`UNSUPPORTED_API`, `RECORDING_ACTIVE`, `RECORDING`). On the wire
  `StartRecording` takes the `AudioSource` enum and `max_duration_ms`, and `InjectMicrophone` streams
  its responses.
- **tap-agent `toast` and `notification` take every match mode**, regex included: `--mode
  exact|contains|starts_with|ends_with|regex` and `--ignore-case` (MCP `mode`, `ignore_case`).
  `toast --mode exact` replaces `toast --exact`, and `notification --mode contains` replaces
  `notification --contains`. `toast TEXT` alone still matches part of the text in any case.
- **Kotlin SDK**: `App.launch` and `App.foreground` return `LaunchTiming` instead of `Unit`.

### Added, changed and fixed

- **Daemon, SDKs and Tap Agent** keep the screen as it was when a command or wait failed: the
  structured screen and a picture, read before anything else can run on the device
  (`device.evidence(error)`, tap-agent `evidence ID`). On by default, at no cost to commands that
  succeed; `EvidencePolicy` turns it, or only its picture, off per attachment or block. The pytest
  plugin and the JUnit extension save it with a failed test. Pictures are not redacted.
- **Daemon, SDKs and Tap Agent** can record the screen around every input in the server's history:
  `EvidencePolicy(before_input=True)` at attach, `device.set_evidence_policy(...)` later, tap-agent
  `record-screens on`. `after_input` and `after_wait` add the screen after each input and each wait.
  Each screen names its call and what the input aimed at; equal screens are
  stored once, within the history's limits. `page.save_evidence(dir)` writes them to files.
- **Device audio** no longer has arbitrary limits. Audio into the microphone and audio-only
  recordings run until you stop them, together if you like, and a test can listen live:
    - `device.microphone(preset)` returns once apps hear it; `mic.play(audio)` plays in the
      background, and leaving the block after a failure stops the sound. `start_microphone`,
      `microphone_status` and `stop_microphone` let the server play a file by itself. A pause plays
      silence. It also works on Android 10 to 12 under `adb root`.
    - `device.hear(seconds=5)` and `device.listen_audio()` give what the device plays, or its
      microphone, as PCM at the rate you ask for, with its level and `save()` (Android 11+, needs
      `--scrcpy-server`).
    - `device.record(path, audio="auto")` records a block and saves it however it ends. Up to 4
      named recordings run at once, and a recording with audio reports its level.
    - `device.supports(Capability.X)` answers one capability; the async Python client has
      recordings and `capabilities()`.
    - tap-agent adds `mic start|stop|status`, `listen` and `listen start|stop`.
- **Recordings** with video and audio keep the two together when the device's first frame is late;
  the sound used to lag by that delay.
- **Daemon** captures (recordings, listening, the watcher's video) recover when a slow device
  needed longer to end one; the device used to refuse every later capture until a restart.
- **Python SDK** adds `AsyncTapClient` for concurrent workflows across Android devices,
  with async device leases, UI commands, screenshots, and event streams.
- **Daemon, SDKs, and Tap Agent** add Android Emulator lifecycle, network settings,
  VirtualScene camera fixtures, and hardware simulation controls.
- **Daemon and SDKs** add performance capture (`App.capture_performance` / `capturePerformance`):
  per-frame timings from `gfxinfo framestats`, `meminfo` and `/proc` samples of the app's process
  on the server clock, with nothing added to the app. `launch()`, `foreground()` and
  `cold_launch()` now report Android's launch timing; in Kotlin `App.launch` and `App.foreground`
  return `LaunchTiming` instead of `Unit`.
- **Tap Agent** adds `perf start PACKAGE` / `perf stop` (MCP `perf`): a performance capture
  saved as JSON, with a summary of frame percentiles, memory and CPU.
- **Daemon, SDKs and Tap Agent** record Perfetto system traces on Android 10+
  (`Device.system_trace` / `systemTrace`, tap-agent `trace start|stop`): scheduling, CPU
  frequency, Android's and the app's trace sections and the frame timeline, with Tap's config or
  your own, saved as a `.perfetto-trace` file. Nothing is added to the app. The trace streams
  from the device, so nothing is left there (Android 10 does not let the shell delete files from
  perfetto's trace directory).
- **Daemon, SDKs and Tap Agent** report the `Displayed` and `Fully drawn` launch times Android
  logs (`App.launch_reports` / `launchReports`, `App.await_fully_drawn` / `awaitFullyDrawn`,
  tap-agent `app launch-times`), and a performance capture reports the display refresh rate
  (`display_refresh`).
- **Daemon, SDKs and Tap Agent** dump the Java heap of a debuggable app on Android 10+
  (`App.dump_heap` / `dumpHeap`, tap-agent `heap`), saved as an `.hprof` file.
- **Daemon, SDKs and Tap Agent** add heap profiles to system traces: native allocations sampled
  by heapprofd (Android 10+) and Java heap graphs (Android 11+) of profileable or debuggable apps
  (`native_heap_packages` / `java_heap_packages`, tap-agent `trace start --native-heap
  --java-heap`).
- **Daemon, SDKs and Tap Agent** record CPU profiles of profileable or debuggable apps on Android
  10+: simpleperf call-stack sampling (`cpu_profile` / `cpuProfile`) and ART method traces
  (`method_trace` / `methodTrace`), tap-agent `profile start|stop`.
- **Daemon, SDKs and Tap Agent** analyse saved traces and heap dumps in the server
  (`connection.analysis`, tap-agent `analyze trace|leaks`): app startups, frames, per-class heap
  totals and any PerfettoSQL through Perfetto's Trace Processor (`tap start --trace-processor`),
  and leaks in an Android heap dump through Shark, with original names for minified builds from
  their R8 / ProGuard `mapping.txt`.
- **Daemon, SDKs and Tap Agent** report on simpleperf CPU profiles in the server
  (`connection.analysis.cpu_profile` / `cpuProfile`, tap-agent `analyze profile`): time per
  function and thread and, on request, every call stack, through the Android NDK's simpleperf
  (`tap start --simpleperf`).
- **Daemon and Tap Watcher** show the performance capture a test runs (`WatchPerformance`): lanes
  of frame time, memory and CPU under the scrubber, live and in saved recordings
  (`performance.json`), and the numbers of the selected action.
- **Tap Studio** can measure an app while it replays a recording (the **Measure** box, or
  `tap-studio replay --measure PACKAGE`): frames, late frames, CPU and memory per step.
- **SDKs, Studio and Tap Agent** match text, content descriptions, hints, toasts and
  notifications in any case on request: `ignore_case=True` (Kotlin `ignoreCase = true`,
  tap-agent `text:ignore_case=Sign in`). Matching stays case-sensitive by default.
- **`scroll` and `fling` say whether the content can move further**: `ScrollResult.can_scroll_more`
  (Kotlin `canScrollMore`) is true, false, or unknown when the app does not report it.
  tap-agent prints `more to scroll`, `at the end` or `end unknown`. `fling` now returns once the
  content stops moving, at most 5 seconds later, instead of when the finger lifts.
- **A missing app is named**: when a command or wait finds nothing and the app it names
  (`device.app(pkg)`, `pkg(...)`, `await_visible`, a toast or notification package) is not
  installed, it fails with `AUT_NOT_INSTALLED` as `AppNotInstalledError` (Kotlin
  `AppNotInstalledException`) instead of `NOT_FOUND` or a wait timeout.
- **Tap Studio** replays and exports every recorded key press and wait as it was recorded.
- **Tap Studio** keeps the step order, unsaved edits and undo right while a recording is edited.
- **Tap Watcher** shows what it lost while it was away from the daemon instead of hiding the gap.
- **Tap Watcher** saves a recording even when the page that stopped it closes.
- **Tap Watcher** keeps the open library video when the list refreshes, and opens with a damaged
  link.
- **Tap Studio and Tap Watcher** tabs, actions and the timeline work from the keyboard.
- **SDKs, Tap Agent and Tap Studio** report a device the server could not leave clean on release.
- **Python SDK** stops the server it manages after a failed connect, and shares it between
  `pytest-xdist` workers.
- **Daemon** gives the device back when an attach is cancelled while its log starts.
- **Daemon** starts when part of the kept history is damaged: the damaged part is set aside, not
  deleted.
- **Daemon** releases a connection's devices even when its history is already gone.
- **Daemon** keeps a connection that is used again just as its idle timer fires.
- **Recordings** of a device that was rotated are no longer distorted (they carry no tap rings),
  and long recordings get their rings.
- **Driver** reports a gesture whose finger could not be lifted (`POINTER_RELEASE_FAILED`).
- **Driver** never sends an old mock location after a new one.
- **Driver** does not call a screen stable when its screenshots failed.
- **Driver** says when typing was refused after part of the text was entered.
- **Driver** no longer calls a single match ambiguous when a wait times out.
- **Selectors** find an ancestor however far up the screen's tree it is.
- **SDKs**: `expect_death` / `expectDeath` and `guard` count only a crash of their own device that
  happened in the block, not another device's or an earlier one.
- **Daemon** records a crash whose exception message has several lines or is very long. It was
  missed before, so neither the failing command nor the end-of-test check named it.
- **Daemon** no longer skips a crash logged while a client was listing them.
- **Tap Agent** reports each crash once and with the right step: `detach` and `release` no longer
  drop one, `--expect-death` needs a crash from that step, a device attached again gets its own
  trace file, and a crash check that failed is said instead of printing success.
- **Daemon** keeps a secret out of history when its redaction rule arrives while the entry is being
  stored, and a history withheld after a failed redaction stays withheld.
- **Daemon** starts and keeps recording history when an expired archive holds a file it did not
  write.
- **Daemon** keeps its exclusive hold on a device when the devices are listed or a second attach is
  refused; another process could take the device from a running session before.
- **Python client**: a failed attach in the async client no longer closes the connection and its
  other devices.
- **`tap stop`** no longer forgets a server that is running but does not answer: it says so and
  exits 1.
- **Tap Watcher** shows a device's video again when its page is reloaded, instead of an error.
- **Daemon** keeps an idle session while a recording with a duration runs, so a long `listen --for`
  no longer loses its device.
- **Driver** no longer reports `hide_keyboard` as rejected when its Back key was sent, and reports a
  plain key press that stayed down (`KEY_RELEASE_FAILED`).
- **Tap Agent** `record-screens` no longer changes whether failures have a picture.
  `EvidencePolicy.history_image` (Kotlin `historyImage`) chooses pictures for recorded screens apart
  from those of failures.
- **pytest plugin and JUnit extension** report a device that could not be left clean when a test
  with other roles replaces the devices kept by `tap_device_scope` / `PER_CLASS`.
- **pytest plugin** no longer turns a skipped or xfailed test into an error when its app dies during
  teardown.
- **pytest plugin and JUnit extension** pick a free device before a held or quarantined one for
  every test, and a single-role test moves past a quarantined device.
- **Tap Agent** `screenshot` and `evidence` refuse an output path that already exists instead of
  overwriting it.
- **Tap Agent** `attach` refuses `--evidence`, `--no-evidence-image` or `--idle` when they differ
  from those of the attachment or session it finds, instead of ignoring them.
- tap-agent and its MCP server find a restarted daemon by themselves: the step after the failed one
  connects to the new server.
- **Kotlin SDK**: a microphone call ended by a timeout, a cancellation, `detach`, `abort()` or a
  server failure reports that, and no longer sometimes `the microphone injection was stopped` or
  `CANCELLED` instead.

## 0.3.0 — 2026-11-22

All components use 0.3.0. Install the server and clients from this release together: the
`tap.v1` API compatibility epoch is now 2, so 0.3.0 clients refuse a 0.2.0 server and 0.2.0
clients refuse a 0.3.0 one, with an error that says so. Tap agent, Studio and watcher require
`tap-e2e>=0.3.0`. The internal device protocol is unchanged (5.3, also negotiating 5.2 and 5.1).
Downloads are published only after main CI and the release pipeline succeed.

### Breaking

Compared with 0.2.0:

- **API epoch 2.** Screen snapshot nodes carry `window_kind` (`APPLICATION`, `INPUT_METHOD`,
  `STATUS_BAR`, `NAVIGATION_BAR`, `SYSTEM`, …), decided by the server for every client, instead of
  the raw `window_type` number. Upgrade the server and every client together.
- **tap-agent `log` is now `history`** (`history mark`, `history redact`, `history --logs`), and
  `history keep start|stop|list|clean NAME` (MCP `history_keep`) protects a named range.
- **tap-agent event commands read by default.** `toast` reads retained toasts and `--wait` waits
  (it used to wait unless given `--history`); `notification --wait` replaces `notification
  await`. `toast TEXT` matches part of the text in any case, with `--exact` for the whole text
  (instead of exact by default and `--contains`), and pages with `--after CURSOR` instead of
  `--after-seq N --stream ID`.
- **tap-agent `key 0` .. `key 9` are the digit keys**; a raw key code is `code:N` (a bare
  number used to be a key code, so `key 5` pressed `KEYCODE_CALL`).
- **tap-agent `type [TARGET] TEXT`** takes its target first, as `fill` does, instead of
  `type TEXT --target TARGET`.
- **tap-agent `snapshot --keyboard` / `--system-bars collapse|show|omit`** replace
  `--hide-keyboard` and `--hide-system-chrome`; the keyboard and the bars are now one header
  line each by default.
- **tap-agent `swipe TARGET --finger DIRECTION`** replaces the positional direction.
- **tap-agent `media-record start --for DURATION`** replaces `--max-seconds N`.
- **tap-agent `devices unquarantine SERIAL`** replaces `unquarantine SERIAL`, and `keyboard` and
  `screen` no longer take the `state` word.

### Engine

- tap-agent `toast --after CURSOR` (MCP `after`) replaces `--after-seq N --stream ID`: a read ends
  with `next: --after CURSOR` (JSON `next`), one opaque cursor as `history --after` takes.
- tap-agent names "stop after this long" `--for` everywhere: `media-record start --for 20s`
  replaces `--max` (MCP `duration_seconds` replaces `max_seconds`), as `watch --for`.
  `watch --until-first KIND` takes its one kind (MCP `until_first="toast"`) instead of a flag
  beside a kind list that had to hold exactly one, and `-L` has the long form `--long`.
- tap-agent MCP `condition` takes its names from the CLI's condition table, so the two cannot
  drift; its description now names the soft keyboard with a hardware keyboard.
- tap-agent's settle after an action (`--settle`, MCP's default) stops after 3 s instead of 10 s
  and then says `settle` waits longer, so a screen that keeps moving does not hold every step.
  `app launch`, `cold-launch`, `foreground` and `open-link` take `--settle` and settle by
  default over MCP.
- tap-agent `device-info --json` gives `foreground_activity` as `package_name` and `class_name`
  (null when none is resumed) and a failed read in `foreground_activity_error`, instead of a
  `"pkg/cls"` or `"unavailable: …"` string. Its text keys are hyphenated (`screen-on`,
  `foreground-activity`) and its conditions read as `condition` prints them (`dark-mode off`,
  `density 420 dpi`).
- tap-agent `history keep` says "kept range" throughout (`keeping 'checkout'`, `stopped keeping`,
  `no kept ranges`, the `keeping` state), so it is not mistaken for `media-record`; history JSON
  names the range `kept` instead of `recording`. MCP `history_keep(action, name, long, as_json)`
  is its own tool, and MCP `history` no longer takes `keep`, `name` or `long`.
- tap-agent `toast TEXT` (read and `--wait`) matches part of the toast ignoring case, as
  `watch --text` and `--expect toast:TEXT` do; `--exact` (MCP `exact`) replaces `--contains` and
  asks for the whole text, case included. `toast --timeout` without `--wait` is a usage error
  instead of being ignored.
- tap-agent `--json` (MCP `as_json`) now goes with every read: `condition`, `screen`,
  `keyboard`, `activity`, `clipboard`, `notification` (list and `--wait`), `permission` and
  `action TARGET` lists, `devices`, `sessions` and `history keep list`; with an action or a
  change it is a usage error. `condition` prints one `name value` line per condition instead of
  one comma-joined line.
- Selectors take `editable` (`NodeFlag.FLAG_EDITABLE`, Python `editable()` / `.editable()`, Kotlin
  `editable()`, tap-agent `editable=true`): editable text whatever its class, matched by walking
  the tree because `BySelector` has no such predicate. `ElementSnapshot` reports `editable`.
- Both SDKs carry every Android key code by name, generated from `KeyEvent` by
  `clients/python/scripts/gen_keys.py`: Python `Key` (`Key.VOLUME_UP`, an `IntEnum`) and Kotlin
  `Keys` (`Keys.VOLUME_UP`). Names that would start with a digit keep `KEYCODE_` (`Key.KEYCODE_0`).
  They replace `KEYCODE_HOME`, `KEYCODE_BACK`, `KEYCODE_SLEEP` and `KEYCODE_WAKEUP` (breaking:
  use `Key.HOME`, `Keys.BACK`, …).
- tap-agent `keyboard hide` reported "keyboard shown" right after hiding it, because the keyboard's
  window is still on screen while it animates out; a second hide then sent Back to the app. It now
  reads the state back once the window has gone (up to 2 s), and says so if it stays.
- Screen snapshots report the display they were taken on: `ScreenSnapshotResponse` gains
  `display_width`, `display_height` and `density_dpi` (the dump's `<hierarchy>` writes `width`,
  `height` and `density`), and Python `ScreenSnapshot` has the same fields. With them the server
  classifies every window: `ScreenNode.window_kind` (`WindowKind`, Python `WindowKind`) replaces
  the bare `window_type` number and adds `STATUS_BAR` and `NAVIGATION_BAR` (a SystemUI window along
  one whole display edge, at most 64 dp thick), so every client sees the same bars. tap-agent prints
  the bars as one header line each (`--system-bars` shows them) and leaves them out of `--settle`
  diffs; `--system-bars omit` drops them. The shade,
  quick settings, the volume panel and system dialogs always show.
- A condition for Android's "show the on-screen keyboard with a hardware keyboard", named as
  Android names it: `DeviceService.SetShowImeWithHardKeyboard` sets `show_ime_with_hard_keyboard`
  until detach, and `DeviceInfo.show_ime_with_hard_keyboard` reads it back. Kotlin
  `setShowImeWithHardKeyboard`, Python `set_show_ime_with_hard_keyboard`, tap-agent `condition
  ime-with-hard-keyboard on|off` (also in `condition` and `device-info`). Input methods
  that follow it hide the soft keyboard while a hardware keyboard is connected unless it is on;
  Gboard on an API 34 emulator showed the keyboard either way.
- Key presses can be long, held or counted, with `tap`'s names: `PressKey` gains a `hold` oneof
  (`long_press`, or `duration_ms` 1..30000), `count` and `interval_ms`, which the driver injects in
  real time with the key repeats a held key sends (`FLAG_LONG_PRESS` at the device's long-press
  timeout). The whole sequence must fit in 30 s, a long press counted at 1500 ms, the longest
  long-press timeout Android offers. Kotlin `pressKey(code, count, interval)` /
  `longPressKey(code, duration, count, interval)`, Python `press_key(code, count=, interval=)` /
  `long_press_key(code, duration=, count=, interval=)`, and tap-agent `key NAME --long |
  --duration 2s [--count N] [--interval 300ms]` (MCP `press_key` `long`, `duration`, `count`,
  `interval`).
- tap-agent `capture` also saves `<serial>.snapshot.txt`, the hierarchy as the snapshot outline
  with refs; a failed snapshot is listed like any other part.
- tap-agent `key` accepts every Android key name (`volume-up`, `media-play-pause`, `camera`, …,
  from the SDKs' key table), and `key --list` (MCP
  `press_key(list_keys=true)`) prints them with their codes. `0` .. `9` are the digit keys;
  `code:N` is a raw key code, and any other bare number is refused (`key 5` was Call).
- tap-agent snapshots and `--settle` diffs print a keyboard window as one header line with a
  node count (`keyboard (24 nodes, collapsed)`). `--keyboard` and `--system-bars` each take
  `collapse` (the default), `show` or `omit` (MCP `keyboard`, `system_bars`), in place of
  `--keyboard`/`--hide-keyboard` and `--system-bars`/`--hide-system-chrome`; `--window N` shows
  one window in full.
- tap-agent snapshot lines end in `accepts=` with what the node takes, each word a command
  (`tap`, checkboxes included; `long-tap`; `edit`; `scroll`; `actions`), in every view and in `--settle` diffs; `accepts=scroll` replaces
  the `scrollable` word.
- Screen snapshots decide `interactive` from the node itself: the driver's dump reports
  `editable` and the actions a node offers, and `ScreenNode` carries the `FLAG_EDITABLE` flag,
  `actions` and `custom_actions`. An editable field whose class is not an `EditText`, or a row reachable only
  through accessibility actions, is now interactive; an `EditText` class name alone no longer
  makes a node interactive. Python `ScreenNode` has the same fields.
- tap-agent `capture --name NAME` labels a bundle, `capture list [-L] [--newer-than DURATION |
  --since TIME]` lists them newest first (`--last` / `--from` choose only a new bundle's history),
  `capture show NAME|ID` prints a bundle's files and `capture clean NAME|ID` (`--older-than`,
  `--all`) deletes the files the agent saved; history marks cleaned bundles. `capture` now prints
  the bundle's name or id first.
- tap-agent `capture` also saves the device's history as `history.txt` and `history.json`
  (`tap-history/2`): the session's steps, calls, crashes, ANRs, gaps and device log, all that is
  kept or `--last` / `--from`, so one bundle holds the screen and what led up to it.
- tap-agent `unquarantine SERIAL` is now `devices unquarantine SERIAL`, next to the listing that
  shows quarantined devices. MCP keeps its `unquarantine` tool, so `devices` stays read-only.
- tap-agent MCP action tools settle by default (`settle=true`) and return what changed, so an
  agent rarely needs a `snapshot` after an action; `settle=false` skips it. The CLI keeps
  `--settle` opt-in. Read forms (`keyboard`, `screen`, `notification` with no action) never
  settle.
- tap-agent no longer fails a step whose input was sent when the `--settle` after it fails (for
  example with no focused app): the output reports `! not settled (...)` instead, so the step
  is not mistaken for one that did not run.
- tap-agent `media-record start --for DURATION` (whole seconds, e.g. `20s`) replaces
  `--max-seconds N`, like every other time option.
- tap-agent `device-info` also reports the foreground activity (`foreground_activity` in
  `--json`), so one read shows the whole device state.
- tap-agent `type [TARGET] TEXT` takes its optional target first, as `fill TARGET TEXT` does, in
  place of `--target`; with one argument it types into the focused field.
- tap-agent `record start|stop|list|clean NAME` (MCP `record`) moves under `history keep
  start|stop|list|clean NAME` (MCP `history_keep`), and
  `history --recording NAME` is now `history --kept NAME`, so "recording" means only
  `media-record` video and audio.
- tap-agent event commands read by default and wait with `--wait`: `toast` reads retained toasts
  (was `toast --history`) and `toast --wait` waits (was plain `toast`); `notification` lists and
  `notification --wait` waits (was `notification await`); MCP `await_toast` is now `toast` with
  `wait`. `wait-event KIND [TEXT]` (MCP `wait_event`) is now `watch KIND --until-first [--text
  TEXT]` (MCP `watch` with `until_first`).
- tap-agent `swipe` takes the finger's direction as `--finger up|down|left|right` (MCP `finger`)
  instead of a positional direction, which read like `scroll`'s opposite content direction.
  `scroll`, `swipe` and `fling` print both, e.g. `scrolled down (finger up)`.
- tap-agent `keyboard` and `screen` read with no word and no longer take `state`; `--settle`
  goes only with an action (`keyboard hide`, `screen on|off|unlock`).
- tap-agent reads print text by default and take `--json` (MCP `as_json`) for the complete
  structured form. `inspect` prints the node's snapshot line, package, bounds, state, offered
  actions and range; `elements` one line per match (`--texts`: one quoted value a line);
  `server-info` and `device-info` `name  value` lines; `exists` `yes` / `no`; `app installed` /
  `process` / `granted` / `running` / `locale` a sentence. `snapshot --candidates` is now
  `snapshot --json`, and MCP `capabilities` prints text unless `as_json`. Scripts that parsed
  the old JSON output add `--json`.
- `tap-agent history` replaces the separate `log` command/tool, with repeated device selection,
  log filters, explicit marker/step/action/opaque-cursor bounds and omission-reporting log tails.
  `history mark/redact` control only held attachments and report partial acknowledgements.
  Driver diagnostics move to `tap logs driver --serial SERIAL`. Explicit `capture` creates
  new private bundles and indexes external references in history; historical
  reads never collect fresh device state or embed file contents.
- The server keeps redacted calls, crashes/ANRs, capture gaps and device logs after release and
  restart under one retention policy: one hour / 256 MiB rolling, 1 GiB hard budget, 256 MiB
  free-space reserve (`tap config logging-policy`). `HistoryService` reads them as one timeline
  merged across sources, page by page with an opaque cursor, bounded by time or marker, with
  optional device-log lines and log filters; what cannot be placed in time is reported as typed
  issues. Named recordings belong to a connection, follow devices attached later, keep their
  range past rolling eviction and stop when the connection closes. Python `client.history`
  (`read`, `pages`, `sources`, `start_recording` / `stop_recording` / `recordings` /
  `delete_recording`) returns
  `HistoryPage` artifacts (`tap-history/2`). The Kotlin SDK has no history reader yet.
- `tap-agent history` reads the same pages merged with the agent's own steps: the newest
  first for a window ending now, `--from`/`--until`/`--last` times, marker bounds (this
  session's markers), `--step`, `--recording NAME` and `--after` positions; `--limit` counts
  server entries. `record start|stop|list|clean`
  manages recordings. Crashes/ANRs appear in every mode; `--details` expands stacks. Default
  output is readable stdout text, `--json` selects JSON, `--logs` adds device logs. No
  standalone export, release-time file export, mutation replay or inferred assertions. See
  [history and recordings](docs/agent/export.md).

## 0.2.0

All components use 0.2.0. Install the server and clients from this release together; Tap agent,
Studio and watcher now require `tap-e2e>=0.2.0` for the SDK and protobuf APIs they use. The
API compatibility epoch is unchanged; the internal device protocol is 5.3 (also negotiates
5.2 and 5.1). Downloads are published only after main CI and the release pipeline succeed.

### Engine

- `device.info()` reports dark mode, font scale, density, the device locales and bold text as
  the device has them right after a change or its restore. It read them from the driver's own
  configuration, which Android updates after the change returns, so a read straight after
  `set_system_locales` or after detaching and attaching again could still show the old value
  (an intermittent CI failure). Dark mode, density and the locales now come from the system's
  configuration, the font scale and bold text from their settings. Running apps still receive
  the change on Android's schedule.
- Native builds no longer fail in GraalVM 21.0.2 while compiling the crash-log follower. Its
  blocking read, error handling and cleanup are isolated from suspension; detach still stops
  the child and closes the reader, and crash records and restart backoff are unchanged.

- `device.info()` and attachment metadata no longer wait for accessibility idle just to read
  rotation and the current package. They read the current platform display and a fresh active
  accessibility root; the package is absent when no root/package is available. Explicit waits,
  rotation settling/restoration and selector behavior are unchanged.
- Device logs: the server reads `logcat` for every attached device from the moment it is
  attached and serves it through `DeviceLogService` (`ReadLog`, `MarkLog`, `RedactLog`): the
  app's lines in order with the actions Tap ran (the driver logs each action and wait when it
  starts and finishes) and the markers a test wrote, filtered by package, priority, tag or a
  regular expression, read from a marker, a cursor, the newest N or the newest action, or
  followed live. Secrets are replaced before persistence and on read (auth headers, tokens, sensitive typed text, your
  own patterns). A client that sends a `tap-step` header gets its step id on the actions and
  calls it caused. Python: `device.logs.read(...)` / `follow` / `mark` / `redact`,
  `with tap_e2e.step() as id:`; `tap-agent log`. Each app line names the packages installed
  under its uid; an entry's text leads with the server's time, like `logcat -v threadtime`.
  `read(until=...)` ends a read at a marker. `attach_device(capture_logs=False)` turns the
  capture off. See the [device logs guide](docs/guide/logs.md).

- App crashes and ANRs are recorded as they happen. The server follows the device's crash log
  for the whole attachment and keeps a record of each death (exception, message, process, pid,
  time, stack trace), listed by the new `ListAppDeaths` RPC and carried by the failure it
  explains (`Error.app_death`). A wait that is running when a watched app dies ends at once
  (`AUT_CRASHED` / `AUT_ANR`, detail `CANCELLED`) instead of running to its timeout. An app is
  watched from a call that starts it, as before, and now also from the first command whose
  selector names it, so an app opened from the launcher or a notification counts too. A death a
  client took (`AcknowledgeAppDeaths`) or a failure carried is `handled` and explains nothing
  more. `ListAppDeaths` `settle_ms` waits for a crash the latest input may still cause, and
  `wait_ms` blocks until the next death without keeping an idle held session alive.
- Opt in to clean driver-process reuse with `tap start --driver-idle-timeout-ms 60000`
  (experimental, off by default). Attachments still get fresh generations and credentials,
  restore changes and release the device on detach; idle instrumentation reserves no device.
  Force fresh instrumentation with Python `driver_start="cold"`, Kotlin
  `DeviceOptions(driverStart = DriverStart.COLD)`, or tap-agent's `--driver-start cold` /
  MCP `driver_start="cold"`. `driver_reused` / `driverReused` reports actual reuse when known.
  Awake devices also avoid the redundant wake key, and both installed driver APK digests are
  checked in one ADB call without weakening verification. Warm attachments batch adjacent
  read-only rotation/process probes and avoid external processes for fixed diagnostic markers;
  fresh PID/token checks and per-attach APK byte verification remain mandatory. Rotation cleanup
  also batches readbacks, retaining its full stability interval, restore writes and fresh final
  verification. Process reuse requires internal wire protocol 5.2 or newer; 5.1 still works
  without it.
- Native `tap stop` runs the shutdown hooks, restoring active settings and cleaning idle
  driver processes/forwards before exit, like the JVM server.
- Read per-device operation support with `device.capabilities()` in Kotlin/Python,
  `tap-agent capabilities [--json]`, or the read-only MCP `capabilities` tool. The report
  explains API restrictions, missing host scrcpy, network-ADB safety gates and remaining
  prerequisites without changing device state or starting operations.
- A gesture whose touch point is under another control drawn over the target in the same window
  (a floating button, a bottom sheet's row over the scrim a test named) fails as
  `NOT_INTERACTABLE` / `OBSCURED` before any input. It used to press that control and report OK.
  A label or badge on top that takes no touches is still touched through.
- A device quarantined only because a setting it changed did not read back when it was put
  back (another writer changing it again, ADB failing mid-restore) is no longer out of service
  until someone clears it. ListDevices marks it `retry_on_attach`; the next attach, or
  `tap doctor --fix`, writes the settings again and, once they read back, goes ahead. Other
  quarantines (a driver that may still run, an unreaped ADB child, a reboot during a session,
  a corrupt journal) still keep the device out of service. Quarantines for a reboot, a corrupt
  journal or an out-of-range port now carry a reason.
- `tap unquarantine --serial SERIAL` and the `Unquarantine` RPC put a quarantined device back in
  service once someone has checked it, instead of deleting its journal file by hand. They retry
  the cleanup first (stop the driver, remove Tap's forwards, write the saved settings back) and
  report what is still off. `tap doctor` points to it.
- Attach takes `inspect_quarantined`, so a person or an agent can attach a quarantined device to
  look at and fix it (screenshots, snapshots, commands) before deciding to unquarantine it. The
  device stays quarantined for its original reason after detach, also when the server dies
  meanwhile; ListDevices shows it `under_inspection`.
- Writing a private app file or importing a database works on Android 10 and older: the write
  used `mv -T`, which their toybox lacks, so every write failed with `IO_ERROR`.
- Wait until an element satisfies a condition, on the device. `app.wait(sel).until(condition)`
  (Kotlin `await(sel).until(...)`) waits until the one node the selector picks satisfies a
  condition written with the selector builders, for example `enabled() & text("Pay")`,
  `checked(False)` or `text(r"\d+ €", REGEX)`. All parts are checked on that node at the same
  moment, polled by the driver every 50 ms. New top-level builders: `enabled`, `checked`,
  `checkable`, `focused`, `focusable`, `long_clickable` / `longClickable`, `selected`.
  `enabled()`, `disabled()`, `checked()`, `unchecked()`, `focused()`, `text_equals()` and
  `text_contains()` are now shortcuts for `until` and run on the device, instead of a host
  snapshot every 100 ms. Their meaning is unchanged: the selector's `first()` / `at(n)` picks
  the node first, a missing or re-rendering node keeps the wait polling, and several matches
  without a pick fail at once with `AMBIGUOUS`. A timeout now has a `reason`:
  `STATE_NOT_REACHED`, with `last_state` (the node at the end) and `condition_parts` (which
  part held), or `NO_MATCH`. `text_contains("")` is now rejected, as `text("", CONTAINS)` is in
  a selector. Protocol 5.1 adds the `wait_state` operation, `Error.last_state` and
  `Error.condition_holds`.
- A selector that matches nothing says why. `NOT_FOUND` and a `NO_MATCH` wait timeout carry
  `narrowing`: for each part of the selector, how many nodes match it alone and how many match
  everything else. Text-like parts also list up to three values the nearest nodes really have.
  A failed pick reports how many nodes there were. The error message shows the same on its
  following lines, and so does `tap-agent`. It is bounded (at most eight parts, about a second
  on the device) and left out after `snapshot()`. Protocol 5.1 adds `Error.narrowing`.
- Detach no longer quarantines a device over a lost receiver answer. Restoring the locale or
  removing mock-location providers goes through a driver receiver; when the broadcast reached no
  live receiver (`result=0`: the driver process was being killed or replaced), the host now sends
  it again, up to three times, instead of quarantining the device with the test's locale and mock
  providers left in place.
- A driver that fails to start is started once more, and the error says how it failed. An
  instrumentation that exited, or printed no ready marker within 10 s, is retried once on the
  same port; the error then reads "exited after 2.1 s without becoming ready" or "was not ready
  after 10.0 s", with what it printed, instead of an empty "for a reason other than port
  occupancy".
- A session journal written by another Tap engine (a newer release, another build) no longer
  quarantines the device as corrupt. A closed one is read without the fields this engine does
  not know; an open one is refused with "written by another Tap engine (fields …)" and left on
  disk for that engine to recover. `tap doctor` reports it as quarantined and
  `tap unquarantine` keeps a copy and closes it.

- **Tap outside a panel** (`tap_outside_panel`): one tap outside the dialog, popup, menu,
  drawer or bottom sheet that holds the selected node, for testing that an outside touch closes
  it. Drawers and sheets are found by their dismiss action or pane title, other panels by their
  window. Refused before input as `NOT_INTERACTABLE` / `NO_OUTSIDE_POINT` (no panel with room
  around the node) or `TOUCH_REACHES_BELOW` (a panel that passes touches through; opt in with
  `allow_reach_below`).

### Clients and tools

- Python: bulk collection `snapshots()` / `texts()` read exposed matches in one call;
  `tap-agent elements [--texts]` returns the same values without parsing snapshots. Python
  and Kotlin `Element.scan` collect across viewports with explicit time, scroll and item budgets,
  caller-chosen business keys and honest stop reasons. Scroll results report movement/edge
  evidence where available, not a guarantee of complete enumeration. See
  [collections and scanning](docs/guide/gestures.md#read-a-scrollable-collection).
- Python: `temporary_settings(...)` restores block-scoped device settings, supports nesting,
  and reports restoration failures without hiding an error in the block. This helper is
  Python-only; session cleanup remains the fallback. See
  [device conditions](docs/guide/device-conditions.md).
- Python and Tap agent: subscribe to accessibility events (toasts, windows, content, clicks,
  scrolls and edits). Agent actions that support observation accept `--events` / `--expect`
  (MCP `events` / `expect_events`); `watch` and `wait-event` observe between actions. Capture
  is finite and reports stream loss; an observed event is not proof of causality. Toast
  history retains 128 observations, and snapshots/settle deliver unread toasts with explicit
  cursor gaps/resets. See [events](docs/guide/events.md) and
  [agent sessions](docs/agent/session.md).
- Tap agent: snapshots preserve displayed ancestry and labeled groups, and borrow passive
  descendant labels as container context without pretending they are selector text. Package,
  window and system-chrome filters affect presentation, not refs. See
  [reading the screen](docs/agent/session.md).
- pytest: explicit device-matrix execution selects and runs each declared device case
  separately, with capability filters and per-case reports. See
  [the Python SDK](docs/sdk/python.md#device-matrix-execution).
- Daemon: discoverable command help, device/session administration and diagnostics, including
  JSON output and typed exit codes. See [server commands](docs/guide/server.md).
- CI: native compilation and no-device CLI/RPC smokes now run on PRs as well as main,
  with a regression check guarding shared validation-job coverage. Publication remains gated
  separately; matching CI jobs do not guarantee identical thread scheduling.
- Build: pin Studio and watcher to Vite 8.3.3, fixing the six reported development-server
  advisories affecting 8.3.0–8.3.2. A regression check guards both manifests and committed
  resolutions against the vulnerable versions. Production pages remain static assets.
- Release sanity: correct agent event-option scope and uncertain-input/ANR recovery guidance,
  update Studio/watcher installation instructions and fix the unified-release badge. Developer
  test commands run conflicting Python test packages separately.

- Kotlin: `device.logs.read(LogStart, LogFilter)`, `follow(...)` (a `Flow`), `mark(name)` and
  `redact(patterns)` read the device log; `withStep { id -> … }` runs calls as one step and
  `LogFilter(step = id)` reads that step's part of the log.
- `tap-agent` records every session's steps by itself and joins them with the device log.
  `record start|stop` is gone: actions and explicit waits are recorded from the first one until
  `release`, and `export [NAME] [-o FILE]` writes that history (`tap-agent-recording/2`, each
  step with an `id`). `log mark NAME` writes a marker to the device log and the history;
  `export --since NAME --until OTHER` cuts the export between markers, `--logs` adds the device
  log and `--calls` the server's record of each call (the former `history` output), both
  matched to the steps by id. `log` names the session's steps, `log --step N` prints one
  step's part, `log --until NAME` ends a read at a marker and `log --json` returns the entries
  as data. A read from a start returns its first entries and says how many more follow (read on
  with `--after`); `@CURSOR` names one marker exactly; times are the host's. `export --logs`
  takes `log`'s filters, a failed step keeps its Tap error code (`outcome.error`), and a
  history whose session ended without a release is shown and exported as stopped.
  `release --export FILE` saves the history with the log and calls before they end; the
  driver's own logcat lines are hidden unless `--driver-lines`. `history [list|clean]` replaces `record list|clean`; `logs driver` is
  `log driver`, `logs device` is `log evidence`, `logs hierarchy` is dropped (`capture` saves
  the dump). An `unknown` or interrupted step no longer blocks later input, and a full history
  is followed by a new one. MCP: the `record` and `logs` tools are removed.

- Kotlin: app crashes and ANRs as results. `device.appDeaths()` / `app.deaths()` list them,
  `CommandException.appDeath` carries the one that failed a command, `guard { }` throws
  `AppDiedException` for a death inside a block (also one that failed no command),
  `allowDeaths { }` lets them happen, and `expectDeath(kind) { }` requires one. JUnit fails a
  test whose watched app died, in the test or its `@BeforeEach` / `@AfterEach`, with no client
  taking the death (`tap.appDeaths=fail`, the default; `off` or `@AllowAppDeath` to opt out).
  Each `AppDeath` names its device's `serial`; `device.awaitAppDeaths(after, timeout)` waits for
  the next one. See the new "Crashes and ANRs" guide page.
- Python: the same for app crashes and ANRs: `device.app_deaths()` / `app.deaths()`,
  `CommandError.app_death`, `with app.guard():` raising `AppDiedError`, `with
  app.allow_deaths():`, `with app.expect_death(kind) as expected:`,
  `device.await_app_deaths(after, timeout)`. The pytest plugin fails a test whose watched app
  died unhandled, in the test or its fixtures (`tap_app_deaths=fail`, the default; `off` or
  `@pytest.mark.tap_allow_app_death` to opt out).
- Tap agent: every CLI/MCP step ends with the watched app crashes and ANRs no earlier step
  reported (top frames inline, the full trace in a private file); such a step exits 4 (MCP: an
  error result). `--expect-death` (MCP `expect_death`) makes a step require one, `deaths` (CLI
  and MCP) lists the record and `deaths --wait` blocks until the next one (for a background
  notice; it keeps no idle session alive), and each exported step lists the deaths it
  reported (`app_deaths`, without message or trace).
- Kotlin: `TapClient.unquarantine(serial)`, `DeviceOptions(inspectQuarantined = true)`,
  `Device.quarantineReason`, `DeviceEntry.retryOnAttach` / `underInspection`. Python:
  `TapClient.unquarantine(serial)`, `attach_device(serial, inspect_quarantined=True)`,
  `Device.quarantine_reason`, `DeviceEntry.retry_on_attach` / `under_inspection`. Both pick
  retryable quarantined devices last in `availableSerials` / `available_serials`.
- Tap agent: `attach SERIAL --quarantined` and `unquarantine SERIAL` (MCP: `inspect_quarantined`,
  `unquarantine`); `devices` marks quarantines that are retried on attach or under inspection.
- Tap Studio: the device list inspects and unquarantines a quarantined device. Tap watcher
  shows the quarantine reason and, as a tooltip, the `tap unquarantine` command.
- Tap watcher shows the device log. A **Log** tab beside the actions lists the device's `logcat`
  lines with Tap's actions and the test's markers, searchable and filtered by priority; clicking
  an entry shows the screen at that moment, and markers, errors and gaps are dots on the
  scrubber. Recordings and clips save the log of their time as `log.json` (in the ZIP too), and
  the Library player shows it the same way. The server's new read-only `WatchService.WatchLog`
  serves it, and `LogEntry.host_monotonic_ns` places an entry on the video's clock.
- Tap watcher says why a failed action failed. The selected action's details list, under its
  error, the selector parts that ruled every node out (each part alone and without it, with the
  values seen) or, for a state wait that timed out, which parts of the condition held and what
  the node had.
- Tap Studio waits until a typed condition holds. The Wait tab's **Condition** row and the
  step editor take a condition in the selector syntax (`enabled() and text("Pay")`), recorded as
  `CONDITION_UNTIL` with `WaitStep.until` in `tap-recording/2`, replayed and exported as
  `wait(…).until(…)`. Together with the selector it is bounded to 256 nodes, as on the device.
- `tap-agent wait --until CONDITION` (MCP `wait_for` `until`) waits until the target's node
  satisfies a condition in the target grammar, such as `enabled=true,text=Pay` or a JSON
  selector, in one device wait. A ref, `index` / `first` or `pkg` in it is a usage error.
- Tap outside a panel: Kotlin `Element.tapOutsidePanel()`, Python `Element.tap_outside_panel()`
  (returns `OutsideTouch`: where it touched and which panel), Tap agent `tap --outside-panel
  [--allow-reach-below]` (MCP: `outside_panel`, `allow_reach_below`), a Tap Studio "Tap outside
  panel" action (with an opt-in for a panel that lets touches through), and the step's target in
  Tap watcher.

## 0.1.0 — 2026-11-08

**One Tap release.** Server, bundled driver, contracts, Kotlin/JUnit and Python clients,
Tap agent, Tap Studio, Tap watcher and the experimental sync SDK all use 0.1.0. The shared
`v0.1.0` release includes individual artifacts and complete platform bundles. After main CI
passes, one pipeline stages and verifies every download, publishes the packages, then makes
the complete release public. Website links use that same tag; product labels are Tap agent
and Tap watcher, while commands and package names stay unchanged.

Python bindings target server 0.1.0; agent, Studio and watcher require `tap-e2e>=0.1.0`.
The API compatibility epoch is unchanged by this version-only bump. Features and breaking
changes increment the shared minor version during 0.x; fixes increment the patch.

Engine:

- **Restore rotation after instrumentation stops.** Android's UiAutomation teardown can no
  longer overwrite the session's restored auto-rotate and frozen-rotation settings. If driver
  cleanup is uncertain, the device is quarantined and its saved rotation remains journaled.
- **Restore rotation reliably on devices whose SystemUI syncs the rotation lock** (API 33+
  images with per-device-state rotation locks, such as the API 34 emulator). SystemUI's own copy
  of the lock is now saved and restored with it, restoring auto-rotate *on* no longer writes a
  momentary lock that SystemUI could re-apply afterwards, and the restored rotation must hold
  for a second (written again if Android changes it back, for up to five seconds) before
  detach counts it as restored. This intermittently quarantined the device after a rotation test.

tap-agent:

- **Concurrent recording startup.** Two first starts sharing an empty catalog now wait through
  SQLite journal-mode contention instead of failing immediately with “storage unavailable”.
  Only database initialization is retried; no device input is replayed.
- **Named step recordings.** `record start|stop|list|clean` manages durable private recordings of
  actions and explicit waits, with resolved selectors, device identity, sensitive redaction and
  explicit unfinished outcomes. `export [NAME] [-o FILE]` exports them even after release.
  The old raw event export is now `history`; video/audio capture is `media-record`. Capture is
  client-owned, bounded, shared across CLI/MCP processes and never automatically replays input.
  A failed action is `rejected_before_input`, `failed` (its error code proves nothing changed) or
  `unknown` (the input may have happened), and `unknown` blocks further recorded input.
- **MCP annotations.** Tools that write local files (`history`, `export`, `logs`, `screenshot`,
  `capture`, `pull_file`) are no longer marked read-only.
- **Element queries and richer selectors.** CLI/MCP `inspect`, `exists` and `count`, state/text/
  count waits, boolean and text-mode predicates, and bounded JSON selectors for logical and
  relational expressions reuse SDK semantics. No XPath or persistent handles. Command budgets
  reject values above the protocol's 120-second maximum locally; MCP settle exposes its timeout.
- **Practical SDK workflows.** Add installed/process/visibility queries, device properties and
  metadata, per-device detach, bounded scroll-until, gesture distance/budgets, targeted typing
  with a separate focus wait, tree/pixel stability controls, selector candidates, incremental
  event export and private diagnostics. CLI and MCP expose matching parameter surfaces.
- **Explicit recording.** Bounded SDK video/audio capture on an owned device, private verified
  outputs and retained canonical artifacts after custom-copy failure. No implicit lifecycle or
  replay. Synchronization, observed liveness and passive watching remain excluded. A checked API
  registry makes new daemon/SDK APIs and CLI/MCP parameter drift visible in tests.

Tap Studio:

- **Accepted operations own their completion.** Recording replacement, edits, tools, pause,
  attachment and release cannot race an in-flight action. Canceling its browser request keeps
  the operation gate until its result is reconciled; a canceled replay finishes only its accepted
  step. Shutdown drains it before detach. Changing a shared secret invalidates old outcomes.
- **Headless replay and pytest export.** `tap-studio replay` runs a recording with no browser and
  `tap-studio export` (or the export drawer) writes a pytest file on the public client API. Both
  need `tap start`, retry nothing and refuse rather than lose meaning.
- **Per-run results.** Each replay has an identity and bounded step results with known secret values
  scrubbed. Evidence from the device is captured only when asked.
- **Saved recordings, a private library of named flows,** usable with no device or Tap server, with opt-in
  autosave. It stores definitions only, never secret values or results, and refuses to overwrite
  an entry another Studio changed.
- **Parameters.** Named, non-secret test data for the text a step types or expects, kept in the
  recording and resolved before any input.
- **Harder to lose work.** Unsaved step edits and Clear data ask first. Dialogs trap and restore
  focus and stop stealing it when frames arrive, and the screen tree can finish a drag or a scroll
  until by keyboard.
- **Every step value is editable,** with undo, redo and duplicate. These change the recording only,
  never the device, and an old result does not come back for a step that has changed.
- **Checks start from a selector.** Assert and Wait take a typed selector without needing a live
  element, offer absence and zero-count checks, and can add a step without running it. The open
  tooltip and export drawer name the real format.
- **One tab controls a Studio.** Other tabs watch and the server refuses their changes. Take
  control moves it once nothing is running; a closed or reloaded tab passes it on. The page's busy
  state now comes from the server, so it stays locked until a cancelled step has really finished.
- **Secret typing is sensitive.** Type keys now marks named secret values sensitive on both
  direct execution and replay, as Set text already did. The device receives the value but the
  daemon's event history, watcher and event exports omit it; recording exports keep only its name.
- **Gesture and execution controls.** Counted taps, physical hold duration, command/query,
  selector-precondition and typing-focus budgets, and whole-screen/package stability with custom
  quiet periods and signals can be recorded, edited and replayed. Invalid parameters and bounded
  selectors are rejected before input. New recordings use `tap-recording/2` so older readers cannot
  silently discard the added budgets; legacy `/1` files upgrade on open.
- **Explicit tools, not replay steps.** Read app installed/running/process/locale/permission
  state; use the SDK private file and SQLite bundle APIs with confirmation, explicit overwrite
  and the daemon's stopped-UID safeguards; download screenshots, hierarchy, logs, incremental
  raw history and metadata. Browser artifacts are bounded to 1 MiB and never silently truncated.
  No implicit stop/relaunch, data restoration, arbitrary host paths, shell, SQL or mutation retry.

Server, Kotlin/Python clients and tap-agent:

- **Debuggable private app data.** `app.data` probes actual run-as access, lists/reads/writes/
  deletes relative private files, and exports/imports SQLite bundles including committed WAL
  and rollback journals (not SHM). Binary-safe, bounded transfers; no private paths/bytes in
  event records. Requires a stopped app, including secondary/shared-UID processes; stop and
  relaunch explicitly. No root, arbitrary shell, SQL execution or data restore on detach.
  Replacement requires explicit overwrite; interrupted multi-file import can require repair.
  Agent CLI/MCP use owner-only local outputs and never print contents.

Driver, server, clients (additive, protocol 5.1):

- **Counted taps and timed presses.** Kotlin/Python `tap(count=…)`, `tripleTap` /
  `triple_tap`, and `longTap(duration=…)` / `long_tap(duration=…)` send one bounded touch
  sequence at the initially resolved point, without retries. Agent CLI/MCP expose count,
  release-to-press interval, duration and timeout. Unsafe targets or an insufficient remaining
  deadline fail before input. Counted taps and explicit-duration presses require the default
  display; existing single/double/default long press behavior is unchanged.

- **Typed secrets stay out of the event log.** `SetText` and `TypeText` have a `sensitive`
  flag: Kotlin `setText(…, sensitive = true)` / `typeText(…, sensitive = true)`, Python
  `set_text(…, sensitive=True)` / `type_text(…, sensitive=True)`, `tap-agent fill/type
  --sensitive` (MCP `sensitive`). The device gets the text; the server logs the command
  without it (the flag stays), so `Events`, `tap-watcher` (which shows "(hidden)") and
  `tap-agent export` never hold it. Tap Studio sends its recorded secrets this way. They used
  to be logged verbatim, passwords included.
- **A node re-rendered before input is `STALE_BEFORE_INPUT`.** When the matched node goes stale
  between the lookup and the input (a list re-binding, a re-laid-out form), the command fails
  with the new `STALE_BEFORE_INPUT` code: nothing was sent and it is retryable. It used to be
  `INTERNAL`. Staleness after input started is `STALE_DURING_COMMAND` / `TARGET_GONE`. Kotlin
  and Python property waits (`enabled()`, `checked()`, …) keep polling through it; `tap-agent`
  says to run the command again.
- **Taps touch the point that was checked.** `tap` and `long_tap` inject the touch at the
  visible centre the occlusion check used instead of letting `UiObject2` read the node again
  after the mutation gate (a node on a secondary display still uses `UiObject2`). Tap, long
  tap, double tap and drag inject finger events without waiting for the app to handle each one,
  as UiAutomator does, so a busy main thread no longer holds a double tap or drag past its
  deadline.

Clients (Kotlin, Python):

- **Test runs have structured records.** JUnit and pytest write `run.json`, incrementally
  flushed lifecycle `events.jsonl`, and an artifact manifest with identities, sizes, SHA-256
  and collection errors. Automatic evidence lives under a unique run/test/attempt/device/
  generation path, so parameterized tests, retries and concurrent workers cannot overwrite
  each other. `TAP_REPORT=off` opts out; `TAP_CAPTURE=off` disables evidence but keeps outcomes.
  Reporting errors never replace the test failure. Individual command payloads and HTML
  reports are not part of this first format.

- **An incompatible newer server is refused too.** Connect (and Python resume) requires the
  server's explicit API compatibility epoch to match the client's generated bindings before
  applying the minimum engine-version check. A missing epoch is refused: upgrade an older
  daemon together with the client. Ordinary compatible releases keep the same epoch.

- **An older server is refused at connect.** The first `connect` of a client (and Python
  `resume`) compares the server's `Info().daemon_version` with the engine the client's stubs
  come from (Kotlin `TAP_API_VERSION` in `tap-api`, Python `tap_e2e._gen.engine_version`) and
  fails with both versions named when the server is older. Such a server used to ignore fields
  it did not know, or fail one call deep in a test with `UNIMPLEMENTED`. A newer server is
  accepted; a version that is not `major.minor.patch` is not checked.

Driver:

- **`first()` and `at(n)` count the same way for every selector.** A selector with a regular
  expression, an `any_of` or a repeated property counted its matches outer node first, while
  every other selector counted a container after the matching nodes inside it (UiAutomator's
  order). On a screen with nested matches the same `at(n)` picked a different node depending on
  how it was written. Both now use UiAutomator's order.

Server, clients (additive):

- **Failure artifacts include the device's own logs.** A new `DeviceLogs` call returns logcat
  (main, system, crash) since the device was attached, the crashes and ANRs since then, and
  `dumpsys activity activities` / `dumpsys window windows` at the time of the call. Kotlin
  `device.deviceLogs()`, Python `device.device_logs()`; `capture()` includes them, so the JUnit
  extension and the pytest plugin save `logcat.txt`, `crashes.txt` (when something crashed),
  `activities.txt` and `windows.txt` next to the screenshot of a failed test. An app crash used
  to leave no trace in the artifacts. One stuck read (a `dumpsys` that hangs) costs only that
  file: each read has its own deadline, shorter than the call's.
- **The device list says what each device is.** `ListDevices` reports each online device's API
  level, manufacturer, model and whether it is an emulator (`DeviceEntry.properties`, read
  once per serial with `getprop`; Kotlin and Python `DeviceEntry.properties`).

JUnit:

- **Roles choose devices by what they are.** `@RequireDevice(role = "receiver", minApi = 30, kind =
  DeviceKind.PHYSICAL)` on a test or class, with `minApi`, `maxApi`, `kind`, `manufacturer` and
  `modelContains`, the same criteria as the pytest marker. A test no device fits is skipped
  before anything is attached, naming the devices it saw.
- **`@BeforeEach`, `@AfterEach` and test templates can use devices.** `tapTest` was bound only
  around a plain `@Test`, so calling it in a `@BeforeEach`, an `@AfterEach`, a `@RepeatedTest` or a
  `@ParameterizedTest` failed with a usage error. An `@AfterEach` also keeps working after a
  failing test. A lifecycle method's failure saves the same artifacts as a test's.
- **A skipped test saves no failure artifacts.** A failed assumption used to capture them.

Python client:

- **pytest roles choose devices by what they are.** The marker takes `DeviceEntry.properties`
  per role: `@pytest.mark.tap_devices("sender", receiver={"min_api": 30, "emulator": False})`,
  with `min_api`, `max_api`, `emulator`, `manufacturer` and `model_contains`. A test no device
  fits is skipped, naming the devices it saw.

Server:

- **A command failing because the app died says so.** When a command fails with `NOT_FOUND`,
  `WAIT_TIMEOUT` or similar and an app started through the attachment has a new crash or ANR in
  Android's event log, the failure becomes `AUT_CRASHED` / `AUT_ANR`, naming the app and the
  exception, with the replaced code as its detail. Code that catches `NOT_FOUND` or a wait timeout
  to handle a missing node now sees these instead after a crash. Passing commands pay nothing.
- **`tap doctor`.** Reports, per device, what a session that is no longer running left behind
  (an unclosed journal, the driver process, Tap's port forwards, unrestored settings) and a
  stale server descriptor; `tap doctor --fix` runs the recovery an attach would run, now.
  Devices a live session holds are skipped, and quarantines are reported, never cleared.
- **Force-stop and clear data finish while a permission dialog is open.** A runtime permission
  dialog the app opened lives in the app's task but belongs to the permission controller, so
  `am force-stop` never removes it. `forceStop`, `clearData` and the stop before a cold launch
  waited for that task to disappear and timed out after ten seconds, every time, until someone
  dismissed the dialog. A task of the app that holds only other packages' activities no longer
  counts as the app running.
- **The driver on a device is checked byte for byte.** Each attachment compares the SHA-256 of
  the driver APKs installed on the device with the server's own and reinstalls them within the
  same attachment when they differ. A different build of the same version (for example an
  emulator snapshot restored with an older driver) used to pass the `versionName` check and run
  silently. The check runs on every attachment under the device lock (falling back to pulling
  the APKs where the device has no `sha256sum`). Bundled APKs are extracted to
  `driver/<version>-<digest of both APKs>/` in the state directory.

Packaging:

- **One-download bundles.** Each release set is also published as `bundle/vX.Y.Z` with one zip
  per platform (linux-x86_64, macos-aarch64, jvm): server, Kotlin artifacts as a local Maven
  repository (no GitHub token), Python wheels, docs, `install.sh` and `INSTALL.md`. The site has
  a Download page for them.
- **The Markdown docs moved into the bundles.** The per-family releases no longer attach
  `tap-docs-<version>.zip` / `.tar.gz`.

Breaking, in every family (protocol 5.0; `.docs/app-and-screen.md`):

- **An attached device names no app.** Kotlin `connection.attachDevice(serial)` /
  `attach(serial) { }`, Python `connection.attach_device(serial)`; `tap.autPackage` /
  `tap_aut` / `TAP_AUT` and `DeviceOptions.syncAuthority` are gone. `device.app(pkg)` takes a
  package.
- **App or screen.** `app.element(…)` / `app.await(…)` (Python `app.wait(…)`) match only that
  app's nodes; `device.screen.element(…)` / `.await(…)` match anywhere. Both search every window.
  `device.element` / `device.await`, `inPackage`, `inAnyWindow`, `rawRes` and `SCOPE_DENIED` are
  gone. App waits moved to `App`: `awaitVisible`, `awaitSettled`, `awaitScreenStable`,
  `awaitAnimationEnd` (snake_case in Python).
- **Resource ids.** `res(name)` matches the id in any package (or a Compose testTag),
  `resId(pkg, name)` exactly that package's; a name containing `:id/` fails with
  `QUALIFIED_RESOURCE_NAME`.
- **Covered elements.** A tap, long tap, swipe or scroll on an element partly under another
  window (keyboard, dialog, shade, overlay), with its touch point underneath, fails with
  `NOT_INTERACTABLE` / `OBSCURED` before any input, instead of touching the covering window.
  An element covered completely is, as before, not found.
- `tap-agent`: `attach <serial>` (no package, `--launch`, `--cold`); `app <action> <package>
  [argument]`; `pkg=` restricts a target to one app, otherwise it matches the whole screen.
  The event log and `tap-recording/1` lose `aut_package`. Tap Studio attaches a device
  alone (`--serial S`, no `--package`; `AttachRequest` / `AttachedDevice` lose `app_package`):
  the package the App menu acts on is entered in that menu, and its code shows `app("pkg").…` or
  `screen.…` per step.

Added:

- **Docs site** (docs, `tap-agent`): every page is also published as Markdown next to its HTML
  (`guide/selectors.md`), with `llms.txt` and `llms-full.txt` for agents; a `tap-agent` command
  reference generated from the CLI and the MCP server; a Tap Studio walkthrough with
  screenshots; a rewritten home page; highlighted `tap-agent` sessions. The site has a tab per
  client (SDKs, `tap-agent`, Tap Studio) beside the Guide, whose pages are split by topic with
  Python examples; the Kotlin SDK page shows each guide page's examples in Kotlin. The old
  guide URLs redirect to their new pages. The Python API reference has a page per class (or
  group of small types), and the types in its signatures link to their entries.
- **Recordings** (daemon, Kotlin and Python clients): `device.startRecording()` /
  `stopRecording()` (`start_recording()` / `stop_recording()`) record the device with scrcpy on
  the daemon host: video (MP4), audio (Opus) or both (Matroska), bounded to 30 s with video and
  60 s audio only, checksummed, and discarded on detach. Audio needs Android 11+. scrcpy is an
  external dependency: `tap start --scrcpy PATH` (or `TAP_SCRCPY`), default `scrcpy` on `PATH`;
  it runs with Tap's own ADB. Guide: `docs/guide/artifacts.md`.
- **tap-watcher** (new family `client-watcher`, experimental; daemon): a read-only browser view
  of every device the server sees: the connection using it, each action it runs, and the
  screen as video, with look-back, a scrubber with action markers and zoom, Before / After
  frames of an action, clips, recordings and a Library. It never attaches or sends commands.
  The daemon's new `WatchService` (`Watch`, `WatchVideo`) serves it; the video needs a scrcpy
  4.1 server JAR (`tap start --scrcpy-server JAR` or `TAP_SCRCPY_SERVER`). In the bundles.
  Docs: `docs/watcher/`.

Device actions (engine, Kotlin and Python clients, `tap-agent`), new in protocol 5.0; the engine
and the clients must be updated together to use them:


- **Rotation**: `setOrientation(PORTRAIT|LANDSCAPE)` (the right geometry on phones and
  tablets), `setDisplayRotation(NATURAL|LEFT|UPSIDE_DOWN|RIGHT)` and `unfreezeRotation()`.
  They fail only when Android refuses the rotation; an app that locks its orientation is for
  the test to observe. Detach restores the device's own auto-rotate settings; a failed restore
  quarantines the device.
- **Screen and lock screen**: `wake()`, `sleep()`, `dismissKeyguard()` (never unlocks a PIN,
  pattern or password: `ACTION_REJECTED` / `KEYGUARD_SECURE`); `DeviceInfo` reports
  `screenOn`, `keyguardLocked`, `keyguardSecure`.
- **App**: `foreground()` returns to the app as the home screen does (its task as it was
  left), `background()` presses Home, `openLink(uri, anyApp = false)` opens a deep link or app
  link in the app and returns the activity Android started (`AppService.Foreground` /
  `OpenLink`).
- **Permission dialogs**: `awaitPermissionPrompt()` returns the choices the runtime-permission
  dialog offers, `choosePermission(choice)` presses one; found by resource id, not by label.
- `device.app(pkg)` refuses Tap's driver packages (`INVALID_ARGUMENT`): force-stopping or
  clearing the driver would end the session.
- **Gestures**: `doubleTap()`, `dragTo(destination)`, `pinchOpen()` / `pinchClose()`,
  `fling(direction)`; like a tap, each fails with `OBSCURED` when another window covers its
  touch point (the centre; a fling's start).
- `tap-agent`: `tap --double`, `fling`, `drag`, `pinch`, `rotate`, `screen`, `permission`, and
  `app foreground|background|open-link` (CLI and MCP).
- **Keyboard**: `keyboardShown()` (`DeviceInfo.keyboardShown`, any IME), `hideKeyboard()`
  (Back only when a keyboard is up), `Element.imeAction()` runs a focused field's action key
  (Search, Go, Send, Done; API 30+, `UNSUPPORTED` below).
- **Clipboard**: `setClipboard(text)`, `clipboard()`; reading does not move focus (on API 31+
  Android shows its "pasted from your clipboard" notice).
- **Toasts**: `device.awaitToast(text?, mode, packageName?)` returns `Toast{text,
  packageName}` seen in the last 3.5 s or arriving before the timeout (`WAIT_TIMEOUT` /
  `NO_TOAST`), from any package unless one is named; `app.awaitToast(text?, mode)` names the
  app's.
- **App**: `launch` / `coldLaunch` take typed intent extras (string, boolean, int, long,
  float; Python `tap_e2e.Long` for 64-bit), `revokePermission(name)` (`AppService.RevokePermission`), and
  `isPermissionGranted(name)` to read it back (`AppService.IsPermissionGranted`).
- `tap-agent`: `submit`, `keyboard`, `clipboard`, `toast [--package]`, `app revoke` (CLI and MCP).
- `DeviceInfo.autoRotate` / `auto_rotate`: whether the sensor turns the display (false while a
  rotation is frozen), so a test can tell what detach restored.
- **Device conditions** for the session: `setAnimations(enabled)` (the three animation
  scales), `setDarkMode(enabled)` (API 29+), `setFontScale(scale)` (0.5..2.0), `setDensity(dpi)`
  (100..1000, `null` = physical); Python `set_animations`, `set_dark_mode`, `set_font_scale`,
  `set_density` (`DeviceService.SetAnimations/SetDarkMode/SetFontScale/SetDensity`). Each change
  is read back, and `DeviceInfo` reports `animationsEnabled`, `darkMode`, `fontScale`,
  `densityDpi`.
- **App languages** (API 33+): `App.setLocales(tags)` / `locales()` (Python `set_locales` /
  `locales`; `AppService.SetLocales/GetLocales`), BCP-47 tags checked and canonicalized by the
  server.
- Rotation, the device conditions and app languages are captured before the session's first
  change, journaled, and restored on detach; when the server died first, the next attach
  restores them (a restore that does not read back quarantines the device; a setting
  Android writes back at its default once deleted, `font_scale` 1.0, counts as restored). New failure
  reasons `UNSUPPORTED_API` (detail `REQUIRES_API_<n>`) and `DEVICE_SETTING`.
- `tap-agent`: `condition [animations|dark-mode|font-scale|density] [value]` and
  `app locale <package> [tags|system]` (CLI and MCP).
- **Network switches** (API 29+): `setNetwork(airplaneMode?, wifi?, mobileData?)` (Python
  `set_network`; `DeviceService.SetNetwork`) turns the real switches on or off, nothing mocked;
  read back, `DeviceInfo.airplaneMode` / `wifiEnabled` / `mobileDataEnabled`. A device reached
  over ADB on the network refuses Wi-Fi off or airplane mode on (`DEVICE_SETTING`).
- **Device languages**: `setSystemLocales(tags)` (Python `set_system_locales`;
  `DeviceService.SetSystemLocales`) sets the device-wide locale list through the Tap driver app,
  read back in `DeviceInfo.systemLocales`.
- **Mock location**: `setLocation(latitude, longitude, accuracyM?, altitudeM?)` (Python
  `set_location`; `DeviceService.SetLocation`, driver command `set_location`): the gps and
  network providers (and fused, API 31+) report the fix, re-sent every second; the driver
  becomes the mock-location app and location is turned on if it was off. Detach removes the
  test providers again (they outlive the driver and its app-op).
- Network, languages and location are restored on detach like the other conditions.
- **Accessibility actions**: `Element.performAction(StandardAction)` and
  `performCustomAction(label)` (Python `perform_action` / `perform_custom_action`) run a node's
  action as a screen reader does; one the node does not offer fails before input
  (`ACTION_REJECTED` / `ACTION_NOT_OFFERED`). `Element.setProgress(value)` (`set_progress`)
  sets a slider in its own units (`OUT_OF_RANGE` outside them). `ElementSnapshot` gains
  `actions`, `customActions` and `range`.
- **Location accuracy**: `choosePermission(choice, accuracy)` picks Precise or Approximate on
  the Android 12+ location dialog; `PermissionPrompt.accuracies` lists what it offers.
- **Files and gallery**: `pushFile(devicePath, bytes | path)`, `pullFile(devicePath[, path])`,
  `addMedia(fileName, bytes)` / `addMedia(path)` (Python `push_file`, `pull_file`, `add_media`;
  `DeviceService.PushFile/PullFile/AddMedia`, streamed, at most 512 MiB). Tap never overwrites a
  device file it did not create, reads every write back, and removes what it created on detach;
  media goes to `Pictures/Tap` or `Movies/Tap` and is indexed by the media scanner. New failure
  reason `DEVICE_FILE`.
- `tap-agent`: `condition airplane-mode|wifi|mobile-data|locale`, `location`, `action`,
  `progress`, `permission --accuracy`, `push`, `pull`, `media` (CLI and MCP: `set_location`,
  `accessibility_action`, `set_progress`, `push_file`, `pull_file`, `add_media`).
- **Notifications as data**: `awaitNotification`, `notifications()`, `openNotification(…,
  action?)` and `dismissNotification` (Python `await_notification`, `notifications`,
  `open_notification`, `dismiss_notification`; `App.awaitNotification` for one app's; driver
  commands `await_notification`, `list_notifications`, `open_notification`,
  `dismiss_notification`) read the notifications through a notification listener in the Tap
  driver app, which gets notification access for the session and loses it on detach. Open and
  dismiss act on exactly one match; an ongoing notification is not dismissed (`NOT_CLEARABLE`).
  New `Notification` model and wait reason `NO_NOTIFICATION`.
- **Stay awake and accessibility display**: `setStayAwake(enabled)` and
  `setAccessibilityDisplay(highContrastText?, colorInversion?, boldText?)` (bold text API 31+;
  Python `set_stay_awake`, `set_accessibility_display`; `DeviceService.SetStayAwake`,
  `SetAccessibilityDisplay`), restored on detach; `DeviceInfo` reports `stayAwake`,
  `highContrastText`, `colorInversion`, `boldText`.
- `foregroundActivity()` (Python `foreground_activity()`; `DeviceService.GetForegroundActivity`):
  the resumed activity on top, or null.
- Fixed: a setting the device reported absent after a change or a restore was taken as read
  back; it is now a `DEVICE_SETTING` failure.
- `tap-agent`: `notification [list|await|open|dismiss]`, `activity`, `condition
  stay-awake|high-contrast-text|color-inversion|bold-text` (CLI and MCP: `notification`,
  `foreground_activity`).
- **Breaking** (Kotlin, Python positional): `DeviceInfo` gains `keyboardShown`, `autoRotate`,
  `animationsEnabled`, `darkMode`, `fontScale`, `densityDpi`, `airplaneMode`, `wifiEnabled` and
  `mobileDataEnabled` constructor parameters (and `systemLocales`, defaulted).
- **Breaking** (Kotlin, Python): `DeviceInfo.displayRotation` / `display_rotation` is now a
  `DisplayRotation` instead of an int (the wire field is unchanged); `DeviceInfo.orientation`
  derives portrait or landscape from the size.
- Tap Studio records every device action: on an element, double tap, drag to, pinch, fling,
  submit (IME action), its accessibility and custom actions and a range's value; in the App tab,
  foreground, background, open link, revoke, the app's languages and launch extras; and a new
  **Device** tab (key 5) that reads the device back and records rotation, wake/sleep/unlock, the
  keyboard and clipboard, the permission dialog, notifications and toasts, the conditions and a
  mock location, and device assertions (foreground activity, keyboard, clipboard).
  `tap-recording/1` gains the `device_wait`, `device` and `device_assertion` steps; the studio
  API gains `DescribeElement`, `GetDeviceStatus` and `ListNotifications`.
- **Field state in screen snapshots** (driver, server, Python client, protocol additive):
  `ScreenNode` gains `showing_hint`, `content_invalid` and `error` (the text a
  `TextView.setError` put on the node), so a snapshot tells an empty field from one holding its
  hint's text and shows validation errors. The driver writes the hierarchy dump itself (the same
  XML as UiAutomator's, plus these attributes); it stays diagnostic only. Tap Studio forwards
  the fields to the page. `tap-agent` prints `empty` / `hint=`, `invalid` and `error=`; its diff
  includes current validation errors even on nodes whose refs are unchanged.
- The event log's `set_location` call records the `accuracy_m` and `altitude_m` it gave.
- `tap-agent`: `app launch|cold-launch --extra KEY[:TYPE]=VALUE` (MCP `extras`) and
  `location --altitude` (MCP `altitude_m`).

Fixed:

- Server: `forceStop` and `clearData` return only once the app's task is gone too, not just its
  process and activities. Android removes the emptied task about a second later and kills the
  app's running process with it: a launch right after `clearData` lost its new process and
  waited ~40 s for Android to start the app again (the launch timed out).
- Server: `clearData` force-stops the app before `pm clear`. On API 34, clearing a running app
  left a kill of its processes pending for up to a second after its task was gone, which still
  took the process of a launch right after `clearData`.
- Server: detach turns bold text off when the session set it on a device that had no
  `font_weight_adjustment` setting; deleting the setting alone left text bold until a reboot.
- Server: `addMedia` indexes the file on API 30+ (the scan went to the internal volume and
  failed, so apps' gallery queries could miss it) and checks it is in the images or video
  collection.

## 0.0.2 — 2026-09-30 (alpha)

`daemon/v0.0.2`, `client-kotlin/v0.0.2`, `client-python/v0.0.2`, `client-agent/v0.0.2`, and the
first `client-studio/v0.0.1`. `tap-agent` and `tap-studio` need `tap-e2e` 0.0.2.

- Licensed under Apache-2.0 (`LICENSE`; the wheels and POMs carry it).
- Every GitHub Release carries the complete documentation as Markdown
  (`tap-docs-<version>.zip` / `.tar.gz`).
- **Tap Studio** (experimental, new family `client-studio`: `tap-studio`): a browser inspector
  and action recorder on a running server. It shows the live screen with its elements. Act,
  Assert and Inspect modes record element steps (taps, text and secrets, scrolls, swipes, keys,
  app calls, checks), never coordinates. Steps can be edited (another selector candidate, or
  one typed in the Kotlin DSL with a live match count), reordered and replayed. Recordings are
  exported and reopened as `tap-recording/1` JSON. Guide: `docs/studio/`.
- **Notifications and quick settings** (engine, Kotlin and Python clients, Tap Studio): the
  `open_system_panel` command (`tap.v1.OpenSystemPanel`) opens the notification shade or quick
  settings with the system's accessibility action. The clients expose it as
  `device.openNotifications()` / `openQuickSettings()` (`open_notifications()` /
  `open_quick_settings()`). Tap Studio records it from the device rail beside the screen, which
  also has Back, Home and Recent apps. `tap-agent` has `panel notifications|quick-settings`
  (MCP `open_panel`) and the `recents` key.
- **Selector candidates** (engine, Python client): `ScreenSnapshot(selector_candidates=true)`
  gives each node every selector that matched only it, best first
  (`device.screen_snapshot(selector_candidates=True)`), for inspectors such as Tap Studio.
- **Fix** (engine): `forceStop` and `clearData` (so also `coldLaunch`) now return only once
  Android has destroyed the app's activities, not just its process. On API 34 a launch right
  after `clearData` could otherwise be killed with the old task and hang on its splash screen
  until `am start -W` timed out.

## 0.0.1 — 2026-09-29 (alpha)

First release of the engine (`daemon/v0.0.1`: the `tap` server with the bundled driver, plus
`tap-schema` / `tap-api`), the Kotlin client (`client-kotlin/v0.0.1`: `tap-client`,
`tap-junit5`), the Python client (`client-python/v0.0.1`: `tap-e2e`) and the agent tools
(`client-agent/v0.0.1`: `tap-agent`). `tap-sync-sdk` is not released yet.

- **Server** (`tap start` / `stop` / `status`, JVM or native binary for Linux x86-64 and macOS
  arm64): one per machine, loopback gRPC with a bearer token, per-device locks shared across
  processes, driver install and session lifecycle, app lifecycle (install, launch, cold launch,
  force-stop, clear data, grant permission, process identity), failure capture.
- **Driver**: a separate package from the app under test; selectors re-resolved on every
  command with exactly one match required before any input; explicit waits (visible, gone,
  exactly one, app visible, screen stable, animation end); taps, text input, keys, swipes,
  scrolls, screenshots, hierarchy dumps; transport loss after acceptance reported as
  `INDETERMINATE`, never replayed.
- **Kotlin client**: coroutine SDK (`Device`, `App`, `Element`, selector DSL, typed errors
  and models) and the JUnit 5 extension (`@TapTest`, `tapTest { }`, named roles for several
  devices, `DeviceBarrier`, failure artifacts, opt-in per-class device reuse).
- **Python client**: the same API, synchronous, with a pytest plugin (`tap_device`,
  `tap_devices`, failure artifacts, device reuse by scope).
- **Agent tools** (experimental): `tap-agent`, a CLI and MCP server for coding agents — held
  sessions, screen snapshots with refs, `--settle` diffs, and `export` of the session's device
  calls as JSON (`tap-events/1`).
- **Experimental**: app synchronization (`awaitIdle` / `await_idle`, `syncAuthority`; Kotlin
  `@ExperimentalTapApi`) and the agent surface (held connections, `resume`, screen snapshots,
  `resolve_ref`, `event_log`, the `Events` RPC, `tap-events/1`).

Known limits: see `.docs/framework-gaps.md` — no crash/ANR error codes yet, no helper for
runtime permission dialogs, no WebView support, app synchronization only works with apps the
driver can see (the fixture app on Android 11+), and typed text (passwords included) is
recorded verbatim in the event log.
