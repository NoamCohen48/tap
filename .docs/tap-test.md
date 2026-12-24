# `tap-test`: run your tests and see what they do, on one page

Decision record, 2026-12-25. **Status: stage 1 is in work (PR #117).** Slides:
[`tap-test-deck/`](tap-test-deck/README.md). The direction comes from PR #114 ("Suggest a testing
framework and new clients for Tap"), which is open; this record replaces its `tap-test` section.

Command names, settings and code examples below show the intended experience. They do not exist yet
unless the text says "today".

## 1. In short

**`tap-test` is a browser app for your tests.** It lists them, runs them, runs them again when you
save, and shows what each one did: every action, the screen before and after it, and the line of
code. It is to Tap what UI mode is to Playwright. Studio and the watcher each have pieces of this,
but nothing puts your tests, your code and your device in one place.

The tests stay ordinary pytest and JUnit tests. `tap-test` starts those runners; it does not replace
them.

**One shareable file per failed test** builds on it: the same view of one test, saved as a file
anyone can open in a browser, with screens, calls, logs, and video and performance when recorded. It
is Tap's version of Playwright's trace. A comparison with the last passing run can later be added.

The app comes first. The file is a saved copy of what the app shows, so its page is built once.

Rules that must always hold, which Tap tries to break by exploring, were part of the first draft.
They answer another question ("is there a bug nobody wrote a test for?"), so they are their own
proposal: [app-rules.md](app-rules.md). A rule search is an ordinary test, so it shows up here like
any other.

**Changed on 2026-12-25: no JUnit support inside `tap-test`.** pytest works by itself; any other
framework is connected by a file, `tap-test.toml`, that names a command which lists and runs the
tests and writes what happens as events. A JUnit runner can come later without a change to the page.
Where this record still says that `tap-test` runs JUnit or takes `--gradle`, this replaces it.

### Choices behind this

| Choice | Why |
|---|---|
| pytest and JUnit, no new runner | Fixtures, parameters, IDE support, xdist and CI reports already work there. The original plan (§3) also ruled out a custom engine. |
| Frameworks connect through a command and events | The page needs no code per framework. A setting alone could not list tests or say which one runs now; a server per framework must be started and kept alive. |
| App first, file second | The app is what people use all day. The file needs the same page, plus safe pictures. |
| Comparison is a later addition to the file | It is useful on CI, but it is not what `tap-test` is for. |

## 2. Who it is for and what hurts

**For:** people who write Android end-to-end tests in Kotlin or Python. The file is also for people
who only receive a red CI job and often have no Tap installed.

**Writing a test today** happens in several places. The code is in the editor, the result is in a
terminal, and the device is in its own window or in the watcher. Studio shows elements, but holds
the device, so it must be closed before the test can run. To see what a step did, you watch the
device at the right moment or run the test again. Nothing connects a line of code to the screen it
acted on.

**A failed test today** leaves a folder: `failure.txt`, a picture of the screen where the step
failed, its element tree, device information and the driver log. That says where the test stopped,
not how the app got there:

- Screens around every input are off unless `TAP_SCREENS` was set *before* the run.
- `visual-report.zip` is opt-in, holds the newest 100 steps, and has no page that opens it.
- History is on the machine that ran the test and rolls over after an hour or 256 MiB. A CI machine
  is gone before that.

### One day with it

Dana works on a shop app and is writing a checkout test.

**Morning.** They run `tap-test ui`. The page lists all tests, with `test_checkout` among them. They
turn on *run on change* for it and put the page beside the editor. Each save runs the test, and the
page shows the phone and the steps as they happen. A tap hits the wrong button. They click that
step, see the screen before it with the touch point, click the right element, copy its selector and
save. The test passes. They look through the steps once, to check that it really tests what it
should, and commit.

**Afternoon.** CI is red. The job has an artifact `test_checkout.html`. Dana double-clicks it and
sees the same page for that one run. After **Apply** the app said "Voucher expired", so **Pay**
stayed disabled. They send the file to the colleague who owns vouchers, who opens it without
installing anything.

## 3. What it does and does not do

| It does | It does not |
|---|---|
| List and run the user's own pytest and JUnit tests | Replace the runner, its assertions, fixtures, retries or reports |
| Show what each test did and what Android returned | Decide why it failed, or whether it is flaky |
| Save one test's run as a file to share | Judge pictures: no pixel threshold, no pass or fail from a picture |
| | Edit code: the editor stays where it is |
| Run a test again as a **new** run | Resend a call whose outcome is unknown |
| Work without a model | Call a model or upload anything |

**Left out by decision**, so each can be revisited:

| Left out | Where other tools have it | Decided in |
|---|---|---|
| Own test engine | Playwright Test, Maestro flows | Implementation plan §3; section 1 |
| A hosted viewer that opens a file from a URL | `trace.playwright.dev` | Here: the file contains its viewer |
| Picture comparison as an assertion | Playwright `toHaveScreenshot` | Here: Tap reports, tests decide |
| Live DOM-like snapshots one can restyle | Playwright trace | Android gives a picture and a tree, not a page that can be drawn again |
| Network requests in the file | Playwright trace | Here: Tap does not see app traffic, and a proxy would change the app under test |
| Writing test code from a path | Playwright codegen | `app-explorer-redesign.md`: Tap is not a code generator. Studio's export stays as it is |
| Random input to hunt crashes | Kea2 with Fastbot | `app-explorer-redesign.md`; [app-rules.md](app-rules.md) proposes searches with a rule |
| Opening the app to other machines | Playwright `--ui-host` | Here: it runs code; loopback only |

## 4. How pytest and JUnit users meet it

The tests do not change. A plain test, valid today:

```python
from tap_e2e import res, text

def test_checkout(tap_device):
    app = tap_device.app("com.shop")
    app.cold_launch()
    app.element(res("voucher")).set_text("WINTER")
    app.element(res("apply")).tap()
    app.element(res("pay")).tap()
    app.wait(text("Paid")).visible()
```

```kotlin
@TapTest
class CheckoutTest {
    @Test
    fun paysWithAVoucher(device: Device) = tapTest {
        val app = device.app("com.shop")
        app.coldLaunch()
        app.element(res("voucher")).setText("WINTER")
        app.element(res("apply")).tap()
        app.element(res("pay")).tap()
        app.await(text("Paid")).visible()
    }
}
```

Start the app in the project folder. It finds the runner, or is told:

```console
$ tap-test ui                         # pytest
$ tap-test ui --gradle :app:e2eTest   # JUnit through Gradle
```

It needs no setting in the tests: runs started from the app keep the screens around each input by
themselves. The package whose screens may be kept is asked for once and stored in the project's
configuration, because pictures of other apps are not kept, as with `TAP_SCREENS` today.

For files from runs outside the app, such as CI, one setting names the package:

```console
$ TAP_FAILURE_FILE=com.shop pytest
FAILED tests/test_checkout.py::test_checkout - WaitTimeoutError: text("Paid") …
Failure file: tap-artifacts/2f9c…/test_checkout.html
```

| | pytest | JUnit |
|---|---|---|
| Browser app | `tap-test ui` | `tap-test ui --gradle :app:e2eTest` |
| Failure files | `tap_failure_file = com.shop` or `TAP_FAILURE_FILE` | `tap.failureFile=com.shop` or `TAP_FAILURE_FILE` |
| Where they land | under `tap-artifacts/<run>/` | under `build/tap-artifacts/<run>/` |

`tap-test` is a separate install, as Studio and the watcher are. Failure files need only the plugins
that exist today, so a CI job installs nothing extra and uploads the HTML files as job artifacts.

A failure to record or build a file **never changes a test's result**. It is printed as a warning,
and the page says what is missing. This is the run-record rule today, and it stays.

## 5. The app

```
┌ tests ───────────┬ steps ─────────┬ device ──────────────────┬ code ────────────────────────────┐
│ filter…          │ 1 Launch  0.9s │   before        after    │  app.element(res("voucher"))     │
│ ✓ test_guest     │ 2 Set text     │  ┌──────┐     ┌──────┐   │      .set_text("WINTER")         │
│ ▶ test_checkout ◉│ 3 Tap apply  ◄ │  │      │     │      │   │ ►app.element(res("apply")).tap() │
│ ✕ test_search    │ 4 Tap pay      │  │   ◎  │     │      │   ├──────────────────────────────────┤
│                  │ 5 Wait Paid    │  └──────┘     └──────┘   │ call · tree · log · error        │
│ [Run] [Run all]  │                │                          │                                  │
├──────────────────┴────────────────┴──────────────────────────┴──────────────────────────────────┤
│ timeline: small pictures, calls, log errors                                                     │
└─────────────────────────────────────────────────────────────────────────────────────────────────┘
        ◉ = run on change
```

### List

All tests of the project, by file or class, with their last result and duration. Filter by name,
marker or tag, device and result. pytest gives the list with `--collect-only`. For JUnit, Gradle has
`--test-dry-run`, and a listener can report the test plan. Whether that gives stable names for
parameterised tests must be tried first. Gradle has to compile, so the JUnit list appears later than
pytest's.

### Run

- Run one, a file, the failed ones or all, on the chosen device.
- It starts the user's own `pytest` or `./gradlew` with their arguments. The command is shown and
  can be copied.
- Stop lets the runner clean up, so devices are released. If that takes too long, the process is
  ended and the daemon frees the device when the connection closes, as today.
- Runner output is shown, because a wrong import or a failed build never reaches Tap.

### Run on change

A switch per test, and one for all. When a source file **or the app's APK** changes, the switched-on
tests run again. A new change during a run waits for its end. A test file that no longer loads shows
its error in the list, and the old result stays visible as old.

### Watch and check

**While a test runs**, the device is shown live, steps appear as they happen and the current line is
marked.

**Afterwards, also when it passed**, every step can be opened: the screen before it with the touch
point and the outlined element, the screen after it, the source line, the call with its result, the
element tree and the log at that moment. Moving over the timeline moves all of them together.
Passing tests matter here: this is how one checks that a test does what its name says.

**Choose an element** in any held screen to see its selectors, tried against that held screen. No
device is needed.

A test with several devices has one row per device on the same clock. All works from the keyboard.
Missing evidence is shown as missing, with its reason.

The app keeps the newest run of each test until the next one. **Save as file** writes the current
run in the format of section 6. A test started in the IDE or a terminal also appears, since the data
comes from the daemon and not from the process the app started.

### What must be added underneath

| Needed | Today |
|---|---|
| Which calls belong to which test, and its outcome | Not known to the daemon. New: `TestService` |
| Screen before and after each input, with tree | Step evidence, opt-in |
| The source line of each call | Not sent |
| Results of reads (`exists`, `count`, text) | Not in history |
| Live picture, log, performance lanes | Watcher |

**Source line.** The SDK adds the file and line of the first caller outside the SDK to each call,
and the page shows that file. Python can walk its stack at any time. **Kotlin is harder:** after a
coroutine resumes, the thread's stack no longer holds the callers further out, so a call inside a
page object may show that function but not the test line that used it. Stage 1 starts by measuring
how often this happens. An explicit `step("Apply the voucher")` always works.

**Results.** Calls that read something get a short, redacted result in the event log. A plain
`assert` is not a call to Tap; it appears as the test's error at the end, with its source line.

**Time.** Keeping the screen around every input made the Python device suite **13% slower**, with a
median of 0.31 s per capture on an API 34 emulator (`step-evidence.md`). On an Android 15 device the
same kind of read later cost 40 to 50 ms per input at the median (`learn-app-maps.md`).
So the cost depends on the device. Runs started from the app pay this, since showing the screens is
its purpose.

### Safety

This is the first Tap page that starts programs. It uses Studio's protections (loopback only,
one-time link, strict cookie, host and origin checks). It runs only the runner configured when it
started; the page sends test IDs, never a command line. There is no option to open it to the
network.

