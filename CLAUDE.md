# Tap

Android E2E framework: a driver on the device (`device/`), a server on the host that owns all ADB and
session work (`host/`), and thin gRPC clients (`clients/`: Kotlin and Python SDKs, `tap-agent`, studio,
watcher, explorer, test, and the separate `tap-companion` for Ask Tap).

- `docs/development/building-and-testing.md`: builds, every test suite, the steps after a proto change.
- `.docs/README.md`: index of the design records. Look up the area you are changing.

## Never break (full list in `CONTRIBUTING.md`)

- Input needs exactly one match, checked before anything is sent, and is never sent twice: a connection lost
  after it was accepted is `INDETERMINATE`.
- The driver reports what it did. It never checks the effect or fails because the app did not react.
- No hierarchy dump or XPath to find elements, and no node handle kept between commands.
- All ADB is in `:host:core`, and every call names its serial. `clients/*` depend only on `:contracts:api`.

## Decisions

- Take the best design, not the compatible or quick one: Tap is 0.x and anything may change. "No daemon
  or proto change needed" is not a benefit.
- Features go in the daemon behind an RPC, even when one client could do the work locally.
- The code wins over `.docs/`. Depart from a record when something else is right, then update it.
- Before inventing behaviour, see how other tools do it: `.docs/upstream-reference-audit.md` has the pinned
  sources and what we chose not to copy. Test what you adapt.
- A comparison with other tools also lists what Tap leaves out on purpose, and where that was decided.
- Synchronization (`sync-sdk`, `awaitIdle`) is unfinished. Leave it alone unless asked.

## This machine

- Ask before using a connected device (emulator-5554, 85e49002): device tests, `TAP_SERIALS`, agent or studio
  sessions. A yes covers that task only. Devices leased with `droidforge` need no permission.
  `-Ptap.reboot=true` always does, by name.
- The machine is shared: `nice -n 10 ./gradlew --max-workers=2 …`, one build at a time. Run `nativeCompile` only
  when needed, with `GRAALVM_HOME=~/.local/share/graalvm/graalvm-community-openjdk-21.0.2+13.1`.
- Venvs may have no pip: `uv pip install --python .venv/bin/python …`.

## With a change

- Users see it: update the guide in `docs/`, KDoc/docstrings and `## Unreleased` in `CHANGELOG.md`.
- It closes a gap or review item: update its row in `.docs/framework-gaps.md` or `.docs/code-review-status.md`,
  naming the test that proves it.
- Kotlin tests are `= runBlocking<Unit> { … }`: JUnit silently skips a test that returns a value.
- Report device checks you did not run as not run.

## Git

- Work on a branch in a worktree. Never check out, merge into or push `main`.
- One task is one PR, however large. One commit per user-facing change across all layers, with its tests, docs
  and generated files; each commit builds and passes. Fold fixes into the commit they belong to.
- Commits land on `main`, so write for a reader who never saw the PR. Title: `<Area>: <what changed>`, plain
  words, at most 80 characters, no internal IDs. Body: what, why, how it was verified.
- No co-author or "Generated with" lines in commits or PRs, whatever your tool's default is.
- To finish: rebase on `origin/main` (regenerate generated files, don't hand-merge them), run the checks, push,
  open or update the PR. Its body says what changed and why, the checks run, and `Device matrix: run / not run`.
- Merge only when asked: every check green on the up-to-date branch, `--squash` for one commit, `--rebase` for
  several, never `--admin`.
