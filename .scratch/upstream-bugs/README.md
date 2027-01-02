# Bugs in upstream's firmware, found while building the screen mirror

Each was reproduced in the simulator of `charlesvestal/fm1-loom` itself, at `284d9db2` (2026-12-31), without any of this
fork's code. Line numbers are of that commit. One file each under `issues/`.

**All are fixed upstream since v0.48**, and so in this fork: 01 to 20 by pull request
https://github.com/charlesvestal/fm1-loom/pull/193, and 21 by the players that kits have now (its text is gone).

| | What one sees | Fix | In this fork |
|---|---|---|---|
| 01 | Arrange: a track muted (or unmuted) still looks as before, when its pattern's loop ends on an odd step (no button sets such a loop: only the simulator's `patloop`) | tried on upstream, works | fixed |
| 02 | Players: the keys for the notes 31, 63, 95 and 127 don't light, or stay lit | tried on upstream, works | fixed |
| 03 | Lanes (the MOD track): with a pattern of 256 steps the playhead moves on every second step only | tried on upstream, works | fixed |
| 04 | Hold: KEYS turned to "chords", the line above still says how notes play | tried on upstream, works | fixed |
| 05 | "LOOKING FOR HEADPHONES OR SPEAKERS" doesn't fit the header | shorter words | fixed |
| 06 | "NO SAMPLES PUT WAVS IN /SAMPLES ON THE CARD" doesn't fit the header (SD card edition) | shorter words | fixed |
| 07 | Debug page: the voices and the peak load can stay at an old number (development builds only) | tried on upstream, works | fixed |
| 08 | Engine: jacquard on a user table keeps its old picture when another bank is loaded | tried in this fork, works | fixed |
| 09 | Engine: tartan on "cond" keeps the picture of the conductor's chord before | tried in this fork, works | fixed |
| 10 | Slices: from one missing sample to another, the old one's name stays | tried in this fork, works | fixed |
| 11 | Kit, Sound page: "tambourine" is cut to "tambouri" | a shorter word | fixed |
| 12 | Multisample: a number with no instrument says "reading" for ever (SD card edition) | done upstream | fixed |
| **13** | **Undo of a sound whose track weaves: the firmware hangs** (in the simulator; not tried on a real FM-1) | tried on upstream, works | fixed |
| 14 | Header: the page keeps the name of the engine or player before | tried on upstream, works | fixed |
| 15 | WEAVE track: the pattern's number stays when another empty one is chosen | tried on upstream, works | fixed |
| 16 | Notes: the line about the voices stays when the engine changes | tried on upstream, works | fixed |
| 17 | ARP's Weave page: a step written on it isn't shown | tried on upstream, works | fixed |
| 18 | Slices: a knob's bar stays after an undo | tried on upstream, works | fixed |
| 19 | Steps: only looking at a step's chord takes 64 steps of pattern memory | tried on upstream, works | fixed |
| 20 | LFO on "pump": opened again just after a hit, the curve has a dip that wasn't so long | tried on upstream, works | fixed |
| 21 | Players on a kit track (NEW PROJECT with the page open): the full stop of "Kits play sounds, not notes, so they have no player." is cut off | its text is gone | fixed |

13 matters most: it takes nothing but the buttons, and what isn't saved is lost.

01 to 04, 07 to 10 and 14 to 18 are one kind: a page is drawn again only when a number made of what it shows changes, and there two
values share the same bits of it, or one is missing. The picture stays wrong until something else has the page drawn (seen:
8 seconds and more).

What the pull request's review found in this fork's own fixes: 02's took two keys 16 semitones apart for none, and 17's
looked at the bar shown only, while a weave by rhythm or pitch takes its notes from anywhere in the other pattern. Both
are as in the pull request now.

## Looked at, not for upstream

- Arrange, KNOB 4 at "-" went on showing "P1": already fixed upstream (`pat_none` is in the number there).
- Weave after a step is changed from the companion app: only this fork can change it from outside; an undo on the FM-1
  itself is drawn right.
- A held step's list: the header says "Step 4", then "Steps" as soon as something has it drawn again (PLAY), with the
  same list open. Not clear which of the two is meant; in this fork it stays "Step 4" (`list_title`).
- Large type: tulle's position mark touches the line above it, and in the SD card edition the mark of a lock touches a
  "no sample" in two lines. A pixel or two; the layout check of the tests names them.

## How they were found

A simulator command, `stale`, in a copy of upstream's code: on a screen that stands still it has everything drawn again and
counts the pixels that change. Run after every pause of 258 scripts (upstream's and this fork's); what is left with the
fixes in are highlights that fade, messages that go and things that move. 13 to 20 came from `tests/mirror/walk.py`: sessions of
random keys, knobs and pages, in which the app's picture and the FM-1's must be the same.
