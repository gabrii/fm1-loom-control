/* SPDX-License-Identifier: MPL-2.0 */
/* The platform under the pages in the app: a clock and what the FM-1 said of itself. The rest of fm1-base's contract
 * (plat.h) is only declared: the code that calls it (input, sound, saving) is never reached, and left out */
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "plat.h"
#include "app.h"
#ifndef APP_VERSION
#define APP_VERSION "MIRROR"
#endif
#if !defined MIR_PLAY && !defined MIR_STEPS && !defined MIR_APP   /* (the tests' draw all of the FM-1's screen, to compare it) */
#define MIR_APP                                      /* the app's: only the page itself, its messages and its hints, in one line
                                                      * of 480. The header, the knobs and the lists are the app's own */
#endif
#define section(x) unused                            /* (the FM-1's memory regions) */
static uint32_t mir_ms;                              /* the FM-1's clock, now */
uint32_t plat_ms(void) { return mir_ms; }
static inline void lcd_sync(void) {}
static inline void lcd_blit(uint32_t x, uint32_t y, uint32_t w, uint32_t h, const uint16_t *px)
{
    (void)x, (void)y, (void)w, (void)h, (void)px;
}
static void lcd_fill(uint32_t x, uint32_t y, uint32_t w, uint32_t h, uint16_t c);
/* the screen reader's voice, and the Bluetooth device's names (the FM-1's own) */
#define ANN_NOW 1u
#define ANN_KEEP 2u
#define ANN_MAX 160u
static int ann_on(void) { return 0; }
static int ann_where(void) { return 0; }
#define ann_say(a, b, f) ((void)0)
#define ann_later(s, f, q, n) ((void)0)
#define ann_tick(n) ((void)0)
static const uint8_t plat_host_exact = 0;
#include "btdev.h"
#if FM1B_CARDS                                       /* the SD card edition: its card is the FM-1's */
#include "mapp.h"
#include "cards/cards.h"
static const cs_ent_t *cse_slot[CS_NSLOT];
static const cs_chunks_t *csc_slot[CS_NSLOT];
static void cs_mkdirs(void) {}
static int csm_give_up_all(void) { return 0; }
int cse_chunks_dump(int j, int want, uint32_t *o, int max);
static int pack_path(const char *src, int codec, char *o) { return (void)src, (void)codec, (void)o, -1; }
static const char *tab_path(const char *name) { return name; }
#endif
