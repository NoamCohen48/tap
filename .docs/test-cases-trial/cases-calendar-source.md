# Cases the source code added: Fossify Calendar, "New event"

From reading `EventActivity.kt`, `Event.kt` and one dialog at 1.12.2 (`0a936ec8`), after `cases-calendar.md` was
committed and before any bug report was opened. Only cases that list does not have.

| # | Case | Result |
|---|---|---|
| S1 | Another zone for an event on the other side of a clock change | Tried. Odd: the code uses today's difference between the zones, not the one on the event's day. In London in December, 09:00 in Phoenix on 15 July is saved an hour early |
| S2 | The chosen calendar is deleted from the form's own "Manage calendars", then Event color is tapped (completes case 60) | Tried. Odd: the app crashes and the form is lost |
| S3 | Back, Back, Back in quick succession | Tried. Odd: the third leaves and drops the event, because the question is not asked twice within a short time |
| S4 | Custom repetition of 365 days | Tried. Treated as "Yearly", which differs in leap years |
| S5 | "Every last Thursday", then the start is moved to the first week | Tried. Becomes "Every first Thursday" |
| S6 | All-day events have other reminder choices; choose one, then turn all-day off | Not tried. The code drops such a reminder on save |
| S7 | Every 2 weeks on several days, with weeks starting on Sunday | Not tried. The code always starts a week on Monday |
| S8 | A location written as coordinates, with a comma or a semicolon | Not tried |
| S9 | Created at 23:00 from the week view | Not tried. The code ends it at 23:59 |
| S10 | Guests of a synced event: contacts permission refused, a wrong address, the same guest twice, rotation | Not tried: needs a synced calendar |
| S11 | Reminder by e-mail in a synced event, then a local calendar is chosen | Not tried |
