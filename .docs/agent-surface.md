# Agent surface — `tap-agent` CLI and MCP server for coding agents

Date: 2026-09-28. Decision record, approved by the owner. It adds an agent-facing surface:
`tap-agent`, a Python CLI and MCP server built on the `tap-e2e` client library, and makes the
daemon changes that surface needs. The
upstream reference is callstack/agent-device (`upstream-reference-audit.md`, rows "Agent-facing
surface" and "Ref-addressed elements").

The owner-approved practical SDK coverage follow-up (queries/selectors, workflows, owned-device
recording and explicit exclusions) is recorded in [agent-api-coverage.md](agent-api-coverage.md).
History replaced the separate step recordings that followed it (`history-and-logging-policy.md`).
The original decision below keeps the names of its time.

## Toast event inbox

Owner-approved follow-up: first extend `toast` with retained history, then deliver a toast-only
inbox. The driver accessibility listener collects continuously, including between commands;
there is no client polling worker, hierarchy polling or background ref-state mutation.
`ReadToastHistory` returns the last 128 observations, no age expiry, in sequence order with
stream identity, timestamps, explicit gaps/resets and text truncation metadata. Driver loss
ends the buffer; parked-runtime reuse clears it and starts a new stream for the next owner.
`await_toast` keeps its 3.5-second lookback; `toast` reads without consuming (`toast --wait` waits).

Successful `snapshot`, `settle` and `--settle` action responses deliver and acknowledge
unread toasts, clearly labeled as historical evidence. Explicit reads use `toast`;
there is no separate `events` command/tool while the inbox only observes toasts.
Candidate snapshots stay JSON and add `toast_events` (or `toast_events_error`). Screen filters
do not filter toast events. Collection values and snapshot refs are unaffected. A failed inbox
read is explicit and does not hide a successful screen snapshot or advance its cursor.

Acknowledgement is a local stream/sequence cursor, keyed by unique attachment id under
`TAP_AGENT_DIR` / the configured agent output directory, shared by CLI processes and MCP.
Cross-process file locks serialize read/render/ack; atomic owner-only files hold only cursor
metadata, not toast text. A new attachment has a new cursor. A `toast` read, including one with
`--after CURSOR` (`STREAM:SEQUENCE`, opaque to the caller), does not acknowledge. Cursor corruption is reported,
not silently treated as an empty inbox. Transport/read/render/write failure leaves unread
observations available for another read. Delivery is not exactly-once: a process can die after
persisting acknowledgement but before its caller receives stdout; non-consuming history is
the recovery path while the events are retained. There is no disk-persistent event archive.

The first inbox is deliberately toast-only: window/app changes, snackbar/custom-overlay
recognition and video are follow-ups, not implied guarantees. A future multi-event `events`
command and candidate observations are recorded in [Feature TODO](feature-todo.md).
Toast text is untrusted device
content, never agent instructions. Accessibility delivery varies by Android/OEM/custom toast.
The Execute history reads appear in the daemon call log; they are not recorded as user actions
or explicit waits in the agent step history.

## Responsive actions, `do` and `goal`

Owner-approved follow-up (2026-12), after a review of desktop computer-use harnesses (OpenAI's
"Skydive" write-up, `walidboulanouar/freefall`, OpenSky). The default is one behaviour for every caller. `--fast` is
the exception, asked for by the owner in 2027-01 and always the caller's choice:

- **An input** is sent with `Command.fast` and answers without looking at the screen. It does not wait for a
  late crash line (`take_unhandled_deaths`, up to 300 ms, most of what was left).
- **`do --fast`** sends every input fast, looks once after the last step and waits for a late crash line only there.
  Its `wait` steps stay ordinary, because a fast wait ends while the target still slides. A target that is
  not there yet is waited for once, as without `--fast`. `--save` refuses it: a routine keeps the screens between steps.

- **After an input the screen is watched, not waited out.** `after_input.py` polls with
  `ScreenSnapshot(peek, responsive_ui)` until the input's effect is there and the controls stand
  still, then takes one ordinary snapshot for refs and the diff. A window that is partly outside the
  display counts as moving (`FrontWindow.moving`). UiAutomator's idle wait never ends
  on a screen with a running clock and costs 500 ms at best. Two peeks that show the controls
  standing still also let the next input skip its own idle wait (`Command.responsive_ui`).
- **CLI actions report the screen by default**, as MCP ones did; `--no-settle` opts out. A page, a
  dialog or a menu that replaced the screen prints whole, as `(new screen)`: its diff was longer.
- **A `wait` and a `scroll-until` that succeed report it too**, against the last screen printed: peeks leave
  that baseline alone, so it is what the agent knows even after a long wait. One read and no watch: there
  is no input whose effect could be late, and both end on a check of a screen at rest. Inside `do` and `replay`
  they read nothing, since those print the last screen themselves.
- **`do` runs known steps in one call** (`steps.py`): the model's reply, about 1.5 s, was the largest
  part of a step. It takes `tap-agent` lines, so there is no second language to learn. All are
  parsed before the first runs. It stops at the first failure, dead app, input without effect or
  unexpected permission dialog. A by-index ref is refused in a later step once its place holds
  something else. Nothing that ran is ever repeated; only a target that is not there yet is looked
  for again, once, after up to 3 s, for steps made of one input.
- **`do --save` and `replay` keep steps that worked** (`routines.py`, owner-approved 2026-12). The model's
  replies are most of the time of a known task, so a second run of it needs one call. Saving runs the
  steps: a recording made from the step history holds the wandering too and proves nothing.
  - A routine starts with a cold launch and ends with a `wait`, so that it has a known start and a check
    that is quoted word for word. A replay claims the check, never the goal.
  - Before each input the window in front (`ScreenSnapshotResponse.front`) and the target are compared
    with the saved ones. The target's facts are then added to its selector, so that the driver checks
    them again as it sends the input. An input that then finds nothing is not tried again: the retry of
    `do` would send it to the next screen that has such a target. A page's heading counts too: without
    it, a page with the same controls got the input (benchmark, 2026-12-25). A heading that is data is
    learned by saving the same steps twice in one version and language of the app. A dialog has to say
    all it said, as many share a title and an OK button. Two pages without a heading and with the same
    target are a known limit.
  - The check of the next step does the waiting. When the save says which screen and target that step
    needs, the step before it does not wait for its own result to hold still, and the check runs while
    a crash of the app would be logged; no input is sent before both are known. The reads of the check
    skip UiAutomator's idle wait: a target has to be in the same place in two reads instead.
    The last look before the input must still show the checked window in front, for a dialog that comes
    late. If it does not, the step is checked again for up to 3 s; it stops only when it is still wrong.
  - Nothing is saved from or sent to a page that is sliding in (`FrontWindow.moving`). Android 15 reports
    such a page at one place for about 0.4 s of the slide (Settings: 184 of 1080 px to the right), so two
    looks in the same place do not show that it moves, and what was left of it on the display was once
    taken for a dialog. The driver now says when a window and its root are both partly outside the
    display. A window that stays there is no reason to stop: it only costs the 3 s.
  - Not stopped by a position that a tap cannot undo: a tab beside the selected one, a radio button, a
    drop-down entry (`CheckedTextView` without a button to confirm). A lone button that is `selected`,
    such as a heart, and a row that is checkable itself count as switches.
  - It lives in the client, unlike other features: a routine is a list of `tap-agent` lines, and the
    parser, the effect watch and the stop rules of `do` are here. If `do` moves to the daemon, it goes too.
  - Left out: conditions, loops, repair, resuming in the middle, starting from the current screen,
    coordinates and positions, and conversion to or from Studio recordings (`tap-recording/2` has no
    facts about the screen). A routine is not a test; tests are SDK code.
- **`goal`** (`goal.py`, experimental) gives a model three tools (`do`, `screen`, `screenshot`). The result is
  judged by a separate conversation, which gets the last reports and can ask for every earlier screen
  and picture. Once the device was touched, every end is an outcome with the steps that ran. It is a
  CLI verb only: an agent on MCP already is the model.
- **Harnesses** (`harness/`) run that model. `goal` knows only `Harness.conversation(instructions,
  tools, schema)` and `Conversation.wait()` / `ask(text)`; an adapter owns the process, the sign-in,
  the deadline and the token count. Both leave out the user's own setup and every built-in tool.
  - `codex` drives the user's Codex App Server over stdio. It requires the ChatGPT sign-in and
    removes API keys from the child's environment, so it never bills one. `isolatedDynamicTools`
    (Codex 0.179) is what keeps `AGENTS.md` and MCP servers out; `-c mcp_servers={}` does not. The
    whole process group is killed at the end, because `codex` can be a wrapper script.
  - `claude` uses the Claude Agent SDK, an optional extra because it brings Claude Code (about
    150 MB). It refuses a claude.ai sign-in, which Anthropic does not allow other products to
    offer, unless its owner sets `TAP_GOAL_CLAUDE_LOGIN=1` (owner's decision, 2026-12). Claude Code does
    the sign-in; Tap never reads a credential.
  - Both shorten long tool results (Codex cuts out the middle, Claude Code puts them in a file), so
    each adapter raises that limit.
- **What `goal` does not wait for.** Codex takes about a second to read its account, so the harness
  and both conversations open while the app starts; a missing sign-in is therefore found after the
  launch, before any input. The model marks the steps that finish the goal (`do`'s `last`) and the
  check runs inside that tool call, which saves the reply that would only say "done"; when the check
  says no, its reason is the tool's answer and the same turn goes on. A step that follows another at
  once starts from the screen that one left, instead of looking twice again. `--json` has a
  `timeline` of all this.
- **Saved flows** (`flows.py`) replay the steps of a goal that passed the check. Refs become written
  selectors that matched only their node; a step whose node has none makes the goal unrepeatable. An
  input runs only in the same app and window (page or popup), on a screen that says exactly what it
  did, because a dialog with the same buttons can ask about another amount, and with the switches as
  they were, because a repeated tap on a switch undoes the goal. A step that presses nothing (a wait,
  a scroll, `app`) runs whatever the words are. No input is sent when the last look before it fails. The answer is repeated without a model only when every screen says exactly
  what it did. A goal keeps five flows, chosen by the first screen rather than by a device's
  identity. A detour is dropped only when its page was opened, scrolled at most, and left with Back:
  a second tap may have been half of the goal. The shorter way must pass a check once. A step that
  showed no effect is kept as well, since it may have had one (music that plays), and its replay is
  always checked: without it, a replay that lacks the step that mattered would end on the same
  screen. They are not routines: nobody writes, names or shares them, and the whole screen is compared, not
  one target. This is not a retry and not a flow language: files are private, keyed by the goal's words,
  and have no compatibility promise.

Tried and left out: a persistent Codex process (its start is hidden behind the app's), taps by
screenshot point, starting a turn from device events, and pushing screens into a running Codex turn
(one run in three finished).

## Research summary

| Tool | Surface | Taken |
|---|---|---|
| Playwright CLI (Microsoft) | CLI + background session per `-s=name`, idle shutdown after 1 h, installable skills | Big outputs go to files; stdout stays short. Microsoft reports ~4× fewer tokens than their MCP server for coding agents. |
| callstack/agent-device | CLI, `agent-device mcp` and a Node API over one runtime | `@eN [role] "label"` snapshots, `-i` interactive-only, `--settle` returning a diff, device claims, evidence on disk, replay scripts exportable to Maestro. |
| mobile-mcp | MCP only (stdio / SSE + bearer) | Accessibility tree first, screenshots + coordinates as the fallback. |
| Maestro MCP | Coarse tools: `list_devices`, `inspect_screen`, `run(yaml)`, `take_screenshot` | — |

None of these can drive a device Tap holds: they bring their own UiAutomation client (one per
device at a time) and ignore the per-serial lock.

## Options considered

- **A. Skill file over the existing Python client.** Nothing to build, but every agent step
  pays a full attach (1.2 s emulator, 3.8 s Samsung) and there is no live session.
- **B. MCP only.** One long-lived process holds the connection. Tool schemas and payloads sit
  in the agent's context, and each agent needs configuring.
- **C. CLI + skill, with a client-side background broker** holding the connection.
- **D. One client-side core (Python) behind both a CLI (via a broker) and MCP.**
- **E (chosen). The daemon is the core.** The daemon already is the long-lived process that
  owns devices; a client-side broker would only exist to keep a connection alive inside it.
  Three daemon changes remove the need for one, and the CLI and MCP become thin, stateless
  shells over RPCs.

## Decision

1. **Held connections** (daemon). A connection is a lease with two possible renewal rules:
   - *observed* (today, the default): renewed by the open `Observe` stream, expires the moment
     it ends. Tests keep this: a crashed or killed run frees its devices at once.
   - *held* (`ConnectRequest.hold`): renewed by every call that names the connection; expires
     after `hold.idle_timeout_ms` without one, or on `Disconnect` / daemon shutdown. It needs no
     `Observe` stream (opening one is `FAILED_PRECONDITION`) and is never reaped by the 30 s
     observe grace. Its name is unique among held connections, so a later process finds it by
     name (`ListConnections`). The cost, accepted: a crashed agent keeps its devices until the
     idle timeout or `tap release`.
   Held connections live in daemon memory: a daemon restart ends them like any other.
   Anyone with the daemon token can resume one by name — the same trust boundary as today
   (the token is the machine owner's).

2. **Screen snapshots with refs** (daemon, `DeviceService.ScreenSnapshot` / `ResolveRef`).
   - The daemon runs the existing diagnostic `DumpHierarchy`, parses the UiAutomator XML
     (every window root, visible nodes only), and returns compact `ScreenNode`s: ref, depth,
     window package, class, resource name, text, description, hint, bounds, flags, whether
     the node is interactive, and a **selector the daemon synthesised** for it.
   - Selector synthesis prefers what a person would write: resource id, text, description,
     their combinations with each other and the class, then the same with an `ancestor`
     relation to the nearest ancestor that has its own unique selector. Every candidate is
     bound to the node's package (`all_of(…, PROPERTY_PACKAGE_NAME = pkg)`) and its uniqueness is
     checked over the whole dump, as the driver searches every window (protocol 5.0).
     The last resort is an `At(index)` pick, marked `by_index`. A node with none of these has no
     selector and cannot be acted on by ref.
   - A ref is a *name for that selector*, not a node handle. Acting on a ref resolves it with
     `ResolveRef` and sends the ordinary command; the driver still demands exactly one match and
     returns `AMBIGUOUS`/`NOT_FOUND` before input when the screen differs from the dump. So the
     invariants hold: no dump on the action path, no persistent node handles, exact-one mutations.
   - Refs stay stable across snapshots: each snapshot is aligned with the previous one (longest
     common subsequence over node signatures), unchanged nodes keep their ref, new nodes get new
     numbers from a per-device counter. An old ref is therefore either still the same node or
     unknown (`FAILURE_REASON_UNKNOWN_REF`) — it never silently names another node.
   - The response marks each node `ADDED`/`UNCHANGED` against the previous snapshot and lists
     the removed ones, which is the `--settle` diff.
   - Agent presentation reconstructs the preorder tree before choosing visible rows. Interactive
     containers include bounded, deduplicated passive descendant `context`, never promoted to
     their own text or selector. Independent interactive descendants stop label borrowing;
     labeled ancestor groups and indentation retain relationships. Unlabeled nested controls
     may borrow their containing control's context. Scroll containers do not absorb row labels.
   - `ScreenNode.window_index` is a one-based dump ordinal (not a persistent ID);
     `window_kind` is the server's classification of each window (from the driver's diagnostic
     `window-type` attribute, inherited from each root, plus the status/navigation bar rule),
     so every client sees the same kinds. CLI/MCP package/window filters and the
     `--keyboard`/`--system-bars collapse|show|omit` views are presentation-only, after full
     capture and ref alignment. Unknown types
     remain visible; package ownership never classifies Settings or permission dialogs as chrome.
     Structured candidates remains complete and rejects presentation filters.
   - Diffs repeat unchanged controls whose descendant context changed. Since `removed` is a
     partial forest, removing a label conservatively repeats controls in that window, without
     reconstructing potentially false ancestry from removed nodes.

3. **Per-connection event log** (daemon; `event_log.proto`). Every `Execute` except
   the diagnostic `device_info` / `dump_hierarchy`, and every app call that changes the device
   (install, uninstall, force-stop, clear-data, grant, launch, cold launch), is recorded with
   its command (selector as sent, so a ref appears as the selector it named), serial, AUT,
   start time, duration and outcome (the driver `Error`, or the RPC `Failure`), in a bounded
   in-memory log per connection (last 2000; evictions counted), read by
   `ClientConnectionService.Events`. Snapshots, screenshots, ref resolution and app queries are
   not logged. `tap-agent export` writes it as **JSON** (`tap-events/1`, the calls as `tap.v1`
   messages in proto3 JSON): it renders no Kotlin or Python (owner's call, 2026-09-28 — the
   export is language-agnostic, and converting it into a test is the user's job). This also
   starts the §19 event model the JUnit/HTML reports need.

4. **`tap-agent`: the CLI and the MCP server, in Python on `tap-e2e`** (owner's call: both
   agent front ends use the Python library). One package, `clients/agent` (`tap-agent`), with
   one core — sessions, targets, rendering, diffs, evidence — and two thin front ends over it:
   `tap-agent <verb>` (argparse, stdlib) and `tap-agent mcp` (the official `mcp` SDK, stdio),
   whose tools call the core in-process. Each command is declared once, as a typed function in
   `tap_agent/commands/` with `@command`, and both front ends are built from its signature
   (2026-12-26; before, a verb was an argparse block, a branch and a separate tool function, which
   had drifted apart in names, defaults and texts). To add a command, add its function to the
   module of its area and its verb to a group in `scripts/gen_reference.py`; `registry.py` says how
   types, `Arg`, `Settle` and `effect` map to each surface. What a surface must do differently is a
   second function with `@name.cli` or `@name.mcp` (`mic`, `run`).
   An MCP client is told about the tools marked `everyday=True` and two that find and run the others
   (`more_tools.py`, 2026-12-27): all 95 took 121 KB, about 30,000 tokens, of every task. `use_tool` runs a tool by its
   name and JSON arguments, not a CLI line: a line would get around `--allow-run`, could read the stdin that MCP
   itself uses, and has no pictures. What is lost is the per-tool hints: a client that asks before
   tools that may destroy asks for every `use_tool` (`tests/test_more_tools.py`). No framework (Typer, Click)
   does both sides, and argparse keeps the CLI free of dependencies. The core is one module per
   area too (`tap_agent/core/`). The core is a client of the daemon through `tap-e2e`
   only, which gains what the agent needs and any Python user can use: held connections
   (`TapClient.connect(name, hold=…)`, `connections()`, `resume(name)`), devices already attached
   to a resumed connection, and `Device.screen_snapshot()` / `resolve_ref()`.
   A Kotlin CLI inside the native `tap` binary was considered first (one binary, ~ms startup)
   and dropped: it could not use the Kotlin SDK (`host/` never depends on `clients/`), so it
   would have re-implemented selectors, error mapping, streamed installs and capture on raw
   stubs, and the MCP server would have had to shell out to it. The cost accepted: agent tools
   need Python (`pipx`/`uvx`), and each CLI call pays Python start-up (a few hundred ms, small
   next to a device action). A Kotlin MCP inside the daemon was also rejected: the official
   Kotlin SDK (0.15.0) pulls Ktor server, kotlin-logging, Kotlin stdlib 2.4 and
   coroutines/serialization 1.11 into the native binary.

At the original decision, deferred work included cheaper attach by keeping the driver
instrumentation alive (a separate performance TODO), Kotlin SDK APIs for held connections and
snapshots, recording evidence video, and coordinate taps. Owned-device
recording was subsequently approved and added in the SDK coverage follow-up above; it is not a
passive watcher stream, and coordinate taps remain excluded.

### The default session is the project's (December 2026)

The default name is `agent-<folder>-<hash of the path>` of the Git checkout or working directory
(`tap_agent/project.py`). One name for everybody meant that two agents of different projects shared a held
connection: `attach` said "already attached" and the second one drove the first one's device. The CLI and an MCP
server of one project still meet in one session. Two agents in one project are not told apart, because a CLI
call has nothing that identifies its agent: `attach` says how long ago the session was used
(`tests/test_project.py`).

### Python scripts and cross-SDK sessions

`tap-agent run` runs Python files, inline source (`-c`), or source from stdin (`-`) in a
subprocess using tap-agent's interpreter. The bootstrap binds the client, held connection,
attached devices, and selector helpers. A session with multiple attached devices can run
with no primary device. `run variables` documents the bindings without daemon access. The
parent pins the connection and any primary attachment, renews the
connection with incremental event-log reads while Python runs, and terminates the child
process group at the script deadline on POSIX. It reports calls and watched app deaths before
cleanup, and propagates the script's exit code when the script fails. The parent owns cleanup
for attachments it acquired. A newly created session is temporary by default. `--keep`
retains the attachment in the selected session.

Run steps use the existing `tap-step` metadata on child RPCs and the agent's local step
catalog. The summary counts only calls tagged with the run's step id, even when other calls
interleave in the same connection. The catalog saves the script's label and outcome.
`tap-agent mcp --allow-run` exposes `run_python` explicitly because it executes code on the
MCP host.

Kotlin supports held `connect(name, hold)`, `connections()`, `resume(name)`, and
`attachedDevices()`. Programs in other languages use their own runtime and resume by name
after the agent attaches. The same server ownership, idle timeout, and history stay in
effect. This uses the existing connection and device RPCs.

Amended 2026-11-14: bounded clean instrumentation reuse is enabled by default as a daemon
optimization (`fast-attach.md`, pool decision 5), not held-session reuse. CLI/MCP attach accept
`driver_start` (`--driver-start auto|cold`); cold never replaces an already-attached held session.
Fresh credentials, generations and restoration remain per attachment, and idle runtime retention
begins only after detach/release.

## CLI shape

```
tap-agent attach <serial> [--session S] [--idle 15m] [--wait-for-device D]   (names no app)
tap-agent sessions                              held connections and their devices
tap-agent release [--session S]                 Disconnect: detach everything, end the session
tap-agent devices                               ListDevices

# device verbs take [--session S] [--device SERIAL] (needed only with several devices)
tap-agent snapshot [-i | --all]                compact outline; refs @eN
tap-agent tap <target> [--long] [--settle]
tap-agent fill <target> <text> [--settle]       SetText
tap-agent type <text> [--settle]                TypeText into the focused node
tap-agent clear <target>
tap-agent scroll <target> <up|down|left|right> [--settle]
tap-agent swipe <target> <up|down|left|right> [--settle]
tap-agent key <back|home|enter|...> [--settle]
tap-agent wait <target> [--gone|--one] [--timeout 10s]
tap-agent settle                                WaitScreenStable, then the snapshot diff
tap-agent screenshot [-o FILE]                  prints the path
tap-agent capture [-o DIR]                      screenshot, hierarchy, device info, driver log
tap-agent app <launch|cold-launch|stop|clear|install|uninstall|grant|running> <package> [activity|APK|PERM]
tap-agent export [-o FILE]               the event log as JSON (tap-events/1)
tap-agent mcp                            the MCP server (stdio)
```

`<target>` is a ref (`@e7`) or a selector: `id=login`, `text=Log in`, `desc=Close`,
`class=android.widget.Button`, several joined with commas meaning "all of". Outputs are short
text on stdout, errors on stderr; exit 0 ok, 1 the operation failed, 2 usage, 3 no daemon
(`tap start`). Files (screenshots, captures) are written
under `.tap/agent/` in the working directory by default and their paths printed.

Snapshot line format:
```
@e3  [Button] "Log in"  id=login_button
@e5  [EditText] hint="Email"  id=email  focused
@e9  [TextView] "Welcome"
```
`--settle` and `tap settle` print the diff: `+` added, `-` removed, unchanged nodes omitted
(`--full` shows them with `=`).

## Phases (one commit each)

Status: 1–7 done. Released as **experimental** in 0.0.1 (2026-09-28): `tap-agent`, held connections, snapshots/refs, the event log and `tap-events/1` are outside the compatibility promise (`docs/reference/releases.md`).

1. Contract: this record, proto for phases 2–3 (the event-log proto comes with phase 6), docs.
2. Held connections: daemon core + `ClientConnectionService` + unit tests.
3. Snapshots: parser, selector synthesis, ref alignment, `ScreenSnapshot`/`ResolveRef` + unit tests.
4. `tap-e2e`: held connections, resume, screen snapshots, resolve ref; unit tests on the fake server.
5. `tap-agent` core + CLI + `SKILL.md`; device run on the local matrix (fixture app).
6. `tap-agent mcp` over the same core; unit tests; smoke with a real MCP client.
7. Event log + `tap-agent export` (JSON); a device session's export checked against what it did.

## Status

- Phase 3 (snapshots) is implemented in `host/daemon/.../daemon/snapshot/` and wired into
  `DeviceService`; unit-tested on six recorded fixture dumps (both local devices × three
  activities), with the device check pending in phase 4. Details the record did not fix:
  - Package (protocol 5.0, 2026-10-01; before it, scopes `aut` / `any_window`): every
    candidate carries a `PROPERTY_PACKAGE_NAME` predicate for the node's package (the window's
    when the node has none), so a ref to a system dialog button names `android`'s node and a
    test can write it as `app("android").element(…)`. A resource id of the node's own package is
    written package-less (`res(name)`), another package's as `resId(pkg, name)`.
  - Uniqueness emulates the driver's *native* plan, which every synthesised selector compiles
    to: matches and `At` indexes are counted over the whole dump, as the driver searches every
    window.
  - `tap-agent` targets: `pkg=` binds the same predicate (`device.app(pkg).element`); without it
    a target matches on the whole screen. A tap whose point another window covers is
    `NOT_INTERACTABLE` / `OBSCURED` (a node covered completely is not found at all), and the
    agent hints to close the covering window.
  - The ancestor round also tries the class alone with the ancestor ("a Button under X"),
    however far up it is, as both of the driver's plans search to the root.
  - The dump is parsed by a small hand parser (DTDs rejected, only predefined entities and
    character references), so the native image needs no extra metadata for it.

- Phases 4–6 (2026-09-28): `tap-e2e` held connections/resume/snapshots, `clients/agent`
  (`tap-agent` CLI + `tap-agent mcp`), 39 unit tests over the fake daemon. Device run on the
  native daemon: a CLI session on emulator-5554 (attach --cold, snapshot, tap by ref with
  `--settle`, an ambiguous text selector refused before input, fill, wait, a status-bar ref
  tapped through `any_window`, an unknown ref, key back, screenshot, capture, release) and an
  MCP stdio session on 85e49002 (attach, snapshot, tap/fill with settle, wait, screenshot as
  image content) at the same time, each in its own session; exit 3 without a daemon. The
  Python device suite (130) and `:samples:fixture-tests` (17) passed on both devices after it.
  A changed text shows as `+` new ref / `-` old ref (the ref signature includes the text); a
  diff that removes a whole screen lists 10 removed nodes and counts the rest.

- Phase 7 (2026-09-28): the event log and JSON export. `event_log.proto` (`LoggedEvent`,
  `AppCall`) and `ClientConnectionService.Events`; the daemon's per-connection `EventLog`
  (last 2000, evictions counted), recorded by `EventRecording.kt` around Execute and the
  mutating AppService calls (a call rejected before it runs is not logged; a cancelled one is
  not either). `TapConnection.event_log()` in `tap-e2e` (calls and outcomes as proto3 JSON);
  `tap-agent export [-o FILE]` and the MCP `export` tool write `tap-events/1`. Device check on
  the native daemon: a CLI session on emulator-5554 (cold launch, tap and fill by ref with
  settle, an ambiguous tap, wait, key back, launch) exported 9 events in order, the refs as
  their `view_button` / `view_input` selectors and the ambiguous tap `ok: false` with
  `ERR_AMBIGUOUS`; the MCP `export` on 85e49002 returned cold launch, tap, settle, and failed
  after `release` (the log ends with the session). The Python device suite (92) and
  `:samples:fixture-tests` (17) passed on both devices on that daemon. Typed text is logged
  verbatim unless it is marked `sensitive` (`.docs/framework-gaps.md`, known limits).

## Verification

- Unit: daemon core (idle expiry, renewal, name uniqueness, observe rejection, grace-reaper
  skip), snapshot (parser on recorded dumps from both devices, synthesis uniqueness, ref
  alignment), `tap-agent` (target parsing, rendering, diff, CLI argument mapping, MCP tool schemas and error results, against the fake server).
- Device (emulator-5554 + 85e49002, never rebooted): an agent-style CLI session on the fixture
  app — attach, snapshot, tap by ref, fill, settle diff, wait, capture, release — and an
  MCP session doing the same; every ref action checked against the driver's exact-one answer.
- Native image: the daemon built with `nativeCompile` serves the same session; re-record
  reachability metadata if the XML parser needs it.
