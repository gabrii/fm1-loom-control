# Debug page: voices and peak load can stay at an old number

Status: fixed upstream in v0.48
Pull request: https://github.com/charlesvestal/fm1-loom/pull/193 (merged)

Development builds only: a release has no Debug page.

**Steps:** GLO, SELECT to Debug, play a note, let go.
**Seen:** "voices 1 of 16" stays.
**Cause:** `app/pages.c` 9395: the values are OR'd into `0x57A00`, which has some of their bits set already.
**Fix (tried):** `hash_tag2(0x57Au, ...)`.
