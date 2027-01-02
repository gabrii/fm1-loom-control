# ARP's Weave page: a step written on it isn't shown

Status: fixed upstream in v0.48
Pull request: https://github.com/charlesvestal/fm1-loom/pull/193 (merged)

**Steps:** T1, a step held (the key 15), ARP, the fifth black key, the step let go. In a simulator script: `trick 1 1 11 porta 1`,
`turn ALGO -2 20`, `key w14 down`, `tap ARP`, `tapkey b4`, `key w14 up`.
**Seen:** the step's column stays as it was (200 pixels wrong).
**Cause:** `app/pages.c` 9479, `draw_weave`: `hash_pat` has the patterns' settings and pages, not the notes in the steps.
**Fix (tried):** the 16 steps of the bar shown, of both patterns, in the number (`hash_bytes`).
