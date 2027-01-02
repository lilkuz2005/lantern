# Lantern

An Android app for the **Elegoo Centauri Carbon 2** in LAN Only mode. Watch and control your prints, and slice models right on your phone, a tablet, or a big screen in desktop mode. No account and no cloud.

**Made for the Centauri Carbon 2 only.** Other printers, including the first Centauri Carbon, aren't supported, and there are no plans to add them.

Lantern is a personal project. It isn't made by or affiliated with Elegoo.

| Live camera and controls | Slice on your phone | Supports and brim |
|---|---|---|
| ![Printer page with the live camera during a print](docs/camera.png) | ![Sliced two-color cube with its layers](docs/preview.png) | ![Sliced hard drive caddy with supports in purple and brim in blue](docs/supports.png) |

| Size, turn and copy models | Pick colors by slot or height | Built-in help |
|---|---|---|
| ![A model lying on the plate with buttons to turn, resize and copy it](docs/model.png) | ![Setting a color change at 10 mm](docs/colors.png) | ![Explaining color changes](docs/help.png) |

**Full-screen camera,** and an alert when your print is done:

<img src="docs/fullscreen.jpg" alt="Full-screen live camera with a finished chute on the plate" width="560">

<img src="docs/alert.png" alt="Print finished notification" width="560">

### New in 0.9.0

| Watch the layers in 3D | Move models by hand |
|---|---|
| ![Two parts at layer 34 of 110, solid below and see-through above](docs/layers.png) | ![Dragging two parts around the plate](docs/move.png) |
| **Finished layers are solid and the rest is see-through.** It follows the printer, or drag the slider to look around. | **Drag parts where you want them.** Anything that overlaps turns red, and you can't slice until it's fixed. |

| Spool tracking | Print timer |
|---|---|
| ![Canvas slots with 580, 627 and 700 grams left](docs/spools.png) | ![Print timer card saying the print starts around 6:50 AM and should finish around 7:28 AM](docs/timer.png) |
| **See what's left on each spool and what prints cost.** Lantern warns you when a spool is too short. | **Pick when a print starts or finishes.** If anything changed since you set it, it won't start, and it tells you why. |

- **Spools:** tap Spools on the Canvas card and add what you have loaded. Counting starts with the next print that finishes. The weights come from the slicer, so they're close, not exact.
- **Layers:** works right away for prints sent from Lantern 0.9 or newer. For others, Lantern can copy the file from the printer first. Copying during a print hasn't been tested much.
- **Timer:** your phone starts the print, so keep it on, charged and on your Wi-Fi. Android asks you to allow alarms the first time. Only set it for times when someone is home.

### Live print stats

See how fast the head is moving, how high the print is, and how much plastic is coming out, with a graph of the last 3 minutes.

<img src="docs/stats.png" alt="Live stats during a real print: 30 mm/s head speed, 6.6 mm height, 4.9 cubic millimeters per second flow, and a graph" width="420">

Flow is worked out from the filament the printer feeds, so it can't tell if the nozzle is clogged. Turn it off with Settings > Live print stats.

### Desktop mode and tablets

Lantern fills a big screen. Connect a phone that has Android desktop mode to a monitor or TV, or use a tablet, and the plate sits next to the settings.

<img src="docs/desktop.png" alt="Wide layout with the 3D plate on the left, a right-click menu on the model, and slicer settings on the right" width="800">

| | Mouse | Touch |
|---|---|---|
| Turn the view | Left drag | One finger |
| Move the view | Right drag | Two fingers |
| Zoom | Wheel | Pinch |
| Model menu | Right click | Long press |

Press **F1** for the keyboard shortcuts, or open them from Settings. The desktop window has been tried on a Pixel 9 Pro XL connected to a TV. If something looks off on your tablet or phone, [open an issue](../../issues) with the model name and a screenshot.

### Spaghetti detection (test)

Your phone can watch the printer's camera and warn you when a print turns into a tangle of loose plastic. It works in LAN Only mode, because the checking happens on your phone.

| Watching a real print | The alert, from a test run |
|---|---|
| ![Printer page saying the last check looks fine, 0 of 100](docs/watching.png) | ![Card saying this print may have failed, with Pause print and Not a problem buttons](docs/failed.png) |

**Turn it on:** Settings > Watch for failed prints. The first time, it downloads a 51 MB detector. After that it needs no internet.

- It checks every few seconds during a print and gives each picture a score out of 100. Several high scores in a row set off the alert.
- The alert comes with a camera picture and buttons to pause the print or say it's not a problem.
- It can also pause the print by itself. That's off at first, because a wrong guess would stop a good print.
- Low, Medium and High set how easily it warns you.
- Camera pictures stay on your phone and are thrown away after each check.

**What to expect:** this is an early test. It only looks for tangles, so it won't notice a single string, a blob on the nozzle or a part that came loose cleanly. It can miss real failures, most of all with black filament, and full plates haven't been tested yet. Keep the printer's light on, and keep your phone on the same Wi-Fi.

**Please help test it.** If it warns you about a good print or misses a bad one, [open an issue](../../issues) with a camera picture, the filament color and the score it showed.

