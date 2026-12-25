# Compare a failed run with the last passing one

Design proposal, 2026-12-25. **Not approved, and nothing here is built.** The names of settings and
commands below are suggestions.

Line up a failed run of a test with the last run that passed, and point to the first step that differs.
It would be a tab in `tap-test` and in the saved run file, not a tool of its own. The data mostly exists:
`TestService` knows which calls belong to a test, and a run can be saved as one file (`tap_run_file`).
Missing are passing runs that are kept, the matching of steps, and the comparison. The daemon does the
comparing, so every client can show it.

## Keeping passing runs

A passing run keeps its calls, results, trees, pictures and source text, without video or log. One
run is kept per test and *setup* (Android version, screen size, density, locale, font scale): the
newest that passed.

- **Disk.** With 11–19 KB per different screen, measured in an app-explorer run, 100 tests of 20 screens need about
  22–38 MB per setup. This is arithmetic, not a measurement of a real suite.
- **Time.** The screens around every input must be kept for passing tests too. That made the Python
  device suite 13% slower on an API 34 emulator (`step-evidence.md`). Writing the run at the end of the
  test comes on top and is not measured.
- **On a developer's machine** they are kept by default beside the run records.
- **On CI** the machine is thrown away. `TAP_PASSING_RUNS=DIR` names a folder that the job restores
  and saves with its normal cache. Only a job on the main branch should save it; a pull request
  reads it. With no passing run, the file says "nothing to compare with" and is otherwise complete.

They hold the same data as a saved run file, with the same limit: text is redacted, pictures are not. So
a CI cache of passing runs can hold passwords in pictures. Passing runs are owned by the runner's folder,
not by daemon history, which rolls over.

## Matching steps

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

## What counts as a difference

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
