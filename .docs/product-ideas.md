# Product ideas: what Tap could grow into

Date: 2026-12-25. Suggestions, not approved work. Each needs its own design record and the owner's
approval before code. Engine-level ideas are in `feature-todo.md`, and what the existing
parts lack is ranked in `framework-gaps.md`.

The outside tools were judged from their public pages and documentation, not by running them.

## Recommended order

1. Compare a failed run with the last passing one ([design](run-comparison.md)).
2. Rules that must always hold, on top of the App Explorer crawler ([design](app-rules.md)).
3. `tap-report`, a bug recorder for people who do not write code.

Publishing to Maven Central and PyPI helps adoption more than any of these and can go first: the
Gradle setup needs a GitHub token unless the bundle is used, and Python installs from a release URL.

## Next for `tap-test`

`tap-test` is built: a page in the browser that lists tests, runs them, runs them again on save, and shows
the screen before and after each step beside the code. A pytest run can be saved as one HTML file. The guide is
`docs/test/index.md`. What it lacks today (steps for Kotlin tests, a ready-made JUnit setup, live video) is in
`framework-gaps.md`. Two larger ideas build on it:

- **What changed since it last passed.** Line up a failed run with a passing one and show the first
  step where they differ. It reports differences and gives no verdict, so it is not visual testing.
  Open: how often two good runs differ, and the cost of keeping the screens of passing runs. Design:
  [Run comparison](run-comparison.md).
- **Rules that must always hold.** "If the message box has text, Send is visible." Tap explores the
  app on an emulator and tries to break the rule, then repeats and shortens the failing path. It finds bugs
  nobody wrote a test for. Open: whether it finds enough in real apps, which is the first thing to try.
  Design: [App rules](app-rules.md).

## Other clients

| Idea | What it does | Seen elsewhere | Main difficulty |
|---|---|---|---|
| `tap-report` | A tester uses the phone and presses "bug": video, log, crash details, steps, perhaps a draft test | [Jam for iOS](https://jam.dev/blog/launching-today-jam-for-ios/); no Android release found | Turning touches made on the phone into selector steps |
| `tap-inspect` | Browse an app's database, settings and network calls; fake responses | [Snap-O](https://openai.github.io/snap-o) (macOS), [PhonePe Lens](https://tech.phonepe.com/lens-give-your-entire-team-x-ray-vision-into-your-android-app/) | The network part needs a library in the debug build |
| `tap-audit` | Visit every screen with large text, dark mode, right-to-left and [pseudolocales](https://developer.android.com/guide/topics/resources/pseudolocales); list cut-off text and unlabelled buttons | [Android's checks and manual testing](https://developer.android.com/training/accessibility/testing) | Few false alarms; pseudolocales need a build that enables them |
| `tap-shots` | Store screenshots for every language, theme and device | [fastlane screengrab](https://docs.fastlane.tools/actions/screengrab/), which needs changes to the app's build and tests | Little; mostly a client |
| Android Studio plugin | Highlight a selector on the device, pick an element to insert its code, show a failure beside its line | [Journeys](https://developer.android.com/studio/gemini/journeys) (AI-run flows) | Upkeep of the IntelliJ plugin API |

## Not now

- **`tap-lab`, shared devices in a browser.** [DeviceHub](https://github.com/vkcom/devicehub) and
  GADS do this, and the Tap server listens on loopback only.
- **A TypeScript client.** It adds a language, not an ability, and the original design found it a
  poor fit for tests on several devices (`android-e2e-framework-design.md`).
- **Web views.** The largest functional gap for hybrid apps, but it needs a separate backend
  (plan §17).
