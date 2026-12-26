## Several devices or sessions

`attach` another serial to the same session and pass `--device <serial>` to device steps.
`--session <name>` (or `TAP_AGENT_SESSION`) keeps separate sessions apart; `sessions` lists
them. `devices` includes API/model/emulator properties when available; `server-info` and
`device-info` print complete SDK metadata (`--json` for the object); `device-info` is the
whole device state, foreground activity included. `detach --device SERIAL` releases only that device,
including temporary settings/files, and keeps the held session and its other devices alive.

## Quarantined devices

A `QUARANTINED` device (see `devices`) is one Tap could not prove clean after a session. Never
run tests on it. To look at it and fix it: `attach SERIAL --quarantined` (MCP:
`inspect_quarantined`), then screenshot, snapshot and act as usual; Tap still puts back what
the sessions changed when you `detach`, and the device stays quarantined. When it is in a good
state, `devices unquarantine SERIAL` puts it back in service and says what is still off. Ask the user
before unquarantining a device you did not check. One marked `retried on attach` needs none of
this: the next attach retries its restore.

## Starting an emulator

For an offline emulator, use `tap-agent avds`, then `emulator-start AVD PORT LAUNCH_ID` with a
caller-generated UUID. Use `emulator-wait LAUNCH_ID` before attaching. After detach,
`emulator-stop LAUNCH_ID` stops that launch. The attached-device commands are
`emulator-network`, `emulator-camera`, and `emulator-action`.
