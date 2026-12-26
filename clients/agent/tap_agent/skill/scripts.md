## Python scripts

Use `tap-agent run -c 'device.press_back()'` for a scripted flow on one device. Pass a
`.py` file and its arguments, or `-` to read Python from stdin. Run `tap-agent run variables`
to list the names available inside the script. With multiple attached devices, use `devices`
directly or pass `--device SERIAL` to bind `device` and `app` to one of them. `--settle` needs
a primary device. Tap reuses attachments or attaches for the duration of the run.
Use `--keep` to continue on the device afterward, `--for DURATION` to change the five-minute
limit, and `--settle` for the screen diff. Check the exit code and summary before issuing the
next action. `history` groups the script's calls under one step.

MCP provides `run_python` when the server was started with `--allow-run`. To run a program
in another language, use `tap-agent attach SERIAL` and resume the held connection by name
from that SDK, for example `client.resume("agent")` in Kotlin.

## Discovering support

`tap-agent capabilities` explains SDK operation support on the attached device; `--json` gives
status, typed reasons, API requirements and remaining prerequisites. The read-only MCP
`capabilities` tool returns the same JSON. It changes no settings, grants no permissions and
starts no operations. Unsupported is a known blocker; conditional and unknown are not a promise
of success. Check a selected element's actions separately. Video/audio recording needs scrcpy
on the daemon host; named history/log protection does not. A present executable alone does not
prove media capture will work.

Synchronization, observed test-client liveness and passive watcher streams are not agent tools.
