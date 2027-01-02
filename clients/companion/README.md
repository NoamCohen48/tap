# tap-companion

The computer's side of [Ask Tap](https://noamcohen48.github.io/tap/guide/companion/), the Android voice assistant.
It lets the app use Codex or Claude on your computer, with the sign-in they have there. Experimental.

```console
$ pip install 'tap-companion @ git+https://github.com/NoamCohen48/tap#subdirectory=clients/companion'
$ tap-companion start
Started. tap-companion stop ends it.
Running   since 10:20, process 4242, version 0.5.0
Mode      Daemon (starts at login)
Address   192.168.1.5
Models    codex/gpt-6-luna
Phones    0 paired
To add a phone: Ask Tap > Provider > Remote > Pair
  Address  192.168.1.5
  Code     K7QF-9M2X
```

`start` installs a user service on macOS or Linux with systemd. It starts at login and restarts after a crash.
Run `start` again with new options to update it. `stop` removes the service from login. Without a user service
manager, `start` runs a background process that will not come back after a restart. `serve` stays in the terminal.

The service keeps `PATH`, `CODEX_HOME` and `CLAUDE_CONFIG_DIR` from the start command. Use `serve` for
Claude credentials supplied through shell environment variables.

For Claude, install `tap-companion[claude]` from the same address.

`tap-companion doctor` says what is missing. `status`, `pair`, `phones`, `logs` and `stop` look after it; `--help`
lists them all.

It needs neither the Tap server nor a connected device.
