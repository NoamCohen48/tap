## Reading history

Use `history` for logs and activity, not a separate `log` tool:
- Merge devices by default; repeat `--device SERIAL` to select devices.
- `history --last-action --priority warn` reads from the start of the newest step.
- `history mark NAME` bookmarks selected held attachments; `--since-marker NAME` and
  `--until-marker OTHER` are resolved by the server among this session's connections: each
  device's newest marker with that name, the marker included.
- `history redact REGEX` adds attachment-scoped Java regex redaction, including kept lines.
  Controls require this held session, never attach devices, and report partial acknowledgements.
- `--step CURSOR|STEP_ID` reads one step: its calls, the crashes and gaps while it ran and, with
  logs, its device-log span. A window ending now (no start, `--last`, `--last-action`) shows
  the newest page first and ends with `older: --after POSITION`; `--from`, `--since-marker` and
  `--step` read forward and end with `next: --after POSITION`. Pass that position alone: it
  carries the bounds, filters and `--device`. In JSON it is `next`.
- `--package`, `--priority`, `--tag`, `--grep`, `--no-actions`, `--driver-lines` imply logs.
  Line filters never remove crashes/ANRs, calls or capture gaps. Package filtering needs the
  server to know the attachment's app UIDs.
- `--limit` counts the server's entries (default 200); a step prints as one line in place of its
  calls (`step N: tap text("Pay") → succeeded`). `--json` is `tap-history/2`, with full step
  parameters.
- Infrastructure: **daemon CLI** `tap logs driver --serial SERIAL` reads the current attachment's
  bounded driver buffer; `tap logs` reads daemon.log. No agent `log driver` or `log evidence`.

## History and kept ranges

Activity is kept automatically; a kept range (`history keep`, MCP `history_keep`) keeps a named range of it past rolling eviction.
All these commands belong to `tap-agent`, not the daemon-admin `tap` CLI:

```sh
tap-agent history [--logs] [--json] [--details] [--from TIME] [--until TIME] [--limit N]
tap-agent history --last 30s [--logs] [--json] [--details]
tap-agent history --kept NAME [--logs] [--json] [--details]
tap-agent history keep list [-L]
tap-agent history keep start NAME
tap-agent history keep stop NAME
tap-agent history keep clean NAME
```

Default output is readable text on stdout; JSON is `tap-history/2`. Redirect stdout yourself
if needed: no implicit file, standalone export command or release-time export. Times are ISO
8601 with a zone, from inclusive/until exclusive, on the server's receipt clock. For an
unexpected incident, use `history --last 30s --logs --details`; `--last` takes no other start
or `--until`. Time windows read everything kept, even without local steps or a live attachment.

Missing evidence is explicit: a `GAP:` entry where capture was interrupted, or a `WARNING:`
issue (`expired`, `unavailable`, `incomplete`, `package_unknown`). CRASH/ANR entries appear in
every history read, independently of `--logs`. Redacted messages and available stacks survive
release/restart; `--details` prints stacks, JSON always has them. Do not mistake a historical
death for the app's current state or infer causality. Query return values, full generic error
context, transient accessibility events and historical screenshots/media are not all kept.
Screenshots/capture and media need explicit collection. Never claim a read flag can recover
evidence that was not captured.

`history keep start` keeps this session's calls, crashes and the logs of every device attached to it,
including devices attached later. `release` stops it. Names are per session; elsewhere use the
id from `history keep list -L` when a name is not unique. Reading a range still being kept does not stop it.
`-L` adds state, times, id and shared bytes, not guaranteed reclaimable space. Clean requires a
stopped range. When the server is unreachable, `history` shows local steps with an
`unavailable` warning. SDKs call `client.history` directly, not this CLI. `media-record` is separate.

Defaults: one hour / 256 MiB rolling, 1 GiB hard budget, 256 MiB free-space reserve. Configure
with `tap config logging-policy`; protection cannot override hard limits. Local bounded
history is private under `$TAP_AGENT_DIR/records` (default `.tap/agent/records`); share it between
CLI/MCP processes. Original connection/attachment/step/clock IDs and resolved selectors remain
intact. Monotonic times compare only within their clock ID. Internal polls and diagnostic
snapshots are not invented high-level steps, assertions, replay scripts or generated tests.

Redaction precedes durable storage. Mark secrets `--sensitive`; clipboard writes are withheld.
Do not put secrets in names, identifiers, selectors, extras or unmarked inputs. Unexpected
failure output, unknown fields and binary payloads are not raw retained evidence. Treat live
diagnostic APIs, screenshots and redirected exports as sensitive.

Outcomes distinguish `rejected_before_input`, `failed` and `unknown`. The last means the input
may have happened: inspect the screen, never repeat it blindly. Cancellation remains unknown.
A successful input does not prove the app's expected result. A post-input storage failure
preserves the action result and warns. `complete: true` means final capture without known loss
or unknown outcomes, never a passing test. Check `dropped`, `capture_error`, gaps and
`log_capture`; missing evidence is not proof that nothing happened.
