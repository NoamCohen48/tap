---
theme: default
title: A map of your app
info: App Explorer redesign for Tap. Details in ../app-explorer-redesign.md
fonts:
  provider: none
colorSchema: light
transition: none
mdc: false
class: dark
---

<div style="position:absolute;left:48px;top:150px;width:370px">
<h1 style="font-size:50px;line-height:1.05">A map of<br>your app</h1>
<p style="font-size:20px;margin-top:18px;color:#c6d0da">Every screen, how you get there, and who went there.</p>
<p style="font-size:14px;margin-top:92px;color:#95a2af">Tap App Explorer: today, others, and what to build</p>
</div>
<CoverMap />

<!--
Nothing here is built yet. This is the design and the plan. The full text, with sources, is in .docs/app-explorer-redesign.md.

The screens come from Catima, an open-source loyalty card app (GPL-3.0-or-later), from a run we kept on disk. No device was used for this work.
-->

---

# You asked for three things

<div class="asks">
<div><b>See the app</b><span>One picture with every screen, like in mobile-agent-testers</span></div>
<div><b>Our own explorer</b><span>A new Tap client that walks through the app by itself</span></div>
<div><b>No code generator</b><span>Tap should show and check apps, not write page objects</span></div>
</div>
<div class="bar"><i></i></div>
<p style="margin-top:12px;font-size:19px"><b>Draft PR #23 does the opposite.</b> 37% of its product code only serves page objects.</p>

