# Web pages in an app

!!! info "Examples are in Python"
    Kotlin has the same calls in camelCase (`scroll_until` → `scrollUntil`, `app.wait` → `app.await`).

A page in a `WebView` is found and used like any other part of the screen: the same selectors, waits and
actions. There is no context to switch to, and the app needs no debugging flag, so it works on a release build too.

```python
app = device.app("com.shop")
app.wait(res("email")).visible()                 # <input id="email">
app.element(res("email")).set_text("a@b.c")
app.element(text("Sign in")).tap()               # <button>Sign in</button>
app.wait(text("Welcome back")).visible()
```

Tap sees what the page tells Android's accessibility services, not its HTML. CSS selectors, attributes such as
`data-testid`, the page's address and JavaScript are out of reach.

## How HTML maps to selectors

| In the page | On the device |
|---|---|
| `id="save"` | `res("save")`, in pages and in frames. `res_id(pkg, "save")` does not match: the id has no package |
| The text of a button, a link or a paragraph | `text(...)`, as drawn: with `text-transform: uppercase` it is in capitals. A link also has a parent node whose content description is the same text |
| `aria-label` on a button | `text(...)` |
| The `<label>`, `aria-label` or `placeholder` of a text field | `hint(...)` |
| The value of a text field | `text(...)` |
| `<button>`, `<input type="checkbox">`, a text field | `class_name("android.widget.Button")`, `CheckBox`, `EditText` |
| A `<select>` | its label; the chosen option is not reported. A tap opens a native list: pick from it with `device.screen.element(text("Green"))` |
| Elements in an `<iframe>` or a shadow root | found like the others |
| `aria-hidden="true"`, text drawn on a `<canvas>` | not found |

## Telling web from native

Most tests need not know. Where it matters, for example because of the [limits](#limits) below, snapshots say it:

- `element.snapshot().web` and the `web` of a `device.screen_snapshot()` node are true for everything in the page.
- `tap-agent snapshot` prints `web` on the line, and Tap Studio shows a `web` tag on the selected element.

```console
$ tap-agent snapshot
@e5  [TextView]  "Your order"  id=title
@e32  [CheckBox]  "I agree"  id=agree  web  accepts=tap,actions
```

One screen often has both kinds. The `WebView` around a page is a native view, so its own `web` is false.

## Waiting for the page

Wait for something in the page, not for the `WebView` itself. Chromium builds the page's nodes only once
something asks for them, so at first the `WebView` is there and empty; when they come, it loses its own resource id.

## Scrolling

Elements below the fold are not found until you scroll to them. The page scrolls through the node that has the
page's title as its text, a scrolling part of it through its own element:

```python
app.element(text("Orders")).scroll_until(res("order_40"))      # <title>Orders</title>
app.element(res("sizes")).scroll_until(text("XL"))             # <div id="sizes" style="overflow-y: scroll">
```

## Limits

- **What covers an element inside the page is not seen.** A tap on a button under a sticky bar, a cookie banner or
  a dialog's backdrop presses what is on top, and `is_reachable()` says `True`. Android's other screens fail with
  [`OBSCURED`](app-or-screen.md#covered-elements) here, but Chromium does not say what it draws on top. Wait for the
  dialog to be gone, and after scrolling to an element near a bar at the edge, scroll a little further. Windows over
  the `WebView`, such as the keyboard, are seen.
- **Whether a checkbox or radio button is on is not reported.** `is_checked()` is always `False` and
  `wait(...).checked()` times out, because Chromium tells this only to screen readers. `snapshot().web` tells
  you that you are looking at one of these. Check something else the tick changes.
- **`set_text` in rich text (`contenteditable`) changes the text, but the page gets no `input` event**, so an editor may not
  notice. Use `type_text` there. Ordinary fields get the event from both.
- **A password can be read back.** While Android's "Show passwords" setting is on, which is the default, `text()` of a password
  field returns what was typed. Pass [`sensitive=True`](elements.md#text) to `set_text`.

- **On an old WebView, a row scrolled out of its box counts as on screen**, and a tap on it presses what the page shows there
  instead. WebView 101 and newer say which rows those are, 83 does not.

Tested with WebView 128 on Android 15.
