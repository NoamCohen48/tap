Screens of seven apps for `AppMapCorpusTest`, recorded on an emulator with made-up data. Structure only:
node depths, classes, resource names, accepted input and bounds; no pictures. `screen` is the real screen a
person's list names, `?` when the list does not cover it.

- With ids: `wizard` (Tap's old wizard fixture), `loop` (Loop Habit Tracker), `notes` (Fossify Notes) and
  `catima` (Catima). Texts are 8-digit hashes, and only window roots have bounds.
- Without ids: `player` (a Compose music player), `habits` (Habit Maker, Compose) and `tracker` (Table
  Habit, Flutter). Every word is six letters of a hash, because the rule reads words; digits and
  punctuation are kept. Nodes that take a long press have bounds too.

`habits` and `tracker` are the held-out ones: the rule was not changed after it was tried on them.

A node is `[window, depth, class, resource, accepts, text, description]`, with the bounds added for some.
`class` and `resource` index `strings`, -1 for none; `accepts` has `c`lick, `l`ong click, chec`k`,
`s`croll and `e`dit.
