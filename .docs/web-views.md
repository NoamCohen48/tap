# Web pages in a WebView

Tap reads a page through accessibility only, like the rest of the screen. Users' view: `docs/guide/web-views.md`.
Proof: `clients/python/tests/test_web.py` on `WebActivity` (its pages are in `fixture-app/src/main/assets/web`).
Run on API 35 with WebView 128; no other version has run. The Chromium facts below are from its source at 128.0.6613.88.

## What Chromium reports

- **Scrolled out of a box.** An element clipped by a scrolling ancestor is "visible to the user", with the bounds it would
  have unclipped, and carries the extra `AccessibilityNodeInfo.offscreen`. Tap trusted the first part: `tap(Boxed 10)`
  pressed "Row 6", and `scroll_until` stopped without scrolling. `WebNodes` now makes such a node no match, on both selector plans and
  in the hierarchy dump, so a snapshot offers no ref for it. An element outside the page's viewport is simply not visible.
  The extra is in the sources of 101, 113 and 128 and not in 83, where the old behaviour stays.
  Cost: one node refresh per match, on native screens too (19 matches: `count` went from about 10 to 18 ms).
- **No drawing order and never important for accessibility.** `TouchReachability` therefore sees no cover inside a page, and a
  tap presses what is on top. Falling back to document order was rejected: a bar fixed to the top is usually first in the
  document and drawn last, so every tap on it over scrolled content would be refused. A wrong refusal of a common, correct
  tap is worse than a limit that is written down. Both cases are tests.
- **Checkbox and radio state only for screen readers.** `kCheckedState` is serialized only under `AXMode::kScreenReader`.
  Chromium turns that on for a listed accessibility service that asks for selection, scroll or announcement events, and
  `UiAutomation` is not listed. The same holds in the sources of 113, 120, 132, 137, 140, 143 and `main` (2027-01-02).
  Installing an accessibility service for this was not tried: it would change the device and how every app behaves.
- **Passwords** follow the system setting `show_password`: in clear text while it is on. The node says it is a password, which is
  what step evidence masks by.

## Telling web from native

`web` on `ElementSnapshot` and `ScreenNode` is whether Chromium's `AccessibilityNodeInfo.chromeRole` extra is there. Every node of a page
has it, the page's root included; the `WebView` around it, and every native view seen, does not. It is a fact about the node and not a selector
property: a test should not choose an element by how the app drew it. `is_checked()` still answers `False` for a web checkbox.

## Not built: the page itself

CSS selectors, attributes, the address, JavaScript, element state and a real hit test (`elementFromPoint`) need Chromium's
DevTools protocol, over the app's `webview_devtools_remote_<pid>` socket. Only an app that allows WebView debugging has
one. Hardest part: turning page coordinates into a touch on the screen without the page moving in between. It departs
from the accessibility-only decision, so it needs approval and its own design first.