### How it differs from the watcher

The watcher shows what a **device** is doing. `tap-test` runs **your tests**. The watcher already has
much of the viewing half: live screens, the screen before and after each action, one view that
explains a failure, log, performance lanes, clips and recordings.

| | Watcher today | `tap-test` |
|---|---|---|
| Starts from | Devices | The list of your tests |
| Runs tests | No, it is read-only | One, some or all, and again on save |
| Knows the test | Only the name of the connection | Name, start, end, outcome and error |
| Shows your code | No | The line behind each step |
| Shows | Everything that uses Tap on a device: tests, an agent, Studio | The project's tests |
| Pictures before and after | From the test's evidence, else from the video while someone watches | Kept for every run it starts, with the element tree, so an element can be chosen later |
| Saves | A clip or recording of a time range, as a ZIP | One run of one test, as a page that opens anywhere |

Use the watcher to see what happens on the phones now, whoever is using them. Use `tap-test` while
writing and fixing tests.

**Why not a "Tests" tab in the watcher?** It would be one app less to install and explain. Two
reasons speak against it: the watcher promises that it can only look, and starting tests means running
code on the computer; and one page is arranged around devices, the other around tests and code.

### New client, or a merge?

| | Studio | Watcher | Explorer | `tap-test` |
|---|---|---|---|---|
| Question | What do I tap? | What happens on this device now? | Which screens are there? | Does my test work, and what does it do? |
| Device | Holds one | Only watches | Holds one while walking | The test holds it |
| Starts programs | No | No | No | **Yes** |

