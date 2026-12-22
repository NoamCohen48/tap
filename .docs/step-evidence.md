# Evidence of a step

Decision record. When a command fails, Tap keeps the screen as it was at that moment. Tap returns evidence; the caller owns reports,
verdicts and what to do with it.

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
the read. `commands_between` counts commands other callers ran in between. The picture is read
first, being the faster; the tree follows, so on a moving screen the two can differ by one tree
read, and their times say so.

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
| Disk | none |

A failure nobody foresaw is the one that needs evidence, so opt-in would miss exactly those.
Success costs nothing, and a test that failed usually sends no next command but teardown. Loops
that expect failures (`tap` until it works) can turn it off for the call. The 100–300 ms is
reasoned from the picture and tree times seen in earlier work, not measured: see "Unverified".

`EvidencePolicy` is set per attachment (`AttachRequest.evidence`) and overridden per command
(`ExecuteRequest.evidence`), field by field.

## Privacy

- The tree passes through the same redactor as the event log: text typed as sensitive and text a
  redaction pattern names is masked, in every text field and in the selectors. The text of a password field is
  removed.
- **Pictures are not redacted.** `image: false` turns them off.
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

## Unverified

No device test has run for this yet; they are written
(`clients/python/tests/test_evidence.py`, `EvidenceTest` in `samples/fixture-tests`). Until then:

- The 100–300 ms the next command waits is an estimate.
- Detecting `FLAG_SECURE` (black pixels, then the flags in `dumpsys window windows`) is tested on
  hand-written samples of the API 29 and API 34 formats, not on real output.
- That a hung app leaves the picture, and only the tree is `TIMED_OUT`.
