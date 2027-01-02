# Steps: only looking at a step's chord takes 64 steps of pattern memory

Status: fixed upstream in v0.48
Pull request: https://github.com/charlesvestal/fm1-loom/pull/193 (merged)

**Steps:** a new project, T2, hold the step 4, SEQ (its chord), let go, SEQ. Nothing was written.
**Seen:** the free pages of steps go from 80 to 79, and stay there.
**Cause:** `app/pages.c` 9053, `draw_step_chord`: it reads the step with `chord_step` (1190), which is for writing: it gives the
pattern a page.
**Fix (tried):** `pst()` of the same pattern and step, which only reads.
