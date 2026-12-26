<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/logo-lockup-dark.svg">
    <img src="docs/assets/logo-lockup-light.svg" alt="Tap" width="220" height="70">
  </picture>
</p>

<p align="center">
  <strong>Reliable end-to-end tests for Android apps, written in Kotlin or Python.</strong>
</p>

<p align="center">
  <a href="https://github.com/NoamCohen48/tap/actions/workflows/ci.yml"><img src="https://github.com/NoamCohen48/tap/actions/workflows/ci.yml/badge.svg?branch=main" alt="CI"></a>
  <a href="https://github.com/NoamCohen48/tap/releases"><img src="https://img.shields.io/github/v/release/NoamCohen48/tap?include_prereleases&filter=v*&label=release" alt="Release"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache--2.0-blue" alt="License: Apache-2.0"></a>
  <img src="https://img.shields.io/badge/status-alpha-orange" alt="Status: alpha">
</p>

<p align="center">
  <a href="https://noamcohen48.github.io/tap/guide/getting-started/">Getting started</a> ·
  <a href="https://noamcohen48.github.io/tap/">Documentation</a> ·
  <a href="CHANGELOG.md">Changelog</a> ·
  <a href="CONTRIBUTING.md">Contributing</a>
</p>

---

Tap lets you write UI tests for your Android app with the tools you already use, JUnit 5 or
pytest, and run them on real phones and emulators. You don't need to change your app.

```kotlin
@TapTest
class CheckoutTest {
    @Test
    fun buysAnItem(device: Device) = tapTest {
        val shop = device.app("com.example.shop")
        shop.coldLaunch()
        shop.element(res("buy_button")).tap()
        shop.await(text("Order placed")).visible()
    }
}
```

## Why Tap

- **Stable tests.** Tap finds the element fresh for every action and refuses to guess
  when more than one matches.
- **No hidden waiting.** Tests wait only where you say, so they stay fast and predictable.
- **Clear failures.** Every failure has a specific reason, plus a screenshot and screen
  layout of each device.
- **Several devices in one test.** Test chat, calls or sharing between two phones.
- **Kotlin or Python.** Both work the same way; pick the one your team knows.
- **Works with coding agents.** Claude Code and other agents can drive a device, check a
  change, and hand you the steps as a test.

## Quick start

You need an Android phone or emulator connected through `adb`.

