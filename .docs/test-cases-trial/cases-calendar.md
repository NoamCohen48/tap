# Cases found without the code: Fossify Calendar, "New event"

Fossify Calendar 1.12.2 (`calendar-25-foss-release.apk`), on a clean Android 15 DroidForge device, 2026-12-26.
Written from the installed app and `checklist.md`. The app's source, tests and issues were not opened before this file
was committed. The app is public, so the model that wrote the list may know it from training. Saved values were read
from the app's database. Two crash logs were read, and they contain a few class names.

"Tried" means it was done on the device. "Odd" marks a result somebody should look at; it is not a verdict.
Not included: tasks, synced calendars beyond one line, and editing or deleting an existing event.

## Ways in

| # | Case | Result |
|---|---|---|
| 1 | From the + button, and from a chosen day or hour in each view | + tried. The rest not tried |
| 2 | From another app, with title, place, notes, start and end | Tried. All filled in; Back asks to save |
| 3 | From another app, with a start and no end | Tried. Odd: the end is the present moment, so the event cannot be saved until it is corrected |
| 4 | From another app, all-day | Tried. Odd: a one-day event (UTC midnight to midnight, as Android defines it) becomes two days |
| 5 | The same, with the phone west of UTC | Tried in New York. Odd: it also starts a day early |
| 6 | From another app, with a repetition | Tried. Odd: the repetition is dropped without a message |
| 7 | From another app, end before start | Tried. "The event cannot end earlier than it starts" on save |
| 8 | From a widget or a launcher shortcut | Not tried |

## Text

| # | Case | Result |
|---|---|---|
| 9 | Title empty or only spaces | Tried. "Title cannot be empty" |
| 10 | Title with emoji, right-to-left text, quotes, spaces at the ends | Tried. Saved, spaces trimmed |
| 11 | Very long title | Tried. Stops at 180 characters without a message |
| 12 | Description of many lines | Tried. Saved |
| 13 | Show on map with no location | Tried. "Please fill in a location" |
| 14 | Show on map without a map app | Tried. "No valid app found" |
| 15 | Location suggestions from earlier events | Not tried |

## Dates and times

| # | Case | Result |
|---|---|---|
| 16 | Move the start after the end | Tried. The end moves too, and the length stays |
| 17 | End before start, by date and by time | Tried. Refused on save |
| 18 | Start equals end | Tried. It is the default, and is saved |
| 19 | Across midnight | Tried. Saved and shown right when opened again |
| 20 | In the past; in 1950; in 2100 | Tried. Saved |
| 21 | All-day on, off and on again | Tried. The times come back |
| 22 | A time that does not exist when the clocks go forward | Tried, New York 02:30. Becomes 03:30 |
| 23 | Move an event that crosses the clock change | Tried. Odd: the end moves an hour, from 09:00 to 08:00 |
| 24 | A daily event across the clock change | Tried. One a day. The hour shown was not checked |
| 25 | Time typed instead of picked | Tried. Works |

## Time zones

| # | Case | Result |
|---|---|---|
| 26 | Choose another zone for the event | Tried, Tokyo. Saved right |
| 27 | Zone search with no match | Tried. Empty list, no text |
| 28 | Zone chosen, then all-day on | Tried. The zone is dropped |
| 29 | Phone changes zone while the form is open | Tried. The event keeps the first zone and time |
| 30 | An all-day event, after the phone changes zone | Tried. Odd: made in New York, it covers two days in Auckland and in Los Angeles |
| 31 | A weekly event, after the phone changes zone | Tried. Odd: made for Tuesday evening in UTC, its first day is missing in Auckland |

## Reminders

| # | Case | Result |
|---|---|---|
| 32 | Each ready choice, none, custom | One ready choice, none and custom tried |
| 33 | Custom empty or 0 | Tried. "At start" |
| 34 | Custom very large | Tried. 99999 minutes accepted |
| 35 | The same reminder twice | Tried. Shown twice in the form |
| 36 | Remove the first of three | Tried. The others are kept in order |
| 37 | The next event starts with the last event's reminders | Tried. It is a setting, on by default |
| 38 | Notifications refused once | Tried. The event is not saved; it asks again |
| 39 | Notifications refused for good | Tried. Odd: no event can be saved. The new event has a reminder, and the way to remove it asks for the permission |
| 40 | Does the reminder arrive on time, also after a restart or a zone change? | Not tried |

