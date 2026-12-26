# Competitor comparison

Dated 2026-12-25. Tap's column is current `main`. What Tap should build next is ranked in
[Framework gaps](framework-gaps.md); this file is the evidence behind it, and the list of
[what others do and Tap leaves out by decision](#done-by-other-tools-but-excluded-by-decision).

Nothing here was tested side by side. Claims about other tools come from their source and docs at
the commits below. Rows marked † were not read again: their claims about other tools come from the
review of 2026-12-19.

## The tools

| Tool | What it is | Platforms | Read at |
|---|---|---|---|
| **Tap** | Host daemon and on-device driver; Kotlin/JUnit and Python/pytest SDKs, `tap-agent`, Studio, watcher, explorer, `tap-test` | Android | `24ad252b` |
| [androidx UiAutomator](https://developer.android.com/training/testing/other-components/ui-automator) | Google's UI testing library, runs inside the instrumentation | Android | 2.4.1, API file of `androidx-main` |
| [openatx/uiautomator2](https://github.com/openatx/uiautomator2) | Python over an agent on the device | Android | `c8b0b0e` |
| [Appium UiAutomator2](https://github.com/appium/appium-uiautomator2-driver) | WebDriver driver with many `mobile:` extensions | Android (other drivers for iOS) | `fbe3590` |
| [Maestro](https://github.com/mobile-dev-inc/Maestro) | YAML flows, Studio, MCP, cloud | Android, iOS, web | `0d41142` |
| [agent-device](https://github.com/callstack/agent-device) | CLI, MCP and Node API for coding agents | Android, iOS, TV, desktop, web | `ff39168` |
| [Mobilerun](https://github.com/droidrun/mobilerun) | Python, CLI and MCP; local and cloud phones; its own agent | Android, iOS | `4b9a333` |
| Mobile Next: [Mobilewright](https://github.com/mobile-next/mobilewright), [mobilecli](https://github.com/mobile-next/mobilecli), [mobile-mcp](https://github.com/mobile-next/mobile-mcp) | Playwright-style tests, the CLI below them, an MCP server | Android, iOS | `75e46e7`, `00be93f`, `2007550` |
| [Android Harness](https://github.com/yang1ming/android-harness) | Python helpers over ADB for agents | Android | `a1091d6` |
| [phonedriver](https://github.com/hridaya423/phonedriver) | MCP server, CLI and SDKs in Rust | Android, iOS | `48d30c8` |
| [mobile-agent-testers](https://github.com/pierridotite/mobile-agent-testers) | Persona agents that test an app in GitHub Actions | Android, iOS | `5d7ccc9` |
| [droidpod](https://github.com/HyunSeob/droidpod) | An app that makes a phone its own MCP server, without a PC | Android | `f4ad2f6` |

## Capabilities

**Have**: built in. **Partial**: built in, with the limit named. **Gap**: missing. **Left out**: excluded by
decision, see the [last table](#done-by-other-tools-but-excluded-by-decision).

### Find a control and act

| Capability | Tap | Who else | Status |
|---|---|---|---|
| Lazy selectors, exactly one match before input † | Resolved on the device; `AMBIGUOUS` / `NOT_FOUND` before any touch | androidx, uiautomator2, Mobilewright, phonedriver (which refuses several matches) | Have |
| Whether a failed input was sent † | `input_outcome` on every error; a lost connection is `INDETERMINATE`, never repeated | agent-device | Have |
| Refuse a covered target | `OBSCURED` for other windows and covers inside the window; `reachable` waits | agent-device, phonedriver | Have |
| Wait for the screen to settle, return what changed † | `--settle` in `tap-agent`, explicit waits in the SDKs | phonedriver, agent-device, Maestro (implicit) | Have |
| Several steps in one call † | `tap-agent run` | phonedriver, droidpod scripts | Have |
| Gestures with several fingers | Pinch only | agent-device (tap, pan, rotate, transform), androidx (`performMultiPointerGesture`) | **Gap** |
| Drag into empty space | An element is needed as the target | agent-device (coordinates) | **Gap** |
| Unicode text | `set_text` takes all text, `type_text` only the key map | agent-device and uiautomator2, through their own keyboard | **Partial** |
| Gestures on another display | From API 30, every element gesture except a tap outside a panel; covers are not checked there | androidx (`displayId`) | Have |

### See the screen

| Capability | Tap | Who else | Status |
|---|---|---|---|
| Snapshot with refs † | `tap-agent snapshot`; a ref names a selector, never another node | agent-device, phonedriver, Android Harness, droidpod | Have |
| Element crop, refs drawn on the picture † | `tap-agent screenshot --crop-on`, `--overlay-refs`; no scale | agent-device, androidx (crop) | Have |
| Web content | What accessibility exposes | Appium, Mobilewright and mobilecli (page API), Maestro (DevTools hierarchy), phonedriver (reads pages) | **Gap** |
| Accessibility checks | — | agent-device `audit`, phonedriver `snapshot --audit`, mobile-agent-testers | **Gap** |

### Sound and voice

| Capability | Tap | Who else | Status |
|---|---|---|---|
| Record the device's sound with video | `start_recording`: playback on Android 13+, output or microphone on 11+. Needs a scrcpy server on the host | Appium `startMediaProjectionRecording` (Android 10+). Silent: agent-device and Maestro on Android (both use `screenrecord`), phonedriver, uiautomator2 | Have, experimental |
| Listen while the test runs | `ListenAudio`: live PCM or Opus; `hear()` in the SDKs, `listen_audio` for agents | Appium `startMediaStream` (AAC track beside the video, Android 10+). agent-device `audio probe` gives loudness only, on emulators of a macOS host. phonedriver had `listen` and removed it | Have, experimental |
| Feed the microphone | `InjectMicrophone`, `PlayMicrophone`: Android 13+, or 10 to 12 with a root ADB shell. Tried only on an API 34 emulator | None found. phonedriver's notes say it was not built | Have, experimental |

No audio feature was found in androidx UiAutomator, Mobilerun, Mobile Next (Android), Android
Harness, mobile-agent-testers or droidpod.

### Evidence

| Capability | Tap | Who else | Status |
|---|---|---|---|
| Screen before and after each input | Step evidence: picture and tree, kept in history on request | Mobilerun `ScreenRecording`, mobile-agent-testers | Have |
| Video with the actions on it | Recordings linked to commands; the watcher shows taps on live and kept video | phonedriver, agent-device, Mobilewright (video in the report) | Have |
| Video attached to a failed test | — | Mobilewright (on failure) | **Gap** |
| Crash or ANR in the action's result † | `AUT_CRASHED` / `AUT_ANR`, waits end early | phonedriver, agent-device (after `open`) | Have |
| Why the app exited before | `ListExitReasons` (Android 11+) | agent-device (after `open`) | Have |
| Device log † | Streamed, with markers, redaction and history | most tools | Have |
| Frames, memory, launch times, traces, heap, CPU profiles | Capture, and analysis on the server | agent-device (frames, memory, heap, CPU, Perfetto), Appium `getPerformanceData`, phonedriver (frames, memory) | Have |
| Failed test as one file; HTML report | One HTML file per pytest test; nothing for a whole run or JUnit | Mobilewright and Maestro (whole run), uiautomator2 extension | **Partial** |
| Mask secrets in pictures | Logs and history only | Mobilerun (opt-in) | Left out |

### Device and environment

| Capability | Tap | Who else | Status |
|---|---|---|---|
| Start and stop emulators | Yes, with readiness | agent-device, Maestro (start), phonedriver | Have |
| Emulator hardware: network speed, camera, fold, sensors, battery, fingerprint, calls, SMS | Yes | Appium, agent-device, phonedriver (part) | Have |
| Language, font scale, density, dark mode, accessibility display | Yes, restored on detach and after a crash | agent-device, phonedriver `env` (emulator), Appium, Maestro (each in part) | Have |
| Time zone | — | agent-device (phones and emulators), phonedriver (emulators) | **Gap** |
| Fixed status bar for pictures | — | phonedriver `env demo=on` | **Gap** |
| Doze, standby, jobs, trim memory, intents, broadcasts | Yes, typed | Appium (`deviceidle`, `sendTrimMemory`, intents), agent-device (broadcast as `push`) | Have |
| See, fake or fail an app's HTTP requests | — | mobilecli `network` (debuggable apps, OkHttp). Read-only: agent-device (parsed from the app log), phonedriver (web pages) | **Gap** |
| Slow network on a real phone | On and off only | None found | **Gap** |
| Notifications: list, open, buttons | Yes; no inline reply | droidpod (with inline reply), Appium (list) | **Partial** |
| Work on a hidden display while a person uses the phone | — | phonedriver (Android 13+) | **Gap** |
| Install split APKs or an `.aab` | One APK | Appium (split), agent-device (`.aab`) | Left out |

### Agent safety

| Capability | Tap | Who else | Status |
|---|---|---|---|
| Keep typed secrets out of logs | `sensitive`, redaction | phonedriver `secret`, agent-device, Mobilerun credentials | Have |
| Limit an agent to some apps | — | phonedriver `PHONEDRIVER_APP_SCOPE`, droidpod (protected apps) | **Gap** |
| Ask a person before a risky tap | — (`tap-explorer run` skips harmful words) | phonedriver (payments and account deletion, on by default), droidpod | **Gap** |
| Let a person pause the agent | — | phonedriver (Volume Down twice), droidpod (Pause) | **Gap** |

### Reuse and explore

| Capability | Tap | Who else | Status |
|---|---|---|---|
| Replay saved steps without a model | `tap-agent do --save` / `replay`; Studio replays recordings | phonedriver, agent-device `.ad`, Mobilerun macros, mobile-agent-testers | Have |
| Turn a recording into test code | Studio exports pytest and Kotlin | Mobilewright `codegen`, Maestro Studio (YAML) | Have |
| Reach a goal given in words | `tap-agent goal` | Mobilerun, mobile-agent-testers | Have |
| Run tests in the browser and see each step | `tap-test`, pytest first | Mobilewright (report after the run) | **Partial** |
| Map of an app's screens from any session | `tap-explorer`: paths per device, touch dots, states, saved maps | mobile-agent-testers (dashboard) | Have |
| Crawl the app without a model | `tap-explorer run`, emulators only | mobile-agent-testers | Have |
| Compare the maps of two app versions | `tap-explorer compare` | mobile-agent-testers (`map_diff.py`), phonedriver `diff-builds` (pictures of a replay) | Have |
| Spread tests over devices | pytest-xdist with the device locks; nothing for JUnit | Maestro, Mobilewright, agent-device (`--shard-split`) | **Partial** |
| Async Python | Yes | Mobilerun, phonedriver | Have |

## What Tap has that the others mostly lack

From an older comparison with agent-device, Maestro and Appium (2026-11-14). It was not repeated for the
other tools.

- Selector and input in one step on the device, so nothing moves in between. No screen dump on the way.
- Request IDs, session generations, a journal and quarantine: an input whose result is unknown is
  never sent again.
- Every device setting Tap changes is read back, and restored on detach or after a crash.
- Several devices in one test, with cancellation and barriers, in JUnit 5 and pytest.
- One typed, public contract (`tap.v1`) used by every client.
- The watcher: a read-only view of what every client does on every device.
- Microphone input for the app under test.

## Lessons still open

- **Maestro, Mobilewright:** one install command and a first test in minutes. Publishing Tap's packages
  removes the token step; a sample in the download would do the rest.
- **agent-device:** a table that says which guarantee each gesture path gives, checked by a test. It would
  have shown Tap's gestures on a second display earlier.
- **phonedriver:** the approval question names the app, the button and the amounts on screen, and asks again
  when they change.
- **Appium:** an app's string resources (`getAppStrings`) for tests in several languages.
- **agent-device:** a clear message when the server is newer than the client.

## Done by other tools but excluded by decision

What a compared tool does and Tap deliberately does not. The list is kept so each decision can be
looked at again. A row is not approval to build it.

| Capability | Who does it | Tap's decision, and where it is recorded | What changing it would mean |
|---|---|---|---|
| Raw shell commands | Appium `mobile: shell` (off until the server allows `adb_shell`), phonedriver `shell` (on; refused with an app scope), uiautomator2 `shell`, androidx `executeShellCommand`, Android Harness | No raw shell call, confirmed 2026-12 (`system-controls.md`). Typed calls quote their arguments, have limits and read back | Off by default and enabled when the server starts. It bypasses redaction, restore and the checks on input |
| Taps at coordinates | Maestro, uiautomator2, Appium, Mobilerun, Android Harness, agent-device, phonedriver | Elements only, one match before input (`CLAUDE.md`, `recorder.md`, `device-actions.md`) | Its own rules for covered points and screen bounds |
| Text or images found in pixels (OCR) | phonedriver, Android Harness, Maestro (`extractTextWithAI` reads, does not tap) | Not in the original scope (the first implementation plan, `android-e2e-framework-implementation-plan.md` in git history) | Still one clear match, and a capability flag |
| XPath and selectors on a screen dump | Appium, uiautomator2 | Dumps are for diagnosis (`upstream-reference-audit.md`) | Slower, and stale by the time of the input |
| Element handles kept across commands, WebDriver | Appium, androidx `UiObject2` | Lazy selectors (`upstream-reference-audit.md`) | Stale handles |
| Watchers that close dialogs by themselves | androidx `watchFor`, uiautomator2 | Nothing acts between commands; permission dialogs have a call (`upstream-reference-audit.md`) | Opt-in, with every action in history |
| Settling after every command | Maestro, phonedriver | Explicit in the SDKs, default only in `tap-agent` (`upstream-reference-audit.md`) | Time on every step; some screens never settle |
| Tapping again when nothing changed | Maestro `retryTapIfNoChange` | A sent input is never repeated (`CLAUDE.md`) | Only safe when the input was surely not sent |
| Tests in YAML or another flow format | Maestro, agent-device `.ad` | Tests are Kotlin or Python (`upstream-reference-audit.md`). `tap-agent replay` runs saved steps, not a language | Another client of `tap.v1` |
| Comparing screenshots with a baseline | Maestro `assertScreenshot`, phonedriver `assert pixels` | Not a visual testing tool (`docs/development/architecture.md`) | A comparator in the client, with the caller's limits |
| AI assertions | Maestro (`assertWithAI`) | No model in the server or SDKs. Only `tap-agent goal` calls one | A client feature, never the only proof of a result |
| Personas, swarms of agents in CI | mobile-agent-testers | The caller's job (decided 2026-12) | A client over the device list and locks |
| Hosted phones | Mobile Next, Mobilerun, Maestro, agent-device (through providers) | Local devices over ADB | Another product |
| Use from another machine, or without a PC | droidpod, phonedriver, agent-device (proxy) | Loopback server with a token (`daemon-startup.md`) | Encrypted, authenticated transport and a threat model |
| iOS | Maestro, Appium, agent-device, Mobilerun, Mobile Next, phonedriver, mobile-agent-testers | Android only (`docs/development/architecture.md`) | A second driver behind the same API |
| Split APKs and `.aab` | Appium, agent-device | Lower priority (decided 2026-12) | A session install, and `bundletool` on the host |
| Masking secrets in pictures | Mobilerun | Lower priority (decided 2026-12). Pictures can be switched off | Masks from the tree, which can miss drawn text |

Also excluded, though no compared tool was found to offer them as a feature: changing the device clock,
firing an app's alarms, and controls that need root (`system-controls.md`). Alarms can be listed, and jobs
can be run.