**Recommendation: a new client, `clients/test`, with shared page parts.** Merging would give the
read-only watcher the right to run code, or make Studio's single held device compete with the tests.
The owner already separated the watcher from Studio for a similar reason.

Three pages already have their own `describe.ts`, and this would add a fourth. So stage 1 creates
one package of page parts, `web/parts`: words for calls, screen with outlines, timeline, log panel,
tree and icons. It depends only on the generated contract.

| Reused | From |
|---|---|
| Screen with outlines, inspector | Studio |
| Timeline, stage, log panel, performance lanes, live video | Watcher |
| Screen cards and comparison bar | Explorer |
| Selector suggestions and matching on a held screen | Daemon (`SelectorSynthesis`, `DumpMatcher`) |

The page inside the file (section 6) is the same page without the list and the run buttons. It is
built with the daemon and embedded in it, since a Kotlin user has no Python package to take it from.
`host/` still never references `clients/`; both use `web/parts`. The rule in `CLAUDE.md` that
clients depend only on `:contracts:api` needs one more sentence for this package.

## 6. One shareable file per failed test

The app's view of one run, as a file: the same steps, screens, code and logs, opened with a double
click and without Tap, a server, a device or a network. Failed tests get one when the setting is on;
**Save as file** makes one of any run.

### Contents

