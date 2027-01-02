# Header: the page keeps the name of the engine or player before

Status: fixed upstream in v0.48
Pull request: https://github.com/charlesvestal/fm1-loom/pull/193 (merged)

**Steps:** T4, ARP, KNOB 1 two on, SELECT three on (Players 3). SEL, then ALGORITHM two back (the player is "arp").
**Seen:** the page is called "Hold" with that player, the header still says "Players 3" (391 pixels wrong).
**Cause:** `app/pages.c` 1697, `draw_header`: the number has the page and the track's kind, not what `page_name_of` (1092)
also looks at: the engine, the player, whether the track plays slices.
**Fix (tried):** those three in the number with `ui.bar`.
