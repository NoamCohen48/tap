# Design records

Internal history and reasons, not the source of truth: where a file and the code differ, the code
wins. Add a line here with each new file. Public documentation is in `docs/`.

Delete a record once it only repeats git history: a finished todo, progress log, dated validation run,
mock or superseded decision. Move what is still open to `framework-gaps.md` first.

## Start here

- `project-architecture.md` — how the parts fit together.
- `daemon-architecture.md` — names and roles of daemon, clients and driver.
- `server-api.md` — the daemon contract (`tap.v1`). Update with any proto change.
- `protocol-contract.md` — the implemented device wire contract. Update with any protocol change.
- `framework-gaps.md` — what is missing, ranked, and the limits that stay.
- `competitor-comparison.md` — Tap next to 11 other tools, and what they do that Tap leaves out by decision.
- `feature-todo.md` — ideas for later; not approved work.
- `product-ideas.md` — suggested new clients and what could come next for `tap-test`; not approved work.
- `run-comparison.md` — proposal: compare a failed test run with the last one that passed. Not built.
- `app-rules.md` — proposal: rules that must always hold, which Tap tries to break by exploring. Not built.
- `code-review-status.md` — what is left of the full code review, and the decisions taken on it.
- `upstream-reference-audit.md` — what to adopt, adapt or not copy from other tools, with pinned commits.
- `release-engineering.md` — one version for everything, CI jobs, releases.

## Daemon and sessions

- `daemon-startup.md` — why only `tap start` starts the server, and how readiness is known.
- `pool-and-leases.md` — the server leases nothing; the per-serial journal lock gives exclusive use.
- `fast-attach.md` — cheaper attach and detach, including instrumentation reuse.
- `coroutines.md` — the move to coroutines and grpc-kotlin, with its verification.
- `multi-language-bindings.md` — why there is a server, and the Python binding.
- `cli-parsing.md` — the administration CLI without a parser library.

## Device and app

- `app-and-screen.md` — attached devices name no app; selectors have no scope; covered touch points
  are refused (`OBSCURED`).
- `web-views.md` — web pages through accessibility: what Chromium reports, what Tap corrects, and the limits.
- `device-actions.md` — rotation, screen, app lifecycle, permissions, gestures, and the backlog.
- `system-controls.md` — typed Android inspection, controls and intents.
- `shell-commands.md` — `device.shell`: how a command is ended, what is recorded.
- `device-capabilities.md` — which operations a device supports.
- `tap-outside-panel.md` — `tap_outside_panel`: one tap outside a dialog, menu or sheet.
- `bounded-scanning.md` — collecting items across a scrolling list.
- `presence-input-and-screen-power.md` — proposed: clearer presence, input and screen-power guarantees.
- `device-data.md` — contacts, calendar, call log and text messages for apps to read, and what was left out.
- `app-data.md` — private data of debuggable apps through `run-as`.
- `app-deaths.md` — crashes and ANRs as results.
- `performance-capture.md` — launch timing, system traces and heap capture.
- `ask-tap-design.md` — how the Android voice assistant looks and behaves, with the three designs it was chosen from.
- `ask-tap-ideas.md` — what could make Ask Tap better, in the suggested order; not approved work.

## Evidence, history and media

- `history-and-logging-policy.md` — durable logs, retention, protected ranges. Current decision.
- `history-debugging-gaps.md` — what evidence history still misses.
- `step-evidence.md` — the screen kept around inputs and failures.
- `app-logs.md` — the streamed device log with action lines and redaction.
- `run-records.md` — reports owned by the test runner.
- `screen-streaming.md`, `shared-video.md` — showing a device live, and the shared scrcpy capture.
- `audio-recording.md` — recording device audio and video.
- `audio-listening.md` — live device audio (`ListenAudio`).
- `microphone-injection.md` — audio into the device microphone.

## Clients

- `agent-surface.md` — `tap-agent`: snapshots with refs, event log, CLI and MCP.
- `agent-api-coverage.md` — what the agent covers and leaves out.
- `recorder.md`, `studio-workflows.md`, `studio-todo.md` — Tap Studio: design, approved scope, what is
  left.
- `test-watcher.md` — `tap-watcher`. Its main job is investigating one device; the view of many
  devices is secondary, and the current step must stay readable.
- `test-watcher-wall.md` — `tap-watcher` with many devices, and the pictures before and after each
  action.
- `app-explorer-redesign.md` — `tap-explorer`: the daemon draws a map of an app's screens from any
  session; design, plan and measurements.
- `learn-app-maps.md` — every session of a switched-on app adds what it saw to the app's saved map: how it
  captures, thins, stops at the limits and protects privacy.
- `app-map-states.md` — what a screen of the map can show (errors, messages, changed controls): the rule,
  what counts as data, measurements.
