# Getting started

This page takes you from nothing to a passing test. The guide's examples are in Python; for
Kotlin, follow [Kotlin + JUnit 5](../sdk/kotlin.md) after starting the server.

!!! info "Before you start"

    - An Android device or emulator with **API 26 or newer**, visible to `adb devices`.
    - **Linux x86-64 or macOS on Apple silicon** for the native `tap` binary, or any OS with
      **JDK 17+** for the JVM build.
    - **Python 3.10+** and pytest, or a Gradle project with JUnit 5 for Kotlin.

## Run the bundled sample

Download and extract the zip for your system from the [Download page](../download.md).
Open a terminal inside the extracted directory. If it contains a `quickstart/` directory,
you can run the sample below. For older bundles, continue to
[Use Tap with your own app](#use-tap-with-your-own-app).

On Linux or macOS, run:

```bash
./install.sh --prefix "$PWD/install" --venv "$PWD/.venv"
export PATH="$PWD/install/bin:$PATH"
tap start
tap status

export TAP_SERIALS=emulator-5554
adb -s "$TAP_SERIALS" install -r quickstart/fixture-app-debug.apk
.venv/bin/python -m pip install pytest
.venv/bin/python -m pytest -q quickstart/test_first_tap.py
```

Replace `emulator-5554` with the serial shown by `adb devices`. On Windows, follow the
bundle's manual server and Python setup in `INSTALL.md`, set `TAP_SERIALS` for your shell,
and run the same `adb install` and pytest commands with Python from your virtual environment.

The test opens the fixture app, taps **Tap View**, and waits for **View tapped**. To see
what a failure looks like, change the expected text in `quickstart/test_first_tap.py` and run
pytest again. Open `tap-artifacts/` for the screenshot, hierarchy, and logs. Run `tap stop`
when you're done.

## Use Tap with your own app

If you already started Tap from the bundle, install the Python wheel into your project's
virtual environment and skip to [Write a test](#3-write-a-test).

```bash
python -m pip install /path/to/extracted/bundle/python/tap_e2e-*.whl pytest
```

## 1. The server

The server is a single executable that owns ADB and the devices for the whole machine. Pick
one:

=== "Native binary"

    1. Download `tap-0.3.0-linux-x86_64` (Linux) or `tap-0.3.0-macos-aarch64` (macOS on Apple
       silicon) from the [release](https://github.com/NoamCohen48/tap/releases/tag/v0.3.0).
    2. Rename it to `tap` and make it executable:

        ```bash
        mv tap-0.3.0-linux-x86_64 tap && chmod +x tap
        ./tap version
        ```

    The examples below write `tap`; use `./tap`, or put the file in a directory on your `PATH`.

=== "JVM distribution"

    `tap-<version>-server-jvm.zip` from the same release; needs a JDK 17+.

    ```bash
    unzip tap-0.3.0-server-jvm.zip && export PATH="$PWD/tap-0.3.0/bin:$PATH"
    tap version
    ```

=== "From source"

    ```bash
    ./gradlew :host:daemon:installDist
    export PATH="$PWD/host/daemon/build/install/tap/bin:$PATH"
    ```

Start it once; like the ADB server it stays up until `tap stop`, shared by every test process on
the machine. It binds loopback only. The on-device driver is bundled inside the executable and
installed on each device the first time a session opens.

```bash
tap start          # prints: started 127.0.0.1:PORT pid=PID (or "running …" if it already is)
tap status
tap devices        # find a serial and see whether another session holds it
tap sessions       # see active clients and their attached devices
```

Run `tap --help` for the startup walkthrough, or `tap devices --help` for focused help.
These administration commands need only `tap`, not an interaction client. See
[The tap server](server.md#help-and-exploration) for details, closing a stuck session and diagnostics.

Clients never start the server themselves; if none is running they fail with *run `tap start`*.
Test runners can start and stop it for you: see [The tap server](server.md#who-starts-it).

## 2. Install the Python client

```bash
pip install https://github.com/NoamCohen48/tap/releases/download/v0.3.0/tap_e2e-0.3.0-py3-none-any.whl
```

The package `tap-e2e` (imported as `tap_e2e`) registers a pytest plugin that provides attached
devices as fixtures.

## 3. Write a test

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

`tap_device` is a device attached for this test and detached after it. When the test fails, the
plugin saves a screenshot, the hierarchy dump, the device info and the driver log under
`tap-artifacts/`. See [Artifacts](artifacts.md) for the directory layout.

## Next

- [Selectors](selectors.md), [Elements and text](elements.md) and [Waits](waits.md) cover what
  you will use in every test.
- [Python + pytest](../sdk/python.md) has the plugin's options and using the client from a
  script; [Kotlin + JUnit 5](../sdk/kotlin.md) is the same for Kotlin.
- [Tap agent](../agent/index.md) lets Claude Code or another coding agent drive a device through
  the same server, [Tap Studio](../studio/index.md) records steps from your browser, and
  [Tap watcher](../watcher/index.md) shows your tests' actions and the device's screen while
  they run.
