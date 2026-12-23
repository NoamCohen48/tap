# Tap explorer

!!! warning "Experimental"
    `tap-explorer`, its page and `AppMapService` are experimental: they may change in any release,
    including after 1.0, until this notice goes away.

Tap explorer (`tap-explorer`) draws the screens of your app as a map: one card per screen, and an
arrow for every action that led from one to the next. The map comes from a session you already
ran, whoever ran it: a Kotlin or Python test, `tap-agent`, or a person in
[Tap Studio](../studio/index.md). Use it to see what a test really covered, to find how a screen is
reached, and to learn an app you do not know.

It is **read-only**: it reads what the `tap` server kept and never touches a device. The server
draws the map itself, from the structure of the screens. No model is called and nothing leaves
your machine.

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
```

| Argument | Effect |
|---|---|
| `CONNECTION` | The connection to show first. Default: the newest. The page lists the others. |
| `--app PACKAGE` | The app to map. Default: the one the session launched most. |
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
- Each **device** has a colour. Select its name to see only its path.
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
