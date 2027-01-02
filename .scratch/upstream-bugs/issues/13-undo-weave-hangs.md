# Undo of a sound whose track weaves hangs the firmware

Status: fixed upstream in v0.48
Pull request: https://github.com/charlesvestal/fm1-loom/pull/193 (merged)

**Steps, with the buttons alone:** track 3, EDIT, PRESET one on. ARP, SELECT to Weave, KNOB 1 one on (it weaves with a
track). HOME + REC (undo).
**Seen:** the simulator never comes back (it loops in `bpe_next`, under `track_crumb`); with this fork's code it crashed. Not
tried on a real FM-1.
**Cause:** `app/ui.c` 937, `do_undo`: the sound from before comes back, whose weave is off, but not `weave_apply`, which the
undo of a song does have (977). `seq.wv_always` still says that the track weaves, so `app/pages.c` 3431 asks for the name of
track -1 (`wv_from(trk) - 1`), and what is before the table of names is read as a text.
**Fix (tried):** `weave_apply(tr);` after `apply_aux(tr);`. Perhaps `track_crumb` should ask `wv_from(trk)` as well.
