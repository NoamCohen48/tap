# A session, step by step

Below is a real session on an API 34 emulator, run from the command line. Over MCP the same
steps are tool calls with the same output.

## Attach a device

```console
$ tap-agent devices
85e49002  FREE
emulator-5554  FREE
$ tap-agent attach emulator-5554
attached emulator-5554 to session 'agent-shop-3f9a1c', idle timeout 15m
```

A **session** is a held connection on the server. It outlives each CLI call, is shared by the
CLI and the MCP server, and holds the device exclusively, as a test does, until `release` or
15 idle minutes (a `listen --for` counts as use for as long as it runs).

Each project has a session of its own, named after the root of its Git checkout (outside one, the
working directory), so agents of two projects cannot drive each other's device. The CLI and an MCP
server started in the same project share it. Two agents in one project need `--session NAME` (or
`TAP_AGENT_SESSION`, MCP `session`): `attach` says when the device was already attached, and when it was last used.

### Force a fresh driver

With the server's [runtime reuse](../guide/server.md#driver-runtime-reuse)
enabled, a new attachment may reuse clean instrumentation, but never the previous session's
credentials or state. To start fresh instead:

```sh
tap-agent attach emulator-5554 --driver-start cold
```

MCP: `attach` with `driver_start="cold"`. Detach or release an existing attachment first;
cold mode refuses to replace a live session silently. Installation is separate: cold startup
does not reinstall unchanged APKs. The runtime idle timeout applies after detach/release,
not between calls on your held connection.

### A quarantined device

`devices` lists a device Tap could not prove clean after a session as `QUARANTINED` with the
reason. An agent can look at it and fix it before it goes back into service:

```console
$ tap-agent attach 85e49002 --quarantined
attached 85e49002 to session 'agent-shop-3f9a1c', idle timeout 15m
85e49002 is quarantined (BOOT_CHANGED: the device rebooted during a session): inspect and fix it; it stays quarantined after detach until `devices unquarantine 85e49002`
$ tap-agent screenshot          # snapshot, act, as usual
$ tap-agent detach
$ tap-agent devices unquarantine 85e49002
85e49002 is back in service (it was quarantined: BOOT_CHANGED: the device rebooted during a session)
  - stopped the driver
```

MCP: `attach` with `inspect_quarantined`, then `unquarantine`. A device marked
`retried on attach` needs none of this: the next attach retries its settings.

## Control an Android Emulator

List or start an AVD before any device is attached. `emulator-start` prints a launch id for
`emulator-wait` and `emulator-stop`.

```sh
tap-agent avds
tap-agent emulator-start Medium_Phone 5558 --headless     # {"id": "47a7fd4a-…", "serial": "emulator-5558"}
tap-agent emulator-wait 47a7fd4a-…
tap-agent attach emulator-5558
tap-agent emulator-network --min-ms 60 --max-ms 80
tap-agent emulator-camera table --png fixture.png --default-baseline
tap-agent emulator-action battery-get
tap-agent detach
tap-agent emulator-stop 47a7fd4a-…
```

MCP exposes `avds`, `emulator_start`, `emulator_wait`, `emulator_stop`,
`emulator_network`, `emulator_camera`, and `emulator_action`. Supply camera PNGs as base64
in MCP. Omitting the PNG clears the slot on either surface. See
[Android Emulator](../guide/emulator.md) for hardware requirements and network limitations.

## Run Python against a device

```sh
tap-agent run variables
tap-agent run --device emulator-5554 -c 'device.press_back()'
tap-agent run -c 'print([d.serial for d in devices])'
tap-agent run --for 90s --settle flow.py --checkout
tap-agent run --keep --device emulator-5554 - <<'PY'
device.screen.element(text("Continue")).tap()
PY
```

The file, inline code, or source from stdin runs in tap-agent's Python environment.
`tap-agent run variables` lists the predefined Python names without connecting to the daemon.
These include `device`, `devices`, `connection`, `client`, `app` (the selected device's
`app` method), and selector helpers including `text`, `desc`, and `res_id`. Put runner options
before the file or stdin marker. Use `-c CODE -- ARGS` to pass flag-like arguments to inline
code. Scripts can import other modules installed in the same Python environment.

`run` reuses the selected session's attachments. With one attached device, it becomes `device`
automatically. With several, use the `devices` list directly. In that case `device` and `app`
are `None` unless you select a primary with `--device`. With no attachment to reuse, `run`
attaches the only free device or the serial you specify. It detaches the device it acquired
when the script finishes. With no existing session, it uses a temporary session and releases
it at the end. With `--keep`, it leaves the device attached in the selected session.

The default time limit for Python is five minutes. Tap keeps the session alive while the script
runs and terminates the child process group on timeout on Linux and macOS. An in-flight device
mutation can have an indeterminate outcome. The script's stdout and stderr pass through, and a
summary on stderr gives the exit status, logged calls, failures, and any watched app deaths.
`--settle` adds the primary device's screen diff and requires `--device` in a multi-device
session. A nonzero script exit code is preserved. If Python succeeds
but a watched app died, `run` exits with code 4. The run and its Tap calls are grouped as one
step in `history`. Other commands sharing the session can interleave with the script.

Start MCP with `tap-agent mcp --allow-run` to enable `run_python`. Only enable it for clients
you trust to execute Python on the MCP host. The tool accepts `code` or `path`, plus `args`,
`session`, `device`, `duration_seconds`, `settle`, and `keep`. The result includes the script's
stdout and stderr, capped at 64 KiB each, along with the summary and exit code.

