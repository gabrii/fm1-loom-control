# Multisample: an instrument that isn't loaded says "reading" for ever (SD card edition)

Status: fixed upstream in v0.48
Pull request: https://github.com/charlesvestal/fm1-loom/pull/193 (merged)

**Steps:** a multi track, EDIT, its Instrument at a number where nothing was loaded (a lock can have one too).
**Seen:** the knob says "-", the picture "reading", and goes on saying it (seen for 8 seconds; nothing is being read).
**Cause:** `app/pages.c` 6603, `pic_multi`: any number but 0 that has no regions is taken for one on its way.
**Fix:** none tried. It has to tell a file that is being read from a number with none.
