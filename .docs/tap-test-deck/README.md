# Deck: your tests, your code, your phone, one page

Slides for [`../tap-test.md`](../tap-test.md), a proposal, made with [Slidev](https://sli.dev).
[`tap-test-deck.pdf`](tap-test-deck.pdf) is the exported version. The deck has its own lockfile and is
not part of any Tap build or CI job.

```sh
npm ci --ignore-scripts
npm run dev          # opens http://localhost:3030, speaker notes at /presenter
npm run pdf          # writes tap-test-deck.pdf
npm run png          # writes one picture per slide to .preview/
```

`pdf` and `png` need a Chromium: `npx playwright install chromium-headless-shell`, or pass one you have
with `npm run pdf -- --executable-path <chrome-headless-shell>`.

Every phone screen and page is drawn in `components/` and shows invented apps, runs and numbers. Slides
with a planned screen carry the label "Mock, not built yet".

Fonts: Atkinson Hyperlegible Next and Mono, SIL Open Font License 1.1, installed from npm.
