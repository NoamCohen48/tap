## Maps of an app

The server may know an app's screens from earlier sessions. Ask it before you look for a screen by trial:

```sh
tap-agent map                          # the saved maps
tap-agent map path Checkout --here     # the steps from the screen the device shows
tap-agent map show Checkout            # what it opens, errors it showed
tap-agent map where                    # which screen this is
tap-agent map blocked                  # what a crawl did not open, and why
```

A map is what somebody saw before. Do its steps yourself, and trust the screen over the map. In `blocked`, "left
alone" means it may pay, send or delete, and "needs a value" means a password or code: ask the user, never guess.

To add what you find: `record-screens on --package PACKAGE`, use the app, `map save NAME`. Not needed when `attach`
says it is learning the app. Never run `tap learn` unasked; `attach --no-learn` keeps a session out.
