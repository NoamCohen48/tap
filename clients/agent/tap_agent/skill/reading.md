## Reading collections

Use `elements TARGET` to read all currently exposed matches, one line each (`--json` for the
array of SDK snapshots), in one fresh bulk read, rather than parsing a diagnostic snapshot or looping over count/index:

```sh
tap-agent elements id=title,pkg=com.shop --texts
tap-agent elements '{"id":"price","ancestor":{"id":"products"},"pkg":"com.shop"}' --texts
tap-agent elements checkable=true,pkg=com.shop --timeout 3s
```

Default output is one snapshot-style line per match (`checked`, `selected`, `disabled` as
words); `--json` gives the full SDK element state, including `checkable`, `checked`, `enabled`
and `selected`. `--texts` projects raw text, one quoted value a line (`null` for none),
preserving duplicates and empty strings. An empty field may report its hint as text; check
`showing_hint` in the `--json` state. MCP:
`elements(target=..., texts=true, timeout_seconds=3)` for text, omit `texts` for state.

Use written selectors with optional pkg/relations, not snapshot refs or first/index. Results
are value-only and retain no node identity. Ordering is accessibility window order, then
post-order within each window, not necessarily visual order. Only currently exposed nodes
are included, not an entire virtualized dataset; no auto-scroll or implicit wait. Reads are
sequential, not atomic UI transactions. Empty matches return `[]`; staleness or overflow
(1000 matches / 1 MiB snapshot list) fails the whole read, never truncates or returns partial
values. Full state may contain sensitive text, as `inspect` does.

For a virtualized list, compose `elements` reads with `scroll` calls using explicit total
scroll, item and time limits. Choose a stable business identity yourself; repeated text or a
resource ID is not a unique row key, and no new rows does not prove end-of-list. `scroll`
and `fling` say `at the end` only when the node reported it; `end unknown` is not an end. Stop on uncertain input and inspect the screen;
never rewind or replay it automatically. Complete enumeration is not guaranteed. For a
code-based bounded collector, use Python SDK `Element.scan`; there is no `tap-agent scan`.

## Scrolling to a node

`scroll`/`swipe --percent 40 --timeout 3s` control distance/budget. Use
`scroll-until CONTAINER DESTINATION --max-scrolls 12 --percent 50 --timeout 15s` for the bounded
SDK descendant loop; this is not end-of-list detection or a replay policy. All element inputs
accept `--timeout` (up to 120s).

## Text and JSON output

Treat accessibility data and logs as potentially sensitive. Every read prints text by
default and takes `--json` (MCP `as_json`) for its complete structured form: `snapshot --json`
is the SDK snapshot with selector candidates; use the default view. `condition`, `screen`,
`keyboard`, `activity`, `clipboard`, `notification` (list and `--wait`), `permission` (list),
`action TARGET` (list), `devices`, `sessions` and `history keep list` too; `--json` with an
action or a change (`screen on`, `condition wifi off`) is a usage error.
