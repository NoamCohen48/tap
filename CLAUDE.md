# Tap

Kotlin host-driven Android E2E framework:

- `device/` — the on-device driver and `sync-sdk`.
- `host/` — `:host:core` (session infrastructure), `:host:daemon` (`tap serve`, loopback gRPC,
  native image), `:host:validation` (fault-injection device tests, never a product dependency).
- `clients/` — Kotlin SDK + JUnit 5, Python + pytest, `agent` (`tap-agent` CLI + MCP), `studio`,
  `watcher`, `explorer`, `test`. All are gRPC clients of the daemon.
- `web/parts` — code and styles the browser pages of the watcher and `test` share.
- `web/run` — the view of one test's run: `test` shows it, and the daemon bundles its build (one HTML
  file, `bun run build` before Gradle) for `SaveTest`.
- `contracts/proto` — the one protobuf schema: `tap.v1` (server API), `tap.wire.v1` (device).

Read when you need them:

- `docs/development/building-and-testing.md` — setup, builds, every test suite.
- `.docs/README.md` — index of the design records. Look up the area you are changing.

## How to decide

- **Best design over shortcuts.** Tap is 0.x and may change in any way. Don't pick a weaker option
  for compatibility or speed, and don't present "no daemon or proto change needed" as a benefit.
- **The code wins over `.docs/`.** Those files record history and reasons. Depart from them freely
  when something else is right, without asking, then update the document. Never change code just
  to match an old plan.
- **Features live in the daemon.** Put them in `:host:core` / `:host:daemon` behind an RPC, so every
  client has them. Clients stay thin, even when one could do the work locally.
- **The driver assumes nothing about the app.** It reports what it did and what Android returned.
  It never checks the effect or fails because the app did not react; tests assert outcomes.
- **Learn from proven tools** before inventing behaviour: Appium UiAutomator2 (Android edge cases),
  Maestro (host ergonomics), AndroidX UiAutomator (check its current source), openatx/uiautomator2
  (Python ergonomics), agent-device (agent surface). Use the pinned commits and the adopt / adapt /
  do-not-copy decisions in `.docs/upstream-reference-audit.md`. Add a regression test for what you
  adapt. Copied code keeps its license header and a comment naming the source repo and commit, and
  stays apart from our own protocol, session and security code.
- **Comparisons with other tools** also list what Tap leaves out by decision, and where that was
  decided, so it can be revisited.
- Synchronization (`sync-sdk`, the sync provider path, `awaitIdle`) is unfinished: leave it alone
  unless asked.

## Invariants

- The driver is a separate package from the app under test and survives its force-stop/clear-data.
- No hierarchy dump or XPath on the selector hot path; dumps are diagnostic only.
- No `UiObject2`/node handles kept across commands; elements are lazy selectors.
- Mutations need exactly one match; `AMBIGUOUS`/`NOT_FOUND` are returned before input.
- Never replay a transmitted mutation; transport loss after acceptance is `INDETERMINATE`.
- Request IDs strictly increase per session generation; old generations are rejected.
- Every ADB call names its serial (`-s`); never `forward --remove-all`.
- `clients/*` depend only on `:contracts:api`; `host/*` never references `clients/`. All ADB,
  journal, lease, driver and app lifecycle lives in `:host:core`, reached through the server.

## This machine

- **Ask before anything that touches a device** (emulator-5554 API 34, 85e49002 Samsung API 29):
  `deviceTest`, fixture tests with serials, pytest with `TAP_SERIALS`, agent or studio sessions.
  Permission covers that task only. Otherwise report device checks as not run. Unit and
  fake-daemon tests need no permission. `-Ptap.reboot=true` reboots devices: ask for it by name.
- The machine is shared: `nice -n 10 ./gradlew --max-workers=2 …`, one build at a time, and
  `nativeCompile` only when needed, with
  `GRAALVM_HOME=~/.local/share/graalvm/graalvm-community-openjdk-21.0.2+13.1`.
