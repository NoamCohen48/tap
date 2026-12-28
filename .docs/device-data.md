# Contacts, calendar, call log and text messages

`device.data` (`DeviceDataService`) lets a test put known data on the device for an app to read, and takes it away on
detach. Guide: `docs/guide/device-data.md`. Contract: `server-api.md`.

## Decisions

- **On the host, over ADB**, with Android's own `content` command as the shell user. Cleaning up after a crash then needs
  no running driver, and the driver app needs no permission to read anybody's contacts.
- **Typed calls only.** No general `content insert`: that would be the raw shell that `system-controls.md` excludes.
- **Rows are marked, not listed.** Each attachment has a random token, and each row it adds carries
  `tap-<token>-<n>` in a column that apps do not show. The journal gets one key per kind and Android user
  (`data:<store>/<user>/<token>`, saved as absent) before the first row is written. Removing by marker
  is right wherever the crash came, also between a row and the answer that would have named its id.
- **Records are read back** and returned, and a list shows everybody's. Update and delete are limited to rows of this attachment:
  Tap could not put a changed or deleted record of the user back as it was (a new id, a lost photo or account link, and a
  sync may already have carried the change to the account).
- **`create`, `list`, `update`, `delete` for each kind**, in a group of its own, so the four read the same and no method needs its kind in its name.
- **An update names its fields** and starts from what is on the device. Sending the whole record would undo what the app
  changed since the test read it. A delete and a new record would give another id, which an app shows as another record.
  A contact's detail rows are changed in place for the same reason.
- **Privacy.** Errors name the exception type only (Android puts values in messages), the event log only the operation.

| Kind | Marker column | From API | How |
|---|---|---|---|
| Contacts | `raw_contacts.sourceid` | 26 | No account; `aggregation_mode` disabled. An account of Tap's own would be dropped by ContactsProvider, as no app owns it. Android 16 puts a contact without an account in the default, maybe cloud, account, so the account is bound to an explicit NULL. |
| Calendar | `calendars.cal_sync1`, `events.sync_data1` | 26 | Calendars of a `LOCAL` account `Tap`, written as its sync adapter. Deleting the calendar takes its events and reminders. |
| Call log | `call_screening_component_name` | 31 | `add_for_all_users=0`, or Android copies the call to other users, where nothing would remove it. |
| Messages | `service_center` | 29 | Android ignores the write unless the shell has the app operation `WRITE_SMS`. It is saved before, and restored after the messages are removed. `seen=1` keeps the messages app quiet. |

The minimum API levels are where AOSP gives `com.android.shell` the permissions.

## The `content` command

- It exits 0 on failure, so the output decides.
- `--bind` splits at every `:` from API 30 on, with `\` as the escape; before, it has no escape and needs none.
- Its output has no quoting. Each query asks for `_id` between all columns, so a value that looks like the next
  column or row is still read as one value (`ContentCommandsTest`).
- **One process for many commands.** On Android 15 each `content` process took 1.0 s, 0.8 s of it the runtime shutting
  down after the work was done. `ContentCommandsMain`, in the driver's APK like the microphone helper, runs Android's command class
  as often as asked and halts. A contact with every detail went from 11.3 s to 0.8 s, detach from 9.1 s to 1.4 s. Without
  the driver, or with an older one, the commands run one by one (`ContentBatch`). A batch that started is never run again.

## Updates

- Android splits a contact's name and address into parts, but only when all of them are empty, and then fills only those that
  the new text has. So an update empties them too: else "Ann Cohen" shows the suffix of the name before (seen on API 29).
- An event repeats or not by which of `dtend`, `duration` and `rrule` are NULL, and `content` cannot bind NULL before API 29. There an
  update refuses that change.
- A message keeps its address and folder: the provider would not move it to another conversation.

## Left out

| Kind | Why |
|---|---|
| MMS | Several tables plus a file for each part. Nothing asked for it. |
| Blocked numbers | No column for a marker, so the number itself would be in the journal; and it changes which real calls get through. |
| User dictionary | Its provider takes writes from the system, keyboards and spell checkers only. The shell's insert is ignored without an error (seen on API 29 and 35). |
| Alarms | No provider: each clock app keeps its own. |
| Downloads | `push_file` to `/sdcard/Download` does it. The table of DownloadManager is refused to the shell (seen on API 29). |
| Contact photos, attendees, voicemail, custom labels | More surface than need. |

## Limits

- An app or a sync feature that moves contacts to an account can copy one of Tap's; the copy has no marker.
- A contact that the user adds later may be merged with Tap's. Only Tap's raw contact is removed.
- An event that an app adds to Tap's calendar is removed with it.
- Android 16 refuses local contacts while its default account is a cloud one. The error says what to change.

## Verified

`DeviceDataTest` and `ContentCommandsTest` in `host/core`; on devices `clients/python/tests/test_device_data.py` and
`DeviceDataTest` in `samples/fixture-tests`, where the fixture app reads the providers as any app does: API 29, 34 (with Play services) and 35, updates included. By hand on API 35:
the server killed with data of all four kinds on the device, then a new server and attach removed all of it and restored the app operation.
Not run: API 26 to 28, 30 to 33 and 36, and OEM builds.
