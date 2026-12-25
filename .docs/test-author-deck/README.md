# Deck: from the app map to a proven test

Slides for [`../test-author.md`](../test-author.md), made with [Slidev](https://sli.dev). It has its own
lockfile and is not part of any Tap build or CI job.

```sh
npm ci --ignore-scripts
npm run dev          # opens http://localhost:3030, speaker notes at /presenter
npm run pdf          # writes test-author-deck.pdf
```

`npm run pdf` needs a Chromium: `npx playwright install chromium-headless-shell`, or pass one you have
with `npm run pdf -- --executable-path <chrome-headless-shell>`.

- `public/screens/`: screenshots of [Catima](https://github.com/CatimaLoyalty/Android), copied from
  `../app-explorer-deck/`. GPL-3.0-or-later, Copyright Sylvia van Os and contributors.
- Font: Schibsted Grotesk, SIL Open Font License 1.1, installed from npm.
