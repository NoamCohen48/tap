# Ask Tap for Android

Ask Tap is a phone agent. Give it a task and it can open, read, and interact with the apps
you allow. For example, ask it to find a setting, search in a browser, or open a destination
in Waze.

## Install and connect

Download **ask-tap-android** from the Artifacts section of a successful
[JVM build and unit tests run](https://github.com/NoamCohen48/tap/actions/workflows/ci.yml).
Extract the ZIP and install `ask-tap-debug.apk`. Phone control requires Android 12 or newer.
The APK includes both Tap driver packages.

To build it locally, install Android SDK platforms 36 and 37.

```sh
nice -n 10 ./gradlew --max-workers=2 :host:companion:assembleDebug
adb -s "$SERIAL" install -r host/companion/build/outputs/apk/debug/companion-debug.apk
```

1. Open **Settings → Pair this phone**. The setup guide explains how to enable **Developer
   options** and **Wireless debugging**. Allow notifications when Ask Tap prompts you.
2. In **Wireless debugging**, choose **Pair device with pairing code**. Keep the dialog
   open and reply to the Ask Tap notification with the six-digit code. If discovery fails,
   reply with the pairing port followed by a space and the code.
3. Return to **Settings** and choose **Continue with ChatGPT**. Finish sign-in in your
   browser, then use **App access** to choose which apps Tap can control. **Use all apps**
   includes launchable apps visible to Ask Tap, with its own app and driver packages excluded.
   Ask Tap saves your selection and checks the installed apps when each task starts.

Under **Settings → Phone connection**, **Run Settings check** opens **Network & internet**
and looks for **Airplane mode** while leaving the toggle alone. If Ask Tap cannot discover the
connection port, use **Set connection port** with the port shown on the main **Wireless
debugging** screen. The connection port differs from the port in the pairing dialog.

If Android rejects a driver upgrade because an earlier build used a different key, remove the old
driver and its test package before retrying. Your pairing works while the app data and Android
authorization are intact. To pair again, use **Settings → Phone connection → Pair again**.

## Run a task

Type a request or tap **Speak request**. On supported phones, Android transcribes speech on
the device and fills the request field. Review the text before tapping **Run task**. Dictation
uses the microphone only while Ask Tap is open and listening. Each run sends your request and
screen labels from the allowed apps directly to OpenAI using your eligible ChatGPT plan. You can review plan and credit access in [ChatGPT usage settings](https://chatgpt.com/#settings/usage).
[Open-source ChatGPT sign-in](https://developers.openai.com/siwc/token-sharing-open-source)

Tap saves each authorized account separately using Android Keystore-backed storage. The
official OpenAI Java SDK handles the streamed Responses calls. Ask Tap keeps the task history,
tool results, and action limits on the phone. You can use **Stop** upon returning to Ask Tap.
A gesture that Android already accepted can still complete.

| Tool | What it does |
| --- | --- |
| `list_apps` | List the launchable apps allowed for the task. |
| `open_app` | Open one of those apps by its package name. |
| `read_screen` | Return a bounded list of labels and selectors from the focused app. Editable field values are omitted. |
| `act` | Send one action to an exact text, description, resource ID, or hint selector in the focused app. |

The `act` tool supports tap, double-tap, multi-tap, long-press, timed hold, swipe, scroll,
fling, drag, pinch, text replacement, and the field’s keyboard action. Multi-tap sends a timed
sequence at one resolved point. `set_text` replaces a field’s contents (an empty string
clears it). `submit` runs the focused field’s app-defined action, such as Search or Go.
If a form uses an on-screen button, tap that button instead.

Ask Tap runs these commands through the same Tap driver used by `tap-agent mcp`.
The MCP server itself is a Python client for the host daemon.

Tap requires one match before a gesture. The runner stops if it loses the result of an action
whose effect is uncertain. It does not retry that action. The tool set is the same for every
allowed app, and the model receives no shell tool.

### Hands-free Hey Tap

After pairing and signing in, choose the apps you want to use and tap **Settings → Enable Hey Tap**.
Allow the microphone and notifications. Say **“Hey Tap”** in English, wait for the tone,
then say the request. Tap runs it directly with the app scope you chose when you enabled
listening. The phone needs to be awake and unlocked. You can leave the Ask Tap screen
while listening or while an app is being controlled.

**Stop listening** in the notification or in Ask Tap Settings ends the session and cancels the
current request. Android may let an action that already started finish. Reopen Settings
to enable listening after the app process ends or the phone reboots.

The built-in Vosk recognizer and English model run locally. The microphone audio stays on
the phone. After the wake phrase, the recognized request text goes to the configured model
as it does for a typed task. The APK includes the [Vosk Android library](https://central.sonatype.com/artifact/com.alphacephei/vosk-android/0.3.75)
and [Vosk small US English model](https://alphacephei.com/vosk/models) under Apache 2.0.

## Two ways to control the phone

### 1. Wireless debugging and the Tap driver

Ask Tap uses WADB to pair with the phone and to bootstrap a small shell helper. ADB traffic
uses Android loopback. Ask Tap uses local service discovery only to find the port of an ADB
listener on the same phone. The app retains its pairing key in private storage.

The helper runs separately at Android's shell UID. Its private control channel opens back to
Ask Tap’s ephemeral listener and authenticates with a one-time token. It accepts only fixed
driver lifecycle operations and the Settings check launch. It starts the existing instrumentation
in its own package. The app sends UI commands through Tap's existing authenticated loopback
connection.

Wireless debugging needs to be available to start the helper. The helper and driver use local
connections once started. A phone reboot or the loss of the Ask Tap process ends the helper.
On the next check, Ask Tap starts it again using the saved pairing. Verify this sequence and
the Wi-Fi to mobile-data transition on retail hardware.

### 2. Android AccessibilityService

Evaluate this if the user needs a narrow workflow without the Wireless debugging setup. An explicitly
enabled service can inspect accessible nodes and invoke their actions. A proof of concept would
scope reads and actions to the app currently being automated, find one visible match, perform one
action, and verify the outcome with a fresh read. A standalone probe found **Private DNS** on
the Settings subpage. **Airplane mode** did not appear in that service’s accessible window. Waze and
Chrome must expose the elements needed for their workflows.

This method is a design and test plan. The current APK uses Wireless debugging and the existing driver. For Google Play,
keep automation deterministic and review the declared use before investing in this path.
Google Play restricts using the Accessibility API to autonomously initiate, plan, and execute
actions. [Android AccessibilityService](https://developer.android.com/reference/android/accessibilityservice/AccessibilityService)
[Google Play policy](https://support.google.com/googleplay/android-developer/answer/10964491)

## Test plan

| Area | Test | Pass condition |
| --- | --- | --- |
| Home | Open Ask Tap before pairing | The request composer is available and the setup link opens Settings. |
| Connection | Open **Settings → Pair this phone** | The guide shows the Android steps in order and opens Developer options. |
| Pairing | Pair on a fresh Android 12+ phone from the notification | The code authorizes the phone and the connection port is discovered or can be entered separately. |
| Driver | Run the Settings check from a single Ask Tap install | Ask Tap installs both bundled driver packages. A package-scoped selector taps **Network & internet**, and the app verifies **Airplane mode** and reports success when you return. |
| App scope | Choose **Use all apps**, then open the picker and confirm an individual selection | Settings reflects each choice and keeps the selection after the app restarts. |
| Dictation | Tap **Speak request**, grant microphone access and dictate on a phone with on-device recognition | The transcript appears in the request field for review. Canceling leaves the draft as it was. |
| Hands-free | Enable **Hey Tap**, leave Ask Tap, say the wake phrase and then a request after the tone | Tap hears the request while the phone is unlocked. The stop control releases the microphone and ends the session. |
| Assistant actions | Run `AgentPhoneToolsDeviceTest` with a local Tap driver and the fixture app | Text replacement leaves search pending, the focused field’s keyboard action runs Search, and the fixture receives the two taps of a multi-tap gesture. |
| Repeatability | Repeat from the Settings subpage | The check starts at the Settings home page and passes a second time. |
| Driver failure | Remove a driver APK or keep another Tap driver session active | Ask Tap restores the missing bundled APK before the next check or refuses to interrupt another session. |
| Retail startup | Repeat after reboot with Wireless debugging enabled | The check restarts the helper using the saved pairing. |
| Retail network | Start on Wi-Fi, then leave Wi-Fi and use mobile data | The local Settings check still passes and Waze can resolve a route using mobile data. |
| Accessibility | Enable the service and run a deterministic two-step Settings check | One matching node is activated and a fresh read finds **Private DNS**. |
| Accessibility | Revoke the service mid-run, change the foreground app, or return duplicate matching labels | The workflow stops or reports the ambiguous target before sending another action. |
| Navigation example | Allow Waze and ask Tap to find a destination or plan a stop | Tap uses Waze through the same app controls as other tasks. Verify the resulting route on a phone with Waze. |
