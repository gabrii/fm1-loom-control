# Slices: the name of a missing sample stays when the knob goes to another missing one

Status: fixed upstream in v0.48
Pull request: https://github.com/charlesvestal/fm1-loom/pull/193 (merged)

**Steps:** a slice track on a user sample that isn't there, its steps locked to another one, playing, the Slices page. Turn
Sample to a third that is missing too.
**Seen:** the picture still has the old name (1,433 pixels wrong).
**Cause:** `app/pages.c` 7263, `slv_make`: returns 0 for every sample that is missing.
**Fix (in this fork):** the number starts from the sample's index: `h = (uint32_t)(v->idx = smp_index(…));`
