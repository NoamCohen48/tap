# Fourth trial: cases the source of Tasks.org adds

Read after `cases-tasks.md` was committed: the repeat, completion, alarm, start-date and save code of tag
15.15. No tests, no changelog, no bug reports. Scored apart.

- **S1.** Weekly with weekdays chosen, "from completion date", ends on a date → ends then. The code for
  this one kind of repeat never looks at the end.
- **S2.** Every N minutes or hours, ends on a date → ends then. Same reason.
- **S3.** A custom repeat that ends on a date: open "Custom" again, change nothing, OK → same end date.
  The window starts from the due date plus a month, not from the saved end.
- **S4.** Form open with an unsaved change, then complete the same task from its notification, then save →
  stays completed. The form writes back the whole task as it was when opened.
- **S5.** Form open, the reminder comes and is snoozed, then add a reminder and save → still snoozed. The
  form replaces all reminders with the ones it knew.
- **S6.** New task with a comment only, Back → comment or task kept. A comment is not counted as a change.
- **S7.** Default tags or place set, add a subtask in the form → it has them, as a subtask added in the
  list would. The save gives a subtask only its reminders.
- **S8.** All-day task, then a zone more than 12 hours away → same day. It is stored as noon of that day.
- **S9.** Repeating parent with one subtask done earlier, complete the parent, undo → that one is still
  done, the others open.
- **S10.** Weekly from completion with a time, over a daylight-saving change with an interval of 2 → same
  time of day.
- **S11.** Snooze to next week a task with another reminder tomorrow → tomorrow's still comes. The later
  snooze hides every other coming reminder.
