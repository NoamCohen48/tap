# Checklist: edge cases of a form

Asked of every form, before looking at the app's code. Second version, written after the first trial
(`results.md`) and before the second app was opened. It names no app.

## One thing at a time

1. **Ways in.** Every way to open the form, also from outside the app: another app, a link, a shortcut, a widget. What does each fill in?
2. **Text.** Empty, only spaces, very long, line breaks, emoji, right-to-left, quotes and symbols, spaces at the ends.
3. **Numbers.** Zero, negative, very large, decimals with a comma and a point, digits of other scripts.
4. **Dates and times.** Past, far future, before 1970, midnight, end before start, 29 February, the 31st, the day the clocks change.
5. **Choices.** Every option once, none, all, the default, an option of your own.
6. **Files and codes.** Wrong type, broken, a part missing, several items in one, too large, not permitted.
7. **Fields that follow another.** Change the first after setting the second. Then change it back.
8. **Leaving.** Back with nothing changed, one field changed, a change undone. Save, discard, cancel.
9. **Doing it twice.** Save twice quickly, open again and save unchanged, edit, copy, delete, undo.
10. **After saving.** Is each value the same when opened again, and in every other place that shows it?

## Two things at once

For each dialog open, and for each field changed but not saved:

11. Rotate.
12. Leave by Home and return; return after Android ended the app.
13. Change the language, font size or dark theme.
14. Press Back. Is only the dialog closed?
15. Open the keyboard. Can Save and the last field still be reached?
16. Combine the options that both change the same thing, two by two.

## The phone

17. A time zone west of UTC, one far east, and a change of zone after saving.
18. 12 and 24 hour clock, first day of the week, right-to-left language, digits of other scripts.
19. Each permission refused, refused for good, and taken away later.
20. Something missing: camera, file app, map app, network, account.
21. No data yet, very much data, and the item changed or deleted elsewhere while the form is open.
22. Screen reader: does every control have a correct name?
23. Settings of the app that change the form or its defaults.

## Rules for trying

- Type with keys, as a person does. `fill` can enter what a keyboard cannot.
- Open the app from its icon.
- Repeat an odd result as a person would do it before writing it down.
