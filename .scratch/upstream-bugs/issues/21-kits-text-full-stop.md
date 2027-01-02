# Players on a kit track: the text's full stop is cut off

Status: fixed upstream in v0.48

**Steps:** a synth track, ARP (the Players page), then NEW PROJECT: the page stays, on track 1, a kit.
**Seen:** "Kits play sounds, not notes, so they have no player" without its full stop, in small and in large type. The
simulator says so itself ("LAYOUT CLIPPED").
**Where:** `draw_players` in `app/pages.c`, `S_KITS_PLAY_SOUNDS_NOT_NOTES_SO_THEY_HAVE_NO` in `tools/gen_cards.py`.
**Fix:** a shorter text, for example "Kits play sounds, not notes: no player."
