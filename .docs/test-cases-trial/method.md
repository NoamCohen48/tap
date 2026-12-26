# Finding the cases from what can change

The third version of the way to find edge cases, written after the second trial
(`results-calendar.md`) and before the third app was opened. `checklist.md` stays part of it.

## Why the calendar list missed 11 bugs

The checklist asks general questions, and I answered them from memory of what forms are like. I never
listed what *this* form can change, so nothing showed that a combination was left out.

| What was missed | Bugs | What would have shown it |
|---|---|---|
| Two things that decide the same outcome, set together | #165, #408, #540, #568 | the pairs of linked things |
| What the app does later: next day, next reminder | #1073, #1082 | a list of what the app does with the values |
| Another place that shows the value | #1357, #540 | a list of the places that show it |
| A way out, with a thing other than the title changed | #803, #49 | every way out with every thing |
| A value that means something else to another part | #440, #1382 | who else reads the field |

This table is hindsight. It explains the misses; it does not show that the new way finds bugs. Only an
app not opened before can show that.

## 1. Make the inventory

`inventory.py` opens the form, operates every control once per choice, opening the form afresh each
time, and compares the form before and after. It follows rows that appear only after a choice. It
gives four of the six lists:

- **Things.** Everything on the form that holds a value, its kind and its default.
- **Values.** The choices it offers, and what a date, time, number or text field accepts.
- **Links.** Setting one thing changes, shows or hides another.
- **Doors.** Controls that open another screen or another app.

The other two come from a look at the rest of the app, using the map:

- **What the app does with the saved values.** Every place that shows them, everything it does later
  (a reminder, the next repetition, a count), and everything another app can read.
- **What else can change a thing.** Another app or link that opens the form, a setting of the app, a
  setting of the phone, a permission, the clock, another screen that edits or deletes what the form
  refers to.

## 1b. The life of the thing after saving

Added after the third trial (`results-medtimer.md`), where this was the largest gap. Tried on a fourth app
(`results-tasks.md`): it named the right places but the total did not rise (31%). Too many cases do the
right action and do not say every place to look at, or lack one value. For the same reason, write in each
case *which* places to look at, and give every default its own case.

What the form saves goes on to live: an event comes, a dose is taken, a card is archived. Make a table of
its **states** and, for each, the **actions** it offers on every screen and in the notification. Read the
actions from the screen in each state; do not guess them. Then:

- each action from each state;
- each two actions in a row, also there and back (taken, raised again, taken);
- the same action on two places at once: the notification and the app;
- one of several shown together, while the others wait;
- after each: every place that shows it, every count, and the next alarm.

## 2. Make the cases, in this order

| Rule | Cases |
|---|---|
| A. Value | each thing with the edge values of its kind (checklist 2–6) |
| B. Link | each link: the second set first, then the first; then the first set back |
| C. Pair | each two things that decide the same outcome, both away from the default |
| D. Outcome | each outcome with each *structure*: repeating, ending, spanning midnight, off, empty |
| E. Later | each thing the app does later: the first time, the second time, after an edit, after a delete, after the clock or zone changed |
| F. Outside | each outside changer: before opening, while the form is open, after saving |
| G. Ways out | each way out with each *kind* of thing changed, and with a row that appears only after a choice |
| H. Reader | each field another part reads: a value of the right type that the reader cannot use |

Two things with no outcome in common are not paired. That keeps the list short.

Every cell of these tables gets a case, or a reason for leaving it out.

## Dry run on the calendar

The script knows no app. On the calendar's form it found by itself that the start date moves the end
date, the start time moves the end time, "All-day" hides both times, a second reminder shows a third,
and repetition shows two more rows, which it then opened.
