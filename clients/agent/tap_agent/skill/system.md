## App data

`app-data list|read|write|delete PACKAGE …` and `export-db|import-db` reach a debuggable app's private files.
Run `app stop PACKAGE` first. `release` does **not** undo these changes. Keep a database together with its WAL and
journal files. After an interrupted import, inspect or clear the data before launching; do not just retry.

## What an app holds and runs

`activity-stack`, `fragment-stack`, `list-services`, `list-jobs`, `list-alarms`, `list-exit-reasons`,
`list-wake-locks`, `audio-usage`, `list-location-requests`, `list-sensor-listeners` and `list-app-ops` print JSON.
To find a leak, leave the screen or background the app and wait a few seconds before you read. `on_behalf` means
the system or Play services holds it for the app.

## Background conditions and intents

`kill-background-app` (process restoration), `run-job`, `send-trim-memory`, `set-doze`, `set-standby-bucket`,
`unplug-battery`, `set-battery-level`: conditions end when the device is detached.

```sh
tap-agent start-intent-activity '{"action":"android.settings.SETTINGS"}'
```

`send-broadcast`, `start-intent-service` and `stop-intent-service` take the same JSON; a service needs `component`
with `package_name` and `class_name`. `tap-agent capabilities` says what this device supports.
