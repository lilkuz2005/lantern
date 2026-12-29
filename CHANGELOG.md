# Change log

## 0.7.1 (December 29, 2026)

**New**
- 248 more filament presets from ElegooSlicer's shared library, including Generic PETG, TPU and ASA, and brands such as Bambu, Polymaker, Overture, SUNLU and eSUN. They're made for any printer, so check the temperatures against your spool.
- The filament list is grouped by brand and has a search box.
- Elegoo's quality presets for 0.2, 0.6 and 0.8 mm nozzles. These haven't been tried on a real printer yet.

**Fixed**
- Prints with 3 or 4 colors and thin layers left too little room for the color-change tower, so slicing could stop with an error.

## 0.7.0 (December 29, 2026)

**New**
- Spaghetti detection (test): your phone checks the printer's camera during a print and warns you about a tangle of loose plastic. It runs on the phone, so it works in LAN Only mode. It's off until you turn it on in Settings, and needs a one-time 51 MB download. See the README for what it can and can't catch.
- Alerts for finished, paused and stopped prints now come with a camera picture.
- Lantern tells you when a new version is out. You can turn this off in Settings.
- 3MF files with several plates open as separate models, named after their plates.
- Files with loose pieces get a "Separate pieces" button.

**Fixed**
- A file whose pieces were spread out wider than the bed was treated as one model that was too big. Now each piece becomes its own model.

## 0.6.1 (December 28, 2026)

**Fixed**
- When you start a print, the color circle now follows the slot you pick. It used to keep showing the file's original color, although the print itself used the right one.

**Improved**
- With several colors, choosing a different slot shows the file's color and the color it will print in.
- Files from ElegooSlicer show a short name, such as "FONY case" instead of "ECC2_0.4_FONY case_Elegoo PLA _0.2_1h27m".
- Black prints are easier to see in the file list. Files sliced from this version on also show their shading.

## 0.6.0 (December 27, 2026)

First public release.

- Watch and control a Centauri Carbon 2 in LAN Only mode, with live camera and alerts
- Slice models on the phone with ElegooSlicer's engine
- Print in up to 4 colors: a slot for each model, for each part of a 3MF, or from a height up
- Choose how the model, supports and brim look on screen
- Plain-language explanations of 3D printing settings and words, which you can turn off
