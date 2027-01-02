# Slices: a knob's bar stays after an undo

Status: fixed upstream in v0.48
Pull request: https://github.com/charlesvestal/fm1-loom/pull/193 (merged)

**Steps:** a track that plays slices, with 5 of its own, EDIT, SELECT to Slices. Hold the third slice's key, OCT + (6 slices
now), let go. KNOB 1 one back, to slice 3. HOME + REC (undo).
**Seen:** the text says 3 of 5, the bar under it stays at 3 of 6 until the page is opened again.
**Cause:** `app/pages.c` 3402, `draw_knobs`: the number has each knob's value, not its `max`, which the bar's length is a part
of (3255).
**Fix (tried):** `h = hash_u(h, (uint32_t)k[i].max);`