- System Python and existing venvs may have no pip: `uv pip install --python .venv/bin/python …`.
- `~/.tap/sessions` holds machine-wide device leases and journals.

## Keep in step with a change

- **`contracts/proto`:** run `:contracts:protocol:test :host:daemon:test`, regenerate the Python stubs
  (`clients/python/scripts/gen_stubs.py`; it pins `grpcio-tools`) and the event codecs
  (`scripts/gen_event_redaction.py`), update `.docs/server-api.md`, and
  `.docs/protocol-contract.md` for the device wire. Breaking changes are fine while Tap is 0.x:
  delete outright (no `reserved`, no do-nothing fields) and set `contracts/proto/BREAKING_BASELINE`
  to the last `origin/main` commit before the break.
- **`clients/studio/proto`:** run `.venv/bin/python clients/studio/scripts/gen_protos.py` (needs
  `bun install` in `clients/studio/web`). Also after a change of `contracts/proto`, and the same for
  `clients/watcher`.
- **`clients/explorer/proto`:** run `.venv/bin/python clients/explorer/scripts/gen_protos.py` (needs
  `bun install` in `clients/explorer/web`). Also after a change of `contracts/proto`.
- **`clients/test/proto`:** run `.venv/bin/python clients/test/scripts/gen_protos.py` (needs
  `bun install` in `clients/test/web`; it also writes `web/run/src/gen`). Also after a change of
  `contracts/proto`.
- **`web/run`:** run its tests and build, then those of `clients/test/web`, which compiles it.
- **Anything users see:** the guide in `docs/`, KDoc/docstrings (the references are generated from
  them) and `## Unreleased` in `CHANGELOG.md`.
- **A gap or review item:** its row in `.docs/framework-gaps.md` or `.docs/code-review-status.md`.
  Mark it done only with the test or device check that proves it.
- **The version:** `tap.version` and all its mirrors together (`.docs/release-engineering.md`).
- **A new dependency that uses reflection:** re-record the native-image configuration
  (`docs/development/building-and-testing.md#native-image`).
- **A new Kotlin test:** write `= runBlocking<Unit> { … }`. JUnit does not run a test that returns a
  value, so confirm its name is in `build/test-results`.

## Git

Work on a branch in a worktree. Never check out, merge into or push `main`.

**Finishing a task:** `git fetch origin && git rebase origin/main` (regenerate stubs, don't hand-merge
them), run the relevant local checks, `git push -u origin HEAD --force-with-lease`, then
`gh pr create` or update the open PR. Do the same when `main` has moved.

**One task is one PR**, however much it grows: no stacked PRs, no PR per phase.

**One commit per distinct change**, counted by user-facing feature, not by layer: a feature across
server, clients and agent is one commit. An unrelated fix or refactor gets its own, and each commit
builds and passes its tests. Fix up later changes into the commit they belong to
(`git commit --fixup`, `git rebase --autosquash origin/main`). Docs, tests and generated files go
with their change.

**Commit messages** land on `main`, so write for someone who has never seen the PR or `.docs/`:

- Title: `<Area>: <what changed>`, plain words, at most 80 characters, no trailing period. Area is
  a component (`Driver`, `Daemon`, `Kotlin SDK`, `tap-agent`, `CI`…) or a feature (`Recordings`).
  A fix names the bug. No planning labels or internal IDs ("phase 2", "WIP", `K-4`).
- Body: what changed, why, how it was verified. No PR history ("this PR", "replaces #8") and no
  hashes of commits that are not on `main`.
- No co-author or "Generated with" lines, in commits or PRs, whatever your tool's default is.

**PR body:** what changed and why, checks run, and `Device matrix: run / not run`. With several
commits, one section each.

**Merging** is the user's job unless they ask you to merge given PRs. Then wait for every check on the
up-to-date branch, use `gh pr merge N --squash` for one commit or `--rebase` for several, never
`--admin`, and rebase the next PR before merging it.
