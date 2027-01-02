# Change log

## 0.9.0 (January 2, 2027)

**New**
- Spool tracking. Add your spools with their weight and price, and Lantern takes off what each print used, going by the printer's own history. It shows the cost before you print and warns you when a spool is too short. A print that's stopped early counts for the part that was done.
- Live layers. See the running print in 3D up to the layer the printer is on, with the rest shown see-through. Lantern keeps the last 12 files you sent so this works right away, and can copy others from the printer.
- Move models by hand. Drag them around the plate, turn them 15 degrees at a time, or use the arrow keys. Overlapping models turn red and can't be sliced. The front right corner, where the printer can't print, is checked too.
- Print timer. Start a print at a set time, or aim for it to finish at one. It doesn't start if the printer is busy or shows an error, something else was printed, the filament changed, or the file is gone or different.
- Two new permissions for the timer: alarms, which Android asks about, and starting after a reboot, so the timer isn't lost.

## 0.8.1 (December 31, 2026)

**New**
- Live stats while printing: head speed, height, extrusion speed and flow, with a graph of the last 3 minutes. The printer doesn't report extrusion speed or flow, so Lantern works them out from how much 1.75 mm filament was fed over the last 15 seconds. You can turn this off in Settings.

## 0.8.0 (December 30, 2026)

**New**
- Desktop and tablet layout. In a wide window the plate sits next to the settings, the menu moves to the side, and files show in columns. It works in Android's desktop mode on a monitor or TV, on tablets, and on a phone held sideways.
- Mouse and keyboard: drag to turn or move the plate, wheel to zoom, right-click a model for its menu, and shortcuts for most slicer actions. Press F1 for the list, or find it in Settings.
- Long-press a model for the same menu on a touch screen.
- Drag a model in from another window. This hasn't been tried on a real device yet.
- Files show their size and the total. Select several and delete them together. Deleting every file asks twice.
- Save a copy of a file from the printer to your phone, or to a USB drive plugged into it.

**Fixed**
- When the printer's free space can't be read, or the number it gives can't be right, Lantern now says so.
- The connection help no longer says to turn off every VPN. One that reaches your home network is fine.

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
