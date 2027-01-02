# Ask Tap design

Ask Tap is used by voice, on top of other apps. Opening the app shows settings; there is no chat.

Three directions were drawn on 2027-01-01: Quiet, Poster and Tiles. Open
[`ask-tap-design/index.html`](ask-tap-design/index.html) to see all screens of each.

**Quiet was chosen.** It is near-black with thin lines and one white accent, set in Geist, in both system
themes. It covers the least of the app Tap is working in.

Decisions that hold for the code:

- **The card is at the top while Tap listens, asks or answers.** It takes touches then, and nothing is
  sent to an app meanwhile.
- **While Tap works, a bubble near the top shows the step and takes no touches.** The driver refuses a
  tap under a window that takes touches (`OBSCURED`), and Android drops touches that pass through an
  opaque window of another app. So the bubble is as see-through as Android asks for. The design drew a
  label in the status bar here, which was too easy to miss.
- **A conversation lasts from "Hey Tap" to "Bye Tap".** Tap listens while it thinks and acts, and words that
  arrive while the model thinks start that step over, since nothing was done yet. It does not listen while
  it talks: Android's recognizer opens the microphone itself, so Tap's own voice cannot be taken out.
- **One driver runs for the whole conversation,** and is installed when Hey Tap is turned on. Installing it
  took most of a minute on a real phone, and was shown as thinking.
- **The screen is read with the driver's dump, without waiting for idle.** Reading it element by element
  waited for quiet each time and never finished on a screen that keeps moving. Selectors for input are
  still resolved by the driver, one match at a time.
- **The wake word runs in the app.** Android offers the low-power detector only to the chosen assistant and
  for enrolled phrases. The microphone closes while the phone is locked, and silence is not recognized.
- **Tap does not fight for the microphone, it says who won.** Android silences every recording but that of the app on
  the screen, or else of the one that started last (`AudioPolicyService::updateUidStates_l`, Android 16), and reports no
  error. `MicWatch` reads it from `isClientSilenced`. Android's recognizer records in a session of its own, so there it is
  the recording that appeared since and is silent. Only the chosen assistant and accessibility services
  share a microphone: with phone control on, a recording of Ask Tap goes on beside another app’s (`MicWatchDeviceTest`, Android 15).
- **A phone that can't be used ends the conversation at once, out loud.** The driver starts together with the
  conversation, and its failure used to wait for the first action, while the card said “Listening”.
