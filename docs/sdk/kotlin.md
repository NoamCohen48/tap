# Kotlin + JUnit 5

The Kotlin client (`tap-client`) and its JUnit 5 extension (`tap-junit5`). Every call that
talks to a device is `suspend`; building selectors is not. The [Guide](../guide/selectors.md)
shows each feature in Python; [The guide in Kotlin](#the-guide-in-kotlin) below has the same
examples in Kotlin, and the [Kotlin API reference](../reference/kotlin.md) has every signature.

## Read retained daemon history

`client.history` reads retained calls, crashes, markers and optional device logs, including
after the attachment ends. It uses the daemon's retention policy and needs no test scope.

```kotlin
val page = client.history.read(
    HistoryQuery(
        selection = HistorySelection(connectionIds = listOf(connectionId)),
        from = HistoryBound.Marker("checkout"),
        includeLogs = true,
        logFilter = HistoryLogFilter(minPriority = LogPriority.WARN),
    ),
)
for (entry in page.entries) println(entry.payload)
```

Use `client.history.pages(query)` to stream all pages or `resume(cursor)` to continue a
previous read. Use `startRecording` and `stopRecording` to keep a selected connection's
history past normal retention. See [device logs and history](../guide/logs.md).

## Install

The Maven artifacts live in this repository's GitHub Packages registry; reads need a token with
`read:packages`. With the [all-in-one download](../download.md), Gradle reads them from a local
Maven repository instead and needs no token.

```kotlin
repositories {
    maven("https://maven.pkg.github.com/NoamCohen48/tap") {
        credentials {
            username = providers.gradleProperty("gpr.user").orNull ?: System.getenv("GITHUB_ACTOR")
            password = providers.gradleProperty("gpr.token").orNull ?: System.getenv("GITHUB_TOKEN")
        }
    }
}

dependencies {
    testImplementation("io.github.noamcohen48.tap:tap-junit5:0.5.0")   // brings tap-client
    testImplementation("org.junit.jupiter:junit-jupiter:5.13.4")
}

tasks.test {
    useJUnitPlatform()
    providers.gradleProperty("tap.serials").orNull?.let { systemProperty("tap.serials", it) }
}
```

The [server](../guide/server.md) must be running (`tap start`), or let the test run start it
with `tap.manageDaemon=true`.

## A first test

```kotlin
import io.github.noamcohen48.tap.junit5.TapTest
import io.github.noamcohen48.tap.junit5.tapTest
import io.github.noamcohen48.tap.sdk.*
import org.junit.jupiter.api.Test
import java.nio.file.Path

@TapTest
class SmokeTest {
    @Test
    fun opensTheHomeScreen(device: Device) {
        tapTest {
            val app = device.app("com.shop")
            app.install(Path.of("build/outputs/apk/debug/shop-debug.apk"))
            app.coldLaunch()                             // resolves the launcher activity, waits for its window
            app.await(text("Welcome")).visible()         // only com.shop's nodes count
            app.element(res("search")).setText("socks")
        }
    }
}
```

```bash
./gradlew test -Ptap.serials=emulator-5554
```

`@TapTest` attaches a device before each test, injects it as the `Device` parameter, detaches
it afterwards, and on failure writes a screenshot, hierarchy dump, device info and driver log
under `build/tap-artifacts/<run-id>/tests/<test-id>/<attempt>/`, with
[run metadata, lifecycle events and a checksummed manifest](../guide/artifacts.md#run-records).

!!! note "Why `tapTest { ... }`"

    Every test body runs inside `tapTest { ... }`, the bridge onto the per-test coroutine
    scope the extension owns. `Device`, `App` and `Element` calls are `suspend`; building
    selectors (`text(...)`, `res(...)`) is not. Calls outside `tapTest`, or from `GlobalScope`,
    fail with `TapUsageException`, so a JUnit timeout or a failing sibling cancels in-flight
    calls. `fun x(device: Device) = tapTest { ... }` works too, since `tapTest` returns `Unit`.
    `@BeforeEach` and `@AfterEach` methods take a `Device` and use `tapTest` the same way, and an
    `@AfterEach` still can after the test failed; a failure in either saves the same artifacts
    as a failing test. `@BeforeAll` and `@AfterAll` have no devices.

## Configuration

Read once per JVM from system properties, falling back to environment variables of the same
name with camelCase and dots turned into underscores, upper-cased (`tap.artifactsDir` →
`TAP_ARTIFACTS_DIR`, `tap.device.sender` → `TAP_DEVICE_SENDER`):

| Property | Meaning | Default |
|---|---|---|
| `tap.serials` | comma-separated serials to use; roles map to them in order, starting one device further on per test ([details](../guide/multi-device.md#which-serial-plays-which-role)) | any device the server lists |
| `tap.device.<role>` | pin one role to a serial (must be in `tap.serials` when that is set) | — |
| `tap.artifactsDir` | run records and failure artifacts root | `build/tap-artifacts` |
| `tap.report` | `on` = structured run records; `off` = legacy failure-artifact layout only | `on` |
| `tap.capture` | `onFailure` = `device.capture()` every device of a failed test into the artifacts root, with the [screen of the failed step](../guide/artifacts.md#the-screen-when-a-step-failed); `off` = capture nothing, and attach with that evidence off | `onFailure` |
| `tap.screens` | comma-separated app packages: the server keeps the [screen every input was made on](../guide/artifacts.md#the-screen-around-every-input) in these apps, from which [Tap explorer](../explorer/index.md) draws a map; each input then waits while its screen is read | none |
| `tap.appDeaths` | `fail` = a test whose watched app crashed or stopped responding (in the test or its `@BeforeEach` / `@AfterEach`), and no client took the death, fails with `AppDiedException`; `off` = no end-of-test check ([Crashes and ANRs](../guide/app-deaths.md#the-end-of-test-check); `@AllowAppDeath` per test or class) | `fail` |
| `tap.acquireTimeoutSeconds` | how long to wait for a device another session holds | `300` |
| `tap.server` | `host:port` of a running server | the one in `daemon.json` |
| `tap.token` | bearer token for an explicit `tap.server` | the one in `daemon.json` |
| `tap.manageDaemon` | `true` = `tap start` before the first test, `tap stop` after the last one if that start created the server | `false` |
| `tap.bin` | the `tap` executable `tap.manageDaemon` runs | `TAP_BIN`, then `PATH` |

Gradle passes them with `systemProperty(...)` on the test task; a common pattern forwards `-P`
properties:

```kotlin
tasks.test {
    useJUnitPlatform()
    listOf("tap.serials", "tap.server", "tap.manageDaemon", "tap.bin").forEach { key ->
        providers.gradleProperty(key).orNull?.let { systemProperty(key, it) }
    }
}
```

## Reusing devices

By default every test attaches its devices and detaches them afterwards, so each test starts
with a fresh driver session. Starting the driver is most of an attach's cost: about 1.2 s on an
emulator and 3.8 s on a mid-range phone (measured on an API 34 emulator and an API 29 Samsung),
per test. A class can keep its devices instead:

```kotlin
@TapTest(deviceLifetime = DeviceLifetime.PER_CLASS)
class CheckoutTest { ... }
```

Consecutive tests of the class that declare the same roles then share the attached devices,
which are detached after the last of them. Nothing is reset between tests: the app keeps
whatever state the previous test left, so each test brings it where it needs it
(`coldLaunch()`, `clearData()`). Before each test a reused device is probed (`info()`, a few
milliseconds); one that stopped working (quarantined, driver lost, detached by the test) is
detached and a fresh one attached. Failure artifacts are still captured per test.

## Without JUnit

The client works from any coroutine. A client connects to the server, then attaches each device
it needs:

```kotlin
runBlocking {
    TapClient.create().use { client ->           // resolves tap.server / daemon.json
        client.connect("smoke").use { connection ->
            connection.attach("emulator-5554") { device ->
                val app = device.app("com.shop")
                app.coldLaunch()
                println(app.element(text("Welcome")).exists())
            }
        }
    }
}
```

`use { }` closes the client and the connection after the block; `attach(serial) { }` attaches,
runs the block and always detaches. A failure in the block wins, and a close or detach failure
after it is added as suppressed. `attach` provides the `tapScope` device calls need. For
handles that outlive one block, `connection.attachDevice(...)` inside `tapScope { ... }` with
`device.detach()` in a `finally` does the same by hand.

`connect` opens the connection's liveness stream before it returns, so if the process dies the
server notices the stream closing and frees its devices. If the stream ends while the process
lives (the server restarted), the connection becomes unusable: further attaches and device calls
fail at once, and a new `connect` is needed. The JUnit extension does that for you on the next
test.

`TapDaemonProcess.start()` / `stop()` start and stop the server from code, and report whether
the call started it ([Who starts it](../guide/server.md#who-starts-it)).

### Join a tap-agent session

Run `tap-agent attach emulator-5554` in the default `agent` session, then run a Kotlin program
configured for the same daemon. Resume the held connection by name and select a device already
attached to it. The script closes its own client when it finishes, and tap-agent can continue
using the same device.

```kotlin
@OptIn(ExperimentalTapApi::class)
fun main() = runBlocking {
    TapClient.create().use { client ->
        val connection = client.resume("agent-shop-3f9a1c") // the name `tap-agent attach` printed
        val device = connection.attachedDevices().single { it.serial == "emulator-5554" }
        tapScope { device.pressBack() }
    }
}
```

Kotlin can also open a held connection with `client.connect("agent", hold = 15.minutes)` and
list connections with `client.connections()`. Calls naming a held connection reset its idle
timeout. Closing the connection or detaching a device takes effect for every process that
uses it. Calls from a Kotlin script appear in the session's Tap history.

## Timeouts and session options

Timeouts are per device, not global: `Timeouts(action = 10.seconds, wait = 10.seconds,
lifecycle = 30.seconds, pollInterval = 100.milliseconds)` is the default, and every method also
takes an explicit `timeout`. With the client directly, pass `Timeouts` and `DeviceOptions` to
`connection.attach(serial, timeouts, options) { device -> ... }` or
`connection.attachDevice(...)`:

| `DeviceOptions` | Meaning |
|---|---|
| `skipDriverInstall` | assume the server's driver is already installed (CI images with a pre-provisioned driver) |
| `driverStart` | `DriverStart.AUTO` (default): verified clean process reuse when enabled by the server, otherwise cold; `DriverStart.COLD`: fresh instrumentation, stopped on detach |
| `waitForDevice` | how long to wait for a device another session holds; zero (the default) fails at once with `DeviceBusyException` |

The JUnit extension uses the defaults. The driver itself is the server's: clients cannot pick
one per attach. [Runtime reuse](../guide/server.md#driver-runtime-reuse)
is independent of installation and does not share a test session: generations, credentials and
restoration remain per attachment. `device.driverReused` reports actual process reuse; `null`
means an older server or resumed handle did not provide startup provenance. `PER_CLASS` device
lifetime is different: it retains the entire attachment and its changed state.

## Multi-device tests

```kotlin
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

@TapTest
class ChatTest {
    @Test
    @TapDevices("sender", "receiver")
    fun deliversAMessage(devices: Devices) {
        tapTest {
            val sender = devices["sender"].app("com.example.chat")
            val receiver = devices["receiver"].app("com.example.chat")
            coroutineScope {
                awaitAll(
                    async { sender.coldLaunch() },
                    async { receiver.coldLaunch() },
                )
            }
            sender.element(res("compose")).setText("hi")
            sender.element(text("Send")).tap()
            receiver.await(text("hi"), timeout = 20.seconds).visible()
        }
    }
}
```

`@TapDevices` goes on the method or the class. With a single default role the parameter is just
`device: Device`; `@TapDevice("receiver") device: Device` injects one named role. Use
`coroutineScope` + `async`/`awaitAll` for concurrent phases; a failing sibling cancels the
other's in-flight call. `DeviceBarrier(2)` is only for genuinely simultaneous phases (neither
side proceeds until both arrive). `awaitAll` takes the deferreds:
`coroutineScope { async { } async { } }.awaitAll()` does not compile, because the block's value
is only the last `Deferred`.

`@RequireDevice` says which devices may play a role. The criteria come from the server's device
list (`client.devices()`, each entry's `properties`):

```kotlin
@Test
@RequireDevice(minApi = 33)                                      // the one default role
fun perAppLanguage(device: Device) = tapTest { ... }

@Test
@TapDevices("sender", "receiver")
@RequireDevice(role = "receiver", kind = DeviceKind.PHYSICAL, modelContains = "pixel")
fun deliversToAPhone(devices: Devices) = tapTest { ... }
```

| Part | Matches |
|---|---|
| `minApi`, `maxApi` | the API level, inclusive |
| `kind` | `DeviceKind.EMULATOR`: Android emulators only; `PHYSICAL`: everything else |
| `manufacturer` | `ro.product.manufacturer`, ignoring case |
| `modelContains` | a part of `ro.product.model`, ignoring case |

It goes on the method or the class, once per role; a method's annotation replaces its class's
for the same role, and a method naming a role it does not declare is an error. A device whose
properties the server could not read fits no criteria, and a role pinned with `tap.device.<role>`
must fit too. When no available device (or no combination of devices, one per role) fits, the
test is skipped before anything is attached, with a message that lists what was there.

From the client by hand: `connection.availableSerials()` to look, then
`connection.attachDevice(serial, options = DeviceOptions(waitForDevice = 60.seconds))` to open.
How roles map to serials and why sessions cannot deadlock is on
[Multi-device tests](../guide/multi-device.md).

## The guide in Kotlin

Each section below is one [Guide](../guide/selectors.md) page's examples, in Kotlin. Names are
the Python ones in camelCase, `app.wait(...)` is `app.await(...)`, timeouts are `Duration`s
(`20.seconds`), paths are `java.nio.file.Path`, and each Python `…Error` is a Kotlin
`…Exception`.

### Selectors

From [Selectors](../guide/selectors.md). Kotlin combines selectors with the infix `or` and `and`
where Python uses `|` and `&`.

```kotlin
import io.github.noamcohen48.tap.sdk.*

val app = device.app("com.shop")
app.element(res("buy_button")).tap()             // com.shop:id/buy_button
app.element(text("Add to cart").clickable()).tap()
app.element(className("android.widget.EditText").andHint("Search"))
    .setText("socks")

// the permission button, whichever wording this Android version uses
val allow = text("Allow") or
    text("Allow only while using the app") or
    text("While using the app")
device.screen.element(allow).tap()
// both on the same node
app.element(text("Add") and clickable()).tap()

// "Sign in" or an all-caps "SIGN IN"
app.element(text("Sign in", ignoreCase = true)).tap()

// refinements: the same selector as `text("Add") and clickable()`, shorter
app.element(text("Add").clickable()).tap()
// an unchecked checkbox labelled "Remember me"
text("Remember me").checkable().checked(false)

// the "Delete" button inside the row whose title is "Socks"
val row = className("android.view.ViewGroup").hasDescendant(text("Socks"))
app.element(row.descendant(text("Delete"))).tap()

app.element(text("Add").first()).tap()           // first in accessibility order
app.element(className("Button").at(2)).tap()     // third in accessibility order
```

### App or screen

From [App or screen](../guide/app-or-screen.md).

```kotlin
val shop = device.app("com.shop")
shop.element(res("search")).setText("socks")      // com.shop's search field only
device.screen.await(text("Allow")).visible()      // whoever owns it

device.app("com.google.android.permissioncontroller")
    .element(resId("com.android.permissioncontroller", "permission_allow_button"))
    .tap()
```

### Elements and text

From [Elements and text](../guide/elements.md).

```kotlin
val email = app.element(res("email"))
email.setText("user@example.com")
email.await().textEquals("user@example.com")

app.element(text("Shipping")).performAction(StandardAction.EXPAND)
app.element(res("message_row").first()).performCustomAction("Archive")
app.element(res("volume")).setProgress(7f)
```

### Gestures

From [Gestures](../guide/gestures.md).

```kotlin
val results = app.element(res("results"))
results.scrollUntil(text("Wool socks"), timeout = 30.seconds).tap()
app.element(res("carousel")).swipe(Direction.UP)

app.element(res("card")).dragTo(res("done_column"))
app.await(text("Moved to Done")).visible()

app.element(text("Delete photo?")).tapOutsidePanel()
app.await(text("Delete photo?")).gone()
```

### Waits

From [Waits](../guide/waits.md). `awaitUntil` takes the condition as a trailing lambda; both lambdas
are `suspend`.

```kotlin
app.await(text("Order placed")).visible()
app.await(res("pay")).enabled().tap()
app.await(res("pay")).until(enabled() and text("Pay")).tap()
app.await(res("spinner"), timeout = 30.seconds).gone()

app.await(res("cart_title")).reachable()                  // on top: nothing covers it
val onTop = app.element(res("cart_title")).isReachable()  // the same, without waiting

device.awaitUntil(
    "order visible in the admin API",
    timeout = 20.seconds,
    observe = { admin.lastOrder()?.status },   // shown in the timeout message
) {
    admin.lastOrder()?.status == "PLACED"
}

for (digit in "4711") app.element(text("$digit")).tap(fast = true)   // on a screen at rest
```

### Keys, screen and rotation

From [Keys, screen and rotation](../guide/device-control.md).

```kotlin
device.openQuickSettings()
device.screen.await(desc("Wi-Fi")).visible()
device.pressBack()

device.setOrientation(Orientation.LANDSCAPE)
app.await(res("two_pane")).visible()
device.setDisplayRotation(DisplayRotation.RIGHT)
device.unfreezeRotation()   // optional: detach restores the device's own settings anyway
```

### App lifecycle

From [App lifecycle](../guide/app-lifecycle.md). Intent extras are a `Map<String, Any>`; a Kotlin
`Long` is sent as a long, so no wrapper is needed.

```kotlin
@Test
fun survivesAKill(device: Device) {
    tapTest {
        val app = device.app("com.shop")
        val first = app.coldLaunch()
        app.element(text("Add to cart")).tap()
        app.forceStop()
        val second = app.coldLaunch()
        assertNotEquals(first.pid, second.pid)
        app.await(text("1 item")).visible()
    }
}

app.coldLaunch(".DetailActivity", extras = mapOf("item_id" to 42L, "preview" to true))
```

### Permissions

From [Permissions](../guide/permissions.md).

```kotlin
app.grantPermission("android.permission.CAMERA")

app.element(text("Take photo")).tap()
val prompt = device.awaitPermissionPrompt()
val allow = if (PermissionChoice.ALLOW_FOREGROUND_ONLY in prompt.choices) {
    PermissionChoice.ALLOW_FOREGROUND_ONLY // Android 11+: "While using the app"
} else {
    PermissionChoice.ALLOW
}
device.choosePermission(allow)
app.await(text("Camera ready")).visible()

device.choosePermission(PermissionChoice.ALLOW_FOREGROUND_ONLY, LocationAccuracy.APPROXIMATE)
```

### Device conditions

From [Device conditions](../guide/device-conditions.md). `setSystemLocales` takes a `List` or the
locales as arguments.

```kotlin
device.setAnimations(false)
device.setDarkMode(true)
device.setFontScale(1.3f)
app.launch()
app.await(text("Large text")).visible()
assertFalse(device.info().animationsEnabled)

device.setSystemLocales("de-DE", "en-US")
device.setNetwork(wifi = false, mobileData = false) // offline, without airplane mode
device.setLocation(48.8584, 2.2945, accuracyM = 5f)
```

### Notifications and toasts

From [Notifications and toasts](../guide/notifications.md). The match arguments are named:
`title = …`, `text = …`.

```kotlin
app.element(res("save")).tap()
assertEquals("Saved", app.awaitToast().text)

app.element(res("send")).tap()
val message = app.awaitNotification(title = "New message")
assertEquals(listOf("Mark as read"), message.actions)
device.openNotification(title = "New message", packageName = app.packageName)
assertEquals("com.example.chat.ConversationActivity", device.foregroundActivity()?.className)
device.dismissNotification(title = "Syncing", packageName = app.packageName)
```

### Files and the gallery

From [Files and the gallery](../guide/files.md). Sources are a `Path` or a `ByteArray`; `pullFile`
returns a `ByteArray`, or writes a `Path` you pass.

```kotlin
device.pushFile("/sdcard/Download/invoice.pdf", Path.of("fixtures/invoice.pdf"))
val photo = device.addMedia(Path.of("fixtures/cat.jpg"))  // "/sdcard/Pictures/Tap/cat.jpg"
device.addMedia("chart.png", pngBytes)                     // bytes need a file name
app.grantPermission("android.permission.READ_MEDIA_IMAGES")

val log = device.pullFile("/sdcard/Android/data/com.example.shop/files/log.txt").decodeToString()
device.pullFile("/data/local/tmp/trace.txt", Path.of("out/trace.txt"))
```

### Contacts, calendar, calls and messages

From [Contacts, calendar, calls and messages](../guide/device-data.md). Times are `Instant`; a `LocalDate`
makes an all-day event. Each kind has `create`, `list`, `update` and
`delete`, and detach deletes what was created.

```kotlin
val ann = device.data.contacts.create("Ann Lee", phones = listOf(ContactPhone("+15550100", ContactPointType.WORK)))
device.data.calendarEvents.create("Stand-up", Instant.now().plus(2, ChronoUnit.HOURS), reminderMinutes = listOf(10))
device.data.calls.create("+15550100", PhoneCallType.MISSED, name = "Ann Lee")
device.data.messages.create("BANK", "Your code is 1234")
check(device.data.contacts.list().first { it.id == ann.id }.addedByTap)
device.data.contacts.update(ann, name = "Ann Cohen")  // the rest stays
device.data.contacts.delete(ann)  // before detach
```

### Audio into the microphone

From [Audio into the microphone](../guide/microphone.md). `device.microphone(preset)` runs its
block once apps hear the injected input. In it, `play` takes a `Path` (a 16-bit PCM WAV), a
`ByteArray` (48 kHz stereo 16-bit PCM, see `MicrophonePcm`) or a `Flow<ByteArray>` of such chunks,
and returns a `Playback` at once; `write` suspends at the device's pace. The block returns its
last value after everything played. An exception, a cancellation or `detach()` cuts the sound.

```kotlin
device.microphone(MicrophonePreset.VOICE_RECOGNITION) {
    app.element(res("voice_search")).tap()
    play(Path.of("fixtures/order-a-pizza.wav")) // in the background
    app.element(res("listening")).await()
}
app.element(res("query")).await().textEquals("order a pizza")

// Play one thing and wait until it was heard.
device.injectMicrophone(Path.of("fixtures/order-a-pizza.wav"), MicrophonePreset.VOICE_RECOGNITION)
device.injectMicrophone(synthesizer.stream("turn on the lights"), MicrophonePreset.VOICE_RECOGNITION)

// Played by the server, with no block to keep open.
device.startMicrophone(Path.of("fixtures/hold-music.wav"))
println(device.microphoneStatus().played)
device.stopMicrophone()
```

### Performance

From [Performance](../guide/performance.md). Intervals are `Duration`s; `capturePerformance`
returns the capture when the block ends (and stops it, keeping the block's failure, if the block
throws).

```kotlin
val capture = app.capturePerformance(memoryInterval = 2.seconds, processInterval = 200.milliseconds) {
    app.element(text("Feed")).swipe(Direction.UP)
    app.element(text("Feed")).swipe(Direction.UP)
}
val summary = checkNotNull(capture.frameSummary())
assertTrue(summary.p90 < 16.milliseconds) // your budget, not Tap's

val stepCapture = capture.between(step.startedMonotonicNs, step.finishedMonotonicNs)

val timing = app.coldLaunch().launchTiming
println("${timing?.launchState} ${timing?.totalTime}") // e.g. COLD 812ms
val drawn = timing?.let { app.awaitFullyDrawn(it, timeout = 10.seconds) } // null without reportFullyDrawn()
println("${drawn?.activity} ${drawn?.duration}")
println(capture.displayRefresh.map { it.refreshRateHz })

val heap = app.dumpHeap(Path.of("build/heap/after-feed.hprof"), collectGarbage = true) // debuggable app
```

A system trace saves a Perfetto trace file; `maxDuration` is a `Duration`, and
`startSystemTrace(configText)` takes your own Perfetto text config.

```kotlin
val trace = device.systemTrace(Path.of("build/traces/feed.perfetto-trace"), appPackages = listOf("com.example.app")) {
    app.element(text("Feed")).swipe(Direction.UP)
}
println("${trace.path} ${trace.sizeBytes}")
```

`nativeHeapPackages` adds a native heap profile of those apps (Android 10+, sampled every
`nativeHeapSamplingBytes`) and `javaHeapPackages` their Java heap graph (Android 11+); both need
a profileable or debuggable app.

A CPU profile samples the app with simpleperf (`perf.data`) or traces its methods with ART
(`.trace`); both need a profileable or debuggable app.

```kotlin
val profile = app.cpuProfile(Path.of("build/profiles/feed.perf.data"), maxDuration = 30.seconds) {
    app.element(text("Feed")).swipe(Direction.UP)
}
println(profile.profilerOutput) // ... Samples recorded: 8121 ...
val methods = app.methodTrace(Path.of("build/profiles/feed.trace")) { app.element(text("Feed")).swipe(Direction.UP) }
```

The server analyses saved traces, profiles and heap dumps (`connection.analysis`; trace analysis
needs `tap start --trace-processor`, profile reports `tap start --simpleperf`):

```kotlin
val analysis = device.ownerConnection.analysis
val result = analysis.trace(trace.path, startups = true, framesOf = listOf("com.example.app"))
val launch = result.startups.first { it.packageName == "com.example.app" }
println("${launch.startupType} ${launch.durationNs / 1_000_000} ms")
val janky = result.frames.getValue("com.example.app").filter { it.janky }
val slowest = analysis.trace(trace.path, sql = listOf("SELECT name, dur FROM slice ORDER BY dur DESC LIMIT 5")).sql[0].asMaps()

val leaks = analysis.leaks(heap.path)
leaks.applicationLeaks.forEach { println("${it.shortDescription} ${it.retainedHeapBytes}\n${it.traces[0]}") }
val classes = analysis.trace(heap.path, heapClasses = HeapClassesQuery()).heapClasses
val report = analysis.cpuProfile(profile.path, mainThreadOnly = true)
report.functions.take(10).forEach { println("${100 * it.selfEventCount / report.eventCount}% ${it.name}") }
// A minified build: its mapping.txt restores the names.
val original = analysis.leaks(heap.path, mapping = Path.of("app/build/outputs/mapping/release/mapping.txt"))
```

### Listening to device audio

From [Listening to device audio](../guide/listening.md). `listenAudio(source)` runs its block once
the capture runs and returns the block's value. `source` is an `AudioSource`, `format` an
`AudioFormat.Pcm(sampleRate, channels)` or `AudioFormat.Opus`.

```kotlin
val heard = device.listenAudio {
    app.element(res("play")).tap()
    hear(3.seconds)
}
assertFalse(heard.isSilent())
heard.save(Path.of("build/heard.wav"))

val now = device.hear(duration = 3.seconds) // a sound that already plays

device.listenAudio(format = AudioFormat.Pcm(16_000, 1)) {
    app.element(res("read_aloud")).tap()
    println(recognizer.transcribe(hear(5.seconds).pcm))
}

device.listenAudio(AudioSource.MIC, duration = 10.minutes) { save(Path.of("build/call.wav")) }
device.listenAudio { packets.take(500).collect { meter.feed(it.data) } }
```

### Screenshots and artifacts

From [Screenshots and artifacts](../guide/artifacts.md).

```kotlin
val shot = device.screenshot()
println("${shot.width}x${shot.height}")
shot.save(Path.of("build/shots/login.png"))
device.screenshot(format = ImageFormat.JPEG).save(Path.of("build/shots/login.jpg")) // quicker, but lossy

val capture = device.capture()
capture.saveTo(Path.of("build/evidence/after-login"))
capture.failures.forEach { (part, why) -> println("no $part: ${why.message}") }

val recording = device.record(Path.of("build/recordings/checkout"), audio = AudioSource.AUTO) {
    app.element(res("pay")).tap()
}
println("${recording.path} ${recording.audioLevel}")

device.startRecording(name = "whole-test") // or in two calls
device.stopRecording(Path.of("build/recordings/whole-test.mp4"), name = "whole-test")
```
