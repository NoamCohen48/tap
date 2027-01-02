# Finding test cases automatically: tried five times, rejected

Decision, 2027-01-02. **Do not build it, and do not retry it in the forms below.** All cases, scores, output and programs are
on the branch [`docs/flow-author`](https://github.com/NoamCohen48/tap/tree/docs/flow-author/.docs/test-cases-trial), which is kept for that
and is not merged (closed pull request [#157](https://github.com/NoamCohen48/tap/pull/157)).

## The idea

A Tap client that looks at a feature, lists all its branches and edge cases, and turns the chosen ones into tests.
A second half, `tap-author` ([proposal](https://github.com/NoamCohen48/tap/tree/docs/flow-author/.docs/test-author.md)), would write each test and prove it on a device.

To measure the first half, each trial took a real open-source app and asked: of the bugs its users or makers really
found, how many would these cases have caught? The bar was 60%, set before the scoring.

## What was tried

| # | App | Method | Caught |
|---|---|---|---|
| 1 | Catima, loyalty cards | Checklist applied to the form by hand, without the source | 12 of 33, 36% |
| 2 | Fossify Calendar | A wider checklist; then the source code too | 8 of 20, 40% (45% with the source) |
| 3 | MedTimer, medicine reminders | A script lists every control and its choices; rules make the cases | 23 of 60, 38% |
| 4 | Tasks.org, to-do list | Also a table of the states a saved task goes through, and what can act on it in each | 21 of 68, 31% |
| 5 | Tasks.org 13.9.9 | A program *runs* 31 actions in generated states and compares every place a task is shown | 2 of 17, 12%, blind |

Trials 1 to 4 count a case *on paper*: it would have shown the bug. Trial 5 counts what a program really flagged, and
on other bugs, so its 12% does not compare directly with the rest.

## What failed, and how

- **A longer list did not help.** Four ways of making it stayed between 31% and 40%.
- **The source code did not help with known bugs.** It added 1 caught bug in trials 2 and 3, and none in trial 4.
- **Cases came near and did not catch.** In trial 4, 32 of 68 bugs had a case that did the right thing but lacked one
  value or one combination, or did not look at the place that was wrong.
- **Running the cases did not turn near into caught.** That was the last hope, and trial 5 was made to test it: 10 of
  its 15 misses were near again. A program that runs a list lacks what the list lacks.
- **Too many flags to read.** 255 of the 678 blind runs on the old version had at least one. Many were false:
  a setting no user can choose, a menu item with another name, lists that count differently by design.
- **It does not carry over.** Most of the runner's 1,300 lines know this one app: its database, screens and date
  rules. Another app needs them written again.

**The cause under all of it:** what limits the result is thinking of the right action, value or place. Lists, scripts,
source code and running do not supply that.

## What did work

- **Once an action is named, a program sees the bug.** After I read the fixes and added the missing actions, 7 more
  bugs showed in 13.9.9 and not in 15.15: 9 of 17. That is *not* a score, because the answers were known.
- **Real, unreported bugs turned up** in trials 1 to 4, mostly from reading the source. They were suggestions worth
  having, never full coverage. New flags from trial 5 on 15.15 were not confirmed: do not cite them as bugs.

## Limits of these numbers

One person made the cases and the marks. The sets are small: in trial 5 one bug is 6 points. Trial 5 was stopped
before all was settled; [its results](https://github.com/NoamCohen48/tap/tree/docs/flow-author/.docs/test-cases-trial/results-runner.md) list what is open and the mistakes
found in the run.

## `tap-author`, the writing half

Not built and not measured. It is dropped as well: an agent can already write and run a Tap test through `tap-agent`
when a person says what to test, and nothing here shows that a separate client would do better.

## Before anyone tries again

Not worth repeating: a better checklist, a bigger inventory, a state table, adding the source code, or running the
same cases by program. A new attempt needs a new source of *ideas*, such as the app's own past bug reports. Test it
first on bugs fixed after the version under test, with the rules and the output committed before reading the fixes.

[`app-rules.md`](app-rules.md) is a different idea: people write the rules and Tap searches for a way to break them. The
lesson carries over all the same. It finds only what its actions and values reach, so measure that early.
