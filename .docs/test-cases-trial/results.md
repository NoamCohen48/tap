# Trial: can edge cases be found before writing tests?

Catima 2.46.1, "Add card", 2026-12-25/26, on one leased DroidForge device (Android 15, no camera).
`cases.md` is the list made without the code. It was committed before Catima's source, tests and issues were
opened, and is not edited since. Corrections are here.

**Outcome: promising, not proven.** The list found things nobody seems to have reported, and covered most of
what the app's own tests check. It missed most of the bugs people really had. Improve the checklist and repeat on a
second app before building the client.

## The bar

There was no list from the user. Catima's own tests and its bug reports took that place. Bug reports are a harder
measure than a person's list, because they collect six years of surprises.

| Proposed bar | Result |
|---|---|
| 3 or more useful cases that were missed | 4 candidates below. The user decides whether they are useful |
| 7 of 10 of the known cases on the list | Own tests: 15 of 19 (79%). Past bugs: 12 of 33 (36%) |
| At most 1 in 3 is noise | Not judged yet: it needs the user |

The counts are one reader's judgement. "On the list" means the case is named, not that trying it would have shown the bug.

## Not in Catima's tests, and no report found in a short search

| Case | What happens |
|---|---|
| 5 | A card ID of spaces only is accepted and saved |
| 31 | An empty barcode value is accepted, and the chosen barcode then disappears without a message |
| 54 | Back after entering only the ID leaves without a question |
| 62 | A screen reader calls the front image "Back image". The layout has the wrong label |

Of the other results marked "Odd": 2 is correct (the app has a separate text for a denied permission), 15 is
intended (a test checks it), 26 may be intended, 37 is close to #2847 and 39 to #1775.

## Two open bugs the list missed

Both were tried on the device after reading the reports and the code.

- **Dates (#2460).** In New York time, picking 15 January sets 14 January. In Jerusalem time it is right.
- **Language change (#1531).** Change the language while the form is open, then save. The card with ID 92 got a
  barcode that scans as the words "Same as ID".

Also found with the code: an invalid balance (`1,2,3`) turns into `0.00` after leaving the app and coming back.

## What kind of case it missed

| Kind | Examples from the bug reports | Add to the checklist |
|---|---|---|
| Two things at once | #1531, #1379, #1461, #1201, #1432, #218 | With each dialog open and each field changed: rotate, leave and return, change the language |
| Time and numbers of other places | #2460, #753, #1856 | A time zone west of UTC, very old dates, digits of other scripts |
| Something missing on the phone | #1211, #856 | No camera app, no file app |
| Input of an unusual shape | #2317, #2176, #553, #182, #1215, #244 | Files with a part missing, two codes on two pages, line breaks, unsupported and hard-to-read codes |
| Doing it twice or undoing it | #155, #234, #283 | Focus a field again, change a value and change it back, save after each side dialog |
| Covered controls | #2431 | Is Save reachable with the keyboard open? |

Most of these are general. A checklist can hold them without knowing the app. The two-at-once group is the largest,
and the "one unusual thing at a time" rule in the deck excludes it. That rule should change.

## What the code added

This cannot be measured here: the source and the bug reports were read together. Next time, read the source,
write down its cases, and only then open the reports.

## What it says about Tap

- **The crawler refuses DroidForge.** Tap reports the device as `physical`, because `ro.kernel.qemu` is not set.
  The walk was done by hand with `tap-agent`.
- **`fill` can enter what a person cannot.** It sets the text at once. It gave `-3` → $0.30 and `1x` → $1.00, but
  the keyboard cannot enter either. Tries must type with keys.
- **`fill` takes at most 256 characters,** so longer text could not be tried with it.
- **How an app is started matters.** After a launch through adb, coming back with a launcher intent lost the form. With the real icon it did not.
- **The driver connection was lost once,** in about an hour. The cause was not looked into. Attaching again was enough.

Each false lead looked like a real bug until it was repeated as a person would do it. A client must do that before it
shows a case as odd.

## How the counts were made

**Past bugs.** From the 210 issues labelled `type: bug`, those about adding a card that a try on a device could
show, without crashes only on old or single devices. Repeats are joined.

- On the list (12): #2555, #2503, #2141, #1775, #1506, #691, #568, #288/#362, #157, #130, #295, #2932/#2921.
- Not on the list (21): #2460, #2431, #2317, #2176, #1856/#953, #1531, #1461, #1432, #1379, #1215, #1211, #1201, #856,
  #753, #553, #283, #244, #234, #218, #182, #155.

**Catima's tests.** Behaviours of adding a card in `LoyaltyCardViewActivityTest`, `ImportURITest` and `PkpassTest`.

- On the list (15): required fields, Back, scan, set and remove expiry, set and empty balance, barcode follows the
  ID, barcode with its own value, no barcode, rotation, share link, broken link, pass with and without a barcode.
- Not on the list (4): a failed scan, a cancelled scan, a language without a region, a pass without its data part.

## Next

1. The user marks the cases in `cases.md` as useful or noise.
2. Extend the checklist with the table above.
3. Repeat on a second app. Bar: at least 6 in 10 of its past bugs, and the noise limit as before.
4. If it passes, rewrite `test-author.md` with finding cases as its first half.
