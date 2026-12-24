# Keep learning an app

Decision record (built). An app can be switched on for learning. From then on
every session that uses it, an agent, a test or a person, adds the screens and ways it saw to the app's saved
map. Nobody calls anything during or after the session. Off by default.

It does not replace the crawler (`tap-explorer run`): the crawler goes where nobody has been, learning
collects what people do anyway. Both write to the same map ([app-explorer-redesign.md](app-explorer-redesign.md)).

## Where it lives

In the daemon, because only the daemon sees every client. `AppMapService` gets two RPCs:

- `SetLearning(package_name, on, map_name?, pictures?)`: `map_name` defaults to the map it is
  learned into already, else the package.
- `ListLearning()`: each app with its map, options, when it last added something, how many steps, and
  why it stopped if it did.

The list is one file, `<state dir>/learning.pb`, so it survives a restart. A change applies to devices
that are attached now, from their next command; switching off stops at once, and what was not added yet
is not added. The switches are `tap learn` and one on the map page. `tap learn` is a command of the server's
own CLI because this is a setting of the machine for every client, for a person to decide; `tap-agent`
therefore has none, only `attach --no-learn` for its own session. The Python and Kotlin SDKs have no map calls at all, so they only have the attachment's side:
`learn` when attaching, and which apps are learned from a device.

## What a session does

1. **Capture.** On an attachment the daemon takes the before-input screens that maps are drawn from
   (`before_input`, [step-evidence.md](step-evidence.md)) when the client asked for them *or* an app is
   being learned. The two are kept apart: `SetEvidencePolicy` and `ListConnections` still speak only of
   the client's policy, and switching either off leaves the other. History keeps the content of the
   client's apps and of the learned ones. A screen read for learning alone (`learning_only`) is left out
   of `ReadHistory` unless it is asked for, so a client's own history reads as it always did.
2. **Add.** A learner in the daemon reads the kept history, exactly as `AddToMap` does, and writes
   through the same `SavedMaps`. A step is known by its attachment and sequence, so adding it twice
   changes nothing.
3. **When.** Every five minutes while a session runs, and 5 s after an attachment ends for any reason:
   detach, release, lost connection. After a pass the learner rests ten times as long as the pass took, at
   most those five minutes, so a large map does not keep the machine busy. History forgets after an hour
   or 256 MiB, so waiting for the end would lose the start of a long session. The add runs in the
   background; detach does not wait for it.
4. **Shutdown and crash.** A stopping daemon gives the learner at most 5 s of its shutdown time. What
   was left, and what a crash left, is added at the next start from the history that is still there.
   Only steps made after the app was switched on are ever added. A stopping daemon takes no closing
   screen, so the screen that the last input of such a session led to is missing.

An attachment can refuse with `AttachRequest.learn = false`: a test that fills the app with junk, or
the crawler, which adds its own path with its report.

## Cost

The read before each input, measured before learning existed, on an API 34 emulator with software
rendering: median 0.31 s, 95% under 0.94 s, and the Python device suite took 13% longer.

With learning, on a DroidForge container (Android 15) and the small screens of the fixture's shop, 48 taps
and 48 presses of Back in each mode, the modes taking turns (median, 95th percentile in ms):

| | Tap | Back |
|---|---|---|
| Off | 109, 149 | 53, 74 |
| Learned, with pictures | 159, 208 | 95, 181 |
| Learned, without pictures | 124, 170 | 61, 113 |
| Another app is learned | 104, 158 | 41, 82 |

So there it is 40 to 50 ms, most of it the picture, and nothing measurable for another app. The two devices
do not compare, and a phone is **not measured**.

- **Only the learned app pays.** The driver looks at the package in front first (`CaptureEvidence.packages`)
  and reads neither tree nor picture when it is another app. Before, it read both and the daemon threw
  them away, so a client's own `packages` got cheaper too.
- **No picture of a look the map already has** could save more. It needs the tree on the daemon before
  the picture is asked for, so a new screen would cost a round trip more. The only split we have is one
  failure capture: picture after 160 ms, tree 230 ms later. That is no basis for it: measure first,
  build only if the picture is a large part.

