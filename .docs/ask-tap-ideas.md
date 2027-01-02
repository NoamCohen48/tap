# Ask Tap ideas

Ideas for making Ask Tap better, in the suggested order; not approved work. What is decided and built is in
`ask-tap-design.md`. Delete an idea here when it is built or turned down, and record the decision there.

## 0. Less Wireless debugging

With USB debugging on, a running Tap should survive a change of Wi-Fi (see `ask-tap-design.md`; to confirm on a phone). What is left is starting the
helper again, after Ask Tap was closed or updated or the phone restarted. In the suggested order:

- **Turn Wireless debugging on by itself.** The helper can grant Ask Tap `WRITE_SECURE_SETTINGS`, as it does with
  showing over other apps. Ask Tap then switches it on when it needs to connect, and off again after. Still needs Wi-Fi,
  and Android asks once for each access point. To decide: the permission covers many more settings.
- **A helper that outlives Ask Tap,** and that the app finds again after it was closed or updated, as Shizuku does.
  Binder fits here, as it tells each side who the other is. Ends with a restart of the phone.
- **`adb tcpip`** lets Ask Tap connect without Wi-Fi until the phone restarts, but opens a debugging port to everybody on
  each network the phone joins. Not suggested.

## 1. Better speech recognition

When Tap mishears, everything after it goes wrong. Today speech runs through Android's recognizer or the
bundled English model.

- `tap-companion` could run a Whisper-type model on the computer, free and as an optional download. The phone's
  own recognizer stays the fallback when the computer is away.
- It may also allow talking over Tap: Android's recognizer opens the microphone itself, so Tap's voice cannot be
  taken out of it, but audio that Tap records can be cleaned.
- To research first: which model, its speed without a graphics card, other languages (Hebrew among them),
  download size, and how the audio is streamed and kept private.

## 2. Faster tasks

Every step reads the screen, asks the model and acts, so the waits add up.

- Measure first. Logs has the model's answer time; add the screen read, the action, the wait for the screen to
  settle and the speech, so that one task shows where its time went.
- Then the slowest part. Candidates: send less of the screen, or only what changed; let the model give several
  safe actions in one turn. Today each turn is one call, and some custom servers cannot give more.
- Input keeps its rules: exactly one match, checked before each action, never sent twice. The rest of a group is
  dropped when one action fails or the screen is not the expected one.

## 3. Remembering how the person does things

- Keep a task that worked, such as "send my usual message to the family group", and use its steps again. The
  steps are a hint for the model, not a blind replay: screens change.
- Keep facts such as which app is used for music.
- Everything kept is listed in settings and can be deleted. To decide: what may be kept at all, since steps can
  contain names and messages, and whether it stays on the phone only.

## 4. Starting without "Hey Tap"

A Quick Settings tile, or the side button. Useful in noisy places, and the microphone need not stay open, which
saves battery. To check: what the side button needs, such as being the phone's chosen assistant.

## 5. Updates without reinstalling

CI builds are debug APKs without a fixed signing key, so Android can refuse one over another. Uninstalling loses
the settings, the sign-in and the pairing. One fixed key solves it. To decide: where the key is kept, and that
pull requests from forks never get it.

## 6. Easier connection to the computer

Both came up when the first real phone was paired.

- `tap-companion pair` and `status` show the Tailscale address next to the local one.
- When the computer cannot be reached, the app says that a firewall may be blocking the port, and which one.
  `doctor` could look for it too.
- **Pair by QR code with the phone's own camera** (owner's wish, 2027-01). `tap-companion pair` draws the code in the
  terminal; scanning it opens Ask Tap with the address and code filled in, and one tap pairs.
    - The QR holds an `https` link to a small static page on the Tap site, whose button opens the app. Camera apps
      open web links, while a link with a scheme of the app's own is not opened by many of them.
    - The address and code come after the `#`, which a browser does not send to the site. The page loads nothing
      from elsewhere and keeps nothing.
    - The app shows which computer it is and asks before pairing, since any page or app can open such a link.
    - Opening the app without the page in between needs a verified App Link, and so the fixed signing key of 5.
    - Typing the address and code stays, for a computer without a screen nearby.

## More model programs

More choice, but Tap itself does not get better, so after the above.

- **GitHub Copilot**, through its SDK or ACP. To check: whether its own tools can be turned off, so that it acts
  only through the phone.
- **Gemini**, through the Antigravity CLI. Google's terms allow running it, but not as a raw model behind another
  agent loop.
