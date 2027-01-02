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
