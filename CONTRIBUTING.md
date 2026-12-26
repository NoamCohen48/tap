# Contributing to Tap

Thanks for your interest in Tap. Bug reports, ideas, documentation fixes and code are all
welcome.

By taking part you agree to follow the [Code of Conduct](CODE_OF_CONDUCT.md). Report security
issues privately as described in [SECURITY.md](SECURITY.md), not in a public issue.

## Ways to contribute

- **Report a bug.** Open an [issue](https://github.com/NoamCohen48/tap/issues/new/choose) with
  the Tap versions, the device (model, API level, emulator or physical), what you ran and what
  happened. The failure artifacts (`build/tap-artifacts/…` or `tap-artifacts/…`) and
  `tap status` output help a lot.
- **Suggest a feature.** Describe the test you are trying to write and what gets in the way.
  If another tool (Maestro, Appium, uiautomator2) already handles it, say how.
- **Improve the docs.** Guide pages live in `docs/guide/`.
- **Send a pull request.** For anything beyond a small fix, open an issue first so we can agree
  on the approach.

## Getting set up

- [Architecture](docs/development/architecture.md) explains the driver, the server and the
  clients, and where each lives in the repository.
- [Building and testing](docs/development/building-and-testing.md) covers the toolchain, the
  builds and every test suite.

## Rules for changes

- **Invariants.** The driver is a separate package from the app and survives its force-stop and
  clear-data. Selectors never use XPath or
  a hierarchy dump on the hot path. No element handles are kept between commands. Mutations
  need exactly one match, checked before any input. A transmitted mutation is never replayed: a
  connection lost after it was accepted is `INDETERMINATE`. Request IDs strictly increase per
  session generation, and old generations are rejected. Every ADB call names its serial (`-s`),
  and never uses `forward --remove-all`. A change that weakens any of these will not be merged.
- **Layering.** All ADB, journal, lease, driver and app lifecycle code is in `:host:core`, reached
  through the server. Clients depend only on `:contracts:api`; nothing under `host/` depends on
  `clients/`; product code never depends on `:host:validation`.
- **The driver assumes nothing about the app.** It performs the action and reports what
  happened; tests assert the effect. Discuss driver behaviour changes in an issue first.
- **Protocol changes** need regenerated code, and a new baseline when they break something; see
  [Changing the protocol](docs/development/building-and-testing.md#changing-the-protocol).
- **Public API.** Every public Kotlin and Python symbol needs KDoc or a docstring; the API
  reference is generated from them. Update the guide in `docs/` with any user-visible change,
  and add a line under `## Unreleased` in `CHANGELOG.md`.
- **Borrowed code.** Tap learns from Appium UiAutomator2, Maestro, uiautomator2 and AndroidX.
  Take ideas freely; if you copy code, keep its license header and a comment naming the
  source repository and commit.

## Pull requests

- Keep a pull request to one topic, with tests for the behaviour it adds or fixes.
- Write commit messages in the imperative, with a short subject line and a body that explains
  why.
- CI must pass: proto lint and breaking-change check, stub drift, JVM and Python unit tests,
  the native image, and both client suites on an API 34 emulator.
- By contributing, you agree that your contribution is licensed under the
  [Apache License 2.0](LICENSE).
