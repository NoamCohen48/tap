# Fifth trial: running the cases instead of listing them

Written before the runner exists and before any entry of the app's changelog was read. I only counted
its lines that contain "fix" (158 after 13.9.9).

**Question:** does a program that does every action in every state, and compares every place that shows the
task, catch the bugs that the written lists of `results-tasks.md` came near to?

**App and feature:** Tasks.org, adding and editing a task and its life after saving, as in `rules-tasks.md`.

## Two sets of bugs

- **Known set:** the 68 bugs of the fourth trial. I have read them all, so the runner is built knowing
  them. Its number says what is *possible*, not how good the method is.
- **Unseen set:** the changelog's fixes after 13.9.9 (May 2024) up to 15.16.1. The runner is built on
  15.15, committed, and then run on 13.9.9. Only after that run is stored is the changelog read.

Between the freeze and the run on 13.9.9 only the way to *reach* a control may change (another id, another
button), not the values, actions, places or checks. Each such change is listed.

## Which fixes count

The fix is of this feature, on a phone without an account (the exclusions of `rules-tasks.md`), and the
bug was there in 13.9.9. That is decided from the code: the fix's commit changes code that 13.9.9 has in
the same broken form. Bugs that came after 13.9.9, and entries too short to tell, are left out and counted.

## The marks

- **Caught:** the stored run on 13.9.9 has a flag that is this bug.
- **Near:** the run did the action in a state close to it, but lacked a value or a place.
- **Missed:** neither.

Only *caught* counts. The bar stays 60%. A case that would catch it "on paper" is not caught.

## Also reported

- **False alarms:** flags that are not a bug, by cause, and how many flags a person must read.
- Time per case, and what had to be written for this app alone.
- What is new: flags on 15.15 that have no report.