**Everything in one download:** the [Download page](https://noamcohen48.github.io/tap/download/)
has one zip per platform (Linux x86-64, macOS Apple silicon, any OS with Java 17) holding the
server, the Kotlin and Python clients, `tap-agent`, Tap Studio, `tap-watcher`, `tap-explorer`, the
docs and an `install.sh`.
With it, Gradle reads Tap from a local Maven repository and needs no GitHub token. To install
the parts one by one instead:

1. Download the Tap server for your system from the
   [release](https://github.com/NoamCohen48/tap/releases/tag/v0.4.0):
   `tap-0.4.0-linux-x86_64` (Linux), `tap-0.4.0-macos-aarch64` (macOS on Apple silicon) or
   `tap-0.4.0-server-jvm.zip` (any system with Java 17).
2. Start it:

   ```bash
   mv tap-0.4.0-linux-x86_64 tap && chmod +x tap
   ./tap start
   ```

   It keeps running in the background until `./tap stop`.

### Kotlin

Add the JUnit 5 extension to your Gradle build. The package is hosted on GitHub Packages,
which needs a GitHub token with the `read:packages` scope:

```kotlin
repositories {
    maven("https://maven.pkg.github.com/NoamCohen48/tap") {
        credentials {
            username = System.getenv("GITHUB_ACTOR")
            password = System.getenv("GITHUB_TOKEN")
        }
    }
}

dependencies {
    testImplementation("io.github.noamcohen48.tap:tap-junit5:0.4.0")
}

tasks.test {
    useJUnitPlatform()
}
```

Write a test like the one above, then run `./gradlew test`.

### Python

```bash
pip install https://github.com/NoamCohen48/tap/releases/download/v0.4.0/tap_e2e-0.4.0-py3-none-any.whl
```

```python
from tap_e2e import res, text

def test_buys_an_item(tap_device):
    shop = tap_device.app("com.example.shop")
    shop.cold_launch()
    shop.element(res("buy_button")).tap()
    shop.wait(text("Order placed")).visible()
```

Run it with `pytest`.

### Coding agents

`tap-agent` (experimental) gives a coding agent a command line and an MCP server for driving a
device. It needs Python 3.10+ and a running Tap server:

```bash
pip install https://github.com/NoamCohen48/tap/releases/download/v0.4.0/tap_e2e-0.4.0-py3-none-any.whl \
            https://github.com/NoamCohen48/tap/releases/download/v0.4.0/tap_agent-0.4.0-py3-none-any.whl
claude mcp add tap -- tap-agent mcp      # register it with Claude Code
```

Other agents can use the CLI directly: `tap-agent skill install` adds the skill to a
project, and `tap-agent skill` prints it.

### Tap Studio

`tap-studio` (experimental) shows a device's screen in your browser with its elements overlaid.
You act on them to record steps: taps, text, scrolls and checks, each on an element's selector,
never a coordinate. Edit and replay the steps, then export them as a `tap-recording/2` file or
Kotlin/Python test code. It needs Python 3.10+ and a running Tap server. Install it from the
platform bundle or the released wheels; the page is already built:

```bash
pip install https://github.com/NoamCohen48/tap/releases/download/v0.4.0/tap_e2e-0.4.0-py3-none-any.whl \
            https://github.com/NoamCohen48/tap/releases/download/v0.4.0/tap_studio-0.4.0-py3-none-any.whl
tap-studio                                # opens the page; Ctrl-C frees the device
```

See [Tap Studio](https://noamcohen48.github.io/tap/studio/) for recording, replay and export.

### Tap watcher

`tap-watcher` (experimental) shows, in your browser, every device the server sees while your
tests run: which connection holds it, each action it runs, and the device's screen as video.
Look back at the seconds before a failure, compare the screen before and after an action, and
save clips and recordings. It only watches: it never attaches or sends a command. The video
needs a scrcpy 4.1 server JAR (`tap start --scrcpy-server JAR`). Install from the platform
bundle or the released wheels:

```bash
pip install https://github.com/NoamCohen48/tap/releases/download/v0.4.0/tap_e2e-0.4.0-py3-none-any.whl \
            https://github.com/NoamCohen48/tap/releases/download/v0.4.0/tap_watcher-0.4.0-py3-none-any.whl
tap-watcher                               # prints the link to open
```

See [Tap watcher](https://noamcohen48.github.io/tap/watcher/) for video setup and saved runs.

### Tap explorer

`tap-explorer` (experimental) draws the screens of your app as a map in your browser: a card for
each screen and an arrow for each action that led to the next. The map comes from any session run
with step screens on, whether a test, an agent or a person ran it, and shows what was covered and
how each screen is reached. It only reads what the server kept.

See [Tap explorer](https://noamcohen48.github.io/tap/explorer/) for turning step screens on and
reading the map.

## Documentation

| | |
|---|---|
| [Getting started](https://noamcohen48.github.io/tap/guide/getting-started/) | a first test, step by step |
| [Selectors](https://noamcohen48.github.io/tap/guide/selectors/) | finding elements on the screen |
| [Elements and text](https://noamcohen48.github.io/tap/guide/elements/), [Gestures](https://noamcohen48.github.io/tap/guide/gestures/), [Waits](https://noamcohen48.github.io/tap/guide/waits/) | tapping, typing, scrolling and waiting |
| [App lifecycle](https://noamcohen48.github.io/tap/guide/app-lifecycle/) | installing, launching and resetting your app |
| [Multi-device tests](https://noamcohen48.github.io/tap/guide/multi-device/) | tests that use several devices |
| [The tap server](https://noamcohen48.github.io/tap/guide/server/) | the `tap` command and how clients find it |
| [SDKs](https://noamcohen48.github.io/tap/sdk/) | the Python + pytest and Kotlin + JUnit 5 clients and their settings |
| [Errors](https://noamcohen48.github.io/tap/guide/errors/), [Artifacts](https://noamcohen48.github.io/tap/guide/artifacts/) | what failures mean and what to look at |
| [Tap agent](https://noamcohen48.github.io/tap/agent/) | using `tap-agent` |
| [Tap Studio](https://noamcohen48.github.io/tap/studio/) | inspecting a screen and recording steps in the browser |
| [Tap watcher](https://noamcohen48.github.io/tap/watcher/) | watching tests' actions and the device's screen in the browser |
| [Tap explorer](https://noamcohen48.github.io/tap/explorer/) | a map of your app's screens from any session |
| [Coming from Maestro or Appium](https://noamcohen48.github.io/tap/guide/coming-from/) | how the concepts map |
| [API reference](https://noamcohen48.github.io/tap/reference/) | every Kotlin, Python and server API |
| [Development](https://noamcohen48.github.io/tap/development/) | how Tap is built, and how to work on it |

## Contributing

Bug reports, ideas and pull requests are welcome; see [CONTRIBUTING.md](CONTRIBUTING.md).
Please follow the [Code of Conduct](CODE_OF_CONDUCT.md) and report security issues privately
as described in [SECURITY.md](SECURITY.md).

## Acknowledgements

Tap stands on the shoulders of projects that solved these problems first, and we are grateful
to their authors:

- [AndroidX UiAutomator](https://developer.android.com/training/testing/other-components/ui-automator),
  which the on-device driver is built on.
- [Appium UiAutomator2](https://github.com/appium/appium-uiautomator2-server), whose years of
  Android edge cases (input, permission dialogs, screenshots) shaped how the driver handles
  them.
- [Maestro](https://github.com/mobile-dev-inc/maestro), for its approach to waiting for an app
  to settle, failure reports and running on many devices.
- [uiautomator2](https://github.com/openatx/uiautomator2), whose Python API guided the feel of
  the Python client.
- [agent-device](https://github.com/callstackincubator/agent-device), which showed what a
  device tool for coding agents should look like and inspired `tap-agent`.

Tap is written independently; no code was copied from these projects.

## License

Tap is licensed under the [Apache License 2.0](LICENSE).
