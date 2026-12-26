## Maps of an app

The server may have a map of the app: its screens and the actions that led from one to the next, from
earlier sessions, tests or a crawl. Ask it before you look for a screen by trial:

```sh
tap-agent map                          # the saved maps
tap-agent map show [SCREEN]            # the screens, or one: how to come to it, what it opens, which errors and changes it showed
tap-agent map path SCREEN --here       # how to come to it from the screen the device shows
tap-agent map path SCREEN              # ... from the app's launch; --from OTHER from another screen
tap-agent map where                    # which screen of the map the device shows
tap-agent map blocked [SCREEN]         # what a crawl did not open, and why
tap-agent map save NAME                # add this session (after `record-screens on --package PKG`)
```

`--map NAME` chooses among several maps, and `--this-session` reads this session's own recorded screens.
A map is what somebody saw before, not the app as it is: the first line says how old it is and in which
version. Do the steps yourself, take a snapshot after each, and trust the screen over the map.

To open something `blocked` lists: go to its screen, `record-screens on --package PKG`, do it, `map save NAME`.
"Left alone" means it may pay, send or delete, so ask your user first. "Needs a value" means a
password or a code: ask for it, never guess one.

When `attach` says it is learning the app, you need neither `record-screens` nor `map save` for it.
Your user decides that with `tap learn PKG`, for every session on the machine: never switch it on or off
unasked. `attach --no-learn` keeps a session out.
