# Cases for the third app: MedTimer 1.26.11, a time based reminder

The feature: add a medicine's time based reminder, change its settings, and get reminded. Made with
`method.md`. Written before opening the app's code, tests or bug reports, and before trying a case.
Not changed afterwards; corrections are in `results-medtimer.md`.

## Inventory

**Things** (from `inventory.py`, default in brackets): dosage (empty), time (8:00 AM), enabled (on),
active from / until with a date each (off), dosing instructions (empty, or a sample), cyclic: first day
(tomorrow), active days (1), pause days (0); weekdays (all), days of the month (all), enter dosage when
taken (off), mark as taken automatically (off), notification priority (as the medicine), a reminder for
the following dose with its own dosage and delay (0:00).

**Links**: "Active from" shows its date, "Active until" shows its date. The medicine's own settings that
reach the reminder: name, colour, icon, priority, cannot be skipped, notes, tags, stock, expiry.

**What the app does with it**: the card and its summary line; the overview (past, today, coming days);
the calendar; the notification with Taken, Snooze and dismiss; the next alarm; the following dose; the
stock and its run-out date; the event, which can be edited, taken later, skipped, rescheduled; analysis;
export; backup and restore; the widget.

**What changes it from outside**: the app's settings (exact or not, weekend mode, repeats, what a
dismissal does, cannot be skipped, combined notifications, snooze length, date format), clock, date and
zone, notification and alarm permission, battery saving, do not disturb, language, restart.

**Ways out**: every setting is saved at once; the add window has Create and Cancel; Back, Home, rotate.

## A. Value

1. Create with no dosage.
2. Dosage of only spaces.
3. Dosage with words, very long.
4. Dosage "1,5", "1.5", "½", "0", "-1": the stock takes off the right amount.
5. Time midnight 12:00 AM and 11:59 PM.
6. Time a minute ago when creating: remind now, or tomorrow?
7. Time one minute ahead: reminds at that minute.
8. Two reminders of one medicine at the same time.
9. Dosing instructions long, with line breaks and emoji: card, notification, overview.
10. Active until earlier than active from.
11. Active from and until the same day: that day only.
12. Active until yesterday: no more reminders, and the card says so.
13. Active from in the future: nothing before, the first one on that day.
14. Active days 0; pause days 0.
15. Active days or pause days empty, negative, very large.
16. First day of the cycle in the past, far past, and in the future.
17. No weekday chosen.
18. No day of the month chosen; only the 31st; only the 29th to 31st in February.
19. Delay of the following dose 0:00; 23:59; more than a day.
20. Medicine name empty, only spaces, very long, the same as another medicine.

## B. Link

21. Turn "Active from" on, choose a date, off, on again: is the date kept, and is off really off?
22. Active until set first, then active from later than it.
23. Change the time after today's reminder came: a second one today?
24. Change the time to later after today's was taken.
25. Change the time while the notification is up: what does the notification and the overview say?
26. Change the dosage while the notification is up, then Taken: which dosage is logged and taken from stock?
27. Rename the medicine: past events, the waiting notification.
28. Turn the reminder off while its notification is up; and while snoozed.
29. Turn it off and on again after today's time: does it come again?

## C. Pair (things that decide the same day or the same taking)

30. Weekdays with days of the month: both must match (e.g. Monday and the 13th).
31. Cycle with weekdays: does a pause count calendar days?
32. Cycle with days of the month.
33. Cycle with active from: which day is the first?
34. Weekdays with a date range that has none of those days.
35. Automatic taking with "enter dosage when taken".
36. Automatic taking with stock at 0, and stock less than the dose.
37. Automatic taking with a following dose.
38. Enter dosage when taken, from the notification, from the overview, and dismissing the question.
39. Cannot be skipped with the dismissal set to skip.
40. Following dose delayed past midnight, when the first has weekdays set.
41. Following dose with its own weekdays, cycle or date range.
42. Following dose of a following dose; delete the one in the middle.
43. Dosage that is not a number with a stock.
44. Two medicines at the same time, combined: Taken takes both; one of them has "enter dosage".

## D. Outcome

45. Overview on a coming day shows only what is due that day, for a cycle, weekdays and a date range.
46. Overview on a past day keeps what was there after the reminder changed.
47. The calendar shows the same days as the overview.
48. The card's summary line with every setting on.
49. Run-out date with a cycle, weekdays, two reminders, and an end date before the stock is used.
50. Run-out date when the reminder is off, or takes itself automatically.
51. Skipped takes nothing from the stock; changing taken to skipped gives it back.
52. Change an event's dosage after it was taken: the stock follows.
53. Delete a taken event: the stock, and is the reminder raised again?
54. Mark as taken twice, from the notification and the overview.
55. A coming reminder marked as taken early: does it still come at its time?
56. A coming reminder skipped early.
57. Taken at another time, on another day.
58. Rescheduled past midnight, or before now.
59. Export with a comma, quote, line break and emoji in the name or dosage.
60. Backup, then restore: every setting is the same, and the alarm is set again.
61. The widget shows the next one, and changes when it is taken.

## E. Later

62. The next day the reminder comes again.
63. Yesterday's was not answered: what happens when today's comes?
64. Snooze: comes again after the set time; snooze twice; snooze past midnight.
65. Snooze, then take it in the overview: it does not come again.
66. Snooze, then change the time or delete the reminder.
67. Automatic repeats stop after taken, skipped, deleted, turned off, and after the set number.
68. Delete the reminder, or the medicine, while its notification is up; then tap Taken.
69. Restart, or the app updated, with a reminder due while the phone was off.
70. Several days off: are the missed ones shown, how many notifications?
71. The clock put forward past the time; put back before it: a second one?
72. Another time zone: 8:00 stays 8:00 local; the past events and the last one.
73. The night the clocks change with a reminder in the hour that is skipped, and in the one that is twice.
74. Two reminders a minute apart: the second does not replace the first.
75. Duplicate a reminder: is it independent, with the same settings?
76. Delete a reminder that has a following dose.

## F. Outside

77. Notification permission refused, then allowed: are the missed ones shown?
78. Exact alarms allowed, then taken away.
79. Weekend mode: a reminder before, inside and after its time range; at a day edge.
80. Weekend mode with a following dose, or a cycle.
81. Repeats on, dismissal set to snooze or do nothing.
82. App ended by the system before the time; force stopped.
83. 24 hour clock, another language, right-to-left; date format setting.
84. Language changed: are weekday and month texts, and saved values, still right?
85. Dark theme and font size at the largest: card, add window, notification.
86. Do not disturb and silent with the high priority and the full-screen alarm.
87. Many medicines and reminders at once.

## G. Ways out

88. Rotate or Home with the add window open and values typed.
89. Rotate or Home with the time picker, the weekday list and the cycle number open.
90. Back out of the add window; Cancel; tap beside it: nothing is created.
91. Tap Create twice quickly.
92. Leave the card right after typing a dosage: is it saved?
93. Leave each settings screen with Back after changing it, and end the app: everything is kept.

## H. Reader

94. Name or instructions with % or < > &: the notification and PDF show them as typed.
95. Dosage "2 tablets of 500": which number is taken from the stock?
96. Dosage 1.000 against 1,000 in another language.

## Left out

Interval, stock and expiry reminders as their own kinds; analysis formulas; screen lock; help pages.
