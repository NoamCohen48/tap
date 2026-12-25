---
theme: default
title: From the app map to a proven test
info: Proposal for tap-author. Details in ../test-author.md
fonts:
  provider: none
colorSchema: light
transition: none
mdc: false
class: dark
---

<div style="position:absolute;left:48px;top:140px;width:400px">
<h1 style="font-size:48px;line-height:1.05">Say what to test.<br>Get a test that passed.</h1>
<p style="font-size:20px;margin-top:20px;color:#c6d0da">The app map already knows the way. You decide what must be true.</p>
<p style="font-size:14px;margin-top:70px;color:#95a2af">tap-author, a proposal. Nothing is built yet.</p>
</div>
<div class="fan"><Phone src="home" :w="142" :h="300"/><Phone src="form-filled" :w="142" :h="300"/><Phone src="exit" :w="142" :h="300"/></div>

<style>
.fan { position:absolute; right:32px; top:110px; display:flex; gap:14px } .fan .phone { border-color:#3b4856 } .fan .phone:nth-child(3) { outline:3px solid var(--touch); outline-offset:3px }
</style>

<!--
The full text is in .docs/test-author.md. Screens: Catima, an open-source loyalty card app, GPL-3.0-or-later, © Sylvia van Os and contributors. No device was used for this proposal.
-->

---

# The map knows the way, but not what is right

<div class="two">
<div><h2>The map knows</h2><ul><li>Every screen somebody reached</li><li>What was pressed to get there</li><li>Messages the app showed, and after what</li><li>Where only the crawler went</li></ul></div>
<div><h2 class="you">Only you know</h2><ul><li>What is worth testing</li><li>What the app <b>should</b> do</li><li>The state it must start from</li><li>Which values to type</li></ul></div>
</div>
<p style="margin-top:40px;font-size:19px"><b>So Tap finds and proves the path. You choose the goal and the check.</b></p>

<style>
.two { display:grid; grid-template-columns:1fr 1fr; gap:56px; margin-top:34px }
.two h2 { font-size:22px; font-weight:700; margin:0; padding-bottom:9px; border-bottom:2px solid var(--ink) } .two .you { border-color:var(--touch) }
.two ul { list-style:none; margin:4px 0 0; padding:0 } .two li { margin:0; padding:11px 0; font-size:18px; border-bottom:1px solid var(--line) }
</style>

<!--
The map holds what the app did. If the app has a bug, the map holds the bug too. That is why no check is ever ticked for you.
-->

---

# Example: leaving a half-filled card must ask first

<div class="way">
<div><Phone src="home" :w="134" :h="278"/><b>Start</b><span>No cards yet</span></div>
<i>Tap<br><b>Add</b></i>
<div><Phone src="scan" :w="134" :h="278"/><b>Scan barcode</b><span>Choose "no barcode"</span></div>
<i>Two<br>more taps</i>
<div><Phone src="form-filled" :w="134" :h="278"/><b>Add card</b><span>Type "Grace" in Name</span></div>
<i>Press<br><b>Back</b></i>
<div class="goal"><Phone src="exit" :w="134" :h="278"/><b>Check</b><span>"Leave without saving?"</span></div>
</div>
<p style="margin-top:20px;font-size:17px">You pick the last screen and the start. <b>Tap fills in everything between,</b> and asks for the name.</p>

<style>
.way { display:flex; justify-content:space-between; align-items:flex-start; margin-top:20px }
.way > div { width:142px } .way > div > b { display:block; margin-top:8px; font-size:16px } .way > div > span:last-child { color:var(--soft); font-size:13.5px }
.way > i { font-style:normal; font-size:14.5px; text-align:center; color:var(--soft); margin-top:112px; padding-bottom:7px; border-bottom:2px solid var(--ink); width:78px; line-height:1.25 } .way > i b { color:var(--ink) }
.goal .phone { outline:3px solid var(--touch); outline-offset:2px }
</style>

<!--
The screens are real, from a kept Catima run, but not all from one path: the last picture shows the dialog over the Options tab. The way is put together by hand for this slide.
-->

---

# You get one ordinary test file

<div class="code"><TestFile />
<ul>
<li><b>Words at the top</b>A person can follow them by hand</li>
<li><b>Yours to edit</b>Tap never overwrites it and keeps no second copy</li>
<li><b>Runs as today</b>With pytest, in <code>tap-test</code> and on CI</li>
</ul></div>
<p class="foot">Illustration. These selectors were not run.</p>

<style>
.code { display:grid; grid-template-columns:590px 1fr; gap:32px; margin-top:22px; align-items:center }
.code ul { list-style:none; margin:0; padding:0 } .code li { margin:0; padding:14px 0; border-bottom:1px solid var(--line); font-size:15.5px; color:var(--soft) } .code li b { display:block; color:var(--ink); font-size:18px }
</style>

<!--
The alternative is a flow file that Tap runs itself. That would be a second test language beside pytest and JUnit, so I do not recommend it.

Kotlin comes last in the plan. Studio can export pytest today, not Kotlin.
-->

---

# The hard part is where a test starts

<div class="st">
<div><p class="big">The map says someone reached the basket.</p><p class="big">It doesn't say they were <b>signed in, with an item in it.</b></p>
<p class="old">The old explorer guessed such conditions. It got <b>4 of 11</b> right.</p></div>
<div class="r"><h2>So you name each start once</h2>
<div class="chip"><b>No cards yet</b><span>Clear the app and open it</span></div>
<div class="chip"><b>Signed in, empty basket</b><span>Sign in with a test account</span></div>
<div class="chip"><b>One expired card</b><span>Load test data</span></div>
<p>Each is a small pytest fixture, and every test can use it.</p></div>
</div>

<style>
.st { display:grid; grid-template-columns:1fr 1fr; gap:60px; margin-top:44px } .big { font-size:23px; line-height:1.35; margin-bottom:14px !important }
.old { margin-top:44px !important; padding-top:14px; border-top:1px solid var(--line); color:var(--soft) } .old b { color:var(--bad) }
.r h2 { font-size:20px; font-weight:700; margin:0 0 14px } .chip { background:var(--wash); border-radius:8px; padding:12px 16px; margin-bottom:10px } .chip b { display:block; font-size:17px } .chip span { color:var(--soft); font-size:15px } .r p { margin-top:14px; font-size:16px }
</style>

<!--
4 of 11 is 2 of 5 on one held-out app and 2 of 6 on the other, from the old explorer's own scoring.

Tap runs the start and asks the map which screen the device shows. So the way begins where the start really ends.

If a way fails, Tap says which screen it expected and which one it got. It does not guess a repair. The rules proposal in PR #114 needs the same starts.
-->

---

# "Proven" means the file itself passed three times

<div class="pr">
<div><i>1</i><b>Walk it once</b><p>One step at a time. No match, or several? It stops and you pick the element.</p></div>
<div class="hot"><i>2</i><b>Test the check</b><p>It must be <b>false</b> before the last step and true after. Otherwise it proves nothing.</p></div>
<div><i>3</i><b>Run the file 3 times</b><p>From the start each time, unchanged, with pytest.</p></div>
</div>
<table class="plain" style="margin-top:34px;font-size:16.5px"><tbody>
<tr><td style="color:var(--good)">3 of 3</td><td>Proven, on this device and app version</td></tr>
<tr><td style="color:var(--touch-ink)">1 or 2 of 3</td><td>Not steady. Stays a draft, and you see the runs side by side</td></tr>
<tr><td style="color:var(--bad)">0 of 3</td><td>Failed, with the first step that went wrong</td></tr>
</tbody></table>
<p class="foot">Three is a choice: a test that passes 90% of the time still gets through 73% of the time. You can ask for 10 runs.</p>

<style>
.pr { display:grid; grid-template-columns:repeat(3,1fr); gap:20px; margin-top:26px } .pr > div { background:var(--wash); border-radius:10px; padding:16px 18px 18px } .pr .hot { background:#fff1ec }
.pr i { font-style:normal; font-weight:700; color:var(--soft); font-size:15px } .pr > div > b { display:block; font-size:20px } .pr p { font-size:15.5px; margin-top:5px }
</style>

<!--
Proven does not mean that the app is right, or that the test will catch a bug. The trial measures the second with planted changes.

An input with an unknown outcome ends the walk and is never sent again. Emulators only at first, because everything is done at least four times. Steps such as delete, pay or send need your yes.
-->

---

# It also shows what to test next

<div class="gap">
<div class="g"><Phone src="form-empty" :w="118" :h="236"/><div><em>Message no test has seen</em><b>Add card: a field reports an error</b><p>After saving with an empty name</p><u>Write a test</u></div></div>
<div class="g"><Phone src="groups" :w="118" :h="236"/><div><em>Screen no test has reached</em><b>Groups</b><p>One tap from the card list</p><u>Write a test</u></div></div>
<div class="g"><Phone src="import" :w="118" :h="236"/><div><em>Only the crawler went here</em><b>Import/export</b><p>Two controls were not pressed</p><u>Write a test</u></div></div>
</div>
<p style="margin-top:28px;font-size:17px"><b>It counts visits, not checks.</b> A screen that a test passed through may still be untested, so we don't call it coverage.</p>
<p class="foot">Mock-up with real Catima screens. The findings are examples, not results.</p>

<style>
.gap { display:grid; grid-template-columns:repeat(3,1fr); gap:20px; margin-top:28px } .g { display:flex; gap:14px } .g .phone { flex:none }
.g em { font-style:normal; font-size:13px; color:var(--touch-ink); font-weight:650; display:block; line-height:1.3 } .g b { display:block; font-size:17px; line-height:1.25; margin-top:8px } .g p { font-size:14.5px; color:var(--soft); margin-top:6px }
.g u { display:inline-block; text-decoration:none; border:1.5px solid var(--ink); border-radius:6px; padding:4px 11px; font-size:14px; font-weight:650; margin-top:14px }
</style>

<!--
Today CompareMaps can tell which screens a test run did not reach. It cannot list messages behind an action that nobody took, and a saved map does not know which visits were made by a test. Both are in step 1 of the plan.

Only pytest marks its tests today. For Kotlin tests the page would say "not known", never "not tested".
-->

---

# Most of it exists. The server needs three additions

<div class="ex">
<div><h2>Already in Tap</h2><ul><li>The map, and the shortest way to a screen</li><li>Messages, and what caused them</li><li>Writing a recording as pytest</li><li>Running tests and seeing each step</li></ul></div>
<div><h2>New in the server</h2><ul><li><b>The exact selector of each step</b><span>Saved maps keep it, but don't return it</span></li><li><b>The way to a message</b><span>Today only to a screen</span></li><li><b>Which visits were tests</b><span>For "what to test next"</span></li></ul></div>
<div><h2>New client: tap-author</h2><ul><li>A page on top of the map</li><li>A command line, also for agents</li><li>Named starts</li><li>Walk, write, prove</li></ul></div>
</div>
<p style="margin-top:30px;font-size:17px"><b>Tap still calls no model.</b> Your own agent can choose what to test, and the file marks its checks until you confirm them.</p>

<style>
.ex { display:grid; grid-template-columns:1fr 1.12fr 1fr; gap:34px; margin-top:28px } .ex h2 { font-size:19px; font-weight:700; margin:0; padding-bottom:8px; border-bottom:2px solid var(--ink) }
.ex ul { list-style:none; margin:0; padding:0 } .ex li { margin:0; padding:10px 0; font-size:16px; line-height:1.35; border-bottom:1px solid var(--line) } .ex li span { display:block; color:var(--soft); font-size:14.5px }
</style>

<!--
Correction to what I said in chat: I said the map stores words and not a selector. The saved step does keep the selector; the API leaves it out. So old maps will work too.

Why its own client: the explorer's page only reads and corrects maps, and Studio starts from a live device. The spec compares four options, including an agent skill with almost no code.
-->

---

# This changes a decision you made on 22 December

<p>Back then: no generated tests. The old drafts were right about 1 time in 3.</p>

<table class="plain" style="margin-top:28px;font-size:17px">
<thead><tr><th></th><th>Old explorer</th><th>This proposal</th></tr></thead><tbody>
<tr><td>Who picks the test</td><td>The crawler</td><td>You</td></tr>
<tr><td>Who says what is right</td><td>Guessed from the app</td><td>You confirm each check</td></tr>
<tr><td>What comes out</td><td>Page objects for the whole app</td><td>One test at a time</td></tr>
<tr><td>When it is unsure</td><td>Writes it anyway</td><td>Stops and shows you where</td></tr>
<tr><td>Accepted when</td><td>It looks right</td><td>The file passed three times</td></tr>
</tbody></table>
<p style="margin-top:28px;font-size:17px"><b>Still ruled out:</b> page objects, "write tests for my whole app", and tests that quietly repair themselves.</p>

<!--
The old number: precision of 0.346 and 0.351 for page-object methods on the two apps it was not tuned on.
-->

---

# First a trial, with no product code

<div class="tr">
<div class="l"><p class="q">Does the map help, compared with an agent that has no map?</p>
<ul><li><b>2 apps:</b> one of yours, and our test app with planted changes</li><li><b>10 ideas each,</b> written by you before anything runs</li><li><b>Same agent twice:</b> with the map and without</li></ul></div>
<div class="r"><h2>Build it if</h2>
<div><strong>7 of 10</strong><span>proven on each app, with at most one correction from you</span></div>
<div><strong>+2 tests</strong><span>per app compared with no map, or half your time</span></div>
<div><strong>≤ 1 of 20</strong><span>checks were wrong or already true</span></div></div>
</div>
<p class="foot">The limits are my proposal. In another project, freshly recorded paths passed their first replay in 22 of 40, 4 of 10 and 0 of 10 cases (their numbers).</p>

<style>
.tr { display:grid; grid-template-columns:1fr 1fr; gap:56px; margin-top:32px } .q { font-size:25px; font-weight:650; line-height:1.3 }
.tr ul { list-style:none; margin:26px 0 0; padding:0 } .tr li { margin:0; padding:12px 0; border-top:1px solid var(--line); font-size:17px }
.tr .r { background:var(--wash); border-radius:12px; padding:20px 26px } .tr h2 { font-size:18px; font-weight:700; margin:0 } .tr .r div { margin-top:18px } .tr strong { display:block; font-size:31px; line-height:1.1; letter-spacing:-.02em } .tr .r span { color:var(--soft); font-size:16px }
</style>

<!--
At least three ideas per app are about errors, and at least three need a start other than "just installed". Otherwise the trial is too easy.

Whatever fails is sorted by reason: selector, start, value, check or timing. That decides what is built first. Twenty ideas can show a large difference, not a small one.

If an agent with a short guide is good enough, we stop there and build no client. The other project is mobile-agent-testers: LocalSend twice, then AnkiDroid.
-->

---

# If the trial works

<div class="plan">
<div class="s first"><i>0</i><b>Trial</b><span>Numbers, then a yes or no</span><u>No product code</u></div>
<div class="s"><i>1</i><b>The map answers more</b><span>Selectors, ways to messages, visits by tests</span><u>Medium</u></div>
<div class="s"><i>2</i><b>Draft, walk, prove</b><span>The whole job on the command line</span><u>Large</u></div>
<div class="s"><i>3</i><b>The page</b><span>The same on the map, and what to test next</span><u>Large</u></div>
<div class="s"><i>4</i><b>Agents</b><span>Your agent uses the same steps and limits</span><u>Small</u></div>
<div class="s"><i>5</i><b>Kotlin</b><span>JUnit files</span><u>Medium</u></div>
</div>
<p class="foot">Small: under 500 changed lines. Medium: up to 1,500. Large: up to 3,000. These are estimates.</p>

<style>
.plan { margin-top:22px } .s { display:grid; grid-template-columns:40px 250px 1fr 130px; align-items:center; padding:12px 14px 12px 0; border-bottom:1px solid var(--line) }
.s i { font-style:normal; font-weight:700; font-size:20px; color:var(--soft); padding-left:14px } .s b { font-size:18px } .s span { color:var(--soft); font-size:16px } .s u { text-decoration:none; text-align:right; font-size:14.5px; color:var(--soft) }
.first { background:var(--ink); border-radius:8px; border:0 } .first i, .first b { color:#fff } .first span, .first u { color:#c6d0da }
</style>

<!--
Steps 1 to 5 are one PR with a commit per step, as Tap's rules ask. Step 1 is useful alone: tap-agent gets exact selectors and ways to messages.
-->

---

# What I need from you

<div class="ask">
<div><b>1</b><p><strong>May Tap write a test you asked for?</strong>Yes, one at a time, and only proven ones count</p></div>
<div><b>2</b><p><strong>Trial first, and stop if it fails?</strong>Yes</p></div>
<div><b>3</b><p><strong>Is the file yours once written?</strong>Yes, with no second copy in Tap</p></div>
<div><b>4</b><p><strong>Do you write the starts?</strong>Yes, once each, as fixtures</p></div>
<div><b>5</b><p><strong>Its own client?</strong>Yes, if an agent guide is not enough</p></div>
<div class="hot"><b>6</b><p><strong>Which of your apps for the trial?</strong>Your choice</p></div>
</div>
<p style="margin-top:30px;font-size:18px">The answers shown are what I recommend. <b>With 1, 2 and 6, the trial can start.</b></p>

<style>
.ask { display:grid; grid-template-columns:1fr 1fr; gap:0 48px; margin-top:28px } .ask div { display:flex; gap:16px; border-top:1px solid var(--line); padding:22px 0 } .ask .hot { border-top:2px solid var(--touch) }
.ask b { font-size:22px; color:var(--soft); width:18px } .ask p { font-size:16.5px; color:var(--soft) } .ask strong { display:block; font-size:18.5px; color:var(--ink) }
</style>

<!--
The trial needs an emulator, so I will ask before it starts. Everything is in .docs/test-author.md.
-->