| Part | Source today | What is missing |
|---|---|---|
| Test name, outcome, error, attempt, worker | Run records | Reaches the daemon only through the new `TestService` |
| Every call: words, target, duration, outcome | History | Results of successful reads (`exists`, `count`, read text) |
| Screen before and after each input, with touch point and target bounds | Step evidence, opt-in | A setting per test run instead of a separate one |
| Element tree of each screen | Step evidence | Nothing; the visual report leaves it out |
| Source beside each call | — | A call does not carry its file and line |
| Device and app log, crashes and ANRs | History | Nothing |
| Video | Recordings, started by hand | Starting with the test and being dropped when it passes |
| Frames, memory and process use | Performance capture, per test | Nothing; included when the test asked for it |
| App build, device model, Android version, locale, font scale, density | Evidence and device information | One place for all of it |

"Calls" means the test's calls to Tap. The app's own network calls are not in the file.

The file has the text of the test function and of any other project function that made a call, never
whole files. Text from the runner's error is included.

### Format

One `NAME.html`: the viewer page, and the recording as a compressed archive inside it. Not a ZIP to
unpack, and not a file that needs a viewer to be installed.

- It must work from `file://`, where a page cannot load files beside it. So everything is inside.
- A content security policy in the page blocks every network request. Opening it tells nobody.
- App text, log lines and test names are untrusted. They are always shown as text, never as markup.
- Inside is `tap-failure/1`: `test.json`, `steps.json`, `log.jsonl`, `source.json`, trees, pictures by
  content hash, optional `video.mp4` and `performance.json`. `tap-test extract` writes them out.
