# Drag by a distance

Status: proposed, not implemented. Every design question has a recommended answer below; the
owner has not approved them yet. Checked against `main` at `f05e8317` (2026-12-25).

## Why

`drag_to` / `dragTo` needs a destination element, so nothing can be dropped into empty space: a
card on a free-form board, a map pin, a crop handle. `drag_by` keeps the source a selector and
moves the finger a distance from its visible centre. There is still no way to name a point on the
screen, which `app-and-screen.md` excludes.

```python
card.drag_by(right_percent=25, down_percent=10)
card.drag_by(right_percent=-25)            # left
card.drag_by(right_dp=100, down_dp=-40)    # right and up
```

```kotlin
card.dragBy(rightPercent = 25, downPercent = 10)
card.dragBy(rightDp = 100, downDp = -40)
```

25 means 25 % of the display's width, not a point 25 % across it. The card's own size does not
matter: moving a small icon across a board should not be counted in icon widths.

## How drags work today

- `Drag` carries two selectors. Both resolve to exactly one node before input. The finger presses
  the source's centre for 1.5 × the long-press timeout, moves at 2 500 dp/s (0.3 to 2 s), holds
  300 ms and lifts. `drag_by` uses the same stroke.
- Only the source's touch point is checked for a cover (`OBSCURED`). The destination of `drag_to`
  is **not** checked: whatever is on top there gets the drop.
- The finger always goes to the default display. `t3/secondary-display-gestures` (not on `main`
  yet) sends it to the source's display, refuses a drag between two displays, and reads the
  density per display. `drag_by` is to be built on top of it.

## Other tools

At the commits pinned in `upstream-reference-audit.md`:

| Tool | Drag without a target element |
|---|---|
| Appium UiAutomator2 | From an element to an absolute pixel point |
| uiautomator2 | `drag_to(x, y)` on an element: an absolute point, values below 1 are a share of the screen |
| Maestro | A swipe between two points in whole percentages of the full display (`getRealMetrics`) |
| agent-device | `gesture pan x y dx dy`: a pixel distance from an absolute point; `gesture drag` takes two elements |

