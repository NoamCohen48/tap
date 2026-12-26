## Device state and system UI

`release` undoes the settings, location, app language and files below.

```sh
tap-agent condition                              # animations, dark mode, font scale, network, language, …
tap-agent condition dark-mode on
tap-agent condition locale fr-FR,en              # the device; one app: app locale PACKAGE fr-FR
tap-agent rotate landscape
tap-agent screen unlock                          # wakes it; never enters a PIN
tap-agent location 52.52 13.40
tap-agent push ./a.pdf /sdcard/Download/a.pdf    # also pull; media FILE adds to the gallery
```

**Permission dialogs:** `permission` lists the buttons this dialog offers, such as `allow` or
`allow-foreground-only`; `permission CHOICE` presses one, in any device language.
`app grant PACKAGE PERMISSION` avoids the dialog.

**Notifications:** `notification` lists them without opening the shade; `--wait --title T` waits for one;
`notification open|dismiss --title T` needs exactly one match (add `--text` or `--package`). Title and text are
exact unless you give `--mode`. To see the shade itself: `panel notifications`, nodes in
`pkg=com.android.systemui`.

**Toasts:** `toast` prints those already shown, which are history, not the screen; `toast --wait TEXT` waits for one
and also counts one from the last 3.5 s.

**Keyboard:** it opens when you tap a field. If it does not on an emulator, `condition ime-with-hard-keyboard on`.
It covers the bottom of the screen: `keyboard hide`. `submit` needs a focused field.
