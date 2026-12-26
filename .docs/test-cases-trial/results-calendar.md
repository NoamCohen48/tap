# Second trial: Fossify Calendar, "New event"

Version 1.12.2, 2026-12-26, on one leased DroidForge device (Android 15). The files were committed in this order, so
each step can be checked: `checklist.md`, `cases-calendar.md` (no code), `cases-calendar-source.md` (code, no bug
reports), then this one.

**Outcome: it finds serious problems, but it still does not predict what users report.** The bar for past bugs was
missed again.

| Measure | Bar | Catima | Calendar |
|---|---|---|---|
| Past bugs on the list, without the code | 60% (70% in the first trial) | 12 of 33 (36%) | 8 of 20 (40%) |
| The same, with the cases the code added | – | not measured | 9 of 20 (45%) |
| The app's own tests | 70% | 15 of 19 | none exist for this form |
| Useful new cases | 3 | 4, accepted by the user | 10 candidates below |
| Noise | at most 1 in 3 | not judged | not judged |

With 20 and 33 bugs, the difference between 36% and 40% means nothing. The wider checklist did not clearly help
this score. It did lead to most of the finds below.

## Found, with no report among the app's 758 issues

Searched by keyword, so a report in other words may exist.

| Case | What happens |
|---|---|
| 43 | Repeat every 69 years or more: the app crashes each time it is opened. Clearing its data was the only way back that was tried. Done twice; 68 years was fine |
| 45, 46 | An event whose repetition ends before it starts is saved and shown nowhere. The end date offered is today |
| 69 | Home, then the app's icon: the half-filled event is gone, also from Recents. Done three times |
| 70 | Rotate with the time picker open: OK does nothing. A picker opened after the rotation works |
| S2 | Delete the chosen calendar from the form, then tap Event color: the app crashes |
| S3 | A quick third Back drops the event without a question |
| 4, 5 | An all-day event from another app gets a day too many, and west of UTC starts a day early |
| 3 | An event from another app without an end cannot be saved as it is |
| 6 | A repetition sent by another app is dropped |
| 47 | "0 times" becomes "Forever" |

Smaller: 23, 44, 77.

Found again without knowing it: 39 (#220), 30 (#783), 31 (#1290, same cause), 74 (#1285), S1 (#166, #1477).

Withdrawn: 65. Two taps made two events only when they landed together. At 80 ms apart, three tries made one each.

## Past bugs it missed

| Kind | Reports |
|---|---|
| A repeating event with one more condition: another zone, a clock change, midnight, all-day | #165, #408, #540, #568 |
| What happens later: the next day's reminder, the message after saving | #1082, #1073 |
| Where the event is shown: across two months | #1357 |
| The same action by another control: the arrow in the app instead of Back | #803 |
| The question on leaving, for each field and not two of them | #49 |
| One exact value: 1 January 1970, 00:00; a web address as the location | #440, #1382 |
| Clock change and zone together, which only the code showed | #166 |

Repetition is where a pair of conditions matters most: 4 of 12. The checklist asked for pairs, but the walk covered
dialogs and rotation better than it covered repetition.

## How the counts were made

From 205 issues labelled `bug`: those about adding an event, or about how a new event is then shown or reminded, that
a try on one device could show. Left out: synced calendars, import and export, widgets, tasks, search, holidays, editing and
deleting. #1024 was left out because its cause is not given. Repeats are joined. One reader's judgement.

- On the list (8): #1290, #1285, #1177, #1019, #783, #220, #217, #5. Cases 40 and 82 count for #217 and #1019, but
  were not tried.
- Added by the code (1): #166/#1477/#216. That #216 has the same cause is a guess.
- Missed (11): #165, #408, #440, #540, #568, #803, #49, #1073, #1082, #1357, #1382.

## What the code is good for

11 more cases, 5 of them tried, 3 of those bugs. Few, but not findable from outside: nobody would think of
comparing today's clock change with the event's. Finding from the app first and the code second works well.

## What it says about Tap

- **A dropped connection leaves the device quarantined.** After adbd restarted, `release` failed because the port
  forward was already gone. A forward that no longer exists should count as removed.
- **Heads-up notifications and the shade get in the way** of a long walk.
- **A control is needed for each odd result.** It removed one false find here, and the "app does not open" check
  first passed for a wrong reason: `monkey` does not work on this device.
- **Reading the app's saved data** was the quickest way to see what a case really did. A client should use it where the
  app can be debugged, or open the item again where it cannot.

## Recommendation

Do not promise "all edge cases". Two trials say a list reaches about 4 in 10 of the bugs people later report.

What it does well is try many odd things on the real app and bring back a short list of proven problems. In both
trials that gave results worth having. So build that, small: walk, try, repeat as a person would, show only what is odd, and turn
the chosen ones into tests with `tap-author`. The bar was missed, so this is a new decision for the user, not a pass.