None has an element source with a distance in screen or density units. What is worth taking:
whole percentages of the full display (Maestro), and refusing an impossible path before input instead of
shortening it (agent-device's planner for transforms).

## Decisions (recommended)

### Percentages are of the full display

The denominator is the whole display the source is on, as rotated now, system bars and cutouts
included. That is the `width` and `height` of the hierarchy dump and the space all bounds are in,
so a test can check the arithmetic. A usable area would change with the navigation mode, the
keyboard and split screen, and the same call would move a different distance.

### One method, whole numbers, one unit per call

- Python: `drag_by(*, right_percent=0, down_percent=0, right_dp=0, down_dp=0, timeout=None)`.
- Kotlin: `dragBy(rightPercent: Int = 0, downPercent: Int = 0, rightDp: Int = 0, downDp: Int = 0,
  timeout: Duration? = null)`. The guide always names the arguments, since Kotlin would also
  accept `dragBy(25, 10)`.
- Negative means left or up. An omitted axis does not move.
- Percentages and dp in one call, or no distance at all, is `ValueError` /
  `IllegalArgumentException` before anything is sent.
- Rejected: distance types such as `ScreenPercent(25, 10)`. They make mixing impossible, but add
  an import and a second style to an API whose gestures all take plain numbers.
- Rejected: raw pixels (tied to one screen), named distances such as `short` (hide the movement),
  and shares of the source's size (awkward for small sources).

Whole numbers match every other `percent` in Tap. 1 % of a phone's width is about 4 dp, and dp
covers anything finer.

### Rounding and limits

- Each axis is converted separately and rounded to the nearest pixel, halves away from zero, so
  left and right are symmetric. `pixels = dp × densityDpi / 160`.
- Percentages are -100..100 and dp is -10 000..10 000, else `INVALID_REQUEST`. The real limit is
  the display's edge; these only stop nonsense and overflow.
- With whole numbers a distance other than zero never rounds to zero pixels on a real display, so
  that case needs no rule.
- The density is read when the command runs. The gesture code on `main` keeps the density from
  driver start, which is wrong after `set_density`: harmless for speed, not for distance. The
  per-display lookup of the secondary-display branch also caches the default display's density, so
  this needs its own read.

### Destination: must be on the display, nothing more

- Source missing, ambiguous or covered: `NOT_FOUND`, `AMBIGUOUS`, `OBSCURED`, as for `drag_to`.
- Destination outside the display: `NOT_INTERACTABLE` with a new detail `DESTINATION_OFF_SCREEN`,
  before any input. Never shortened to the edge. The message gives the start, the destination and
  the display size in pixels. `NOT_INTERACTABLE` promises that nothing was sent;
  `ACTION_REJECTED` / `OUT_OF_RANGE` would not.
- Destination covered by another window or control: allowed, and documented. No element is named
  there, so there is nothing to compare the cover with. Dropping on another window is a real case
  (split screen, a floating remove area), and `drag_to` does not check its destination either.
- System bars and screen edges: allowed. Android's edge gestures start where the finger goes
  down, not where it lifts.
- Success means the input was sent, not that the app accepted the drop. The test checks that.

### Protocol: one `Drag`, three kinds of destination

```proto
message Drag {
  Selector selector = 1;
  oneof destination { // required
    Selector target = 2;         // its visible centre
    DragDistance by_percent = 3; // of the display's width and height, -100..100
    DragDistance by_dp = 4;      // -10000..10000
  }
}
// From `selector`'s visible centre.
message DragDistance {
  int32 right = 1; // negative = left
  int32 down = 2;  // negative = up
}
```

It is the same gesture, so it stays one operation with one driver path and `CAPABILITY_DRAG`. The
`oneof` makes mixed units, or a target and a distance together, impossible on the wire. The driver
converts the distance, so every client gets the same rounding and checks. `target` keeps its number,
but moving it into a `oneof` may count as breaking for `buf`; if so, `BREAKING_BASELINE` moves with
it. A separate `DragBy` operation was rejected: it would repeat the gesture, its validation and its
handling in every client.

### `tap-agent`: directions with a unit

```
tap-agent drag id=card --right 25% --down 10%
tap-agent drag id=card --left 100dp
```

- Same `drag` verb and MCP tool: give either a destination or `left` / `right` / `up` / `down`,
  never both. No extra tool for an agent to choose between.
- The unit is required (`25%`, `100dp`). A bare number is a usage error that names both forms, so
  it cannot be taken for a pixel or a coordinate.
- Values are positive. A negative one (`--down -40dp`) would be read as another option by the
  argument parser.

### Tap Studio: "Drag by…"

A button next to "Drag to…" opens a small form: a unit (% of screen or dp) and a distance right
and down. It records one `dragBy` step, which can be edited, replayed and exported like the
others. Choosing the spot by clicking an empty place on the screen, turned into percentages, is
left for later: it looks like recording a coordinate.

## Implementation

One commit, worked in this order, after the secondary-display change is on `main`:

1. Proto, validation, wire golden bytes, event redaction, generated stubs.
2. Driver: a pure function for distance → destination, then `GestureCommands.drag` for all three
   destinations.
3. Python and Kotlin SDKs, `tap-agent` (CLI, MCP, steps, routines, reference), Studio (form,
   describe, edit, replay, export), and the command text in the watcher and Tap test.
4. Fixture: a card on an empty board that shows where it was dropped.
5. Guide pages, `protocol-contract.md`, `server-api.md`, changelog; remove the row in
   `framework-gaps.md` and update `competitor-comparison.md`.

Unit tests: conversion on both axes, negatives, rounding, landscape, density; mixed, empty and out
of range distances; destination just inside and just outside each edge; no input after any
refusal; `drag_to` unchanged. Device tests, only when asked for: drop on the empty board and read
back the position, in both rotations and after `set_density`, and an off-screen destination that
leaves the card untouched.
