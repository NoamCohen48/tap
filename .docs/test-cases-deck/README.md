# Deck: what did I forget to test?

Slides for a proposal: Tap lists the branches and edge cases of a feature, and you choose which become tests.
Nothing is built. The part that writes and proves a chosen test is in [`../test-author.md`](../test-author.md).
Made with [Slidev](https://sli.dev); it has its own lockfile and is not part of any Tap build or CI job.

```sh
npm ci --ignore-scripts
npm run dev          # opens http://localhost:3030, speaker notes at /presenter
npm run pdf          # writes test-cases-deck.pdf
```

- `public/screens/`: screenshots of [Catima](https://github.com/CatimaLoyalty/Android), copied from
  `../app-explorer-deck/`. GPL-3.0-or-later, Copyright Sylvia van Os and contributors.
- Font: Schibsted Grotesk, SIL Open Font License 1.1, installed from npm.