- The recording is versioned; the viewer always matches because it travels with it. `extract` and
  `compare` refuse a newer version by name.

It replaces `visual-report.zip` and its two client-side builders, which are deleted, not kept beside it.

### Size

From what was measured: an app-explorer run took 9–15 KB per kept picture and 2–4 KB per compressed
tree, so 11–19 KB per different screen. A test with 40 different screens is then about 0.4–0.8 MB
before the text encoding of the archive, which adds a third. Video is recorded at up to 2 Mbit/s, about
15 MB per minute at that rate. So video decides the size.

The file has a limit, 25 MB by default. Over it, parts go in a fixed order: performance samples,
video (the last minute is kept if that fits), then pictures of the oldest steps, whose trees stay.
The failed step, the error and the call list are never dropped. The page says what was left out and
why.

### Cost on CI

The 13% of section 5 is paid by passing tests too, because nobody knows beforehand which test will
fail. The other choice is Playwright's: record only on a retry. That is cheaper but loses exactly
the failure that does not come back. Proposed: naming the app turns on screens for every test, and a
separate `on-retry` value exists for large suites. The cost of recording video for every test has
**not** been measured.

### Secrets

A file made to be sent around needs more care than a folder on one machine.

**Today** trees and logs are redacted (password fields, text marked `sensitive`, the user's
patterns), and **pictures are not**. The failure file cannot ship like that. Before stage 2 is
released:

1. **Pictures are painted over.** The bounds of every password field, and of every element whose
   text was redacted, are filled with a solid block before the picture is stored. The place for it
   is the driver, before the picture is encoded: it can read both the picture and the tree, and the
   secret then never leaves the device.
2. **A moving screen is handled.** The tree and the picture are read a moment apart. When the screen
   has not settled, elements from the reads on both sides of the picture are painted. If there is no
   usable tree, the picture is left out with the reason `NOT_REDACTABLE`.
3. **Source and errors** pass through the same patterns.
4. **Video is not painted**, because it has no tree per frame. So it is off by default, and turning
   it on prints this limit. The file says that it holds unredacted video.
5. `TAP_FAILURE_FILE_PICTURES=off` leaves out pictures and video, and keeps trees and calls.

It does **not** protect text drawn on a canvas, in an image or in a video, or personal data no
pattern names. The documentation and the page's *About this file* panel say so. Protected windows
(`FLAG_SECURE`) give no picture, as today.

## 7. Later addition: compare with the last passing run

A tab in the file and in the app, not a tool of its own. It lines up a failed run with the last one
that passed and points to the first step that differs.

### Keeping passing runs

A passing run keeps its calls, results, trees, pictures and source text, without video or log. One
run is kept per test and *setup* (Android version, screen size, density, locale, font scale): the
newest that passed.

- **Disk.** With the measured 11–19 KB per different screen, 100 tests of 20 screens need about
  22–38 MB per setup. This is arithmetic, not a measurement of a real suite.
