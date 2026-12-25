# Tap test

!!! warning "Experimental"
    `tap-test` and its page are experimental: they may change in any release, including after 1.0,
    until this notice goes away.

Tap test (`tap-test`) is a page in your browser for working on a project's tests. It lists them, runs
one, some or all, and runs them again when you save a file. When you open a test, each step
has the screen before and after it, the line of code that made the call, the elements on the
screen and the device log at that moment.

It runs **pytest** projects that use the [Python client](../sdk/python.md) by itself. For another framework, a
small file names the command that lists and runs the tests: see [Other test runners](runners.md). There is
no ready-made one for JUnit yet, and Kotlin tests show no steps. The device's live video during a run is not
there yet either. To watch many devices, or a run on video, use [Tap watcher](../watcher/index.md).

## Install

It needs Python 3.10+ and the `tap` server ([The tap server](../guide/server.md)). Install it from a
checkout of the repository; the page is built with [Bun](https://bun.sh). Run these from the
repository root:

```bash
(cd clients/test/web && bun install && bun run build)
pip install -e clients/python -e clients/test
```

From the next release on, the [one-download bundle](../download.md) includes it, and each release has
the wheel `tap_test-X.Y.Z-py3-none-any.whl`.

## Run

Start the server, then `tap-test` in the folder you would run `pytest` in:

```bash
tap start
tap-test ui --app com.example.shop
```

Open the printed address. It works for this launch only, and the page listens on `127.0.0.1` only.
Ctrl-C stops `tap-test`, and a running test with it.

| Argument | Meaning |
|---|---|
| `PATH…` | files or folders to list; without one, what pytest collects here |
| `--app PACKAGE` | an app whose screens are kept around each input; repeatable. Without one, the project's `tap_screens` setting |
| `--also-watch PATH` | a file or folder besides the project's source files whose change runs tests again, such as your APK; repeatable |
| `--python PYTHON` | the Python to run the tests with. Without it, the active environment's, then the project's `.venv` or `venv`, then the one `tap-test` is installed in |
| `--port N` | the port; without it, an unused one |
| `-- OPTIONS` | everything after `--` goes to pytest as it is: `tap-test ui -- -m "not slow"` |

!!! note "Screens need the app's package"
    Tap keeps the screen before each input only for the apps you name, with `--app` or in
    **Keep screens of** at the top of the page. Each input then waits while its screen is read, so a run is
    slower than in the terminal.

## A run as one file { #one-file }

**Save as file**, above the steps of a test, downloads the run you are looking at as one HTML file, such as
`test_pay.html`. It opens in any browser by a double click, without Tap, a device or a network, and shows what
the page shows: the steps, the screen before and after each, the elements, the code, the device log and
the error.

To get such a file for every test that fails, also in CI, set it in the project's pytest configuration:

```ini
[pytest]
tap_run_file = failed
```

or for one run: `TAP_RUN_FILE=failed pytest`. `all` saves the tests that pass too. The file goes into the test's
folder of the [run records](../guide/artifacts.md#run-records), and `tap-test` need not be installed. While the
setting is on, the server keeps the screen around every step, so the tests run slower.

!!! warning "Look through a file before you give it to someone"
    The pictures show the screens as they were, **passwords included**. Text typed with `sensitive=True` is
    masked in the file's text, but not in its pictures. The file also holds your test code and the app's log.

A file is at most 25 MB; the oldest pictures of a longer run are left out, and the file says so. It has no video.
The server must still know the run: it remembers the last 500 tests, until it stops.

## The page

**The list** groups the tests by file. The eye beside a test runs that test again whenever a source file
of the project changes; **Run all on change** does so for all of them. **old** marks a result from before the
last change. **Failed** and the search box shorten the list.

Until you choose a test, the page follows the run and ends at the first test that failed.

**Steps** are the calls a test made to Tap through the `tap_device` and `tap_devices` fixtures. Calls through a
connection the test opens itself are not shown. A failed test opens at the step that failed; a running one follows
the newest step until you choose another.

**Before and After** are pictures the server kept. A call that only reads has none of its own, so the page
shows the nearest one kept, marked **(nearest)**. The outline is the element an input aimed at, the dot where
the finger went down. Click any element to get its selector, ready to copy into the test.

**Code** shows the file as it was when the test ran, at the line that made the call. When a helper made
it, you can switch between the helper and the test that used it.

**Log** holds the device log of the step or of the whole test. **Runner output** is what pytest printed,
and **Copy command** gives the command to run the same in a terminal.

Tests of the same project that you start in a terminal or an IDE appear on the page too, while it is open.

Keys: `/` goes to the search box, up and down move through the list or the steps, left and right go to the
previous and next step, and `r` runs the open test.
