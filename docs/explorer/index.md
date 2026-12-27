# Tap explorer

!!! warning "Experimental"
    `tap-explorer`, its page and `AppMapService` are experimental: they may change in any release,
    including after 1.0, until this notice goes away.

Tap explorer (`tap-explorer`) draws the screens of your app as a map: one card per screen, and an
arrow for every action that led from one to the next. The map comes from a session you already
ran, whoever ran it: a Kotlin or Python test, `tap-agent`, or a person in
[Tap Studio](../studio/index.md). Use it to see what a test really covered, to find how a screen is
reached, and to learn an app you do not know.

It reads what the `tap` server kept and does not touch a device, except when you let it
[walk through your app on an emulator](#let-it-walk-through-your-app). The server draws the map itself,
from the structure of the screens. No model is called and nothing leaves your machine. A map can be
[saved](#keep-a-map) to collect many sessions, and corrected.

## Install

It needs the `tap` server ([The tap server](../guide/server.md)), Python 3.10+ and a browser.
Install the Python client first, then the explorer:

```bash
pip install https://github.com/NoamCohen48/tap/releases/download/v0.5.0/tap_e2e-0.5.0-py3-none-any.whl
pip install https://github.com/NoamCohen48/tap/releases/download/v0.5.0/tap_explorer-0.5.0-py3-none-any.whl
```

The [one-download bundle](../download.md) includes it too. Or install it from a checkout of the
repository; the page is built with [Bun](https://bun.sh). Run these from the repository root:

```bash
(cd clients/explorer/web && bun install && bun run build)
pip install -e clients/python -e clients/explorer
```

## Keep the screens of a session

A map needs the [screen each input was made on](../guide/artifacts.md#the-screen-around-every-input).
The server keeps them only when you ask, because it costs time and pictures can show private data.
Name your app, so that the screens of other apps are not kept:

=== "pytest or JUnit"

    ```bash
    TAP_SCREENS=com.example.shop pytest
    TAP_SCREENS=com.example.shop ./gradlew test
    ```

    Several apps are separated by commas. `tap_screens` in the pytest configuration and the
    `tap.screens` system property do the same.

=== "Python"

    ```python
    from tap_e2e import EvidencePolicy

    device.set_evidence_policy(
        EvidencePolicy(before_input=True, packages=["com.example.shop"])
    )
    ```

=== "Kotlin"

    ```kotlin
    device.setEvidencePolicy(
        EvidencePolicy(beforeInput = true, packages = listOf("com.example.shop")),
    )
    ```

=== "tap-agent"

    ```bash
    tap-agent record-screens on --package com.example.shop
    ```

Each input then waits until its screen is read. Its result does not change, also when the screen
could not be read. Text of password fields and text typed as sensitive is masked in the kept
structure. **Pictures are not redacted**: switch them off with `image=False` if your test data is
private, and the map draws cards without pictures. The screens obey the history's limits; one that
was removed since is missing on the map.

## Open the map

```bash
tap-explorer open                                   # the newest session
tap-explorer open CONNECTION --app com.example.shop # one session, and which app to draw
tap-explorer open --map shop                        # a saved map
```

| Argument | Effect |
|---|---|
| `CONNECTION` | The connection to show first. Default: the newest. The page lists the others. |
| `--app PACKAGE` | The app to map. Default: the one the session launched most. |
| `--map NAME` | A [saved map](#keep-a-map) instead of a session. |
| `--port N` | Serve on loopback port `N` instead of a free one. |

Open the printed link: it signs the page in with a cookie that is new on every start, and the
explorer listens on `127.0.0.1` only. Press **Refresh** while a session still runs to see its new
steps.

## Read the map

- Screens go **from left to right** by their distance from the launch of the app.
- Dialogs, menus and sheets are **folded into the screen they were opened from**. `+3` on a card
  means three of them; select the card to see them.
- **Select a card** for its appearances, how to get there from the launch, where it goes, and the
  other apps it opens. The arrows back to earlier screens are drawn only for the selected card.
- Each **device** has a colour. Select its name to see only its path. A map with more than six paths
  has one colour per device instead of one per path.
- **Version**, **Language** and **Theme** appear when the map holds more than one. A filter dims what
  was not seen under it and leaves every card in its place.
- **Walked by** appears when a map holds both the crawler's paths and others. A card that says *only
  crawled* was reached by no test and no person.
- The large picture of a selected card has a **dot where the screen was touched**, bigger where it was
  touched more often. Point at a dot to see the action.
- A **dotted** arrow means the server could not tell whether the input reached the device.
- A picture is as finished as your test let the screen become. When a test does not wait for a page to
  load, the card can show it half loaded.
- When steps have no screen, the page says so. The path is broken there, never guessed.
- `2 states` on a card: the screen [showed two different things](#what-a-screen-showed) after an action.

### What a screen showed

Not every action opens another screen. After **Log in** with a wrong password the app stays where it is and
says so. Such a **state** belongs to the screen it showed on. Select the card and read
**What it showed after an action**:

```text
Says “Wrong password”
  After Tap “Log in” with a value in “Password”, twice
“Save” is enabled
  After Type in “Nickname”, once
```

Select a state to see its picture. Of a value that was typed, the map names only the field, and a message that
repeats it reads "No results for …". A page whose title is exactly what was typed, such as one opened from its own
search, keeps its title. This hiding is a best effort: type a real secret as
[sensitive](../guide/logs.md#secrets).

A state is the difference between the screens before and after one action. The server reports what it saw and does
not judge it:

- a **message**: a toast, a snackbar, or the error a field reports;
- a **text or control that appeared**, and what went away with it. Something that only went away makes no state;
- a **control that changed**: enabled, disabled, checked, unchecked or selected.

List rows, numbers, times, the day chosen in a calendar, typed values, and a text that is another one nearly every time are your data and make no
state. When most of the screen changed, nothing is said. A state never makes a second card. Some data still gets
through, most often a date or a name that showed only once or twice: hide such a state.

!!! note "Not every state is there"
    The map knows only what an action led to while the screens were kept. An error that already showed is not told again
    for the second try, and nothing is told across another app. Keep the
    [screen after each input](../guide/artifacts.md#the-screen-around-every-input) as well (`after_input`,
    `record-screens on --after`) to see messages that passed between two inputs. Without it only toasts are
    noticed, and the toast is often gone from the picture.

### Which screen is this?

The server compares the structure of your app's windows: which elements there are, by resource
name, class and place. So a screen stays one card in another language, with another font size, in
dark mode and with other data. Two appearances that share at least 80% of their named elements
are joined. When the server is not sure, it keeps them apart: one screen can then have two cards,
such as `Add card` and `Add card (2)`.

A screen that names almost none of its elements, as in Compose without test tags or in Flutter, is told apart
by its texts instead: titles, labels and the open tab, without the rows of its lists and with every
number read as the same one.

!!! note "Apps without resource names"
    Expect a few more cards than screens there: an empty list and a full one, or a form that grows with
    a choice, can be two. Such a screen in two languages is one card only when the same control opened
    it. Setting `testTagsAsResourceId` in a Compose app helps, for the map and for your selectors.

## Keep a map

The history forgets old sessions. A **saved map** keeps what it was given, until you delete it, and
grows with every session you add: other tests, devices, languages and versions of the app.

Press **Save to a map…** on a session, or use the command line:

```bash
tap-explorer save shop                    # add the newest session; the first one creates the map
tap-explorer save shop CONNECTION …       # add these sessions
tap-explorer maps                         # list the saved maps
tap-explorer delete shop
```

Adding a session twice changes nothing, so a session that still runs can be added again later. The
server copies the structure of the app's screens and one picture for each appearance and state of a screen and device path. It does
not copy links, the screens of other apps, or what was typed into a field, also where another text repeats it ("No results
for …"). Pictures still show what was on the screen. Saved maps are private files of the server
and share a limit of 512 MiB. A map draws at most 10,000 steps.

!!! warning "Pictures and texts stay in a saved map"
    A saved map holds the texts and pictures that were on the screens, redacted as they were when you
    added them. A redaction rule you add later does not change it.

### Keep learning an app

Switch an app on, and every session that uses it adds itself to the map: a test, an agent or a person, on
any device. Nobody needs to keep screens or save a session for it.

```bash
tap learn com.example.shop       # into the map of that name, or another with --map
tap learn                        # what is learned, and how much it brought
tap learn com.example.shop --off # the map stays
```

It is a setting of [the server](../guide/server.md), for every client. On the page, open a saved map and press **Keep learning…**.

- It is off until you switch it on. Before each input on the app the server then reads the screen, which
  takes time; other apps cost next to nothing. `--no-pictures` makes it shorter.
- **Pictures are not redacted.** From a phone in real use they show personal data. `--no-pictures` keeps
  the structure and texts of the screens alone.
- A session is added while it runs, every few minutes, and soon after it ends, also when its client was
  killed. Learning never changes the result of a command.
- A map keeps up to 5000 learned steps. Then the oldest repeats go, never a screen, a way or a correction.
- `learn=False` (Kotlin `DeviceOptions(learn = false)`, `tap-agent attach --no-learn`) when attaching keeps
  a session out.

### Correct a map

The server keeps screens apart when it is not sure. Open a saved map, select a screen and choose
**Correct the map**:

- **Rename** the screen.
- **Merge** it with another card that shows the same screen.
- **Separate the look shown** when one card holds two different screens.
- **Hide** a screen that does not matter. Its dialogs and arrows are hidden with it.
- Select a **state** first to hide it, or to merge it with another one of the same screen.

A correction also holds for the sessions you add later. **Corrections** at the top lists them, each
with **Undo**.

### Move a map

```bash
tap-explorer export shop shop.tapmap      # or Export on the page
tap-explorer import shop.tapmap           # on another machine, or under another name: … NAME
```

The file has the steps, pictures and corrections of the map, so treat it like the screens in it.

## Compare two versions

See what a new version changed on the screens: which are new, which controls came or went, and which
screens nobody came to this time.

```bash
tap-explorer compare shop                     # a saved map and the newest session
tap-explorer compare shop@2.3.0 shop@2.4.0    # two versions in one saved map
tap-explorer compare CONNECTION CONNECTION    # two sessions
```

```text
com.example.shop: 2.3.0 (7 screens) → 2.4.0 (7 screens)
New:
  Nothing on your wishlist
Changed:
  Log in
    + Phone (shop_phone)
    not seen after: says “Wrong password”, on tap “Log in” with a value in “Password”
  Basket
    - Empty basket (shop_empty)
Not reached after:
  Account
```

On the page, press **Compare…** and choose what is **Before** and what is **After**. The map shows the
screens of both sides, with a badge on each one that differs. Select it to see both pictures and the
controls that came or went, and the states only one side showed.

- **Not reached** is not *gone*. The later sessions did not come to that screen; the app can still have it.
  To compare fairly, run the same tests on both versions, or crawl both.
- **Changed** counts controls only: what takes an input. Texts, pictures and the rows of a list change
  with your data and are not compared. A control counts when it was there on every visit of one side
  and on no visit of the other.
- A **state** is listed when one side showed it every time after an action, and the other side took the same
  action with the same fields filled and never showed it. A different value can be the reason: *not seen* is not
  *gone*.
- Between two languages, only controls with a resource name are compared, and no states.
- The corrections of a saved map hold in the comparison too.

| Argument | Effect |
|---|---|
| `BEFORE` | A saved map (`NAME`), one version in it (`NAME@VERSION`), or sessions (`CONNECTION,CONNECTION`). |
| `AFTER` | The same. Default: the newest session. |
| `--app PACKAGE` | The app, when both sides are sessions. |
| `--json` | Print the result as JSON. |
| `--exit-code` | End with code 1 when something differs, for CI. Code 2 always means that it could not compare. |

## Let it walk through your app

A session shows only what it went through. The **crawler** walks through the app by itself on an
emulator and puts what it finds on a map:

```bash
tap-explorer run com.example.shop
tap-explorer run com.example.shop --map shop --rules shop.toml --minutes 10
```

!!! danger "It presses buttons"
    The crawler leaves alone what looks like deleting, paying, sending, locking or signing out. It judges by
    words, in about 20 languages, and can miss one. Use a test build, a test account and test data. It runs on
    **emulators only** and refuses a real phone.

It fills empty fields with plausible values, tries each control once per screen ("Next" as long as it
turns a page), opens menus and drawers, scrolls, and leaves rows that bring nothing new. After the taps
it long-presses what takes a long press, and confirms a dialog again with another choice. An item of a
menu that led to the same screen from two others is not tried again. It ends when nothing is left to try,
or at a limit, and prints what it found:

```text
com.example.shop on emulator-5554: 14 screens, 51 inputs, 1.6 minutes.
Ended: nothing is left to try.
Map: com.example.shop (tap-explorer open --map com.example.shop)
Not opened:
  Basket
    Empty basket — held: it deletes something: “empty”
  Log in
    Password — needs a value from you
```

The same list is on the page, in the panel of each screen, under **The crawler did not open**.

It **allows the permissions your app asks for**, because the screens behind them are missing otherwise.
What it was asked and what it answered is printed too:

```text
The app asked, and the crawler answered:
  Allow Shop to access this device’s location? — allowed
```

To see your app without them, put `permissions = "deny"` in the [rules file](#tell-it-about-your-app).

It does not find everything. On two open-source apps it had never seen, it found 21 of the 30 screens we
had listed from their source. It misses what needs steps in a certain order, a permission you deny, or data
that builds up over time. Add a session of a test, an agent or yourself to the same map for those. A large
app can also hit the limit first; "Ended:" says so, and `--inputs 700 --minutes 45` gives it more room.

| Argument | Effect |
|---|---|
| `--map NAME` | The map to add to. Default: the package name. |
| `--serial SERIAL` | The emulator. Needed only when there are several. |
| `--activity NAME` | Start here instead of the launcher's activity. |
| `--rules FILE` | What it may and may not press, and values for fields. |
| `--clear-data` | Clear the app's data first. Without it the app keeps its state. |
| `--inputs N`, `--minutes N` | The limits. Default: 300 inputs, 20 minutes. |
| `--json` | Print the result as JSON. |

It ends with code 1 when Tap or the device stopped it; what it saw until then is still on the map. A
crash of the app is reported and the walk goes on.

### Tell it about your app

```toml title="shop.toml"
never = ["Import backup", "btn_sync"]   # part of a name or an id
allow = ["Submit"]                      # a whole name or a whole id that it would hold
permissions = "allow"                   # the default; or "deny"

[fields]                                # part of a field's id, hint or name
email = "test@example.com"
password = { env = "SHOP_PASSWORD" }    # from the environment
```

Without a password it leaves the sign-in alone and says so. Your values are typed as sensitive, so the
history does not keep them; pictures can still show them.

### What it leaves alone

- **Held**: its name, its id or the text of its dialog has a harmful word; it is an icon without a
  name in a dialog or a row; it is on a web page; or your rules forbid it.
- **Needs a value from you**: a password field, or the sign-in button after it.
- **Only its position tells it from others**: Tap never presses something it cannot name.
- **Did not open**: the server refused the tap, or the app crashed.
- **Not reached**: the walk ended first.
- **Not tried, others like it brought nothing new**: the rest of a long list, or of a list of choices.
  The items of a short menu are all tried.

## Let your agent ask the map

A coding agent on [Tap agent](../agent/index.md) can ask a saved map instead of looking for its way:
`tap-agent map path "Your order"` (MCP: `map`) says how somebody came to that screen, and
`tap-agent map where` which screen the device shows. `tap-agent map show "Log in"` tells what the screen showed
after an action, such as the error for a wrong password. An agent can also do what the crawler left alone:
`tap-agent map blocked` lists it with the reasons, and tells the agent to ask you first about anything
that may pay, send or delete. It saves its session to the map with `tap-agent map save`, and what it opened
leaves the list. Every answer says how old the map is and which version of the app it shows. See
[Use a map of the app](../agent/session.md#use-a-map-of-the-app).

### For your own tools

The page is one client of the server. `AppMapService` has the same maps for any gRPC client:
`GetMap`, `CompareMaps`, `AddToMap`, `ListMaps`, `EditMap`, `DeleteMap`, `GetMapPicture`, `ExportMap`,
`ImportMap`, `SetLearning`, `ListLearning`, `LocateScreen`, which says which screen of a map a device shows now, and `FindWay`, the
shortest way to a screen that somebody took. `FindWay` leads to screens, not to states. See the [gRPC reference](../reference/grpc.md).
