# Arrange: a mute isn't shown when the pattern's loop ends on an odd step

Status: fixed upstream in v0.48
Pull request: https://github.com/charlesvestal/fm1-loom/pull/193 (merged)

**Steps:** T1 with a pattern of 16 steps that loops from 1 to 5. HOME (Arrange), then the first black key.
**Seen:** the message says MUTED, the row of T1 stays bright (556 pixels wrong, 8 s later too).
**Cause:** `app/pages.c` 5735–5737: the mute is bit 16 of the number, and `lend << 16` is OR'd over it, so with an odd `lend`
it changes nothing.
**Fix (tried):** the pattern's length, loop start and end in a `hash_u` of their own.
