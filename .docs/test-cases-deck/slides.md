---
theme: default
title: What did I forget to test?
info: Proposal. Tap lists the branches and edge cases of a feature, and you choose which become tests
fonts:
  provider: none
colorSchema: light
transition: none
mdc: false
class: dark
---

<div style="position:absolute;left:48px;top:146px;width:390px">
<h1 style="font-size:50px;line-height:1.05">What did I<br>forget to test?</h1>
<p style="font-size:20px;margin-top:20px;color:#c6d0da">Pick a feature. Tap lists its branches and edge cases, and you choose which become tests.</p>
<p style="font-size:14px;margin-top:70px;color:#95a2af">A proposal for Tap. Nothing is built yet.</p>
</div>
<div class="fan"><Phone src="scan" :w="142" :h="300"/><Phone src="form-empty" :w="142" :h="300"/><Phone src="exit" :w="142" :h="300"/></div>

<style>
.fan { position:absolute; right:32px; top:110px; display:flex; gap:14px } .fan .phone { border-color:#3b4856 }
</style>

<!--
Three branches of one feature, adding a card: no camera, empty fields, and leaving halfway. The screens come from Catima, an open-source loyalty card app, GPL-3.0-or-later, © Sylvia van Os and contributors.

No device was used for this deck.
-->

---

# One feature, many cases

<CaseTree style="margin-top:22px" />
<p style="margin-top:22px;font-size:17px"><b>Every case says where it came from and whether a test covers it.</b> You pick the ones that matter.</p>
<p class="foot">Example. The tree and the "Tested" marks were made by hand for this slide.</p>

<!--
This tree is what the feature is about.

Tested: a test checked it. Seen, not tested: it happened on a device, but no test checks it. Never seen: it could happen, and nobody has tried it. You decide: Tap does not know what the right result is.

The camera, empty name and Back cases are visible in our kept Catima screenshots. The others are ideas from the checklist, and nobody tried them for this deck.
-->

---

# First find the cases, then write the tests

<div class="two">
<div class="new"><em>New in this deck</em><h2>Find</h2><p class="q">"What did I forget?"</p><ul><li>You pick a feature</li><li>Tap lists the cases</li><li>You choose and correct them</li></ul></div>
<i>→</i>
<div><em>The previous deck</em><h2>Write and prove</h2><p class="q">"How do I test this one?"</p><ul><li>You confirm what must be true</li><li>Tap finds the way and writes the test</li><li>It counts when it passes 3 times</li></ul></div>
</div>
<p style="margin-top:32px;font-size:18px"><b>Finding comes first.</b> The list is useful even if you write every test yourself.</p>

<style>
.two { display:grid; grid-template-columns:1fr 40px 1fr; gap:18px; margin-top:34px; align-items:center } .two > i { font-style:normal; font-size:34px; text-align:center }
.two > div { border:1px solid var(--line); border-radius:12px; padding:20px 26px 14px } .two .new { border:2px solid var(--ink) }
.two em { font-style:normal; color:var(--soft); font-size:14px } .two h2 { font-size:27px; font-weight:700; margin:0; line-height:1.2 } .two .q { font-size:18px; color:var(--soft); margin-top:4px }
.two ul { list-style:none; margin:14px 0 0; padding:0 } .two li { margin:0; padding:10px 0; border-top:1px solid var(--line); font-size:16.5px }
</style>

<!--
One client can do both. Its working name is tap-author. The earlier proposal had a small "what to test next" list, but it only ranked places somebody had already visited. Edge cases are often the ones nobody visited.
-->

---

# Where the cases come from

<table class="plain" style="margin-top:24px;font-size:16.5px">
<thead><tr><th>Source</th><th>What it adds</th><th>What it can't tell you</th></tr></thead><tbody>
<tr><td>The app map</td><td>What already happened, and how to get there</td><td>Anything nobody has done</td></tr>
<tr><td>A checklist</td><td>Common trouble: empty, too long, no network, rotation</td><td>Rules special to your app</td></tr>
<tr><td>Trying it</td><td>What the app really does, on an emulator</td><td>Whether that is right</td></tr>
<tr class="opt"><td>Your spec or notes</td><td>What should happen</td><td>What nobody wrote down</td></tr>
<tr class="opt"><td>Source code</td><td>Hidden conditions and error messages</td><td>Server rules, and cases the code forgot</td></tr>
</tbody></table>
<p style="margin-top:28px;font-size:18px"><b>The first three work on any app you can install.</b> The last two are optional.</p>

<style> .opt td { background:var(--wash) !important } .opt td:first-child { padding-left:12px } td { padding-top:13px !important; padding-bottom:13px !important } </style>

<!--
The map exists today. The checklist does not. The crawler already tries controls, but it fills fields with ordinary values and does not look for edge cases.
-->

---

# Source code helps, but you don't need it

<div class="cmp">
<div><h2>Without code</h2><p>Name is empty</p><p>Very long name</p><p>No network when saving</p><p>Back when half filled</p><p class="miss">Hidden rules may be missing</p></div>
<div><h2>With code</h2><p>All of those, and also:</p><p class="add">More than 10 items needs approval</p><p class="add">A different message for an expired account</p><p class="add">A screen shown only in one country</p></div>
</div>
<p style="margin-top:30px;font-size:17px"><b>Starting without it has one advantage:</b> if the code forgot a case, reading the code may not show the gap.</p>
<p class="foot">Invented examples. The page always says which sources it used.</p>

<style>
.cmp { display:grid; grid-template-columns:1fr 1fr; gap:48px; margin-top:28px } .cmp h2 { font-size:22px; font-weight:700; margin:0; padding-bottom:9px; border-bottom:2px solid var(--ink) }
.cmp p { font-size:17.5px; padding:11px 0; border-bottom:1px solid var(--line) } .cmp .miss { color:var(--touch-ink); font-weight:650 } .cmp .add { font-weight:650 }
</style>

<!--
If you have the code, your own agent reads it. Tap itself never calls a model. The agent's provider then sees the code it reads, as it does today when an agent works in your project.
-->

---

# It tries the cases and shows what happened

<div class="try">
<Phone src="form-filled" :w="172" :h="352"/>
<div><h2>Field: Name</h2>
<table class="plain" style="font-size:16.5px"><tbody>
<tr><td>Empty</td><td>Leave it empty and save</td></tr>
<tr><td>Only spaces</td><td>Does it count as a name?</td></tr>
<tr><td>300 letters</td><td>Is the text cut off? Does Save still work?</td></tr>
<tr><td>Emoji, Hebrew</td><td>Is it still right after saving?</td></tr>
<tr><td>Leave and return</td><td>Is the text still there?</td></tr>
</tbody></table>
<p style="margin-top:20px"><b>Each try is kept with its screens,</b> so you judge what you see, not a guess.</p></div>
</div>
<p class="foot">Emulators only, with a test account. Pay, delete and send are never pressed without your yes.</p>

<style>
.try { display:grid; grid-template-columns:172px 1fr; gap:46px; margin-top:20px; align-items:center } .try h2 { font-size:21px; font-weight:700; margin:0 0 8px }
</style>

<!--
Trying is the only source that shows what the app does without anybody's opinion. It is also the slowest, so it runs only for the feature you picked.

An input whose outcome is unknown is never sent again. That is Tap's rule everywhere.

A word filter lowers the risk and does not remove it. That is why a test account is needed.
-->

---

# When it doesn't know what is right, it asks

<div class="qs">
<div><b>Rotate when the form is half filled</b><span>What should happen to the text?</span><p><u class="on">Keep it</u><u>Clear it</u><u>Doesn't matter</u></p></div>
<div><b>Expiry date before the start date</b><span>Should the app allow it?</span><p><u>Allow it</u><u class="on">Show an error</u><u>Doesn't matter</u></p></div>
</div>
<div class="out"><p><b>Your answer becomes the check.</b> Tap never treats what the app does today as correct.</p><p><b>If the app does something else,</b> you may have found a bug before writing a test.</p></div>
<p class="foot">Mock-up. The selected answers are examples.</p>

<style>
.qs { display:grid; grid-template-columns:1fr 1fr; gap:24px; margin-top:34px } .qs > div { background:var(--wash); border-radius:12px; padding:20px 22px } .qs b { display:block; font-size:19px } .qs span { color:var(--soft); font-size:16.5px }
.qs p { display:flex; gap:8px; margin-top:20px } .qs u { text-decoration:none; border:1.5px solid #aab4be; border-radius:7px; padding:5px 11px; font-size:15px; font-weight:600; background:#fff } .qs .on { background:var(--ink); border-color:var(--ink); color:#fff }
.out { display:grid; grid-template-columns:1fr 1fr; gap:24px; margin-top:34px; font-size:17px }
</style>

<!--
These questions may turn out to be as useful as the tests, because they show where nobody has decided.

"Doesn't matter" takes the case off the list, and it stays off the next time.
-->

---

# It can't test everything, so it says what it left out

<p>5 fields with 4 kinds of value each. Every square is one combination.</p>
<Combos style="margin-top:22px" />
<div class="n"><div><strong>1,024</strong><span>combinations in all</span></div><div class="hot"><strong>16</strong><span>when only one field is unusual at a time</span></div><div class="t"><p><b>The rule:</b> show each branch once, combine only what is risky together, and list the rest as "not tried".</p></div></div>

<style>
.n { display:grid; grid-template-columns:170px 250px 1fr; gap:30px; margin-top:24px; align-items:start } .n strong { display:block; font-size:38px; line-height:1.05; letter-spacing:-.02em } .n span { color:var(--soft); font-size:16px } .hot strong { color:var(--touch-ink) } .t p { font-size:17.5px }
</style>

<!--
4 to the power of 5 is 1,024. One normal form, plus 3 unusual values for each of 5 fields, is 16. The coloured squares show how many, not which ones.

What this misses: bugs that need two unusual values together. You, the spec or the code can name such a pair, for example start date and expiry date.

So the page never says "all cases covered".
-->

---

# How it fits in Tap

<div class="fit">
<div><h2>Exists</h2><ul><li>App map: screens, messages, ways</li><li>Crawler with a "do not press" list</li><li>Screens kept around each step</li><li>Agents can read the map</li></ul></div>
<div><h2>To build</h2><ul><li>The checklist for each kind of control</li><li>Trying unusual values and conditions</li><li>The case tree and its page</li><li>Which cases a test already covers</li></ul></div>
<div><h2>Your agent, optional</h2><ul><li>Reads the spec or the code</li><li>Adds cases, with the line they came from</li><li>Joins cases that mean the same</li></ul></div>
</div>
<p style="margin-top:32px;font-size:18px"><b>It works without a model.</b> An agent makes the list better, and its cases are marked as its own.</p>

<style>
.fit { display:grid; grid-template-columns:repeat(3,1fr); gap:34px; margin-top:30px } .fit h2 { font-size:20px; font-weight:700; margin:0; padding-bottom:8px; border-bottom:2px solid var(--ink) }
.fit ul { list-style:none; margin:0; padding:0 } .fit li { margin:0; padding:11px 0; font-size:16.5px; line-height:1.35; border-bottom:1px solid var(--line) }
</style>

<!--
The checklist, the trying and the tree belong in the Tap server, so every client can use them. The page is thin.

"Which cases a test already covers" is the hardest of these. The server can tell that a test was on a screen, not that it checked something. At first a case is "tested" only when its test was written from the tree, or when you say so.
-->

---

# A small trial before building it

<div class="tr">
<div><ol><li><b>You pick a feature you know well</b><span>and write its cases down, without showing me</span></li><li><b>I make the list without the code</b><span>from the installed app, its map and the checklist</span></li><li><b>I add the code, if you have it</b><span>to see how much more it finds</span></li><li><b>We compare</b><span>and you mark each case as useful or noise</span></li></ol></div>
<div class="r"><h2>Build it if the list</h2><div><strong>3 or more</strong><span>useful cases you had missed</span></div><div><strong>7 of 10</strong><span>of your own cases are on it too</span></div><div><strong>1 in 3 at most</strong><span>are noise</span></div></div>
</div>
<p class="foot">The limits are my proposal. One feature is a hint, not proof, so a second one should follow if the first looks good.</p>

<style>
.tr { display:grid; grid-template-columns:1.15fr 1fr; gap:52px; margin-top:26px } .tr ol { margin:0; padding:0; list-style:none; counter-reset:n } .tr li { counter-increment:n; margin:0; padding:13px 0 13px 40px; border-bottom:1px solid var(--line); position:relative } .tr li:before { content:counter(n); position:absolute; left:4px; top:11px; font-size:21px; font-weight:700; color:var(--soft) }
.tr li b { display:block; font-size:18px } .tr li span { color:var(--soft); font-size:15.5px }
.r { background:var(--wash); border-radius:12px; padding:20px 26px } .r h2 { font-size:18px; font-weight:700; margin:0 } .r div { margin-top:18px } .r strong { display:block; font-size:30px; line-height:1.1; letter-spacing:-.02em } .r span { color:var(--soft); font-size:16px }
</style>

<!--
Step 2 needs the app on an emulator, or a map of it that already exists. I will ask before I use a device. Step 3 needs no device.

The order matters: once I have read the code, I cannot make an honest list without it.

This trial comes before the one in the previous deck, which asks if Tap can write good tests.
-->

---

# What I need from you

<div class="ask">
<div class="hot"><b>1</b><p><strong>Which app and which feature?</strong>One you know well, with a form or several steps</p></div>
<div class="hot"><b>2</b><p><strong>Do you have its source code?</strong>Either answer works</p></div>
<div><b>3</b><p><strong>Finding cases before writing tests?</strong>I recommend yes</p></div>
<div><b>4</b><p><strong>One client for both?</strong>I recommend yes</p></div>
</div>
<p style="margin-top:36px;font-size:19px"><b>With 1 and 2, the trial can start.</b> Write your own list first, and keep it to yourself.</p>

<style>
.ask { display:grid; grid-template-columns:1fr 1fr; gap:0 48px; margin-top:36px } .ask div { display:flex; gap:16px; border-top:1px solid var(--line); padding:26px 0 } .ask .hot { border-top:2px solid var(--touch) }
.ask b { font-size:22px; color:var(--soft); width:18px } .ask p { font-size:17px; color:var(--soft) } .ask strong { display:block; font-size:20px; color:var(--ink) }
</style>

<!--
If the trial works, the spec in .docs/test-author.md gets rewritten with finding cases as its first half.
-->
