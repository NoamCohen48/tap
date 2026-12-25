# Cases found without the code: Catima, "Add card"

Catima 2.46.1 (`app-foss-release.apk`), on a clean Android 15 DroidForge device without a camera, 2026-12-25.
Written from the installed app and a general checklist. Catima's source, tests and issues were not opened
before this file was committed. Catima is a public app, so the model that wrote the list may know it from training.

"Tried" means it was done on the device. "Odd" marks a result somebody should look at; it is not a verdict.

## Ways to start

| # | Case | Result |
|---|---|---|
| 1 | Camera permission denied, or denied for good | Tried. The other ways to add still work |
| 2 | What the scan screen says after a denial | Tried. Odd: it speaks of a missing camera, not of the permission. This device has none, so check on one that does |
| 3 | Scan a barcode with the camera | Not tried: no camera |
| 4 | No barcode: empty ID | Tried. OK is disabled |
| 5 | No barcode: ID of spaces only | Tried. Odd: accepted and saved; the card shows an empty line |
| 6 | Enter by hand: warning first, then a list of barcodes that follows the text | Tried. Works |
| 7 | Cancel the "Scanning is recommended" warning | Tried with Back. Returns to the scan screen |
| 8 | Image with one barcode | Tried. Value and type are filled in |
| 9 | Image without a barcode | Tried. "No barcode was found" |
| 10 | Image with two barcodes | Tried. Asks which one |
| 11 | PDF with the barcode on page 2; PDF without one | Tried. Found; "No barcode was found" |
| 12 | Password-protected PDF | Tried. "Couldn't read the file", with no word about the password |
| 13 | Broken PDF or pass file | Tried. "Couldn't read the file" |
| 14 | Pass file with a barcode, note and expiry date | Tried. All filled in |
| 15 | Pass file without a barcode | Tried. Odd: the card ID becomes the words "No barcode" |
| 16 | Pass file that already expired | Tried. Added without a warning |
| 17 | Text shared from another app | Tried. It becomes the card ID |
| 18 | Image or PDF shared from another app | Not settled: adb could not give the app access to the file |
| 19 | Broken share link | Tried. "Couldn't parse the import URI" |
| 20 | Valid share link | Not tried |
| 21 | Close a picker without choosing | Not tried |

## Card tab

| # | Case | Result |
|---|---|---|
| 22 | Name empty or only spaces | Tried. "Field must not be empty" |
| 23 | Save with an empty name from another tab | Tried. Goes to the Card tab and shows the error |
| 24 | Very long name (248) and ID (250) | Tried. Saved; the barcode is too dense to tell its bars apart |
| 25 | Hebrew and emoji in the name | Tried. Kept |
| 26 | ID that does not fit the barcode type (letters in EAN 8, wrong check digit in EAN 13, Hebrew in Code 128) | Tried. A short message. Odd: the card can still be saved, without a barcode |
| 27 | Clear the ID | Tried. "Field must not be empty" |
| 28 | Change the ID when the barcode follows it | Tried. The barcode follows |
| 29 | Change the ID when the barcode has its own value | Tried. Asks "Update barcode value?" on save |
| 30 | Yes and No in that question | Not tried |
| 31 | Barcode value left empty in its dialog | Tried. Odd: accepted; the field is blank |
| 32 | Barcode value different from the ID | Tried. Kept in the form |
| 33 | Encoding UTF-8 against ISO-8859-1 with accents | Not tried |
| 34 | "Edit barcode", then Back | Tried. The form is kept |
| 35 | Card colour or picture | Opened, not completed |
| 36 | The same card added twice | Tried. Both are kept, without a question |

## Options tab

| # | Case | Result |
|---|---|---|
| 37 | Points with a decimal, `1,5` | Tried with real keys. Odd: saved as 1 point, without a message |
| 38 | Dollars with more than two decimals | Tried. `12.345` becomes $12.34 |
| 39 | `1,234` meant as a thousand | Tried. Odd: saved as $1.23 |
| 40 | `1.234,50` in German | Tried. Refused as invalid |
| 41 | Balance empty or not a number | Tried. "Invalid balance", and it cannot be saved |
| 42 | Negative balance | Tried with keys and paste. The keyboard shows a minus, and it does nothing |
| 43 | Very large balance (20 digits) | Tried. Saved |
| 44 | Change the currency when a balance is typed | Tried. The number is cut to the currency's decimals |
| 45 | Expiry before the start date, and the reverse, by calendar or typed | Tried. Not possible |
| 46 | Start and expiry on the same day | Tried. Allowed |
| 47 | Expiry date in the past | Only through a pass file |
| 48 | Back to "Never" and "Any date" after a date | Not tried |
| 49 | No groups yet; add from inside a group | Tried. The row is hidden; the group is preselected |

## Photos, leaving and the device

| # | Case | Result |
|---|---|---|
| 50 | Front photo from the gallery, with cropping | Tried. Added, and it can be removed |
| 51 | Cancel cropping | Not tried |
| 52 | Take a photo, and the permission for it | Not tried: no camera |
| 53 | Back with changes | Tried. "Leave without saving?" |
| 54 | Back when only the ID was entered | Tried. Odd: leaves without a question |
| 55 | Rotation, text | Tried. Kept |
| 56 | Rotation, photo | Tried. Kept |
| 57 | Android ends the app in the background | Tried. Name and ID are back, on the first tab |
| 58 | Same, with a photo | Not tried |
| 59 | Save tapped twice quickly | Tried. One card |
| 60 | Largest font size | Tried. All fits |
| 61 | App in another language | Tried in German. Works |
| 62 | Screen reader names | Seen. Odd: the empty front image is called "Back image" |
| 63 | No space left when saving a photo | Not tried |
