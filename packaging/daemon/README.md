# tap-daemon

The [Tap](https://noamcohen48.github.io/tap/) server for this machine as a Python package: the native `tap`
executable, with nothing to download or put on `PATH` by hand.

```bash
tap start          # the server, once per machine; tap stop ends it
```

Two virtual environments can hold different versions. The newer one takes over an idle server of the same API epoch;
servers of different epochs run side by side and never use one device at the same time.

`tap-e2e` and the packages on it find the executable by themselves. Wheels exist for Linux on x86-64
(glibc) and macOS on Apple silicon; elsewhere use the server that runs on Java 17+. Android's `adb`
is not included.
