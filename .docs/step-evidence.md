# Evidence of a step

Decision record. When a command fails, Tap keeps the screen as it was at that moment. On request it
also keeps the screen around every input. Tap returns evidence; the caller owns reports, verdicts
and what to do with it.

## What was missing

A wait that timed out returned text: the selector, its nearest misses, what covered the target.
The tree and the picture were captured by the client afterwards, in a `finally` block or an
`afterEach`, by which time the dialog was gone or the next screen was up. Visual checkpoints
(#88) were taken inside the command's own budget, and skipped below 250 ms, so a timeout, the
case that needs a picture most, never had one.

## The moment of a failure

**The driver reads, the daemon asks, before the failure is returned.** The daemon sends the
driver a host-internal `CaptureEvidence` request as soon as the failed response arrives, and only
then returns the failure. The driver runs requests in order, so whatever the caller sends next
runs after the capture. The failure itself does not wait: it carries an `after_evidence_id`, and
`EvidenceService.GetEvidence(id)` waits for the capture if it is still running.

Rejected:

- *The client asks after it got the error.* One more round trip, and in a client that runs
  commands concurrently another command can come first. Every client would need its own copy.
- *The driver captures inside the failed command.* The failure would arrive only when the capture
  is done, late by hundreds of milliseconds, and the command's budget is already spent.
- *ADB (`uiautomator dump`, `screencap`).* UiAutomation is held by the driver, and each call costs
  a process start.

**Its own budget.** 2 s for the reads, whatever is left of the command's. The reads run on a thread
of their own in the driver: accessibility reads of a hung app block for seconds each and cannot
be interrupted. When the budget ends the parts that are ready are returned and the others are
`TIMED_OUT`; a capture that asks while a hung read is still running gets `DRIVER_BUSY`.

**The next command waits, but not on its own budget.** A command's budget starts when the driver
accepts it. Queued behind a capture it would pay for it, so the daemon holds the next command
back until the capture ended, 4.5 s at the very most.

**Evidence never claims to be earlier than it is.** Each part has its own time, on the daemon's
clock and as `after_command_ms`, measured on the device from the end of the command to the end of
the read. `commands_between` counts commands other callers ran in between.

**Which part is read first depends on the moment.** On a moving screen the two parts can differ by
one tree read, and their times say so. After a failure, after an input and on request the picture
is first, being the faster: that screen is about to pass. Before an input, after a wait and at the
end the tree is first (`CaptureEvidence.image_last`): that screen is the one the test has reached,
an app's tree is new before its drawing is, and the picture must show the screen the tree names.
Measured on the API 34 emulator with a test that does not wait between its steps: a tree read took
0.2 to 1.0 s, and with the picture first most screens carried the picture of the screen before them.

**Toasts come with the screen.** A toast is a window without nodes and lasts 2 to 3.5 s, so neither
part shows it reliably. The driver already hears each one for `await_toast`; a capture returns those heard
since the last one (`EvidenceScreen.toasts`, the newest 10, with text and device time). A capture before
an input or at the end takes them, and one between two inputs leaves them for the next (`CaptureEvidence.keep_toasts`), so
every toast is on the screen before the input that followed it, whatever else was captured in between. When the
hierarchy could not be read, the next capture has them. In history, a policy with `packages` keeps only those apps' toasts.
`await_toast` and the toast history are untouched. Masking applies as to nodes.

**The failure never changes.** A capture that fails, times out, is refused or loses the driver
leaves the error as it was. Its evidence says `MISSING` with a typed reason. After
`INDETERMINATE` a capture is an observation like any other: nothing is replayed.

**What is captured.** Every `Execute` that ends in an error, except: `snapshot`, which clients
poll until the node exists; the device-log operations that are not steps; and commands rejected
before the device looked at its screen (invalid or unsupported), whose screen explains nothing.
A wait the client polls itself (`await_until`, `Device.waitUntil`) is invisible to the daemon; the
SDKs call `CaptureEvidence` when it gives up.

### Default: on

| | Cost |
| --- | --- |
| Command that succeeds | nothing: no request, no allocation, one branch |
| Command that fails | the failure is returned after one more frame is written to the driver, well under a millisecond |
| The next command after a failure | waits for the capture: *estimated* 100–300 ms on an ordinary screen, at most 4.5 s when the app hangs |
| Memory | newest 16 captures of a connection, at most 16 MiB, dropped with the connection |
| Disk | none, unless the attachment keeps its screens in history (below) |

A failure nobody foresaw is the one that needs evidence, so opt-in would miss exactly those.
Success costs nothing, and a test that failed usually sends no next command but teardown. Loops
that expect failures (`tap` until it works) can turn it off for the call. One measured failure
took longer than the estimate: see "Device evidence".

`EvidencePolicy` is set per attachment (`AttachRequest.evidence`) and overridden per command
(`ExecuteRequest.evidence`), field by field.

## The screen around every input

Opt-in: `EvidencePolicy.before_input`, `after_input`, `after_wait`, `settle_ms`, `packages`,
`history_image` (pictures apart from those of failures), at attach or with `SetEvidencePolicy` on
a live attachment.

### What "after" means

Tap waits for nothing the test did not ask for, so it cannot know when the app has finished
reacting to an input. A picture taken at once shows a ripple or half a transition; a picture
taken later needs a wait, which is a decision of the test.

**So the screen after input N is the screen before input N+1.** `before_input` reads the screen just
before each input is sent. By then the test's own waits have settled it, and it is exactly
the screen the next input was made on: a command resolves its element once and does not poll, so
nothing is between the read and the input but the read itself. No wait is added; the cost is the
capture. The last input has no next one: a `CLOSING` capture is taken when the policy is switched
off and at detach.

`after_input` is for whoever wants the immediate screen. It says how long after the input it was
read. `settle_ms` asks for a wait, at most that long, for the accessibility events to pause 100 ms;
`settled` says whether they did. The caller chose that wait, for that attachment.

`after_wait` reads the screen that ended each wait command that succeeded. `before_input` alone shows
most of them, just before the next input, but not the last checks of a test, which no input
follows, nor a screen that has already changed again. It is its own switch because a wait
followed by an input then costs two reads. Waits a client runs by polling are many commands to
the server, none of them a wait: they have no such screen.

An app that is learned ([learn-app-maps.md](learn-app-maps.md)) has the same screens read for the daemon
itself. The client's policy, and what its history shows, stay as they are.

Rejected: settling by default (adds waiting to tests that did not ask); a continuous screencast
(Tap has recordings).

**What counts as an input**: commands that send input or change the device, and the app calls that
replace the screen (launch, force-stop, clear-data, open link, …). Reads and waits do not. An
input that failed has its failure evidence instead of an after-screen.

### The link

Each capture is a history entry of the connection: a `ScreenEvidence` without its content, with the
`seq` of the call, its step, the side of the call it is on, and what the input aimed at. The driver
notes the target while it resolves the element: the bounds and the touch point come from nodes it
had already read, never from a second lookup. Entries of an attachment are written in capture
order. App Explorer builds its map from them: `RetainedLogs.evidenceScreen(id)` is the redacted
screen, `GetEvidence` the picture.

### Storage

- Content is stored by SHA-256 next to the connection's history segments: the structured screen
  compressed, the picture as it is (at most 640 px, a thumbnail to recognise the screen by). An
  unchanged screen costs one entry of a few hundred bytes.
- It obeys the history's policy: age, bytes, the hard budget and the free-space reserve. Screens
  may use at most half of the policy's bytes, so a long run cannot push out the logs; the least
  recently used content goes first and its entries say `EXPIRED`.
- A named recording protects the content of the entries inside it, from eviction and not from the
  hard limits, like everything else in it. At a hard limit the entry is written and says
  `STORAGE_LIMIT`.
- Files are not synced to disk one by one. One cut short by a crash does not match its hash and reads
  as missing, never as another screen.

### Visual checkpoints

The kept screens replace visual checkpoints: `Command.visual_checkpoint`, the picture in
`CommandResult`, and the capture scopes of the two SDKs that passed it to a callback. Both gave the
screen and the aim of a tap; the checkpoint had no tree, was lost unless the caller stored it, was
taken only when the command had time left, and covered taps and waits, not swipes, text or keys. A
caller that wants its own sink reads the connection's history.

`visual-report.zip` stays and is now built from the history when the test ends (`tap-visual/2`).
The runner switches `before_input` and `after_wait` on for the test and off after it, which captures the closing
screen and returns once the history has everything before it. The format has the pictures and the
steps, not the trees, which are one `page.save_evidence` away while the history lasts.

### Cost

| | Cost |
| --- | --- |
| Off (the default) | nothing: one branch per command, no request, no thread, no file |
| `before_input` | each input waits for its capture: *estimated* 100–300 ms, at most 4.5 s when the app hangs |
| `after_input` | the same again for the next command, plus the settling it asked for |
| `after_wait` | the same again for the command after each wait |
| Disk | *estimated* 20–80 KB per different screen, nothing for an equal one |

## Privacy

- The tree passes through the same redactor as the event log: text typed as sensitive and text a
  redaction pattern names is masked, in every text field and in the selectors. The text of a password field is
  removed, also where Compose draws it: a text inside the field that is as long as the field's own, since around
  "show password" the two can be of different moments. When their lengths differ too, the drawn value stays: type
  secrets as `sensitive`, which masks them everywhere.
- Kept screens are redacted before they are written, and rewritten when a rule is added later. If
  that fails they are withheld.
- **Pictures are not redacted**, in memory or in history, also not by a rule added later. `image:
  false` turns them off.
- `packages` keeps other apps' screens out of history: only the name of the app is recorded.
- A `FLAG_SECURE` window is drawn black by Android, without saying so. When a window's area is
  black the driver reads the window flags, and reports `SECURE_WINDOW` instead of a black
  picture. A screen that is only dark is kept.

## Upstream

| Tool | How evidence is tied to a step | Decision |
| --- | --- | --- |
| Playwright trace viewer (v1.56.0, `tracing.ts`) | `before@id`, `input@id`, `after@id` snapshots per action, resources stored by SHA-1; capture errors are swallowed | Adopt the moments and content addressing. Report capture errors. Reject the continuous screencast: Tap has recordings |
| Maestro (`01a3e442`) | `AssertionFailure` carries the hierarchy at failure; per-step screenshots only when asked | Adopt both. Reject capture inside the report writer |
| agent-device (`0ebd2540`) | A digest of the screen after an action as cheap evidence; `--settle` is explicit | Adopt explicit settling. A digest or screen signature is App Explorer's to design |
| Appium UiAutomator2 driver (`7a54db00`) | A quick look found nothing that ties evidence to a command; screenshots are the client's | Nothing to adopt |

## Device evidence

The device tests (`clients/python/tests/test_evidence.py`, `EvidenceTest` in `samples/fixture-tests`)
run in CI on an API 34 emulator. They cover a secure window, a hung app, the screens around inputs
and the input target. After one failure there the picture was read after about 160 ms and the
structured screen after about 390 ms: 45 KB of JPEG and 41 KB of JSON.

Unverified:

- API 29: nothing here has run on it. Detecting `FLAG_SECURE` (black pixels, then the flags in
  `dumpsys window windows`) is tested there only on hand-written samples of its format.
- What an input waits for `before_input`, and the size of kept screens, are estimates.
- `visual-report.zip` has not been produced from a real device.
