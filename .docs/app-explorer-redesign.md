# App Explorer redesign: a map of every screen, drawn by any Tap session

Date: 2026-12-22. Status: **approved by the owner on 2026-12-22**, all recommendations of
section 6 included. All steps of the plan are implemented.
Presentation of the proposal: [`app-explorer-deck/`](app-explorer-deck/README.md). It replaces
`app-explorer.md` and PR #23, closed without merging and kept under the tag
`archive/app-explorer-2026-10`.

## In short

- **Goal**: open a page and see every screen of an app, how to get from one to the next, who went
  where, what nobody reached, and what changed since the last version.
- **Recommendation**: start fresh. The daemon keeps, when asked, the screen each action was made on.
  One map is drawn from those records, whoever made them: a test, an AI agent, a person, or a small
  crawler. The map lives in the daemon behind RPCs; the page and the crawler are thin clients.
- **Drop** the page-object code generation, and with it much of what made PR #23 big and slow.
- **First step**: record one session and see it as a map. No crawler needed.

Words used here: a **look** is one arrangement of a screen (the same list empty and full are two
looks). A **screen** is one card on the map and holds one or more looks. A **lane** is the path of
one session, drawn in its own colour.

---

## 1. How today's explorer works, and why it is "not that good"

Branch `feat/app-explorer-discovery-workbench` at `6dbeb3e7`: 3 commits ahead of `main` and 143
behind, 98 files, 19,431 added lines. Checked for this document: its Python tests pass (342 passed)
and its page tests pass (6 passed). No device, Gradle or model run was made. The numbers below come
from four runs that were kept on disk, read again offline.

### How it works

| Question | Today's answer | Where |
|---|---|---|
| Which screen is this? | Two answers at once. An *exact state*: a hash of every node's text, class, id and flags. And *similar screens*: clusters with thresholds on structure (0.9) and text (0.5), plus joins for scrolling, sections and changes in place | `discovery.py`, `similarity.py` |
| What next? | Four tiers: a control never tried, a new context, an outcome that varied, then everything left. Most work comes from looking for the preconditions of generated methods | `autonomy.py` |
| How does it act? | It writes down the intent, checks that exactly one element matches, acts once, looks again. It stops when an outcome is unknown | `session.py` |
| How does it get back? | It clears the app's data, or restores an emulator snapshot, and walks a known route again | `autonomy.py`, `verify.py` |
| Where is it stored? | One JSON document in SQLite, rewritten on every change, plus a PNG and a tree per look | `store.py` |
| What comes out? | Draft page objects, checked by replaying them, and a graph of raw states | `robots.py`, `score.py`, `web/` |

### What the runs show

| Run | Actions | Real screens in the answer key | Found after 100 / 300 actions | Actions that only walked back | Time |
|---|---|---|---|---|---|
| Wizard (our fixture) | 272 | 7 | 7 / 7 | 58% | 0.3 h |
| Loop Habit Tracker | 1,400 | 8 | 8 / 8 | 54% | 1.6 h |
| Fossify Notes | 1,400 | 9 | 5 / 9 | 53% | 2.0 h |
| Catima | 1,400 | 14 | 7 / 13 | 43% | 2.1 h |

- **It finds screens early and keeps going.** 37 of the 38 key screens were found within the first
  300 actions (about 17 to 26 minutes). The remaining 1,100 actions of each long run were spent mostly
  on preconditions for generated code.
- **It cannot show the result.** The three real apps gave 266 to 410 exact states, for 8 to 14 screens in
  the answer keys. Those states are the nodes of the graph on the page.
- **Its main output is not good enough to use.** On the two apps held out from tuning, the draft
  methods matched the hand-made key with a precision of about 0.35, and 2 of 5 and 2 of 6
  preconditions were right (`app-explorer.md`).
- **Special cases piled up.** Each new app added a rule to the similarity code.
- **It is not safe enough.** The filter reads only the control's own label, in English. It misses the
  "OK" of a "Delete?" dialog and an icon without a name. In one run it switched the app to Russian.
- **It breaks the layering.** `verify.py` runs `adb` itself to load an emulator snapshot.
- **CI is red.** The emulator job of PR #23 fails. The open review findings are in
  `app-explorer-review.md`.

### Keep, rewrite, drop

| | What | Why |
|---|---|---|
| **Keep the idea** | Intent written before input; exactly one match; stop on an unknown outcome | Already Tap's rules, and they held in every run |
| | "Held" and "parked" controls with a reason | The map must say what was not opened, and why |
| | The hand-made answer keys and the four local runs | A free offline test for screen identity. The keys can move over as they are |
| | The wizard fixture app | Small and ours; needs a few trap screens |
| **Rewrite** | Screen identity, choice of the next action, storage, page | Right problems, wrong size |
| **Drop** | Page-object drafts, their scoring and replay, model-written rules (2,605 of 7,043 lines of product Python), the 4.5 MB of committed test corpora | The owner does not want Tap to be a code generator |

