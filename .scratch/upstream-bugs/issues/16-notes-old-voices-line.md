# Notes: the line about the voices stays when the engine changes

Status: fixed upstream in v0.48
Pull request: https://github.com/charlesvestal/fm1-loom/pull/193 (merged)

**Steps:** T1 on engine 13 (`param 1 0 13`), EDIT, SELECT on to Notes. Hold EDIT and turn ALGORITHM one on (cane).
**Seen:** "one chord at a time, with a tail", which is the engine before's; it should be "up to 6 notes at once" (918 pixels).
**Cause:** `app/pages.c` 7859, `draw_play`: the number has the voice mode, not the engine.
**Fix (tried):** `p[TP_ENGINE] << 16` in it.