## Repetition

| # | Case | Result |
|---|---|---|
| 41 | Daily, weekly, monthly, yearly, custom | Tried |
| 42 | Custom empty or 0 | Tried. "No repetition" |
| 43 | Custom every 69 years or more | Tried. Odd: shown as "-24525 days"; after saving, the app crashes every time it is opened. 68 years is fine |
| 44 | Custom 9999 months | Tried. Odd: shown as "1708 days" |
| 45 | Repeats until a date before the start | Tried. Odd: saved without a message, and the event is shown nowhere. The date offered is always today, so this is easy to do |
| 46 | Repeats until a date, then the start is moved past it | Tried. Odd: the same |
| 47 | 0 times, or times with no number | Tried. Odd: becomes "Forever" |
| 48 | 99999 times | Tried. Accepted |
| 49 | N times, then the repetition or the start is changed | Tried. N is kept |
| 50 | Weekly with no day chosen | Tried. "No repetition" |
| 51 | Weekly on days that leave out the start day | Tried. Accepted: starts Saturday, repeats Monday |
| 52 | Weekly, then the start is moved to another day | Tried. The day follows |
| 53 | Monthly on the 31st | Tried. Short months are skipped, and are not counted |
| 54 | "The last day", then the start is moved to the 15th and back to the 31st | Tried. Becomes "The same day" and stays so, without a message |
| 55 | Yearly on 29 February | Tried. Not shown in 2027 |
| 56 | Every fifth weekday, in months without one | Tried. Skipped |

## Colour, calendar, status

| # | Case | Result |
|---|---|---|
| 57 | Colour by hex code; empty code | Tried. Kept; an empty code closes the dialog |
| 58 | Each status | Tentative tried. Kept |
| 59 | Add a calendar from the form | The screen opens. Adding one not tried |
| 60 | The chosen calendar is deleted while the form is open | Not tried |
| 61 | A synced calendar: read only, or permission taken away | Not tried |

## Leaving and saving

| # | Case | Result |
|---|---|---|
| 62 | Back with nothing changed | Tried. Leaves |
| 63 | Back after a change of title or date | Tried. Asks to save or discard |
| 64 | Back after a title was typed and erased | Tried. Leaves |
| 65 | Save tapped twice at once | Tried. Odd: two events, when both taps landed together. Two taps in a row made one |
| 66 | Open the saved event again | Tried. Same values; Back leaves without a question |

## Two things at once

| # | Case | Result |
|---|---|---|
| 67 | Every field filled, then rotated | Tried. All kept |
| 68 | The same, then Android ends the app and it is opened from Recents | Tried. All kept |
| 69 | Home, then the app's icon | Tried with the real icon. Odd: the form and everything typed are gone |
| 70 | Time picker open, rotate, choose a time, OK | Tried. Odd: nothing changes. Without the rotation it works |
| 71 | Other dialogs open, then rotate | Tried. They close; the form is kept |
| 72 | Back with a dialog open | Tried. Only the dialog closes |
| 73 | Language changed with the form filled | Tried, Arabic. All kept |
| 74 | Font at 200% | Tried. Odd: date and time are drawn over each other |
| 75 | Dark theme | Tried. Readable |
| 76 | Keyboard open: Save and the last field | Tried. Save stays visible; the form scrolls |

## The phone

| # | Case | Result |
|---|---|---|
| 77 | Right-to-left language | Tried, Arabic. Odd: the zone and calendar names stick to the wrong edge |
| 78 | Digits of other scripts | Tried, Arabic. Mixed in one form: "09:20" and "١٠ دقائق". Saved right |
| 79 | 24 hour clock | Tried through German |
| 80 | Week starting on another day, with weekly repetition | Not tried |
| 81 | Screen reader names | Read from the screen's nodes. Odd: the map button has no name |
| 82 | Settings: default length, start time, calendar, reminders | Not tried |
