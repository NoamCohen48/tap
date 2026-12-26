# Cases the source adds: MedTimer 1.26.11

Added to `cases-medtimer.md` after reading the scheduling, notification and settings code. The app's
tests, changelog and bug reports were not opened. Not changed afterwards.

| # | Case | Why the code suggests it |
|---|---|---|
| S1 | The next day is more than a month away: active from in two months, a pause of 40 days, only the 31st, Friday the 13th. Is the alarm ever set, without opening the app? | The search for the next day stops after 31 days. |
| S2 | Set a cycle that starts today, after today's time has passed: a reminder at once? | Only reminders without a cycle look at when they were created. |
| S3 | Snooze, then restart the phone. | A snooze is only an alarm, and a restart deletes alarms. |
| S4 | Hide medicine names in notifications with an empty name. | It takes the first letter of the name. |
| S5 | Dose larger than the stock taken, then changed to skipped. | The stock stops at 0, but the whole dose is given back. |
| S6 | Change when a dose was taken, after its following dose came: a second following dose? | The following dose compares the two times. |
| S7 | Change a value on a screen under the reminder settings, go back, then change one on the first screen: are both kept? | Each screen saves its own whole copy of the reminder. |
| S8 | Edit only the notes of a dose that waits for an answer: is it still waiting? | The window shows it as skipped. |
| S9 | Change the language, then read and show a dosage with a decimal, without restarting the app. | The number format is made once. |
