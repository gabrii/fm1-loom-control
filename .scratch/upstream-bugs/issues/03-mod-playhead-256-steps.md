# Lanes: the playhead of a MOD pattern of 256 steps moves on every second step only

Status: fixed upstream in v0.48
Pull request: https://github.com/charlesvestal/fm1-loom/pull/193 (merged)

**Steps:** a MOD pattern of 256 steps in the scene, the MOD track, SEQ (Lanes), PLAY.
**Seen:** over 60 steps the picture moved 30 times; 60 times with 128 steps.
**Cause:** `app/pages.c` 9633: `len << 12` with 256 is bit 20, where `pos + 1` begins. (`pos + 1` also runs into `bar << 28`.)
**Fix (tried):** the length and the position in a `hash_u` of their own (then 56 times: 256 steps are more than there are
pixels, so some steps look the same).
