# What a screen of the app map can show

A card of the map ([app-explorer-redesign.md](app-explorer-redesign.md)) is a page. This is about what the
page can show: "Log in, pressed with a value in Password, stays on Log in and shows Wrong password". Built
in December 2026, in `host/daemon/…/appmap/ScreenFacts.kt` and `ScreenStates.kt`.

## The rule

**A state is the difference between the screens before and after one action that stayed on the same card.**
Nothing is stored about it: it is read from the same kept screens as the map, so a better rule also improves
old maps. A message also counts when the action led to another card ("Note deleted" on the list).

What can differ, the strongest first:

1. `MESSAGE` (a toast or snackbar) and `ERROR` (`AccessibilityNodeInfo.getError`);
2. `SHOWS`: a text that was not there, or says something else;
3. `ENABLED`, `DISABLED`, `CHECKED`, `UNCHECKED`, `SELECTED`;
4. `HIDES`: a text that went away. It only comes along with another sign: alone it says that something closed.

Two times are the same state when their **strongest** signs are the same. The map lists only what all those
times had in common. So one error is one state, whatever else moved with it.

The daemon says what differed and never what it means: "Wrong password" is a text that appeared, not a "failed
login". The words of a sign (`MapSign.summary`) come from the daemon too, so the page, `tap-explorer compare`
and `tap-agent map` say the same.

## What is data and no state

Decided by structure and repetition, never by a list of words:

- rows of a list. A button with only an icon is not a row, though it takes a long press for its tooltip;
- the values of fields. Compose gives a value a text of its own inside the field: it is known by saying the same
  as the field, or only dots. A placeholder that comes back when the field is emptied is known by its place on
  the line of the value; an error stands under it;
- a text in which only numbers changed ("Saved 3 times"), and one that is no more than a number or a time;
- the choice among four or more controls whose names differ only in a number: the days of a calendar;
- a place that said four or more different things, each hardly twice (a clock, a name); what came and went
  again was said once;
- anything, when fewer than 30% of the texts are left: that is another page of the same card;
- after a scroll, all texts: another part of the content shows. Messages, errors and controls still count;
- everything but messages when the language, size or font changed.

An action through another app ("Allow", then back) says nothing about the screen.

## What is told of the cause

The action, the screen it was made on, and the **names** of the fields that somebody typed into since the app
came there and that were not empty: "with a value in Password".

A typed value is never told: not as a text of its own, not where a sentence repeats it ("No results for …"), and
not in the selector of the action. Only the fields of the two screens are known, so a value that shows up after
its field is gone ("Hello, …") is told like any text, unless it still stands there from then.

`TypedValues` takes the values out of the screens of a path before a map is drawn from them, and before a saved map
keeps them, so the two cannot differ (`SavedMapsTest`). A text that showed before the field held the value is the app's
own ("Add a note" with "a" typed) and stays. A number of fewer than four digits stays in a sentence: a counter would
be another text with each value. A selector that looks for a text is saved once its screen says whether that was typed;
without that screen, its texts are not saved.

## Decisions

- **States do not touch identity.** They are found after the cards are placed. No card is split, no id
  changes, and saved corrections keep their meaning.
- **Being wrong is cheap.** A person can hide a state, or merge two of one screen, with undo. The
  correction names steps, so it holds for sessions added later. There is no renaming: a state is called by
  what it showed.
- **`CompareMaps`** tells a state only when both sides took the same action (same screen, control and filled
  fields), one side showed it every time and the other never. Everything else would report what a run did not
  try. States are not compared without a common language. "Not seen" is not "gone".
- **`FindWay` leaves states out.** It leads to screens. A way to "Wrong password" would need a wrong value,
  which the map does not keep.
- **A saved map** keeps a picture for each state, both of the screen right after the input and of the next
  one. For a message the map shows the first, where the toast is still in the picture.

## Toasts

A toast is in no accessibility tree, and the picture before the next input is often too late for it. So the
driver keeps the last ones and each evidence screen carries those shown since the last one
(`EvidenceScreen.toasts`, [step-evidence.md](step-evidence.md)). Android shows toasts one after the other: one
with the text of another within 4.5 seconds may have waited in that queue, so it is not told of the later
action.

## Measured

Random walks of up to 300 steps through 29 open-source apps from their GitHub releases (Views, Compose, Flutter, React
Native), on API 35, with the screen before and after each input. The same recordings went through the first rule and the
one described here. Each state was judged by eye. **Real** means a person testing the app would call it something the
screen showed.

| Apps | Rule | States | Real | Data | Half-way | Another page |
|---|---|---:|---:|---:|---:|---:|
| 19 the rule was improved on | first | 200 | 118 (59%) | 55 | 18 | 9 |
| | now | 146 | 120 (82%) | 9 | 8 | 9 |
| 10 looked at only afterwards | first | 147 | 108 (73%) | 21 | 17 | 1 |
| | now | 125 | 105 (84%) | 12 | 7 | 1 |

- *Half-way*: the screen was still changing. *Another page*: a wizard or tabs that share one card.
- **About one state in six is not worth telling.** The best apps give only real ones (settings, choices, forms with
  toasts). The worst are those whose screens are mostly the user's own data: a tag manager had 2 real of 9.
- A first count of 26 or 27 real of 30 came from 5 apps close to those the rule was made with. It was too good.
- One judge, and random walks: they type nonsense and rarely finish a form. Real tests reach more messages.
- After the count, two small things were fixed that the last 10 apps showed: a button in an emptied field was taken for
  its placeholder (+2 real), and values that a sentence repeats are left out.
- Later the rule began to count a text that came and went again as said once. On the same recordings that changed one
  app: 25 states became 22, the three gone being rows of its list that had swapped places.
- **Missed**, among the changes that were not told: mostly typing, scrolling, counters, clocks and dates, as intended.
  Real misses are screens of so few texts that one change is "another page", and choices shown only by an icon
  without a name.
- The fixture's shop, per run: 7 states in 16 steps that stayed. Its counter ("Saved 3 times") gave none.
- **Comparison:** two runs of the same shop: nothing. Its two editions: exactly the missing "Wrong password".
  Pairs of runs of the same app: nothing, except two pairs of random walks with one state each, where the
  same button met other data. Measured with the first rule.

## What it cannot tell

- A date or a name that was seen only two or three times looks like a text.
- The steps of a wizard on one card, with 30% or more of their texts in common, are told as states.
- Four or more real options that differ only in a number ("5 min", "10 min", "15 min", "30 min") are taken for data.
- Only what an action led to while screens were kept. The map does not know the states nobody saw.
- An error that was there before the action is not told again: the second wrong password looks the same.
- A snackbar that came and went between two inputs needs the screen after each input (`after_input`). A toast
  does not.
- A picture-only state (a red border, an icon without a name) is in no tree.
- Without `after_input`, the toast is usually gone from its picture.

## Learned maps

A learned map ([learn-app-maps.md](learn-app-maps.md)) has states like any other. Learning itself only reads the
screen before an input, so it sees what is still there at the next one; what the client kept right after an
input is taken as well. When the map has too many steps, one time of each state stays, with the screens
before and after, the most frequent states first, as far as there is room after the screens and ways. A state
never makes a map full: an app can say something new without end. States that a correction names always stay.
Some samples of each place that says data stay too, or the few texts left would look like states.

## Not built

**A crawler that tries wrong values.** It would find the errors of forms by itself. It is left out because
wrong values can lock an account or reach a real server, so it needs its own limits: only forms a person
named, only on a test account, and a stop after the first refusal.
