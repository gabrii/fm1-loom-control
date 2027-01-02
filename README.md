# SPOOL-8

**Mirror the FM-1's controls to your phone and an external controller.**

SPOOL-8 is made from Charles Vestal's [LOOM-8](https://github.com/charlesvestal/fm1-loom), plus a companion app for external controllers, and [a few other changes](#differences-from-upstream).

[![An FM-1, a phone with the app and an APC Key 25 MK2 side by side, playing the same drum pattern](https://img.youtube.com/vi/bbFwvlO99q8/maxresdefault.jpg)](https://youtu.be/bbFwvlO99q8)

[▶ Watch it in action on YouTube](https://youtu.be/bbFwvlO99q8)

- **Install it**, in Chrome or Edge with the FM-1 connected over USB: <https://gabrii.com/spool>. Connect, back up, install: SPOOL-8, or SPOOL-8 SD for an m-card or a USB drive, goes over any firmware but M-VAVE's Open one, with LOOM-8's sounds, its drum breaks and its wavetables. [The app](#what-the-app-does) installs it too, from a phone or a tablet, over the same cable. Samples of your own go on later, from [the samples page](https://gabrii.com/spool/samples/) (or [SPOOL-8 SD's](https://gabrii.com/spool/samples/card/)).
- **Get the app** and the firmware's files, in the releases: <https://github.com/gabrii/SPOOL-8/releases>. On an iPhone or iPad, [join the beta on TestFlight](https://testflight.apple.com/join/mPmZH6jE) ([how](clients/ios/README.md#install-it)). On Android, join the test on Google Play, which is open to everyone: first [the testers' group](https://groups.google.com/a/gabrii.com/g/spool-8-testers), then [the test](https://play.google.com/apps/testing/com.gabrii.spool8), both with the Google account of your Play Store; or install the APK. SPOOL-8 is another app there than LOOM-8 Control, as it was called until 0.47-3: uninstall that one
- **The app's source**: [`clients/`](clients/): [`shared/`](clients/shared/) (the engine, the protocol and the screens, in Kotlin), [`android/`](clients/android/) and [`ios/`](clients/ios/)
- **Protocol Specification**: [Live Control Protocol (LCP v1)](#live-control-protocol-lcp-v1) (below)
- **LOOM-8 Manual**: [gabrii.com/spool/manual](https://gabrii.com/spool/manual/), made from [`docs/MANUAL.md`](docs/MANUAL.md) (upstream: [charlesvestal/fm1-loom](https://github.com/charlesvestal/fm1-loom))

> Installing custom firmware is at your own risk. Back up your projects first: it's step 2 of the install, and [the backup page](https://gabrii.com/spool/backup/) restores them. That saves only what LOOM-8 or SPOOL-8 keeps: coming from M-VAVE's own firmware or another one, first back up the FM-1's whole memory. The app does that before a first install; on a computer there is [M-Flasher for the web](https://jvitkauskas.github.io/m-apps/flasher/web/) (beta) or the better tested [M-Flasher for computers](https://github.com/tidelands/m-flasher). [LOOM-8's installer](https://charlesvestal.github.io/fm1-loom/install/) takes you back to plain LOOM-8, or to M-VAVE's stock firmware.

## What the App Does

The same on Android, iPhone, iPad and [in a browser](https://gabrii.com/spool/app/):

- **Your FM-1 on a bigger screen, to touch**: its tracks, knobs, lists and pages, and an APC Key 25 MK2 to play them with. [All of it](#live-control-protocol--companion-app) works over USB or Bluetooth, and follows what you do on the FM-1.
- **Installs and updates SPOOL-8**: press `FIRMWARE` at the top of the app's Devices page, with the FM-1 on a USB cable. An arrow at the top of the app says when there is a newer one. It saves your projects, presets and samples first, and an update keeps them on the FM-1. Before a first install it also saves the FM-1's whole memory, with the firmware it has now; [M-Flasher for the web](https://jvitkauskas.github.io/m-apps/flasher/web/) can put that back.
- **Projects**: the FM-1's beside those kept in the app, each with its tempo, its scenes and the samples it plays. Copy one to the app, move it there to free its place, or put one on the FM-1, over USB or Bluetooth. What you replace is saved first. Share a project as a `.loom8` file, or add one you were sent: [the backup page](https://gabrii.com/spool/backup/) reads and makes the same files.
- **Backups**: all your projects, presets, kits and samples in one go, over USB or Bluetooth. Putting them back needs the USB cable, and a press of `SEL` on the FM-1. They are kept in the app: download the ones you want to keep without it. SPOOL-8 SD's samples are files on its card, so they aren't in them.
- **Themes**: a library of color themes, and an editor that shows the FM-1's pages in the colors as you change them. Any of them can take the place of one of the FM-1's three, which is saved first. Share one as a line of text. The app follows the FM-1's theme, or keeps one of its own.
- **In the background**: on Android it goes on behind other apps and with the screen off, and a notification says so. An iPhone or iPad puts it to sleep, so stay in the app until an install or a copy is done. In a browser it goes on as long as its page is open; keep that in view while it installs.

## Supported Devices

| | Device | Connects by |
| --- | --- | --- |
| **Synths** | [M-VAVE FM-1](https://www.m-vave.com/product.html?id=fm-1), on its own, with an [m-card](https://github.com/jvitkauskas/m-card) or with a USB drive | Bluetooth or USB |
| **Bridge** | Android phones and tablets, iPhone and iPad, Chrome or Edge on a computer | Bluetooth or USB (USB-C on an iPhone or iPad) |
| **Controllers** | [Akai APC Key 25 MK2](https://www.akaipro.com/apc-key-25-mk2/) | USB |

**Want support for another device?** [Open an issue](https://github.com/gabrii/SPOOL-8/issues/new?title=Support%20for%20another%20device%3A%20) to gather interest, or reach out on [LinkedIn](https://www.linkedin.com/in/gabriel-gavilan/) to find a way for me to support and test on your desired device.

## Live Control Protocol & Companion App
- **Full-feature firmware + LCP v1 (`app/controller.h`, `app/controller.c`)**: bidirectional track, pattern, scene, track/drum step sequencer, parameter, transport, live-meter, playhead, record-settings hold, and hardware key-LED sync over both USB MIDI and BLE MIDI — with all upstream features (14 engines, Bluetooth MIDI/audio, 10-channel USB audio, dual-core rendering) kept intact.
- **Companion app (`clients/`)**, for Android, iPhone, iPad and the browser: live dashboard matching the FM-1's layout and its colors (those of the theme it shows, also of one that was written over one of its three), solo and mute on every track, the button, page, preset and engine in the header each tapped to change it, full Akai APC Key 25 MK2 pad/LED/knob/keyboard bridge (Scenes, copying patterns, bars & scenes by hold + tap (also to another track), 2s delete guards, 16-step Track & Drum sequencers with a row of bars, step-length tails & held-step knobs, undo, the FM-1's SEL lists as touch menus, hold-Record settings, Shift tap view cycling, and live meters), an interactive animated Visual Guide, and automatic USB/BLE transport switching.
- **On an iPad or a tablet** there is room for more, on its side and upright: the APC's 40 pads and its buttons to play on, lit as on the APC and named by what they do, so that none has to be plugged in (its keys are the only thing missing); knobs to drag; and `HOME`, `SEL`, `UNDO` and `FULL VEL` with a button each. The pads can be hidden, for larger knobs.

  ![The app on an iPad: tracks with solo and mute, the FM-1's knobs, and the APC's pads with a drum pattern playing](docs/img/app-ipad.png)
- **The FM-1's screen in the app**: the page the FM-1 shows is in the app too, from the first connection on, sharp at any size and in its small type, over the page's own four knobs, which can be tapped as ever. The button with a small screen on it, at the top right, puts the upper knobs in its place, and the app remembers that. Beside it is a tab for each page of the button it is on, and over them `SEL`, which opens the page's menu; a swipe to the left or right turns to the next page or the one before. The header stays the app's (what the FM-1 says for a moment, such as `MUTED T1`, takes its place meanwhile), and `SEL`'s lists open in the app's own. For another release than the app's own, the app gets that one's pages from the site, once ([how it works](#the-screen-mirror)). Where there is no screen to show, its place says why and has a button for what helps: connect, update the FM-1 or the app, try again.

  ![The app on a phone with the FM-1's screen in it: the Steps page of a kit, playing](docs/img/app-mirror.png)
- **Themes** of your own: the app has a library of them, with the FM-1's three and samfleury's pounamu to start from, and an editor that shows one of the FM-1's pages in the colors as they change, on the FM-1's screen too if it is connected. Each can take the place of one of the FM-1's three, which the app saves first. To share one, send its line of text (or a `.thm` file). The app itself can follow the FM-1's theme or keep another.
- **In a browser** (Chrome or Edge, on a computer: phones and tablets have the app) it is the same app with nothing to install, at <https://gabrii.com/spool/app/>: the FM-1 and the APC over USB, or the FM-1 over Bluetooth, which the browser asks about once. `Space` plays, `R` records, `1`–`8` pick a track, the arrows are the APC's, `Shift` is its Shift and the mouse wheel turns a knob (keyboards work with an iPad and a tablet too). It keeps the APC going behind other windows, and opens without a network once it was there. ([What works where](clients/web/README.md))

  ![The same app in a browser's window, with a groove playing](docs/img/app-browser.png)

## Differences From Upstream

In step with upstream **v0.48** and the two commits after it ([`ceddf7d`](https://github.com/charlesvestal/fm1-loom/commit/ceddf7d4)), all of it included; `base/` with [fm1-base `2598136`](https://github.com/charlesvestal/fm1-base/commit/2598136c). The fork stays as close to upstream as it can, and this section lists everything that still differs. The presets, kits, fonts and project format are upstream's, unchanged. The sound engine (`app/dsp/`) sounds as upstream's does, to the bit; beside that it has the chords' part in Tartan and in FOLLOWS COND, a function that gives the screen mirror a track's locks, and a development build's effects memory (`efx.h`).

### Firmware UX Enhancements (Non-LCP)
Personal tweaks, there with or without a controller, and not meant for upstream unless a line says so:

- **Switch-style list-knob indicators (`app/pages.c`, mirrored in Android `KnobValueBar`)**: Discrete choice/list knobs render as a pill sliding inside a same-sized `6 px` rounded track with a `1.5 px` sub-pixel feathered outline (`K_LINE` border, `col_mix(K_LINE, K_PANEL, 8u)` inset, transparent `K_PANEL` interior) — proportional with shared end-circle overlap for `<= 5` options (so 2-option toggles look like hardware switches) and a minimum `2:1` pill (`12 × 6 px`) for `> 5` options. *([Proposed upstream](https://github.com/charlesvestal/fm1-loom/pull/109) and closed; upstream has its own design, a pill for each option or a thumb on a thin line: stays a difference of this fork.)*
- **SPOOL-8's start screen (`app/app.c`)**: the name, upstream's eight threads wound into one, and the version under them. Until 0.47-3 it was upstream's, with `CONTROL <version>` under the threads.
- **SPOOL-8 over USB (`app/fm1.toml`, `tools/card_conf.py`)**: the computer shows `SPOOL-8 FM-1`, or `SPOOL-8 SD FM-1`. What the FM-1 answers a program stays `LOOM-8 <version>` (the `HELLO` of fm1-base's screen reader, `SB_INFO` in `app/samples.c`), as upstream's pages find it by that; and its packages keep upstream's identity, so that either firmware installs over the other and takes its backups.
- **Playing notes on the keys (`app/ui.c`)**: Upstream LOOM-8 lights the notes the selected track plays only on Players; here the keys light them on EDIT, ENV, FX and LFO too, with no key held. Not for kits, nor on Throws, Weave, Mix, the steps or Arrange. *(Proposed upstream and declined: stays a difference of this fork.)*
- **Conductor-snap key LEDs (`app/ui.c`)**: Lights sounding/Conductor-snapped pitches full and pressed keys dim via `play_m` across all melodic pages (not just Players), including Steps while freeplay or external keys are held. *(Proposed upstream and closed, as the lights stay with Players there: stays a difference of this fork.)*
- **A kit's keys while it plays (`app/ui.c`)**: on Steps and EDIT each black key lights as its sound plays, the one chosen like the others; it is lit steadily only when stopped. Upstream it stays lit and goes dark for its own hits. The white keys show its steps either way.
- **Few values, more turning (`app/ui.c`)**: a knob with ten values or fewer, names or numbers, takes two clicks of the FM-1's encoder for each (not in `SEL` lists, nor with `HOME` or `SEL` held).
- **A step's `LENGTH` (`app/ui.c`, `app/pages.c`)**: the knob goes in quarter steps up to 2, then in whole steps, a value a click however fast it turns; holding a step and tapping the next one a second time makes it 1 step long again (WEAVE too).
- **A bar for `CHANCE` and the arpeggiator's `RATE` (`app/pages.c`)**: names, but more or less of something, so they fill up as amounts do.
- **A kit's `FIRST NOTE` below C2 (`app/ui.c`, `app/project.c`)**: goes down to C-1 as its range says and stays in the project; upstream it jumps to a note past the last one (`G12 (163)`). *(A bug fix, not proposed upstream yet.)*
- **Undo of a paste or a clear (`app/ui.c`)**: pasting a pattern, a bar or a scene, or clearing a scene, is always an undo step of its own; upstream it joins an edit made there less than a second before. Undoing a scene's paste or clear also brings back the MOD pattern it had, and all of the scene if it is the one playing.
- **Chords on the first 8 keys (`app/seq/padsets.h`, `app/pages.c`, `app/ui.c`)**: a Chords page under `ARP`, for each instrument and for COND, with 24 sets of eight chords that go together, from [A22](https://github.com/abektes/a22) by abektes. With it come steps of up to eight notes, `chord` in FOLLOWS COND and `notes` in Tartan's CHORD. An instrument with a set stops following COND, a set on COND makes the scene's scale major or minor to match, and a Tartan track that follows in `chord` plays COND's chord whatever its CHORD. *(Suggested upstream, and left out there.)*
- **Grid (`app/pages.c`, `app/ui.c`)**: SEQ's fourth page shows a kit's whole pattern, a row for each sound, or a melody as a piano roll, and is edited as Steps is. Made by Kieran Clancy for LOOM-8; here it takes less flash and shows steps of up to eight notes. *(Not in upstream yet.)*

### Wording
- **On the FM-1**: every name, message and hint is upstream's (`app/words.tsv` has one line more), but for these: the start screen has this fork's name, and the SD card's `IDENT.TXT` its name and links; a step's `LENGTH` can be `1 step`, which upstream has no way to set by tapping; and the chords have words of their own.
- **In the app**: knobs, values, presets and `SEL` lists are sent by the FM-1, so they are its own words. Pages, tracks, engines and drums are named in the app, the same as on the FM-1 (`test_app_names` in `tests/host/controller_test.py` checks it). What differs:
  - Preset names are lowercase in the track list, and only there.
  - A special track's full name is next to its tag: `Conductor`, `Throws`, `Weave`, `Modulation`.
  - Views that only the app has are called `Patterns`, `Drum Seq` and `Drum: Kick`; a held step's knobs `Step Edit`, and those of a held `REC` `Record Settings`. Its messages, settings and Visual Guide are its own too.
  - The Random player's third page is titled `Hold`, as the arpeggiator's is; the FM-1 calls it `Octaves`.
- **In [the manual](docs/MANUAL.md)**: a few places, for the step's `LENGTH` (its knob, and tapping the next step twice), the playing notes on the keys, the chords, and Grid. The other tweaks are described only here.

### Code That Changes Nothing by Itself
Silent until a controller says hello. Most of it is `app/controller.c` and `app/controller.h`; upstream's files have only what those need:

| File | What |
| --- | --- |
| `app/app.c`, `app/project.c` | The start screen, the controller's code included, its SysEx read, and word of a project opened |
| `app/app.h`, `app/plat_loom.c` | The volume a controller sets (`app_gain`), on top of the `MASTER` knob; an object read where it lies in the flash (`loom_store_at`) |
| `app/engine.c`, `app/engine.h`, `app/midicc.c` | SysEx over Bluetooth, the kits' hits, and notes played from a controller |
| `app/pages.c` | A few knobs' values as lists of names, so the app can offer them; `REC` held from a controller; the three themes as slots that an app can write over, kept behind the buttons' calibration (`OBJ_PANEL`) |
| `app/ui.c` | Functions split so that the controller can call their parts for any track or scene: encoders, presets, kits, paste, pattern length |
| `app/host.c` | Simulator commands for the tests: `blesx`, `knobfeel`, `panelput` |
| `app/projio.c`, `app/samples.c`, `app/lproj.c` | One project listed, read or replaced over SysEx, for the app's Projects screen ([docs/PROJECT-TRANSFER.md](docs/PROJECT-TRANSFER.md)). *(To be proposed upstream.)* |
| `tools/size_fns.py` | `app/controller.c` among the files built small |
| `base/` | [gabrii/fm1-base](https://github.com/gabrii/fm1-base): `FM1B_AUTO_RESTORE`, three lines for unattended tests, never in a release, a name of the app's own for the screen reader's `HELLO` (`ANN_NAME`), the app's SysEx over Bluetooth (`ble_sysex`, `APP_BLE_SYSEX_LEFT`), several saved objects replaced all or none (`plat_stage_*`), and two fixes: a saved object taken away loses its oldest copy first, and calibrating the buttons leaves what is kept behind the calibration |

### Around the Firmware
- **Links**: `app/fm1.toml`, `firmware.json` and `.gitmodules` point to this fork's site and repositories.
- **Releases for the app**: `releases/` on the site has each release's packages, sounds and pages for the mirror, and a list of them with each file's checksum (`tools/release_list.py`). The app checks every file against that list, and gets nothing from anywhere else. **The list isn't signed yet**, as there is no key: the app takes the one that <https://gabrii.com> gives it over HTTPS, and trusts the site as the site's own installer does. Whoever could change the site could offer a firmware of their own that way. Once there is a key (`tools/release_key.py`), every list is signed with it, and an app that has its public half takes no other. An app from before it goes on without, until it's updated.
- **Site**: a page of its own (`tools/installer_page/`) in place of upstream's, which connects, backs up and installs over any firmware but M-VAVE's Open one, with upstream's own steps for the sounds (`app/web/install_app.js`, `install_card.js`), and upstream's samples and backup pages under the same header. The manual (`docs/MANUAL.md`) and what's new (the releases' notes) are pages of their own there; presets, export, m-bootloader and M-VAVE's firmware are on upstream's site. A tab at the side of every page reports an issue: it asks for the synth, the device and the firmware's version, and opens GitHub with them filled in (`report.html`). Another, [Features](https://gabrii.com/spool/features/), says what this fork adds (`features.html`); there and on the first page, some of the FM-1's screens play as the app draws them (`screens.js`, recorded by `make_screens.mjs`), and the chord sets can be played on the FM-1's keys (`chords.js`, from the firmware's own table).
- **Tests**: the fork's own (`tests/fork_tests.sh`, `controller_test.py`, `controller_ble_test.c`, `projects_fork_test.py`, `installer_page_test.mjs`, `campaign_test.sh`, `app_core_test.c`, `app_backup.sh`, `release_list_test.py`, and the scenarios `gridwide`, `kitfirstnote`, `kitleds`, `playkeys`, `snapleds`, `themelive`). Changed: `run_tests.sh` (runs them), `multistep.xy` (the steps of `LENGTH`), `seq_same.c` and `seq_same.sh` (without the chord sets and their bigger chords, which upstream's sequencer doesn't have), `tests/card/run.sh` (the `IDENT.TXT`, and files copied by name), `lane_loops_test.py` (reads the controller too) and `drumline_test.c` (860 instructions a sample allowed, not 800: a newer compiler).
- **Tools and notes**: `clients/`, `tools/perf/`, `tools/campaign/` (builds, tests and the FM-1 shared by several agents), `tools/touchosc/`, the installer, screenshot and size scripts in `tools/`, `.agents/`, `.claude/`, a few lines in `.gitignore`, `SPOOL-8-Specification-v0.1.md` and in `docs/superpowers/` the handoffs of the flash and the CPU work (`2026-12-26-flash-size-handoff.md`, `2027-01-01-cpu-handoff.md`, `2026-12-31-flash-ideas.md`).

---

## Live Control Protocol (LCP v1)

Wire protocol implemented by SPOOL-8's firmware (`app/controller.h`, `app/controller.c`).

### Transport & Framing

- **SysEx framing:** `F0 7D 4C 50 01 <msg> [<payload...>] F7`
  - `7D` = non-commercial/educational manufacturer ID
  - `4C 50` = `"LP"` (unified across both **USB Cable MIDI** and **Bluetooth LE MIDI**; avoids colliding with `fm1-base`'s USB `remote_frame()` `"LC"` `7D 4C 43` and LOOM-8 sample/perf SysEx `"FL"` `7D 46 4C`)
  - `01` = protocol version 1
  - Every payload byte is strictly 7-bit (`0x00..0x7F`). Multi-byte unsigned integers are 14-bit little-endian (`lo = v & 0x7F`, `hi = (v >> 7) & 0x7F`); signed 7-bit deltas use 2's complement (`0x01..0x3F` = `+1..+63`, `0x40..0x7F` = `-64..-1`).
  - Length-prefixed ASCII strings: `<len> <c0> ... <c_{len-1}>` (7-bit printable ASCII).
- **Transports:** Identical framing over **Bluetooth LE MIDI** (RX via `ble_midi_dec` -> `CIN 4..7` -> `ctl_midi_pkt`, TX via `plat_ble_stream` lock-free ring prioritizing musical MIDI between frames) and **USB MIDI** (RX via `app_sysex`, TX via `plat_sysex_send`).
- **Beside projects over SysEx:** single projects are listed, read and replaced over the same two links with messages of their own, `F0 7D 46 4C 2A ...` ([docs/PROJECT-TRANSFER.md](docs/PROJECT-TRANSFER.md), `app/projio.c`). Over Bluetooth, `fm1-base`'s `ble_sysex.h` puts those frames together, one at a time; LCP's stay with the MIDI input as above (`APP_BLE_SYSEX_LEFT` in `app/app.h`), because several short ones may come at once. LCP builds its messages in a buffer of its own, so an answer with a part of a project waits or goes out undisturbed, and LCP's own go between two answers.
- **Opt-in activation & USB robustness:** Completely silent (zero unsolicited SysEx, zero meter traffic) until a controller sends `HELLO`. Automatically deactivates on `BYE`, BLE disconnect, USB cable pull / bus suspend (`!plat_usb_alive()`), USB bus reset (`plat_usb_session()`), or after **600 ms** if the USB host stops draining `sx_out_q` (`plat_sysex_queued() > 0` stalled). Sending `HELLO` on BLE immediately drops a dead/backpressured `TO_USB` port so failover never starves BLE; sending `HELLO` on USB while `sx_out_q` is still full defers `HELLO_REPLY` until room opens so it is never dropped and always precedes `STATE_BOUNDARY(BEGIN)`. Ordinary MIDI and project storage formats stay 100% compatible with upstream LOOM-8.

### Capabilities (`caps`, 14-bit mask)

| Bit | Name | Meaning |
| --- | --- | --- |
| 0 | `CAP_STATE` | Live authoritative state delta notifications |
| 1 | `CAP_METERS` | 8-track real post-fader audio meter stream |
| 2 | `CAP_DRUM_HITS` | Remote kit drum-hit bitmasks |
| 3 | `CAP_AUTO_SNAP` | `HELLO` automatically streams a full initial snapshot |
| 4 | `CAP_PATSONG` | Pattern & aux pattern state + `PATTERN_SELECT` / `PATTERN_CLONE` |
| 5 | `CAP_SHIFT_PRM` | *(Retired legacy bit — Row 1 is always FM-1 Top 4 encoders)* |
| 7 | `CAP_MENU` | The open `SEL` list is mirrored (`MENU` / `MENU_ROW`), only sent when asked for in `HELLO` |
| 8 | `CAP_MIRROR` | The values that the screen is drawn from can be watched (`WATCH` / `CHUNK`), see [the screen mirror](#the-screen-mirror) |
| 9 | `CAP_VERSION` | `VERSION` is answered. Only the reply to a `HELLO` that has this bit has it, so an older app gets the reply it always got |
| 10 | `CAP_THEME` | The theme slots can be written over (`THEME`). Only the reply to a `HELLO` that has this bit has it, so an older app gets the reply it always got |

### Controller → Firmware Commands (`0x01..0x3F`)

| Msg | Name | Payload | Semantics |
| --- | --- | --- | --- |
| `0x01` | `HELLO` | `req, caps_lo, caps_hi, meter_ms` | Activate session on receiving port (`meter_ms`: `0` = 67 ms / ~15 Hz, else `30..127` ms). Replies with `HELLO_REPLY`, then streams snapshot if `CAP_AUTO_SNAP` is set. |
| `0x02` | `GET_STATE` | `req, sections` | Stream snapshot (`sections` bitmask, `0x7F` = all: bit0 tracks/sel, bit1 scenes, bit2 transport, bit3 mutes, bit4 pat/song, bit5 params). |
| `0x03` | `SELECT_TRACK` | `req, trk` | Select track (`0..7` instruments, `8..13` aux: `8`=`COND`, `9`=`THROW`, `10`=`FX 1`, `11`=`FX 2`, `12`=`WEAVE`, `13`=`MOD`). Calls `track_select()`, moves aux selections onto an active page (`P_ENGINE` / `P_MOD`) when needed, and updates `eng_midi_trk`. |
| `0x04` | `PRESET_STEP` | `req, trk, dir[, snd]` | Step synth preset or drum kit by signed 7-bit `dir` (`trk=0x7F` = active instrument). Optional `snd` (`0..10`) on a drum track replaces only that drum key's sound with its counterpart from the next/previous factory or user kit. |
| `0x07` | `PARAM_DELTA` | `req, trk, pid, delta` | Relative signed 7-bit edit on logical `pid` (`0..7`, `trk=0x7F` = active). `0..3` drive Master / Select / Presets / Algorithm; `4..7` mirror FM-1's current screen knobs via `knob_do()`, recording automation if live-recording. |
| `0x08` | `PARAM_SET` | `req, trk, pid, val_lo, val_hi` | Set logical `pid` (`0..9`, `trk=0x7F` = active) to its `val`-th value, `0..hi` of its `PARAM_DESC`: a level, or the n-th page (`1`), preset, scene, effect.. (`2`), track (`3`), name of a list, engine (`8`, no knob: its first sound is loaded, as on the FM-1; `ERR_RANGE` on an aux track), or the track's preset or kit (`9`, no knob either). `ERR_RANGE` past `hi`, `ERR_UNSUP` when the knob does nothing on this page, `ERR_STATE` when the FM-1 refuses it (an effect without memory left). |
| `0x09` | `SCENE_SELECT` | `req, scene, flags` | Select/cue scene `0..31`. `flags` bit0=allow create on empty (default `0`: refuses empty with `ERR_EMPTY`), bit1=immediate `SCENE_NOW`. |
| `0x0A` | `SCENE_CREATE` | `req, scene, flags` | Explicitly create copy of current scene in unused slot `0..31` using native `scene_go()`. Refuses already-used slot with `ERR_STATE`. |
| `0x0B` | `SCENE_PAGE` | `req, page` | Set browse page `0` (S1–S16), `1` (S17–S32), or `0x7F` (toggle). |
| `0x0C` | `TRANSPORT_SET` | `req, mode` | `0` stop, `1` play from top (with record armed: live recording, after the count-in), `2` continue, `4` toggle play/stop (`3` returns `ERR_UNSUP`). Works with internal and external clock. |
| `0x0D` | `RECORD_SET` | `req, mode` | `0` off, `1` live latched (starts playback with count-in if stopped), `2` arm step record (stopped only), `3` toggle. |
| `0x0E` | `PANIC` | `req` | Native `engine_panic()` (chokes voices & sends note-offs; does not erase patterns). |
| `0x0F` | `TEMPO_SET` | `req, bpm_lo, bpm_hi` | Set project tempo in tenths of BPM (`400..3000`). |
| `0x10` | `MUTE_SET` | `req, kind, trk, sub, val` | `kind`: `0` track note mute (`trk` `0..9` or `13`=`MOD` → bit 10; `val`: 0/1/2=toggle), `1` Mix audio mute (`0` on, `1` mute, `2` wet, `3` toggle), `2` Mix solo (`sub=0` exclusive, `sub=1` additive multi-track toggle), `3` kit sound note mute (`sub` 0..10), `4` kit sound audio mute (`sub` 0..10). |
| `0x11` | `PATTERN_SELECT` | `req, trk, pat` | Pick/cue track pattern `0..7` or `0x7F` (`"-"` / `PAT_NONE`, no pattern in active scene) for `trk` in `0..9, 12 (WEAVE), 13 (MOD), or 0x7F`; jumps FM-1 to `P_STEPS`/`P_MOD` unless already on `P_ARRANGE` or a steps page. |
| `0x13` | `BYE` | `req` | Cleanly deactivate session on receiving port. |
| `0x14` | `DRUM_STEPS_GET` | `req, trk, sound, page` | Read 16-step active mask + pattern length for kit track `trk`, drum `sound` (`0..10`, or `0x7F` = all 11 sounds packed in one frame + enables live-change push), 16-step `page` (`0..15`). Returns `len=0` and zero masks when `trk` is set to `"-"` (`PAT_NONE`). |
| `0x15` | `DRUM_STEP_TOGGLE` | `req, trk, sound, step_lo, step_hi` | Toggle drum `sound` (`0..10`) on `step` (`0..255`) with native undo + dirty marking; replies with `ACK` + refreshed `DRUM_STEPS` (or `ERR_STATE` when `trk` is set to `"-"`). |
| `0x16` | `SCENE_CLEAR` | `req, scene` | Undoable native clear/delete of scene `0..31` (`act_clear_scene()`). |
| `0x17` | `PATTERN_CLEAR` | `req, trk, pat` | Undoable clear of all notes and lock/motion/weave/MOD lanes in `(trk, pat)` for `trk` in `0..9, 12, 13, or 0x7F`. |
| `0x18` | `UI_NAV` | `req, op` | Remote FM-1 page navigation & hold overlays (`0`=`B_SEL`, `1`=next view/list/held-step page, `2`=prev view/list, `3`=`B_HOME`, `4`=`B_GLO`, `5`=`B_ARP`, `6`=`B_EDIT`, `7`=`B_SEQ`/`P_MOD` without toggling freeplay, `8`=REC-settings hold ON, `9`=REC-settings hold OFF, `10`=move held step left, `11`=move held step right, `12`=next engine, `13`=prev engine, `14`=`[GLO] Mix`, `15`=`[FX] Sends`, `16`=`B_ENV`, `17`=`B_LFO`, `18`=undo, `ERR_EMPTY` when nothing is left, `19`=`B_FX`). |
| `0x19` | `PATTERN_CLONE` | `req, trk, src, dst[, flags]` | Undoable clone of `src` pattern (`0..7`) into `dst` (`0..7`) on `trk` (`0..9, 12, 13, or 0x7F`), copying steps, locks, weave steps, or MOD lanes and loop length. `flags`: bit 0 = switch/cue `dst` (default `1`, also exits `"-"`), bit 1 = allow overwrite if `dst` is non-empty (default `0`, else `ERR_STATE`). Returns `ERR_EMPTY` if `src` is empty. |
| `0x1A` | `TRACK_STEPS_GET` | `req, trk, page` | Read & subscribe to the 16-step window (`page` `0..15`, or `0x7F` = current `ui.bar`) for track `trk` (`0..9` = T1–T8/`COND`/`THROW`, `12`=`WEAVE`, `13`=`MOD`, or `0x7F` = active), syncing FM-1's `ui.bar` when on a steps page. Pass `page = 0x7E` to stop watching and clear any remote step holds. |
| `0x1B` | `STEP_PAD` | `req, trk, page, step, down` | Mirror FM-1's step pad press (`down=1`) / release (`down=0`) on `step` (`0..15`) of `page` (`0..15` or `0x7F`) for `0..9, 12 (WEAVE), 13 (MOD)`: short tap toggles step (or WEAVE/MOD step value), hold mirrors FM-1's held-step knobs onto K5–K8 without toggling, and hold step A + tap later step B sets step A's length to B (T1–T8, COND, THROW, WEAVE; B held 700 ms or longer only selects both, WEAVE aside). While the FM-1's step menu is open its steps stay chosen, let go or not. Immediately emits refreshed `TRACK_STEPS`. |
| `0x1C` | `BRAIN_KEY` | `req, note, on` | Native Conductor (`AUX_BRAIN`) keyboard press (`on=1`) / release (`on=0`) for MIDI `note` (`1..127`): sets live chord/degree, auditions through Conductor's `hear` (`brain_link`) track, records into `COND` (live or step-record), stores `ui.rem` for step writing, auto-scrolls FM-1 octave, and lights held keys on FM-1's keyboard LEDs. Released cleanly on panic or disconnect. |
| `0x1D` | `CLIP_PASTE` | `req, kind, src_trk, src_pat, src_idx, dst_trk, dst_pat, dst_idx, flags` | Undoable copy of a pattern (`kind=0`), a 16-step bar (`1`) or a scene (`2`) through the FM-1's own clipboard code, across tracks and patterns. A bar put past the end makes the pattern longer. `flags`: bit 0 = go to the target, bit 1 = replace a filled target (else `ERR_STATE`). `ERR_EMPTY` = nothing in the source, `ERR_KIND` = this doesn't fit there (e.g. kit to synth), `ERR_PART` = pasted, but some locks were left out (no lane free, or between a synth and COND: there a lock's number is another parameter). |
| `0x1E` | `PATTERN_LEN` | `req, trk, len_lo, len_hi` | Undoable length in steps (up to 256, `WEAVE` 64) of `trk`'s current pattern. |
| `0x1F` | `MENU_ROW` | `req, gen, row, delta[, opt[, val_lo, val_hi]]` | Act on `row` of the open `SEL` list `gen` (`ERR_STATE` when another list is open by now): `delta` `0` = `SEL` on it, else turn its value by the signed 7-bit `delta`. With `delta` `0`, `opt` `0x7F` asks what its value can be (`MENU_OPTS`), any other `opt` turns it to that one of its names (type bit 5), and `opt` `0` with `val` to that place of its amount (type bit 6); `ERR_RANGE` otherwise. `row` `0x40 + pid` asks the same about a knob, with or without a list open (any `gen`), `0x48` about the track's engine and `0x49` about its preset or kit, on any page (`ERR_RANGE` for an aux or a MIDI track); all are set with `PARAM_SET`. |
| `0x20` | `WATCH` | `req, slot[, up to 3 x (count, chunk_lo, chunk_hi)]` | The mirror's 96 slots from `slot` on watch these chunks, each `count` in a row (a chunk past the last: that slot watches nothing). Each is sent now and whenever it changes (`CHUNK`). With `slot` alone, answered with `MIRROR_INFO`: `0` ends the mirror, `1` starts it with nothing watched, `2` to `9` only ask for its clock and sums |
| `0x21` | `VERSION` | `req` | What the FM-1 runs, answered with `VERSION` (`0x59`) on the port that asked, in a session or not. A SPOOL-8 from before it answers `ACK` with `ERR_UNSUP`; LOOM-8 says nothing. |
| `0x22` | `THEME` | `req, op[, up to 3 x (lo7, mid7, hi2)]` | `op` `0..23`: that word of the theme on screen, and those after it, drawn at once and kept nowhere: the changes are over when another theme is picked, on `BYE`, or when the link goes. `0x40 + slot` (`0..2`): the theme on screen is that slot's from now on, over restarts and updates. `0x50`: the changes dropped. `0x60 + slot`: answered with `THEME` (`0x5A`), then the `ACK`. `ERR_RANGE`: no such slot, a share over 16, or a letter that is none of `' '..'~'` (none of the message's words is taken); `ERR_EMPTY`: a theme to keep without a name; `ERR_STATE`: words without a session, or the flash did not take it (the slot is as it was) |

### Firmware → Controller Replies & Notifications (`0x40..0x7F`)

| Msg | Name | Payload |
| --- | --- | --- |
| `0x40` | `HELLO_REPLY` | `req, ver, fw_maj, fw_min, caps_lo, caps_hi, ntrk(8), nscene(32), kit_note0, proj_gen, proj_slot, rev` (`kit_note0` = active/primary kit's `kit_note0()`, default `36`) |
| `0x41` | `ACK` | `req, cmd, status, rev` (`status`: `0` OK, `1` RANGE, `2` UNSUP, `3` STATE, `4` EMPTY, `5` FORMAT, `6` KIND, `7` PART) |
| `0x42` | `STATE_BOUNDARY` | `kind(0=BEGIN,1=END), req, proj_gen, proj_slot, rev` |
| `0x43` | `TRACK_SELECTED` | `rev, ui_trk(0..13), inst_trk(0..7), dsound(0..10), r2_page(0..43)` (stable wire page IDs: `0..3` Arrange/Song/Steps/Feel, `4..37` Engine..Lanes, `38` Euclid, `39` Record Settings hold, `40` Held Step Edit, `41` Effects/`P_NOFX`, `42` Chords, `43` Grid) |
| `0x44` | `TRACK_INFO` | `rev, trk, ch(0..15), midi_out, eng, kit_slot(0..3|0x7F), r7, g7, b7, pkind, pid_lo, pid_hi, name_str[, kit0]` (optional trailing `kit0` = `kit_note0` `0..127` on drum kits, `0x7F` otherwise) |
| `0x45` | `PARAM_DESC` | `rev, trk, pid, pflags, lo_lo, lo_hi, hi_lo, hi_hi, val_lo, val_hi, name_str, txt_str` (`pflags`: bit0 `AVAIL`, bit1 `REL_ONLY`, bit2 `BIPOLAR`, bit3 `LIVE`, bit4 `PAGES`: its values are the pages `SELECT` turns, bit5 `LIST`, bit6 `GLOBAL`; `val=0x3FFF`: none of its values, e.g. a kit changed by hand) |
| `0x46` | `PARAM_STATE` | `rev, trk, pid, pflags, val_lo, val_hi, live_lo, live_hi, txt_str` (`live=0x3FFF` when no lock/modulation active) |
| `0x47` | `SCENE_MASK` | `rev, m0, m1, m2, m3, m4` (32-bit existence mask in 5 × 7-bit groups, LSB first) |
| `0x48` | `SCENE_STATE` | `rev, active(0..31), cued(0..31|0x7F), policy(0=bar,1=T1_end,2=2_bars,3=4_bars), page(0|1), theme_ix(0..2), battery(0=not read yet,1..4=its 0..3 bars,5=powered over USB)` |
| `0x49` | `TRANSPORT_STATE` | `rev, play(0=stop,1=play,2=wait_clk), rec(0=off,1=step,2=countin/wait,3=live,4=latched), rmode(0..3), cin, clk, song_on, bpm_lo, bpm_hi` |
| `0x4A` | `MUTE_STATE` | `rev, note_lo, note_hi, solo_lo, solo_hi, mix0, mix1, mix2, km_lo, km_hi, kx_lo, kx_hi` (`note` bits 0..7=T1–T8, 8=`COND`, 9=`THROW`, 10=`MOD`) |
| `0x4B` | `TRACK_METERS` | `seq7, p0..p7` (`0` = silent `<= -48 dB`, `1..127` = logarithmic `-48..+6 dB`, delta-only) |
| `0x4C` | `DRUM_HITS` | `trk, mask_lo, mask_hi` (11-bit drum sound trigger bitmask) |
| `0x4E` | `PATTERN_STATE` | `rev, pat[0..7], cued[0..7], used[0..9]` (`pat[t] = 0..7` or `0x7F` for `"-"` `PAT_NONE`; `cued[t] = 0..7` or `0x7F`; `used[0..9]` = 64-bit pattern-used mask packed 7 bits/byte) |
| `0x50` | `DRUM_STEPS` | `rev, trk, sound(0..10|0x7F), page(0..15), len_lo, len_hi, mask...` (3 bytes for single sound, or `11 × 3 = 33` bytes when `sound=0x7F`) |
| `0x51` | `PLAYHEAD` | `trk, step_lo, step_hi` (active track playhead when watching `TRACK_STEPS` — including `WEAVE` and `MOD` — else kit playhead; `0x7F, 0x7F` when stopped or track is set to `"-"`) |
| `0x52` | `TRACK_STEPS` | `rev, trk, page(0..15), len_lo, len_hi, step_m[0..2], tail_m[0..2], held_m[0..2]` (16-bit active onset mask, sustained-length tail mask, and held-step mask, each packed as 3 × 7-bit bytes) |
| `0x53` | `AUX_PATTERN_STATE` | `rev, pat[0..3], cued[0..3], used[0..4]` (active pattern `0..7` or `0x7F`, cued pattern, and 32-bit pattern-used mask packed 7 bits/byte for `[COND, THROW, WEAVE, MOD]`) |
| `0x54` | `MENU` | `flags, gen, depth, n, sel, first_lo, first_hi, total_lo, total_hi, title_str` (`flags`: bit0 open, bit1 a yes/no question, bit2 a window of `n` of `total` files; `gen` changes with every list) |
| `0x55` | `MENU_ROW` | `gen, row, type, name_str, value_str` (`type`: bits 0–2 = `0` note, `1` heading, `2` action, `3` submenu, `4` value, `5` value confirmed with `SEL`; `ENGINE`, `PRESET` and `KIT` are `4`: turned from here they load at once and the list stays open; bit 3 = not usable now, bit 4 = a value `SEL` opens a list for, bit 5 = a value that is one of a few names, bit 6 = an amount with a least and a most, both = on or off: `SEL` switches it; `name_str` is as the FM-1 shows it: a row's in capitals, a section's as it is), sent for every row on opening and after a `HELLO` (the list keeps its `gen`), then only for those that change |
| `0x56` | `MENU_OPTS` | `gen, row, n, cur, from, count, name_str...` (the `n` names the value of `row` can have, `cur` the one it has, `0x7F` for none; `count` of them from number `from` in each message. A page's is `#` and its wire ID; all empty: count them from the value shown). `n=0`: an amount, with `count=2`: its least and its most as text (empty when unknown), then `hi_lo, hi_hi, val_lo, val_hi` |
| `0x57` | `CHUNK` | one or more × (`chunk_lo, chunk_hi, g, groups...`): the 28 bytes of a chunk, in groups of seven. `g`: bits 0–2 = how many groups follow (`0..4`, the rest are zeros), bit `3 + k` = group `k` ends with a byte of top bits. A group: a mask of its bytes that aren't zero (the first in bit 0), those bytes' low 7 bits, then their top bits, placed as in the mask |
| `0x58` | `MIRROR_INFO` | `id_lo, id_hi, slots, ms[0..4], sums[0..11], ask` (`id`: what the app's drawing has to share with the firmware, `MIR_ID` in `app/mirror.h`; `slots`: `0` = the mirror is off: ended, or the FM-1 dropped the link meanwhile; `ms`: the FM-1's clock, 32 bits in 5 × 7, low first, and bit 4 of the last = the SD Card edition; `sums`: one for each 8 slots, 7 bits of it, of each slot's chunk number (`0x1FFF` = none) plus the 19-bit hash of what was last sent of it (`0x7FFFF` = nothing yet), the two shifted right by the asking `WATCH`'s `slot & 7`: where the app's own sum differs, a message was lost; `ask`: that `slot`) |
| `0x59` | `VERSION` | `req, build_lo, build_hi, interface, edition, name_str, version_str` (`build`: goes up with every release whose firmware is new, `SPOOL_BUILD`; `interface`: what an app has to know to go on with this firmware, `SPOOL_INTERFACE`; `edition`: `0` standard, `1` SD Card; `SPOOL-8` and `0.48-1`, or `DEV`. Later firmwares may add to the end: skip it) |
| `0x5A` | `THEME` | `slot, 24 x (lo7, mid7, hi2)`: words `0..9` the background, panel, panel 2, line, faint, dim, text, past steps, recording and the project's ink, `10..17` the tracks' inks (RGB565); `18` how much of an ink is in its tint, and `<< 8` in its half tint (`0..16` each); `19..23` the name, two letters a word, the first in the low byte, zeros after the last of less than ten |

### The Screen Mirror

The app shows the FM-1's screen as sharp as the phone's own, and no picture is sent for it. The app has the firmware's drawing code in it (`app/pages.c`, built by [`clients/mirror/build.py`](clients/mirror/build.py) for Android, iPhone and browsers, once for each edition), and what the FM-1 sends are the values that a page is drawn from:

1. The FM-1's memory that a page can show is numbered in chunks of 28 bytes (`app/mirror.h`). The app draws the page, notices each chunk that its drawing reads, and asks for those (`WATCH`). There is no list of what each page needs: a new page, or one that shows something more, works by itself.
2. The FM-1 sends each of them once, at once, then only when it changes (`CHUNK`), at most ten times a second (thirty just after a key, a button or a knob; each frame while a pump's curve is shown, whose dips are over in 50 ms). What moves evenly isn't sent as it moves: the LFO's curve is a phase and a rate. The app keeps the values of the pages left and draws from them at once when one comes back, and while nothing else is on its way it asks ahead for the sound and the steps of the track shown and the next one. Every two seconds it compares sums of what was sent with what came (`MIRROR_INFO`), and asks again for what a lost message left wrong.
3. The canvas's calls (boxes, letters, curves) aren't turned into pixels but kept as a list, in 1/64 of an FM-1 pixel, and one painter for all platforms (`MirrorView.kt`) draws it at the size there is.
4. The FM-1's header, knobs and lists are left out: the app has its own of each, from the messages above. Its hints are drawn on one line instead of two (`MIR_APP` in `clients/mirror/core/plat_mir.h`).

With the fixes to the FM-1's own screens that came with it, it takes 3.3 KB of the firmware's flash (3.6 KB with the SD card) and 0.5 KB of its RAM. In the simulator, over a link as slow as Bluetooth (6 KB/s, 32 ms each way), a page turned to is drawn within 48 ms half of the time and within 128 ms nine times out of ten, and the first one after linking within 224 and 352 ms; while nothing on the screen changes, only the sums are sent, 28 bytes every two seconds.

**The pages have to be those of the firmware that the FM-1 runs.** Both have an `id` made of the chunks' layout and the texts, and where they differ nothing is drawn. The app has the pages of its own version built in. For an FM-1 with another release it gets them from the site: each release has them there as a `.wasm` file for each edition (`tools/release_list.py`). A browser runs it as it is, Android and iPhone do in an interpreter, [wasm3](clients/mirror/wasm3). Only a file whose size and SHA-256 are in the list of releases is ever opened, and the last four are kept for when there is no network. Where there are none, the app says why: no network, firmware that is newer than the app can draw, or that was never released. How long a page takes to draw on a device is at the foot of the app's settings.

`tests/mirror/run.py` plays the test scenarios in the simulator and compares the mirror's picture with the FM-1's, then the page as the app shows it, runs them again over a slow link, and checks that the browser's build draws the same, in the interpreter too (`--drop 20` loses one message in twenty: what that leaves wrong has to be right again within a few seconds). Last come sessions of random keys, knobs and pages, in which the two pictures must be the same as well (`tests/mirror/walk.py --seeds 0:400` for more of them; `--shrink` cuts one that fails down to the few lines that matter).

### Logical Parameter IDs (`pid`, `0..7`, Aligned 1:1 with FM-1 Top Encoders & Screen Knobs)

Row 1 (`0..3`) always maps to the FM-1's top 4 rotary encoders (`Master`, `Select`, `Presets`, `Algorithm`). Row 2 (`4..7`) **always** mirrors whichever 4 knobs are currently shown on the FM-1 screen (via `page_knobs()` / `knob_do()` — including `Arrange`, `Song`, `Mix`, `Sends`, `Steps`, `Feel`, `Euclid`, `Grid`, `Lanes`, held-step `Step Edit`, and held-REC `Record Settings`), with `PF_GLOBAL` (`1 << 6`) flagging project-wide knobs (`Tempo`, `Groove`) so they render in the theme's aux lime accent.

| PID | Row / Function | Behavior & Value |
| --- | --- | --- |
| `0` | Row 1 (`Master`) | The volume, `0..127` (scalar delta & set): the `MASTER` knob's, told as it turns, or what the controller set. Once they differ, turning the knob moves the volume as far towards 0 or the most as the knob went, until both are the same: no jump. With the knob at 0 it stays silent. The project's own `LEVEL` isn't touched |
| `1` | Row 1 (`Select`) | FM-1 `SELECT` encoder (steps pages / held-step pages / list scroll; displays `d/n` or `list`; `PF_PAGES`, `hi` = pages − 1) |
| `2` | Row 1 (`Presets`) | FM-1 `PRESETS` encoder (page-contextual preset/kit/scene/pattern/sound/effect/shape step; `PF_LIST` with the number of them and the place of this one, `-` where it does nothing) |
| `3` | Row 1 (`Algorithm`) | FM-1 `ALGORITHM` encoder (steps tracks `T1–T8 → COND → THROW → WEAVE → MOD → T1`, MOD lanes on `P_MOD`, or list values; `PF_LIST` as above) |
| `4` | Row 2 (Live FM-1 K1) | Always mirrors current FM-1 screen knob 1 (`page_knobs()[0]`) |
| `5` | Row 2 (Live FM-1 K2) | Always mirrors current FM-1 screen knob 2 (`page_knobs()[1]`) |
| `6` | Row 2 (Live FM-1 K3) | Always mirrors current FM-1 screen knob 3 (`page_knobs()[2]`) |
| `7` | Row 2 (Live FM-1 K4) | Always mirrors current FM-1 screen knob 4 (`page_knobs()[3]`) |

### Akai APC Key 25 MK2 Control Highlights

- **Top 4 Encoders (`K1–K4`) & Always-Mirrored Screen Knobs (`K5–K8`):** `K1–K4` are always `Master`, `Select`, `Presets`, and `Algorithm` (a strip on top of the app: the level as a bar, the pages as the FM-1's dots, and where the preset and the track are among theirs). `K5–K8` always mirror the 4 bottom knobs on the current FM-1 screen (including `Home > Arrange`, `[GLO] Mix`, and `[FX] Sends`). Holding `SHIFT` never changes knob layouts anymore. A knob with few values, names or numbers, has to be turned further for each.
- **App header & track list:** on a kit, the page title is followed by the sound being edited (`KICK`, `SNR`, `HAT`, `OPEN`, `CLAP`, `LTOM`, `HTOM`, `CGA`, `SHK`, `STRG`, `FM`) in its pad's color: the slot, whatever `MODEL` it has. The track list writes preset names in lowercase.
- **View Shortcuts (Solid = 1st, Blink = 2nd):** `VOLUME` (under T5) → **[GLO] Mix**; `PAN` (under T6) → **Arp/Players** (solid) / 2nd tap **LFO** (blink); `SEND` (under T7) → **[FX] Sends**; `DEVICE` (under T8) → **Edit** (solid, also returns middle rows to meters) / 2nd tap **Env** (blink). A special track (`COND`, `THROW`, `WEAVE`, `MOD`) without the page asked for stays selected: nothing is sent, and the footer says so. `STOP ALL CLIPS` lights **solid white** whenever in the 16-step Sequencer (whether playing or stopped; `PLAY` carries the BPM beat pulse).
- **Lime-Green Pad 8 Alias (`COND` / `THROW` / `WEAVE` / `MOD`):** Scrolling `K4` (`Algorithm`) past T8 into `COND`, `THROW`, `WEAVE`, or `MOD` turns Row 5 Pad 8 **lime green** to represent that special track. Clicking `T1–T7` keeps Pad 8 pointing to that lime aux track so one tap on Pad 8 jumps straight back to it; scrolling `Algorithm` back onto `T8` (or wrapping past `MOD` to `T1`) restores Pad 8 to `T8`. Both **Pattern Selection (`SELECT`)** and **Sequencer (`STOP ALL`)** — plus Hold-`MUTE` — work natively on the aliased lime track (`COND`, `THROW`, `WEAVE`, `MOD`).
- **Sequencer (`STOP ALL CLIPS`) & FM-1 `SEL`/`HOME` (`SHIFT`):** `STOP ALL CLIPS` toggles the 16-step Track Sequencer on Rows 3–4 (T1–T8, `COND`, `THROW`, `WEAVE`, `MOD`) without stopping playback; `Shift + Stop All` presses FM-1 `HOME` (backs out of menus or opens Arrange/Song); `Shift + Select` presses FM-1 `SEL` (opens/navigates settings menus with `K2`/`K4`); entering Scenes mode (`CLIP STOP`) also jumps FM-1 to `HOME > Arrange` when on another page. Keys play normally without leaving Steps, load FM-1's note memory (`ui.rem`), and light held + Conductor-snapped keys on FM-1. Tap a dim-white pad to toggle a step, hold step A + tap step B to set length (the next step a second time: 1 step again), a drum track in the color of the sound shown, hold a step + `◀`/`▶` (blinking meanwhile) to slide it across beats/pages, where it stays on release, or hold a step to tweak its knobs on `K5–K8` (tap `Shift` while holding for `NUDGE`).
- **Bars (Row 1, over the steps):** in the Sequencer the top row shows the pattern's bars (rows 1–2 for patterns longer than 8), the bright one being on the grid. Tap one to go there; tap an empty place and it turns green, tap again and the pattern is that long. While playing, the row pulses on the bar you hear and the grid follows it, until you look at another one.
- **Copying patterns, bars & scenes (one mechanic):** hold one and tap where it goes. Empty places take it at once, a filled one turns orange first and is replaced on the second tap. Hold it, change track, page or view and let go, and the copy stays in hand (`COPY` in the app, dim green = takes it) until it is pasted, 30 s pass or `Shift` is tapped. A bar in hand + `Select` + a pattern opens that pattern's bars. Kits only go to kits, synths to synths or `COND` and back (the notes: locks stay behind, as `COND` has other knobs).
- **Fixed key velocity:** `Shift + Volume` sends every key at the FM-1's own velocity (127), once more as played. No light for it: the app shows `VEL`.
- **Undo:** `Shift + Rec` (or `Shift + Rec Arm`) takes back the last edit, copies, new bars and deletes included. One step, like the FM-1's own.
- **`SEL` lists on the app's screen:** while a `SEL` list is open on the FM-1 the app shows it full screen: tap actions and submenus, or a value to set it. The marks are the FM-1's own: → opens a list, ◂ ▸ is a value to set, a small switch is on or off (one tap changes it), ↵ does something. A choice that does something (`SAVE TO`, `CLEAR`, `ROTATE`) has an `Apply` button; everything else is set as you change it: `ENGINE`, `PRESET` and `KIT` load at once and the list stays. Turning `SELECT`, on the FM-1 or as `K2`, scrolls the app's list along with the selected row. `Back` goes up one list, `Close` leaves them all.
- **Setting a value on the app's screen:** tap any knob on the main screen, the engine's name in the header or any value in a `SEL` list: names open as a list next to it, amounts as a slider from the least to the most, set while you drag. A tap outside closes it.
- **Presets, Engines, Pagination & Hold Record Settings:** `▲`/`▼` step presets or kits (`Hold Drum + ▲/▼` swaps one kit drum sound across kits; `Shift + ▲/▼` steps engine); quick-tap `SHIFT` cycles FM-1 sub-pages; `◀`/`▶` slide a held Sequencer step or paginate multi-page Scenes and Track/Drum Sequencers; hold `REC` or `REC ARM` to mirror FM-1's Record Settings (`CLICK`, `COUNT`, `QUANT`, `MODE`) onto `K5–K8` without recording (quick-tap fires on release).

---

## Building

Clone with submodules (`base/` and `base/bsp/`):

```sh
git clone --recursive https://github.com/gabrii/SPOOL-8.git
```

- **Firmware**: see [`BUILDING.md`](BUILDING.md) — e.g. `./build.sh --release 0.47` (host tests: `./build.sh --host && python3 tests/host/controller_test.py`).
- **Android app**: open `clients/android/` in Android Studio or build directly from CLI: `cd clients/android && ANDROID_HOME="$HOME/Library/Android/sdk" ./gradlew testDebugUnitTest assembleDebug assembleRelease`. Most of its code is in `clients/shared/`.
- **The app in a browser**: `clients/web/build.sh serve` builds it and serves it on this computer; see [`clients/web/README.md`](clients/web/README.md).
- **iPhone and iPad app**: see [`clients/ios/README.md`](clients/ios/README.md); it needs a Mac with Xcode and [xcodegen](https://github.com/yonaskolb/XcodeGen).

## Licensing & Credits

Built on top of [LOOM-8](https://github.com/charlesvestal/fm1-loom) by Charles Vestal, [fm1-base](https://github.com/charlesvestal/fm1-base), and [felucca-bsp](https://github.com/hugelton/felucca-bsp) (from [Felucca](https://github.com/hugelton/Felucca) by Leo Kuroshita / Hügelton Instruments). See [`LICENSING.md`](LICENSING.md) for full upstream credits and per-file provenance; the firmware as a whole is **GPL-3.0-only** ([`COPYING`](COPYING)), with most files individually **MPL-2.0** ([`LICENSE`](LICENSE)). The companion app has none of the GPL's files in it. The colors of `pounamu`, a theme that comes with the app, are samfleury's.

Not affiliated with M-VAVE, Akai or LOOM-8; FM-1 and APC Key 25 are trademarks of their owners.
