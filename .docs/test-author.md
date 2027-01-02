# Test author: from the app map to a proven test

Design proposal, 2026-12-25. **Dropped on 2027-01-02, nothing here is built:** see
[`finding-test-cases-rejected.md`](finding-test-cases-rejected.md). Slides:
[`test-author-deck/`](test-author-deck/README.md). Names of commands, files and fields are
suggestions unless the text says "today".

## In short

- **Goal**: say what a test should prove, and get a test that has already passed on a device.
- **How**: the App Explorer's map knows the screens and the ways between them. You pick a place on it,
  a starting state and a check. Tap finds the way, walks it once with you, writes a pytest file, and
  runs that file three times. Only then does it say "proven".
- **What you get**: one test file that is yours to edit, with the flow in plain words at its top.
- **Where**: a new thin client, `tap-author`. The daemon learns three small things. Tap calls no model.
- **First step**: a trial with no product code, on 20 test ideas. It decides whether we build this.

Words used here: a **start** is a named state a test begins from ("No cards yet"). A **way** is a path
over the map. A **check** is what must be true at the end. A **draft** is a start, a way and checks that
have not been proven.

## 1. This changes an earlier decision

`app-explorer-redesign.md` (approved 2026-12-22) puts "test or code generation" and "paths compiled to
tests" out of scope. The reason was measured: page objects drafted by the old explorer had a precision of
about 0.35 on two apps it was not tuned on.

| | Old explorer | This proposal |
|---|---|---|
| Who decides what to test | The crawler | You |
| Who decides what is right | Guessed from what the app did | You confirm each check |
| Output | Page objects for a whole app | One test at a time |
| When it is unsure | Wrote a draft anyway | Stops and says where |
| Accepted when | It looked plausible | The file itself passed three times |

What stays ruled out: page objects, bulk generation ("write tests for my app"), silent repair of a broken
test, and a model inside Tap.

## 2. What exists and what is missing

Checked in the code at `f05e8317`.

| Need | Today | Missing |
|---|---|---|
| Screens and ways | `AppMapService.GetMap`, `FindWay` | A way to a *state* ("Wrong password"): `FindWay` leads to screens only |
| Exact selector of each step | A saved map keeps the command with its selector (`MapSteps.call`) | `MapAction` returns only words for people |
| Typed values | Removed on purpose; the map names the field | You give them |
| Ideas for checks | `MapState.signs`, 105 of 125 real on ten held-out apps | Your judgement |
| What tests never reach | `CompareMaps` tells screens a run did not reach | It does not list messages behind an action nobody took. A saved map does not know which visits a test made |
| Writing the file | Studio exports a recording to pytest (`tap_studio/export.py`) | Use from another client; a start; Kotlin |
| Running and looking at it | `tap-test`, `TestService` | Nothing |
| Starting state | Nothing | The hardest part, section 4 |

`competitor-comparison.md` says that Studio exports Kotlin too. The code has only `to_pytest`, and
`studio-todo.md` lists Kotlin as open.

## 3. One test, from idea to file

The example is Catima, a loyalty card app: **leaving a half-filled card must ask first.**

1. **Pick the place.** On the map, select the dialog "Leave without saving?" and press **Write a test**.
   Or on the command line: `tap-author draft "Exit" --map catima`.
2. **Pick the start.** "No cards yet". Tap runs it and asks the map which screen the device shows
   (`LocateScreen`), so the way begins where the start really ends.
3. **Read the way.** Tap shows it as cards with the step between them. Fields that were filled are
   listed with an empty value: `Name = ?`. You type `Grace`, or name a secret.
4. **Confirm the check.** Suggested: *shows "Leave without saving?"*. Nothing is ticked for you.
5. **Walk.** Tap does the steps once on the emulator. It stops at the first surprise.
6. **Prove.** Tap writes the test and runs that same file three times through pytest.

```python
def test_leaving_a_half_filled_card_asks_first(no_cards):
    """Leaving a half-filled card asks first.

    Start: No cards yet
    1. Tap "Add"
    2. Tap "More options", then "Add a card with no barcode"
    3. Type "Grace" in "Name"
    4. Press Back
    Check: it says "Leave without saving?"
    """
    app = no_cards
    app.wait(desc("Add")).one().tap()
    ...
    app.wait(text("Leave without saving?")).visible()
```

The code is an illustration; its selectors were not run. The words at the top serve a person who tests by
hand: `tap-author text FILE` prints them without the code.

