# Tap Explorer (experimental)

A map of an app's screens in the browser, drawn from the sessions the Tap server kept or from a saved
map, and a crawler that walks through an app on an emulator. A thin client of the daemon: the page calls
only `HistoryService.ReadHistory`, `AppMapService` and `EvidenceService.GetEvidence`, the crawler uses
`tap-e2e`. The daemon decides what is one screen; this package only draws and presses. Usage: `docs/explorer/`.

```sh
# From the repository root; clients never start the daemon.
uv venv .venv
uv pip install --python .venv/bin/python -e clients/python -e 'clients/explorer[dev]'
(cd clients/explorer/web && bun install && bun run build)
.venv/bin/tap-explorer open
```

The server binds loopback, guards Host/Origin and uses a per-launch HttpOnly cookie; the daemon
token stays in the back end.

Layout:

- `proto/explorer.proto`: `tap.explorer.v1`, the page's contract. Maps are `tap.v1.AppMap` as the
  daemon returns them; pictures are at `/pictures/<evidence id>` and `/maps/<name>/pictures/<evidence id>`.
- `tap_explorer/service.py`: the relayed calls, and sessions found in the newest history.
- `tap_explorer/server.py`: login, guard, pictures, exported maps and the built page.
- `tap_explorer/cli.py`: `open`, `run`, `compare`, and the commands on saved maps; `compare.py`: a
  comparison as text and as JSON.
- `tap_explorer/crawler/`: `run.py` one crawl from attach to saved map; `loop.py` what to try next and how
  to get there (knows no device: `Phone` is a protocol); `phone.py` the emulator; `controls.py` what is
  on the screen and what is held; `words.py` the harmful words; `rules.py` the owner's file.
- `web/src/graph.ts`: from a map to cards, columns and edges (dialogs fold into their screen);
  `filter.ts`: which part of it is shown; `touches.ts`: tap heat;
  `compare.ts`, `CompareBar.tsx`: two sides and what differs;
  `Learn.tsx`: which apps are learned, and the switch (the learning itself is the daemon's);
  `route.ts`: arrows that pass between the cards; `MapView.tsx`, `Panel.tsx`, `App.tsx`: the page.

Regenerate bindings with `.venv/bin/python clients/explorer/scripts/gen_protos.py` after contract
edits. Checks: `pytest clients/explorer/tests` (with an emulator in
`TAP_SERIALS` and a running server also the crawl of the fixture's `ShopActivity` and a comparison of its two editions), and `bun run test` / `bun run build` in
`clients/explorer/web`. Design: `.docs/app-explorer-redesign.md`.
