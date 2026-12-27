# tap-agent

A CLI and an MCP server for coding agents that drive Android devices through a running Tap
daemon (`tap start`). Both are built from one declaration per command (`tap_agent/commands/`, where a new
command goes too) over one core (`tap_agent.core.Agent`), which
talks to the daemon only through the `tap-e2e` client library.

```sh
pip install -e clients/python -e clients/agent
tap-agent attach emulator-5554
tap-agent app cold-launch com.example.app
tap-agent snapshot
tap-agent tap @e3                  # prints what changed on the screen
tap-agent do 'fill id=name Ada' 'tap text=Save'   # several steps, stopping at the first surprise
tap-agent replay log-in            # steps saved earlier with `do --save log-in …`
tap-agent goal 'Turn on dark theme' --app com.android.settings   # experimental: let Codex do it, or Claude with --harness claude
tap-agent release
```

- Sessions are the daemon's *held connections*: they survive between calls and end after an
  idle timeout (15 min by default) or `release`. The CLI and the MCP server share them.
- Activity is kept automatically: the server keeps every call, crash, ANR, capture gap and
  device-log line, and the agent its own steps. `history [--logs] [--json] [--from TIME]
  [--until TIME] [--limit N]` reads one page of them merged, the newest first for a window that
  ends now (no start, `--last`, `--last-action`); follow the printed `next:` / `older:` position
  with `--after`. `--limit` counts timeline entries. Output
  is readable stdout text or `tap-history/2` JSON; redirect it yourself to save a file.
- For an unexpected incident, `history --last 30s --logs --details` reads everything kept in
  the window, including idle periods and sessions with no local steps. Crashes/ANRs are
  explicit in text and JSON regardless of `--logs`; redacted stacks with `--details` (always in
  JSON). Missing evidence is a `GAP:` entry or a `WARNING:` issue, never silently dropped.
- `history keep start NAME` keeps a named range of this session's history (every device attached to
  it, also later ones) past rolling eviction; `history keep stop NAME` ends it, as does `release`.
  `history --kept NAME` reads it, also after release/restart. `history keep list` prints names,
  `-L` adds state, times, id and bytes. `history keep clean NAME` deletes a stopped recording.
- Local steps are private under `TAP_AGENT_DIR/records` (default `.tap/agent/records`); share
  it between CLI/MCP processes. SDKs read history directly through `client.history`, never
  through the CLI. Defaults: one hour / 256 MiB rolling, 1 GiB hard budget, 256 MiB free-space
  reserve; configure with `tap config logging-policy`. Recordings cannot override hard limits.
- `history` is the only reader: repeated `--device` filters select devices; log filters
  (`--package`, `--priority`, `--tag`, `--grep`) imply logs, never filter calls, crashes or gaps.
  `--step CURSOR|ID`, `--last-action` and marker bounds (`--since-marker`, `--until-marker`)
  select a range; the server resolves markers among this session's connections.
- `map` asks the app maps the server keeps (`AppMapService`): `map path SCREEN [--here]` says how somebody
  came to a screen, `map where` which one the device shows, `map show SCREEN` what it opens and which errors and changes it showed, `map blocked` what a crawl left alone, and
  `map save NAME` adds this session's recorded screens. It sends no input, and each answer says how old the map is.
- `history mark NAME` and `history redact REGEX` control this session's held attachments only
  (all by default, or repeated `--device`). Bookmarks do not protect data. Partial acknowledgement
  is explicit. No standalone `log` command/tool remains.
- `capture -o NEW_DIRECTORY` collects current state into private files and indexes timestamped
  external references in history; reads never capture fresh state. Cleaning
  history does not delete the separately saved files. Driver diagnostics are daemon administration:
  `tap logs driver --serial SERIAL`; `tap logs` still reads daemon.log.
  `media-record start|stop` is separate video/audio capture; `perf start|stop` captures an
  app's frame timings, memory and CPU; `trace start|stop` saves a Perfetto system trace (with `--native-heap` / `--java-heap` heap profiles); `profile start|stop` saves an app CPU profile (simpleperf, or `--method-trace`); `heap PACKAGE` saves a Java heap dump of a
  debuggable app; `analyze trace|leaks|profile FILE` has the server analyse a saved trace, heap dump or CPU profile (Trace Processor, Shark, simpleperf); `app launch-times PACKAGE` prints the `Displayed` / `Fully drawn` times. Converting history into tests remains the user's job.