**The file is yours.** Tap writes a new file and never overwrites one. There is no second copy of the
flow that could disagree with it. To change a test, edit it. To plan it again, draft a new one.

## 4. Starts

A map says that somebody got from A to B. It does not say that they were signed in, or that the basket had
an item. Guessing this is what failed before: 2 of 5 and 2 of 6 preconditions were right. So Tap does not
guess. **You write a start once, as a pytest fixture**, and every test can use it:

```python
@tap_start("No cards yet", app="me.hackerchick.catima")
def no_cards(tap_device):
    app = tap_device.app("me.hackerchick.catima")
    app.clear_data()
    app.cold_launch()
    return app
```

- It is ordinary code: call an API, load test data, sign in with a secret from the environment.
- `tap-author starts` lists them. `tap-author starts --check` runs each twice and says when it ends on
  different screens.
- With no start written, there is one built in: clear the app's data and launch it.
- When a way fails, Tap says which screen it expected and which it got. "You may need another start" is
  a hint for you, never a repair.

[`app-rules.md`](https://github.com/NoamCohen48/tap/pull/114) (proposed in PR #114) needs the same thing for its `start=`. Both should use these.

## 5. What "proven" means

**The walk** (once, step by step):

- Each step needs exactly one match, as everywhere in Tap. With none or several, Tap stops, shows the
  screen and lets you pick the element. It never tries another selector by itself.
- After each step, `LocateScreen` must name the screen the map promised.
- **Every check is read just before the last action, too, and must be false there.** A check that is
  already true proves nothing. For a check that something stays as it was, you say so.
- An input with an unknown outcome ends the walk. It is never sent again.

**The proof** (three times, from the start): the written file, run by pytest, unchanged.

| Result | Shown as |
|---|---|
| 3 of 3 passed | **Proven**, with the device, app version and date |
| 1 or 2 passed | **Not steady**. The file is kept as a draft, with the runs side by side |
| 0 passed | **Failed**, with the first step that went wrong |
| Device or connection lost | No result. You start it again |

"Proven" says that the test passes on this version and device. It does not say that the app is right, or
that the test would catch a bug. The trial measures that last part (section 8).

Three runs is a choice, not a measurement: a test that passes 90% of the time still gets through 73% of the
time. `--times 10` is there for tests that matter.

## 6. What to test next

A list beside the map, most useful first, each with **Write a test**:

1. messages and errors that no test has seen;
2. screens that no test has reached;
3. ways that only the crawler took.

For this the map must know which visits a test made. History already marks each call with its test
(`LoggedEvent.test_attempt_id`), but a saved map drops the mark. Only pytest sends it today; for Kotlin
tests the page says "not known", never "not tested".

It counts what was visited, not what was checked. It is not called coverage.

## 7. Design

```
 you, or your agent
        │
   tap-author ──── the page and the command line: choices, words, writing the file
        │   └───── pytest: runs the written file; tap-test shows the runs
   tap serve ───── ways, selectors, states, which visits were tests
        │
   emulator
```

### Daemon (`tap.v1`)

| Change | Why there |
|---|---|
| `MapAction.selector`, with `by_index`. Absent when the selector holds a typed value, or when the action had no element | Every client can repeat a way. The saved step has it already, so old maps get it too |
| `FindWayRequest.to_state_id`, and in the answer the fields that need a value | A way to a message, using `MapStateCause` |
| `MapVisit.test`: the runner's id of the test; kept by saved maps from then on | "No test has seen this" for every client |

A selector that holds a typed value can leak it, so the daemon decides what to leave out, with the same
code that already hides it from `MapAction.target`.

### `clients/author`

- **Command line**: `gaps`, `draft`, `walk`, `prove`, `starts`, `text`. Each has `--json`.
- **Page**: the map, the draft beside it, the walk with its screens. It takes the map view from
  `clients/explorer/web`, moved to `web/parts` as the watcher and `tap-test` already share code.
- **Writing**: Studio's exporter, moved to a package that both use, and extended with a start. It keeps
  its rule: what it cannot write exactly, it refuses.
- **Drafts** are files in the project, `tap-drafts/NAME.json`, deleted when the test is proven.

### Why its own client?

| | For | Against |
|---|---|---|
| **A. `tap-author`** (recommended) | One job, from idea to file | One more thing to install |
| B. Inside `tap-explorer` | The map is there | Its page only reads and corrects maps. It would now run devices and write files |
| C. Inside Studio | Records, replays and exports today | It starts from a live device and one recording, not from a map |
| D. Only an agent skill | Almost no code | Needs a model, and each agent proves in its own way |

D is what the trial uses. If it is good enough alone, we stop there.

### Agents

Your own agent can do the choosing: "cover the errors on the login page" becomes calls to `gaps`, `draft`
and `prove`. It gets the same limits as a person. A check that an agent chose is marked *chosen by an
agent* until a person confirms it, in the file as well.

## 8. The trial, before any product code

**Question**: does the map make writing tests better than an agent with `tap-agent` alone?

- **Two apps**: one of yours with a good map, and the fixture's `ShopActivity`, whose second edition has
  planted changes.
- **Ten test ideas each**, in one sentence, written by you *before* anything runs. At least three about
  errors and three that need a start other than "just installed".
- **Two ways**, same model: the agent with the map (`tap-agent map`), and the agent without it.
- **Each test** runs three times unchanged.

| Measured | Build it if |
|---|---|
| Proven, with at most one correction by you | 7 of 10 on each app with the map |
| The map's benefit | At least 2 more proven per app, or half your time, compared with no map |
| Checks that were wrong or already true | At most 1 of 20 |
| Planted changes that the fixture's tests notice | Reported, no limit yet |
| Why the others failed: selector, start, value, check, timing | Reported. It decides what is built first |

The limits are my proposal. Twenty ideas can show a large difference, not a small one.

A warning from elsewhere: in the mobile-agent-testers study, a path that an agent had just recorded passed
its first replay in 22 of 40 and 4 of 10 cases on LocalSend, and 0 of 10 on AnkiDroid (their numbers). Waits
and exact matches should do better; that is a hope until the trial.

## 9. Safety and privacy

- **Emulators only** at first. A proof does everything at least four times, with the walk.
- A step whose words the crawler would hold (delete, pay, send, sign out) needs your yes, once per draft.
- Secrets come from the environment. The draft, the file and the words hold only the name.
- Values you type into a draft are written to the test. The page says so beside the field.
- Everything stays on the machine, unless your own agent reads it.

## 10. Plan

One PR with a commit per step, after the trial. Sizes as in the explorer's plan: S under 500 changed lines,
M up to 1,500, L up to 3,000. They are estimates.

| # | Step | What you get | Size |
|---|---|---|---|
| 0 | **Trial** | Numbers, and a yes or no | – |
| 1 | **The map answers more** | Selectors, ways to messages, visits by tests; also in `tap-agent map` | M |
| 2 | **Draft, walk, prove** | The whole job on the command line, with starts | L |
| 3 | **The page** | The same on the map, and what to test next | L |
| 4 | **Agents** | MCP tools and a short guide for your agent | S |
| 5 | **Kotlin** | A JUnit file, and test marks from the Kotlin SDK | M |

*Done when*: on two apps not used in the trial, 7 of 10 ideas are proven with at most one correction, no
proven test has a check that was already true, and no existing file was ever changed.

### Risks

| Risk | What we do |
|---|---|
| Starts are too much work | The trial counts it. Three or four per app should serve most tests |
| Tests pass but catch nothing | A check must be false before the last action; planted changes in the fixture |
| Tests break when the app changes | They are ordinary tests. Prove again, or draft a new one. No silent repair |
| Many shallow tests | One at a time, each with a sentence that says why |
| Apps without ids give weak selectors | Steps found by position are marked; the walk asks you to pick |

### Out of scope

Page objects, bulk generation, self-healing, iOS, real phones, several devices in one test, and flows as a
second test language beside pytest and JUnit.

## 11. Decisions for the owner

1. **Allow Tap to write a test you asked for?** It narrows the decision of 2026-12-22. *Recommend yes.*
2. **Run the trial first, and stop if it fails?** *Recommend yes.*
3. **Is the file yours once it is written, with no copy in Tap?** *Recommend yes.* The alternative is a flow
   file that Tap runs, which would be a second test language.
4. **Starts as fixtures that you write?** *Recommend yes.*
5. **Its own client?** *Recommend yes*, if the trial says that a skill is not enough.
6. **Which app of yours for the trial?** I cannot choose this one.

## Not checked

No device was used and nothing was run for this document. The state of `main` was read from its code and
design records. The measurements quoted are those of the named documents.
