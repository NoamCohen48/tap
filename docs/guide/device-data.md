# Contacts, calendar, calls and messages

`device.data` puts known contacts, calendar events, calls and text messages on the device before the app
under test reads them. Everything a test creates is deleted on detach, and what the device had stays as it was.

=== "Python"

    ```python
    from datetime import date, datetime, timedelta
    from tap_e2e import PhoneCallType

    data = device.data
    ann = data.contacts.create("Ann Lee", phones="+15550100", emails="ann@example.com", starred=True)
    data.calendar_events.create("Stand-up", datetime.now() + timedelta(hours=2), calendar="Work", reminder_minutes=10)
    data.calendar_events.create("Holiday", date(2027, 5, 1))
    data.calls.create("+15550100", PhoneCallType.MISSED, name="Ann Lee")
    data.messages.create("BANK", "Your code is 1234")

    app.grant_permission("android.permission.READ_CONTACTS")
    app.cold_launch()
    app.element(text("Ann Lee")).tap()
    data.contacts.update(ann, name="Ann Cohen")
    app.wait(text("Ann Cohen")).visible()
    ```

=== "Kotlin"

    ```kotlin
    val data = device.data
    val ann = data.contacts.create("Ann Lee", phones = listOf(ContactPhone("+15550100")), emails = listOf(ContactEmail("ann@example.com")), starred = true)
    data.calendarEvents.create("Stand-up", Instant.now().plus(2, ChronoUnit.HOURS), calendar = "Work", reminderMinutes = listOf(10))
    data.calendarEvents.create("Holiday", LocalDate.of(2027, 5, 1))
    data.calls.create("+15550100", PhoneCallType.MISSED, name = "Ann Lee")
    data.messages.create("BANK", "Your code is 1234")

    app.grantPermission("android.permission.READ_CONTACTS")
    app.coldLaunch()
    app.element(text("Ann Lee")).tap()
    data.contacts.update(ann, name = "Ann Cohen")
    app.await(text("Ann Cohen")).visible()
    ```

| Kind | In Python | In Kotlin | Needs |
|---|---|---|---|
| Contacts | `data.contacts` | `data.contacts` | Android 8 (API 26) |
| Calendar events | `data.calendar_events` | `data.calendarEvents` | Android 8 (API 26) |
| Call log | `data.calls` | `data.calls` | Android 12 (API 31) |
| Text messages (SMS) | `data.messages` | `data.messages` | Android 10 (API 29) |

Each has the same four methods:

| Method | What it does |
|---|---|
| `create(…)` | Returns the record as Android kept it, with its `id`. |
| `list()` | The last 1000 records on the device, the last created first, whoever made them. |
| `update(record, …)` | Changes what you give and returns the record. The `id` stays. |
| `delete(record)` | Deletes it before detach does. |

No root is needed. On an older Android, a call fails with `UNSUPPORTED_API`;
[`device.capabilities()`](capabilities.md) has `CONTACTS`, `CALENDAR_EVENTS`, `CALL_LOG` and `TEXT_MESSAGES`
to ask first.

- `update` and `delete` take only what the same attachment created. In a list, `added_by_tap` marks those records. On a
  real phone the others are somebody's private data.
- `update` keeps what you do not give as it is on the device now, also when the app changed it. An empty value clears
  a field: `update(ann, note="")`.
- If the test or the server crashes, the next attach deletes the data.
- The data is that of the Android user on screen.
- The event log and errors never contain the data itself.

## Contacts

A contact needs at least a name, a phone or an email, and takes up to 10 of each of the last two. A phone given
as text is a mobile one and an email a home one; `ContactPhone` and `ContactEmail` choose another type.
The contact is on the device only: it is in no account, so nothing uploads it, and Android is told not to
merge it with one the device has. Photos and custom labels are not supported.
An update replaces all phones, or all emails, with those you give.

On Android 16, a phone whose default account for new contacts is a cloud account can refuse contacts that are on the
device only. The error says so; choose the device as the default in the Contacts app.

## Calendar events

Events go to a calendar that Tap makes, `Tap` or the name you give, also when the device has one of that name.

- A `date` (Kotlin: `LocalDate`) makes an all-day event. Its end is the day after the last one.
- Without an end, an event lasts one hour, or one day.
- A new start without an end moves the event and keeps its length. A `date` for an event with times makes it an
  all-day one, and a time the other way.
- An event stays in its calendar. Before Android 10, an update cannot make it repeat or stop repeating.
- `recurrence_rule` is as in RFC 5545: `FREQ=WEEKLY;COUNT=3`.
- A reminder shows a real notification when it is due.
- An event that an app puts in Tap's calendar is removed with it.

## Calls and messages

These are records only. No call is made, and no message is sent or received: no notification appears, and
an app that waits for a message to arrive is not told. For a message that arrives, use `SMS_INCOMING` on
an [emulator](emulator.md). A call or message has the device's time unless you give one. A listed voicemail,
draft or failed message has its own type or folder, but cannot be created. An update of
a message changes its text, time and read mark; it stays in its conversation and folder.

## What else apps read

- **Photos, videos and downloads:** [`add_media` and `push_file`](files.md).
- **Location, language, theme and network:** [Device conditions](device-conditions.md).
- **The app's own files and databases:** [Private app data](app-data.md).
- **MMS, blocked numbers, the user dictionary and alarms** are not supported.