- **Time.** No capture beyond the 13% above, plus writing the run at the end of the test (not measured).
- **On a developer's machine** they are kept by default beside the run records.
- **On CI** the machine is thrown away. `TAP_PASSING_RUNS=DIR` names a folder that the job restores
  and saves with its normal cache. Only a job on the main branch should save it; a pull request
  reads it. With no passing run, the file says "nothing to compare with" and is otherwise complete.

They contain the same data as failure files and get the same redaction. Passing runs are owned by the
runner's folder, not by daemon history, which rolls over.

### Matching steps

Each step gets a **key**: the named `step`, the operation, the selector in normal form, and the app.
Line numbers are not in it, so moving code changes nothing. Then:

1. Line up the two lists in order so that the most keys match. Order is kept; a step matches once.
2. Between matched steps, pair the ones left that have the same operation and one part of the
   selector in common, in the same place. They are shown as **changed step**, never as the same
   step.
3. All others are **only in this run** or **only in the passing run**. Uncertain means unmatched. A
   wrong pair sends people in the wrong direction, a missing one costs a look.

Loops and retries give repeated keys. Order lines them up, and extra rounds appear as "only in this
run".

**After the test was edited**, the page says so first and shows the edit. A step that is new because
its line is new is marked *from the edit*. It is never the first difference; that is looked for
among the steps that match. If fewer than half the steps match, there is no first difference, only
the two runs side by side.

### What counts as a difference

| Level | Example | Can be the first difference |
|---|---|---|
| Outcome | the call failed, `exists` true → false, another result | yes |
| Structure | an element appeared, went away, or became disabled; another screen | yes |
| Text | "3 items" → "4 items" | no; listed as smaller difference |
| Time, log | 0.4 s → 2.1 s; a new error line | no; listed |
| Setup | app build, device, locale, permissions | shown at the top |

The structure comparison uses what the App Map already has for telling screens apart without being
misled by data or language (`ScreenLook`, `MapComparison`). Pictures are shown side by side and never
compared.

The words are "differs", never "caused" or "broke". **The first difference is not always the
cause:** a banner, an experiment or a slow answer can differ in two good runs. So it is ready only
when pairs of *passing* runs of our own device suites have been compared and the rate of false first
differences is written here. If it is too high, the next step is to keep three passing runs and make
quiet what differs among them.

`tap-test compare A.html B.html` compares any two files, for example two failures.

## 8. Daemon and clients

| Daemon | SDK plugins | `clients/test` |
|---|---|---|
| `TestService`: begin, end, outcome, error, attempt | Send test identity, call site, source text, outcome | Find and run tests, watch files |
| Protects the test's history until its file is written | Write the finished file into the run folder | Serve the page |
| Redaction, results of reads, file building with viewer | Print where it is | `compare`, `extract` as thin calls |
| Comparison | Read and write the passing-runs folder | |

The driver gains one thing: painting over parts of a picture, by bounds and rules it is given.

A sketch of the new calls; `.docs/server-api.md` gets the real ones:

```proto
service TestService {
  rpc BeginTest(BeginTestRequest) returns (BeginTestResponse);
  rpc EndTest(EndTestRequest) returns (stream FileChunk);          // the HTML file, or a passing run
  rpc CompareTests(stream CompareTestsRequest) returns (TestComparison);
}
```

`BeginTest` and `EndTest` replace the deferred `Mark` proposal in `test-watcher-test-markers.md`,
and the watcher can then show where each test starts and how it ended.

Against the invariants in `CLAUDE.md`:

- **No tree dump on the selector path:** the page and comparisons read held screens only.
- **Runner owns results:** the daemon builds files but never decides whether a test passed.

If the runner's process dies, there is no `EndTest`. The daemon already notices the closed
connection. It keeps the test's range as *incomplete*, and the next run writes its file, marked as
cut off.

## 9. Stages

