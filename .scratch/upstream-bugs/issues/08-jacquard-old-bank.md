# Engine: jacquard on a user table keeps the picture of the bank before

Status: fixed upstream in v0.48
Pull request: https://github.com/charlesvestal/fm1-loom/pull/193 (merged)

**Steps:** a user bank loaded, a track on jacquard with Table at U1, EDIT (Engine). Load another bank over USB.
**Seen:** the table's name changes, its picture doesn't (10,644 pixels wrong) until the page is opened again.
**Cause:** `app/pages.c` 7522, `draw_engine`: the number for jacquard has the four knobs, not the bank (`smp_gen`).
**Fix (tried in this fork):** `case EG_JACQUARD: h = hash_u(h, smp_gen); break;`
