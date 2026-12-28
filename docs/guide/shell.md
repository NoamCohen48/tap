# Shell commands

`device.shell(...)` runs an `adb shell` command on the attached device and returns its output and exit
code. Use it for what Tap has no call for. To check an older server for support, use
`device.supports(Capability.SHELL)`.

!!! warning "Look for a typed call first"

    Tap **does not restore** what a shell command changes: after detach, the next test finds the device
    as the command left it. It also does not check that the command had an effect. The typed calls check
    what they changed, and most device settings are put back on detach:
    [device conditions](device-conditions.md), [apps](app-lifecycle.md), [permissions](permissions.md),
    [files](files.md), [Android system](android-system.md), [private app data](app-data.md).

## Run a command

=== "Python"

    ```python
    result = device.shell("getprop ro.build.version.sdk")
    assert result.stdout.strip() == "35"

    device.shell("dumpsys battery | grep level").stdout            # the device's shell: pipes, variables, globs
    device.shell(["rm", "-f", "/sdcard/Download/it's here.txt"])   # one program: Tap quotes the arguments
    png = device.shell("screencap -p", timeout=60).stdout_bytes
    ```

    `AsyncDevice.shell` is the same with `await`.

=== "Kotlin"

    ```kotlin
    val result = device.shell("getprop ro.build.version.sdk")
    assertEquals("35", result.stdout.trim())

    device.shell("dumpsys battery | grep level").stdout
    device.shell(listOf("rm", "-f", "/sdcard/Download/it's here.txt"))
    val png = device.shell("screencap -p", timeout = 60.seconds).stdoutBytes
    ```

- **A string** is a command line for the device's `sh`, and quoting is up to you. **A list** is one program
  and its arguments, which reach it unchanged. Use a list for values that come from elsewhere.
- **The exit code is an answer, not an error.** `grep` ends with 1 when it finds nothing, so a non-zero code
  does not raise. Check `exit_code` or `ok`.
- **Output is not changed.** `stdout` and `stderr` are separate and keep their line breaks. They are read as
  UTF-8; `stdout_bytes` and `stderr_bytes` have the exact bytes.
- The command has no terminal, and its stdin is empty. It runs as the `shell` user, or as root after `adb root`.

## Limits and failures

| What happens | You get |
|---|---|
| it runs longer than `timeout` (30 seconds by default, at most 600) | `ServerError`, `ADB_TIMEOUT` |
| it writes more than 16 MiB | `ServerError`, status `RESOURCE_EXHAUSTED`; write to a file and `pull_file` it |
| the device goes away before the exit code arrives | `ServerError`, `ADB_FAILED` |
| the command is longer than 16 KiB | `ServerError`, `INVALID_ARGUMENT`, nothing sent; push a script and run that |

In the first three the error's `outcome` is `CallOutcome.UNKNOWN`: the command was sent once and may have changed
something. Tap never sends it again. Check the device before you do.

On a timeout or too much output, and when you cancel an async or Kotlin call or detach the device, Tap kills the command
and what it started. It cannot do that while the device is unreachable, and the command can then go on running;
the error says so. A command that moves itself to another session (`setsid`) is not found either.

A process you leave in the background keeps the call waiting as long as it holds the output. Redirect it:
`device.shell("logcat -f /sdcard/log.txt >/dev/null 2>&1 &")`. Nothing stops such a process later but you.

Other calls on the same device go on while a command runs from another thread or coroutine. An `AsyncDevice` runs
one command at a time, and needs a new attachment after a cancelled one.

## Secrets

The command and its output can hold a password or a token, so the [history](logs.md#history-after-the-script), the device log and Tap's
errors never contain them. They keep that `shell` ran, when, for how long, and its exit code. What a failed
assertion prints, and the command in your test's source, are yours to keep clean. While it runs, the command is also
visible in the process lists of the server's machine and of the device.
