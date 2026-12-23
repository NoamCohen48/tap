# Android system controls

## Decision

Add an attachment-owned `AndroidSystemService` for system-server observations, controls and
entry points. Task snapshots are device-wide, package observations carry a package, and an
intent can resolve without a package. This keeps Android shell semantics together without
putting them in verified app lifecycle or UI execution. Host core owns commands, parsing,
validation and restoration. The daemon checks the attachment, records operation names, and maps
typed outcomes to RPC status. SDKs and tap-agent delegate to the same RPCs.

Exit history stays a separate read. Android may retain exits across attachments, and a
background kill requested by a test is an expected process exit. Neither belongs in the
live crash/ANR record or its assertions. The caller correlates and interprets both sources.

Use fixed commands and finite argument vocabularies, quote every dynamic shell token, and bound
input and output. Transmitted commands are never retried. An ADB transport failure after
dispatch leaves an indeterminate effect. Intent logs contain the operation only. Android can
echo data and extras in stdout or exceptions, so those strings must stay out of RPC failures
and event logs. All operations require the normal attachment lock.

## Source contracts

Ship the observations on API 29+ with a separately gated exit history on API 30+. The
supported text layouts come from AOSP
[android-10.0.0_r1](https://android.googlesource.com/platform/frameworks/base/+/android-10.0.0_r1/),
[android-11.0.0_r1](https://android.googlesource.com/platform/frameworks/base/+/android-11.0.0_r1/),
[android-14.0.0_r1](https://android.googlesource.com/platform/frameworks/base/+/android-14.0.0_r1/) and
[android-15.0.0_r1](https://android.googlesource.com/platform/frameworks/base/+/android-15.0.0_r1/).
The API 29 observation floor reflects the parser baseline. OEM compatibility remains conditional.

| Operation | Command and contract |
| --- | --- |
| Activity stack | `dumpsys activity -a activities`. ActivityTaskManager / ActivityStack on 29 and RootWindowContainer / Task / TaskFragment on 34+. Group history by display and task, following Android's top-to-bottom order. |
| Fragment stack | `dumpsys activity PACKAGE/`. See [Fragment stack](#fragment-stack). |
| Services | `dumpsys activity -a services PACKAGE`. ActiveServices groups live ServiceRecords by user. ServiceRecord emits the foreground line when foreground or when an ID was retained. |
| Jobs | `dumpsys jobscheduler PACKAGE`. JobSchedulerService prints registered jobs, JobStatus prints scheduling identity and constraints, and the readiness line exposes pending/active flags. Android 14 adds namespaces. |
| Alarms | `dumpsys alarm`. Read scheduled entries from the main alarm store (batches on 29, alarm store on 34+) and deferred lists. Source package identifies ownership. |
| Exit reasons | `dumpsys activity exit-info PACKAGE`. ApplicationExitInfo and AppExitInfoTracker print multi-line records on 30 and compact field groups on 34. The timestamp is Android's display string. |
| Wake locks | `dumpsys power`, the `Wake Locks: size=N` section (PowerManagerService.WakeLock), checked against N. |
| Audio usage | `dumpsys audio`: MediaFocusControl's stack, PlaybackActivityMonitor's players (dash-separated on 29) and RecordActivityMonitor's recorders. |
| Location requests | `dumpsys location`: UpdateRecords by provider on 29 and 30, LocationProviderManager registrations from 31. |
| Sensor listeners | `dumpsys sensorservice`, the active connections, checked against their count. The printed package is the listener class, so the uid decides. |
| App ops | `cmd appops get --user USER PACKAGE`. Uid modes come first and win; the package's lines carry the history. |

Each thing an app uses is its own call, like services, jobs and alarms. One bundled call with a
kind filter was rejected: its lists were also empty when a kind was not asked for, and the dumps
are read one after another anyway. Audio is one call because one dump answers all of it. Any
unreadable entry fails the call: an empty list must mean "none". Android names the working party
in a WorkSource, so a lock or request that another process holds for the app is returned with
`on_behalf` instead of being dropped. Only the first node of a work chain counts, as that is
whom Android blames.

System-server protobuf dumps are internal schemas and differ across Android releases. Text gives
us both source ownership for alarms and the job scheduler's readiness decomposition. Parsers
must recognize structural markers before returning an empty result. Fixtures derived from print
statements are marked synthetic. Real OEM verification requires a separately authorized run.

## Fragment stack

Android prints the task and activity headers, and the app's main thread prints the rest through
`FragmentActivity.dump`, so the layout follows the app's AndroidX fragment version. The printers
were read in the published sources of fragment 1.0.0, 1.1.0, 1.2.5, 1.3.0, 1.3.6, 1.4.1, 1.5.7 and 1.8.9:

- `mStopped=` ends without a line break, so the first manager line is glued to it. 1.2 and 1.3.0
  also glue the first fragment to `Active Fragments:`. 1.0 and 1.1 number the active fragments.
- A resumed fragment has state 4 before 1.3 and 7 since, and 4 means `ACTIVITY_CREATED` since 1.3.
  The activity's `mResumed` and its manager's `mCurState` say which scale the app uses.
- Labels carry the simple class name only. Arguments and saved state are printed in between: they
  are app data that can hold line breaks, so only lines at their exact indent count, and none of it
  is returned or put in an error.

When no activity matches, `dumpsys activity NAME` runs NAME as an `am` command, so a package named
`restart` would restart the framework. The query is `PACKAGE/`, which no command can match and
which leaves out packages whose name merely extends this one. Android prints tasks bottom first;
the activities inside a task come out top first on API 29 and bottom first from 30.

A failed or timed-out app dump (busy main thread, frozen process) fails the call, because an empty
list would read as "no fragments". Platform `android.app` fragments are left out: they are
deprecated, and AndroidX adds its own invisible one to every activity on older releases.
The parser tests use dumps written from those print statements. `AndroidSystemTest.fragmentStackFollowsNavigation`
checks a real app (fragment 1.8.9); it passes on Android 15 (API 35). API 29, whose activity order differs, has not been run.

A Compose or custom screen stack is not visible to Android; reading it needs code in the app.

## Controls and entry points

The shell command floor was checked in
[Android 8.0](https://android.googlesource.com/platform/frameworks/base/+/android-8.0.0_r1/),
including foreground services, trim callbacks, battery overrides, job starts and Doze.
Android 9 adds standby-bucket shell commands and Android 12 adds the restricted bucket.
The job shell takes a numeric user even where Activity Manager accepts `current`.
On AOSP 29 and 34, `am stopservice` can report success with a nonzero exit code.
The host parses that outcome separately from ADB transport status.


- Use `am kill --user current` for background kills and compare process start identities.
  Use `cmd jobscheduler run` for job starts. Acceptance is the result. A WorkManager worker
  can still refuse or reschedule work. Namespace selection is API 34+.
- Capture Doze force mode, the app's numeric standby bucket, and the battery simulation
  baseline in the existing journal before writes. Use one battery state key for unplug and
  level. Restore live reporting with `reset` when it was live, and refuse to take over existing
  battery simulation. Stay-awake remains a separate setting and has no effect during simulated
  unplugging. QEMU battery changes affect hardware readings, so refuse mixing the two battery
  control paths in one attachment.
- `am send-trim-memory` sends a callback at the selected trim level. It does not allocate
  memory or simulate the kernel low-memory killer.
- A structured intent carries action, URI, MIME type, categories, package, component, typed
  extras and named flags. Services require explicit components. Android resolves implicit
  activities normally, including showing a resolver UI. Return the component reported by
  `am start -W`. Launch and OpenLink retain their existing lifecycle behavior. The intent path shares typed
  extra encoding and the activity-result parser with Launch and OpenLink, while keeping the
  convenience methods' lifecycle checks and result contracts.
- A read grant can accompany an accessible content URI. Android checks the shell's ability to
  delegate provider access. AddMedia creates a media file and indexes it, but does not
  return a grantable URI. Tap does not translate paths to URIs or impersonate a provider. Array extras are deferred to a future change with explicit empty-array and string-escaping semantics.
- Android enforces exported components and protected broadcasts. Sending a broadcast cannot
  prove a receiver ran, including cases where Android silently skips delivery.

The pinned [Appium UiAutomator2 driver](https://github.com/appium/appium-uiautomator2-driver/blob/7a54db007aa8a44f5df21cd0b52afc13c0d277ae/README.md)
uses the same `am` entry points for activity, services and broadcasts. Adopt that command
mapping and typed extra semantics. Use named flags and typed messages in place of raw
flags or token arrays. Doze belongs in journaled device conditions. The pinned driver
provides a generic shell route for commands without dedicated extensions.

The pinned [Maestro Android driver](https://github.com/mobile-dev-inc/Maestro/blob/01a3e442afba15f80f825492dae2e48fcfd4239c/maestro-client/src/main/java/maestro/drivers/AndroidDriver.kt)
keeps app launch and VIEW links as convenience operations. Its link path can select a browser
or interact with Android's handler prompts after launch. Tap keeps its convenience calls and
leaves browser selection and chooser interaction to the caller of the general intent API.

A raw shell RPC is excluded. The design could be revisited as an opt-in server-start feature,
disabled by default. Changing the device clock, firing alarms and root-only controls are excluded.

## App usage evidence

The parsers were written from AOSP 10, 11, 12, 14 and 15. `AndroidSystemTest`'s usage test passed
on API 34 and API 29 emulators: the fixture's `UsageActivity` takes a wake lock, plays, records and
requests location and sensor updates, then releases it all. Dumps captured in that state are the
"captured" unit-test samples. The first API 29 run found two errors the synthetic samples had hidden:

- The recorder list ends at `Audio event log:` there (AOSP 10 to 12), not at `Events log:`.
- API 29 prints a running app operation with a growing duration instead of `(running)`, so
  `running` is absent on it.

API 30 to 33 and OEM builds have not been run; the API 30 location records, focus loss, silenced
recorders and work chains rest on synthetic samples.

## Emulator verification

The API 34 Tap Explorer AVD at `emulator-5554` ran the Android system fixture.
The tests inspect tasks, services, jobs, alarms and exit history. They dispatch
jobs with and without a namespace, deliver an ordered broadcast, and start and
stop regular and foreground services. A background kill ends the observed
process and reopening the activity restores its saved counter.

The content-intent test checks that the fixture gets the requested read-grant
flag and URI-valued stream extra, then reads the payload from its provider.
It exercises delivery and encoding with a single fixture package. The trim test
observes the app's callback. The Doze and battery test exercises deep idle
and release, unplugging and setting the level. After detach, the force mode
and battery simulation state matched their initial values.

The disposable AVD was started read-only. The API 29 Samsung was outside this run.

The full Kotlin emulator fixture suite ran 53 cases. It passed 48 and skipped
three device-criteria cases. Two existing cases initially failed during APK
installation and text entry. Both passed when rerun alongside the four Android
system cases on the final fixture build.