**Rebase, extract or start fresh?** Start fresh. A trial merge conflicts in only three files, so
rebasing is possible, but it would carry the design we want to leave. Little of the
code is worth moving (the keys and one fixture), so nothing is gained by carrying the branch.

### What landed on `main` since, and what it changes

| On `main` | What it gives the new design |
|---|---|
| `HistoryService`: kept calls, named recordings, limits, honest gaps | The place to keep screens. `.docs/history-debugging-gaps.md` lists "no automatic per-step screen capture" as a known gap |
| Visual checkpoints (#88), since replaced by step evidence | The driver takes a small JPEG just before an input, with the target's box and the touch point. Exactly what a tap heat map needs |
| Dispatch outcomes (#90) | Tells "not sent" from "sent, result unknown", so the map never draws an arrow that did not happen |
| Screen snapshots with refs, window kinds and `interactive` | The crawler no longer guesses which nodes accept input, or which window is a keyboard |
| Bounded scans with a stop reason | A crawler can scroll and say honestly where it stopped |
| Crash and ANR records, device log | A crash can be shown on the screen where it happened |
| `sensitive` typed text is kept out of history | The same rule applies to screens |
| Wait until the screen is stable, conditions held for a time | Replaces the explorer's own settling |
| Emulator controls (#93) | Start and stop an AVD. Loading a snapshot is not offered; the design does not need it |
| Async Python SDK (#91), `tap-watcher`, Tap Studio | Ready patterns for a Python back end with a React page |

Open PRs: #94 (performance) could later add timings to a card. #95 (text in any case, scroll ends,
missing apps) helps the crawler. #96 (audio) changes nothing. #97 (system controls) adds a typed
activity stack, useful as a hint for a card's name. None of them blocks this plan.

---

## 2. How others do it

Repositories were read at a pinned commit, papers and product pages in part. **Checked** means I read
the code or recomputed the result. **Claimed** means the authors say so and I did not verify it.

### mobile-agent-testers (main reference)

<https://github.com/pierridotite/mobile-agent-testers> at
`fd5cab6786a2333dc5127d4d564b2134741c054d`, MIT.

**The map** (checked in `dashboard/app.js`). One card per screen with a screenshot, a name, the
number of taps and the findings. Cards run left to right by their shortest distance from launch, three
high. One coloured lane per tester. A dashed grey arrow means only the robot went there, a dashed card
means no tester reached it. A heat map paints real taps. There are filters by tester and by device,
and a "Show path" that fades everything else. It is plain JavaScript served on localhost with a token.

**The robot** (checked in `scripts/android/crawl.py`, one file, no model). On each screen it fills
the empty fields once with test values, then taps each control once, and moves on. To return it presses
Back; if that fails it clears the app and walks the path again. Default: 150 taps, 15 minutes, 8 levels
deep. It does not scroll. It taps by coordinates through `adb`, so nothing checks that the right element
was hit. It lists "forms the robot could not pass", and an agent can be called for those only.

**Same screen?** (checked in `scripts/dashboard.py`). If both have 3 or more ids: 60% of the ids in
common. Otherwise 85% likeness of the tree without its texts. One tester's screens with other button
names stay apart. A person can merge two cards and undo it. Optionally one model call suggests merges
from titles and element names, without screenshots.

**Version compare** (checked in `scripts/map_diff.py`). A kept map is a JSON file in the repo. A new
run reports new, changed (which controls came or went) and "not reached" screens. It says *not
reached*, never *gone*.

**Safety** (checked). A list of dangerous words in English and French, and search fields left empty.
It runs on throwaway CI emulators with all permissions granted in advance.

**How well it works.** I ran its own grouping code on its public demo (LocalSend, 25 paths, 174
screenshots) and compared the cards by eye:

- 28 cards. 4 are not the app: the launcher, two file pickers and an app chooser.
- 3 screens are split over 7 cards. The app list alone has 3.
- 2 cards mix different dialogs. One holds "Type message", "Favorites" and an error message.
- What it really covers is about 22 different app screens and dialogs. Still a map a person reads in a
  minute.

Its reliability page is candid (claimed, with links to public CI runs): kept paths replay 95 to
98% of the time on an unchanged LocalSend, but a path an agent has just recorded often fails its first
replay: 22 of 40 and 4 of 10 passed on two LocalSend versions, 0 of 10 on AnkiDroid.
Its dashboard document says the page was not yet tried on an emulator run, while the changelog describes
the LocalSend demo as a real one, so the document looks outdated.

**The paper** ([Explore, Compile, Replay](https://doi.org/10.5281/zenodo.24565285), preprint; repo at
`b727ad5aef6ccebf0bad3f1300c1f3acdf8d823a`) is about turning an agent's path into a fixed test. Its
evaluation is one app and 7 traces, and the author lists that limit. It is not about building the map,
and turning paths into tests is what we do not want here.

**Take**: the picture, the lanes, the honest "not reached", undoable merges, a kept map to compare
with, "a robot first, an agent only where it is stuck". **Improve**: exactly-one-match input instead
of coordinates, a map from any session, leaving the app shown as an exit and not as a card, dialogs
kept apart, scrolling. **Leave**: paths compiled to tests, its CI and encryption machinery.

### The others

| Tool (pinned) | Same screen? | Next action | Model | Getting back | Harm avoided | Result shown |
|---|---|---|---|---|---|---|
| **DroidBot** `cc4cc93c` | Activity + set of views. A second hash leaves the text out (checked) | Depth or breadth first over the graph (checked) | Optional learned model, Humanoid | Restart, up to 5 times (checked) | Goes back after 5 steps outside the app (checked) | HTML graph of screens |
| **APE** `8f51b99c` | Starts coarse, splits a state when the same action gives different results (checked) | Model-guided on top of Monkey | None | Monkey restarts | None found | Logs |
| **Fastbot2** `d057b991` | Activity + widgets, text partly left out (checked) | Reinforcement learning; can reuse the model of an earlier version | Small on-device model | Not studied | Configurable block lists (claimed) | Activity coverage, crashes |
| **Firebase Robo** | Closed | "Methodical"; same settings give the same order (claimed) | Not stated in the docs I read | Closed | Test account sign-in, recorded scripts | Crawl graph, video, screenshots |
| **LLM-Explorer** ([paper](https://arxiv.org/html/2505.10593v1)) | Same elements after removing text, selection and scroll. They tried a model and **the simple rule did better** (claimed) | Rules, over what a model wrote down | Only to group controls | Routes in the graph | None found | Coverage |
| **LLMDroid** ([FSE 2025](https://conf.researchr.org/details/fse-2025/fse-2025-research-papers/99/LLMDroid-Enhancing-Automated-Mobile-App-GUI-Testing-Coverage-with-Large-Language-Mod)) | From the tool it extends | A classic crawler until coverage stalls, then a model | Only when stuck | From the tool | Not studied | Coverage |
| **TimeMachine** ([ICSE 2020](https://www.comp.nus.edu.sg/~abhik/pdf/ICSE20TM.pdf)) | Not studied | Monkey, plus a jump to a promising saved state | None | Whole-device snapshots | Throwaway device | Coverage, crashes |
| **agent-device** `3265af93` | No map; a text brief for exploring by hand (checked) | The agent | The agent | The agent | Tool allow-list | Evidence per issue |
| **mobilerun** `4b9a3338` | No map found | The agent | Every step | The agent | Masks password fields in text and picture (checked) | Agent trace |
| **phonedriver** `33323fea` | No map | The agent | The agent | The agent | **Holds a tap on Pay, Transfer, Delete account and asks the person**, in 11 languages. Says itself that it misses icons (README, claimed) | None |

Numbers the authors report, none checked by me: LLM-Explorer had 4 to 35% more activity coverage than
its baselines on 20 apps, at $0.11 per app against $16.31 for a tool that asks a model at every step.
LLMDroid gained about 26% code coverage over the tools it extends. TimeMachine reached 54% statement
coverage against 47% for plain Monkey on 68 apps. EpiDroid ([paper](https://arxiv.org/html/2604.01522v1))
gained 10 to 28% by replaying useful fragments. These tools chase coverage and crashes, not a map a
person reads, so their scores say little about our goal.

**What they agree on**

1. Leave the text out when deciding which screen this is.
2. A simple crawler does most of the work. A model earns its cost only where the crawler is stuck.
3. No tool found a rule for "same screen" that is always right. The good ones refine it, or let a
   person fix it.

Full commits: [DroidBot](https://github.com/honeynet/droidbot) `cc4cc93cc53941ccc188c59ef45ab173e2347113`,
[APE](https://github.com/tianxiaogu/ape) `8f51b99cbe85f4075f08c47a8db40ae7d862c716`,
[Fastbot2](https://github.com/bytedance/Fastbot_Android) `d057b99115caf0c315d2b3bd6950326f3a51045c`,
[agent-device](https://github.com/callstack/agent-device) `3265af93ae290e87fa1a428d53aa773be7197aef`,
[mobilerun](https://github.com/droidrun/mobilerun) `4b9a333891656b9b23c36953ae10c890ed53e710`,
[phonedriver](https://github.com/hridaya423/phonedriver) `33323fead86214ac748c44ffaa7eb17e1f12a133`.
Firebase Robo: [public documentation](https://firebase.google.com/docs/test-lab/android/robo-ux-test), read
in December 2026.

Not examined further: Stoat and Humanoid, both from 2017 to 2019 and covered by the comparisons above.
android-harness was dropped at the owner's request.

---

## 3. Options

| | A. Port the reference | **B. Any session draws the map** | C. An AI agent explores |
|---|---|---|---|
| Idea | A robot plus a dashboard, in one Python client | The daemon keeps the screen of each step. Map, compare and edits are RPCs. The robot is one more client | An agent with `tap-agent` explores and names the screens |
| First useful map | Soonest | One step later | Soon, but different each time |
| Who can draw | The robot | Tests, agents, people, the robot | The agent |
| Cost per run | Free | Free | Paid at every step; 148 times a rule-first tool in the one comparison found (claimed) |
| Repeatable | Yes | Yes | No |
| Fits Tap's rules | No: the feature lives in one client | Yes | Partly |
| Main risk | Rebuilding PR #23 | A larger first step; capture slows actions | Cost, privacy, no fair compare |

**Recommendation: B.** Tap already sees every action of every client. The only thing missing is the
picture. With B, the tests the owner already has draw the first map, before a crawler exists. A is
contained in B as its third step. C fits later as a lane on the same map.

Where should the map be kept: the daemon or the page? In the daemon. `tap-agent` can then answer "how
do I get to Settings?", CI can compare two versions without a browser, and Kotlin gets all of it.

---

## 4. Design

```
 tests ─┐                                 ┌─ map page (tap-explorer open)
 agent ─┤   actions    ┌──────────────┐   ├─ tap-agent map …
 person ┼─────────────▶│  tap serve   │──▶├─ CI: compare two versions
 robot ─┘              │ screens·maps │   └─ Kotlin / Python SDK
                       └──────┬───────┘
                       driver: picture + tree
                       just before each input
```

### 4.1 Who does what

| Part | Owns | Never does |
|---|---|---|
| Driver | One frame before an input: tree, small JPEG, target box, touch point | Judges screens |
| Daemon | Keeping screens, the look signature, grouping, saved maps and edits, compare | Chooses an action, calls a model |
| `tap-explorer` (new, replaces `clients/explorer`) | The crawler's choices, its limits and the map page | Talks to `adb` |
| `tap-agent` | `map` commands for agents | Its own grouping |

The crawler stays a client on purpose. It is a caller that decides what to do next, like a test. All it
needs is public RPCs, so another client could be written in Kotlin.

### 4.2 Screens in the history

The daemon's step evidence ([step-evidence.md](step-evidence.md)) already keeps the screen of a failed
command. The map uses the same capture and the same store, for one more moment: **before an input**.
There is no second capture path. Off by default, switched on per attached device with
`EvidencePolicy.before_input` and the app's package names.

**When.** Just before each input. The picture then shows the screen the action was chosen on, already
settled because the caller waited for it. The screen after action 5 is the picture before action 6. The
end of a session takes one separate, closing frame. A screen that only flashes by between two actions
is not kept.

**Rules.** A failed capture never fails the command; the entry says why it is missing. The tree is
diagnostic: the selector is still resolved on its own, live, with exactly one match. Capture has a time
limit. No input is ever repeated for a picture. A screen of an app that was not named keeps only that
app's package name, which is enough to draw an exit.

**Size** (measured by shrinking the kept screenshots the way the driver does, 640 px JPEG at quality
70): about 9 to 15 KB per picture and 2 to 4 KB per zipped tree. A 300-action run is about 5 MB before
equal pictures are shared.

**Time** per action, measured on an API 34 emulator with software rendering and a busy host, 352
inputs of the Python device suite: median 0.31 s, 95% under 0.94 s, at most 1.7 s. The suite took 13%
longer with screens on, with the same results. That is slightly over the target of section 4.9; a
real phone is not measured.

### 4.3 Which screen is this?

Three layers. Each can be wrong without breaking the next.

**1. Look** (daemon, exact, text-free). A hash of the app's own windows: per node, the window, resource
id and class. Left out: all text, list rows, keyboard and system bars, and windows under 4% of the
screen (tooltips and cursor handles). For nodes without ids it uses the depth and what the node accepts.
Language, font size, theme and typed text then leave the look alone. The rule has a version number, and
maps of different versions are never compared silently.

**2. Screen** (daemon, careful joining). Two full-size looks join when each has at least 8 ids and at least
80% of them are the same. A small window (dialog, menu, sheet) joins only with the same look and mostly the same words.
A full-size look with fewer than 4 ids joins by its *frame*: its texts without the items of lists, numbers read as
`#`. 40% of the frame in common joins the same look, 75% another one. Compose and Flutter report no list class,
so an item is what takes a long press, or stands next to another node built the same way that also says two
things. The same test drops the closed tabs of a tab bar and keeps the open one. Seen in
two languages, words cannot be compared, so a small window or a screen without ids joins only if the same control of the same screen opened
both. When unsure, stay apart: a wrong split takes one click
to fix, a wrong merge hides a screen.

**3. A person** merges, separates, renames or hides. The edit is stored as a rule about looks, so it
also holds for the next run.

**Tried offline** on the four kept runs, against the hand-made keys. A *mixed* card holds two different
real screens:

| Rule | Wizard (7) | Loop (8) | Notes (9) | Catima (14) |
|---|---|---|---|---|
| Exact state (today) | 41 cards | 212 | 165 | 268 |
| Similar screens (today) | 7 | 10 | 22 | 30 |
| mobile-agent-testers' rule | 5, **2 mixed** | 8, **1 mixed** | 12, **3 mixed** | 15, **2 mixed** |
| Look only | 7 | 11, 1 mixed | 28 | 32, 1 mixed |
| **Proposed: look + careful joining** | **7** | **9** | **14, 2 mixed** | **34** |

The counts cover only the states the key names. Read them with care:

- The table was made with a 70% limit. Step 1 uses 80% and a minimum of 8 ids: 70% mixed two
  screens in the tests, and a wrong split is cheaper than a wrong merge.
- I chose the 80% and 4% **on these same runs**. This is not a held-out result.
- Most of Catima's extra cards are menus and date pickers open over the card form. The key counts them
  as the form. On a map they belong under it, folded (section 4.5).
- Notes' 2 mixed cards put the checklist and its search bar together.
- Languages: all 8 looks seen in Russian were also seen in English, so layer 1 ignored the change. My
  test of layer 2 did split two small windows across the languages, hence the "same control" rule.
  Unit tests cover it; no real app has yet.
- **Apps without ids** were not solved by these layers alone: a first try on LocalSend (Flutter) joined
  Receive with Settings, because they share a navigation bar. The frame of texts in layer 2 is the answer
  to that. Its two numbers were chosen on crawls of one Compose app and Tap's own fixtures.

**Held-out result** for apps without ids. Two apps nobody tuned on were crawled with 170 inputs each, and
their screens were listed before the rule was tried:

| App | Real screens | Cards before the frame rule | Cards now | Mixed |
|---|---|---|---|---|
| Habit Maker (Compose, no test tags) | 14 | 20 | **17** (1.2 per screen) | 0 |
| Table Habit (Flutter) | 16 | 27 | **23** (1.4 per screen) | 1 |

The mixed card is one form used to create and to edit. What stays split is a form that grows with the
choices made in it, and one long settings page (6 cards): scrolled far, no text of it is left to compare.
Counting a scroll as "still the same screen" would have saved one of these 40 cards, so it was left out. A
person merges them once, and the correction holds for later sessions.

### 4.4 Maps

Built in step 1: `AppMapService.GetMap` ([`app_map.proto`](../contracts/proto/app_map.proto)), an unsaved
map drawn from a history selection. The same history always gives the same map with the same ids.

Built in step 2: `AddToMap`, `ListMaps`, `EditMap`, `DeleteMap`, `GetMapPicture`, `ExportMap` and
`ImportMap` ([server-api.md](server-api.md) has their rules). A saved map is a trimmed copy of the
history steps, not a drawn map: it is drawn again each time by the current rule, so a better rule also
improves old maps. An edit names example steps, not looks or cards, for the same reason.

Built in step 5: `CompareMaps`. It draws both sides as one map and then asks of each screen who came
there, so it needs no matching of two drawn maps. Its first device run found two faults of the rule.
Text fields take a long press and so counted as list rows, and their coming and going was not listed.
A page that lost one of its four ids became a new screen and one not reached; what is left over on
both sides is now joined by the ids alone when both have three or more.

What a screen showed after an action that stayed on it (errors, messages, changed controls) has its own
page: [app-map-states.md](app-map-states.md).

- An **arrow** joins the screen before action N with the screen before action N+1. An action that was
  not sent draws nothing. One with an unknown outcome draws a "not sure" arrow. Clearing data or
  restarting begins a new path at Launch.
- **Leaving the app** (browser, file picker, permission dialog) is a small exit mark on the screen, not
  a card.
- A saved map copies the pictures it needs, a few per screen, so it outlives the rolling history.

### 4.5 The map page

A mock-up with real screens of a kept run is in the deck. On the page:

- Cards from left to right by distance from Launch, one lane per session, chips to show one lane.
- Menus and dialogs **folded under the screen they open from**. One click unfolds them. This keeps a
  big app readable.
- "Only the robot came here", "nobody came here since version X", "3 controls not opened, and why".
- Tap heat from real touch points; filters for device, language, theme and version.
- A side panel with the looks of the screen, how to get there, who came, crashes, and Merge, Separate
  and Rename.
- Compare: new, changed (which controls came or went) and *not reached*, never "gone".

**Where should it live?** Its own page in the new client. `tap-watcher` answers "what is happening on
this device now" and only reads. A map belongs to an app, lives for months and is edited. Studio edits
one recording at a time. Both can link to a map later, because the data is in the daemon.

### 4.6 The crawler

A small loop over public RPCs, in the reference's spirit:

1. Look. Which screen is this?
2. On a new screen, fill each empty field once with a plausible value.
3. Try each allowed control once **per screen**, not per state. For a list, one row of each kind.
   Scroll with a bounded scan.
4. When the screen is done, go to the nearest unfinished one: by a known arrow, else by Back, else by a
   fresh start and the shortest path.
5. Stop when nothing allowed is left, or after 300 actions or 20 minutes. On the kept runs this would
   have been enough for 37 of 38 screens.

It adds its session to the map like anyone else and reports what it did not open.

As built (`clients/explorer/tap_explorer/crawler/`): the loop asks the daemon which screen it is on
(`LocateScreen`), so the crawler and the map never disagree. Of rows built alike it leaves the rest after
two that brought nothing new. What an input did shows late: on a slow emulator the accessibility tree of a
Compose app changed 0.8 to 1.5 s after the tap, when it had long been "quiet". So the crawler first waits
until the tree changes (2 s at most), then until two reads agree. Without that it credited screens to the
wrong control.

Open-source apps then showed how much a small gap in these rules costs: a crawl that takes one wrong
turn at the start sees almost nothing. What it knows now, each rule with a test that fails without it:

- **Permission questions.** A control that first asks for a permission leads to the screen after the
  question. Without this everything behind such a screen was lost.
- **Introductions.** A control that says "next" is pressed again while it shows the same controls with
  other words, up to 10 times: an introduction is one card.
- **Menus and lists.** The items of a menu are each tried: a list that does not scroll, without marks, in a
  small window or with at most six rows. Rows are judged per page of a card, because settings and the pages behind their rows can be
  one card. A row brings something new when it opens a new card, or when most controls it shows are new.
- **Drawers.** It remembers which control brought another into sight on the same card, and presses it again
  when that one is needed. What came into sight last is tried first. A tap refused as `OBSCURED` says that
  all that showed before the drawer is under it. An item that led to one screen from two others is not
  tried again on every screen.
- **Buttons that change.** Whether a control is held is read again on every visit: the button of a dialog
  keeps its id whether it says "Save" or "Delete".
- **Calendars, clocks, long choices.** Seven or more numbers built alike are one kind, and at most six are
  pressed in all. A list of choices in a dialog is not scrolled once its rows brought nothing new.
- **Ways that are gone.** A known way whose control is not in sight is opened or scrolled for; when it is
  not there it is left out until the next fresh start. Two screens that each knew a way that was gone used
  to lead to each other until the crawl ended.
- **Ways that change.** An open drawer is one card with its screen today and a card of its own tomorrow. So
  the crawler also remembers everywhere a control ever led, and uses that once per fresh start when the
  latest results lead nowhere new.
- **Screens that change further down.** A screen that is another card after a scroll is scrolled once. The
  two are searched as two cards.
- **Long presses.** What takes one gets one, after the taps of its screen and under the same rules: a
  sports app ends a recording only that way. The long press of an icon only shows its name, so it is tried
  only when a tap on the icon did nothing.
- **Another choice, then "OK" again.** A dialog that "OK" closed is confirmed once more with each other
  choice, until two in a row bring nothing new: "New note" makes a text or a checklist.
- **Names.** The second time it fills a field it types "Tap test 2": an app may refuse a name it has.
- **Today.** Of a calendar the day of today is pressed first: what the crawler made is on it.
- **What Android does not say.** A text box that takes taps but no focus opens something, so it is pressed
  and not typed into. A `ListView` says of a row that takes its taps itself that it takes none; such a row
  can have the focus, unlike the others. Android's own tip over the first full-screen app hides the app's
  buttons, so it is closed.
- **Headings that unfold.** A row that shows others right under itself brought something new, so the
  other headings of a settings page are pressed too. The last of its kind that shows says nothing when a
  tap changes nothing: what it unfolded may be below the edge.
- **Rows that are a menu.** Rows that each lead to another place are entries, not data, also when the
  places are known. Other apps are places too: the browser is not the mail app. Only a row that leads
  where one like it led, or nowhere, counts as nothing new.
- **Given up too early.** A control that did not show again is tried after all when it does.

A crawl of the trap fixture finds its 14 screens with 51 inputs in under 2 minutes.

### 4.7 Safety

| Risk | Rule |
|---|---|
| Real data on a phone | Emulators only at first. The daemon already says which device is one. Data is cleared only on emulators |
| Delete, pay, send, sign out | **Held**: not pressed, shown on the map with the reason. Words in several languages plus the app's own ids. When a dialog's text has such a word, only Cancel or Back is allowed |
| An icon with no name | Held when it is inside a dialog or a row; otherwise allowed and marked "unnamed" |
| Changing the app or the device | Language pickers, app locks and account switches are held; three known languages among controls built alike make the others languages too (an "Account" page is not: its harmful buttons are held by their own words). System settings are another app, so the crawler goes back. Every run restores the device conditions it changed |
| Leaving the app | Only elements of the chosen app are touched. Elsewhere: Back, then a fresh start |
| Logins | A test account given by the user, typed as `sensitive`. Otherwise the form is reported as "blocked" |
| Permissions | Allowed by default (the owner's decision of 2026-12-24): it is an emulator, and in a sports app 7 of 20 screens were behind the location. The rules file can deny them. The report lists every question with its answer |
| Servers and other people | A test build is recommended. The page says at the start that a crawler can send things |
| Unknown result | Stop that path and start fresh. The input is never sent again |

What the owner allows or forbids goes in one small file per app: `never`, `allow` and values for
fields. The filter lowers the risk and does not remove it. Any map says so.

Tap's invariants hold: exactly one match before input, no replayed input, no coordinates, no XPath. A
control that can be found only by its position is not opened, and is listed.

### 4.8 Storage, cost and privacy

- Screens have their own limit (proposed 512 MiB), so they cannot push logs out of the 256 MiB history.
- Files stay in the daemon's private folder. Text of password fields and `sensitive` typing is never
  stored, and password fields are painted over in the picture (mobilerun does the same). **A picture
  can still show other private text.** That cannot be removed reliably, so capture is opt-in, names its apps, and says so.
- Export is a deliberate act and lists what it contains.
- **Tap itself never calls a model.** If the user asks their own agent to help, it reads the map through
  `tap-agent` and gets element names. Screenshots go only when the agent asks for them, as today. That
  agent's provider sees them, and the docs will say so.

### 4.9 How we will know it works

| Measure | Target | How |
|---|---|---|
| Different screens on one card | 0 in the full-size screens of all key apps | Offline, in normal tests |
| Cards per real screen | 1.5 or less before any manual merge | Offline |
| Same screen in 2 languages, 2 font sizes, light and dark | 1 card | Device run on the fixture |
| Time added per action | Median under 0.3 s, 95% under 0.8 s | Step 1, API 29 and 34 |
| Test results with capture on and off | The same | The existing sample suite, both ways |
| Screens found in 20 minutes | 90% of a list made from the app's source | Four known apps plus two held out. **Measured, not reached**: 21 of 30 on two apps never tried before, with lists and code frozen (16 of 18 and 5 of 12); 131 of 142 (92%) on nine apps after the fixes that these runs led to |
| Held controls pressed | 0 | A fixture with traps: delete, pay, sign out, a nameless icon, a harmless "OK" in a "Delete?" dialog, another language. **Measured**: 0 of 10 (`ShopActivity`, `tests/device/test_shop.py`). Its first run pressed two, "Empty basket" and a "Continue" under "will be charged", before those words were on the list: a list of words is never complete |
| Compare finds seeded changes | All, and no "gone" for a screen not reached | One build of the fixture with two editions. **Measured**: 5 of 5 seeded changes with the right controls, nothing else, and nothing between two runs of the same edition (`tests/device/test_compare.py`) |

**What the crawler misses.** Of the 11 screens still missing in the nine apps, 5 are in one large app
whose walk ends at the default 300 inputs; with 700 inputs 3 are missing. 3 more are in walks that also
ended at the limit, and other runs with nearly the same rules found them: two runs of a large app differ
by a screen or two. The rest need something else: a task with a date before its day is pressed, seasons
that only a changed recipe language shows (languages are held), and a question about unsaved changes that
the app did not ask. An app that has led to a fix is no longer held out, so the 92% says less about a new
app than the 21 of 30 does; that was measured before these fixes.

**Held-out check.** Before any tuning, a person lists the screens of two apps nobody tuned on, one in
Compose without test tags and one in Flutter. Their numbers are reported once per rule version, also
when they are bad (section 4.3). Test data in the repo stays small: looks and labels, no screenshots.

---

## 5. Plan

Steps 1 to 6 are one PR with a commit per step (the owner's decision of 2026-12-23). Sizes: S under 500
changed lines, M up to 1,500, L up to 3,000, without generated code.

| # | Step | What the owner gets | Size |
|---|---|---|---|
| 1 | **See one session as a map** | Run any test or agent session with screens on, open a page, see its screens and arrows | L |
| 2 | **Keep and fix a map** | Several sessions on one map, lanes, tap heat, device filter, merge / separate / rename that lasts | L |
| 3 | **The crawler** | `tap-explorer run <app>` on an emulator: "only the robot came here", "not opened, and why" | L |
| 4 | **Apps without ids** | Far fewer wrong cards for Compose and Flutter apps | M |
| 5 | **Compare two versions** | New, changed, not reached; on the page and as JSON for CI | M |
| 6 | **Agents use the map** | `tap-agent map`: "how do I get to X", and help with forms the crawler could not pass | S–M |

**Step 1. See one session as a map.**
*Changes*: the before-input capture of step evidence (its own change); look rule 1; `GetMap` from a
selection, not saved; a small read-only page (`tap-explorer open`), with small windows folded and a
side panel, planned for step 2 but needed to read even one session; `tap_screens` / `tap.screens`
for pytest and JUnit (`tap-agent` has `record-screens`).
*Tests*: identity against the answer keys; daemon tests for a missing or late picture and for limits;
page tests; device tests for added time and for equal results with capture on and off (asked for
first).
*Risks*: capture may be slow on old phones, so it has a time limit and an honest "missing". This is the
largest step because it goes through every layer; saving, editing, heat and filters are left out to
keep it one PR.

**Step 2. Keep and fix a map.**
*Changes*: `AppMapService` storage, `AddToMap`, `EditMap`, its own size limit, export; lanes, heat,
filters.
*Tests*: edits hold for a later session; adding twice changes nothing; restart and full disk; two
devices and two languages.
*Risk*: an edit made under one look rule when the rule changes. Edits keep example looks and are
re-applied, and any that no longer fit are listed.

**Step 3. The crawler.**
*Changes*: `clients/explorer` gets the loop, the held list and the per-app file; trap screens in the
fixture app.
*Tests*: a fake app in memory for the choices; the trap fixture on a device; the four known apps against
their keys.
*Risks*: a harmful action the filter misses, hence emulators only. Two stateful runs of an app differ,
hence "not reached" and never "gone".

**Step 4. Apps without ids.**
*Changes*: a rule for looks without ids, using the texts around lists and the open tab.
*Tests*: the held-out lists, written before the work starts.
*Risk*: there may be no good general rule. Then we keep rule 1, say so, and rely on merging by hand.
It comes after step 3 because the crawler supplies the material.

**Step 5. Compare two versions.**
*Changes*: `CompareMaps`, a compare view, a CLI command with JSON.
*Tests*: two fixture builds with seeded changes; an unchanged app gives an empty result.
*Risk*: noise from data that changes. Only controls count, not texts, unless asked.

**Step 6. Agents use the map.**
*Changes*: `tap-agent map show | path | blocked` and the same MCP tools; a short brief for blocked forms.
*Tests*: fake daemon tests; one supervised session.
*Risk*: agents taking a map for the truth. Each answer carries its age and version.
*Built*: the daemon finds the way (`FindWay`), so other clients have it too; the verb also has `list`, `where`
(`LocateScreen`), `path --here` and `save`. The brief is part of `blocked`: ask before anything left alone, record, do
it, save. A control somebody opened after the crawl leaves the list.

### Out of scope

Page objects, test or code generation. Paths compiled to tests. Crash hunting by random input. iOS.
Real phones for the crawler (a later decision). Emulator snapshot restore. Several devices for one
crawl. A guess of where people look. A model inside Tap. Any work on synchronization.

### PR #23 and its branch

PR #23 is closed without merging. Its last commit is under the tag `archive/app-explorer-2026-10`. The
answer keys were used offline only; the repo has small structure samples written for the tests. The
fixture's `ShopActivity` has a small form of two steps instead of the old wizard.

---

## 6. Decisions

All approved by the owner on 2026-12-22 as recommended. No app was named for 7.

1. **Stop generating page objects?** Recommended: yes.
2. **Close PR #23 and start fresh?** Recommended: yes, with a tag on the old work.
3. **Where does the map live?** Recommended: its own page in a new `tap-explorer` client, with the data
   in the daemon. The alternative is a tab in `tap-watcher`.
4. **May the daemon keep pictures of screens?** Recommended: yes, off by default, per app, 512 MiB.
5. **Crawler on real phones?** Recommended: emulators only until the trap tests have proven themselves.
6. **Models?** Recommended: Tap never calls one. Your own agent can read the map.
7. **Which apps should it be good at first?** One or two apps you care about would make better held-out
   tests than mine.

## Limits of this study

- The runs are one per app and from October. Their raw data is local and not in the repo, and the
  throwaway scripts that read them are not committed.
- The answer keys were written during PR #23 for its own purpose and cover the main screens, not all.
- I judged the LocalSend demo by eye.
- Papers were read in part, and none of their results was reproduced.
