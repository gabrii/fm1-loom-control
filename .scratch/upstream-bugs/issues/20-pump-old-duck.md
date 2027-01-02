# LFO on "pump": opened again just after a hit, the curve shows a dip that wasn't so long

Status: fixed upstream in v0.48
Pull request: https://github.com/charlesvestal/fm1-loom/pull/193 (merged)

**Steps:** T1's LFO on pump, away with SEL, a key of the kick, LFO at once.
**Seen:** a flat dip of some 25 pixels at the right of the curve, for the time the page was not there. Hardly seen.
**Cause:** `app/pages.c` 8722, `duck_trace`: all the time since the last drawing gets the value of now.
**Fix (tried):** more than 8 steps since the last drawing: the curve starts anew.
