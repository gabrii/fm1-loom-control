# Potential Improvement: Scale-Aware Keyboard Feedback & "Whites" Mode

> **Status:** Idea A implemented (`v0.9` / `app/ui.c` + `app/seq/seq.c`); Idea B remains backlog note

Two related ideas for making scale-constrained playing on the FM-1 keyboard (when using Conductor / `COND` scale snap) more intuitive so you always know which keys produce the same note and where the next distinct scale degree is.

---

## Idea A — Snap-Equivalence Key Lighting (in `COND` + Snap) ✅ Implemented

### Goal
When a track is routed through Conductor (`COND` / `AUX_BRAIN`) with `snap` enabled (`TP_BSNAP`), multiple chromatic keys can snap to the same scale pitch. Instead of lighting only the single physical key currently pressed, light **all keys on the keyboard that resolve to that same snapped note**.

That immediately shows the "equivalence cluster" for the note you're holding and makes it visually obvious which neighboring key will produce the next distinct scale tone.

### Implementation Sketch (when revisited)
- **Key LED hook:** `app/ui.c` (`lights_draw()`, around lines `5837–5850`, where `k |= ui.keys;` is computed).
- **Pitch resolution hook:** `app/seq/seq.c` (`brain_note()`, lines `634–647` / `brain_shift()`). Expose a small helper (e.g., `seq_brain_note(const seq_t *s, int t, int note)`) so `ui.c` uses the exact same snap/harmony logic as audio playback.
- **Behavior when `snap` is active on the active melodic track:**
  - For each held key `h` in `ui.keys`, compute `target = seq_brain_note(&seq, trk, key_note(h))`.
  - For each keyboard key `i` in `0..26`: if `seq_brain_note(&seq, trk, key_note(i)) == target`, light key `i` (either full brightness `k |= 1u << i`, or pressed key full `k` and snapped siblings `mid` so you can still distinguish the physically held key from its equivalents).
  - Also applies naturally to `BM_HARMONY` (chord snap), where several keys collapse onto each chord tone.
- **Estimated footprint:** Very small (~80–140 B flash, 0 B RAM).

---

## Idea B — "Whites" Scale Mode (White Keys = Consecutive Scale Degrees)

### Goal
As an alternative (or companion) to chromatic `snap`, offer a **`whites`** keyboard mode where the **white keys** play consecutive degrees of the active `COND` scale starting from the scale's root (degree 0, 1, 2, …), regardless of whether the scale has 5, 6, 7, or 8 notes per octave.

- No duplicate adjacent keys — every next white key is always the next scale note.
- Because different scales have different lengths (e.g., pentatonic = 5 notes, diatonic = 7 notes), the root / tonic white keys can be lit at `mid` (or `dim`) brightness at rest so octave/root wrap points stay visually clear on the FM-1 keyboard.
- Open UX details to decide later:
  - What should black keys do in `whites` mode? (Ignored / muted, or chromatic accidentals / passing tones?)
  - How should octave shift (`ui.oct`) step — by 12 semitones (musical octave) or by one scale-length wrap?
  - Should `whites` live as a 3rd value of `TP_BSNAP` (`off / snap / whites` = `0 / 1 / 2` — fits inside the existing `uint8_t` parameter with **no `PROJ_FORMAT 38` change**)?
  - Should `whites` affect live keyboard input only (`app/ui.c` `keyboard_down()` around lines `1831–1835` + `key_note()`), leaving recorded/sequenced notes stored as real resolved MIDI pitches? (Yes — storing real pitches keeps projects/MIDI out/undo completely standard.)

### Implementation Sketch (when revisited)
- **Parameter range & label:** `app/ui.c:3002` (`TP_BSNAP` `hi` `1 -> 2`) and `app/pages.c:2225` (`"off" / "snap" / "whites"`).
- **Key mapping:** In `app/ui.c` (`keyboard_down()` / `keyboard_up()`), map `ordinal(WHITE_K, 16, k)` to `deg_to_note(deg, root, mask)` using `seq.brain_key`, `seq.brain_scale`, and `scale_mask()` from `app/seq/seq.c`.
- **Rest LED hint:** In `app/ui.c` (`lights_draw()`), highlight tonic white keys (`deg % mask_len(mask) == 0`) with `mid` brightness when idle.
- **Optional bonus for APC Key 25 MK2:** If LCP later reports `COND` key/scale/mode, TouchOSC could also offer the same `whites` mapping on the APC's 25-key piano keyboard with zero extra FM-1 flash cost.
- **Estimated footprint:** Small (~250–450 B flash, 0 B RAM).

---

## Memory Budget Note (Current `v0.30` Fork State)

- **Standard FM-1 release (`loom-0.30.fwsc`):** `597,872 / 597,948 B` (**76 B** flash headroom remaining with all stock features enabled).
  - Neither Idea A nor Idea B fits on standard flash *without* freeing a little flash space first.
  - Because this fork is for personal use, disabling any unused stock capability in `app/fm1.toml` (for example `bt_audio` or `ble_central` if only BLE MIDI peripheral is needed) frees **~15–20+ KB** of flash, leaving plenty of room for both ideas (and `LCP_EXT` too).
- **SD Card FM-1 release (`loom-card-0.30.fwsc`):** `678,176 / 679,868 B` (**1,692 B** flash headroom remaining) — either or both ideas would already fit directly on the card build.
