---
name: tap-android
description: Drive an Android device or emulator to explore an app, reproduce a bug or check a UI change, using the tap-agent CLI over a running Tap daemon. Use when asked to look at, click through or verify something in an Android app on a connected device.
---

# Driving Android with tap-agent

`tap-agent` runs one step per call against the Tap daemon, which must already be running
(`tap start`; exit code 3 means it is not). The session (the devices you attached) stays
in the daemon between calls and ends after 15 idle minutes or on `release`.

## Flow

```sh
tap-agent devices                                   # serials and whether they are free
tap-agent attach emulator-5554                      # also lists the project's saved routines
tap-agent app cold-launch com.example.app            # force-stop, then start the app
tap-agent snapshot                                  # read the screen
tap-agent tap @e12                                  # act; prints what changed on the screen
tap-agent do 'fill id=email me@example.com' 'fill id=name "Ada L"' 'tap id=next'   # steps you already know
tap-agent wait text=Welcome                         # only for something slow, such as the network
tap-agent release                                   # when done: frees the device
```

No device listed? `tap-agent skill devices` says how to start an emulator.

## Reading the screen

`snapshot` prints one line per node, grouped by window:

```
# com.example.app
@e3  [Button]  "Log in"  id=login_button  accepts=tap
@e5  [EditText]  hint="Email"  id=email  focused  accepts=tap,edit
@e9  [TextView]  "Welcome"
```

`accepts=` lists what the node itself takes, from its own accessibility facts, each word a
command: `tap` (checkboxes and switches too), `long-tap` (`tap --long`), `edit` (`fill`,
`type`), `scroll`, and `actions` for other accessibility actions (`action @eN` lists them). A line without it accepts no input of its own: act on its row or container instead.

`-i` shows interactive controls plus labeled ancestor `(group)` rows; `--all` adds layout
containers. Indentation preserves displayed ancestry. A container's `context="…"` borrows
passive descendant labels: it is descriptive, NOT the container's text or a selector. Tap the
container's @ref, not a text selector inferred from context. `(by index)` means position-based
(fragile); `(no selector)` means the ref cannot be targeted.

Window headers include a one-based `window N` ordinal (not a persistent ID). Narrow snapshots
with `--package PACKAGE` (window-root package) or `--window N`; MCP uses `package`, `window`.
A keyboard window is one header line (`· keyboard (24 nodes, collapsed)`) unless
`--keyboard show` (MCP `keyboard="show"`) or `--window N` asks for its keys; it means the keyboard
is up and covers the screen's bottom; `--keyboard omit` drops even the header. The status and
navigation bars are one header line each too (`· status bar (6 nodes, collapsed)`;
`--system-bars show|omit`, MCP `system_bars`) and never appear in an action's diff. The notification shade, quick
settings, the volume panel and system dialogs ("isn't responding") always show in full.
Suppression uses the window kind the server reports, never package guesses; Settings and
permission dialogs remain application windows. Unknown kinds remain visible. Filters affect presentation only,
not refs, and cannot be combined with `--json`. Settle/action diffs also show context.

## Targets

- A ref from the latest snapshot: `@e3`. A ref keeps naming the same node while it stays on
  screen; once the node is gone the ref fails with "not on the screen any more".
- Or a selector, key=value terms joined by commas, all of which must match: `id=login_button`
  (that id in any package; `id=com.example.app:id/login_button` names the package),
  `text=Log in`, `text~=Log` (contains), `desc=Close`, `desc~=…`, `hint=Email`, `class=Button`,
  `pkg=com.android.permissioncontroller` (only that app's nodes), `index=1` (the second of
  several matches). Write `\,` for a comma inside a value. Without `pkg` a selector searches
  the whole screen, other apps' windows included; add `pkg=` when another window has a match too.

Also supported: boolean flags (`enabled=true`, `checked=false`, `focused=true`, checkable,
clickable, focusable, long_clickable, scrollable, selected, editable), and `text:starts_with=Order` /
`text:regex=Order \\d+` (modes exact/contains/starts_with/ends_with/regex on text/desc/hint/class/pkg).
Matching is case-sensitive; `text:ignore_case=Sign in` / `text:contains:ignore_case=order` (text,
desc, hint; JSON `{"value":…,"mode":…,"ignore_case":true}`) match any case, e.g. an all-caps button.
Nested JSON selector strings support all/any groups and parent/ancestor/child/descendant predicates,
e.g. `'{"text":"Save","enabled":true,"ancestor":{"id":"dialog"}}'`. Only the outer selector may
pick index or first. Bounded at 64 KiB / 32 levels / 256 nodes; no XPath.

