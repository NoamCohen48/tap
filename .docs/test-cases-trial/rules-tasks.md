# Fourth trial: the scoring rules

Written before the case list, and before any bug report, test, changelog or source file of the app was
read. In the third trial the split between "the form" and "afterwards" was made after the scoring; here
it is fixed first.

**App:** Tasks.org 15.15 (`tasks/tasks`), F-Droid build, no account.
**Feature:** adding and editing a task, and the life of that task after it is saved.

## Which reports count

Every report in the app's tracker that carries the bug label, open or closed. A report **counts** when a
person using this feature on a phone without an account could meet the bug. Left out, with the reason
noted for each:

- **sync** with a server, another app's provider or an account;
- **other device kinds:** watch, tablet-only, desktop, iOS;
- **not this feature:** settings, backup, themes, list and filter editors, widgets' own look, purchases;
- **wish or question,** or a report the maintainer closed as not a bug;
- **not enough** in the report to say what was done;
- **build, translation or performance** alone.

A widget or a filter that shows a *task* wrongly counts. The same bug reported twice counts once.

## Form or afterwards

- **Form:** everything up to the save, and that what was entered is what is stored.
- **Afterwards:** everything a saved task does or has done to it: notification, repetition, completion,
  snooze, sorting, subtasks moved in the list, deletion, filters.

A report that needs both goes to *afterwards*.

## The marks

- **Yes:** one listed case, done as written, would show the bug. Its set-up and its check are both named.
- **Partly:** a listed case does the thing but does not check the place that is wrong, or leaves out a
  value or state the bug needs.
- **No:** neither.

Only **yes** counts for the score. When in doubt between two marks, the lower one.
The bar stays 60%, as in the first three trials (36%, 40%, 38%).

The second file, `cases-tasks-source.md`, is scored apart and not added to the first number.