- **Phone control is an accessibility service** (owner's decision, 2027-01). Wireless debugging goes off with every change of
  Wi-Fi, and nothing an app may do by itself gives it back. Of the ways that need no other device, only this one is set up once and
  then lasts through networks, restarts and updates. Accepted in return: some banking apps refuse to run with it, a force stop turns
  it off, and Google Play would not allow it. Wireless debugging stays as the other way and is used only while the service is off.
- **The service runs the driver's own commands.** `device/driver/screen` has them over a small `Screen` interface. The test
  driver implements it with UiAutomation, Ask Tap with the service, and both run them in a `CommandPipeline`.
  What differs is how a stroke reaches the screen: `dispatchGesture` takes a whole stroke, so it has no frame timing of Tap's.
- **It does not set `isAccessibilityTool`.** It isn't one, so what apps mark `accessibilityDataSensitive` stays hidden from it.
- **The card is an accessibility overlay while the service is on,** which needs no permission to show over other apps.
- **USB debugging keeps the helper alive, not Binder.** Android turns Wireless debugging off when the Wi-Fi or its access
  point changes (`AdbDebuggingManager`), and stops `adbd` only when USB debugging is off too (`AdbService.stopAdbd`). Stopping
  `adbd` kills what was started through it. Tried on Android 15: a process started like the helper
  was killed with both off. That it outlives a change of Wi-Fi with USB debugging on follows from the source and is not
  tried on a phone yet. The helper already talks over
  loopback, which needs no Wi-Fi; Binder would change the channel, not who lives.
- **Questions are spoken, and the same answers are shown as buttons** for when talking is not possible.
- **Allowed apps store "all" with its exceptions.** Turning one app off keeps the rest, and apps installed
  later are included.
- **Speech runs through Android, or through the bundled English model.** Sign in with ChatGPT does not cover
  [transcription](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations), and
  the alternatives are billed per request.
- **A provider is one class.** `ModelProvider` has the account, the models and the conversations; the agent
  loop, the tools and the screens know only that. A conversation stays in the provider's own format, because
  services want their own reasoning and signatures sent back.
- **A custom provider is an address and a key,** and speaks chat completions, which most servers have.
  `http` works only within the person's own network. Several calls in one answer count as the first one,
  because not every server can be told to send one.
- **The Provider screen first asks how, then which** (owner's design, 2027-01): Direct, Remote or Custom, then the
  service and its model. One list of everything mixed services with ways to reach them, and showed Claude as not
  available next to a computer that had it. Choices open in the app's own sheet, never in Android's dialog.
- **The computer tells what it has:** every model its programs list, and why a program is off. The lists are read in the
  background and kept, so a new model needs no update and the phone does not wait.
- **The computer's side is a program of its own, `tap-companion`** (`clients/companion`; owner's decision, 2027-01). Its
  users want a phone assistant, not a test tool, so it needs neither `tap-agent` nor the Python client or the server.
  It has its own small Codex and Claude harnesses: those of `goal` end with a goal and its deadline, these stay
  open and wait for a person. It is on the release, but not in the bundles for test projects. The harness runs the model and its tools wait for the phone, so
  the phone asks for each step with a request, as it does with every provider. An action from before the
  person's last words is answered with "not done" and those words.
- **Pairing is an address and a one-time code.** A QR code for the phone's own camera is wanted next, through a web
  link (see `ask-tap-ideas.md`). The computer signs its own certificate. Each side proves the code together with the
  certificate's hash, slowly (PBKDF2), so somebody in between can neither pass as the other nor find the code.
- **The commands of `tap-companion` ask the running one,** over its own connection, with a key in `running.json`
  that only its owner can read. So there is one place that knows the phones, and a file left behind by a killed
  process means nothing. Each phone has a key and a name of its own; removing it also ends its conversation.
- **The computer's log has no words, screens, answers or tool arguments,** unlike the phone's, which shows what was
  heard: a file on a computer is easier to copy along. `doctor` asks no model anything.
- **One started Codex waits for the next conversation,** since it takes seconds to start.
- **Claude and Gemini cannot be signed in to on the phone.** Neither lets another app sign in with a plan:
  [Anthropic](https://code.claude.com/docs/en/legal-and-compliance),
  [Google](https://geminicli.com/docs/resources/tos-privacy/). On the computer, Claude Code runs unmodified with
  its own sign-in, and a plan only when its owner opts in with `--claude-plan`. Google's
  [terms](https://antigravity.google/terms) allow other programs to run its Antigravity CLI, but not as a raw model
  behind another agent loop; it is not built yet. Neither is GitHub Copilot, whose
  [SDK](https://github.com/github/copilot-sdk) is made for other apps and a person's own plan.
- **Possible, not built: Claude Code itself on the phone** (owner's decision, 2027-01: keep the idea, do not build it).
  Tried by hand on an Android 15 x86_64 emulator with the unmodified 2.1.358 `linux-x64-musl` build:
    - It runs from `/data/local/tmp` as the shell user when started through musl's loader
      (`ld-musl-x86_64.so.1 --library-path ./lib ./claude`). Started directly it fails: Android has no such loader.
    - It has no DNS there (no `/etc/resolv.conf`). With `HTTPS_PROXY` set to a proxy on loopback it reached
      Anthropic, which refused a made-up key. `claude auth login --claudeai` printed its link and waited for the code.
    - Ask Tap would download it from Anthropic (about 340 MB), start it through the Wireless debugging shell, run
      the proxy, and serve its tools. Claude Code would do the sign-in and keep the login.
    - Not known: the `linux-arm64-musl` build on a real phone, memory and battery, whether Android lets it live, a
      signed-in conversation. Anthropic does not support Android, and its terms do not address this use.
- **Ask Tap does not send requests to Anthropic on a plan itself.** That means using the login of Claude Code in
  another program, which Anthropic [does not allow](https://code.claude.com/docs/en/legal-and-compliance). Its
  Java SDK would run in the app, but needs an API key, which is billed per use. The Agent SDK is for Python and
  TypeScript and runs Claude Code underneath.


### Companion at login

`tap-companion start` installs a systemd user unit or a launchd LaunchAgent so the companion survives the
terminal's service scope and comes back after a crash or at login. The service runs the foreground server
and keeps only the executable search path and harness configuration directory overrides from the calling
environment. `stop` unloads and removes the service before stopping any foreground server. Without a user
service manager, `start` falls back to a detached process.