`inspect TARGET` reads one node's state: its snapshot line, then package, bounds, state words,
the actions it offers and its range (`--json`: the full SDK element state; may include
sensitive text). `exists` (`yes` / `no`) and `count` read immediate matches. A screen behind a dialog or sheet still
`exists`: `exists --reachable` and `wait TARGET --state reachable` also require that nothing covers the node. `wait TARGET --state enabled|disabled|checked|unchecked|focused`
waits on state, `--state text|text-contains --value TEXT` on text, `--state count --value N` on count,
and `--until enabled=true,text=Pay` (target grammar, no ref/index/pkg) until the node satisfies all parts at once.
All command/wait budgets are 1ms..120s; MCP `settle` takes
`timeout_seconds`. Do not treat a successful input as proof its expected result appeared.

Every action needs exactly one matching node; with none or several it fails before touching
the device, and says so.

## Acting

`tap`, `tap --long`, `tap --double`, `tap <target> --count 3 [--interval 100ms]`,
`tap <target> --duration 2500ms [--timeout 5s]` (physical hold; implies long press),
`tap <target> --outside-panel` (a touch outside the dialog, menu, drawer or sheet that holds the
target, such as its title, to test that an outside touch closes it; `--allow-reach-below` lets it
land on the screen under a panel that passes touches through), `fill <target> <text>` (replaces the text), `type [target] <text>`
(key events into the focused field; add `--sensitive` to either for a password or token, which keeps it out of the log and export), `clear`, `scroll <target> up|down|left|right` (`down`
reveals content below: the finger moves up), `swipe <target> --finger up|down|left|right` (the
finger's direction, so `--finger up` scrolls down), `fling <target> <direction>` (as `scroll`,
fast; returns once the node stops reporting movement, at most 5 s). Each prints both, e.g. `scrolled down (finger up)`;
`scroll` and `fling` add `more to scroll`, `at the end` or `end unknown` (the app did not report enough), `drag <target> <destination>` (long-press, move
onto the destination node, drop), `pinch <target> open|close [--percent 80]`,
`key NAME` (any Android key name: `back`, `home`, `recents`, `enter`, `volume-up`,
`media-play-pause`, … `key --list` prints all; `0` .. `9` are the digit keys and `code:N` a raw key code; what a key does is up
to the device and app; as for `tap`, `--long` long-presses, `--duration 2s` holds with key repeats,
`--count N [--interval 300ms]` presses again),
`panel notifications|quick-settings` (the status bar's panels: their nodes are in
`pkg=com.android.systemui`; `key back` closes them, twice from quick settings on newer
Android), and
`app launch|cold-launch|foreground|background|open-link|stop|clear|install|uninstall|grant|revoke|granted|running|locale|launch-times <package> [activity|URI|APK|PERMISSION|TAGS]`
(`foreground` returns to the app as it was left; `app open-link <package> myapp://x` opens a
deep link in the app, `--any-app` lets Android pick the handler; `--extra KEY[:TYPE]=VALUE`,
repeatable, puts an extra on a launch or cold-launch intent, TYPE string (default), int, long,
float or bool; `launch-times` prints the `Displayed` / `Fully drawn` times Android logged for
the app, oldest first, and with `--timeout` waits that long for a `Fully drawn` line).
A node that another window covers completely is not found; an action on a node it covers
partly fails as not interactable (OBSCURED) instead of tapping whatever is on top. Either way,
close the covering window (often `key back`) first.

Add `--expect toast:TEXT` (or `window:TEXT`) to a step whose result may vanish before a snapshot, such
as a toast: the step fails if it does not appear (`tap-agent skill events`).

