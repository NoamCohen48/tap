---
theme: default
title: Your tests, your code, your phone. One page.
info: The tap-test proposal. Details in ../tap-test.md
fonts:
  provider: none
colorSchema: light
transition: none
mdc: false
class: dark
---

<div class="abs" style="left:44px;top:48px;width:880px"><h1 style="font-size:52px;line-height:1.02;max-width:none">Your tests, your code,<br>your phone. One page.</h1></div>
<div class="abs strip">
<div class="l"><p v-for="t in ['✓ test_guest','✓ test_empty_cart','▶ test_checkout','   test_search']" :key="t" :class="{on:t[0]==='▶'}">{{t}}</p></div>
<Phone s="typed" :w="138" touch="apply"/><Phone s="good" :w="138"/>
<pre class="code">app.element(res("voucher"))
    .set_text("WINTER")
<span class="hit">app.element(res("apply")).tap()</span>app.element(res("pay")).tap()</pre>
</div>
<p class="abs" style="left:44px;bottom:26px;font-size:15px;color:#b6a9c4">tap-test, a proposal. It is not built yet, and the app and its screens are invented.</p>

<style>
.strip { left:44px; top:194px; display:flex; gap:22px; align-items:flex-start }
.l { width:196px; font-size:17px } .l p { padding:7px 12px; white-space:pre } .l .on { background:var(--look); color:var(--ink); font-weight:700; border-radius:3px }
.strip pre { background:#fff; color:var(--ink); padding:14px; border-radius:6px; width:326px; box-sizing:border-box }
</style>

<!--
tap-test is a browser app for Android tests written with Tap. It lists them, runs them, and shows what each one did.

Everything about tap-test in this deck is a proposal. The full text is in .docs/tap-test.md.
-->

---

# Tap already runs your app the way a person does

A test on your computer tells a real phone or an emulator what to do.

<pre class="sheet abs code" style="left:44px;top:158px;width:366px;padding:16px 14px;font-size:14px">app.element(res("voucher"))
    .set_text("WINTER")
<span class="hit">app.element(res("apply")).tap()</span>app.element(res("pay")).tap()
app.wait(text("Paid")).visible()</pre>
<svg class="abs" style="left:420px;top:150px" width="330" height="200" viewBox="0 0 330 200" fill="none" stroke="#2b1838" stroke-width="2.5"><path d="M4 76H78"/><path d="M70 69l10 7-10 7"/><path d="M216 76H314"/><path d="M306 69l10 7-10 7"/><rect x="88" y="40" width="122" height="72" rx="6" fill="#2b1838"/><text x="149" y="73" fill="#fff" stroke="none" text-anchor="middle" style="font-size:17px;font-weight:700">Tap server</text><text x="149" y="94" fill="#d5cbe0" stroke="none" text-anchor="middle" style="font-size:13px">finds and taps</text></svg>
<div class="abs" style="left:752px;top:112px"><Phone s="typed" :w="184" touch="apply"/></div>
<div class="abs" style="left:44px;top:346px;width:640px;font-size:18px">You write tests in <b>Python with pytest</b> or <b>Kotlin with JUnit</b>. Your own test tools run them, and Tap does the work on the phone.</div>
<p class="abs c-soft" style="left:44px;top:436px;font-size:15px">This part exists today.</p>

<!--
For someone new: Tap is a framework for end-to-end tests of Android apps. The test runs on a computer. A server, also on that computer, talks to the phone. The code on the left is real Tap code in Python.

The rest of the deck is about what happens when such a test fails.
-->

---

# Today, one test lives in three places

<div class="abs w" style="left:44px;top:112px"><h3>Your editor</h3><pre class="sheet code">app.element(res("voucher"))
    .set_text("WINTER")
app.element(res("apply")).tap()
app.element(res("pay")).tap()
app.wait(text("Paid"))
    .visible()</pre><p>What should happen</p></div>
<div class="abs w" style="left:356px;top:112px"><h3>A terminal</h3><pre class="code term">$ pytest
test_guest .
test_checkout <b style="color:#ff8d7d">F</b>
<b style="color:#ff8d7d">"Paid" did not
appear</b></pre><p>Whether it worked</p></div>
<div class="abs w" style="left:668px;top:112px"><h3>The phone</h3><Phone s="bad" :w="100"/><p>What it looks like now</p></div>
<p class="abs" style="left:44px;top:420px;width:892px;font-size:20px;line-height:1.3">To see what one line did, you watch the phone at the right moment. <b>Missed it? Run it again.</b></p>

<style>
.w { width:268px } .w h3 { font-size:18px; font-weight:700; margin:0 0 10px; line-height:1.2 } .w > p { margin-top:10px; font-size:16.5px }
.w pre { height:190px; padding:14px; box-sizing:border-box; font-size:12.2px } .term { background:var(--ink); color:#eee8f4; border-radius:6px }
</style>

<!--
Tap Studio shows the elements of a screen and records steps, but it holds the phone, so it has to let go before a test can run. The watcher shows what a phone does now, but does not know which test that is. Neither shows your tests or your code.
-->

---
class: dark
---

<div class="abs" style="left:44px;top:120px;width:850px"><h1 style="font-size:47px;line-height:1.12;max-width:none;letter-spacing:-.025em">tap-test is a page in your browser that runs your tests and shows what each one did.</h1></div>
<p class="abs" style="left:44px;top:330px;font-size:20px;width:640px;color:#d5cbe0">You keep pytest or JUnit, and your tests stay as they are.</p>

<!--
One sentence. For people who know Playwright: this is UI mode for Android.

It is not a new test runner. pytest and JUnit already have fixtures, IDE support, parallel runs and CI reports.
-->

---

# Pick a test, press Run, and watch it

<Mock/>
<Browser url="127.0.0.1  tap-test ui" style="left:44px;top:88px;width:892px;height:374px">
<div class="ui">
<div class="list"><div class="q">Filter tests</div><p class="g">test_checkout.py</p><p><b class="c-pass">✓</b> test_empty_cart<em>4 s</em></p><p><b class="c-pass">✓</b> test_guest<em>7 s</em></p><p class="on"><b>▶</b> test_checkout<em>Running</em></p><p class="g">test_search.py</p><p><b class="c-fail">✕</b> test_finds_kettle<em>3 s</em></p><p><b class="c-soft">–</b> test_no_results<em>Not run</em></p><div class="btns"><span>Stop</span><span class="o">Run all</span></div></div>
<div class="steps"><b>Steps</b><p v-for="(n,i) in ['Launch shop','Tap item','Tap add','Tap cart','Set text voucher']" :key="n"><i>{{i+1}}</i>{{n}}</p><p class="now"><i>6</i>Tap apply</p></div>
<div class="mid"><figure><figcaption>Phone, live</figcaption><Phone s="typed" :w="152" touch="apply"/></figure></div>
<pre class="r code"><small>test_checkout.py</small>app.element(res("cart")).tap()
app.element(res("voucher")) \
   .set_text("WINTER")
<span class="hit">app.element(res("apply")).tap()</span>app.element(res("pay")).tap()
app.wait(text("Paid")).visible()</pre>
</div>
</Browser>
<p class="abs" style="left:44px;top:474px;font-size:16.5px">It starts your own pytest or Gradle. The marked line is the one the phone is doing now.</p>

<style>
.ui { position:absolute; inset:0; display:grid; grid-template-columns:218px 158px 196px 1fr }
.list { border-right:1px solid var(--line); padding:12px 0; font-size:14.5px } .list p { padding:4px 14px } .list .g { font-weight:700; margin-top:6px } .list .on { background:#ffeeb8 } .list em { float:right; font-style:normal; font-size:12px; line-height:20px; color:var(--soft) }
.q { margin:0 14px 4px; border:1px solid var(--line); border-radius:4px; padding:3px 9px; color:var(--soft); font-size:13.5px }
.btns { display:flex; gap:8px; margin:16px 14px } .btns span { background:var(--ink); color:#fff; font-weight:700; padding:4px 15px; border-radius:4px } .btns .o { background:none; color:var(--ink); box-shadow:inset 0 0 0 1.5px var(--ink) }
.steps { padding:14px 0; border-right:1px solid var(--line); font-size:14px } .steps b { padding:0 12px } .steps p { padding:5px 12px } .steps i { font-style:normal; color:var(--soft); display:inline-block; width:18px } .steps .now { background:var(--look); font-weight:700 }
.mid { background:#f3f2f8; display:flex; justify-content:center; padding-top:16px } figure { margin:0 } figcaption { font-weight:700; font-size:13px; margin-bottom:4px }
.r { padding:16px 14px } .r small { display:block; font:700 13px 'Atkinson Hyperlegible Next Variable'; color:var(--soft); margin-bottom:3px }
</style>

<!--
A mock. The list on the left is every test in the project with its last result. The phone is live.

A test started from the IDE or a terminal can show up here too, because the data comes from the Tap server.
-->

---

# Click any step to see before and after

<Mock/>
<Browser url="127.0.0.1  tap-test ui" style="left:44px;top:88px;width:892px;height:374px">
<div class="ui">
<div class="list"><div class="q">Filter tests</div><p class="g">test_checkout.py</p><p><b class="c-pass">✓</b> test_empty_cart</p><p><b class="c-pass">✓</b> test_guest</p><p class="on"><b class="c-pass">✓</b> test_checkout</p><p class="g">test_search.py</p><p><b class="c-pass">✓</b> test_finds_kettle</p><p><b class="c-pass">✓</b> test_no_results</p><div class="btns"><span>Run</span><span class="o">Run all</span></div></div>
<div class="steps"><b>Steps</b><p v-for="(n,i) in ['Launch shop','Tap item','Tap add','Tap cart','Set text voucher','Tap apply','Tap pay','Wait for Paid']" :key="n" :class="{now:i===5}"><i>{{i+1}}</i>{{n}}</p></div>
<div class="mid"><figure><figcaption>Before</figcaption><Phone s="typed" :w="120" touch="apply"/></figure><figure><figcaption>After</figcaption><Phone s="good" :w="120" mark="pay"/></figure></div>
<pre class="r code"><small>test_checkout.py</small>app.element(res("voucher")) \
   .set_text("WINTER")
<span class="hit">app.element(res("apply")).tap()</span>app.element(res("pay")).tap()
<small style="margin-top:22px">Element you clicked: Pay</small><span class="pick">res("pay")      <b class="c-pass">1 match</b></span><span class="pick">text("Pay")     <b class="c-pass">1 match</b></span><small style="margin-top:22px">Log</small>I Voucher: WINTER accepted</pre>
</div>
</Browser>
<p class="abs" style="left:44px;top:474px;font-size:16.5px">Passing tests too, so you can check that a test really does what its name says.</p>

<style>
.ui { position:absolute; inset:0; display:grid; grid-template-columns:196px 152px 272px 1fr }
.list { border-right:1px solid var(--line); padding:12px 0; font-size:14.5px } .list p { padding:4px 14px } .list .g { font-weight:700; margin-top:6px } .list .on { background:#ffeeb8 } .list em { float:right; font-style:normal; font-size:12px; font-weight:700; line-height:20px }
.q { margin:0 14px 4px; border:1px solid var(--line); border-radius:4px; padding:3px 9px; color:var(--soft); font-size:13.5px }
.btns { display:flex; gap:8px; margin:16px 14px } .btns span { background:var(--ink); color:#fff; font-weight:700; padding:4px 15px; border-radius:4px } .btns .o { background:none; color:var(--ink); box-shadow:inset 0 0 0 1.5px var(--ink) }
.mid { background:#f3f2f8; display:flex; justify-content:center; gap:18px; padding-top:26px } figure { margin:0 } figcaption { font-weight:700; font-size:13px; margin-bottom:4px }
.steps { padding:14px 0; border-right:1px solid var(--line); font-size:14px } .steps b { padding:0 12px } .steps p { padding:5px 12px } .steps i { font-style:normal; color:var(--soft); display:inline-block; width:18px } .steps .now { background:var(--look); font-weight:700 }
.r { padding:16px 14px; font-size:12px } .r small { display:block; font:700 13px 'Atkinson Hyperlegible Next Variable'; color:var(--soft); margin-bottom:3px } .pick { display:block }
</style>

<!--
Each step keeps the screen before it, the screen after it, the source line, the log and the element tree. Clicking an element shows the selectors that find it, without a phone.

It is a new page next to the ones Tap already has: Studio records steps, the watcher shows what phones do now, the explorer draws a map of an app. They would share their building blocks.
-->

---

# Save the file, and it runs again

<Mock/>
<div class="abs flow">
<div><h3>You change a line</h3><pre class="sheet code"><span class="del">- app.element(text("Pay")).tap()</span><span class="add">+ app.element(res("pay")).tap()</span></pre></div>
<svg width="46" height="24" fill="none" stroke="#2b1838" stroke-width="2.5"><path d="M2 12H42"/><path d="M34 5l10 7-10 7"/></svg>
<div><h3>The test starts by itself</h3><div class="sheet row1"><b>▶</b> test_checkout <span>◉ Run on change</span></div></div>
<svg width="46" height="24" fill="none" stroke="#2b1838" stroke-width="2.5"><path d="M2 12H42"/><path d="M34 5l10 7-10 7"/></svg>
<div><h3>You see it pass</h3><Phone s="paid" :w="124" edge="#0a746c"/></div>
</div>
<p class="abs" style="left:44px;top:404px;width:800px;font-size:18px">Switch it on for one test or for all. It also runs again when you build a new version of the app.</p>

<style>
.flow { left:44px; right:44px; top:122px; display:grid; grid-template-columns:300px 46px 270px 46px 124px; gap:26px; align-items:center } .flow > div { align-self:start } .flow svg { align-self:start; margin-top:58px }
.flow h3 { font-size:18px; font-weight:700; margin:0 0 12px; line-height:1.2 } .flow > div:last-child h3 { white-space:nowrap }
.flow pre { padding:14px 0 } .flow pre span { display:block; padding:3px 14px } .del { background:var(--fail-wash) } .add { background:var(--pass-wash) }
.row1 { padding:20px 14px; font-size:16px } .row1 span { float:right; font-size:14px; font-weight:700 }
</style>

<!--
Playwright calls this watch mode. A change that arrives during a run waits for the run to end.
-->

---

# Share one test as one file

<Mock/>
<Browser url="file:///Downloads/test_checkout.html" lock="No network" style="left:44px;top:88px;width:892px;height:374px">
<div class="v">
<div class="top"><b>test_checkout</b><b class="c-fail">Failed</b><span>build 418</span><span>Pixel 6, Android 14</span></div>
<ol><li v-for="(n,i) in ['Launch shop','Tap item','Tap add','Tap cart','Set text voucher','Hide keyboard','Tap apply','Tap pay','Wait for Paid']" :key="n" :class="{sel:i===6,bad:i===8}"><i>{{i+1}}</i>{{n}}</li></ol>
<div class="mid"><figure><figcaption>Before</figcaption><Phone s="typed" :w="118" touch="apply"/></figure><figure><figcaption>After</figcaption><Phone s="bad" :w="118"/></figure></div>
<pre class="src code"><small>test_checkout.py</small>def test_checkout(tap_device):
  …
  app.element(res("voucher")) \
     .set_text("WINTER")
<span class="hit">  app.element(res("apply")).tap()</span>  app.element(res("pay")).tap()
  app.wait(text("Paid")).visible()</pre>
<pre class="log code"><small>App log at this moment</small>I Voucher: checking WINTER
<b class="c-fail">W Voucher: rejected, expired</b></pre>
<div class="film"><Phone v-for="(s,i) in ['home','item','cart','cart','typed','typed','bad','bad','bad']" :key="i" :s="s" :w="26" :edge="i===6?'#ffc83d':i===8?'#cf2f1b':''"/></div>
</div>
</Browser>
<p class="abs" style="left:44px;top:474px;font-size:16.5px">Every failed test on CI leaves one. Double-click it and get the same page: no Tap, no phone, no server.</p>

<style>
.v { position:absolute; inset:0; display:grid; grid-template:34px 1fr 62px / 170px 290px 1fr }
.top { grid-column:1/4; display:flex; gap:18px; align-items:center; padding:0 14px; border-bottom:1px solid var(--line); font-size:14px } .top span { color:var(--soft) }
.v ol { list-style:none; margin:0; padding:8px 0; border-right:1px solid var(--line); grid-row:2 } .v li { line-height:18px; padding:4px 12px; margin:0; font-size:13.5px } .v li i { font-style:normal; color:var(--soft); width:20px; display:inline-block }
.v li.sel { background:var(--look); font-weight:700 } .v li.bad { color:var(--fail); font-weight:700 }
.mid { display:flex; gap:20px; justify-content:center; padding-top:8px; background:#f3f2f8 } figure { margin:0 } figcaption { font-size:12.5px; font-weight:700 }
.src { grid-column:3; grid-row:2; padding:10px 14px; border-left:1px solid var(--line); font-size:12.5px } .code small { display:block; font:700 12.5px 'Atkinson Hyperlegible Next Variable'; color:var(--soft) }
.log { position:absolute; left:460px; right:0; top:206px; padding:9px 14px; border-top:1px solid var(--line); border-left:1px solid var(--line); height:78px; background:#fff; font-size:12.5px }
.film { grid-column:1/4; border-top:1px solid var(--line); display:flex; gap:66px; align-items:center; padding:0 26px; background:#f3f2f8 }
</style>

<!--
A mock. The step list, the screen before and after the chosen step, the source line, the log at that moment and the whole run as a strip.

The page is inside the file, so it works from a download folder. It blocks its own network access: opening it tells nobody. Size limit 25 MB by default. Video is what makes such files big, so video is optional.

Playwright does this for web tests with its trace viewer. This is the same idea for Android.
-->

---

# A file made for sharing must not carry secrets

<Mock/>
<div class="abs" style="left:44px;top:112px;display:flex;gap:34px">
<figure><Phone s="login" :w="176"/><figcaption>On the phone</figcaption></figure>
<svg width="70" height="332" fill="none" stroke="#2b1838" stroke-width="2.5"><path d="M4 166H62"/><path d="M54 159l10 7-10 7"/></svg>
<figure><Phone s="painted" :w="176"/><figcaption>In the file</figcaption></figure>
</div>
<div class="abs" style="left:560px;top:116px;width:374px;font-size:18px;display:grid;gap:22px">
<p><b>Password fields are painted over</b> on the phone, before the picture is saved. So is any text you marked as secret.</p>
<p><b>A picture that cannot be painted safely is left out</b>, and the file says why.</p>
<p><b>Video cannot be painted.</b> It stays off unless you ask for it.</p>
<p class="c-soft" style="font-size:16px">Today Tap hides secrets in text and logs, but not in pictures. This has to come first.</p>
</div>

<style>figure { margin:0 } figcaption { font-size:15px; font-weight:700; margin-top:9px }</style>

<!--
This is the largest risk in the whole plan, so it is a condition for releasing the file.

Limits we will say openly: text drawn inside an image or a canvas is not found, and personal data that no rule names stays visible. There is also a setting that leaves all pictures out.
-->

---

# Later: compare it with the run that passed

<Mock/>
<Browser url="test_checkout.html" style="left:44px;top:88px;width:892px;height:374px">
<div class="cmp">
<div class="head"><b>First difference: step 7, Tap apply</b><span>The test did not change. The app went from build 412 to 418.</span></div>
<div class="side p"><Phone s="good" :w="136" mark="note" edge="#0a746c"/><div><b class="c-pass">Passed, build 412</b><p>“WINTER −€5” appeared</p><p>Total became €37</p><p>Pay is enabled</p></div></div>
<div class="side f"><Phone s="bad" :w="136" mark="note" edge="#cf2f1b"/><div><b class="c-fail">Failed, build 418</b><p>“Voucher expired” appeared</p><p>Total is empty</p><p>Pay is disabled</p></div></div>
</div>
</Browser>
<p class="abs" style="left:44px;top:474px;font-size:16.5px">A small addition to the same file. It says what differs, not who is to blame.</p>

<style>
.cmp { position:absolute; inset:0; display:grid; grid-template:46px 1fr / 1fr 1fr }
.head { grid-column:1/3; background:var(--look); display:flex; align-items:center; gap:22px; padding:0 18px; font-size:15px } .head b { font-size:17px }
.side { display:flex; gap:22px; padding:20px 24px; font-size:15.5px } .side b { font-size:17px } .side p { margin-top:11px } .p { background:var(--pass-wash) } .f { background:var(--fail-wash) }
</style>

<!--
The test failed at step 9, waiting for "Paid". The runs part at step 7. That is the step to look at.

Tap keeps the newest passing run of each test. On CI the job has to keep that folder in its cache. The comparison goes into the failure file, so it is there offline too.

The first difference is not always the cause. A banner can differ between two good runs. Before we release this we measure how often that happens.
-->

---

# The watcher looks. tap-test runs your tests.

Tap already has a page called the watcher. The two would share screens, timeline and log.

<div class="abs vs">
<div class="hd"><span></span><b>Watcher <i>exists today</i></b><b class="n">tap-test <i>planned</i></b></div>
<div v-for="r in [
 ['Starts from','Your phones','Your list of tests'],
 ['Runs tests','No, it can only look','Yes, and again when you save'],
 ['Shows your code','No','Yes, the line behind each step'],
 ['Before and after a tap','Yes','Yes'],
 ['Shows','Anyone using a phone: a test, an AI agent, a person','The tests of your project'],
 ['Saves','A video clip you cut','One test, as a page anyone can open']]" :key="r[0]"><span>{{r[0]}}</span><p>{{r[1]}}</p><p class="n">{{r[2]}}</p></div>
</div>
<p class="abs" style="left:44px;top:470px;width:880px;font-size:17px">Open the watcher to see what the phones are doing. Open tap-test to write and fix a test.</p>

<style>
.vs { left:44px; right:44px; top:142px } .vs > div { display:grid; grid-template-columns:200px 1fr 1fr; align-items:center; min-height:43px; border-top:1px solid var(--line); font-size:16.5px }
.vs > .hd { border:0; font-size:20px } .hd i { font-style:normal; font-weight:400; font-size:14px; color:var(--soft); margin-left:6px } .vs span { color:var(--soft) } .vs > div > * { padding:0 14px; margin:0; line-height:1.25 } .vs > div > span { padding-left:0 }
.vs .n { background:#ffeeb8; align-self:stretch; display:flex; align-items:center }
</style>

<!--
People who know the watcher ask this first. It already shows live screens, the screen before and after each action, logs and a view that explains a failure.

Why not a tab in the watcher? The watcher promises that it can only look. Starting tests means running code on your computer. And one page is arranged around phones, the other around tests and code.
-->

---

# First the app, then the file

<div class="abs st">
<div><b>1</b><h3>The app</h3><p>Run your tests and see what they do</p></div>
<div><b>2</b><h3>The file</h3><p>Send one failed test to anyone</p><i>The app</i></div>
</div>
<p class="abs" style="left:44px;top:112px;width:400px;font-size:18px">The app is useful alone. The file is a saved copy of its page, so the page is built once.</p>
<p class="abs c-soft" style="left:44px;top:474px;font-size:15px">Comparing with the run that passed comes later, once files exist.</p>

<style>
.st { left:44px; right:44px; bottom:92px; display:grid; grid-template-columns:repeat(2,1fr); gap:12px; align-items:end }
.st div { background:#fff; border-top:7px solid var(--ink); padding:12px 18px 0; border-radius:0 0 5px 5px } .st div:first-child { border-top-color:var(--look) }
.st b { font-size:15px; color:var(--soft) } .st h3 { font-size:23px; font-weight:750; margin:0 0 3px; line-height:1.2 } .st p { font-size:16.5px; line-height:1.3; margin-bottom:16px }
.st i { font-style:normal; display:block; margin:0 -18px; padding:0 18px; height:62px; line-height:62px; border-top:1.5px solid var(--table); color:var(--soft); font-size:16px }
</style>

<!--
The first useful version is stage 1. The spec says for each stage how we know it is done. A search that tries to break rules about your app is a separate proposal, in .docs/app-rules.md.

There are no dates here on purpose.
-->

---
class: dark
---

# Stage 1 starts with three choices

<div class="abs q">
<div><b>A page of its own?</b><p>Not part of Studio or the watcher, because it is the only one that runs programs on your computer. They share building blocks.</p><em>Going with yes</em></div>
<div><b>pytest first, then JUnit, in the same stage?</b><p>pytest lists its tests at once. Gradle has to compile first.</p><em>Going with yes</em></div>
<div><b>May runs from the app be a bit slower?</b><p>Keeping every screen made our Python device tests 13% slower. Those screens are what the page shows.</p><em>Going with yes</em></div>
</div>

<style>
.q { left:44px; right:44px; top:132px; display:grid; gap:34px } .q > div { display:grid; grid-template-columns:300px 1fr 140px; gap:30px; align-items:baseline } .q b { font-size:21px; line-height:1.2 } .q p { font-size:16.5px; color:#d5cbe0 } .q em { font-style:normal; font-weight:700; color:var(--look); font-size:16px }
</style>

<!--
The 13% is measured: the Python device suite with screens kept around every input, on an API 34 emulator. See .docs/step-evidence.md.

Stage 1 starts with the suggested answers. Three more questions wait for stage 2. All are in section 11 of the spec.
-->
