# Players: the keys of four notes don't light, or stay lit

Status: fixed upstream in v0.48
Pull request: https://github.com/charlesvestal/fm1-loom/pull/193 (merged)

**Steps:** T2 (not a kit), ARP (Players), a key that plays note 63 (D#4) held; the same with 31, 95 and 127.
**Seen:** the key stays dark and the line says "held: -" (685 pixels wrong). Held first and let go, it can stay lit.
**Cause:** `app/pages.c` 8893–8896: `phys[i]` and `play_m[i]` go into the number one after the other. Both have the note at
the top bit, and there the second takes back what the first did.
**Fix (tried):** one `hash_u` of `phys[i] ^ (play_m[i] turned by 16 bits)`.
