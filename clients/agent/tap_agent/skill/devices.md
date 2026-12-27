## Starting an emulator

```sh
tap-agent avds
tap-agent emulator-start Medium_Phone 5558    # an even port, 5554 to 5682; prints the launch id and serial
tap-agent emulator-wait LAUNCH_ID             # then attach the serial
tap-agent emulator-stop LAUNCH_ID             # after release
```

## Several devices

`attach` each one, then add `--device SERIAL` to every step. `detach --device SERIAL` frees one and keeps the rest.
Each project has its own session; `--session NAME` keeps two agents in one project apart, also when `attach` says
that the device was already attached and it was not you. When somebody else holds a device, take another or wait with
`attach SERIAL --wait-for-device 5m`; never end a session that is not yours.

## Quarantined devices

Tap could not prove a `QUARANTINED` device clean after a session: never test on it. To look at it and fix it,
`attach SERIAL --quarantined`, then `detach`. Ask the user before `devices unquarantine SERIAL`. One marked
`retried on attach` needs nothing: attach it.