**Stage 1: the app (first useful version).** `TestService`; screens, source lines and results per
step; `web/parts`; the page with list, run, run on change, live view and steps. pytest, and
any other runner through `tap-test.toml`. *Done when* a pytest project and one with its own runner can
be listed, run, stopped and run on change; each step of a passing and a failing pytest test shows
its screens and line; and stopping always releases the device.

**Later, for Kotlin:** a JUnit runner for `tap-test.toml`, and `BeginTest`/`EndTest` and source lines in
the Kotlin SDK. Without the second, its tests are listed and run but show no steps.

**Stage 2: the shareable file.** The same page in one HTML file; painted pictures; the setting in
both plugins; **Save as file**; `extract`; the old visual report deleted. Video opt-in. *Done when*
a failure from a real device run in each SDK opens from `file://` with the network off, in Chrome
and Firefox; a password typed in the fixture app is in no part of the file; and the time and size
cost of a full suite is written here.

**Later:** the comparison of section 7, once files exist; `tap-report` over many runs (PR #114).

## 10. Risks

| Risk | What we do |
|---|---|
| A secret in a shared file | Section 6: paint before storing, leave out what cannot be painted, video opt-in, state the limits. The largest risk here. |
| 13% slower tests are too much on CI | `on-retry`; measure where the time goes before release |
| First difference points at noise | Measured before release; text and time never count |
| Kotlin call sites are incomplete | Measured first in stage 1; named steps as fallback |
| Files too large to attach | Fixed limit and dropping order; video opt-in |
| Listing JUnit tests is slow or incomplete | Tried when the JUnit runner is written; nothing waits for it |
| The app runs code | Loopback, one-time link, IDs only |
| Four pages drift apart | `web/parts` in stage 1, not later |

## 11. Questions for the owner

Each has a recommendation. The owner said to start on 2026-12-25, so stage 1 goes ahead with the
recommended answers to 1 to 3; each can still be changed. The others wait for stage 2.

1. **A new client with shared page parts, not a merge with Studio or the watcher?** *Recommend yes.*
   It is the only page that runs programs. It needs a new top-level `web/parts` and one more
   sentence in `CLAUDE.md`.
2. **pytest first and JUnit second, inside stage 1?** *Decided: JUnit is left out of stage 1, see section 1.* Listing is quick and well
   defined in pytest; Gradle must compile first.
3. **May runs from the app always keep every screen, though it takes longer (13% on our emulator)?**
   *Recommend yes.* It is what the page shows.
4. **Stage 2: must passwords be painted over in pictures before files are released, even though it
   needs a driver change?** *Recommend yes.* People share first and think later.
5. **Stage 2: one HTML file, and `visual-report.zip` deleted?** *Recommend yes.* It is larger by a
   third than a ZIP but opens with a double click.
6. **Stage 2: video off by default, with a warning that it is not redacted?** *Recommend yes.*

## 12. Sources

Read on 2026-12-25.

- Playwright at
  [`d1e04e6`](https://github.com/microsoft/playwright/tree/d1e04e6a123802949452704adbae8126e7f86165):
  `docs/src/trace-viewer.md` and `docs/src/test-ui-mode-js.md`. A trace is a ZIP opened with
  `show-trace` or on `trace.playwright.dev`, which says that it loads the trace in the browser and
  sends nothing. Tracing every test is described as "performance heavy"; `on-first-retry` and
  `retain-on-failure` are other modes. UI mode has the test list, filters, a watch switch per test,
  a timeline, before and after snapshots, source, log and errors. These two pages do not mention
  comparing with a passing run.
- Gradle, [testing in Java projects](https://docs.gradle.org/current/userguide/java_testing.html):
  `--test-dry-run`.
- This repository: `step-evidence.md`, `run-records.md`, `history-and-logging-policy.md`,
  `history-debugging-gaps.md`, `test-watcher.md`, `test-watcher-wall.md`, `test-watcher-test-markers.md`, `recorder.md`,
  `app-explorer-redesign.md`, `performance-capture.md`, `shared-video.md`.
