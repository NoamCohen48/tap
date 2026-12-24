# Rules that must always hold

Decision record, 2026-12-25. **Status: proposed. Nothing here is built.** It was part of the first
draft of [tap-test.md](tap-test.md) and is separate since: `tap-test` shows what the tests you wrote
do, and this looks for failures nobody wrote a test for. It can be decided on its own.

Code and command names below show the intended experience. They do not exist yet unless the text says
"today".

## In short

You write "if the message box has text, Send is visible". Tap explores the app on an emulator and
tries to break it, then repeats and shortens the failing path.

| Piece | Where |
|---|---|
| Exploring, repeating, shortening | The daemon, growing out of the App Explorer crawler (`app-explorer-redesign.md`) |
| Writing and running a rule | Ordinary pytest and JUnit tests |
| Suggesting rules for an app, starting a search, explaining the result | Later and optional: an agent skill on top |

It is not only a skill, because a search is hundreds of exact steps: it must be repeatable, run on
CI, and work without a model.

A search appears in `tap-test` like any other test, and a broken rule can be saved as the same file.
Neither needs the other to be useful.

**The crawler's walking loop moves into the daemon.** Today it is Python in `clients/explorer`, so
Kotlin tests could not use it. It also aims to *reach* each screen once; breaking a rule often needs the
same screens in another order.

## Writing one

A search is an ordinary test, so it runs in pytest, Gradle and CI like any other.

```python
from tap_e2e import res

def send_follows_text(screen):
    """Send is visible when the message box has text."""
    box = screen.find(res("message"))
    if box and box.text:
        assert screen.find(res("send"))

def test_chat_rules(tap_explore):
    tap_explore(
        "com.example.chat",
        start=open_first_chat,          # clears the app, signs in, opens a chat
        rules=[send_follows_text],
    )
```

```kotlin
@Test
fun chatRules(device: Device) = tapTest {
    device.explore("com.example.chat") {
        start { app -> openFirstChat(app) }
        rule("Send is visible when the message box has text") { screen ->
            val box = screen.find(res("message"))
            if (box != null && box.text.isNotEmpty()) assertNotNull(screen.find(res("send")))
        }
    }
}
```

**A rule reads one held screen, not the device.** `screen` is a tree that has already been read. So
the box and the button come from the same moment, a rule cannot tap anything, and the same rule can
be tried on a screen from last week. `find` uses the daemon's own matching, so selectors mean the
same as in tests. It returns nothing for no match and is an error for more than one. This is a
diagnostic read; selectors of actions keep their own path without tree dumps.

- An empty field that shows its hint has no text. Android can report the hint as text, so this needs
  a test.
- Redacted text is `hidden`: it says that there is text, not which.
- A rule that throws anything but an assertion error stops the search as an error in the rule.
- **Rules are checked only on settled screens.** Send may fade in after the first letter. A broken
  rule is checked again on a new read one second later, and counts only if it is still broken.
- The result says on how many screens a `find` of each rule matched something. A rule whose elements
  never appeared is reported as "never checked", not as "passed".

Later, `tap-test` could also allow `rules=` for a whole suite: the screens that ordinary tests keep are checked too, at
the cost of matching only.

## Looking for a way to break it

The daemon drives; the client answers "does this screen keep the rules?" over a stream. From the
crawler it takes what a control is, screen identity, words it must not press (delete, pay, send…),
permission dialogs, and what to do when an outcome is unknown.

What must be added is **order**. The crawler opens each control about once. The example rule may
only break after typing, rotating and coming back. So the search first covers the screens near the
start, then makes walks that prefer steps not yet seen one after another, and adds rotate, go to
background and return, back, and empty or long text. Choices use a seed that is printed and stored.

**The held words conflict with the example:** pressing Send is what the crawler avoids. The test
must allow it by name (`allow=[res("send")]`), and it should use a test account.

Limits as in the crawler today: 300 inputs or 20 minutes. "Not broken in 300 inputs" is the result,
never "holds".

## Repeating and shortening

A path is a list of steps: action, selector, input, and the screen it was made on. **Repeating a
path is a new run** through `start`, with new calls. It is never the resending of a call that was
lost.

| Result of one try | Meaning |
|---|---|
| Broke the same rule | The path works |
| Reached the end, rule kept | It does not |
| A step had no single match, or another screen came | Could not follow: says nothing about the rule |
| Call outcome unknown, driver or device lost | Thrown away; a new try from `start`, never a resend |

