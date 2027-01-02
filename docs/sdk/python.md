# Python + pytest

The Python client, `tap-e2e` (imported as `tap_e2e`), and the pytest plugin it registers. The
[Guide](../guide/selectors.md)'s examples are all in Python; this page covers what is specific
to the client: installing it, the plugin's fixtures and options, and using it from a script.
The [Python API reference](../reference/python/index.md) has every signature.

## Install

```bash
pip install https://github.com/NoamCohen48/tap/releases/download/v0.5.0/tap_e2e-0.5.0-py3-none-any.whl
```

Python 3.10 or newer. The [server](../guide/server.md) must be running (`tap start`), or let
the test run start it with `tap_manage_daemon = true`.

## A first test

```python
from tap_e2e import res, text

def test_opens_the_home_screen(tap_device):
    app = tap_device.app("com.shop")
    app.install("build/outputs/apk/debug/shop-debug.apk")
    app.cold_launch()                         # resolves the launcher activity, waits for its window
    app.wait(text("Welcome")).visible()       # only com.shop's nodes count
    app.element(res("search")).set_text("socks")
```

```bash
TAP_SERIALS=emulator-5554 pytest
```

## Collection reads

`app.elements(selector)` and `device.screen.elements(selector)` return a lazy, read-only
`Elements` collection. Each `texts()` or `snapshots()` call reads all current exposed matches
in one device command; `snapshots()` includes checkbox and other element state. See
[Reading a collection](../guide/elements.md#reading-a-collection-python) for examples, scope,
ordering, limits and consistency guarantees.

## Wi-Fi networks

On Android 11+, the Python SDK can query and scan for Wi-Fi networks on an attached device.
The Tap daemon uses its configured ADB connection for each operation.

```python
from tap_e2e import WifiSecurity

for point in device.wifi_access_points():    # Android's latest scan, which can be old
    print(point.ssid, point.signal_dbm, point.age_ms, point.security)
saved = device.saved_wifi_networks()         # including those out of range
device.scan_wifi()                           # request a scan and return immediately
fresh = device.scan_wifi(wait=True, timeout=15)  # the access points heard since
assert any(WifiSecurity.WPA3_PERSONAL in point.security for point in fresh)
```

A `WifiAccessPoint` has `ssid`, `bssid`, `frequency_mhz`, `signal_dbm`, `age_ms`, `security` and the raw
`capabilities`. A `SavedWifiNetwork` has `network_id`, `ssid` and `security`. Android does not print spaces
at the end of a name, so `ssid` never has them.

To switch networks, attach an unlocked device over USB ADB or a local emulator on the Tap daemon host:

```python
device.connect_wifi("Lab Wi-Fi")  # select a saved network visible in Android Settings
device.connect_wifi("Guest Wi-Fi", security=WifiSecurity.OPEN)
```

For WPA2 or WPA3 Personal, pass `WifiSecurity.WPA2_PERSONAL` or `WPA3_PERSONAL` and a `password`
from your secret source. `connect_wifi` waits up to `timeout` seconds to verify the SSID
after requesting the connection. Android keeps the saved profiles after detach. If Tap
enabled Wi-Fi for the connection, detach restores the original Wi-Fi switch state. Catch
`tap_e2e.WifiError` for Wi-Fi command failures and unverified results.

## Asyncio SDK

Use `AsyncTapClient` with a running Tap daemon from the same release and an app already
installed on the device. The client, connection, and device belong to the event loop that
opens them. The context managers release them on exit, including after task cancellation.

```python
from tap_e2e import AsyncTapClient, res, text


async def smoke():
    async with AsyncTapClient() as client:
        async with client.connect("async smoke") as connection:
            async with connection.attach_device("emulator-5554") as device:
                app = device.app("io.github.noamcohen48.tap.fixture")
                await app.cold_launch(".MainActivity")
                await app.element(res("view_button")).tap()
                await app.wait(text("View tapped"), timeout=5).visible()
                return await device.screenshot()
```

`await client.devices()` lists devices. To run workflows concurrently, attach distinct serials
and give each task its own device. Acquire multiple leases in serial order when waiting for
them. Each attachment accepts one command at a time, including reads and waits. A second
command raises `DeviceOperationInProgressError` before sending an RPC. Await dependent commands
in order. A read or a wait can be cancelled, for example by `asyncio.wait_for`, and the next
command runs. If a command that can change the device is cancelled, its outcome is unconfirmed:
detach and attach again before issuing more commands. Tap never replays input.

Device event streams can run alongside a command. Enter the stream's context before triggering
the event. The stream is ready when entry completes and closes when you leave the block.

```python
from tap_e2e import ToastShownEvent, res


async def save(app):
    async with app.device.events.stream(ToastShownEvent, package=app.package_name, timeout=10) as toasts:
        await app.element(res("toast_button")).tap()
        return await anext(toasts)
```

An open microphone also runs alongside commands, for as long as its block: `play` returns at
once, so the same task drives the app. Cancelling the task cuts the sound.

```python
async def voice_search(app):
    async with app.device.microphone("voice-recognition") as mic:
        await app.element(res("voice_search")).tap()
        mic.play("fixtures/order-a-pizza.wav")
    await app.wait(text("order a pizza"), timeout=10).visible()
```

[Listening](../guide/listening.md) and [recording](../guide/artifacts.md#recordings) work the
same way: `async with device.listen_audio() as listener:` then `await listener.hear(3)`, and
`async with device.record("checkout", audio="auto"):`.

If cancellation interrupts a dispatched attach and its result is unknown, Tap closes that
connection and all its device leases. Use separate connections on one client when acquisition
must be independently cancellable. If cleanup also fails after a primary exception, its
`tap_cleanup_errors` attribute holds the cleanup exceptions.

To use the async SDK in pytest, define a function-scoped fixture with `pytest-asyncio` and
run the test on the same loop. The built-in Tap fixtures below provide the synchronous SDK.

```python
import pytest
import pytest_asyncio
from tap_e2e import AsyncTapClient


@pytest_asyncio.fixture
async def async_device():
    async with AsyncTapClient() as client:
        async with client.connect("pytest smoke") as connection:
            async with connection.attach_device("emulator-5554") as device:
                yield device


@pytest.mark.asyncio
async def test_screenshot(async_device):
    assert (await async_device.screenshot()).width > 0
```

## Fixtures and marker

| Fixture | What it is |
|---|---|
| `tap_device` | a `Device` for the default role, attached before the test and detached after it |
| `tap_devices` | a dict role → `Device`, for the roles of `@pytest.mark.tap_devices(...)` |
| `tap_connection` | the `TapConnection` the devices are attached through |
| `tap_client` | the `TapClient` for the run |
| `tap_config` | the resolved options below |

```python
import pytest

@pytest.mark.tap_devices("sender", "receiver")
def test_delivers_a_message(tap_devices):
    sender = tap_devices["sender"].app("com.example.chat")
    ...
```

A role given as a keyword also says which devices may play it. The criteria come from the
server's device list (`client.devices()`, each entry's `properties`):

```python
@pytest.mark.tap_devices(device={"min_api": 33})           # the one default role
def test_per_app_language(tap_device): ...

@pytest.mark.tap_devices("sender", receiver={"emulator": False, "model_contains": "pixel"})
def test_delivers_to_a_phone(tap_devices): ...
```

| Criterion | Matches |
|---|---|
| `min_api`, `max_api` | the API level, inclusive |
| `emulator` | `True`: Android emulators only; `False`: everything else |
| `manufacturer` | `ro.product.manufacturer`, ignoring case |
| `model_contains` | a substring of `ro.product.model`, ignoring case |

A device whose properties the server could not read matches no criteria. When no available
device (or no combination of devices, one per role) fits, the test is skipped with a message
that lists what was there; an unknown criterion or a wrong type is a usage error.

How roles map to serials is on [Multi-device tests](../guide/multi-device.md). When a test
fails, the plugin saves its devices' [failure artifacts](../guide/artifacts.md#failure-artifacts)
under `tap-artifacts/<run-id>/tests/<test-id>/<attempt>/`, with
[run metadata, lifecycle events and a checksummed manifest](../guide/artifacts.md#run-records).
Each pytest worker writes its own run directory.

## Device-matrix execution

Listing several serials normally **distributes** tests: each test runs once, not once per
device. Choose matrix execution explicitly to check every test on every listed device:

```bash
TAP_SERIALS=emulator-5554,85e49002 pytest --tap-execution=matrix -v
```

With `test_login(tap_device)` and `test_logout(tap_device)`, this collects four executions:

```text
test_auth.py::test_login[device=emulator-5554]
test_auth.py::test_login[device=85e49002]
test_auth.py::test_logout[device=emulator-5554]
test_auth.py::test_logout[device=85e49002]
```

`--collect-only` lists the same IDs without contacting or starting the server. Matrix mode
requires an explicit, nonempty list of unique serials (`tap_serials` / `TAP_SERIALS`); it never
substitutes another device when the named one is busy or unavailable. Busy devices wait up to
`tap_acquire_timeout`; unavailable devices produce setup errors. Role criteria still apply:
incompatible pairs are collected and skipped with a reason. A skip is not successful coverage.

Tests using `tap_device`, `tap_devices`, or fixtures that depend on them are multiplied;
ordinary tests run once. Existing pytest parametrization combines with the device axis.
Single custom roles work too (`phone=<serial>` IDs). Multi-role tests are rejected in matrix
mode because sender/receiver combinations need a different policy; run those separately with
`--tap-execution=distribute` (for example in separate test modules).

Device identity appears in failure sections and JUnit XML `tap.device.<role>` properties,
including setup failures before attachment. The serial-bearing node IDs distinguish run
records and failure artifacts. Scoped attachments are reused only for the same target serial.
Neither execution policy starts parallel workers; pytest's normal execution order applies.

## Configuration

Each option is an ini value (`pytest.ini`, `pyproject.toml` `[tool.pytest.ini_options]`,
`setup.cfg`) or an environment variable; the environment wins. For execution policy,
`--tap-execution` overrides both.

| ini | Environment | Meaning | Default |
|---|---|---|---|
| `tap_serials` | `TAP_SERIALS` | comma-separated serials; distribution rotates role assignment, matrix runs each test on each serial | any device the server lists (matrix requires an explicit list) |
| `tap_execution` | `TAP_EXECUTION` | `distribute` = each test once; `matrix` = each single-role device test on every listed serial; `--tap-execution` overrides this | `distribute` |
| `tap_artifacts` | `TAP_ARTIFACTS` | run records and failure artifacts root | `tap-artifacts` |
| `tap_report` | `TAP_REPORT` | `on` = structured run records; `off` = legacy failure-artifact layout only | `on` |
| `tap_device_scope` | `TAP_DEVICE_SCOPE` | `function` = attach before each test, detach after it; `class` / `module` / `session` = keep the devices for the next test of the same class / module / run ([Reusing devices](#reusing-devices)) | `function` |
| `tap_capture` | `TAP_CAPTURE` | `onFailure` = `device.capture()` every device of a failed test into that directory, with the [screen of the failed step](../guide/artifacts.md#the-screen-when-a-step-failed); `off` = capture nothing, and attach with that evidence off | `onFailure` |
| `tap_screens` | `TAP_SCREENS` | comma-separated app packages: the server keeps the [screen every input was made on](../guide/artifacts.md#the-screen-around-every-input) in these apps, from which [Tap explorer](../explorer/index.md) draws a map; each input then waits while its screen is read | none |
| `tap_run_file` | `TAP_RUN_FILE` | `failed` = save each failed test that had a device as [one HTML file](../test/index.md#one-file) with its steps, screens, code and log; `all` = every test; the screens around every step are then kept, which slows the steps down. Pictures can show passwords | `off` |
| `tap_app_deaths` | `TAP_APP_DEATHS` | `fail` = a test whose watched app crashed or stopped responding (in the test or its fixtures), and no client took the death, fails with `AppDiedError`; `off` = no end-of-test check ([Crashes and ANRs](../guide/app-deaths.md#the-end-of-test-check); `@pytest.mark.tap_allow_app_death` per test) | `fail` |
| `tap_server` | `TAP_SERVER` | `host:port` of a running server | the one in `daemon.json` |
| — | `TAP_TOKEN` | bearer token for an explicit `TAP_SERVER` | the one in `daemon.json` |
| `tap_manage_daemon` | `TAP_MANAGE_DAEMON` | `true` = `tap start` before the first test, `tap stop` after the last one if that start created the server | `false` |
| `tap_acquire_timeout` | `TAP_ACQUIRE_TIMEOUT` | seconds to wait for a device another session holds | `300` |
| — | `TAP_BIN` | the `tap` executable `tap_manage_daemon` runs | the one of the `tap-daemon` package, then `tap` on `PATH` |
| — | `TAP_STATE_DIR` | state dir shared with the servers, of [any version](../guide/server.md#several-versions-on-one-machine) | `~/.tap` |

## Reusing devices

By default every test attaches its devices and detaches them afterwards, so each test starts
with a fresh driver session. Starting the driver is most of an attach's cost: about 1.2 s on an
emulator and 3.8 s on a mid-range phone (measured on an API 34 emulator and an API 29 Samsung),
per test. A suite can keep its devices instead:

```ini
# pytest.ini (or TAP_DEVICE_SCOPE=class)
[pytest]
tap_device_scope = class
```

Consecutive tests of the class (or module, or whole run) that declare the same roles then share
the attached devices, which are detached after the last of them. Nothing is reset between tests:
the app keeps whatever state the previous test left, so each test brings it where it needs it
(`cold_launch()`, `clear_data()`). Before each test a reused device is probed (`info()`, a few
milliseconds); one that stopped working (quarantined, driver lost, detached by the test) is
detached and a fresh one attached. Failure artifacts are still captured per test.

## Without pytest

A client connects to the server, then attaches each device it needs:

```python
from tap_e2e import TapClient, text

with TapClient.create().connect("smoke") as connection:
    with connection.attach_device("emulator-5554") as device:
        app = device.app("com.shop")
        app.cold_launch()
        print(app.element(text("Welcome")).exists())
```

`connect` opens the connection's liveness stream before it returns, so if the process dies the
server notices the stream closing and frees its devices. If the stream ends while the process
lives (the server restarted), the connection becomes unusable: further attaches and device calls
fail at once, and a new `connect` is needed. The pytest plugin does that for you on the next
test.

`tap_e2e.start_daemon()` / `stop_daemon()` start and stop the server from code, and report
whether the call started it ([Who starts it](../guide/server.md#who-starts-it)).

## Timeouts and session options

Timeouts are per device: `Timeouts(action=10.0, wait=10.0, lifecycle=30.0, poll_interval=0.1)`
(seconds) is the default, and every method also takes an explicit `timeout`. Pass them, and the
session options, to `connection.attach_device(serial, ...)`:

| Argument | Meaning |
|---|---|
| `timeouts` | a `Timeouts` for this device |
| `skip_driver_install` | assume the server's driver is already installed (CI images with a pre-provisioned driver) |
| `driver_start` | `"auto"` (default): verified clean process reuse when the server enables it, otherwise cold; `"cold"`: fresh instrumentation, stopped on detach. Independent of installation |
| `wait_for_device` | seconds to wait for a device another session holds; zero (the default) fails at once with `DeviceBusyError` |

The pytest plugin uses the defaults; override them from a script or a custom fixture. The
driver itself is the server's: clients cannot pick one per attach.

[Runtime reuse](../guide/server.md#driver-runtime-reuse) reduces
startup cost without sharing test sessions: generations, credentials and restoration remain
per attachment. `device.driver_reused` reports whether a new attachment reused the process;
`None` means provenance is unavailable (an older server or a resumed held-connection handle).
Class/module/session device scope is different: it retains the entire attachment and its state.

## Held connections and screen snapshots

These are for scripts and tools that drive a device over several processes, such as a coding
agent exploring an app one command at a time ([Tap agent](../agent/index.md) is built on them).
Tests should not use them. They are in the Python client only.

A normal connection lasts as long as the process that opened it. A *held* connection stays
alive in the server after the process exits. It ends when some process closes it, when no call
has named it for `hold` seconds, or when the server stops. A later process finds it by name, and
gets back the devices attached to it without attaching them again:

```python
from tap_e2e import TapClient

# first process
connection = TapClient.create().connect("explore", hold=15 * 60)
connection.attach_device("emulator-5554")

# any later process
connection = TapClient.create().resume("explore")
(device,) = connection.attached_devices()
snapshot = device.screen_snapshot()
for node in snapshot.nodes:
    print(node.ref, node.class_name, node.text, node.selector)
device.screen.element(device.resolve_ref("e7")).tap()
connection.close()  # ends it for everyone; leave it open for the next process
```

Only one held connection can have a given name at a time. The idle clock restarts with every
call on the connection or its devices. A crashed process leaves the devices attached until the
connection's hold time runs out, which is why tests keep the default.

`screen_snapshot()` returns the visible screen, taken from the diagnostic hierarchy dump. Each
node has a ref (`e7`) and, when one exists, a selector that matched only that node at snapshot
time. It also has a `change` value saying whether it was added since the previous snapshot of
that device; nodes that disappeared are listed in `removed`. A ref keeps pointing at the same
node from one snapshot to the next, and is never given to a different node. A ref only names a
selector, so acting on it still goes through the normal rule: the device must find exactly one
match at the moment of the action. `screen_snapshot(selector_candidates=True)` also fills each
node's `candidates`: every selector that matched only that node, best first (the first is
`selector`), each with its `SelectorKind` (`PLAIN`, `COMBINED`, `ANCESTOR` or `BY_INDEX`), for
tools that let a person choose between them.

Field state is available as `showing_hint`, `content_invalid` and `error`. When `showing_hint`
is true, `text` is the displayed hint, not a typed value. `content_invalid` and `error` report
the validation state the app exposed to accessibility (for example, `TextView.setError`).
`web` is true for a node of a [web page](../guide/web-views.md).
These fields do not change a node's ref or its `change` value.

Each node also says which window it is in: `window_index`, `window_package` and `window_kind`, a
`WindowKind` the server decides for every client (`APPLICATION`, `INPUT_METHOD` for the soft
keyboard, `STATUS_BAR` and `NAVIGATION_BAR` for the system bars, `SYSTEM` for the shade, the
volume panel and system dialogs, …). Use it to leave the keyboard or the bars out of what you
look at instead of guessing from a package or a size. The snapshot also carries the display's
`display_width`, `display_height` and `density_dpi` as they were when it was taken.

## The event log

`connection.event_log()` returns what the connection did on its devices, in order: every
command except the diagnostic device-info and hierarchy queries, and every app call that
changes the device (install, uninstall, force-stop, clear data, grant, launch, cold launch).
Each `LoggedEvent` has the call (`command` or `app`) and its outcome (`error` or `failure`) as
the server API's messages in proto3 JSON, so any language can read it; `to_dict()` gives a
JSON-ready form. A command appears with the selector it sent, so a tap on a ref shows the
selector the ref stood for. The server keeps each connection's last 2000 events, until the
connection ends. This is a bounded live diagnostic API, not durable export. For the kept,
redacted history after release/restart, use `client.history.read(connections=[connection_id])`
or `client.history.read(recording=recording)`, optionally `logs=True`. The returned
`HistoryPage` provides `.text`, `.to_dict()` and `.to_json()` without writing a file or invoking
a CLI. See [history after the script](../guide/logs.md#history-after-the-script).

```python
log = connection.event_log()
for event in log.events:
    print(event.seq, event.command or event.app, "ok" if event.ok else event.error or event.failure)
```
