# Fourth trial: Tasks.org, adding and editing a task

Tasks.org 15.15 (F-Droid build, no account), Android 15. Found with `method.md`, now with step 1b.
Written before any bug report, test, changelog or source file of the app was read; scored by
`rules-tasks.md`. Frozen once committed. The app is well known and I may remember some of its history
from training; I used nothing I knew to be a report.

## 1. Inventory

The script ran 9 minutes on the form (`--choices 5`). By hand: the panels it opens but does not read.

| Thing | Values | Default |
|---|---|---|
| Checkbox | done, not done | not done |
| Name | text; more lines by a setting | empty |
| Start | none, a date, a date and time, **due date, due time, day before due, week before due** | none |
| Due | none, date, date and time; today, tomorrow, next Saturday, four times of day | none |
| Repeat | none, day, week, month, year, custom: every N of a unit, weekdays, day of month, ends never / on / after N | none |
| Repeats from | due date, completion date (row only with a repeat) | due date |
| Priority | four | third |
| List, tags, place | one, many, one; each made on the way | default list, none, none |
| Subtasks | many, each with checkbox and name | none |
| Reminders | when started, when due, N units before or after, repeating; at random; a date; on arriving or leaving | when started, when due, daily after due × 6 |
| Ring | once, five times, nonstop | once |
| Description, comments | text, picture | empty |
| Attachments | picture, sound, gallery, storage | none |
| Calendar | none, one | none |
| Timer | estimate, time spent, running or not | none |

**Links found:** a due date brings two reminder rows and "Ring"; a repeat brings "Repeats from"; a start
"due date" or "week before due" follows the due date; a place brings its menu. **Settings that change the
form:** defaults for every thing above, field order, back saves, more lines, Done saves, autoclose of the
date panel, times of day, all-day reminder time, quiet hours, persistent, swipe to snooze.
**Other ways in:** list "+" in a list, tag, place, filter or group; share text or files; selected text;
shortcut; widget; quick tile; voice; Tasker.

**Read later by:** list (due text, chips, group, order), search, filters (Today, Recently modified, own),
the drawer's counts, widget, notification, alarm, calendar event, timer notification, parent task.

## 2. The life of a task: states and actions (step 1b)

Read from the screen in each state.

| State | List row | Edit screen | Multi-select | Notification |
|---|---|---|---|---|
| N no date | complete, open, date | all, delete | tags, move, date, priority, share, copy, delete | - |
| D due later | same | same | same | - |
| O overdue, notified | same | same | same | complete, snooze, open, swipe, clear all |
| Z snoozed | same | same, plus a snooze row | same | comes again |
| H starts later | same, hidden by "Show unstarted" | same | same | - |
| R repeating | complete moves it to the next date; undo | complete; "Repeats from" | same | complete |
| C completed | reopen; "Clear completed"; hidden or at the bottom | reopen | same | gone |
| P parent | collapse, expand; complete takes subtasks | subtask list | takes subtasks | - |
| S subtask | drag in and out | open, complete, delete | same | own |
| T timer running | - | stop | same | stop, complete |
| X deleted | undo | - | undo | gone |

## 3. Cases

Each says what to do and, after the arrow, what must hold.

### A. Values

