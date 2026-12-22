# Android system inspection

Use the attached device's Android API to inspect Android state beneath the visible UI.
The calls return observations for your test to interpret.

| Operation | Result |
| --- | --- |
| Activity stack | Tasks in display order with activities from top to bottom, including lifecycle states. |
| List services | The package's live services and their foreground status. |
| List jobs | Registered jobs, required and satisfied constraints, and scheduler state. Android 14+ can identify a job by namespace. |
| List alarms | Scheduled and deferred alarms attributed to the package. |
| List exit reasons | Android's retained process exit history, including OS reason codes, process ID and status. |

Kotlin uses `device.android.activityStack()` and `device.android.listJobs(packageName)`.
Python uses `device.android.activity_stack()` and `device.android.list_jobs(package_name)`.
Await the same methods on an async Python attachment. The SDKs return typed Tap API records.
In tap-agent, run `tap-agent activity-stack` or `tap-agent list-jobs PACKAGE` for JSON.
MCP exposes the underscore spellings.

Reads depend on Android's dump format. Check capability discovery on mixed devices. The
activity, service, job and alarm readers cover API 29 and above, and exit reasons require
API 30. Exit history can include entries from before the current attachment. For crashes
and ANRs observed during this attachment, use [app deaths](app-deaths.md).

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
