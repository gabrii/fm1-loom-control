# Engine: tartan on "cond" keeps the picture of the chord before

Status: fixed upstream in v0.48
Pull request: https://github.com/charlesvestal/fm1-loom/pull/193 (merged)

**Steps:** a track on tartan with Chord at "cond", EDIT (Engine), nothing playing. Give the conductor another chord by MIDI.
**Seen:** the picture stays that of the old chord (1,016 pixels wrong) until something else has the page drawn.
**Cause:** `app/pages.c` 7522, `draw_engine`: `seq.brain_chord`, its key and scale are not in the number for tartan.
**Fix (tried in this fork):** in `case EG_TARTAN`:
`h = hash_u(hash_u(h, seq.brain_chord), (uint32_t)seq.brain_key | (uint32_t)seq.brain_scale << 8);`
