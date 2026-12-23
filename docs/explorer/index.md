# Tap explorer

!!! warning "Experimental"
    `tap-explorer`, its page and `AppMapService` are experimental: they may change in any release,
    including after 1.0, until this notice goes away.

Tap explorer (`tap-explorer`) draws the screens of your app as a map: one card per screen, and an
arrow for every action that led from one to the next. The map comes from a session you already
ran, whoever ran it: a Kotlin or Python test, `tap-agent`, or a person in
[Tap Studio](../studio/index.md). Use it to see what a test really covered, to find how a screen is
reached, and to learn an app you do not know.

It reads what the `tap` server kept and **never touches a device**. The server draws the map itself,
from the structure of the screens. No model is called and nothing leaves your machine. A map can be
[saved](#keep-a-map) to collect many sessions, and corrected.

## Install

It needs the `tap` server ([The tap server](../guide/server.md)), Python 3.10+ and a browser.
Install the Python client first, then the explorer:

```bash
pip install https://github.com/NoamCohen48/tap/releases/download/v0.4.0/tap_e2e-0.4.0-py3-none-any.whl
pip install https://github.com/NoamCohen48/tap/releases/download/v0.4.0/tap_explorer-0.4.0-py3-none-any.whl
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
- The large picture of a selected card has a **dot where the screen was touched**, bigger where it was
  touched more often. Point at a dot to see the action.
- A **dotted** arrow means the server could not tell whether the input reached the device.
- When steps have no screen, the page says so. The path is broken there, never guessed.

### Which screen is this?

The server compares the structure of your app's windows: which elements there are, by resource
name, class and place, never their texts. So a screen stays one card in another language, with
another font size, in dark mode and with other data. Two appearances that share at least 80% of their named elements
are joined. When the server is not sure, it keeps them apart: one screen can then have two cards,
such as `Add card` and `Add card (2)`.

!!! note "Apps without resource names"
    Compose screens without test tags, Flutter and other apps that expose few resource names get more cards
    than they have screens. Setting `testTagsAsResourceId` in a Compose app helps, for the map and
    for your selectors.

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
server copies the structure of the app's screens and one picture per look and device path. It does
not copy typed text, links, or the screens of other apps. Saved maps are private files of the server
and share a limit of 512 MiB. A map draws at most 10,000 steps.

!!! warning "Pictures and texts stay in a saved map"
    A saved map holds the texts and pictures that were on the screens, redacted as they were when you
    added them. A redaction rule you add later does not change it.

### Correct a map

The server keeps screens apart when it is not sure. Open a saved map, select a screen and choose
**Correct the map**:

- **Rename** the screen.
- **Merge** it with another card that shows the same screen.
- **Separate the look shown** when one card holds two different screens.
- **Hide** a screen that does not matter. Its dialogs and arrows are hidden with it.

A correction also holds for the sessions you add later. **Corrections** at the top lists them, each
with **Undo**.

### Move a map

```bash
tap-explorer export shop shop.tapmap      # or Export on the page
tap-explorer import shop.tapmap           # on another machine, or under another name: … NAME
```

The file has the steps, pictures and corrections of the map, so treat it like the screens in it.

### For your own tools

The page is one client of the server. `AppMapService` has the same maps for any gRPC client:
`GetMap`, `AddToMap`, `ListMaps`, `EditMap`, `DeleteMap`, `GetMapPicture`, `ExportMap` and
`ImportMap`. See the [gRPC reference](../reference/grpc.md).
