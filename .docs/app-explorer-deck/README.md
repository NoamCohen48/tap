# Deck: a map of your app

Slides for [`../app-explorer-redesign.md`](../app-explorer-redesign.md), made with
[Slidev](https://sli.dev). It has its own lockfile and is not part of any Tap build or CI job.

```sh
npm ci --ignore-scripts
npm run dev          # opens http://localhost:3030, speaker notes at /presenter
npm run pdf          # writes app-explorer-deck.pdf
```

`npm run pdf` needs a Chromium: `npx playwright install chromium-headless-shell`, or pass one you have
with `npm run pdf -- --executable-path <chrome-headless-shell>`.

## Image credits

- `public/mobile-agent-testers-map.jpg`: `assets/dashboard.png` of
  <https://github.com/pierridotite/mobile-agent-testers> at `fd5cab6786a2333dc5127d4d564b2134741c054d`,
  converted to JPEG. MIT License, Copyright (c) 2026 Pierre Raffalli. It shows the open-source app
  LocalSend.
- `public/screens/`: screenshots of [Catima](https://github.com/CatimaLoyalty/Android) from a kept run,
  made smaller. GPL-3.0-or-later, Copyright Sylvia van Os and contributors.
- Font: Schibsted Grotesk, SIL Open Font License 1.1, installed from npm.