### Printed from Lantern

All three were sliced on the phone:

| Two-color cube | Waste chute | PS2 hard drive caddy |
|---|---|---|
| ![Test cube, black below and gray above](docs/cube.jpg) | ![Black waste chute](docs/chute.jpg) | ![Gray caddy holding a hard drive in a PS2](docs/caddy.jpg) |

## What it does

- Live camera, temperatures, fans, speed, pause and stop
- Live head speed, height, extrusion speed and flow while printing
- A live 3D view of the print, layer by layer
- A print timer that starts a print later, or aims for it to finish at a time you pick
- Spool tracking, with the grams and cost of each print
- Alerts with a camera picture when a print finishes, pauses or needs attention
- Spaghetti detection that runs on your phone (test)
- A notice when a new version of Lantern is out
- Files, print history, timelapses and Canvas filament slots
- A wide layout with mouse and keyboard support for desktop mode and tablets
- Slicing on the phone with ElegooSlicer's own engine and presets, from STL, OBJ, 3MF and zip files
- 289 filament presets: Elegoo's own, generic ones, and brands such as Bambu, Polymaker, Overture, SUNLU and eSUN
- Presets for 0.2, 0.4, 0.6 and 0.8 mm nozzles
- Several models on a plate that you can drag around, supports, brims, auto orient, and most of the desktop slicer's settings
- Up to 4 colors, from a slot per model, a 3MF's parts, or color changes at a height
- Plain-language help for 3D printing terms, which you can turn off

## Install

1. Download `Lantern.apk` from the [latest release](../../releases/latest) and open it on your phone.
2. Allow installs from your browser if Android asks.
3. On the printer, turn on LAN Only mode. Enter its IP address and access code in Lantern.

You need a 64-bit ARM phone or tablet with Android 10 or later, on the same network as the printer. Lantern has only been tried on a Centauri Carbon 2 Combo with a 0.4 mm nozzle and PLA. The other nozzles and filaments use ElegooSlicer's settings, so tell us how they go.

**Internet use:** printing, slicing and watching all work without it. Lantern only goes online to ask GitHub about new versions, which you can turn off in Settings, and to download the detector if you want it.

**Use it at your own risk.** Check the layers before you print, and don't leave a printer running unattended.

See the [change log](CHANGELOG.md) for what's new in each version.

## Building

Build: `gradle assembleRelease` with JDK 17+ and Android SDK 35 (set `sdk.dir` in local.properties).
Tests: `cd mock && npm install`, then `gradle testReleaseUnitTest`. `mock/mock.js` is a fake printer.
Release signing uses a private `signing.properties` and key file that are never committed. Without them you get a debug-signed build.

Protocol notes come from danielcherubini/elegoo-homeassistant (MIT), bjan/pycentauri (Apache-2.0) and
ELEGOO-3D/elegoo-link (Apache-2.0). MQTT library: Eclipse Paho (EPL-2.0 / EDL-1.0).
Reads may be repeated; everything that changes the printer goes through the "controls" functions in `PrinterClient`.
The mock runs on the real ports with `REAL=1 node mock.js` (`MODE=idle` starts without a print; `kill -USR2` finishes one).

## Slicing
`liblanternslice.so` is ElegooSlicer v1.5.3.5's engine (libslic3r) built for arm64 Android, with a small wrapper in `engine/lantern/`.
It runs in its own process (`SliceService`, `:slicer`), so a crash or running out of memory can't take the app down.
Presets in `assets/engine` are ElegooSlicer's: Elegoo's own for the Centauri Carbon 2, plus the filament library it shares between printers.
`engine/prune_profiles.py` picks them out.
Up to 4 colors work: per model, per part of a 3MF, or from a height up. STEP files, painting and cutting aren't supported.
`assets/settings.json` (every setting's name, limits, help and preset value) is generated by `engine/make_settings.py` from ElegooSlicer's
source and the engine itself. Rerun it after changing the engine or its presets.

To rebuild the library: clone ElegooSlicer at v1.5.3.5, copy its `src/libslic3r`, `deps_src` and `version.inc` into `engine/orca`, apply
`engine/orca.patch`, then run `deps.sh`, `cfg.sh` and `ninja -C b/engine lanternslice`, and strip the result into `app/src/main/jniLibs/arm64-v8a/`.
The engine leaves `Print`'s plate origin unset; the wrapper must set it or prints land in the wrong place.

## Spaghetti detector
The detector is [Obico](https://github.com/TheSpaghettiDetective/obico-server)'s failure detection model (AGPL-3.0), made four times smaller by
`detector/make.py`. It runs with ONNX Runtime (MIT). `Watch.kt` downloads it from the `watch-1` release and checks its SHA-256.
To build it into the app instead, put `watch-1.onnx` in a folder and add `-PwatchDir=/that/folder`.

## License
ElegooSlicer, OrcaSlicer, BambuStudio, PrusaSlicer and Slic3r are AGPL-3.0, so Lantern as a whole is AGPL-3.0 from version 0.3.0.
You may use it freely; anyone you give the app to must be able to get this source.

Made by lilkuz2005 with help from Claude.
