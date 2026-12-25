# Android system inspection

Use the attached device's Android API to inspect Android state beneath the visible UI.
The calls return observations for your test to interpret.

| Operation | Result |
| --- | --- |
| Activity stack | Tasks in display order with activities from top to bottom, including lifecycle states. |
| Fragment stack | The AndroidX fragments and fragment back stacks of a package's activities, top activity first. |
| List services | The package's live services and their foreground status. |
| List jobs | Registered jobs, required and satisfied constraints, and scheduler state. Android 14+ can identify a job by namespace. |
| List alarms | Scheduled and deferred alarms attributed to the package. |
| List exit reasons | Android's retained process exit history, including OS reason codes, process ID and status. |
| List wake locks | Level, tag, how long each has been held, and whether Android ignores it (as in Doze). |
| Audio usage | Players with their state and usage, recorders with their source and whether Android silences them, and audio focus. |
| List location requests | Provider, interval, the package that asks and, on API 31 and above, whether the request is active. |
| List sensor listeners | Each sensor and the class that listens to it. |
| List app ops | Android's `appops`: mode, whether it is in use now (API 30 and above), last use, last refusal and last duration. |

Kotlin uses `device.android.activityStack()` and `device.android.listJobs(packageName)`.
Python uses `device.android.activity_stack()` and `device.android.list_jobs(package_name)`.
Await the same methods on an async Python attachment. The SDKs return typed Tap API records.
In tap-agent, run `tap-agent activity-stack` or `tap-agent list-jobs PACKAGE` for JSON.
MCP exposes the underscore spellings.

Reads depend on Android's dump format. Check capability discovery on mixed devices. The
readers cover API 29 and above, except exit reasons, which require API 30. Exit history can
include entries from before the current attachment. For crashes
and ANRs observed during this attachment, use [app deaths](app-deaths.md).

## Check that an app lets go

These reads answer questions the screen cannot: did the app stop using GPS when it left the
map, is the microphone still open, does a wake lock keep the device awake?

```kotlin
assertTrue(device.android.listLocationRequests("com.example.maps").isEmpty())
assertTrue(device.android.audioUsage("com.example.maps").recorders.none { it.active })
```

```python
assert not device.android.list_location_requests("com.example.maps")
assert not any(r.active for r in device.android.audio_usage("com.example.maps").recorders)
```

In tap-agent, run `tap-agent list-location-requests PACKAGE` or `tap-agent audio-usage PACKAGE`.

- Android releases some resources late. The audio server can hold a wake lock for a few
  seconds after playback, so wait for the release instead of checking once.
- `onBehalf` / `on_behalf` marks what another process holds for the app: playback wake locks,
  and location requests Google Play services makes for its fused location client. Play services
  may combine requests, so an empty list does not prove that no fused request exists. Requests
  the app makes to Android itself are always listed.
- Apps that share a uid are not told apart. Direct sensor channels are not covered.
- A layout Tap does not recognise fails the call, so an empty list means the app has none.

## Read the fragment stack

`fragment_stack(package_name)` (Kotlin `fragmentStack`) shows which fragments an app has and what
Back would undo. The app needs no change.

```python
top = device.android.fragment_stack("com.shop")[0]
manager = top.fragment_manager
print([f.class_name for f in manager.fragments if f.added])  # on screen, the last added first
for entry in manager.back_stack:                             # Back pops the first
    print(entry.name, [(o.action, o.class_name) for o in entry.operations])
```

`fragments` lists the added fragments, then the ones only the back stack keeps (`added` is
false), the most recently left first. After replacing `Home` with `List` and then `Details`, each
with `addToBackStack`, it reads `Details`, `List`, `Home`. A fragment's `children` is its own
manager. With the Navigation component the destinations are the children of `NavHostFragment`.

- `fragment_manager` is absent for an activity that is not an AndroidX `FragmentActivity`, and
  when `loaded` is false: Android kept only the activity's record and will recreate it. In Python
  check `top.HasField("fragment_manager")`; in Kotlin it is null.
- Class names have no package, and a minified build shows its shortened names. Match on `tag` there.
- `resumed` is about the lifecycle, not visibility: a `hidden` fragment stays resumed.
- A transaction that has not run yet is not in the result. Wait for something on the new screen first.
- The app's main thread answers. A busy app, or one frozen in the background, fails the call.
- Platform `android.app` fragments and Compose Navigation destinations are not included. Compose
  destinations live in the app's memory and Android cannot list them.

## Control Android state

- `kill_background_app` asks Android to kill background processes of a package. It reports
  which process identities Tap observed and which survived. A foreground app can survive.
- `run_job` takes a package, job ID, optional namespace (API 34+) and a force option.
  Success means Android accepted the request. WorkManager can decline or reschedule the work.
- `set_doze`, `set_standby_bucket`, `unplug_battery` and `set_battery_level` apply
  conditions until the attachment ends. The daemon saves the original state for detach
  and crash recovery. Android battery simulation and emulator battery controls are mutually
  exclusive within an attachment. Simulated unplugging removes the power source on which
  stay-awake depends.
- `send_trim_memory` asks Android to send a memory trim level to the package's default
  process or a named private process. It does not simulate an actual system-wide shortage.

## Send an intent

An intent accepts an action, data URI, MIME type, categories, package and component,
typed extras, and named flags. For example, share text into an app with Kotlin.

```kotlin
val result = device.android.startIntentActivity(
    AndroidIntent(
        action = "android.intent.action.SEND",
        mimeType = "text/plain",
        packageName = "com.example.share",
        extras = mapOf("android.intent.extra.TEXT" to "Tap fixture payload"),
    ),
)
```

Python uses the same structured fields.

```python
from tap_e2e.android_system import AndroidIntent, IntentExtra

result = device.android.start_intent_activity(AndroidIntent(
    action="android.intent.action.SEND",
    mime_type="text/plain",
    package_name="com.example.share",
    extras=[IntentExtra(key="android.intent.extra.TEXT", string_value="Tap fixture payload")],
))
```

In tap-agent, pass an intent JSON object to `start-intent-activity`, `send-broadcast`,
`start-intent-service` or `stop-intent-service`. MCP takes the object directly.

Android can open its resolver when more than one activity matches. Tap returns the
component Android reports, which can be the resolver. Use an explicit component when
the test needs a particular handler. Broadcast results report Android's ordered broadcast
completion. A success cannot establish that a particular receiver ran. Services require
an explicit component. Android enforces exported components and protected broadcasts.

For a caller-supplied `content://` data URI, the read-grant flag asks Android to delegate
read access. Android checks whether the shell can delegate access to that URI. A file
path from AddMedia is insufficient. If a receiver expects `EXTRA_STREAM`, also pass the
content URI as a URI extra. The command cannot create ClipData independently of the data URI.
Array extras are outside the current intent contract.
