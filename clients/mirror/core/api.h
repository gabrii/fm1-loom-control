/* SPDX-License-Identifier: MPL-2.0 */
/* The FM-1's screen, drawn here: what the app calls. One FM-1 at a time, one thread.
 * mir_reset on connecting; every message of the mirror's (LCP_MSG_MIRROR_INFO, _CHUNK, _TRACK_METERS, _DRUM_HITS, and
 * _STATE_BOUNDARY: another project) into mir_feed; then each frame mir_frame, whose list (gfx_list.h) has the bands that
 * changed, and mir_ask until it returns 0: each time the arguments of an LCP_CMD_WATCH to send. */
#pragma once
#include <stdint.h>
/* (apps that go through MIR_CORE_OF below need none of these by name) */
#if defined(MIR_JNI) || defined(MIR_TABLE)
#define API
#else
#define API __attribute__((used, visibility("default")))
#endif
enum { MIR_WAITING, MIR_RUNNING, MIR_OTHER };        /* OTHER: another firmware's values; the app does not fit it */

void mir_reset(void);
int mir_feed(int msg, const uint8_t *body, int n);   /* a message's bytes after its number; -> the state */
int mir_frame(uint32_t ms);                          /* the app's clock; -> the list's words */
const int16_t *mir_list(void);
int mir_ask(uint8_t *out);                           /* out: 16 bytes; -> how many are used */
uint8_t *mir_io(void);                               /* 256 bytes of the core's memory: where an app that cannot pass its own
                                                      * (the browser's) puts a message and finds what mir_ask says */
int mir_left(void);                                  /* in a browser, where a frame that is left halfway (guard.h) ends as a
                                                      * RuntimeError: to be called then, for mir_frame's answer */
int mir_waits(void);                                 /* a bit each band still waiting for its values */
int mir_build(void);                                 /* the build number of the firmware these pages are of (app.h SPOOL_BUILD) */

/* A made-up song on one of MIR_SAMPLES pages in a theme: th has its 24 words, low byte first (as LCP_MSG_THEME's). No FM-1
 * is needed, and what one sent is forgotten, as with mir_reset, which ends it. The next mir_frame has it, whole; mir_ask has
 * nothing to ask */
enum { MIR_SAMPLES = 3 };
int mir_sample(int pg, const uint8_t *th);           /* -> the state */

/* the same as a table: an app has the firmware's two editions (mir_std, mir_card), whose functions are called the same */
typedef struct {
    void (*reset)(void);
    int (*feed)(int msg, const uint8_t *body, int n);
    int (*frame)(uint32_t ms);
    const int16_t *(*list)(void);
    int (*ask)(uint8_t *out);
    int (*waits)(void);
    int build;
    int (*sample)(int pg, const uint8_t *th);
} mir_core_t;
extern const mir_core_t mir_std, mir_card;
