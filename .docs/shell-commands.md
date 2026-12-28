# Shell commands (`Device.shell`)

Status: built 2026-12. Guide: `docs/guide/shell.md`. Code: `DeviceShell`, `ShellOutput`, `AdbShell` in `:host:core`,
`ShellHandlers` in the daemon.

Tests sometimes need commands outside the typed APIs. Sending them through Tap keeps the device
selection and attachment authorization in the daemon. The normal server setup provides shell access
to authenticated clients on their attached devices. Use typed APIs for validation and restoration
on detach.

## Decisions

| Question | Decision | Why |
|---|---|---|
| Result | exit code, stdout and stderr apart | Merged output cannot be parsed when a tool warns |
| Non-zero exit | returned, not raised | `grep`, `test` and `pidof` answer with it. An error would also have to carry the output, which must stay out of errors |
| Output | bytes on the wire; the SDKs add UTF-8 text with replacement, and trim nothing | `screencap -p` must survive. Trimming hides what was written |
| Output limit | 16 MiB for both streams; above it the command is killed and the call fails | A cut result looks like a whole one. The SDKs accept messages up to 64 MiB. No streaming: `pull_file` takes large results |
| Command | a string is a script for `sh`; a list is one program, quoted by the server | Pipes need a script. Values from elsewhere need quoting, and one implementation of it is enough |
| Command limit | 16 KiB, no NUL | Linux allows one argument 128 KiB, and the script is quoted twice |
| Timeout | 30 s by default, 1 ms to 10 min | Enough for slow `dumpsys` calls. Longer work belongs in the background |
| Stdin | empty | A command that waits for input would hang until the timeout |
| Concurrency | outside the per-serial ADB lane, like logcat | A command may run for minutes, and other calls must go on. `AsyncDevice` keeps its one command at a time |

## How a command ends

`adb shell` alone is not enough: its exit status does not tell a command's 1 or 255 from a lost device, and killing
the client leaves children running. So the command runs under `setsid`, in a process group of its own. The group's
id is the first line of stderr and the exit code its last, both after a marker with a random id. `DeviceShell` removes them.

- Exit code read: the result.
- Timeout, too much output, a cancelled call, detach: the adb client is killed, then the group with
  `kill -KILL -- -GROUP`. Detach first lets it run for the 5 s it gives every call.
- Streams closed without an exit code: the device went away. The command was sent once and is never sent again;
  the failure is `ADB_FAILED` with the outcome `UNKNOWN`, and Tap tries the kill.
- The first two failures are `UNKNOWN` too: the command may have changed something before it was killed.

Known limits: an unreachable device cannot be told to stop the command, nor can a server that was itself killed. A command that
starts its own session leaves the group. The errors say when the kill is not certain.

## What is recorded

The event log, history and device log get the operation `shell`, its time and `exit code N`. The command and the output are left out
rather than redacted: no rule knows which part of them is a secret. Failure messages follow the same rule. What `adb`
itself said (`device not found`) is included only when the command never started.

`shell` counts as a call that can change the screen, so step evidence is taken around it. An app map ends its path there:
the next screen is not what the step before it led to. The attachment also forgets the app versions it had read.

## Agent and Studio

Tap-agent, its MCP server and Studio expose typed device commands. Scripts passed to
`tap-agent run` can call `device.shell` through the Python SDK.

## Other tools

| Tool | What it does | Tap |
|---|---|---|
| [Appium UiAutomator2 driver](https://github.com/appium/appium-uiautomator2-driver/blob/7a54db007aa8a44f5df21cd0b52afc13c0d277ae/README.md) `mobile: shell` | behind the server feature `adb_shell`; `command` + `args`, 20 s; returns stdout, stderr on request; a non-zero exit is an error; arguments are not quoted; the command is logged | Tap quotes argument lists and returns non-zero exit codes without recording the command. |
| [uiautomator2](https://github.com/openatx/uiautomator2/tree/657c5d791075945cc21e78e125b220461c8ae99c) `shell` | always on; string or list, 60 s; returns output and exit code; logs the command | Tap also accepts strings or lists and returns the exit code. |
| androidx `UiDevice.executeShellCommand` | returns stdout only (from its documentation) | — |

## Verification

- `DeviceShellTest` and `ShellServiceTest` run the real command lines in the host's `sh`: exit codes, bytes, quoting, timeout,
  output limit, cancellation, session close, lost device, attachment ownership, and what the log keeps.
- `test_shell_commands.py` and `ShellCommandsTest` passed on a DroidForge Android 15 emulator with the
  normal server configuration (2026-12-30). In the earlier Android 15 run, manual checks confirmed
  that cancel and detach stopped a looping child process and a dropped ADB connection gave `UNKNOWN`.
- Not run: older Android versions.