1. **Confirm.** Run the whole path three times. If it never breaks the rule again, it is reported as
   **seen once, not repeated**, with the file from the first time. It is still a finding.
2. **Cut circles.** If the path visits the same screen twice, try without what lies between.
3. **Cut pieces.** Leave out halves, then quarters, then single steps, and keep every shorter path
   that breaks the *same* rule.
4. **Confirm again**, three times, and record that run; it can be saved as a file (`tap-test.md` section 6).

Shortening stops after 30 tries or 10 minutes and reports the shortest path so far with "3 of 3" or
"2 of 3". Each try costs one `start` plus its steps, so a slow sign-in dominates. The result is the
shortest *found*, not the shortest possible.

`tap-test replay FILE` runs the path in a file again on an emulator, with the user's `start`. The
path is shown as readable steps. Tap does not write a test from it.

## What makes a repeat work

| Fixed by Tap | Stored and compared, not fixed | Not controlled |
|---|---|---|
| App data cleared by `start`, order and text of inputs, seed, rotation, permissions, animation setting | APK hash, Android image, screen size, density, locale, font scale, dark mode | The server behind the app, accounts, time of day, experiments, notifications, the app's own background work |

Expect some paths not to repeat. In the mobile-agent-testers study (`app-explorer-redesign.md`),
paths passed their first replay in 22 of 40 and 4 of 10 cases on two LocalSend versions, and in 0 of
10 on AnkiDroid. Those numbers are theirs, from another tool. They are why "could not follow" is its
own result.

## Emulators only

A search presses things nobody chose, many times, and clears app data. On a real phone that can
reach real accounts, contacts and money. It is refused on real devices with no override, as in the
crawler. An emulator is not a full protection: an app signed in to a real account does real things
there too. The guide must say to use a test account and a test server.

## What Kea2 does, and does not

Read at commit
[`69cbcc4`](https://github.com/ecnusse/Kea2/tree/69cbcc43a24781c94c895bf4ebb7cbbfd674023a)
(2026-12-13):

- It has two kinds of properties: a precondition with steps and a check, and `@invariant`, checked
  after every step on the screen that step returned. Its README uses the message box and Send as an
  example, as a property with steps.
- Exploration comes from Fastbot. Which property runs is chosen with Python's `random`, and we found
  no seed.
- Reports have pictures, coverage and counts of broken properties.
- **Replay and shortening: not found.** A search of its Python, documentation and report code found
  "replay" only in a helper that moves along known screens to a chosen place. We did not run Kea2,
  and did not read Fastbot's native code. So the claim is "not found in this version", not "cannot".

Adopt: rules checked after every step, on the screen that step returned. Adapt: precondition as a
plain `if`. Do not copy: device access inside properties, random choice without a seed. Shortening
is an old idea from property testing
([Hypothesis](https://hypothesis.readthedocs.io/en/latest/stateful.html) does it for lists of
steps). What is new is doing it when each try costs seconds and may not repeat.

## What has to be built

A stream between daemon and SDK: screens out, answers in. `.docs/server-api.md` gets the real call.

```proto
service SearchService {
  rpc Search(stream SearchRequest) returns (stream SearchEvent);
}
```

Against the invariants in `CLAUDE.md`:

- **Never resend a mutation:** a repeat is a new run; an unknown outcome ends the try.
- **Exactly one match:** search and replay use the normal calls. No match or several end the try
  before input.
- **The driver assumes nothing about the app:** rules are judged in the user's code, on the host.
- **Request order and old sessions:** each try goes through `start` in the same attachment. If the
  attachment is lost, a new one is made with a new generation.

**First a gate:** try the search on two or three open-source apps. If it finds nothing a person cares
about, stop.

*Done when* rule breaks planted in the fixture app, some of which need three steps in order, are
found, repeated and shortened, with counts over several seeds; both SDKs have `explore`; and
`tap-explorer run` uses the same loop and the Python one is deleted.

| Risk | What we do |
|---|---|
| Finds little, or paths do not repeat | The gate; "seen once" is an honest result |
| Does damage | Emulators only, held words, test account in the guide |

## Questions for the owner

1. **May the crawler's loop move from Python into the daemon?** *Recommend yes.* Otherwise Kotlin has
   no rules, or there are two crawlers.
2. **The word "rules" is taken:** `tap-explorer run --rules shop.toml` means what the crawler may
   press. *Recommend* renaming that to `--limits` and keeping "rules" for what must always hold.
