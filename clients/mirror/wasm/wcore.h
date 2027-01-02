/* SPDX-License-Identifier: MPL-2.0 */
/* The mirror's core out of a release's .wasm file, in wasm3 (../wasm3), for the apps of another version: the functions of core/api.h.
 * Each core has its own state; one thread at a time calls it.
 * A call gives -1 once the file has failed: a trap where there is none to be, no memory, a list that it hasn't. It gives nothing else
 * from then on, and is to be closed. (A frame that the core itself leaves halfway, core/guard.h, is a trap too, and no failure) */
#pragma once
#include <stddef.h>
#include <stdint.h>
typedef struct wcore wcore_t;
wcore_t *wcore_open(const uint8_t *file, size_t n);  /* copies the file; 0: no core, or one with other functions */
void wcore_close(wcore_t *w);
void wcore_reset(wcore_t *w);
int wcore_feed(wcore_t *w, int msg, const uint8_t *body, int n);
int wcore_frame(wcore_t *w, uint32_t ms, const int16_t **list);   /* the list: the core's own, until the next call */
int wcore_ask(wcore_t *w, uint8_t out[16]);
int wcore_waits(wcore_t *w);
