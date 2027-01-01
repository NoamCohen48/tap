# Tap Companion for Android

Tap Companion is an experimental native Kotlin app for running phone workflows on the phone.
It has a home destination shortcut, a browser search for finding a stop, and a Settings check
that exercises the local Tap driver. The prototype stores the home destination in its app data.
Opening Waze previews the destination. You add the stop and start navigation in Waze.

## How to try it

Download **tap-companion-android** from the Artifacts section of a successful
[JVM build and unit tests run](https://github.com/NoamCohen48/tap/actions/workflows/ci.yml).
Open the CI run for the branch you want to try. The ZIP has the app and both matching driver APKs.
When installing from the ZIP, use the three APK filenames in the extracted directory.

You can also build the APKs from the same checkout.

```sh
nice -n 10 ./gradlew --max-workers=2 :host:companion:assembleDebug :host:daemon:installDist
```

With a device you are authorized to use, install these APKs. Set `SERIAL` to the device's ADB serial.

```sh
adb -s "$SERIAL" install -r host/companion/build/outputs/apk/debug/companion-debug.apk
adb -s "$SERIAL" install -r device/driver/build/outputs/apk/product/debug/driver-product-debug.apk
adb -s "$SERIAL" install -r -t device/driver/build/outputs/apk/androidTest/product/debug/driver-product-debug-androidTest.apk
```

Install and start Shizuku 13 or later, then open Tap Companion. Choose **Allow Shizuku access**, grant
permission, and choose **Run Settings check**. The check restarts Settings, opens
**Network & internet** by selector, and checks that **Airplane mode** is visible. It leaves the
toggle alone. Return to Tap Companion to see the result. Use an English-language Android device for
this check and close other Tap sessions or tools that use Android UI automation before running it.

You can open a saved address in Waze and run a browser search independently of Shizuku. A browser
can open the Waze web page if the Waze app is absent.

## Two ways to control the phone

### 1. Shizuku and the Tap driver

Use this first for a personal assistant. The Android app owns the UI, permissions, and workflow.
It binds a Shizuku UserService that owns the short-lived local host session. The service starts the
existing instrumentation driver as shell and uses Tap's authenticated connection on Android
loopback. The Settings check is the only Binder action exposed by the prototype. A native Kotlin
app keeps the Android permissions, Binder lifetime, activity launch, and future speech input in
one place.

Shizuku supports on-phone startup through Wireless debugging on Android 11 and newer. On an
unrooted phone, the user starts it again after a reboot. The Settings check uses local Binder and
loopback after startup. Verify restart and transitions between Wi-Fi and mobile data on retail
hardware. [Shizuku setup](https://shizuku.rikka.app/guide/setup/)

### 2. Android AccessibilityService

Evaluate this if the user needs a narrow workflow without the Shizuku startup step. An explicitly
enabled service can inspect accessible nodes and invoke their actions. A proof of concept would
scope reads and actions to the app currently being automated, find one visible match, perform one
action, and verify the outcome with a fresh read. Settings is enough for a first test. Waze and
Chrome must expose the elements needed for their workflows.

This method is a design and test plan. The current APK ships the Shizuku method. For Google Play,
keep automation deterministic and review the declared use before investing in this path.
Google Play restricts using the Accessibility API to autonomously initiate, plan, and execute
actions. [Android AccessibilityService](https://developer.android.com/reference/android/accessibilityservice/AccessibilityService)
[Google Play policy](https://support.google.com/googleplay/android-developer/answer/10964491)

## Test plan

| Area | Test | Pass condition |
| --- | --- | --- |
| Host | Run `:host:companion:testDebugUnitTest` | Destination and search queries preserve Unicode and reserved characters, reject blank inputs, and the Waze link previews the destination. |
| Home | Save a destination, then close and reopen Companion | The destination field shows the saved value. |
| App | Open Companion while Shizuku is stopped | The screen offers to open Shizuku and still accepts a destination and a browser search. |
| Permissions | Deny the Shizuku request, then grant access in its manager | The check stays unavailable while permission is denied. After a grant with both driver APKs installed, the check is available. |
| Driver | Run the Settings check through Shizuku on a clean Android 15 lease | Settings opens, a package-scoped selector taps **Network & internet**, **Airplane mode** becomes visible, and the app reports success after returning. Wireless debugging can stay off after Shizuku starts. |
| Repeatability | Repeat from the Settings subpage | The check starts at the Settings home page and passes a second time. |
| Driver failure | Remove a driver APK or keep another Tap driver session active | Companion reports the missing APK or refuses the check. |
| Retail startup | Start Shizuku using Wireless debugging on a physical phone, then repeat after reboot | Initial startup succeeds. The app reports Shizuku unavailable until it has been started again, then the check passes. |
| Retail network | Start on Wi-Fi, then leave Wi-Fi and use mobile data | The local Settings check still passes and Waze can resolve a route using mobile data. |
| Accessibility | Enable the service and run a deterministic two-step Settings check | One matching node is activated and a fresh read finds **Airplane mode**. |
| Accessibility | Revoke the service mid-run, change the foreground app, or return duplicate matching labels | The workflow stops or reports the ambiguous target before sending another action. |
| Waze | On a phone with Waze, provide a known home address and a known grocery store | The destination handoff opens Waze. The planned follow-on uses Waze's add-stop flow, confirms both places on screen, and requests a choice if the search is ambiguous. [Waze add-stop flow](https://support.google.com/waze/answer/6262564) |

The Waze route workflow should come next. Start with typed inputs, then add model-based place
selection and voice once the route can be set and verified on a real phone.
