---
title: Tap
description: Reliable end-to-end tests for Android apps, written in Kotlin or Python.
hide:
  - navigation
  - toc
---

<div class="tap-hero" markdown>

<div class="tap-hero__text" markdown>

<img src="assets/logo-lockup-light.svg#only-light" alt="" width="132" height="42" class="tap-hero__logo no-lightbox">
<img src="assets/logo-lockup-dark.svg#only-dark" alt="" width="132" height="42" class="tap-hero__logo no-lightbox">

# End-to-end tests for Android, in Kotlin or Python

Write UI tests with the tools you already use, JUnit 5 or pytest, and run them on real phones
and emulators. Your app stays as it is: Tap drives it from the outside.

[Get started](guide/getting-started.md){ .md-button .md-button--primary }
[Download](download.md){ .md-button }

<p class="tap-hero__meta">Open source, Apache 2.0 · Android 8.0+ (API 26) · Linux, macOS, Windows</p>

</div>

<figure class="tap-hero__shot" markdown>
![Tap Studio in the browser: the device's screen on the left with its elements outlined, a composer in the middle, and three recorded steps on the right, all passed](assets/screenshots/studio-overview.webp){ width="1600" height="1000" }
<figcaption>Tap Studio, recording a search in the Settings app.</figcaption>
</figure>

</div>

## Write, explore, record or watch

=== "Write a test"

    The same test in either language. Each action finds its element afresh, needs exactly one
    match, and waits only where you say.

    === "Kotlin (JUnit 5)"

        ```kotlin
        import io.github.noamcohen48.tap.junit5.*
        import io.github.noamcohen48.tap.sdk.*
        import org.junit.jupiter.api.Test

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

    === "Python (pytest)"

        ```python
        from tap_e2e import res, text

        def test_buys_an_item(tap_device):
            shop = tap_device.app("com.example.shop")
            shop.cold_launch()
            shop.element(res("buy_button")).tap()
            shop.wait(text("Order placed")).visible()
        ```

    [Write your first test](guide/getting-started.md){ .md-button }

=== "Let an agent drive"

    Tap agent gives Claude Code, Cursor or any MCP client the same device: it reads the screen
    as text, acts on it, and checks the result. A real session on an emulator:

    ```console
    $ tap-agent attach emulator-5554
    attached emulator-5554 to session 'agent-shop-3f9a1c', idle timeout 15m
    $ tap-agent app cold-launch com.android.settings
    cold-launched com.android.settings (pid 14853)
    $ tap-agent snapshot -i
    # com.android.settings
    @e8  [ImageView]  desc="Profile picture, double tap to open Google Account"  id=account_avatar
    @e12  [ViewGroup]  id=search_action_bar
    …
    $ tap-agent tap @e12
    tapped @e12
    $ tap-agent fill id=open_search_view_edit_text dark --settle
    filled id=open_search_view_edit_text
    # com.google.android.settings.intelligence
    + @e272  [TextView]  "Dark theme"  id=android:id/title
    + @e279  [TextView]  "Enable dark mode"  id=android:id/title
    …
    $ tap-agent tap "text~=dark"
    error: AMBIGUOUS during tap node { match { property: PROPERTY_TEXT value: "dark" mode: MATCH_CONTAINS } } …
    several nodes match; use a ref from `snapshot` or a narrower selector
    ```

    [Tap agent](agent/index.md){ .md-button } [Commands](agent/commands.md){ .md-button }

=== "Record in the browser"

    Tap Studio shows the device's screen with its elements outlined. Pick an element, choose
    what to do with it, and each step is recorded with the selector a test would use, never a
    screen coordinate. Replay the steps, then turn them into a test.

    ![Tap Studio with the Settings search field selected: its selector candidates and the actions that can be recorded on it](assets/screenshots/studio-select.webp){ width="1600" height="1000" }

    [Tap Studio](studio/index.md){ .md-button }

=== "Run your tests"

    Tap test lists a project's tests in your browser: pytest by itself, others through a small script. Run one, or have it run again
    whenever you save a file. For each step it shows the screen before and after, the line of code
    that made the call and the device log at that moment.

    [Tap test](test/index.md){ .md-button }

=== "Watch a run"

    Tap watcher shows every device in your browser while your tests run: which test process
    holds it, each action it runs, and the device's screen as video. Look back at the seconds
    before a failure, compare the screen before and after an action, and save clips. It only
    watches, so the tests run exactly as they would without it.

    [Tap watcher](watcher/index.md){ .md-button }

=== "Map an app"

    Tap explorer draws the screens a session went through as a map: a card for each screen and an
    arrow for each action that led to the next. See what a test really covered and how each
    screen is reached, whether a test, an agent or a person ran the session.

    [Tap explorer](explorer/index.md){ .md-button }

## New in 0.4.0

- **See why a step failed.** The server keeps the
  [screen a failed command or wait left](guide/artifacts.md#the-screen-when-a-step-failed), as
  structure and as a picture, and can
  [record the screen around every input](guide/artifacts.md#the-screen-around-every-input).
- **Measure the app under test.** [Performance](guide/performance.md) covers frame times, memory,
  CPU and launch timing, with system traces, CPU profiles and heap dumps, and the server can
  analyse them.
- **Test sound.** Play audio into the [microphone](guide/microphone.md),
  [listen](guide/listening.md) to what the device plays, and record video with sound for as long
  as you need.
- **More of Python and the emulator.** The Python SDK has an
  [asyncio client](sdk/python.md#asyncio-sdk), and Tap starts and controls the
  [Android Emulator](guide/emulator.md). Upgrading from 0.3.0? Read the
  [breaking changes](https://github.com/NoamCohen48/tap/blob/main/CHANGELOG.md#breaking).

## How it works

<div class="tap-flow" role="list" aria-label="How a Tap command reaches the device">
  <div class="tap-flow__box" role="listitem">
    <strong>Your tests and tools</strong>
    <span>JUnit 5, pytest, Tap agent, Tap Studio, Tap watcher, Tap explorer, Tap test</span>
  </div>
  <div class="tap-flow__arrow" aria-hidden="true">gRPC</div>
  <div class="tap-flow__box tap-flow__box--accent" role="listitem">
    <strong>The <code>tap</code> server</strong>
    <span>one per machine; owns ADB and the devices</span>
  </div>
  <div class="tap-flow__arrow" aria-hidden="true">ADB</div>
  <div class="tap-flow__box" role="listitem">
    <strong>Tap's driver, on each device</strong>
    <span>its own app, built on UiAutomator</span>
  </div>
  <div class="tap-flow__arrow" aria-hidden="true">UI</div>
  <div class="tap-flow__box" role="listitem">
    <strong>Your app</strong>
    <span>unchanged; any app on the device</span>
  </div>
</div>

You start the server once (`tap start`). Every client talks to it, so tests in Kotlin and Python,
an agent and Studio share the same devices without stepping on each other: a device is held by
one of them at a time, and Tap watcher can watch all of them. The driver is a separate app, so it survives your app being force-stopped
or cleared. [Architecture](development/architecture.md) has the details.

## Why Tap

<div class="grid cards" markdown>

-   :material-target:{ .lg .middle } **One match, or no action**

    ---

    Every action finds its element afresh and needs exactly one match. Zero or several fail
    with `NOT_FOUND` or `AMBIGUOUS` before anything touches the device.

    [:octicons-arrow-right-24: Selectors](guide/selectors.md)

-   :material-timer-sand:{ .lg .middle } **Waits you can see**

    ---

    No hidden retries or implicit waits. A test waits where it says so, for a condition it
    names, so it stays fast and predictable.

    [:octicons-arrow-right-24: Waits](guide/waits.md)

-   :material-file-alert-outline:{ .lg .middle } **Failures with evidence**

    ---

    Every failure has a specific code, plus a screenshot, the screen layout and the driver log
    of each device in the test.

    [:octicons-arrow-right-24: Errors](guide/errors.md) · [Artifacts](guide/artifacts.md)

-   :material-cellphone-link:{ .lg .middle } **Several devices in one test**

    ---

    Chat, calls, sharing: give each device a role and drive them together from one test.

    [:octicons-arrow-right-24: Multi-device tests](guide/multi-device.md)

-   :material-robot-outline:{ .lg .middle } **Built for coding agents**

    ---

    A CLI and an MCP server that read the screen as text with refs, report what each step
    changed, and keep a history of the session.

    [:octicons-arrow-right-24: Tap agent](agent/index.md)

-   :material-language-markdown-outline:{ .lg .middle } **Docs your agent can read**

    ---

    Every page is also published as Markdown (`guide/selectors/` is `guide/selectors.md`), and
    `llms-full.txt` holds the whole guide in one file for an agent to read.

    [:octicons-arrow-right-24: llms.txt](https://noamcohen48.github.io/tap/llms.txt)

</div>

!!! tip "Coming from another tool?"

    [Coming from Maestro or Appium](guide/coming-from.md) maps each tool's everyday commands to
    Tap and calls out where Tap deliberately behaves differently.

## Open source

Tap is open source under the Apache License 2.0. Issues and pull requests are welcome on
[GitHub](https://github.com/NoamCohen48/tap); see the
[contributing guide](https://github.com/NoamCohen48/tap/blob/main/CONTRIBUTING.md).