- Every step ends with the crashes and ANRs of watched apps that no earlier step reported (top
  frames inline, the full trace in a private file under `deaths/`); such a step exits 4.
  `--expect-death` makes a step require one, `deaths` lists the server's record, and
  `deaths --wait` blocks until the next one, for an agent to run in the background (it keeps no
  idle session alive). A step in `history --json` lists the deaths it reported. Design: `.docs/app-deaths.md`.
- `goal` (experimental) reaches one goal with a model, checks the result in a second conversation and keeps the
  steps that worked under `TAP_AGENT_DIR/flows`, so the next run needs no model while the screens say
  the same. The model runs in a harness (`tap_agent/harness/`): `codex`, the installed Codex CLI with
  its ChatGPT sign-in, or `claude`, the Claude Agent SDK (`pip install 'claude-agent-sdk>=0.2.205,<0.3'`) with an
  API key. Design: `.docs/agent-surface.md`.
- `tap-agent skill` prints `SKILL.md`, the instructions to give an agent that uses the CLI;
  `tap-agent skill TOPIC` prints a reference topic the agent reads when a task needs it, and
  `tap-agent skill install [--user | --dir DIR]` writes `SKILL.md` into a skills folder (by default
  `.claude/skills` in the current directory).
- `tap-agent mcp` serves the same steps as MCP tools over stdio, e.g. for Claude Code:
  `claude mcp add tap -- tap-agent mcp`. A client is told about the everyday tools, `more_tools` and `use_tool`;
  `--tools all` lists every tool.

## Experimental Wi-Fi commands

The [Python SDK](../../docs/sdk/python.md#wi-fi-networks) also exposes these actions on `Device`.

On an attached Android 11+ device, `tap-agent wifi list` shows Android's latest
nearby scan results. Results may be cached, and one SSID can appear multiple times if several
access points broadcast it. Use `tap-agent wifi list --saved` to see saved profiles, including
networks that are out of range. Each line has the name and how the network is protected; `--json` prints
the same as data.

Run `tap-agent wifi scan` to ask Android for a fresh scan and return immediately. Use
`tap-agent wifi scan --wait` to print access points observed after the request. The wait defaults
to 30 seconds and accepts `--timeout`, for example `--timeout 15s`. It exits with an error if no
fresh access points appear, including when Android defers a scan or no access points are in range.

Attach an unlocked Android 11+ device over USB ADB or use a local Android emulator on the Tap
daemon host. To select an already-saved network by its exact SSID, run `tap-agent wifi connect "Lab Wi-Fi"`.
The network needs to be visible in the Android Wi-Fi settings list. This command opens Settings
and leaves it in the foreground.

To join an open network, use `tap-agent wifi connect "Guest Wi-Fi" --security open`. For WPA2 or
WPA3 Personal, use `tap-agent wifi connect "Lab Wi-Fi" --security wpa2 --password-stdin` and supply
one line through stdin from your secret source. Joining can save or update the network profile.
If a local emulator denies the shell join, Tap selects the network in Settings and fills in the
password there. Tap verifies the connected SSID before printing success. `--timeout` applies
to that verification step. When Tap enables Wi-Fi to connect, release restores the original
Wi-Fi switch state. Android keeps any saved Wi-Fi profiles.

## Collection reads

`elements TARGET` prints one snapshot-style line per current match; `--json` returns the array
of SDK element snapshots, including checkbox state (`checkable`, `checked`), `enabled` and
`selected`. `--texts` returns just raw text:

```sh
tap-agent elements id=title,pkg=com.shop --texts
tap-agent elements '{"id":"price","ancestor":{"id":"products"},"pkg":"com.shop"}' --texts
tap-agent elements checkable=true,pkg=com.shop --timeout 3s
```

The read-only MCP `elements` tool takes the same target, `texts` (default false), `as_json`,
`timeout_seconds`, session and device. Each call uses one fresh bulk read, without a diagnostic
snapshot or persistent handles. Use written selectors, not snapshot refs, `first` or `index`.
Results follow accessibility window order, then post-order inside each window—not necessarily
visual order. Only exposed nodes are included; no auto-scroll, implicit wait or atomic-UI
transaction. No matches returns `[]`; texts preserve duplicates, empty strings and nulls.
Android may report an empty field's hint as text (`showing_hint` in snapshots). A stale read or
overflow (more than 1000 matches / a snapshot list over 1 MiB) fails the whole operation, never
returns a partial/truncated list. Like `inspect`, full state can include sensitive text.

Exit codes: 0 ok, 1 the step failed, 2 usage, 3 no daemon, 4 the step ran but a watched app
crashed or stopped responding. Design: `.docs/agent-surface.md`.