An action prints what it changed as soon as the screen can be read: `+` added nodes, `-` removed
ones, or `(new screen)` and all of it when it opened a page, a dialog or a menu. Decide the next
step from that; a `snapshot`, `settle` or screenshot after an action only repeats it. It also says
`(nothing on the screen changed after this input)`, when the page is still loading (then `wait` for
what you need) and when a progress bar appeared. `--no-settle` returns at once, without looking.
`app launch|cold-launch|foreground|open-link`, `rotate` and `screen` wait for the screen to stand
still, at most 3 s. When the screen could not be read after an action, the action still ran: the
output says `! not read (...)` or `! not settled (...)`; take a `snapshot` instead of repeating it.
`settle` waits for the screen to stop changing without acting (up to 10 s, `--timeout` more).

`wait <target>` waits for a node (`--gone`: until it disappears; `--timeout 30s`).
`scroll-until <container> <target>` scrolls a list until the target shows (`tap-agent skill reading`).

## Several steps in one call

When you already know the next two to five steps, run them in one call: a form's fields and its
button, or a path through menus. Each step is a `tap-agent` command line in one argument:

```sh
tap-agent do 'tap text=Apps' 'tap "text=Default apps"' 'tap text~=Browser'
tap-agent do 'fill id=first Ada' 'fill id=last Lovelace' 'tap text=Save'
```

It prints a line per step and the screen it ended on, with refs. A later step's target may still
be coming up (3 s). It stops, exit code 1, at the first step that fails, changes nothing on the
screen, or meets a permission dialog, and says which steps did not run: go on from the screen it
prints and do not repeat the steps that ran. Aim at a screen you have not seen by text or id; a ref
found by its position is refused once something else is in its place. Stop the list where you have
to read the screen to decide, and before anything that cannot be undone.

`tap-agent goal` hands a whole goal to another model (Codex, or Claude with `--harness claude`). Use it only when the
user asks for that; you already decide the steps yourself.

## Crashes and ANRs

Every step ends with any crash or ANR of a watched app (one you launched or targeted) that no
earlier step reported, also when the step itself succeeded; such a step exits 4 (MCP: an error
result) even though its action ran:

```
tapped text=Pay
! com.example.shop crashed (pid 23554): java.lang.IllegalStateException: Out of stock
    at com.example.shop.Cart.pay(Cart.kt:41)
    …
  … 12 more frames; full trace: .tap/agent/deaths/emulator-5554-0001-com.example.shop.txt
  its screen is gone; `app launch com.example.shop` to continue
```

Read the trace file only when the top frames are not enough. A wait running when the app dies
ends at once with `AUT_CRASHED` / `AUT_ANR` (detail `CANCELLED`); the error names the death and
the frames follow it. After an ANR the app may still be stuck: stop it before launching again.
A reported death explains nothing later: the next miss on the dead app is a plain `NOT_FOUND`.

`--expect-death` (MCP `expect_death: true`) on the input, `app`, `rotate` and `screen` steps means the step must
crash the app, for crash reproductions: the death prints as `✓ … (expected)`, the command failing because of it is
no failure, and no death within 10 s is one (exit 1).

To hear of a crash between steps (while you read code, or the app runs on its own), start
`tap-agent deaths --wait` in the background after attaching. It exits 4 with the death's line
when a watched app dies, 0 when the session ends (or after `--timeout 30m`), and never keeps an
idle session alive. It only notifies: the next step still reports the death with its frames. `deaths` lists every death since
attach (`--all` adds unwatched apps, `--trace SEQ` prints one full trace, `--json`).

## More

Run `tap-agent skill TOPIC` when a task needs one of these; `tap-agent <command> --help` lists a
command's options. A failed command or wait prints an evidence id: `tap-agent evidence ID` shows
the screen as it was then.

| Topic | Read it for |
|---|---|
| `reading` | every match of a selector at once, long lists and `scroll-until`, `--json` output |
| `device` | rotation, settings, location, keyboard, clipboard, notifications, toasts, permission dialogs, files, whether an app is installed, running or visible, app data, Android system state |
| `events` | `--expect` / `--events` on a step, `watch` for toasts and windows |
| `routines` | save a task you worked out and replay it |
| `evidence` | screenshots, `capture`, video, audio and the microphone |
| `performance` | frame timings, traces, CPU profiles, heap dumps and leaks |
| `history` | what happened earlier, device logs, redaction, outcomes |
| `maps` | a saved map of the app's screens: how to get to one |
| `devices` | several devices or sessions, starting an emulator, quarantined devices |
| `scripts` | `run` a Python script, `capabilities` of a device |
