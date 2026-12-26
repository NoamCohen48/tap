## Device events

Kinds: `toast`, `window` (an activity, dialog or popup came or went), `click`, `scroll`, `text`, `content`.

```sh
tap-agent tap @e7 --expect toast:saved       # fails unless the tap causes it
tap-agent watch toast window --for 2m        # in the background, while you go on
tap-agent watch --until-first window --package com.example --timeout 30s
```

Use `--expect` for what your own step causes: `watch` sees only what comes after it starts. Your other steps are refused
(`recording is busy`) while `--until-first` runs: use plain `watch` in the background.

An event is a hint: another app may have caused it, and Android may drop one. Read the screen before you act on it.
`type` raises `text` events, `fill` raises `content`. A click's label is the text as shown (`"SAVE"` when the theme
uses capitals).
