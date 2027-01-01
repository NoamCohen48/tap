# Waits

!!! info "Examples are in Python"
    Kotlin has the same waits, named `await` instead of `wait` (`app.await(sel).visible()`,
    `app.awaitSettled()`). [Kotlin + JUnit 5](../sdk/kotlin.md#waits) shows this page's examples
    in Kotlin.

Tap never waits on its own: a test waits where it says so, for a condition it names.

!!! info "There is no implicit wait"
    UiAutomator's own idle wait before each lookup is capped at 1 s by the driver, and Tap
    adds none of its own. [`fast=True`](#faster-steps-fasttrue) leaves that one out too. If a test only passes with a `sleep`, it is telling you which wait
    is missing: usually `app.wait(...).visible()` on the thing you are about to use.

## When a wait returns

A wait for an element does not return in the middle of a transition. Once its condition holds, it
lets window animations end and the controls stand still for a moment, and checks the condition
again, so the element is where it will stay and can be tapped at once. A screen that never stands
still does not fail the wait: after about a second it returns with the condition that holds.

- With animations on, most of the time of a step is the animation itself. Tests that do not check
  animations run faster [with them off](device-conditions.md).
- On Android 10 and lower the driver cannot see window animations. There a wait returns after half a
  second without any change in the accessibility tree (at most one second), which is slower.
- Reads that do not wait, such as `exists()` and `count()`, keep that half-second rule everywhere,
  unless they are [fast](#faster-steps-fasttrue).

## Faster steps: `fast=True`

Before a tap or a read, Android's UiAutomator waits until the screen has been quiet for half a second. On
a screen that is never quiet (a clock, a spinner) it gives up after a second, for each time it looks. `fast=True` leaves
that wait out, on any call that looks at or touches the screen:

```python
app.wait(res("keypad")).visible()          # ordinary: the screen is there, and at rest
for digit in "4711":
    app.element(text(digit)).tap(fast=True)
app.wait(res("code")).text_equals("4711")
```

Median time of one call, on an Android 14 emulator with animations off (with them on it is much the same):

| Call | Ordinary | `fast=True` |
|---|---:|---:|
| `tap()`, one after another | about 600 ms | 101–134 ms |
| `tap()` while the screen keeps changing | 2,450 ms | 98 ms |
| `scroll()` | 923 ms | 233 ms |
| `set_text()` | 512 ms | 32 ms |
| `type_text()` | 110 ms | 127 ms |

Right after a wait for an element, an ordinary tap skips most of that wait too and takes about 0.1 s, so `fast`
gains little there. It helps the inputs that follow one another without a wait.

What else it changes:

- A press of `tap` lasts 16 ms instead of 50, and a `scroll` moves faster and rests shorter before it lets go.
- An input does not wait for the animation it starts. It still waits for window animations that are
  already running, for at most a second.
- A wait ends the first time its condition holds, even if the element is still moving.
- `fling` does not wait for the content to stop, so it cannot say whether an edge was reached.

What stays: an input needs exactly one match, nothing may cover the touch point, and it is never sent twice.

!!! warning "The app gets no time to react to the step before"
    A fast input sees the screen as it is at that moment. If the step before it opens a page, slides in a
    drawer or changes what the same selector means, the input can land on the old screen, or miss what is still
    moving. Wait for something of the new screen first, without `fast`: that also lets it come to rest.
    Use `fast` for several inputs on one screen: a keypad, a form, a list of switches.

It is off by default, and there is no setting that turns it on for a whole test, because which steps can take
it depends on the app.

## Elements

`app.wait(selector, timeout=None)` (and `device.screen.wait(...)`) returns an `ElementWait`.
Each of its methods waits until the condition holds or the timeout elapses, then returns the
`Element` so you can act on it:

```python
app.wait(text("Order placed")).visible()
app.wait(res("pay")).enabled().tap()
app.wait(res("pay")).until(enabled() & text("Pay")).tap()
app.wait(res("spinner"), timeout=30).gone()
```

| Method | Condition |
|---|---|
| `visible()` | at least one match |
| `one()` | exactly one match (what `tap()` and other actions need) |
| `reachable()` | exactly one match, and nothing covers its centre: a tap would land on it ([below](#which-screen-is-on-top)) |
| `gone()` | zero matches |
| `until(condition)` | the one match satisfies `condition` ([below](#which-node-then-what-it-must-become)) |
| `enabled()`, `disabled()` | shortcuts: `until(enabled())`, `until(enabled(False))` |
| `checked()`, `unchecked()`, `focused()` | `until(checked())`, `until(checked(False))`, `until(focused())` |
| `text_equals(s)`, `text_contains(s)` | `until(text(s))`, `until(text(s, CONTAINS))` |
| `count(n)` | exactly `n` exposed matches (0–1000) |

Each wait polls **on the device** in a single round trip. With an older daemon that does not
recognize the count wait, the SDK falls back to host polling for `count(n)` without a stability interval. A miss raises `WaitTimeoutError` with a `reason` and what was seen last:

| Wait | `reason` on timeout | Also carries |
|---|---|---|
| `visible()` | `NO_MATCH` | `match_count` |
| `one()` | `NO_MATCH` or `AMBIGUOUS` | `match_count` |
| `reachable()` | `OBSCURED`, `NO_MATCH` or `AMBIGUOUS` | `OBSCURED`: `last_observation` names what covers the node |
| `gone()` | `STILL_PRESENT` | `match_count` |
| `until` and its shortcuts | `STATE_NOT_REACHED`, or `NO_MATCH` if the node never appeared | `last_state`: the node's `ElementSnapshot` at the end; `condition_parts`: which part of the condition held |
| `count(n)` | `COUNT_NOT_REACHED` | `match_count` (1001 means at least 1001, absent if all reads were stale) |

The message says it on its first line, and for a condition adds one line per part:

```
Timed out after 5003 ms waiting for … to satisfy enabled() & text("Pay") on emulator-5554;
STATE_NOT_REACHED; last observed: text='Paying…' enabled=True …
  enabled(): yes
  text("Pay"): no ("Paying…")
```

`visible()` passes with several matches, so when the next step is an action, `one()` is the
wait that proves it can run.

`visible()` means *present in the accessibility tree*, which is what UiAutomator can see. An
element scrolled off-screen in a `RecyclerView` is usually absent from the tree, and so is one
that another window (a dialog, the keyboard) covers completely: Android reports it as not
visible ([Covered elements](app-or-screen.md#covered-elements)).

### Which screen is on top

A screen behind a dialog, a bottom sheet or a popup is often still in the accessibility tree, so
`visible()` passes for it as well as for what is in front. `reachable()` also requires that nothing
covers the node. If each screen or page object identifies itself by one node of its own, wait for
that node to be reachable:

```python
class CartScreen:
    TITLE = res("cart_title")
    def verify(self): self.app.wait(self.TITLE).reachable()

class RemoveDialog:
    TITLE = text("Remove item?")
    def verify(self): self.app.wait(self.TITLE).reachable()
```

With the dialog open, `RemoveDialog.verify()` passes and `CartScreen.verify()` times out: with
`OBSCURED` when the title is covered, or `NO_MATCH` when Android leaves the whole screen behind a
modal window out of the tree. Once it closes, `CartScreen.verify()` passes again. Neither class names the other.
`app.element(sel).is_reachable()` answers the same question at once, without waiting.

It is the check every tap makes before input, so it has the same limits
([Covered elements](app-or-screen.md#covered-elements)), and one point is checked, the centre:

- Name a small node such as a title, not the screen's root container. A container's centre may be
  inside the overlay it contains.
- A dialog or sheet that leaves the identifying node's centre uncovered leaves it reachable: a tap there
  would be delivered to it. That happens with a small popup, or a sheet that has no scrim.
- It answers for this moment. Right after the tap that opens an overlay, the screen behind is still
  reachable until the overlay arrives, so wait for the overlay's own node first.

#### Activities, fragments and pagers

An activity that stays while its pages change is a container, not a page. Identify it by something
always there (the bottom bar) and each page by a node only that page has, never by the shared
toolbar, bottom bar or fragment container.

| The page | Its identifier |
|---|---|
| swapped out with `replace()` | not found, so not reachable |
| under a page opened with `add()` whose root is clickable | not reachable (`OBSCURED`) |
| under a page opened with `add()` whose root takes no touches | **still reachable**: a tap on the new page's empty area really lands on the page underneath |
| a `ViewPager2` neighbour, loaded but off screen | not found, so not reachable |

The third row is a bug in the app rather than in the test, since its users' taps fall through too.
Make the root view of every fragment opened with `add()` clickable (`android:clickable="true"`).

While a pager is between two pages, or always shows the edge of the next one, both can be
reachable, because the centre of the node's *visible* part is checked. Wait for the swipe to
settle with `stable_for(0.3).reachable()`.

### Require a condition to hold

Use `app.wait(res("spinner")).stable_for(0.3).gone()` in Python or
`app.await(res("spinner")).stableFor(300.milliseconds).gone()` in Kotlin.
The agent equivalent is `tap-agent wait id=spinner --gone --stable-for 300ms`.

The same option works with visibility, reachability, count, and node state. Consecutive successful polls
must span the requested duration within the overall wait timeout. A stale or nonmatching
poll restarts the interval. If the condition is true at the end but its interval is too
short, the wait reports `STABILITY_NOT_REACHED`.

### Which node, then what it must become

A state wait has two parts, and each goes in its own place:

- **The selector chooses which node.** Combine and refine it as anywhere else
  ([Selectors](selectors.md)), including `first()` / `at(n)` to pick one of several.
- **`until(condition)` says what that one node must become.**

The condition is written with the same builders as a selector (`enabled()`, `checked(False)`,
`focused()`, `selected()`, `text(...)` with any match mode, `desc`, `hint`, `&`, `|`, relations
such as `has_child(...)`), but it never chooses a node. It is checked on the node the selector
picked, every poll, and all of its parts must hold at the same moment:

```python
app.wait(text("Pay").clickable()).until(enabled())                   # the clickable "Pay" button, once enabled
app.wait(class_name("CheckBox").at(1)).until(checked())              # the second checkbox, once checked
app.wait(res("total")).until(text(r"\d+,\d\d €", REGEX))             # once the total is formatted
app.wait(res("status")).until(text("Saved") | text("Up to date"))    # either message, on that node
app.wait(res("pay")).until(enabled() & text("Pay"))                  # both at once
```

`enabled()`, `checked()`, `text_equals(s)` and the other methods in the table are shortcuts for
the commonest conditions. A condition cannot carry its own `first()` / `at(n)` (`ValueError`):
the pick belongs on the selector.

Putting the condition into the selector instead (`app.wait(res("pay") & enabled()).visible()`)
looks similar but means something else: "some node that is already enabled". It never sees the
disabled button. A pick (`at(1)`) then counts only the enabled nodes, and a selector matching
two buttons, one of them enabled, passes. A timeout can only say `NO_MATCH`, never that the
button was there and still disabled. Use `until`.

The node is resolved again on every poll. While it is missing or being re-rendered the wait
keeps polling. If the selector matches several nodes and has no pick, the wait fails at once with
`AMBIGUOUS` (a `CommandError`), since there is no one node to wait for.

A condition is checked the way the device checks a selector predicate on one node, with two
details worth knowing. A property the node does not have never matches, so `text("")` holds only
for a node whose text is empty, not for one with no text. A `has_descendant` condition walks the
node's subtree on every poll, so keep it on small containers.

A `|` in the *selector* describes one node that can look different ways (`text("Allow") |
text("While using the app")`). It is not a way to wait for "either of two things". To wait
until one of two different screens shows up, wait for something they share, or use
`device.await_until` with your own condition.

`element.wait()` is the same thing, starting from an element you already hold.

## The app or the screen

These are on `App` (`device.app(package)`).

| Method | Waits until |
|---|---|
| `app.await_visible()` | the package owns the focused window (a launch or a return from another app is done) |
| `app.await_settled(stable_for=0.5)` | the accessibility **tree** of the app's focused window has not changed for `stable_for` seconds |
| `app.await_animation_end(stable_for=0.5)` | the **pixels** of the app's window have not changed for `stable_for` |
| `app.await_screen_stable(stable_for=0.5, signal=ALL)` | both (or the `StabilitySignal` you pass) |
| `app.await_idle(stable_for=0.2)` | the app itself reports no busy work (experimental: [App lifecycle](app-lifecycle.md#app-owned-idle-sync-sdk)) |

Use `await_settled` after navigation, when a list is still being populated or a screen
rebuilt: it is cheap (a fingerprint of the tree, refreshed on window-change events) and ignores
purely visual motion. Use `await_animation_end` before a screenshot or when a transition
animates without touching the tree. `await_screen_stable` combines both.

A screen that never goes quiet, such as a ticking clock or an indeterminate spinner, fails with
`WAIT_TIMEOUT` / `SCREEN_CHANGING` rather than returning "stable enough". If that happens, wait
for the element you actually need instead, or pass `signal=StabilitySignal.TREE` to ignore the
pixels.

## Your own condition

For conditions the driver cannot evaluate in one command, such as a second device, a backend
or a file, `device.await_until` polls a host-side function with the same timeout reporting:

```python
device.await_until(
    "order visible in the admin API",
    lambda: admin.last_order().status == "PLACED",
    timeout=20,
    observe=lambda: admin.last_order().status,   # shown in the timeout message
)
```

When it gives up, `await_until` asks the server for [evidence](artifacts.md#the-screen-when-a-step-failed)
of the screen, before it calls `observe`.

Prefer `wait(selector)` for anything that is a UI condition: it polls on the device without a
round trip per poll.

Toasts, notifications and the permission dialog have waits of their own:
[Notifications and toasts](notifications.md), [Permissions](permissions.md).
