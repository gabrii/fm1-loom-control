# LOOM-8 Control

A fork of [LOOM-8](https://github.com/charlesvestal/fm1-loom) for the **M-VAVE FM-1** that adds the bidirectional **LOOM Control Protocol (LCP v1)** over USB Cable MIDI and Bluetooth LE MIDI, paired with a native Android companion app for controlling LOOM-8 with an **Akai APC Key 25 MK2** — plus a few personal firmware UX tweaks kept intentionally on this fork.

- **Web Installer** (Chrome or Edge, FM-1 connected over USB): <https://gabrii.github.io/fm1-loom-control/install/>
- **Web Installer — LOOM-8 Control SD** (m-card mod or FAT32 USB drive): <https://gabrii.github.io/fm1-loom-control/install/card/>
- **Releases** (FM-1 firmware `.fwsc` & Android `.apk`): <https://github.com/gabrii/fm1-loom-control/releases>
- **Android Companion App**: [`clients/android/`](clients/android/)
- **Protocol Specification**: [LOOM Control Protocol (LCP v1)](#loom-control-protocol-lcp-v1) (below)
- **LOOM-8 Manual**: [`docs/MANUAL.md`](docs/MANUAL.md) (upstream: [charlesvestal/fm1-loom](https://github.com/charlesvestal/fm1-loom))

> Installing custom firmware is at your own risk — back up your projects first. The web installer includes a Backup tool and can restore M-VAVE's stock firmware at any time.

## What's Added Over Upstream LOOM-8

### 1. LOOM Control Protocol & Companion App
- **Full-feature firmware + LCP v1 (`app/controller.h`, `app/controller.c`)**: bidirectional track, pattern, scene, track/drum step sequencer, parameter, transport, live-meter, playhead, record-settings hold, and hardware key-LED sync over both USB MIDI and BLE MIDI — with all upstream features (14 engines, Bluetooth MIDI/audio, 10-channel USB audio, dual-core rendering) kept intact.
- **Android companion app (`clients/android/`)**: live dashboard matching the FM-1's colors and layout, full Akai APC Key 25 MK2 pad/LED/knob/keyboard bridge (Scenes, copying patterns, bars & scenes by hold + tap (also to another track), 2s delete guards, 16-step Track & Drum sequencers with a row of bars, step-length tails & held-step knobs, undo, the FM-1's SEL lists as touch menus, hold-Record settings, Shift tap view cycling, and live meters), an interactive animated Visual Guide, and automatic USB/BLE transport switching.

### 2. Firmware UX Enhancements (Non-LCP)
Personal tweaks added directly to the base LOOM-8 firmware on this fork (not specific to external controllers and not targeted for upstreaming):

- **Switch-style list-knob indicators (`app/pages.c`, mirrored in Android `KnobValueBar`)**: Discrete choice/list knobs render as a pill sliding inside a same-sized `6 px` rounded track with a `1.5 px` sub-pixel feathered outline (`K_LINE` border, `col_mix(K_LINE, K_PANEL, 8u)` inset, transparent `K_PANEL` interior) — proportional with shared end-circle overlap for `<= 5` options (so 2-option toggles look like hardware switches) and a minimum `2:1` pill (`12 × 6 px`) for `> 5` options. *([Proposed upstream](https://github.com/charlesvestal/fm1-loom/pull/109) and closed; upstream has its own design, a pill for each option or a thumb on a thin line: stays a difference of this fork.)*
- **LOOM-8 Control boot splash (`app/app.c`)**: Two-strip boot splash displaying `CONTROL <version>` beneath the woven tracks so fork builds and versions are visually distinct at power-on.
- **Playing notes on the keys (`app/ui.c`)**: Upstream LOOM-8 lights the notes the selected track plays only on Players; here the keys light them on EDIT, ENV, FX and LFO too, with no key held. Not for kits, nor on Throws, Weave, Mix, the steps or Arrange. *(Proposed upstream and declined: stays a difference of this fork.)*
- **Conductor-snap key LEDs (`app/ui.c`)**: Lights sounding/Conductor-snapped pitches full and pressed keys dim via `play_m` across all melodic pages (not just Players), including Steps while freeplay or external keys are held. *(Proposed upstream and closed, as the lights stay with Players there: stays a difference of this fork.)*
- **Few values, more turning (`app/ui.c`)**: a knob with ten values or fewer, names or numbers, takes two clicks of the FM-1's encoder for each (not in `SEL` lists, nor with `HOME` or `SEL` held).
- **A kit's `FIRST NOTE` below C2 (`app/ui.c`, `app/project.c`)**: goes down to C-1 as its range says and stays in the project; upstream it jumps to a note past the last one (`G12 (163)`). *(A bug fix, not proposed upstream yet.)*

---

## LOOM Control Protocol (LCP v1)

Wire protocol implemented by the LOOM-8 Control firmware (`app/controller.h`, `app/controller.c`).

### Transport & Framing

- **SysEx framing:** `F0 7D 4C 50 01 <msg> [<payload...>] F7`
  - `7D` = non-commercial/educational manufacturer ID
  - `4C 50` = `"LP"` (unified across both **USB Cable MIDI** and **Bluetooth LE MIDI**; avoids colliding with `fm1-base`'s USB `remote_frame()` `"LC"` `7D 4C 43` and LOOM-8 sample/perf SysEx `"FL"` `7D 46 4C`)
  - `01` = protocol version 1
  - Every payload byte is strictly 7-bit (`0x00..0x7F`). Multi-byte unsigned integers are 14-bit little-endian (`lo = v & 0x7F`, `hi = (v >> 7) & 0x7F`); signed 7-bit deltas use 2's complement (`0x01..0x3F` = `+1..+63`, `0x40..0x7F` = `-64..-1`).
  - Length-prefixed ASCII strings: `<len> <c0> ... <c_{len-1}>` (7-bit printable ASCII).
- **Transports:** Identical framing over **Bluetooth LE MIDI** (RX via `ble_midi_dec` -> `CIN 4..7` -> `ctl_midi_pkt`, TX via `plat_ble_stream` lock-free ring prioritizing musical MIDI between frames) and **USB MIDI** (RX via `app_sysex`, TX via `plat_sysex_send`).
- **Opt-in activation & USB robustness:** Completely silent (zero unsolicited SysEx, zero meter traffic) until a controller sends `HELLO`. Automatically deactivates on `BYE`, BLE disconnect, USB cable pull / bus suspend (`!plat_usb_alive()`), USB bus reset (`plat_usb_session()`), or after **600 ms** if the USB host stops draining `sx_out_q` (`plat_sysex_queued() > 0` stalled). Sending `HELLO` on BLE immediately drops a dead/backpressured `TO_USB` port so failover never starves BLE; sending `HELLO` on USB while `sx_out_q` is still full defers `HELLO_REPLY` until room opens so it is never dropped and always precedes `STATE_BOUNDARY(BEGIN)`. Ordinary MIDI and project storage formats stay 100% compatible with upstream LOOM-8.

### Capabilities (`caps`, 14-bit mask)

| Bit | Name | Meaning |
| --- | --- | --- |
| 0 | `CAP_STATE` | Live authoritative state delta notifications |
| 1 | `CAP_METERS` | 8-track real post-fader audio meter stream |
| 2 | `CAP_DRUM_HITS` | Remote kit drum-hit bitmasks |
| 3 | `CAP_AUTO_SNAP` | `HELLO` automatically streams a full initial snapshot |
| 4 | `CAP_PATSONG` | Pattern & aux pattern state + `PATTERN_SELECT` / `PATTERN_CLONE` |
| 7 | `CAP_MENU` | The open `SEL` list is mirrored (`MENU` / `MENU_ROW`), only sent when asked for in `HELLO` |
| 5 | `CAP_SHIFT_PRM` | *(Retired legacy bit — Row 1 is always FM-1 Top 4 encoders)* |

### Controller → Firmware Commands (`0x01..0x3F`)

| Msg | Name | Payload | Semantics |
| --- | --- | --- | --- |
| `0x01` | `HELLO` | `req, caps_lo, caps_hi, meter_ms` | Activate session on receiving port (`meter_ms`: `0` = 67 ms / ~15 Hz, else `30..127` ms). Replies with `HELLO_REPLY`, then streams snapshot if `CAP_AUTO_SNAP` is set. |
| `0x02` | `GET_STATE` | `req, sections` | Stream snapshot (`sections` bitmask, `0x7F` = all: bit0 tracks/sel, bit1 scenes, bit2 transport, bit3 mutes, bit4 pat/song, bit5 params). |
| `0x03` | `SELECT_TRACK` | `req, trk` | Select track (`0..7` instruments, `8..13` aux: `8`=`COND`, `9`=`THROW`, `10`=`FX I`, `11`=`FX II`, `12`=`WEAVE`, `13`=`MOD`). Calls `track_select()`, moves aux selections onto an active page (`P_ENGINE` / `P_MOD`) when needed, and updates `eng_midi_trk`. |
| `0x04` | `PRESET_STEP` | `req, trk, dir[, snd]` | Step synth preset or drum kit by signed 7-bit `dir` (`trk=0x7F` = active instrument). Optional `snd` (`0..10`) on a drum track replaces only that drum key's sound with its counterpart from the next/previous factory or user kit. |
| `0x07` | `PARAM_DELTA` | `req, trk, pid, delta` | Relative signed 7-bit edit on logical `pid` (`0..7`, `trk=0x7F` = active). `0..3` drive Master / Select / Presets / Algorithm; `4..7` mirror FM-1's current screen knobs via `knob_do()`, recording automation if live-recording. |
| `0x08` | `PARAM_SET` | `req, trk, pid, val_lo, val_hi` | Set logical `pid` (`0..7`, `trk=0x7F` = active) to its `val`-th value, `0..hi` of its `PARAM_DESC`: a level, or the n-th page (`1`), preset, scene, effect.. (`2`), track (`3`) or name of a list. `ERR_RANGE` past `hi`, `ERR_UNSUP` when the knob does nothing on this page, `ERR_STATE` when the FM-1 refuses it (an effect without memory left). |
| `0x09` | `SCENE_SELECT` | `req, scene, flags` | Select/cue scene `0..31`. `flags` bit0=allow create on empty (default `0`: refuses empty with `ERR_EMPTY`), bit1=immediate `SCENE_NOW`. |
| `0x0A` | `SCENE_CREATE` | `req, scene, flags` | Explicitly create copy of current scene in unused slot `0..31` using native `scene_go()`. Refuses already-used slot with `ERR_STATE`. |
| `0x0B` | `SCENE_PAGE` | `req, page` | Set browse page `0` (S1–S16), `1` (S17–S32), or `0x7F` (toggle). |
| `0x0C` | `TRANSPORT_SET` | `req, mode` | `0` stop, `1` play from top, `2` continue, `4` toggle play/stop (`3` returns `ERR_UNSUP`). Works with internal and external clock. |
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
| `0x18` | `UI_NAV` | `req, op` | Remote FM-1 page navigation & hold overlays (`0`=`B_SEL`, `1`=next view/list/held-step page, `2`=prev view/list, `3`=`B_HOME`, `4`=`B_GLO`, `5`=`B_ARP`, `6`=`B_EDIT`, `7`=`B_SEQ`/`P_MOD` without toggling freeplay, `8`=REC-settings hold ON, `9`=REC-settings hold OFF, `10`=move held step left, `11`=move held step right, `12`=next engine, `13`=prev engine, `14`=`[GLO] Mix`, `15`=`[FX] Sends`, `16`=`B_ENV`, `17`=`B_LFO`, `18`=undo, `ERR_EMPTY` when nothing is left). |
| `0x19` | `PATTERN_CLONE` | `req, trk, src, dst[, flags]` | Undoable clone of `src` pattern (`0..7`) into `dst` (`0..7`) on `trk` (`0..9, 12, 13, or 0x7F`), copying steps, locks, weave steps, or MOD lanes and loop length. `flags`: bit 0 = switch/cue `dst` (default `1`, also exits `"-"`), bit 1 = allow overwrite if `dst` is non-empty (default `0`, else `ERR_STATE`). Returns `ERR_EMPTY` if `src` is empty. |
| `0x1A` | `TRACK_STEPS_GET` | `req, trk, page` | Read & subscribe to the 16-step window (`page` `0..15`, or `0x7F` = current `ui.bar`) for track `trk` (`0..9` = T1–T8/`COND`/`THROW`, `12`=`WEAVE`, `13`=`MOD`, or `0x7F` = active), syncing FM-1's `ui.bar` when on a steps page. Pass `page = 0x7E` to stop watching and clear any remote step holds. |
| `0x1B` | `STEP_PAD` | `req, trk, page, step, down` | Mirror FM-1's step pad press (`down=1`) / release (`down=0`) on `step` (`0..15`) of `page` (`0..15` or `0x7F`) for `0..9, 12 (WEAVE), 13 (MOD)`: short tap toggles step (or WEAVE/MOD step value), hold mirrors FM-1's held-step knobs onto K5–K8 without toggling, and hold step A + tap later step B sets step A's length to B (T1–T8, COND, THROW, WEAVE). Immediately emits refreshed `TRACK_STEPS`. |
| `0x1C` | `BRAIN_KEY` | `req, note, on` | Native Conductor (`AUX_BRAIN`) keyboard press (`on=1`) / release (`on=0`) for MIDI `note` (`1..127`): sets live chord/degree, auditions through Conductor's `hear` (`brain_link`) track, records into `COND` (live or step-record), stores `ui.rem` for step writing, auto-scrolls FM-1 octave, and lights held keys on FM-1's keyboard LEDs. Released cleanly on panic or disconnect. |
| `0x1D` | `CLIP_PASTE` | `req, kind, src_trk, src_pat, src_idx, dst_trk, dst_pat, dst_idx, flags` | Undoable copy of a pattern (`kind=0`), a 16-step bar (`1`) or a scene (`2`) through the FM-1's own clipboard code, across tracks and patterns. A bar put past the end makes the pattern longer. `flags`: bit 0 = go to the target, bit 1 = replace a filled target (else `ERR_STATE`). `ERR_EMPTY` = nothing in the source, `ERR_KIND` = this doesn't fit there (e.g. kit to synth), `ERR_PART` = pasted, but some locks were left out (no lane free). |
| `0x1E` | `PATTERN_LEN` | `req, trk, len_lo, len_hi` | Undoable length in steps (up to 256, `WEAVE` 64) of `trk`'s current pattern. |
| `0x1F` | `MENU_ROW` | `req, gen, row, delta[, opt[, val_lo, val_hi]]` | Act on `row` of the open `SEL` list `gen` (`ERR_STATE` when another list is open by now): `delta` `0` = `SEL` on it, else turn its value by the signed 7-bit `delta`. With `delta` `0`, `opt` `0x7F` asks what its value can be (`MENU_OPTS`), any other `opt` turns it to that one of its names (type bit 5), and `opt` `0` with `val` to that place of its amount (type bit 6); `ERR_RANGE` otherwise. `row` `0x40 + pid` asks the same about a knob, with or without a list open (any `gen`); a knob is set with `PARAM_SET`. |

### Firmware → Controller Replies & Notifications (`0x40..0x7F`)

| Msg | Name | Payload |
| --- | --- | --- |
| `0x40` | `HELLO_REPLY` | `req, ver, fw_maj, fw_min, caps_lo, caps_hi, ntrk(8), nscene(32), kit_note0, proj_gen, proj_slot, rev` (`kit_note0` = active/primary kit's `kit_note0()`, default `36`) |
| `0x41` | `ACK` | `req, cmd, status, rev` (`status`: `0` OK, `1` RANGE, `2` UNSUP, `3` STATE, `4` EMPTY, `5` FORMAT, `6` KIND, `7` PART) |
| `0x42` | `STATE_BOUNDARY` | `kind(0=BEGIN,1=END), req, proj_gen, proj_slot, rev` |
| `0x43` | `TRACK_SELECTED` | `rev, ui_trk(0..13), inst_trk(0..7), dsound(0..10), r2_page(0..41)` (stable wire page IDs: `0..3` Arrange/Song/Steps/Feel, `4..37` Engine..Lanes, `38` Euclid, `39` Record Settings hold, `40` Held Step Edit, `41` Effects/`P_NOFX`) |
| `0x44` | `TRACK_INFO` | `rev, trk, ch(0..15), midi_out, eng, kit_slot(0..3|0x7F), r7, g7, b7, pkind, pid_lo, pid_hi, name_str[, kit0]` (optional trailing `kit0` = `kit_note0` `0..127` on drum kits, `0x7F` otherwise) |
| `0x45` | `PARAM_DESC` | `rev, trk, pid, pflags, lo_lo, lo_hi, hi_lo, hi_hi, val_lo, val_hi, name_str, txt_str` (`pflags`: bit0 `AVAIL`, bit1 `REL_ONLY`, bit2 `BIPOLAR`, bit3 `LIVE`, bit4 `PAGES`: its values are the pages `SELECT` turns, bit5 `LIST`, bit6 `GLOBAL`; `val=0x3FFF`: none of its values, e.g. a kit changed by hand) |
| `0x46` | `PARAM_STATE` | `rev, trk, pid, pflags, val_lo, val_hi, live_lo, live_hi, txt_str` (`live=0x3FFF` when no lock/modulation active) |
| `0x47` | `SCENE_MASK` | `rev, m0, m1, m2, m3, m4` (32-bit existence mask in 5 × 7-bit groups, LSB first) |
| `0x48` | `SCENE_STATE` | `rev, active(0..31), cued(0..31|0x7F), policy(0=bar,1=T1_end,2=2_bars,3=4_bars), page(0|1), theme_ix(0..2)` |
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

### Logical Parameter IDs (`pid`, `0..7`, Aligned 1:1 with FM-1 Top Encoders & Screen Knobs)

Row 1 (`0..3`) always maps to the FM-1's top 4 rotary encoders (`Master`, `Select`, `Presets`, `Algo`). Row 2 (`4..7`) **always** mirrors whichever 4 knobs are currently shown on the FM-1 screen (via `page_knobs()` / `knob_do()` — including `Arrange`, `Song`, `Mix`, `Sends`, `Steps`, `Feel`, `Euclid`, `Lanes`, held-step `Step Edit`, and held-REC `Record Settings`), with `PF_GLOBAL` (`1 << 6`) flagging project-wide knobs (`Tempo`, `Groove`) so they render in the theme's aux lime accent.

| PID | Row / Function | Behavior & Value |
| --- | --- | --- |
| `0` | Row 1 (`Master`) | Master level (`proj.master[MS_LEVEL]`, `0..127`, scalar delta & set) |
| `1` | Row 1 (`Select`) | FM-1 `SELECT` encoder (steps pages / held-step pages / list scroll; displays `d/n` or `list`; `PF_PAGES`, `hi` = pages − 1) |
| `2` | Row 1 (`Presets`) | FM-1 `PRESETS` encoder (page-contextual preset/kit/scene/pattern/sound/effect/shape step; `PF_LIST` with the number of them and the place of this one, `-` where it does nothing) |
| `3` | Row 1 (`Algo`) | FM-1 `ALGORITHM` encoder (steps tracks `T1–T8 → COND → THROW → WEAVE → MOD → T1`, MOD lanes on `P_MOD`, or list values; `PF_LIST` as above) |
| `4` | Row 2 (Live FM-1 K1) | Always mirrors current FM-1 screen knob 1 (`page_knobs()[0]`) |
| `5` | Row 2 (Live FM-1 K2) | Always mirrors current FM-1 screen knob 2 (`page_knobs()[1]`) |
| `6` | Row 2 (Live FM-1 K3) | Always mirrors current FM-1 screen knob 3 (`page_knobs()[2]`) |
| `7` | Row 2 (Live FM-1 K4) | Always mirrors current FM-1 screen knob 4 (`page_knobs()[3]`) |

### Akai APC Key 25 MK2 Control Highlights

- **Top 4 Encoders (`K1–K4`) & Always-Mirrored Screen Knobs (`K5–K8`):** `K1–K4` are always `Master`, `Select`, `Presets`, and `Algo` (a strip on top of the app: the level as a bar, the pages as the FM-1's dots, and where the preset and the track are among theirs). `K5–K8` always mirror the 4 bottom knobs on the current FM-1 screen (including `Home > Arrange`, `[GLO] Mix`, and `[FX] Sends`). Holding `SHIFT` never changes knob layouts anymore. A knob with few values, names or numbers, has to be turned further for each.
- **View Shortcuts (Solid = 1st, Blink = 2nd):** `VOLUME` (under T5) → **[GLO] Mix**; `PAN` (under T6) → **Arp/Players** (solid) / 2nd tap **LFO** (blink); `SEND` (under T7) → **[FX] Sends**; `DEVICE` (under T8) → **Edit** (solid, also returns middle rows to meters) / 2nd tap **Env** (blink). `STOP ALL CLIPS` lights **solid white** whenever in the 16-step Sequencer (whether playing or stopped; `PLAY` carries the BPM beat pulse).
- **Lime-Green Pad 8 Alias (`COND` / `THROW` / `WEAVE` / `MOD`):** Scrolling `K4` (`Algo`) past T8 into `COND`, `THROW`, `WEAVE`, or `MOD` turns Row 5 Pad 8 **lime green** to represent that special track. Clicking `T1–T7` keeps Pad 8 pointing to that lime aux track so one tap on Pad 8 jumps straight back to it; scrolling `Algo` back onto `T8` (or wrapping past `MOD` to `T1`) restores Pad 8 to `T8`. Both **Pattern Selection (`SELECT`)** and **Sequencer (`STOP ALL`)** — plus Hold-`MUTE` — work natively on the aliased lime track (`COND`, `THROW`, `WEAVE`, `MOD`).
- **Sequencer (`STOP ALL CLIPS`) & FM-1 `SEL`/`HOME` (`SHIFT`):** `STOP ALL CLIPS` toggles the 16-step Track Sequencer on Rows 3–4 (T1–T8, `COND`, `THROW`, `WEAVE`, `MOD`) without stopping playback; `Shift + Stop All` presses FM-1 `HOME` (backs out of menus or opens Arrange/Song); `Shift + Select` presses FM-1 `SEL` (opens/navigates settings menus with `K2`/`K4`); entering Scenes mode (`CLIP STOP`) also jumps FM-1 to `HOME > Arrange` when on another page. Keys play normally without leaving Steps, load FM-1's note memory (`ui.rem`), and light held + Conductor-snapped keys on FM-1. Tap a dim-white pad to toggle a step, hold step A + tap step B to set length, hold a step + `◀`/`▶` (blinking meanwhile) to slide it across beats/pages, where it stays on release, or hold a step to tweak its knobs on `K5–K8` (tap `Shift` while holding for `NUDGE`).
- **Bars (Row 1, over the steps):** in the Sequencer the top row shows the pattern's bars (rows 1–2 for patterns longer than 8), the bright one being on the grid. Tap one to go there; tap an empty place and it turns green, tap again and the pattern is that long. While playing, the row pulses on the bar you hear and the grid follows it, until you look at another one.
- **Copying patterns, bars & scenes (one mechanic):** hold one and tap where it goes. Empty places take it at once, a filled one turns orange first and is replaced on the second tap. Hold it, change track, page or view and let go, and the copy stays in hand (`COPY` in the app, dim green = takes it) until it is pasted, 30 s pass or `Shift` is tapped. A bar in hand + `Select` + a pattern opens that pattern's bars. Kits only go to kits, synths to synths.
- **Fixed key velocity:** `Shift + Volume` sends every key at the FM-1's own velocity (127), once more as played. No light for it: the app shows `VEL`.
- **Undo:** `Shift + Rec` (or `Shift + Rec Arm`) takes back the last edit, copies, new bars and deletes included. One step, like the FM-1's own.
- **`SEL` lists on the app's screen:** while a `SEL` list is open on the FM-1 the app shows it full screen: tap actions and submenus, or a value to set it. The marks are the FM-1's own: → opens a list, ◂ ▸ is a value to set, a small switch is on or off (one tap changes it), ↵ does something. A choice that does something (`SAVE TO`, `CLEAR`, `ROTATE`) has an `Apply` button; everything else is set as you change it: `ENGINE`, `PRESET` and `KIT` load at once and the list stays. Turning `SELECT`, on the FM-1 or as `K2`, scrolls the app's list along with the selected row. `Back` goes up one list, `Close` leaves them all.
- **Setting a value on the app's screen:** tap any knob on the main screen or any value in a `SEL` list: names open as a list next to it, amounts as a slider from the least to the most, set while you drag. A tap outside closes it.
- **Presets, Engines, Pagination & Hold Record Settings:** `▲`/`▼` step presets or kits (`Hold Drum + ▲/▼` swaps one kit drum sound across kits; `Shift + ▲/▼` steps engine); quick-tap `SHIFT` cycles FM-1 sub-pages; `◀`/`▶` slide a held Sequencer step or paginate multi-page Scenes and Track/Drum Sequencers; hold `REC` or `REC ARM` to mirror FM-1's Record Settings (`CLICK`, `COUNT`, `QUANT`, `MODE`) onto `K5–K8` without recording (quick-tap fires on release).

---

## Building

Clone with submodules (`base/` and `base/bsp/`):

```sh
git clone --recursive https://github.com/gabrii/fm1-loom-control.git
```

- **Firmware**: see [`BUILDING.md`](BUILDING.md) — e.g. `./build.sh --release 0.39-lc` (host tests: `./build.sh --host && python3 tests/host/controller_test.py`).
- **Android app**: open `clients/android/` in Android Studio or build directly from CLI: `cd clients/android && ANDROID_HOME="$HOME/Library/Android/sdk" ./gradlew testDebugUnitTest assembleDebug assembleRelease`.

## Licensing & Credits

Built on [LOOM-8](https://github.com/charlesvestal/fm1-loom) by Charles Vestal, [fm1-base](https://github.com/charlesvestal/fm1-base), and [felucca-bsp](https://github.com/hugelton/felucca-bsp) (from [Felucca](https://github.com/hugelton/Felucca) by Leo Kuroshita / Hügelton Instruments). See [`LICENSING.md`](LICENSING.md) for full upstream credits and per-file provenance; the firmware as a whole is **GPL-3.0-only** ([`COPYING`](COPYING)), with most files individually **MPL-2.0** ([`LICENSE`](LICENSE)).