1. Empty name, nothing else set, save → no empty task, or a clear one; none left in the list.
2. Empty name with a due date, subtask or description, save → the task is kept and can be opened from the list and the notification.
3. Name of only spaces → as an empty one.
4. Name of 1,000 letters, and one long word → list, edit, notification and widget stay usable.
5. Name with a line break, pasted, with "multiline titles" off and on → same text in list, edit, notification.
6. Name with emoji, right-to-left text, combining letters → shown, searched and sorted right.
7. Name with quick-add words (tomorrow, 5pm, !!, #tag, @list) typed in the form → stays text there, or is taken out and set once.
8. Name with a link, phone number, Markdown marks → tapping the link opens it, tapping beside it opens the task; edit keeps the raw text.
9. Description with several lines, links, lists, 10,000 letters → kept exactly, scrolls, shown in list and notification as set.
10. Due in the past, today earlier than now, year 2100, 29 February → saved as set, right group, no odd reminder.
11. Due today without a time, saved before and after the all-day reminder time → notified at that time or, when past, once.
12. Due at 00:00 and 23:59 → stays on that day everywhere; not taken for "no time".
13. Pick a time first with no date set → today, or tomorrow when the time is past.
14. Take the date off a task with a time → the time goes too; reminders that need a due date go or do nothing.
15. Take only the time off → an all-day task; its reminder moves to the all-day time.
16. Date panel: close it with Back, outside tap, drag and Cancel after a choice → each keeps or drops the choice the same way.
17. Date panel, autoclose on, choose a date and want a time → both can still be set.
18. Typed date (keyboard sign), wrong and outside the range → refused with words.
19. First day of the week set to Monday and Sunday → calendar and "next Saturday" and weekday buttons agree.
20. 24-hour clock and another language → times of day, chips and repeat text right.
21. Custom repeat N empty, 0, 1, 999 → refused or right; no endless loop.
22. Repeat ends after N: empty, 0, 1 → last one ends as said.
23. Repeat ends on a date before the due date, and on it → no further one after it.
24. Custom week with no weekday chosen, with all seven, with a day other than the due date's → next date right.
25. Custom month on the 31st, last day, "second Tuesday", fifth weekday → next dates right across short months.
26. Yearly on 29 February → next year has a date.
27. Repeat every few minutes or hours → next one is after now with a time.
28. Reminder N units before: empty, 0, 999 → right row text and right alarm.
29. Repeating reminder with interval empty or 0, repeats 0 → no endless notifications.
30. Reminder on a date in the past → said, or fires once; not each time the task is saved.
31. Two equal reminders → one notification.
32. Random reminder, several times → comes at some time, again after that, not after completion.
33. Priority each of four → colour in list, edit, notification, widget; filter and sort by it.
34. New tag typed in the picker, one that exists in other letter case, with a comma or slash → one tag, assigned.
35. Three tags, take off one, close the picker with Back → the choice is kept.
36. New list or place made from the picker → chosen and kept after going back.
37. Place with coordinates only, renamed, deleted while the task has it → chip and reminder right.
38. Attachment from each of four sources, big, two with one name, deleted at the source → opens again after a restart; gone on delete.
39. Estimate and time spent: 0, 59 min, 24 h and more → kept and shown in the same unit.
40. Comment, and comment with a picture only → kept, shown once, also when the task is not otherwise changed.

### B. Links, both orders

41. Start "due date", then set due → start equals due. Then move due → start moves.
42. Start "week before due", then take due off → start goes or stays, and the row says which.
43. Start "due time" with a due date that has no time, then add a time → start follows.
44. Start later than due → allowed or refused with words; the task is still seen when due.
45. Open a saved task with a relative start, change only the name, save → start unchanged, still relative.
46. Set a repeat without a due date, then complete → a next date from today, not none and not a loop.
47. Set due, delete the "when due" row, move due → the row does not come back.
48. Set due and take it off and set it again → default reminders come once, not twice.
49. Change repeat from weekly custom to daily and back → old weekdays do not stay.
50. Set weekly on Monday with due on Wednesday → due moves or the first one is kept; list and form agree.
51. Add a default reminder in settings, open an old task → old one unchanged.
52. "Repeats from completion", then turn repeat off and on → row and stored choice agree.
53. Move the task to another list, with subtasks and tags → all move, tags stay, order kept.

### C. Pairs that decide one outcome

54. Reminder "when started" and start hidden → notified at the start, and shown in the list then without a restart.
55. "When due" and "when started" at the same moment → one notification.
56. Repeat with start "a fixed date" and due → both move by the same step.
57. Repeat with due and an extra reminder on a fixed date → the reminder moves or goes; not in the past.
58. Repeat "from completion", completed early, late, on another weekday, with a time → next date counted from today, time kept.
59. Repeat "from due", overdue by several steps → next date is in the future or the next step, as said; no pile of notifications.
60. Repeat ends after 3, completed three times → then stays completed; count shown right each time.
61. Repeat with subtasks completed → subtasks reopen for the next one, with their own dates moved or not.
62. Repeating subtask under a parent that does not repeat, and complete the parent → subtask not left open or alive.
63. Repeat with a calendar event → event moves or a new one is made; the old one stays right.
64. Repeat with timer running or time spent → stops and starts at zero.
65. Quiet hours with due inside them → comes at their end, once; quiet hours over midnight and with equal start and end.
66. "Ring nonstop" or five times with quiet hours, silent phone, or two at once → stops on complete, snooze, swipe.
67. Persistent on, swipe and "Clear all" → comes back; with "swipe to snooze" after its time.
68. "Show unstarted" off with a parent that starts later and a subtask that does not → subtask can be found.
69. "Show completed" off, "completed at the bottom", "completed subtasks" → each combination shows what it says.
70. Sort by due, start, priority, title, modified, created, list, with grouping by another and each direction → order right inside each group; tasks without the value have a place.
71. "My order" with grouping, subtasks and a new task "on top" on and off → drag keeps its place after a restart.

### D. Outcomes by structure

72. Subtasks three deep: complete, delete, move, copy the top one → all levels follow, undo brings all back.
73. Collapse a parent, restart, edit a subtask by search → the state is kept; the task can be reached.
74. Subtask with its own due date in Today filter whose parent is not today → shown, with or without the parent.
75. Subtask due before the parent, grouped by due date → each shown once, in one group.
76. Add subtask with an empty name, and Enter in its name → no empty subtask; the next line starts.
77. Add, reorder, check and delete a subtask in the form, then save; and then discard → stored, or not at all.
78. New subtask to a new task never saved before → saved together, same list, defaults applied (tags, dates).
79. Counts in the drawer with hidden, completed, subtask, deleted tasks → equals what the list shows.
80. 500 tasks and a task with 50 subtasks → list, collapse and edit work.

### E. Later: the state table

*From notified (O):*

81. Complete from the notification → completed in an open list, no more reminders, notification gone.
82. Complete in the app while the notification shows → it goes.
83. Snooze for an hour, then edit the name → still snoozed, new name in the notification.
84. Snooze, then move the due date → snooze is dropped or kept, once notified, not twice.
85. Snooze, then complete → no notification at the snooze time.
86. Snooze a repeating task, then complete → the next one has no old snooze.
87. Snooze to a picked time in the past → refused or at once.
88. Snooze twice → only the later time is used, one row in the form.
89. Open from the notification, press Back → goes to the list; the notification is still there or gone as set.
90. Open the edit screen from a notification while another task is open and changed → the other one is saved or asked about, not lost.
91. Two notified: complete, snooze or swipe one → the other stays with its own actions; the group count is right.
92. Snooze from the bundle for several at once → all snoozed.
93. Delete the task or move due to tomorrow while the notification shows → it goes.
94. Change name, description or priority while the notification shows → shows the new one, does not ring.
95. Daily reminder after due × 6: leave it six days, then edit → no seventh, count not restarted.

*From repeating (R):*

96. Complete, undo → old date, same repeat count, reminder at the old time, subtasks as before.
97. Complete twice quickly → two steps or one, not a skipped one and not a wrong count.
98. Complete from edit screen, list, notification, widget and multi-select → same next date and same reminders.
99. Complete with unsaved changes in the edit screen (new due, new repeat) → the changes are used for the next date.
100. Complete the last one, then reopen it → repeat ended, date kept.

*From completed (C):*

101. Reopen in the list and in the form → open again, reminders set again, not for a past time; parent reopened.
102. Edit a completed task (name, due) → stays completed, no reminder.
103. Set a repeat on a completed task → stays, or becomes the next one; not both.
104. "Clear completed" with a completed parent and an open subtask, a completed repeating task, and one hidden by a filter → only completed ones of this list go; undo.
105. Reopen a subtask of a completed parent, and complete the last open subtask → parent as it was.

*From hidden (H) and timer (T):*

106. Take the start off, or move it to the past → shown at once.
107. Complete, delete or snooze with a timer running → timer notification goes, time is added once.
108. Start timers on two tasks → both count, each stop ends its own.

*From parent and subtask (P, S), and deleted (X):*

109. Drag a task into another, out again, and into its own subtask → parent right after a restart; no loop.
110. Complete a parent with open subtasks, undo → only those that it completed reopen.
111. Delete a parent, undo → subtasks, tags, reminders, attachments, calendar event back.
112. Delete from the form, from multi-select and by "Clear completed" → each asks or offers undo, notification and event go.
113. Delete a task that is open in the edit screen by way of the notification or widget → no crash, not saved again.

*Many at once:*

114. Multi-select with different dates, tags, lists, priorities, then change one thing → only that thing changes; mixed tags are shown as mixed and kept.
115. Multi-select reschedule on a repeating task, one with a time, one with none → times kept or set as chosen.
116. Copy one with subtasks, tags, reminders, attachments, repeat, completed → the copy has all, is open, has its own reminders and calendar event.
117. Select, then rotate, scroll, filter or complete one of them → selection right.
118. Select all with collapsed subtasks and closed groups → says and does the same number.

### F. Outside

119. "+" in a tag, place, list, Today, priority filter, and group header → the new task has that value and is seen in the list.
120. Share text, a link with a title, a picture, several files; select text → right name and description, attachments kept; twice in a row gives two.
121. Shortcut, quick tile and widget "+" while the form is open with changes → old one saved or asked.
122. Widget: complete, open, date, collapse; after an edit in the app → shows the change; "Today" moves at midnight.
123. Zone changed, daylight saving → due time stays the wall time in list, form, notification and alarm; all-day stays on its day.
124. Midnight passes with the list open → "Today", overdue and groups change.
125. Restart of the phone, app update, force stop → reminders, snooze and timers still come.
126. Notifications, exact alarms or calendar permission refused or taken back → said; saving works.
127. Settings changed later: times of day, all-day time, default list deleted → old tasks right, new task has a list.
128. Delete the list, tag or place that an open form or a saved task uses → form saves somewhere that exists.
129. Dark theme, large font (200%), small and wide screen → rows, date panel and buttons usable.
130. Calendar event deleted, moved or renamed in the calendar app → the row and the task right; deleting the task deletes it.

### G. Ways out

131. Back, up, save, home, recents with a kill, on a new and a saved task, for each kind of thing changed (name, date, tag, subtask, reminder, attachment, comment, timer) → kept, or asked; "back saves" on and off.
132. Change and set back, then Back → no question, not "modified".
133. Rotate, or dark mode changes, with a panel, picker or keyboard open → choices kept.
134. Leave to the picker, camera or map and come back with nothing → form unchanged.
135. Save twice quickly; check the checkbox and save → one task, completed.
136. Discard a new task with subtasks, attachment or calendar event → none of them is left behind.
137. The app is killed with the form open for a day → opens with the same text or a clean list, no crash.

### H. Readers

138. Search by name, description, tag, comment; with `%`, `_`, quote, accent, other case → right results, also completed or not as said.
139. Own filter by due, start, priority, tag, "is subtask", "repeats", and not / or → right tasks; `+` in it takes its values.
140. Calendar event gets name, description, time, all-day, estimate as length → changes later reach it.
141. Voice reminder and notification read an empty name, emoji, Markdown → no crash.
142. Share and copy of a list with subtasks, hidden and completed ones → text matches the list.

**Left out on purpose:** backup, account and sync, colours of lists, buying; two things with no outcome in
common (for example priority with place).