## Growth

A learned path is worth keeping for the ways it proves, not for the hundredth time. Only learned paths
are thinned; crawls and paths someone added by hand never are.

A map holds up to 5000 learned steps in 2000 paths (10,000 steps are drawn at most, whoever added them).
Past that the oldest repeats go first, down to four fifths. Kept, in this order:

1. every step that a hand correction or a crawl report is anchored on;
2. for each screen, one step of every look, in each of the three newest versions; of older versions,
   what no newer one has, and the rest of them as long as it fits;
3. the newest passage of every way between two screens, with what was done on the screen before it;
4. one time of each state with the screens before and after, the most frequent first, as long as there is
   room ([app-map-states.md](app-map-states.md));
5. the newest of the rest.

So no screen, way or correction is lost. The map is drawn before and after; if a screen, look or way
would be missing, nothing is removed. Where steps were removed the path is marked cut, so no false arrow
joins the two ends and it is not reported as a missing screen. Learned paths share pictures: one per
look or state and version, not one per session.

When even that does not fit, or at the limits of all maps (512 MiB, 256 MiB free on the disk), learning
stops for that map. `ListLearning`, the page and the daemon log say why. The session does not notice.

## Privacy

What is masked today, and holds here too:

| | In history | In the map |
|---|---|---|
| Password fields, `sensitive` text, redaction patterns | masked before writing | masked |
| Text typed by a command | kept unless sensitive | not stored |
| Text inside input fields | kept unless sensitive | not stored |
| Other texts on the screen (names, messages, amounts) | kept | kept |
| Screens of other apps | package name only | package name only |
| **Pictures** | **not masked** | **not masked** |
| `FLAG_SECURE` screens | no picture | no picture |

So a map of an app in real use holds real people's data. Therefore:

- **Every device is learned from alike**, phones too (the owner's decision; an emulators-only default was
  built and dropped). Whoever switches an app on is told that pictures are not redacted.
- `pictures = false` learns the structure alone. A client's own `image = false` is respected too.
- It is never silent: attach names the learned apps in its response, `tap-agent` prints it, and the page
  shows that a map is learning and how to stop it.
- Everything stays on the machine, in the state directory (0600). Switching off stops adding and keeps
  the map; `DeleteMap` deletes it and switches learning into it off.

## Failure

Learning reads the screen before an input and nothing else; screens the client kept after an input are used
when they are there. A capture that fails or times out leaves a
gap in the path; the command is sent once, after it, as with any `before_input`. An error of the learner
is a line in the daemon log and a reason in `ListLearning`, never an error of a call. It holds no lock
that a command waits for.

## Reading a mixed map

A path says who added it: crawled, added by hand, or learned. The page folds learned paths into one group
per version, newest first, so hundreds of sessions do not push the others out of the list; the map itself
is the same drawing. After thinning a count is the least it can be, so the page says "seen at least".
What a crawler did not open stays listed until a later path of any kind opened it.
"Not reached" in a version compare needs one care: with learned paths it means "nobody went there", so the
compare says when a side has learned paths only.

## Rejected

- *Adding when the client asks.* That exists (`AddToMap`), and forgetting it is why maps stay empty.
- *Writing each screen to the map as it is captured.* Every input would wait on the map's files, and
  history already is the durable copy.
- *A map per session, joined on request.* Moves the growth problem to the reader.
- *Refusing a session when the map is full.* Learning is never worth a failed test.

## Tests

In `LearnedMapsTest` (what is added, thinned and kept, with random walks) and `LearningTest` (whole
sessions through the daemon with a fake driver). Off by default; two sessions and the same session twice; end by a lost connection; shutdown and a
restart over leftover history; a client's own policy, with learning switched on and off during it; an
attachment that refuses; thinning keeps every screen, way and correction; the
size limit; a learner that throws, with the same calls and results as without it.
On a device: `clients/explorer/tests/device/test_learn.py` (a session adds itself, one that refuses does
not, the client's history stays as it was, and a client that is killed loses nothing). Not run: a phone,
and an app with large screens.
