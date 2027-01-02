# Fifth trial: results

Rules: `rules-runner.md`. Program: `runner/`. Stored output: `flags-old.*` (13.9.9) and `flags-new.*` (15.15), both
committed before the changelog was read.

## Blind score: 2 of 17 caught, 12%. The bar was 60%.

| | Caught | Near | Missed |
|---|---|---|---|
| 17 counted fixes | **2 (12%)** | 10 (59%) | 5 (29%) |

Running the cases did **not** turn near misses into catches. They were not near because nobody ran them: they
lacked one value, one action or one place, and a program that runs the same list lacks the same thing.

| Fix after 13.9.9 | Mark | What the run had and lacked |
|---|---|---|
| Edit screen closes on rotation (#3009) | **caught** | `rotate`, in 18 states |
| All-day calendar events (#1534) | **caught** | event ends when it starts: `event changed too`, 3 states and one multi-select |
| Random reminder rings at once on a repeating task (#3904) | near | completes such tasks; never looks at when the next random reminder is due |
| Crash clearing completed tasks while grouped by list | near | clears, and groups by list, never both |
| Groups wrong by due date, descending | near | that group only ascending |
| Groups wrong by start date, descending | near | the one descending state had a crash I caused (below) |
| No list chip on subtasks in a custom filter | near | looks at chips and at drawer lists; has no custom filter |
| Completing twice from one notification | near | completes from it once |
| Deleting a new subtask in the form | near | adds one, never deletes it |
| Custom repeat's end date a day off, east of Greenwich (#3248) | near | sets one, but only in New York |
| Crash on a very large description (#3333) | near | three descriptions, all short |
| Right-to-left text in a subtask's name (#3489) | near | has Hebrew names, does not look at the side they stand on |
| Notification bundle taken apart | missed | one notification at a time |
| Comment's delete button invisible in dark theme (#3102) | missed | no comments, no dark theme |
| Several attachments shared at once | missed | shares text only |
| Link opens with Markdown off (#4423) | missed | no tap on a link |
| A task shared twice when it has several tags (#2404) | missed | no "Share" on selected tasks |

One person marked this, and 17 is few: one more catch moves the score by 6 points. Left out of the changelog's "fix"
lines: other features, accounts and sync, other devices, bugs that came after 13.9.9 (for example the keyboard, the
new date panels, the Save button, closing by itself), and entries too short to tell ("Fix date-time calculation
bugs", "Subtask sorting bug fixes", "Fix DST bug", "Fix notifications when 'Alarms & reminders' not allowed").

## Corrections to the blind run, found later

- **The crash when sorting by list is not a finding.** The app offers "list" for grouping only; the runner wrote a
  setting no one can choose. Its 11 crashes and the 55 "shown 0 times" flags on 13.9.9 are false alarms.
- **"Clear completed" never ran on 13.9.9:** that version writes "Clear Completed". The 11 "left a completed task"
  flags there are false.

## Not blind: the missing actions added

`runner/run5.py` was written *after* reading the fixes, so this is not a score of the method. It says whether a
runner could see these bugs once someone thinks of the action. One generated state, both versions; the user stopped
the work before this was finished.

| Fix | 13.9.9 | 15.15 |
|---|---|---|
| Deleting a new subtask in the form | the wrong one goes | clean |
| No list chip on a subtask (shown in a tag's list) | no chip | clean |
| Task shared twice | once per tag, 3 times | clean |
| Random reminder rings at once | rings within 5 s of completing | clean |
| Notification bundle taken apart | the other one leaves its group | clean |
| Groups by due date, descending | dated task under "No due date" | clean |
| Groups by start date, descending | dated task under "No start date" | clean |

With the two blind catches that is **9 of 17 (53%)**, still under 60%. Not settled: completing twice, clearing while
grouped by list, the end day east of Greenwich, the link in the list, and very large descriptions (13.9.9 crashes
at 2,500,000 letters, but 15.15 does too). Not tried: comments, attachments, right-to-left text.

## Not done

The new flags on 15.15 were not confirmed by hand and not looked up in the app's tracker, so none is a finding yet.
The known set of 68 was not scored. The false alarms were not fully sorted by cause.

## What it says

The list of actions, values and places decides what is found; running it adds certainty and many flags to read. The
unfound half is still a question of imagination, as in the first four trials.
