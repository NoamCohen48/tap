# Fourth trial: results

Tasks.org 15.15, scored by `rules-tasks.md`, which was committed before the first case was written. The
lists are `cases-tasks.md` (142 cases, no code) and `cases-tasks-source.md` (11 more, from the code).

## Score

150 reports carry the bug label; it was last used in 2022. 79 are left out by the rules (sync, settings,
other devices, wishes, too little said). The other 71 are 68 bugs.

| | Yes | Partly | No | Bugs | Yes |
|---|---|---|---|---|---|
| Form | 6 | 12 | 13 | 31 | 19% |
| Afterwards | 15 | 20 | 2 | 37 | 41% |
| **Together** | **21** | **32** | **15** | **68** | **31%** |

The eleven cases from the code add none.

| Trial | App | Yes | Form | Afterwards |
|---|---|---|---|---|
| 1 | Catima | 36% | | |
| 2 | Fossify Calendar | 40% | | |
| 3 | MedTimer | 38% | 55% | 30% |
| 4 | Tasks.org | **31%** | 19% | 41% |

**The bar of 60% was missed again, and the total is the lowest of the four.**

**Did step 1b help?** Perhaps a little, and not enough. *Afterwards* went from 30% to 41%, but with about
40 bugs on each side, in different apps and with a split first made after the fact, that difference can
be chance. Five of the fifteen come from cases the state table gave (#47, #443, #987, #1588, #1894); the
others come from the older rules. Only two bugs were missed without any related case, so the table does
reach the right places.

**The form fell to 19%.** Part of it is this app: it has far more on its form, and several reports are about
looks, voice and one phone's gallery. Part is mine: the rule for pairs asks for time spent with the
timer, and no case has it (#761); the inventory lists every default, and no case tries them (#1638).

## Why "partly" is so large

32 bugs have a case that comes near. In 11 the case does the right thing but does not look at the place
that is wrong: the calendar event, the widget, an icon, whether a ring goes on. In 21 it lacks one
value or one combination. "Yes" and "partly" together are 78%.

So the list now names nearly every place where bugs were, and still would not have caught them. A longer
list does not repair that: every action, in every state, looked at in every place, is thousands of lines
for this one form. That is work for something that runs, not for something that is read.

One person made the list and the score. The label's bugs are old, up to 13 years, and many were in
screens since rebuilt.

## Found, with no report among the app's 2,851 issues

Tried on Android 15. "No report" is a keyword search of titles, texts and comments.

| | What happens | Control |
|---|---|---|
| S1 | Weekly on Saturday, from completion date, ends 30 December. Completing it on 26 December gives 2 January, and the row still says "ends on December 30". | From the due date it ends. |
| S2 | Every 1,120 hours, ends 26 January: completing it gives 11 February. | S1's control |
| S3 | A repeat that ends 30 December: open "Custom", change nothing, OK. It now ends 26 January. | The row and database before |
| S4 | A task is open with a changed priority, its reminder comes, "Complete" in the notification, then save: the task is open again. | With nothing changed it stays completed. |
| S9 | A repeating task with one subtask done: complete it, "Undo". The subtask is no longer done. | Without a repeat the subtask stays done. |
| 46 | A repeating task without a due date: complete, "Undo". It now has a due date, today. | - |

S1 to S4 came from the code. S9 and 46 follow from the first list (96, 110 and 46); the code said
where to look. Each was run once, S4 with its reminder time put into the database.

Also seen, and already reported (#432, #4829): an all-day task due on Sunday is due on Monday in a zone
14 hours ahead.

Not tried: S5, S6, S7, S10, S11, and most of the 142 cases. Nothing was reported to the app.

## Findings about Tap and the script

- The script needed more than 10 minutes with 12 choices a row and about 9 with 5.
- A row that shows the time ("Created … 09:22") looks like a new row at each opening. It should leave out
  text that changes by itself.
- `text=` cannot match text that has a comma, such as a date.

## Recommendation

Stop improving the list: four ways of making it gave 36, 40, 38 and 31%. Do not promise "all the edge
cases".

What did work each time is finding real, unreported bugs, and here the code was the best guide: it scored
nothing on old bugs and gave four of the six new ones. If the tool is built, build the half that writes
and proves a test for a case someone chose, and let the finder be a source of suggestions: the inventory,
the state table and a read of the code.

The step not tried is to *run* the state table: do every action in every state and compare every place that
shows the task with what the form says. That is where the 32 "partly" bugs are.

## Every bug counted

**Form**

| Report | Listed | Case, or what was missing |
|---|---|---|
| #4 | no | voice input is named as a way in, never tried |
| #80, #152 | partly | 131 Back; not in "My order", not how many Backs |
| #113 | partly | 38 opens the picture, does not look at its size |
| #139 | no | the app twice in the share menu |
| #163 | yes | 34 |
| #168 | partly | 133 keeps choices when rotated; the bug was in a quick-add bar since removed |
| #194 | no | moving the cursor with arrow keys |
| #275 | yes | 120 |
| #496 | yes | 39 |
| #570 | no | voice input in another language |
| #674, #1543 | yes | 38 |
| #688 | no | full-screen mode forced on |
| #761 | no | time spent set by hand, then the timer: a pair rule C should have given |
| #771 | yes | 40, 131 |
| #900 | partly | 38 records sound; not with the microphone in use |
| #947 | no | Back in the custom repeat window; 16 has only the date panel |
| #1071 | partly | 7 has "@word" in the name, not in a subtask |
| #1224 | no | edit screen changed while a task is open |
| #1301 | partly | 9 has links in the description, not the jump on touch |
| #1350 | partly | 45 has a start "due date"; not from a default, with a repeat and no due date |
| #1380 | partly | 36, 37 place picker; no search error |
| #1448 | partly | 43 has "due time"; not from a default |
| #1467 | no | two calendars with one name |
| #1485 | no | priority row moved to the top |
| #1536 | partly | 9 has 10,000 letters; an inline picture is far more |
| #1603 | no | voice button gone |
| #1617 | no | which end of the pin marks the place |
| #1638 | no | default due "today": no case tries each default |
| #1676 | yes | 48 |
| #1871 | partly | 38; attachment folder not changed |
| #1913 | partly | 20 other language, not in the timer |

**Afterwards**

| Report | Listed | Case, or what was missing |
|---|---|---|
| #2 | partly | 141 reads names aloud, not in another language |
| #22 | yes | 79 |
| #36 | partly | 14 takes the date off; the event is not looked at |
| #44 | partly | 66 "nonstop": checks that it stops, not that it goes on |
| #47 | yes | 112, 130 |
| #63 | partly | 54 looks at the list, not the widget |
| #65 | partly | 124 looks at the list, not the widget |
| #77 | partly | 38 deletes; the row's icon is not looked at |
| #100 | yes | 124 |
| #263 | partly | 140 all-day event; its reminder is not looked at |
| #443 | yes | 116 |
| #482 | partly | 4 long name; not in the snackbar |
| #525 | partly | 67; not cleared by another app |
| #657 | no | pull to refresh |
| #713 | yes | 123 |
| #963 | partly | 46 and 63 have the two halves |
| #987 | yes | 94 |
| #1126, #1534 | yes | 140 |
| #1191 | yes | 70 |
| #1238 | yes | 63 |
| #1239 | yes | 130 |
| #1263 | partly | 59 overdue repeat, without a start date |
| #1374 | partly | 58; not in a zone far from Greenwich |
| #1407 | partly | 72 copies and moves; not one after the other |
| #1440 | partly | 56 has a fixed start, not a relative one |
| #1454 | yes | 70 |
| #1458 | partly | 66 has two at once; checks that it stops, not that it goes on |
| #1539 | partly | 80, 118; far fewer tasks, no delete |
| #1553 | partly | 69, 139; not the filter "completed" |
| #1561 | partly | 70; not per kind of list |
| #1588 | yes | 83 |
| #1602 | partly | 109; how the drag looks is not checked |
| #1634 | partly | 58, 123; not together |
| #1725 | no | own completion sound |
| #1776 | yes | 140 |
| #1889 | yes | 61 |
| #1894 | yes | 91 |
