# WEAVE track: the pattern's number stays when another empty one is chosen

Status: fixed upstream in v0.48
Pull request: https://github.com/charlesvestal/fm1-loom/pull/193 (merged)

**Steps:** track WEAVE, SEQ, KNOB 1 three on.
**Seen:** the page still has the number of the pattern before (43 pixels wrong).
**Cause:** `app/pages.c` 6087, `draw_weave_steps`: the number has the pattern's steps and length, not which one it is.
**Fix (tried):** the scene's `weave` in bits 27 to 31.