<style>
.asks { display:grid; grid-template-columns:repeat(3,1fr); gap:36px; margin-top:58px }
.bar { margin-top:76px; height:26px; background:#dde3e9; border-radius:4px; overflow:hidden } .bar i { display:block; width:37%; height:100%; background:var(--touch) }
.asks div { border-top:3px solid var(--ink); padding-top:14px }
.asks b { display:block; font-size:23px; margin-bottom:8px }
.asks span { color:var(--soft); font-size:17px }
</style>

<!--
From the owner's messages: build one like that as a new client, the screen that shows every state of the app is the part they liked, and Tap must not become a code generator.

PR #23 is 19,431 added lines. 2,605 of the 7,043 lines of product Python are only for page objects: drafting, scoring, replaying and model-written rules. Much of the crawler also exists to learn preconditions for them.
-->

---

# How today's explorer works

<div class="loop">
<svg width="884" height="350" viewBox="0 0 884 350">
<defs><marker id="a" viewBox="0 0 8 8" refX="7" refY="4" markerWidth="7" markerHeight="7" orient="auto"><path d="M0 0L8 4L0 8z" fill="#17202a"/></marker></defs>
<g fill="none" stroke="#17202a" stroke-width="2" marker-end="url(#a)">
<path d="M170 95H222"/><path d="M392 95H444"/><path d="M614 95H666"/><path d="M751 142V196H92V148"/>
<path d="M751 142V262H638" stroke-dasharray="5 5"/><path d="M448 262H392" stroke-dasharray="5 5"/>
</g>
<g class="b"><rect x="14" y="48" width="156" height="92"/><rect x="226" y="48" width="166" height="92"/><rect x="448" y="48" width="166" height="92"/><rect x="670" y="48" width="162" height="92"/></g>
<g class="b out"><rect x="448" y="220" width="186" height="84"/><rect x="222" y="220" width="170" height="84"/></g>
<g class="h"><text x="28" y="78">1. Look</text><text x="240" y="78">2. Name it</text><text x="462" y="78">3. Choose</text><text x="684" y="78">4. Act once</text><text x="462" y="250">Draft page objects</text><text x="236" y="250">Replay and score</text></g>
<g class="s"><text x="28" y="101">Picture and</text><text x="28" y="119">element tree</text><text x="240" y="101">New text or a new</text><text x="240" y="119">flag = a new state</text><text x="462" y="101">What helps the</text><text x="462" y="119">generated code?</text><text x="684" y="101">Only on exactly</text><text x="684" y="119">one match</text><text x="462" y="273">Python that</text><text x="462" y="291">a person edits</text><text x="236" y="273">Restore a snapshot,</text><text x="236" y="291">walk the route again</text><text x="420" y="188" text-anchor="middle">up to 1,400 times</text></g>
</svg>
</div>
<p class="foot">Checked for this deck: 342 Python tests and 6 page tests pass. The emulator job on the PR fails.</p>

<style>
.loop { margin-top:26px }
.b rect { fill:#f2f5f8; stroke:#c3ccd5; rx:8px } .out rect { fill:#fff1ec; stroke:#ffb59c }
.h text { font-size:17px; font-weight:700; fill:#17202a } .s text { font-size:14.5px; fill:#56616e }
</style>

<!--
Step 4 is the good part. The explorer writes its intent first, checks for exactly one match, acts once, and stops when the result is unknown. That follows Tap's rules and it held in every run.

Step 2 has two answers at once: an exact hash of everything on screen, and "similar" clusters with many special rules.

Step 3 has four levels of priority, and most work comes from preconditions of generated methods.

To go back it clears the app or restores an emulator snapshot with its own adb call, which breaks the rule that only the daemon talks to adb.
-->

---

# It found the screens early, then kept going

Four kept runs together: a small fixture, Loop Habit Tracker, Fossify Notes and Catima

<FoundChart style="margin-top:14px" />

<!--
"Screens" are the 38 main screens a person wrote down in the answer keys of the four apps.

100 actions: 27 of 38. 300 actions: 37 of 38. The last one, Catima's card view, came at action 1,086.

The good news: a simple crawler with a budget of 300 actions is enough for a useful map. That is 17 to 26 minutes at the old speed of 3.4 to 5.3 seconds per action.

These are one run per app, so read it as a strong hint and not as a law.
-->

---

# What went wrong

<div class="wrong">
<div><strong>268</strong><p>states recorded for the 14 main screens of Catima. No one can read that map.</p></div>
<div><strong>About half</strong><p>of all actions only walked back to a place it already knew.</p></div>
<div><strong>1 in 3</strong><p>drafted methods was right on apps it was not tuned on.</p></div>
<div class="ru"><Phone src="home-ru" :w="104" :h="196"/><p><strong>It changed the app</strong><br>to Russian. The safety filter reads one label, in English. An "OK" in a delete dialog passes too.</p></div>
</div>

<style>
.wrong { display:grid; grid-template-columns:repeat(3,1fr); gap:30px 40px; margin-top:32px }
.wrong > div > strong { font-size:36px; line-height:1.1; letter-spacing:-.02em }
.wrong p { margin-top:8px; font-size:16.5px }
.ru { grid-column:1/-1; display:flex; gap:24px; align-items:center; border-top:1px solid var(--line); padding-top:22px }
.ru p { max-width:470px; margin:0 } .ru p strong { font-size:22px }
</style>

<!--
268 is the number of exact states among the ones the key names. The whole Catima run has 410.

Walking back: 58% on the wizard, 54% Loop, 53% Notes, 43% Catima.

Method precision on the two held-out apps was 0.346 (Notes) and 0.351 (Catima). Preconditions: 2 of 5 and 2 of 6. The score was kept by the PR itself, on frozen keys.

The safety findings are in .docs/app-explorer-review.md.
-->

---

# Keep the ideas, start the code fresh

<div class="krd">
<div><h2 style="color:var(--good)">Keep</h2><ul><li>One match, one try, stop when unsure</li><li>"Not opened, and why"</li><li>Hand-made answer keys</li><li>The small test app</li></ul></div>
<div><h2>Rewrite</h2><ul><li>Which screen is this?</li><li>What to try next</li><li>Storage</li><li>The page</li></ul></div>
<div><h2 style="color:var(--bad)">Drop</h2><ul><li>Page-object drafts</li><li>Their scoring and replay</li><li>Rules written by a model</li><li>4.5 MB of test data</li></ul></div>
</div>
<p style="margin-top:38px;font-size:18px"><b>Since then, <code>main</code> learned most of the hard parts:</b> kept history, a picture before each tap, windows and refs, safe scrolling, crash records.</p>

<style>
.krd { display:grid; grid-template-columns:repeat(3,1fr); gap:40px; margin-top:34px }
.krd h2 { font-size:22px; font-weight:700; margin:0; padding-bottom:8px; border-bottom:1px solid var(--line) }
.krd ul { list-style:none; margin:6px 0 0; padding:0 } .krd li { margin:0; padding:7px 0; font-size:17px }
</style>

<!--
Rebase, extract or start fresh? Fresh. The branch is 143 commits behind. A trial merge conflicts in only three files, so it could be rebased, but it would carry the design we want to leave.

What landed on main and helps: HistoryService, visual checkpoints (#88), dispatch outcomes (#90), window kinds and interactive flags in snapshots, bounded scans, crash and ANR records, emulator controls (#93).

The history document lists "no automatic screen capture per step" as a known gap. That is exactly the piece the map needs.
-->

---

# The reference: mobile-agent-testers

<div style="display:flex;gap:28px;margin-top:16px">
<img src="/mobile-agent-testers-map.jpg" style="width:610px;border-radius:8px;border:1px solid var(--line)" />
<ul class="take">
<li><b>Left to right</b>from the launch screen</li>
<li><b>One line per tester,</b>dashed when only the robot went</li>
<li><b>Pale cards</b>no tester has seen</li>
<li><b>Glowing spots</b>where taps landed</li>
<li><b>No model needed</b>for the robot or the map</li>
</ul>
</div>
<p class="foot">Screenshot: pierridotite/mobile-agent-testers at fd5cab6, MIT, © 2026 Pierre Raffalli. The app shown is LocalSend.</p>

<style>
.take { list-style:none; padding:0; margin:0; display:flex; flex-direction:column; justify-content:space-between }
.take li { margin:0; padding:0; color:var(--soft); font-size:15.5px } .take b { display:block; color:var(--ink); font-size:17px }
</style>

<!--
Its robot is one Python file. On each screen it fills empty fields once, taps each control once, goes back, or clears the app and walks the path again. 150 taps, 15 minutes, 8 levels by default.

It does not scroll, and taps coordinates through adb.

Same screen means: 60% of the ids in common, or without ids, 85% the same layout. A person can merge cards and undo it.

It compares a kept map with a new run: new, changed, not reached. It never says "gone". We should copy that honesty.
-->

---

# I ran its map code on its own demo

174 screenshots of LocalSend became 28 cards. I compared the cards by eye

<Waffle />
<p style="margin-top:30px;font-size:18px"><b>Good enough to be useful, and not exact.</b> Our map must be easy to correct by hand.</p>

<!--
This is my own check, not a claim from the project. The dashboard's grouping ran on the public demo data.

The split screens: Receive with its info popup (2 cards), Settings (2), the app list (3). The mixed cards: "Type message" with "Favorites" and an error; and "Favorites" with "Add to favorites".

It covers about 22 different screens and dialogs of the app.

Its reliability page is honest too: a path an agent has just recorded passed its first replay in 22 of 40 and 4 of 10 cases on LocalSend and 0 of 10 on AnkiDroid. That is about turning paths into tests, which we are not doing.
-->

---

# What the other tools teach

<table class="plain" style="margin-top:22px">
<thead><tr><th>Tool</th><th>When are two screens the same?</th><th>Lesson for us</th></tr></thead>
<tbody>
<tr><td>DroidBot</td><td>Same page and same elements, with text left out in one variant</td><td>Leave the text out</td></tr>
<tr><td>APE</td><td>Starts rough, splits a screen when the same tap gives different results</td><td>No fixed rule is always right</td></tr>
<tr><td>LLM-Explorer</td><td>Same elements after removing text and scroll</td><td>For this, a simple rule beat a model *</td></tr>
<tr><td>LLMDroid</td><td>Uses the crawler it extends</td><td>Ask a model only when stuck *</td></tr>
<tr><td>Firebase Robo</td><td>Not published</td><td>Same settings, same order; shows a crawl graph *</td></tr>
<tr><td>phonedriver</td><td>No map</td><td>Hold "Pay" and "Delete", ask the person *</td></tr>
</tbody></table>
<p class="foot">* Claimed by its authors, not checked by me. The first two were read in the code. Pinned commits and links are in the document.</p>

<!--
LLM-Explorer reports $0.11 per app against $16.31 for a tool that asks a model at every step, on 20 apps, with 4 to 35% more activity coverage. Not verified by me.

LLMDroid reports about 26% more code coverage by asking a model only when coverage stops growing. Not verified.

Also looked at: Fastbot2, TimeMachine, EpiDroid, agent-device, mobilerun. Most of these hunt crashes or coverage. None aims at a map that a person reads, so their scores say little about our goal.
-->

---

# The hard question: is this the same screen?

<div class="pairs">
<div><div class="p"><Phone src="import" :w="134" :h="262"/><Phone src="import-ru" :w="134" :h="262"/></div><b class="y">Same</b><span>Another language</span></div>
<div><div class="p"><Phone src="form-empty" :w="134" :h="262"/><Phone src="form-filled" :w="134" :h="262"/></div><b class="y">Same</b><span>Text typed, keyboard open</span></div>
<div><div class="p"><Phone src="exit" :w="134" :h="262"/><Phone src="warning" :w="134" :h="262"/></div><b class="n">Different</b><span>Two dialogs, same layout</span></div>
</div>
<p style="margin-top:20px;font-size:17px"><b>The rule:</b> compare layout, never text. For small dialogs, look at the words too. If unsure, keep two cards. You can merge them, and it stays merged.</p>

<style>
.pairs { display:grid; grid-template-columns:repeat(3,auto); justify-content:space-between; margin-top:20px }
.p { display:flex; gap:8px; margin-bottom:9px } .pairs b { font-size:18px; margin-right:9px } .pairs span { color:var(--soft); font-size:15.5px }
.y { color:var(--good) } .n { color:var(--bad) }
</style>

<!--
Three layers.

1. The look: a text-free fingerprint of the app's own windows, made by the daemon. List rows, keyboard and system bars are left out.

2. The screen: two full-size looks join when at least 70% of their ids are shared. Dialogs and menus join only with the same look and mostly the same words. Across languages, words cannot be compared, so the same button must have opened both.

3. The person: merge, separate, rename. Saved as a rule, so it holds for the next run.

A wrong split costs one click. A wrong merge hides a screen. So we lean towards splitting.

Screens: Catima, GPL-3.0-or-later, © Sylvia van Os and contributors.
-->

---

# Tried on the four old runs

Cards made for the main screens. Fewer is better, as long as no card mixes two screens.

<table class="plain t" style="margin-top:22px">
<thead><tr><th>Rule</th><th>Test app<br>7 screens</th><th>Loop<br>8 screens</th><th>Notes<br>9 screens</th><th>Catima<br>14 screens</th></tr></thead>
<tbody class="num">
<tr><td>Today, exact states</td><td>41</td><td>212</td><td>165</td><td>268</td></tr>
<tr><td>mobile-agent-testers</td><td>5 <i>2 mixed</i></td><td>8 <i>1 mixed</i></td><td>12 <i>3 mixed</i></td><td>15 <i>2 mixed</i></td></tr>
<tr class="us"><td>Proposed</td><td>7</td><td>9</td><td>14 <i>2 mixed</i></td><td>34</td></tr>
</tbody></table>
<div class="caveat">
<p><b>Tuned on these same runs.</b> A fair test needs new apps.</p>
<p><b>Catima's extras</b> are mostly menus and date pickers. The page folds them under their screen.</p>
<p><b>Apps without ids are not solved.</b> Flutter and many Compose apps get their own step.</p>
</div>

<style>
.t td { font-size:19px; padding:11px 12px 11px 0 } .t td:first-child { font-size:16px } .t i { font-style:normal; font-size:13.5px; color:var(--bad); font-weight:600; margin-left:5px }
.us td { background:#eef5fd !important } .us td:first-child { padding-left:10px }
.caveat { display:grid; grid-template-columns:repeat(3,1fr); gap:32px; margin-top:28px; font-size:15.5px } .caveat b { display:block }
</style>

<!--
This is an offline replay of runs kept on disk, against hand-made keys. No device.

The keys cover only the main screens, so other cards are not counted here. Whole runs give 7, 24, 35 and 54 cards.

Notes' mixed cards put the checklist together with its search bar.

On LocalSend (Flutter, no ids) a first version wrongly joined Receive with Settings, since they share the navigation bar.
-->

---

# Three ways to build it

<div class="opts">
<div><h2>A. Port the robot</h2><p>A crawler and a page in one Python client, like the reference.</p><ul><li>Fastest to a first map</li><li>Only the robot can draw it</li><li>Other clients get nothing</li></ul></div>
<div class="pick"><h2>B. Any session draws the map</h2><p>The daemon keeps the screen of each step. The crawler is just one more visitor.</p><ul><li>Your tests draw a map on day one</li><li>Free to run, no model involved</li><li>Bigger first step</li></ul><em>Recommended</em></div>
<div><h2>C. An AI agent explores</h2><p>A model decides every step.</p><ul><li>Handles odd forms well</li><li>Costs money on every step</li><li>Two runs are hard to compare</li></ul></div>
</div>
<p style="margin-top:26px;font-size:17px">B contains A as its third step. C can join later as one more line on the same map.</p>

<style>
.opts { display:grid; grid-template-columns:1fr 1.18fr 1fr; gap:22px; margin-top:28px; align-items:start }
.opts > div { padding:18px 18px 16px; border:1px solid var(--line); border-radius:10px }
.opts .pick { border:2px solid var(--ink); position:relative; padding-bottom:20px }
.opts h2 { font-size:20px; font-weight:700; margin:0 0 6px; line-height:1.2 } .opts p { font-size:15.5px; color:var(--soft) }
.opts ul { margin:12px 0 0; padding:0; list-style:none } .opts li { font-size:15.5px; margin:0; padding:6px 0; border-top:1px solid var(--line) }
.opts em { position:absolute; top:-12px; right:16px; background:var(--ink); color:#fff; font-style:normal; font-size:13px; font-weight:600; padding:2px 10px; border-radius:11px }
</style>

<!--
Tap already sees every action of every client: tests, agents, people using Studio. The only missing piece is the picture. With B, the tests you already have draw the first map before any crawler exists.

Why not only a Python client? Features belong in the daemon, so Kotlin, Python, the agent tool and CI all get the map.

C is not lost. An agent can be a lane on the map, and later help with forms the crawler could not pass.
-->

---

# What you would see

<AppMap style="margin-top:10px" />
<p class="foot" style="bottom:7px;font-size:11px">Mock-up. The screens are real, from a kept Catima run (GPL-3.0-or-later, © Sylvia van Os and contributors). Lines, taps and counts are drawn by hand.</p>

<!--
In the live deck the three names at the top are buttons: click one to see only that path.

Dashed card: only the crawler came here. "+7 inside": menus and dialogs folded under the screen that opens them. "2 held": controls the crawler did not press, with the reason in the panel. Orange spots: real taps.

"Not reached" never means "gone". The page will always say which one it knows.

It is its own page. tap-watcher answers "what is happening on this device now" and only reads. A map belongs to an app, lives for months and is edited.
-->

---

# How it fits in Tap

<svg width="884" height="392" viewBox="0 0 884 392" class="arch">
<defs><marker id="b" viewBox="0 0 8 8" refX="7" refY="4" markerWidth="7" markerHeight="7" orient="auto"><path d="M0 0L8 4L0 8z" fill="#17202a"/></marker></defs>
<g class="box"><rect x="0" y="26" width="150" height="44"/><rect x="0" y="82" width="150" height="44"/><rect x="0" y="138" width="150" height="44"/><rect x="0" y="194" width="150" height="44" stroke-dasharray="5 4"/></g>
<g class="n"><text x="16" y="53">Your tests</text><text x="16" y="109">An AI agent</text><text x="16" y="165">A person</text><text x="16" y="221">The crawler</text></g>
<rect x="268" y="26" width="330" height="212" rx="10" fill="#17202a"/>
<text x="288" y="56" class="dk h">tap serve</text>
<g class="in"><rect x="288" y="74" width="290" height="62"/><rect x="288" y="154" width="290" height="62"/></g>
<text x="304" y="99" class="dk b">Step screens</text><text x="304" y="120" class="dk s">kept with the history, off by default</text>
<text x="304" y="179" class="dk b">App map</text><text x="304" y="200" class="dk s">group, save, merge, compare</text>
<rect x="268" y="300" width="330" height="72" rx="8" fill="#fff1ec" stroke="#ffb59c"/>
<text x="288" y="330" class="nm">Driver on the device</text><text x="288" y="353" class="sm">picture + tree just before each input</text>
<g class="box"><rect x="716" y="26" width="168" height="44"/><rect x="716" y="82" width="168" height="44"/><rect x="716" y="138" width="168" height="44"/><rect x="716" y="194" width="168" height="44"/></g>
<g class="n"><text x="732" y="53">The map page</text><text x="732" y="109">tap-agent</text><text x="732" y="165">CI compare</text><text x="732" y="221">Kotlin, Python</text></g>
<g fill="none" stroke="#17202a" stroke-width="2" marker-end="url(#b)"><path d="M150 48C200 48 210 92 264 100"/><path d="M150 104H264"/><path d="M150 160C200 160 210 116 264 109"/><path d="M150 216C205 216 210 126 264 113"/>
<path d="M598 185C660 185 650 48 712 48"/><path d="M598 185C660 185 650 104 712 104"/><path d="M598 185C650 185 660 160 712 160"/><path d="M598 185C650 185 660 216 712 216"/><path d="M400 238V296"/><path d="M466 300V242"/></g>
<text x="207" y="20" class="sm" text-anchor="middle">actions</text><text x="656" y="20" class="sm" text-anchor="middle">RPCs</text>
<text x="0" y="330" class="nm">Capture</text><text x="0" y="353" class="sm">about 17 KB per step,</text><text x="0" y="372" class="sm">5 MB for 300 steps</text>
<text x="640" y="330" class="nm">Never blocks a test</text><text x="640" y="353" class="sm">if a picture fails, the</text><text x="640" y="372" class="sm">map says it is missing</text>
</svg>

<style>
.arch { margin-top:16px } .box rect { fill:#f2f5f8; stroke:#aab4be; rx:8px } .in rect { fill:#2a3644; rx:7px }
.arch text { font-size:16px; fill:#17202a } .n text, .nm { font-weight:650 } .sm { font-size:14.5px !important; fill:#56616e !important }
.arch .dk { fill:#fff } .arch .h { font-size:19px; font-weight:700 } .arch .b { font-weight:650; font-size:17px } .arch .s { font-size:14.5px; fill:#c6d0da }
</style>

<!--
New RPCs: SetStepScreens (switch capture on for one attached device and named apps), ReadScreen, and AppMapService: AddToMap, GetMap, ListMaps, EditMap, CompareMaps, ExportMap, DeleteMap. Sketches are in the document.

The driver already takes a small picture before a tap (visual checkpoints, #88). We extend that to all inputs and add the tree. The picture before action 6 is also the result of action 5, so no extra waiting is needed.

17 KB is measured by shrinking old screenshots the same way. The time cost is not known yet; step 1 measures it. Goal: median under 0.3 seconds.

The crawler stays a client because it only decides what to do next, like a test does.
-->

---

# Safe by default

<div class="safe">
<div class="dlg"><b>Delete card?</b><p>This cannot be undone.</p><div><span class="ok">Cancel</span><span class="no">OK</span></div><small>The crawler reads the whole dialog, so this "OK" is held</small></div>
<ul>
<li><b>Emulators only</b> at first. App data is cleared only there</li>
<li><b>Held, never pressed:</b> delete, pay, send, sign out, nameless icons in dialogs, language and account settings</li>
<li><b>Everything held is on the map,</b> with the reason</li>
<li><b>Unknown result?</b> Leave that path. Never send it twice</li>
<li><b>Pictures stay on your machine.</b> Off by default. Tap never calls a model</li>
</ul>
</div>
<p class="foot">A filter lowers the risk and does not remove it. Use a test build and a test account.</p>

<style>
.safe { display:grid; grid-template-columns:300px 1fr; gap:54px; margin-top:40px; align-items:center }
.dlg { background:var(--wash); border-radius:16px; padding:22px 24px; box-shadow:0 1px 0 var(--line) } .dlg b { font-size:21px } .dlg p { color:var(--soft); margin:6px 0 26px }
.dlg div { display:flex; justify-content:flex-end; gap:12px; font-weight:650 } .dlg div span { padding:7px 16px; border-radius:8px }
.ok { border:2px solid var(--good); color:var(--good) } .no { border:2px dashed var(--robot); color:var(--robot); text-decoration:line-through }
.dlg small { display:block; margin-top:20px; color:var(--soft); font-size:13.5px; line-height:1.35 }
.safe ul { list-style:none; margin:0; padding:0 } .safe li { margin:0; padding:10px 0; border-bottom:1px solid var(--line); font-size:16.5px }
</style>

<!--
Tap's own rules stay: exactly one match before input, no replayed input, no coordinates, no XPath. A control that can be found only by its position is not opened, and is listed.

One small file per app lets you say never, allow, and which values to type. Passwords go through the existing sensitive typing and never reach the history.

A picture can still show private text and we cannot reliably remove it. That is why capture is off by default and names its apps.

If you ask your own agent to read the map, its model provider sees what it reads: names by default, pictures only if it asks for them.
-->

---

# The plan: a useful map first, the crawler third

<div class="plan">
<div class="s first"><i>1</i><b>See one session as a map</b><span>Run any test, open the page, see its screens</span><u>Large</u></div>
<div class="s"><i>2</i><b>Keep and fix a map</b><span>Many sessions, taps, merge and rename</span><u>Large</u></div>
<div class="s"><i>3</i><b>The crawler</b><span>What nobody visits, what was not opened and why</span><u>Large</u></div>
<div class="s"><i>4</i><b>Apps without ids</b><span>Better cards for Flutter and Compose</span><u>Medium</u></div>
<div class="s"><i>5</i><b>Compare two versions</b><span>New, changed, not reached. Page and CI</span><u>Medium</u></div>
<div class="s"><i>6</i><b>Agents use the map</b><span>"How do I get to Settings?"</span><u>Small</u></div>
</div>
<p class="foot">Each step is one PR and is useful alone. Not planned: generated code, iOS, crash hunting, real phones for the crawler.</p>

<style>
.plan { margin-top:22px } .s { display:grid; grid-template-columns:40px 270px 1fr 80px; align-items:center; padding:11px 14px 11px 0; border-bottom:1px solid var(--line) }
.s i { font-style:normal; font-weight:700; font-size:20px; color:var(--soft); padding-left:14px } .s b { font-size:18px } .s span { color:var(--soft); font-size:16px } .s u { text-decoration:none; text-align:right; font-size:14.5px; color:var(--soft) }
.first { background:var(--ink); border-radius:8px; border:0 } .first i, .first b { color:#fff } .first span, .first u { color:#c6d0da }
</style>

<!--
Large means up to 3,000 changed lines, medium up to 1,500, small under 500, without generated code.

Step 1 is the largest risk because it goes through every layer: driver capture, daemon, RPC, a read-only page and the switch in both SDKs. Saving, editing, the heat map and filters are left out so it stays one PR.

Step 4 is after the crawler because the crawler supplies the material. There may be no good general rule. Then we say so and rely on merging by hand.

PR #23: if you agree, close it without merging, tag its last commit, and move over only the answer keys (step 1) and the small test app (step 3).
-->

---

# How we will know it works

<table class="plain" style="margin-top:26px;font-size:17px">
<tbody>
<tr><td>Nothing hidden</td><td>No full-size card mixes two screens in our four known apps</td></tr>
<tr><td>Readable</td><td>At most 1.5 cards per real screen before you fix anything</td></tr>
<tr><td>Complete enough</td><td>90% of a person's screen list in 20 minutes</td></tr>
<tr><td>Safe</td><td>No held button pressed in a test app full of traps</td></tr>
<tr><td>Cheap</td><td>Under 0.3 s added to a typical action, and the same test results</td></tr>
<tr><td>Fair</td><td>Two apps nobody tuned on, listed by a person first. We report them even if bad</td></tr>
</tbody></table>

<style> td { padding-top:16px !important; padding-bottom:16px !important } </style>

<!--
Every PR runs the offline checks against the answer keys. Device runs are asked for first.

The two new apps: one Flutter, one Compose without test tags. Better if they are apps you care about.

Compare gets its own check: two builds of the test app with planted changes. It must find all of them and must not call an unvisited screen "gone".
-->

---

# What I need from you

<div class="ask">
<div><b>1</b><p><strong>Stop generating page objects?</strong>Yes</p></div>
<div><b>2</b><p><strong>Close PR #23 and start fresh?</strong>Yes, with a tag on the old work</p></div>
<div><b>3</b><p><strong>Where does the map live?</strong>Its own page, data in the daemon</p></div>
<div><b>4</b><p><strong>May the daemon keep screen pictures?</strong>Yes, off by default, up to 512 MB</p></div>
<div><b>5</b><p><strong>Crawler on real phones?</strong>Not yet, emulators only</p></div>
<div><b>6</b><p><strong>Which two apps should it be good at?</strong>Your choice</p></div>
</div>
<p style="margin-top:34px;font-size:18px">The answers shown are what I recommend. With a yes on 1 to 4, step 1 can start.</p>

<style>
.ask { display:grid; grid-template-columns:1fr 1fr; gap:0 48px; margin-top:28px } .ask div { display:flex; gap:16px; border-top:1px solid var(--line); padding:22px 0 }
.ask b { font-size:22px; color:var(--soft); width:18px } .ask p { font-size:16.5px; color:var(--soft) } .ask strong { display:block; font-size:18.5px; color:var(--ink) }
</style>

<!--
A seventh point, for the record: Tap itself never calls a model. Your own agent may read the map through tap-agent. Say so if you want something else.

Everything is in .docs/app-explorer-redesign.md. Nothing was pushed, PR #23 is unchanged, and no device was used.
-->