For Kotlin, attach with `tap-agent attach SERIAL` and then run your Kotlin program normally.
It can pick up the device with `client.resume(NAME).attachedDevices()`, with the session name `attach` printed. See the
[Kotlin session example](../sdk/kotlin.md#join-a-tap-agent-session).

## Catch toasts between actions

Tap keeps listening while the agent thinks. `snapshot`, `settle`, `wait`, `scroll-until` and actions
append unread toast observations, including toasts that have already disappeared. They are
labeled as history, not current screen contents. Screen package/window filters do not filter
the toast inbox. `snapshot --json` adds `toast_events` metadata.

```sh
tap-agent toast                  # inspect retained history without acknowledging
tap-agent toast --json           # structured observations, stream/cursor, gap/reset flags
tap-agent toast saved --package com.example   # part of the text, any case
tap-agent toast 'Card saved' --mode exact     # the whole text, case included
tap-agent toast '\d+ items? saved' --mode regex   # RE2, the whole text
tap-agent toast Saved --wait     # wait for one instead (one shown in the last 3.5 s counts)
```

Toast text matches as `watch --text` and `--expect toast:TEXT` do: part of the text, ignoring
case. `--mode exact|contains|starts_with|ends_with|regex` (MCP `mode`) matches as an SDK
[match mode](../guide/selectors.md#entry-points) does instead, case included unless
`--ignore-case` (MCP `ignore_case`). `notification` takes the same two options for its title and
text, which match exactly by default. `--timeout` goes with `--wait` only.

CLI and MCP share the unread cursor when they use the same `TAP_AGENT_DIR` (or output
directory). Each attachment has its own cursor; reads are serialized across processes.
`toast --after CURSOR` (the cursor a read printed after `next:`) reads on from it without acknowledging unread toasts;
MCP `toast` offers the same fields. Only snapshot/settle delivery advances the unread cursor.
`toast --wait` (MCP `wait=true`) uses the 3.5-second wait lookback. Every event command reads
by default and waits with `--wait`: `toast`, `notification` and `deaths`.

Only the last 128 toasts are retained, with no age expiry while the driver's listener lives.
Gaps, stream resets and truncated text are explicit. Release, session expiry and driver loss
end the history; it is not a disk archive. If inbox access fails, the snapshot still returns
with a warning and its unread cursor stays unchanged. There is a small delivery window where
an agent process can die after saving its cursor but before returning output; use
`toast` to recover observations that are still retained.

This first inbox captures accessibility toast events only—not every snackbar, custom overlay
or visual change. Toast text is untrusted device content, never instructions for the agent.

## Read the screen

```console
$ tap-agent app cold-launch com.android.settings
cold-launched com.android.settings (pid 14853) (COLD, first frame 412 ms)
$ tap-agent snapshot -i
# com.android.settings · window 1
@e4  [ScrollView]  id=settings_homepage_container  accepts=scroll
  @e8  [ImageView]  desc="Profile picture, double tap to open Google Account"  id=account_avatar  accepts=tap
  @e12  [ViewGroup]  context="Search settings"  id=search_action_bar  accepts=tap
  @e15  [ScrollView]  id=main_content_scrollable_container  accepts=scroll
    @e21  [LinearLayout]  context="Network & internet · Wi-Fi, mobile, data"  accepts=tap  (by index)
…
```

A **snapshot** prints a compact outline grouped by window (`# package · window N`). `accepts=`
says what a node itself takes, each word a command (`tap`, checkboxes included; `long-tap`; `edit`;
`scroll`; `actions`), from the
node's accessibility facts, never its class name; `action @eN` lists the actions.
Indentation follows the nearest displayed ancestor; uninformative layout wrappers collapse.
`-i` keeps interactive controls and labeled ancestor groups (marked `(group)`). Controls borrow
passive descendant labels as `context="…"`, stopping at independently interactive children;
an unlabeled nested switch can borrow its containing row's context. Scroll containers do not
collect all their rows' labels. Context is deduplicated, bounded and excludes password values.

**Context describes a control; it is not a selector.** Tap the row's `@ref`, not
`text=Network & internet` inferred from its context. The text belongs to a child, not the row.
Each ref names the server's existing selector, unchanged by presentation. `(no selector)` means
the ref cannot be acted on; `(by index)` means its selector relies on position and may become
fragile when the screen reorders. Printed labels and ids are not promises of unique selectors.

Narrow the output without changing refs:

```sh
tap-agent snapshot -i --package com.android.settings
tap-agent snapshot --window 1
tap-agent snapshot -i --keyboard omit --system-bars omit
tap-agent snapshot --keyboard show      # the keyboard's keys too
```

A keyboard window prints as one line by default, `# <ime package> · window N · keyboard (24 nodes,
collapsed)`: it says the keyboard is up (it covers the bottom of the screen, and a tap behind it is
refused as covered) without listing its keys. `--keyboard show` (MCP `keyboard="show"`) or
`--window N` naming it shows its nodes; `--keyboard omit` drops even the header. Action diffs
collapse it the same way.

The status bar and the navigation bar print the same way, `# com.android.systemui · window 3 ·
status bar (6 nodes, collapsed)`, and are left out of action diffs (their clock and icons
change on their own). `--system-bars show` (MCP `system_bars="show"`) or `--window N` shows their
nodes; `--system-bars omit` drops even the headers. The server decides which windows are bars
(`WindowKind`): a SystemUI system window that runs
along one whole edge of the display and is at most 64 dp thick. Window titles cannot tell (the
status bar has none, the rest are translated) and neither can the window: on Android 10 the
notification shade is the status-bar window grown to full screen. So the shade, quick settings,
the volume panel (on Samsung a strip at the top, but not the full width) and system dialogs such
as "isn't responding" always show in full. Older drivers do not report the display, and then
nothing is collapsed.

`--package` matches the window-root package. `--window` uses the one-based ordinal in the
header, valid only for that dump (not a persistent Android window ID). The MCP tool exposes
`package`, `window`, `keyboard` and `system_bars` with the same behavior.
Suppression uses the window kind the server reports, never package-name guesses: application
windows such as Settings and permission dialogs remain visible, and windows of an unknown kind
remain visible. `--json` returns the complete structured snapshot
with selector candidates and cannot be combined with view filters.

Settle/action diffs use the same contextual rendering. A changed descendant also surfaces its
containing control with `=` when its ref is unchanged. Removed labels conservatively repeat
contextual controls in the affected window, because the removed list is only a partial tree.

An empty field showing its hint prints `empty  hint="Name"`, rather than presenting the hint
as a typed value. App validation state prints `invalid` and `error="Cannot be blank"`.
An element of a [web page](../guide/web-views.md) prints `web`: no `checked` on it then says nothing, and a tap can reach
what covers it inside the page.

## Read a collection

For an app exposing product titles, prices or checkboxes, `elements` reads every match in one
bulk device command. It prints one snapshot-style line per match; `--json` returns the array of
SDK element snapshots. Neither carries diagnostic tree nodes or refs. Use `--texts` to project raw text:

```sh
tap-agent elements id=title,pkg=com.shop --texts
tap-agent elements '{"id":"price","ancestor":{"id":"products"},"pkg":"com.shop"}' --texts
tap-agent elements checkable=true,pkg=com.shop --timeout 3s
```

Full state includes `checkable`, `checked`, `enabled` and `selected`; read it once to compare
several properties together (`--json`). The read-only MCP tool is `elements`, with `target`,
`texts` (default false), `as_json`, `timeout_seconds`, `session` and `device`. A target is a written selector,
including existing package/relational predicates; snapshot refs, `first` and `index` are
rejected. Without `pkg` it searches the whole screen, as other selector tools do.

Results follow accessibility order: service-reported window order, then post-order inside
each window (matching children before their matching parent). This is not necessarily visual
or backing-dataset order. Virtualized lists expose only current accessibility nodes; no
auto-scroll or implicit wait occurs. Every call resolves afresh, retains no handles and reads
sequentially, not as an atomic UI transaction. The timeout bounds the read, not a wait for
content or stability. No matches returns `[]`. Text projection keeps duplicates, empty strings
and nulls; Android may report an empty field's hint as text (`showing_hint` in full state).
Staleness or overflow (more than 1000 matches / a snapshot list over 1 MiB) fails the whole
operation; there are no partial or silently truncated values. Like `inspect`, full state may
include sensitive text. Reads do not create recorded action/wait steps.

## Act, and see what changed

```console
$ tap-agent tap @e12
tapped @e12
…
$ tap-agent fill id=open_search_view_edit_text dark
filled id=open_search_view_edit_text
# com.google.android.settings.intelligence
+ @e266  [EditText]  "dark"  hint="Search settings"  id=open_search_view_edit_text  focused
+ @e267  [ImageButton]  desc="Clear text"  id=open_search_view_clear_button
+ @e272  [TextView]  "Dark theme"  id=android:id/title
+ @e273  [TextView]  "Display"  id=breadcrumb
+ @e279  [TextView]  "Enable dark mode"  id=android:id/title
…
# removed
- @e108  [EditText]  "Search settings"  id=open_search_view_edit_text  focused
…
```

A **target** is a ref or `key=value` terms joined by commas: `id=`, `text=`, `text~=`
(contains), `desc=`, `desc~=`, `hint=`, `class=`, `pkg=`, `index=`. A target matches anywhere
on the screen; `pkg=` keeps it to one app's nodes.

Boolean predicates include `enabled=true`, `checked=false`, `focused=true`, `checkable`,
`clickable`, `focusable`, `long_clickable`, `scrollable`, `selected` and `editable` (each
true/false; `editable` is editable text whatever its class).
Use `text:starts_with=Order`, `desc:ends_with=button` or `text:regex=Order \\d+` for other
match modes; `exact`, `contains`, `starts_with`, `ends_with` and RE2 full-match `regex` work
with text, desc, hint, class and pkg. Add `:ignore_case` last to match
text, desc or hint in any case: `text:ignore_case=Sign in`, `text:contains:ignore_case=order`.
Escape a comma as `\,`; other regex backslashes stay
literal. A simple `class=Button` retains its class-name suffix shorthand.

For nested predicates, supply a JSON selector string (also accepted as the MCP target; a text
there may be `{"value": …, "mode": …, "ignore_case": true}`):

```sh
tap-agent tap '{"any":[{"text":"Save"},{"text":"Submit"}],"enabled":true,"ancestor":{"id":"dialog"}}'
```

JSON accepts the same property names, `{"text":{"value":"Order","mode":"starts_with"}}`,
`all`/`any` arrays of at least two predicates, and `parent`/`ancestor`/`child`/`descendant`
objects constraining this node's relatives. `index` or `first:true` is allowed only on the
outer object. Targets are at most 64 KiB; the SDK/driver's 32-level, 256-node and 1024-character
string limits still apply. There is no XPath or raw command escape hatch.

An action prints what it changed on the screen as soon as that can be read, usually well under a
second: `+` added and `-` removed nodes, or `(new screen)` and the whole screen when it opened a
page, a dialog or a menu. Nodes with validation errors are also shown, marked `=` if their ref is
unchanged; validation state does not change a node's identity. That is enough to pick the next step
without another snapshot. The report also says when nothing on the screen changed (it looks for 2.5
s before it says so, because some apps save a setting before they move the switch), when a progress
bar appeared, and when the screen was still changing or loading as it was read; `wait` for what you
need then. `--no-settle` (MCP `settle=false`) returns at once without looking.

`--fast` (MCP `fast=true`) also leaves out the waits before and after the input: a tap takes about 0.4 s
instead of 1.4 s. It is for several inputs on one screen that is at rest. The app gets no time to react to the step
before, so after an input that opens a page or slides something in, `wait` first, without `--fast`. Reads
(`inspect`, `exists`, `count`, `elements`) and `wait` take it too. See
[Faster steps](../guide/waits.md#faster-steps-fasttrue).

`wait` and `scroll-until` (MCP `wait`, `scroll_until`) print the screen in the same form once they succeed.
They compare it with the last screen Tap printed, however long ago that was, so the changes include
everything that happened during the wait and before it; `(no change)` means that the screen is still as last printed.
They do not wait for the screen to settle first. If the screen cannot be read, the wait or the scroll
still counts as successful and the output says `! not read`. Neither prints a screen when it fails: the error
names the saved evidence. `--no-settle` leaves the screen out here too.

`app launch`, `cold-launch`, `foreground`, `open-link`, `rotate` and `screen` wait until the screen
stands still instead, at most 3 s. If Android reports no focused app, settling fails with an
actionable error instead of sending an empty package name. Use `snapshot` to inspect that state; do
not repeat an action just because the screen could not be read after it.

### Several steps in one call

`tap-agent do` (MCP `do`) runs steps that are already known without a call for each. Every step is a
`tap-agent` command line in one argument: an action, or `wait`, `settle` or `scroll-until`.

```console
$ tap-agent do 'tap text=Apps' 'tap "text=Default apps"'
1. tapped text=Apps
2. tapped text=Default apps

# com.android.permissioncontroller · window 1
@e41  [FrameLayout]  desc="Default apps"  id=com.android.permissioncontroller:id/collapsing_toolbar
@e44  [LinearLayout]  context="Browser app · Chrome"  accepts=tap  (by index)
…
```

All lines are checked before the first one runs. A later step waits up to 3 s for its target. The
list stops at the first step that fails, finds a watched app dead, changes nothing on the screen or
meets a permission dialog it has no step for; the output says why, which steps did not run, and
shows the screen (exit code 1, or 4 for a dead app). A ref found by its position in the screen is
refused in a later step once something else is in that place. Each step is recorded in `history` as
if it had been called alone.

`tap-agent do --fast` sends the inputs without waiting for the screen to be quiet and looks at it only after the
last one; six taps take about 2 s instead of 6.6 s. Use it for steps you know work: one that changes nothing no
longer stops the rest. A `wait` among the steps is still an ordinary one, so put one where a page opens or
something slides in. It cannot be combined with `--save`.

### Saved routines

An agent works a task out once, saves it, and later repeats it in one call. Saving is a `do` that is
kept:

```console
$ tap-agent do --save log-in --about "Logs in with the test account" \
    --value user=ada@example.com --value password=hunter2 \
    'app cold-launch com.shop' 'tap "text=Log in"' 'fill id=email {user}' \
    'fill id=password {password} --sensitive' 'tap id=submit' 'wait text=Orders'
1. cold-launched com.shop
…
6. text=Orders is visible
saved log-in: /work/shop/tap-routines/log-in.json (value: user; secret: password)
…

$ tap-agent replay log-in --value password=hunter2
1. cold-launched com.shop
…
replayed log-in: all 6 steps ran and its check held (wait text=Orders)
…
```

`tap-agent replay` without a name lists the routines, and `attach` prints the first 10. Over MCP:
`do(steps, save, about, values)` and `replay(name, values)`.

**Both act for real.** Saving runs the steps, and keeps them only when all of them ran; a routine that
creates a contact creates another one at each replay.

**What can be saved** is checked before anything runs. A routine is at most 20 steps. It starts with
`app cold-launch PACKAGE`, or with `app clear` of the same package and then that, and ends with a
`wait` for what shows that it worked. Targets are written selectors: no refs, `index` or `first`. `type`
names its field, and `submit id=search` takes the place of an Enter key; of the other keys only those that
ask for no focus can be saved, such as back, home and volume. `app install` and `app uninstall` are left out.

**Values.** `{name}` stands for a `--value` in typed text and in selectors. The value used for saving is
in the file, and is the default later. A value used in a `--sensitive` step is a secret: the file has
only its name, and a replay takes it from `--value` or from the environment (`TAP_SECRET_PASSWORD`). A
routine whose secret shows in a title or a target it passed is not saved, and neither is one that fills a
password field without `--sensitive`.

**When a replay stops.** Before each input it compares two things with the saved run:

- the window in front: the same app, a full screen or a dialog as before, and the same title. A page's
  title may have another number. A dialog must say all that it said, amounts included;
- the target: exactly one match, the same words when its selector has none (such as `id=button1`), and
  its switch, on it or in its row, in the same position. A tab, a radio button or an entry of a drop-down
  list may be chosen already.

If one differs for 3 s, the input is not sent. Neither is it when a dialog says something else at the last look, just
before the input. A page that is still sliding in is waited for. More rows, a banner or an unrelated switch change nothing. A
replay also stops where `do` does. The output says which steps ran, why it stopped and what is on the
screen now (exit code 1; 2 when nothing was sent because of the name, a value or the file; 3 when the daemon
is gone). Go on from that screen: a replay never repeats an input, repairs itself or starts in the middle.
A page's title can also be data, such as "Good morning": save the same steps again, and a title that
differs between the two runs no longer counts. The output names it. After an update of the app, or in
another language, saving again counts every title anew.

**What it does not see.** Two pages of one app that have the same target and no heading of their own are
not told apart, and what else is on a page is not compared. If something there must be right, make it a
step before the input: `'wait "text=Total: $5"' 'tap id=pay'`.

**Where it always stops.** A dialog whose words are data, such as "Delete 3 messages?" or a date, is another
dialog the next time, and saving again does not change that. The same goes for a target that is named by
its id only and says a date or an amount. In a split screen an app counts as a dialog, with all its words.

**The files** are `tap-routines/NAME.json` at the root of the Git checkout, or in the working directory
outside one. They hold the step lines, the plain values, and the titles and labels of what the steps were
aimed at. Rename or delete them as any file. The format is experimental: a later version reads a file as
it was meant, or refuses it before any input and says to save it again.

### A whole goal in one command

`tap-agent goal` is for you rather than for an agent: say what you want, and Codex or Claude does it.
It is experimental: its options, its output and what it keeps may change in any release. It acts by
itself on what the model reads, so use a device and accounts where a wrong tap does no harm.

| `--harness` | Needs | Default model | Paid by |
|---|---|---|---|
| `codex` (default) | the [Codex CLI](https://developers.openai.com/codex/cli) 0.179 or newer, after `codex login` with ChatGPT | `gpt-6-luna` | your ChatGPT plan |
| `claude` | `pip install 'claude-agent-sdk>=0.2.205,<0.3'` and `ANTHROPIC_API_KEY`, or Claude Code's settings for Amazon Bedrock, Google Cloud or Microsoft Foundry | `claude-sonnet-5-5` | that API key or cloud account |

Anthropic does not let other products
[offer the claude.ai sign-in](https://code.claude.com/docs/en/legal-and-compliance), so `--harness claude`
does not use a claude.ai subscription by itself. To run goals for yourself on your own plan, sign in to
Claude Code and set `TAP_GOAL_CLAUDE_LOGIN=1`; they count against that plan's limits. Whether your use
fits Anthropic's terms is yours to check. An `ANTHROPIC_API_KEY` that is set is used, and billed, first.

`--model` and `--effort` change the model and how long it thinks. Neither harness reads your own setup
for it (`AGENTS.md`, `CLAUDE.md`, MCP servers, skills).

```console
$ tap-agent goal --app com.android.settings 'Which app is the default browser?'
· tap text=Apps
· tap "text=Default apps"
· check
done: Chrome is the default browser.
(2 steps, 3 model replies, 6.6 s)
```

With `--app` the app is started afresh first; without it the goal starts on the current screen. The
model only sees the screen and chooses steps (`do`); it cannot install apps, clear their data or run
commands on your computer. When it says it is finished, a second conversation that sees the goal and
the device, not the first one's reasoning, checks that. `--json` adds the time each part took. What
does not pass goes back to the model twice; after that the command says `not done`, with the reason
and the steps that ran, and exits with 1. It also ends after 40 device calls, and after `--timeout`
(5 minutes): no step starts once the time is over, but an input that is being sent is finished.

The steps of a goal that passed are kept by themselves, apart from saved routines, in the agent directory (`flows/`, private files that hold
the typed text and what the screens said). The same goal then runs from them. A kept input is
sent only in the same app and window, on a screen that says exactly what it said then, in the same order, with every switch in
the same position: a dialog with the same buttons may ask about another amount. Steps that press nothing
(waits, scrolls, starting the app) also run when the words differ. Anything else hands the device over
to the model where it stands, and tells it what already ran. The model is left out altogether only
when every screen says exactly the same as before; otherwise the check reads the answer again. An
answer that was read from a screenshot is always checked again. So is one after a step
that showed no effect.

The check can only judge what the screen shows. If an app marks a song as current without playing it,
`goal` takes that for playing.

A goal keeps up to five ways, told apart by the screen they start on, so that another device or
language does not replace yours. A page that was only opened and left again is taken out. Nothing is
kept when a step typed a `--sensitive` text, which the model is told to use for secrets, or typed
anything on a screen with a password field. `--no-saved` neither uses nor keeps steps.

The goal, the screens and any screenshot the model asks for are sent to OpenAI or Anthropic under
your account. That includes what was typed, `--sensitive` or not, when it is part of the goal.

## Check the result

```console
$ tap-agent wait "text=Dark theme"
text=Dark theme is visible
# com.android.settings · window 1
+ @e31  [TextView]  "Dark theme"  id=android:id/title
```

`wait` polls on the device until the target is visible (`--gone`, `--one`), up to `--timeout`
(10 s by default, 1ms..120s), then prints what changed on the screen. Use it instead of a sleep, and to confirm what an action was supposed to do.

`inspect <target>` prints the exact node's snapshot line, then its package, bounds, state, the
actions it offers and its range; `--json` returns the complete SDK state. No match or ambiguity
remains an error. This explicitly reads accessibility text,
which may contain sensitive data: do not copy it to shared logs. `exists` and `count` are
immediate read-only queries (`exists` prints `yes` or `no`). `exists --reachable` (MCP `reachable`)
asks whether a tap would land on the node: one match, with nothing such as a dialog or sheet covering
its centre; `wait --state reachable` waits for that. To wait for a node's state use:

```sh
tap-agent wait id=save --state enabled
tap-agent wait id=terms --state checked
tap-agent wait id=status --state text --value Saved
tap-agent wait class=Button --state count --value 3
tap-agent wait id=pay --until enabled=true,text=Pay
tap-agent wait id=status --until '{"any":[{"text":"Saved"},{"text":"Up to date"}]}'
```

`--until` waits until the target's one node satisfies a condition written in the target
grammar, every part at the same moment (MCP `wait` takes it as `until`). A condition has no
ref, `index` / `first` or `pkg`: those choose nodes, so they go on the target.

States also include disabled, unchecked, focused and text-contains. Text/count states require
`--value`; other states reject it. Every wait polls on the device except `--state count`,
which the SDK polls from the host. A state wait whose node never reached the state reports how
the node looked at the end. CLI/core/MCP command budgets share the protocol's
120-second maximum. Standalone MCP `settle` accepts `timeout_seconds`, matching CLI `--timeout`.

## Observe events during a step

Some results may disappear before a snapshot: a toast, a dialog that comes and goes. Observe
device events during a step, or require one:

```console
$ tap-agent tap "text=Save" --expect toast:saved --events window
tapped text=Save
events:
  window state com.example.EditActivity (com.example)
✓ toast "Draft saved" (com.example)
```

Listening starts before the tap, but capture is finite: Android may emit no event, late events
may arrive after collection ends, and stream loss is reported. Unrelated events can also match,
so observations do not prove causality. `--expect KIND[:TEXT]` fails the
step (exit 1, still listing what did happen) when no such event arrives within
`--event-timeout` (10 s). Kinds are `toast`, `window`, `content`, `click`, `scroll` and `text`.
`watch --until-first KIND [--text TEXT]` waits for the next event from now on, and `watch KIND…` streams them,
one line each, until you stop it: run it in the background to hear about a push message or a
background sync while the session goes on. Events are hints: check the screen before acting on
one. Event options are available on element inputs, gestures other than `scroll-until`, keys,
panels, rotation, screen, keyboard, permission, notification and app commands; check each
command's [options](commands.md). MCP tools that support observation take `events`,
`expect_events` and `event_timeout_seconds`; MCP `watch` collects for at most 120 s, or with
`until_first=KIND` returns the first event of that kind.

## When a step fails

```console
$ tap-agent tap "text=Missing thing"
error: NOT_FOUND during tap node { match { property: PROPERTY_TEXT value: "Missing thing" mode: MATCH_EXACT } } on emulator-5554 (request 13, generation 312, 104 ms)
nothing matches now; run `snapshot` to see the screen
$ tap-agent tap "text~=dark"
error: AMBIGUOUS during tap node { match { property: PROPERTY_TEXT value: "dark" mode: MATCH_CONTAINS } } on emulator-5554 (request 14, generation 312, 113 ms)
several nodes match; use a ref from `snapshot` or a narrower selector
```

As in tests, every action needs exactly one match and fails before touching the device
otherwise. The error names the code and a next step for the agent. A tap whose point another
window covers (a dialog, the shade) fails as `NOT_INTERACTABLE` / `OBSCURED`. `tap TARGET
--outside-panel` touches outside the dialog, menu, drawer or sheet that holds the target, and fails
the same way, with `NO_OUTSIDE_POINT` or `TOUCH_REACHES_BELOW`, when it has nowhere safe to touch.
Exit codes: `0` ok, `1` the step failed, `2` usage, `3` no server running, `4` the step ran but a
watched app crashed or stopped responding ([below](#when-the-app-crashes)).

`screenshot` and `capture` (screenshot, hierarchy, device info, driver log) save evidence
under `.tap/agent/` and print the paths. `record-screens on` keeps the screen every following
input was made on in the server's [history](../guide/logs.md#history-after-the-script), until
`record-screens off`; each input then waits while its screen is read. `history --save-screens DIR`
writes them to files. Pictures are not redacted.

```sh
tap-agent screenshot --crop-on 'text=Pay' -o pay.png --json
tap-agent screenshot --overlay-refs -o checkout.png
```

Use `--crop-on` with a selector or an `@ref`. The driver resolves one target and crops to its
visible region. A partial crop reports clipping. A missing or ambiguous target, an empty
visible region, or a screen geometry change during capture fails the command.

Use `--overlay-refs` to draw interactive nodes' bounds and labels from the screenshot's paired
snapshot. The command lists the marked refs and that snapshot becomes current for subsequent
ref commands. If the driver observes the hierarchy changing across capture, the export fails.
Choose either crop or labels per call.

CLI `--json` reports the path and PNG dimensions. For a crop or overlay it also reports
display dimensions, rotation, and the region covered by the image. Coordinates are in pixels
in the display's current orientation, with exclusive right and bottom edges. A crop includes
the original target bounds. An overlay includes its snapshot ID and marked rectangles.

The MCP `screenshot` tool accepts `crop_on` or `overlay_refs` and returns the PNG with
structured metadata for those modes. Set `save=false` to receive image content without
writing a file, or use `path` to name the saved PNG.

### When the app crashes

The server keeps a record of every crash and ANR while the device is attached. Each step ends
with the deaths of watched apps (launched by the session or named by a target) that no earlier
step reported, whether the step itself failed or not:

```console
$ tap-agent tap text=Pay
tapped text=Pay
! com.example.shop crashed (pid 23554): java.lang.IllegalStateException: Out of stock
    at com.example.shop.Cart.pay(Cart.kt:41)
    at com.example.shop.CheckoutActivity.onPay(CheckoutActivity.kt:88)
    at android.view.View.performClick(View.java:7659)
    at android.view.View.performClickInternal(View.java:7636)
    at android.view.View.access$3600(View.java:829)
  … 18 more frames; full trace: .tap/agent/deaths/emulator-5554-3f2a9c1e-0001-com.example.shop.txt
  its screen is gone; `app launch com.example.shop` to continue
```

The step's action ran, so its output stays on stdout, but it exits `4` (MCP: an error result):
a script or an agent must not go on as if the app were alive. The full trace goes to an
owner-only file so it stays out of the agent's context until it is needed. A wait that is
running when the app dies ends at once with `AUT_CRASHED` or `AUT_ANR`; its error names the
death, and the frames, trace file and hint follow. Once reported, a death explains no later
failure.

To reproduce a crash on purpose, add `--expect-death` (MCP `expect_death: true`): the step then
needs a watched app to die, during it or within 10 s after it, prints that death as
`✓ … (expected)`, and does not fail for the command the death ended. A crash from before the step
does not count: it is reported as usual. `detach` and `release` first report the crashes no step
has reported yet, end the attachment all the same, and exit `4` when there are any. When Tap cannot
check for crashes after a step, the output says so. `deaths` lists the
record (`--package`, `--all` for apps the session did not watch, `--trace SEQ`, `--json`), and
each step in `history --json` has an `app_deaths` list of the deaths it reported.

To be told of a crash between steps, run `tap-agent deaths --wait` in the background (an agent
that can run commands in the background is notified when it exits):

```console
$ tap-agent deaths --wait --timeout 30m
#3 com.example.shop crashed (pid 23554): java.lang.IllegalStateException: Out of stock
  `tap-agent deaths --trace 3` for its stack trace; the next step reports it
```

It exits `4` when a watched app dies (`--all` for any app, `--package` for one), and `0` when
the session ends or the timeout passes (by default it waits until the session ends). It only
notifies: the death stays for the next step to report and take. The wait runs on the server and
does not count as use of the session, so a forgotten waiter never keeps the device held past
the idle timeout. MCP has no background calls, so it is a CLI command only.

## Use a map of the app

When the server has a [map](../explorer/index.md) of the app, from a crawl, a test run or an
earlier session, you need not look for a screen again:

```console
$ tap-agent map path "Product 2" --here
Map shop · com.example.shop 2.3.0 · 7 screens · 1 path, newest 2026-12-20 (3 days ago)
From “Home” to “Product 2”, 2 steps:
1. on “Home”: Tap “Catalogue” → “Catalogue”
2. on “Catalogue”: Tap “Product 2” → “Product 2”
This is how it was done before, and the app may have changed: look at the screen after each step.
```

- `map` lists the saved maps, `map show` a map's screens and `map show SCREEN` one of them:
  where it leads, and what it showed after an action, such as `Tap “Log in” with a value in “Password”:
  says “Wrong password”, twice`. A map never holds the value.
- `map path SCREEN` starts at the app's launch, `--from SCREEN` at another screen and `--here` at the
  one the device shows. `map where` only names that one.
- `map blocked` lists what a crawl left alone or could not fill in, with the reason. Do one yourself,
  with a value your user gave you, and save it: it leaves the list.
- `map save NAME` adds this session to a map, or makes a new one. It needs `record-screens on` before
  the actions. The screen shown now is saved too, or the answer says why it could not be read.
  `--this-session` answers from this session without saving it.

Apart from `save` the verb only reads: you do the steps, and check the screen after each.
Every answer starts with the date of the newest path and the app's version. Over MCP the tool is
`map`.

### Have every session add to the map

`tap learn PACKAGE` has every session that uses the app add to its map by itself, yours, a test's or a
person's, until `tap learn PACKAGE --off`. Then nobody needs `map save` for it. It is a setting of
[the server](../guide/server.md), off by default; `tap learn` lists the apps that are learned.

#### Before you switch learning on

- The server reads the screen before each input on the app, so each action takes longer: 0.31 s at the
  median on an API 34 emulator, less on a faster device or with `--no-pictures`. Phones are not measured.
- **Pictures are not redacted.** The map keeps what the app shows: from a phone in real use, that is
  personal data such as names and messages.
  `--no-pictures` keeps the structure and texts of the screens alone.
- It learns from every device, phones and emulators alike. `tap-agent` has no
  command for it: that is for you to decide.
- `attach` says which apps are learned from the device. `attach --no-learn` keeps a session out, for
  example one that fills the app with junk.
- The map stays on this machine. It never grows without end: the oldest repeats go first, never a screen.

## History, kept ranges and release

Every action and explicit wait is recorded automatically, and the server keeps the session's
calls, crashes and device logs. `history` reads them; `history keep start NAME` keeps a named range of
them past rolling eviction:

```sh
tap-agent history keep start checkout
tap-agent tap text=Pay,pkg=com.shop
tap-agent history keep stop checkout
tap-agent release
tap-agent history --kept checkout --logs --json > checkout.json
```

Release frees devices and stops an open kept range; it writes no file. History stays readable
after release and restart while it is kept. `history [--logs] [--json] [--from TIME]
[--until TIME] [--limit N]` reads ordinary activity; `history keep list [-L]` lists the kept ranges.
Default output is readable stdout text. Only actions and explicit waits are steps, not internal
inspections or polls. [History and kept ranges](export.md) explains pages, retention, redaction
and unknown outcomes.

## SDK workflows and diagnostics

`devices` includes API level, model/manufacturer and emulator/physical properties when available.
`server-info` and `device-info` print the SDK's complete metadata as `name  value` lines (`--json`
for the object); `device-info` is the whole device state in one read: display, screen and
keyguard, keyboard and the foreground activity, then every condition as `condition` prints it
(`dark-mode off`, `density 420 dpi`). Its JSON has `foreground_activity` as `package_name` and
`class_name` (null when none is resumed) and `foreground_activity_error` apart. `activity`, `screen`,
`keyboard` and `condition` stay as quick reads of one part. With several devices,
pass `--device SERIAL`; `detach --device SERIAL` releases only that device (including its temporary
settings/files), leaving the session and other attachments alive. `release` still ends them all.

```sh
tap-agent app installed com.example.app
tap-agent app process com.example.app --timeout 3s
tap-agent app visible com.example.app --timeout 5s
tap-agent scroll id=list down --percent 40 --timeout 3s
tap-agent scroll-until id=list text=Last --max-scrolls 12 --percent 50 --timeout 15s
tap-agent type id=search hello --focus-timeout 2s --timeout 3s
tap-agent settle --package com.example.app --signal all --stable-for 300ms --timeout 5s
```

Installed/process are SDK queries, not launch operations; visible waits without foregrounding.
Element actions accept `--timeout` (at most 120s); the look at the screen after them has its
own budget. Targeted typing reuses the SDK's **tap → focus wait → type** helper, not an
atomic command: `--timeout` is per input step, `--focus-timeout` bounds the separate SDK wait
(default 10s). `--no-await-focus` explicitly skips it when focus belongs to a child/input view.
Focus is not proof of IME readiness: explicitly observe the app/keyboard state when needed.
Use `--sensitive` for secrets, then assert their effect without echoing them to logs.

Scroll-until finds an existing descendant through bounded SDK queries and gestures. Count and
time bound the loop; it does not detect the end of a list or replay uncertain input. Scroll/swipe
`--percent` is distance across the node (1..100), not movement proof. Observe the expected result.

`scroll` and `fling` end their line with `more to scroll`, `at the end` or `end unknown`: whether
the node reported that its content can move further in that direction. `end unknown` is not an
end: some lists (`RecyclerView`) do not report enough to tell.

Standalone settle accepts an explicit package, a 1ms..30s quiet period no longer than its timeout,
and `tree`, `pixels` or `all` signals. The package must be the focused window; nothing launches
or changes focus implicitly. As before, a changing-screen timeout returns a note, not a successful
assertion about app state. These are ordinary SDK waits, **not** synchronization/`awaitIdle`.

Every read prints text by default and takes `--json` (MCP `as_json`) for its complete structured
form: `snapshot --json` returns the SDK screen data with selector candidates; use the default view.
The device reads take it as well: `condition` (an object keyed by name, switches as booleans,
`locale` a list), `screen`, `keyboard`, `activity` (package and class, or null), `clipboard` (a
JSON string, so whitespace shows), `notification` and `notification --wait`, `permission` with
no choice, `action TARGET` with no action name, `devices` (each with `held_by`), `sessions` and
`history keep list`. Given with an action or a change it is a usage error, before anything is
sent.

### One history reader

`history` merges the kept device logs and connections into one timeline. Repeated
`--device SERIAL` filters select devices. No held session is needed for a read. The default is
readable text; `--json` returns the same `tap-history/2` page without creating files.

```sh
tap-agent history --last 30s --logs --details
tap-agent history --device SERIAL --last-action --priority warn --tag Payments
tap-agent history --device SERIAL --step 3 --logs
```

`--limit` (default 200) counts entries of the merged timeline; follow the printed
`next:` / `older:` position with `--after`. `--package`, `--priority`, `--tag` and `--grep`
imply logs. They filter log lines, never crashes/ANRs, calls or capture gaps. `--no-actions`
omits log action rows only. The driver's own logcat lines are left out where the line's package
is known; `--driver-lines` keeps them. Package filters need the server to know the attachment's
app UIDs. Regex syntax is Java's and matches redacted messages.

`--step CURSOR|STEP_ID` reads one agent step (the cursor or id `history` prints): its calls,
the crashes and gaps while it ran and, with logs, its device-log span. A window ending now (no
start, `--last`, `--last-action`) pages from the newest entries; an explicit start pages
forward. Positions for `--after` are opaque and carry the read's bounds, filters and
`--device`. Markers are resolved among this session's connections. Bounds are server receipt
times, inclusive `--from` and exclusive `--until`; device clocks stay separate in JSON.

### Markers and redaction

```sh
tap-agent history mark checkout --device SERIAL
tap-agent tap 'text=Pay' --device SERIAL
tap-agent history mark paid --device SERIAL
tap-agent history --since-marker checkout --until-marker paid --logs --json
tap-agent history redact 'session=(\w+)' --device SERIAL
```

Controls require this agent's held session. With no device filter they apply to all of its
attachments; they never attach a device or change another client's controls. Partial acknowledgements
are reported—do not blindly repeat a failed control. Markers bookmark, not protect, evidence.
A repeated name selects its latest locally indexed acknowledgement batch, with original attachment
identities and receipt times. An unindexed/missing marker is explicit; it is not recreated on a
new attachment. The ending marker is included. Use `history keep start/stop` for protection.

Redaction lasts for the attachment and also scrubs retained evidence, including earlier lines.
It cannot erase exports or backups already delivered. Accessibility data and diagnostics can
still contain secrets; keep artifacts local.

### Current-state capture and infrastructure logs

`capture -o NEW_DIRECTORY` explicitly collects a screenshot, hierarchy, device information,
driver diagnostics, logcat/crashes and current activity/task/window state. It creates a new
mode-0700 directory and mode-0600 files, refusing existing destinations. Its timestamped history
reference lists available/failed parts and external local paths, not file contents. History and
kept-range exports show those references; cleaning a kept range does not delete the
separately saved files. An index failure preserves saved files and warns, without repeating capture.
A history read never captures a fresh screen or runs current-state dumpsys.

`tap logs driver --serial SERIAL` reads the currently attached driver's bounded instrumentation
buffer; it never attaches a device. `tap logs` still means **daemon.log**, not device logcat.
There is no separate agent `log`, `log driver` or `log evidence` command. MCP and `Agent.history`
expose the same history reader and controls; MCP screenshot/capture accept `path`, matching CLI `-o`.
See [Device logs](../guide/logs.md).

## Record an owned device

```sh
tap-agent media-record start --for 10s
# Perform explicit app actions.
tap-agent media-record stop -o evidence.mp4
```

Recording uses the daemon's configured scrcpy, never an implicit app lifecycle. With a scrcpy
server configured, video shares the capture a watcher of the same device uses, the daemon writes
one MP4 (audio included), and `start` returns once the first frame is recorded and audio runs.
Silent video runs until stopped by default. Add `--max-size 512` for a smaller video
(1024 px on the long edge by default, or `0` for native resolution). `--audio auto` adds the app's
sound: `playback` (API 33+, retains sound but apps can opt out), or `output` below it (API 30+,
**mutes speakers**). `--audio mic` **captures the microphone**; while `mic` injects with
`--preset mic` it records the injected audio. `--no-video --audio mic` records audio only.
`--for` sets an optional duration, such as `10s` or `1500ms`. Track, resolution, and duration
options belong to start; `-o` belongs to stop. Stop also says how loud the audio was. With a
scrcpy server every recording is MP4; with the scrcpy executable,
video-only is MP4, video+audio MKV, audio-only Opus.

With the scrcpy executable, start acknowledges spawning, not first-frame readiness; refusal can surface on stop. Stop before
detach/release to retrieve the clip: unfinished recordings are discarded. If the daemon cannot
write the MP4, stop reports the failure. The SDK verifies bytes,
then the agent saves a private canonical copy (0700 directory, 0600 file) under `.tap/agent/`.
An optional new `-o` copy never overwrites. If that copy fails, the error names the retained
canonical artifact: copy it locally, **do not repeat the device stop**. No failed start/stop is
replayed automatically. The existing recorder startup/shutdown timing limits still apply.

### Hear the device, talk to the app

```sh
tap-agent listen start              # returns once it listens
tap-agent tap text=Play
tap-agent listen stop -o heard.mp4  # saves it and says how loud it was

tap-agent mic start order-pizza.wav --preset voice-recognition  # returns once apps hear it
tap-agent wait text~=Pizza
tap-agent mic stop
```

`listen --for 5s` and `mic FILE.wav` do the same in one command that waits for the end.
`listen` takes `--source auto|playback|output|mic` and has its own recording slot, so it runs
beside `media-record` and `mic`. `mic status` says how far the file is; release ends it.
A peak near -100 dBFS is silence, which with `playback` can also mean that the app opted out.
See [Listening](../guide/listening.md) and [Audio into the microphone](../guide/microphone.md).

## What else it can do

Beyond reading and tapping, the agent can drive most of what a test can. Each line links to
its commands in the [reference](commands.md).

| Area | Commands |
|---|---|
| [Elements](commands.md#acting-on-elements) | `tap` (`--long`, `--double`), `fill`, `type`, `clear`, `submit`, accessibility `action`s, slider `progress`, `keyboard` |
| [Gestures](commands.md#gestures) | `scroll`, `swipe --finger`, `fling`, `drag`, `pinch`, always on a node, never at coordinates; `scroll` and `fling` take the content direction (`down` reveals what is below), `swipe` the finger's |
| [Apps and permissions](commands.md#apps-and-permissions) | `app launch`, `cold-launch` (with intent extras), `stop`, `clear`, `install`, `grant`, `open-link`, app languages; the runtime-permission dialog |
| [System UI and display](commands.md#keys-system-panels-and-the-display) | `key back`, `volume-up`, `media-play-pause`, … (every Android key name; `key --list`); the notification shade and quick settings; `rotate`; screen on, off and unlock |
| [Device conditions](commands.md#device-conditions-and-location) | animations, dark mode, font scale, density, airplane mode, Wi-Fi, mobile data, languages, accessibility display settings, a mock location |
| [Notifications and toasts](commands.md#notifications-toasts-and-the-clipboard) | list, await, open (or press an action button) and dismiss notifications; await toasts; the clipboard |
| [Files](commands.md#files-the-gallery-and-audio) | `push` and `pull` files, add photos and videos to the gallery |

Temporary rotation, conditions, location and files pushed through their corresponding commands
are restored/removed on detach or release. App lifecycle changes and private app data are **not**
rolled back. Stop media recording explicitly before releasing its device. Named step archives
remain available after release.
