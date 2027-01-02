# Runs the cases instead of listing them

The program of the fifth trial (`../rules-runner.md`, `../results-runner.md`). Trial code, tied to one app, kept so
that the result can be checked. It needs a running `tap` daemon, the Python client and an Android 15 phone with root.

| File | What it has | For this app only |
|---|---|---|
| `model.py` | the values a task can have, states that pair them, the next date of a repeat, what a date text says | values, date rules |
| `ui.py` | reading and tapping the screen through Tap | no |
| `app.py`, `state.py` | putting a state into the database; reading database, list, form, notifications, calendar | yes |
| `progs.py` | general checks: places agree, undo restores, doors agree, only the chosen thing changes | partly |
| `run.py` | completing by each door, deleting, reopening; runs everything | yes |
| `run2.py` | edits, ways out, form open while something else acts, snooze, copy, multi-select, time zone | yes |
| `run3.py` | widget, sorting, new tasks, sharing, reminders that fire | yes |
| `run4.py` | timer, drawer lists, subtask form, own repeat, search, drag, clearing | yes |
| `run5.py` | written after the blind score: both directions, twice in a row, other sizes and zones. `run.py` loads `run4` only; import `run5` there to use it | yes |
| `rep.py` | groups the flags | no |

`setup.sh SERIAL`, `onb.py SERIAL`, `widget.py SERIAL`, then `run.py SERIAL OUT PROGRAMS FROM:TO`.

**For 13.9.9** only the way to reach a control changed: `ui13.py` gives its nodes the newer names (called from
`UI.nodes`), and completing in the form taps the round button (`form_done`). The widget was added through the
launcher. No value, action, place or check changed.
