# Ask Tap for Android

Ask Tap does things on your phone when you ask out loud. Say “Hey Tap, tell Dana I'm running ten
minutes late” and it opens the app, does the steps, and asks you when something is unclear. There is
no chat: opening the app shows only its settings.

## Install and connect

Download **ask-tap-android** from the Artifacts section of a successful
[JVM build and unit tests run](https://github.com/NoamCohen48/tap/actions/workflows/ci.yml).
Extract the ZIP and install `ask-tap-debug.apk`. It needs Android 11 or newer.

To build it locally, install Android SDK platforms 36 and 37.

```sh
nice -n 10 ./gradlew --max-workers=2 :host:companion:assembleDebug
adb -s "$SERIAL" install -r host/companion/build/outputs/apk/debug/companion-debug.apk
```

Opening Ask Tap for the first time starts a setup with these steps:

1. **Let Tap control this phone.** Tap **Open Accessibility settings** and turn on **Ask Tap** there. On some phones
   it is under **Installed apps** or **Downloaded apps**. You do this once: it stays on when the network changes and when
   the phone restarts, and needs no Developer options.

    Android 13 and newer may say **Restricted setting**, because Ask Tap does not come from a store. Then
    open **App info** from Ask Tap, tap the three dots at the top, choose **Allow restricted settings**, and turn Ask Tap on
    again.
2. **Sign in with ChatGPT.** Finish in your browser and come back to Ask Tap.
3. **Choose what Tap can use.** **All apps** includes apps you install later. **Choose one by one**
   opens the list, where you can turn off single apps and keep the rest.

**Start listening** asks for the microphone and turns on **Hey Tap**.

## Talk to Tap

Say **“Hey Tap”** and, after the tone, what you want. You can be in any app. The phone needs to be awake
and unlocked. Then just go on talking: Tap remembers the conversation, so “now send it to Noa too” works.

- **Take your time.** Tap waits a second and a half after you pause. When you go on, both parts are one
  request.
- **Say more while Tap works.** It hears you while it thinks and acts, and takes your words into account
  before its next step. Say **“Stop”** to end what it is doing and keep talking.
- **Say “Bye Tap” to end.** Something that only sounds like it counts too. The conversation also ends after three quiet minutes, when you lock the
  phone, with the cross on the card, or with **End conversation** in the notification.
- A card at the top of the screen shows what Tap hears, asks and answers. While Tap works or waits, a
  bubble says what it is doing, such as **Thinking…** or **Opening Messages**, or shows what you are
  saying. You can touch the app through it.
- When only you can decide something, Tap asks out loud and listens for the answer. Short answers are
  also shown as buttons.
- Tap does not listen while it talks, or it would answer itself.
- With **Phone control** on, Android lets Tap hear “Hey Tap” while another app, such as a voice recorder, uses the
  microphone too. It doesn't during calls, and may not for the request itself when Android's recognizer listens for Tap. Without
  Phone control, only one app gets the microphone: the one on the screen, or else the one that started last. When Tap can't
  hear, the card and the notification say so, and it hears you again as soon as the microphone is free. The same message shows when microphone access is off in Quick Settings.
- If Tap can't use the phone, it says why as soon as you say “Hey Tap”, and the conversation ends.

The screen stays on during a conversation. The microphone is open all that time, so Tap is told to ignore
talk that is not meant for it. It can still misjudge: say goodbye before you turn to someone else. An
action that Android already accepted can still finish after you stop it.

**Stop listening** in the notification turns Hey Tap off. Turn it on again in Ask Tap after the phone
restarts or Android closes the app.

### Battery

Hey Tap keeps the microphone open while the phone is unlocked, which uses some battery. It closes it while
the phone is locked, and speech recognition rests while the room is quiet. Android keeps the low-power
wake word chip for its own assistants. To use no battery at all, turn Hey Tap off when you don't need it.

The card and the bubble come with **Phone control**. If you use only [Wireless debugging](#wireless-debugging),
they need Android's permission to show over other apps, which Ask Tap grants to itself through the pairing. Until then, the
notification shows the same states and the home page has a **Show over other apps** row that turns it on.

## Settings

| Setting | What it does |
| --- | --- |
| **Provider** | The service and its model. What Tap thinks with: **Direct** is a ChatGPT account, **Remote** is [your computer](#your-computer) and **Custom** is [a server of your own](#a-custom-provider). Each one keeps its own model. |
| **Voice** | **Understands you** is who turns your request into text: Android's recognizer on the phone, the phone's speech service, or the built-in English model. Only what your phone has is listed. **Speaks back** is whether Tap talks, with a sample and a link to Android's voice and language settings. |
| **Allowed apps** | One switch for all apps and one for each. Changes count from the next request. |
| **Phone control** | The switch in Accessibility, a connection test, and [Wireless debugging](#wireless-debugging) as the other way. |

Requests and screen text from the apps Tap uses go to the provider you chose. With ChatGPT that is OpenAI,
on your ChatGPT plan. You can review
plan and credit access in [ChatGPT usage settings](https://chatgpt.com/#settings/usage). Sign-in
with ChatGPT does not include
[speech recognition](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations),
so Android or the built-in model does that part. Claude works only through [your computer](#your-computer) and Gemini not at all, because
[Anthropic](https://code.claude.com/docs/en/legal-and-compliance) and
[Google](https://geminicli.com/docs/resources/tos-privacy/) do not let other apps use their plans.

The wake phrase is always recognized on the phone by the built-in model. With **On this phone** or
**Built-in English**, requests are too. The **Phone's speech service** may send audio to the company
that makes it, often Google.

### Your computer

Ask Tap can use Codex or Claude on your computer, with the sign-in they have there. The phone still does
everything in the apps; the computer only thinks. In the app this is **Provider → Remote**, where **How to set it up**
has these steps too.

1. Install the program `tap-companion` (Python 3.10 or newer). It is separate from the other Tap tools and needs none of them:

    ```bash
    pip install 'tap-companion[claude] @ git+https://github.com/NoamCohen48/tap#subdirectory=clients/companion'
    ```

    Then set up at least one of these:

    - **Codex**: the [Codex CLI](https://developers.openai.com/codex/cli) 0.179 or newer, after `codex login` with
      ChatGPT. It runs on your ChatGPT plan.
    - **Claude**: an API key or cloud account. See below for a Claude plan.
2. Run `tap-companion start`. It shows an address and a code when no phone is paired. On macOS and on
   Linux with a systemd user manager, it installs a service that starts at login and restarts after a crash.
   On Linux it runs while you are logged in. To also run before login and after logout, you can enable lingering
   for your account with `loginctl enable-linger`. Where there is no user service manager, it starts a background
   process that will not come back after a restart. Plain `tap-companion` stays in the terminal.
3. On the phone, open **Provider → Remote → Pair** and enter both. The code works once; the phone then
   stays paired.

The phone has to reach the computer: the same Wi-Fi, or a private network such as Tailscale with the
computer's address there. A firewall on the computer has to let port 8765 in. The connection is encrypted, and the
code makes sure that it is your computer.

**Remote** then has a card for each program the computer can use, with all the models it has there. Tap a card to use
it, or **Model** to choose another. A program that is off says why. `start --model codex/NAME` offers only the models
you name. Tap the computer's name to switch to another one, add one or remove it.

The service keeps the options you pass to `start`, plus your current `PATH` and, if set,
`CODEX_HOME` and `CLAUDE_CONFIG_DIR`. It does not inherit API keys or cloud settings from your shell.
For Claude with an API key or cloud settings in your environment, use `tap-companion serve`.

If something does not work, run `tap-companion doctor` first: it checks the sign-in of Codex and Claude without
asking them anything, the network, and whether a firewall is on.

| Command | What it does |
| --- | --- |
| `tap-companion start`, `stop` | Installs and starts the user service, or runs in the background without a service manager. Run `start` with new options to update the service. `stop` ends it and removes it from login. |
| `tap-companion status` | Shows whether it runs as a service or a process, its address and models, and which phone is talking. |
| `tap-companion pair` | Shows the address and code again, to add another phone. |
| `tap-companion phones` | Lists the paired phones and when each was last seen. |
| `tap-companion phones remove NAME` | Ends a phone's conversation and locks it out until it is paired again. `--all` removes every phone. |
| `tap-companion phones rename NAME NEW` | Gives a phone another name, such as when two are the same model. |
| `tap-companion logs` | Shows what happened. `-f` goes on with new lines, `-n 200` shows more. |
| `tap-companion doctor` | Checks the models, the network and the firewall. |

The log is `~/.tap/companion/companion.log`. It has connections, the names of the steps and how long they took, and
errors, but not what you said, what was on the screen or what Tap answered. Two files of 1 MB are kept.

Removing the computer in the app also removes the phone here, if the computer can be reached at that moment.

!!! warning "Claude on a Claude plan"
    Anthropic does not let other products
    [offer the claude.ai sign-in](https://code.claude.com/docs/en/legal-and-compliance), and does not say whether
    a program of your own may use Claude Code on your plan. So this is off. To use it for yourself all the same, sign in to
    Claude Code and run `tap-companion start --claude-plan`. Whether your use fits Anthropic's terms is yours to check.
    An `ANTHROPIC_API_KEY` that is set is used, and billed, first.

### A custom provider

**Provider → Custom → Set up** connects Tap to any server with OpenAI's chat completions API, such as Ollama,
LM Studio, llama.cpp or vLLM on your computer, or a service on the internet.

| Field | What to enter |
| --- | --- |
| **Address** | The base address, such as `https://example.com/v1` or `192.168.1.5:11434`. Without a path, `/v1` is used. |
| **API key** | The server's key. Leave it empty if it needs none. |
| **Model** | Only needed when the server does not list its models. |

Tap asks the server for its models before it saves it. The model has to support tool calls. Screens are long,
so give a local model a context of at least 16,000 tokens.

The address needs `https`, except within your own network: `localhost`, private addresses, `.local` names and
private networks such as Tailscale. Without `https`, others on that network can read your key and the screen text.
The key is encrypted on the phone and stays out of the log.

!!! warning "A paid service bills its own way"
    Every step Tap takes is a request with the whole conversation. Check the price before you enter a key.

### If something stops working

**Logs**, at the end of the home page, shows what Ask Tap did last and why something failed, such as the
reason ChatGPT gave for refusing a request. **Copy logs** adds the app version, phone model, network and
settings, so you can paste it all into a bug report. The log includes what Tap heard during a
conversation, which can be other people too, so read it before you share it. It leaves out what was on
the screen, your account and its credentials, and it stays on the phone until you share it. **Test ChatGPT**
sends one short message without using the phone. It has the name of the provider in use. If it passes, look at **Phone control**.

**Phone control → Test the connection** opens Android Settings and reads the screen without changing
anything. If Ask Tap keeps saying that Android is starting Phone control again, turn it off and on in Accessibility settings.

**Force stop** on Ask Tap's App info page turns Phone control off, and so do some battery savers. Turn it on again in
Accessibility settings.

Some apps, such as those of banks, refuse to run or hide their screen while an accessibility service that is not from a store is
on. Tap can't use them. To use such an app yourself, turn Ask Tap off in Accessibility settings meanwhile. Apps can also
mark a part of the screen as visible only to accessibility tools for people with disabilities. Tap doesn't claim to be
one, so it does not see these parts.

### Wireless debugging

**Phone control → Wireless debugging** is another way to control the phone, for when you don't want Ask Tap in
Accessibility. It needs Android 12 or newer and is used only while Ask Tap is off there.

1. Ask Tap opens **About phone** if Developer options are still off, and **Wireless debugging** once they are on. Allow
   notifications when asked.
2. In **Wireless debugging**, tap **Pair device with pairing code**, keep the code on screen, and reply to the Ask Tap
   notification with the six digits. If Ask Tap can't find the phone, reply with the pairing port, a space and the code.
3. Turn on **USB debugging** in Developer options too. It needs no cable, and lets Tap stay connected when the Wi-Fi changes.

Android turns Wireless debugging off whenever the phone leaves its Wi-Fi or moves to another access point. What
that means for Tap depends on **USB debugging**:

- **On:** a Tap that is connected should stay connected, also on mobile data, as long as Ask Tap is running. After a
  restart of the phone or of Ask Tap it needs Wireless debugging once more.
- **Off:** Android ends Tap's helper together with Wireless debugging. The notification and the home page then say
  **Wireless debugging is off**. Turn it on again and Tap connects by itself.

USB debugging lets a computer that you plug in and approve control the phone, so approve only your own.

If Wireless debugging doesn't answer, turn it off and on again. If Ask Tap still can't find it, set **Connection port** to the
one on the main **Wireless debugging** screen. It differs from the port in the pairing dialog. Your pairing works while the
app data and Android authorization are intact. Otherwise use **Pair again**.

**Driver** shows whether the driver on the phone is the one inside this version of Ask
Tap. Ask Tap updates it before a request, and replaces one that was signed with another key. **Update
driver** or **Reinstall driver** does it now and also stops a driver that is still running, which ends
any other Tap session on the phone. **Remove driver** uninstalls it until your next request. All of
these need Wireless debugging.

## What the model can do

Ask Tap saves each account separately using Android Keystore-backed storage. The official OpenAI Java
SDK handles the streamed Responses calls. The task history, tool results and action limits stay on the
phone.

| Tool | What it does |
| --- | --- |
| `list_apps` | List the launchable apps allowed for the task. |
| `open_app` | Open one of those apps by its package name. |
| `read_screen` | Return a bounded list of labels and selectors from the focused app. Editable field values are omitted. |
| `act` | Send one action to an exact text, description, resource ID, or hint selector in the focused app. |
| `ask_user` | Ask one question out loud, with up to three answers as buttons, and return what the person said. |

The `act` tool supports tap, double-tap, multi-tap, long-press, timed hold, swipe, scroll,
fling, drag, pinch, text replacement, and the field’s keyboard action. Multi-tap sends a timed
sequence at one resolved point. `set_text` replaces a field’s contents (an empty string
clears it). `submit` runs the focused field’s app-defined action, such as Search or Go.

Ask Tap runs these commands with the same code as the Tap driver used by `tap-agent mcp`.
The MCP server itself is a Python client for the host daemon.

Tap requires one match before a gesture. The runner stops if it loses the result of an action
whose effect is uncertain. It does not retry that action. The tool set is the same for every
allowed app, and the model receives no shell tool. It is told not to enter credentials, accept
permission prompts or confirm purchases. A request ends after 40 tool calls or five minutes, and the
conversation goes on. Only the last three screens are sent again in full.

The APK includes the [Vosk Android library](https://central.sonatype.com/artifact/com.alphacephei/vosk-android/0.3.75)
and [Vosk small US English model](https://alphacephei.com/vosk/models) under Apache 2.0, and the
[Geist](https://github.com/vercel/geist-font) typeface under the SIL Open Font License.

## How it controls the phone

### Accessibility

Android lets an accessibility service that you turned on read the screen, touch it and use its controls. Ask Tap's service runs
the commands of the Tap driver inside the app: the same selectors, the same check that one visible element matches and
nothing covers it, and the same gestures. It needs no network, no debugging and no other program.

The service reads the screen only for a request or a connection test, and acts only in the apps you allow. It does not declare
itself a tool for people with disabilities.

Google Play restricts using the Accessibility API to
[autonomously plan and execute actions](https://support.google.com/googleplay/android-developer/answer/10964491), so this way
is for an Ask Tap that you install yourself.

### Wireless debugging and the Tap driver

Ask Tap uses WADB to pair with the phone and to bootstrap a small shell helper. ADB traffic
uses Android loopback. Ask Tap uses local service discovery only to find the port of an ADB
listener on the same phone. The app retains its pairing key in private storage.

The helper runs separately at Android's shell UID. Its private control channel opens back to
Ask Tap’s ephemeral listener and authenticates with a one-time token. It accepts only fixed
driver lifecycle operations, opening an app or Settings, and the permission for Ask Tap to show over other apps. It starts the
existing instrumentation, whose two APKs are inside Ask Tap, in its own package. The app sends UI commands through Tap's
existing authenticated loopback connection.

Wireless debugging needs to be available to start the helper. The helper and driver use local
connections once started. A phone reboot or the loss of the Ask Tap process ends the helper.
On the next check, Ask Tap starts it again using the saved pairing.

## Test plan

| Area | Test | Pass condition |
| --- | --- | --- |
| Home | Open Ask Tap after setup | It shows the Hey Tap switch and one row for each settings page. |
| Onboarding | Open a fresh install | The steps follow in order, Back returns to the one before, and the first one goes on by itself once Ask Tap is on in Accessibility. |
| Pairing | Pair on a fresh Android 12+ phone from the notification | The code authorizes the phone and the connection port is discovered or can be entered separately. |
| Driver | Run the Settings check from a single Ask Tap install | Ask Tap installs both bundled driver packages. It opens Android Settings, reads its screen and reports success when you return. |
| Driver update | Install a driver signed with another key, then run `DriverStoreDeviceTest` | It is replaced by the bundled one, removed, and installed again. |
| App scope | Turn on **All apps**, turn one app off, then reopen the list | Every other app shows as on, and the exception is kept after the app restarts. |
| Conversation | Run `ConversationDeviceTest` | Several requests run in one conversation, words said meanwhile reach the task, “Stop” and “Bye Tap” work, the screen stays on, and a touch goes through the bubble. |
| Battery | Turn on **Hey Tap**, lock the phone, then unlock it | Android lists no open microphone while it is locked, and “Hey Tap” works again after unlocking. |
| Logs | Ask for something while signed out of ChatGPT or without Wireless debugging, then open **Logs** and copy | The newest entry names the cause, and the copy starts with the version, phone and network. |
| Microphone | Run `MicWatchDeviceTest`. Then, with Ask Tap off in Accessibility, start a voice recorder on top of Ask Tap and say “Hey Tap”; go back to the home screen | The notification says that another app is using the microphone, and “Hey Tap” works again after the recorder stops. |
| Lost connection | With Ask Tap off in Accessibility, turn Wireless and USB debugging off and say “Hey Tap” | The card says at once that Wireless debugging is off. Turning it on clears the message without opening Ask Tap. |
| Wi-Fi change | With Ask Tap off in Accessibility, USB debugging on and Tap connected, switch to another Wi-Fi and to mobile data | The next request works without touching Wireless debugging. |
| Hands-free | Turn on **Hey Tap**, leave Ask Tap, say the wake phrase and then a request after the tone | The card shows the request over the other app. **Stop listening** releases the microphone. |
| Voice | Pick each option under **Voice → Understands you** on a phone with Android speech recognition, and play the sample | Requests are recognized, and the sample is heard. |
| Assistant actions | Run `AgentPhoneToolsDeviceTest` with the fixture app, and with a local Tap driver for the second way | Text replacement leaves search pending, the focused field’s keyboard action runs Search, and the fixture receives the two taps of a multi-tap gesture. |
| Repeatability | Repeat from the Settings subpage | The check starts at the Settings home page and passes a second time. |
| Driver failure | Remove a driver APK or keep another Tap driver session active | Ask Tap restores the missing bundled APK before the next check or refuses to interrupt another session. |
| Retail startup | Repeat after reboot with Wireless debugging enabled | The check restarts the helper using the saved pairing. |
| Retail network | Start on Wi-Fi, then leave Wi-Fi and use mobile data | The local Settings check still passes and Waze can resolve a route using mobile data. |
| Accessibility | Run `PhoneControlServiceDeviceTest` with the fixture app | Every gesture reaches the app as that gesture, touches pass through the bubble, and switching the service off and on is noticed. |
| Accessibility | Turn Ask Tap on, turn Wi-Fi and debugging off, restart the phone and ask for something that needs no internet but the model's | It works without opening Ask Tap or any setting. |
| Navigation example | Allow Waze and ask Tap to find a destination or plan a stop | Tap uses Waze through the same app controls as other tasks. Verify the resulting route on a phone with Waze. |
