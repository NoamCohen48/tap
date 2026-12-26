# Third trial: MedTimer, a time based reminder

Version 1.26.11, 2026-12-26, on one leased DroidForge device (Android 15). Committed in this order:
`method.md` and `inventory.py`, `cases-medtimer.md` (no code), `cases-medtimer-source.md` (code, no bug
reports), then this file.

**Outcome: better on the form itself, not better overall.** The inventory was made for the form only.
Most reports are about what happens to a dose *after* the reminder comes, and that part was only looked at.

| Past bugs on the list | Yes | Partly | No | Yes, in percent |
|---|---|---|---|---|
| The form: values, days, times | 11 | 2 | 7 | 55% of 20 |
| Afterwards: dose, notification, stock, overview | 12 | 7 | 21 | 30% of 40 |
| **All, without the code** | **23** | **9** | **28** | **38% of 60** |

The code added one more (#1252). The bar is 60%. Catima had 36% and Calendar 40%, so the total did not
move. The split was made after seeing the result, and I did the counting alone.

Counted: reports labelled as bugs about this reminder, its settings, notification, dose and stock, with
a described behaviour. Left out: 147 of 210, about interval and stock reminders, extra doses, analysis,
tags, backup, sign-in, build, translation, single devices, or without a clear behaviour. Three pairs of
reports of the same bug count once each.

- Yes, form: 1308, 1080, 974, 101, 445, 355, 561, 182, 548, 1006, 224.
- Yes, afterwards: 1718, 1694, 1287, 1012, 1515, 1046, 514, 205 (and 181), 1241, 1876, 1389, 1397.
- Partly: 316, 493; 1494, 1487 (and 1143), 481, 475, 892, 1518, 1671.
- No, form: 925, 1359, 1656, 640, 1115, 1201, 289.
- No, afterwards: 1715 (and 1327), 1662, 1923, 1625, 1607, 1589, 996, 1557, 1524, 1253, 1252, 1077, 1022,
  979, 831, 633, 291, 1073, 912, 924, 927.

## Why it missed them

A dose has states (coming, reminded, rescheduled, taken, skipped, deleted), and each state offers its
own actions. I listed the states but never which actions each one offers. So "raise again", "reschedule"
followed by "delete", or two doses in one notification of which one is taken are not on the list.
**About 13 of the 37 not fully on the list are two actions in a row on one dose, or on one of several.**

The rest: another place that shows the value (#1923, #1662, #1201, #289), the app left open overnight
(#1715), the alarm screen (#912, #924, #927), and how a field is typed in (#1359, #1656, #925, #640).

## Found, with no report among the app's 578 issues

Searched by keyword, so a report in other words may exist. About 15 of the 105 cases were tried.

| Case | What happens |
|---|---|
| S1, 13 | **Active from more than 31 days ahead: no alarm is set.** The overview promises the dose on that day. With 15 January an alarm was set, with 15 February none, also after opening the app again. A later start of the app, another reminder or a restart should set it once the day is near (from the code, not tried) |
| 15 | **Active days -5 with 5 pause days: the app crashes, and again each time it is opened** (three of three). The keyboard offers the minus. Clearing its data, which also deletes all medicines, is the only way back found |
| S4, 20 | A medicine renamed to nothing, with "Hide medication name in notification" on: the app crashes when the reminder is due, and no reminder comes. With a name it works. Adding a medicine refuses an empty name; renaming accepts it |
| S6 | Correct a dose to a later time, after its following dose was taken: a second following dose is scheduled. Seen with a delay of 0:00 |
| S5 | Stock 1, dose 2: taken, then changed to skipped, leaves a stock of 2 |
| 14 | Active days 0: accepted, and it never reminds again. Nothing says so |
| 68 | Delete a reminder while its notification shows: the notification stays |
| 4 | "1/2" counts as 1. The window that asks for the dosage does show it |

The first came from the code, the second from the inventory without the code.

Worked, with enough stock: 51, 53, and taken or skipped then raised again (stock and number of doses correct).

## The script

`inventory.py` knows no app, and ran on both. On the calendar it found the links between the fields; on
MedTimer the settings, their choices, and the date rows that a switch shows. It took 3 to 10 minutes a
screen, because it opens the form again for every choice. The calendar run used its first version, and
both long runs were cut off before the last rows.

It does not see: controls without any name (MedTimer's pencils), links that only show on another screen,
and what a screen behind a row contains. Each screen was a run of its own.

## Findings about Tap

- The driver ended by itself once, just after the notification shade was closed, while a system window
  without content had the focus. The next commands said the connection was lost. Cause not found.
- Tap's index for `class=Button` counts differently from the lines `[Button]` in the snapshot, so a
  button without a name is hard to point at.

## Recommendation

Build the finding half around the inventory, but of the whole life of the thing, not of the form alone.
`method.md` now has that as step 1b. It has not been tried on an app I had not seen, so its score is not
known.
