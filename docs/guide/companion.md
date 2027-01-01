# Tap Companion for Android

Tap Companion is an experimental native Kotlin app for running phone workflows on the phone.
It has a home destination shortcut, a browser search for finding a stop, and a Settings check
that exercises the local Tap driver. The prototype stores the home destination in its app data.
Opening Waze previews the destination. You add the stop and start navigation in Waze.

## How to try it

Download **tap-companion-android** from the Artifacts section of a successful
[JVM build and unit tests run](https://github.com/NoamCohen48/tap/actions/workflows/ci.yml).
Open the CI run for the branch you want to try, extract the ZIP, and install
`tap-companion-debug.apk` on Android 11 or newer. Phone control currently requires Android 12 or newer. Both driver APKs are bundled inside it.

You can also build the APK from the checkout with Android SDK platforms 36 and 37 installed.

```sh
nice -n 10 ./gradlew --max-workers=2 :host:companion:assembleDebug
adb -s "$SERIAL" install -r host/companion/build/outputs/apk/debug/companion-debug.apk
```

1. Enable **Developer options** on the phone. In Companion, choose **Pair this phone** and allow
   the pairing notification.
2. In Developer options, turn on **Wireless debugging** and choose **Pair device with pairing
   code**. Keep the Android dialog open and reply to Tap’s notification with the six-digit code.
   If automatic discovery fails, reply with the pairing port and the code separated by a space.
3. Return to Companion and choose **Run Settings check**. Tap installs its bundled driver
   packages as needed and starts its shell helper. If the debugging connection isn’t discovered,
   use **Set connection port** with the port from the main Wireless debugging screen. Android
   uses different ports for pairing and connecting.

The check restarts Settings, opens **Network & internet** by selector, and checks for **Airplane
mode** without changing the toggle. Return to Tap Companion to see the result. Use an
English-language device and close other tools that use Android UI automation before running it.

If Android rejects a driver upgrade because an earlier build was signed with a different key,
remove the old Tap driver and its test package before retrying. Companion preserves your pairing
while its app data and Android’s authorization are intact. If you forget Tap in Android’s
Wireless debugging settings, pair again from Companion.

You can open a saved destination in Waze and run a browser search independently of phone
control. The Waze link opens in the browser when the Waze app is absent.

## Ask Tap

Once phone control is paired, open **Ask Tap**, choose **Continue with ChatGPT**, and
authorize this open-source app in your browser. Return to Companion and choose the apps the task
can use. **Use all apps** includes every app with a launcher entry that Companion can see,
excluding Companion and its driver. The selection applies when you run a task, and Tap checks
the installed apps again at the start of each run.

Type a request or tap **Speak request**. On supported phones, Android transcribes speech on
the device and fills the request field. Review the text before tapping **Run task**. Dictation
uses the microphone only while Ask Tap is open and listening. Each run sends your request and
screen labels from the allowed apps directly to OpenAI. The app uses your eligible ChatGPT plan through OAuth and has no API-key
fallback. You can review plan and credit access in [ChatGPT usage settings](https://chatgpt.com/#settings/usage).
[Open-source ChatGPT sign-in](https://developers.openai.com/siwc/token-sharing-open-source)

Tap saves each authorized account separately using Android Keystore-backed storage. The
official OpenAI Java SDK handles the streamed Responses calls. Companion keeps the task history,
tool results, and action limits on the phone. You can use **Stop** upon returning to Companion.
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

The companion runs these commands through the same Tap driver used by `tap-agent mcp`.
The MCP server itself is a Python client for the host daemon.

Tap requires one match before a gesture. The runner stops if it loses the result of an action
whose effect is uncertain. It does not retry that action. The tool set is the same for every
allowed app, and the model receives no shell tool.

### Hands-free Hey Tap

After pairing and signing in, choose the apps you want to use and tap **Enable Hey Tap**.
Allow the microphone and notifications. Say **“Hey Tap”** in English, wait for the tone,
then say the request. Tap runs it directly with the app scope you chose when you enabled
listening. The phone needs to be awake and unlocked. You can leave the Ask Tap screen
while listening or while an app is being controlled.

**Stop listening** in the notification or in Ask Tap ends the session and cancels the
current request. Android may let an action that already started finish. Reopen Ask Tap
to enable listening after the app process ends or the phone reboots.

The built-in Vosk recognizer and English model run locally. The microphone audio stays on
the phone. After the wake phrase, the recognized request text goes to the configured model
as it does for a typed task. The APK includes the [Vosk Android library](https://central.sonatype.com/artifact/com.alphacephei/vosk-android/0.3.75)
and [Vosk small US English model](https://alphacephei.com/vosk/models) under Apache 2.0.

## Two ways to control the phone

### 1. Wireless debugging and the Tap driver

Companion uses WADB to pair with the phone and to bootstrap a small shell helper. ADB traffic
uses Android loopback. Companion uses local service discovery only to find the port of an ADB
listener on the same phone. The app retains its pairing key in private storage.

The helper runs separately at Android's shell UID. Its private control channel opens back to
Companion's ephemeral listener and authenticates with a one-time token. It accepts only fixed
driver lifecycle operations and the Settings check launch. It starts the existing instrumentation
in its own package. The app sends UI commands through Tap's existing authenticated loopback
connection.

Wireless debugging needs to be available to start the helper. The helper and driver use local
connections once started. A phone reboot or the loss of the Companion process ends the helper.
On the next check, Companion starts it again using the saved pairing. Verify this sequence and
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
| Host | Run `:host:companion:testDebugUnitTest` | Destination and search queries preserve Unicode and reserved characters, reject blank inputs, and the Waze link previews the destination. |
| Home | Save a destination, then close and reopen Companion | The destination field shows the saved value. |
| App | Open Companion before pairing | The screen offers pairing and still accepts a destination and a browser search. |
| Pairing | Pair on a fresh Android 12+ phone from the notification | The code authorizes the phone and the connection port is discovered or can be entered separately. |
| Driver | Run the Settings check from a single Companion install | Companion installs both bundled driver packages. A package-scoped selector taps **Network & internet**, and the app verifies **Airplane mode** and reports success when you return. |
| App scope | Choose **Use all apps**, then open the picker and confirm an individual selection | The scope label reflects each choice and the next run uses that scope. |
| Dictation | Tap **Speak request**, grant microphone access and dictate on a phone with on-device recognition | The transcript appears in the request field for review. Canceling leaves the draft as it was. |
| Hands-free | Enable **Hey Tap**, leave Ask Tap, say the wake phrase and then a request after the tone | Tap hears the request while the phone is unlocked. The stop control releases the microphone and ends the session. |
| Assistant actions | Run `AgentPhoneToolsDeviceTest` with a local Tap driver and the fixture app | Text replacement leaves search pending, the focused field’s keyboard action runs Search, and the fixture receives the two taps of a multi-tap gesture. |
| Repeatability | Repeat from the Settings subpage | The check starts at the Settings home page and passes a second time. |
| Driver failure | Remove a driver APK or keep another Tap driver session active | Companion restores the missing bundled APK before the next check or refuses to interrupt another session. |
| Retail startup | Repeat after reboot with Wireless debugging enabled | The check restarts the helper using the saved pairing. |
| Retail network | Start on Wi-Fi, then leave Wi-Fi and use mobile data | The local Settings check still passes and Waze can resolve a route using mobile data. |
| Accessibility | Enable the service and run a deterministic two-step Settings check | One matching node is activated and a fresh read finds **Private DNS**. |
| Accessibility | Revoke the service mid-run, change the foreground app, or return duplicate matching labels | The workflow stops or reports the ambiguous target before sending another action. |
| Waze | On a phone with Waze, provide a known home address and a known grocery store | The destination handoff opens Waze. The planned follow-on uses Waze's add-stop flow, confirms both places on screen, and requests a choice if the search is ambiguous. [Waze add-stop flow](https://support.google.com/waze/answer/6262564) |

The Waze route workflow still needs a real-phone check of destination entry and the add-stop flow.
