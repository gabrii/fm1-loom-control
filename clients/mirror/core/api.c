/* SPDX-License-Identifier: MPL-2.0 */
/* What the app calls (mirror.h of the app's side: clients/mirror/core/api.h), and which chunks to watch */
#include "api.h"
#include "mirror.h"
#include "guard.h"

#define NOTRACE __attribute__((no_sanitize("coverage")))
#define SLOTS_MAX 127u
#define ASK_AGAIN_MS 700u                            /* asked, not come: asked again */
#define ASKS_MAX 28u                                 /* a frame's requests, 20 bytes each at most: the FM-1 takes 648 at once
                                                      * and drops the rest (base/bsp/chip/usb.c FELUCCA_SX_IN) */
#define READS_MAX 3000000u                           /* a frame's: a loop that finds no end */
#define LET_GO_MS 1500u                              /* not read for so long, still changing: watched no more */

#define TURN_MS 150u                                 /* the next chunks whose turn it is (HELD) */
#define TURN 8u

/* What the pages one press away will need is asked for ahead: the sound, the locks, the pattern and its steps of the bar
 * shown, of the track shown and the next one. A few at a time, each time the link has been quiet for a while (it is dropped
 * for what a page asks for); more than that costs the FM-1 more messages than it saves waits */
#define AHEAD 12u
#define QUIET_MS 300u

#define KEPT(c) ((c) >= MIR_SMPS)                    /* (a sample's: the same until smp_gen moves, watched or not) */
static uint8_t sh[(MIR_PROJ + 1u) * MIR_CH];         /* the live values as sent: put back before each frame (the draws
                                                      * write over some, as the FM-1's own do) */
static uint8_t got[MIR_N];                           /* 1: here (and watched, or KEPT) */
/* Here as it was when it was last watched: a page that comes back is drawn from these at once, while they are asked for
 * again, and then what has changed since. (Not after another project, or another sound on the track, whose old one would
 * be drawn for a moment: forget) */
#define OLD 3
/* A sample's outline and a wavetable's waves, some 600 bytes: a page doesn't wait for them, they fill in as they come (flat
 * till then: blank) */
#define FILLS(c) (((c) >= MC_COLL && (c) <= MC_COLH_LAST) || (c) >= MIR_WAVES)
/* A pattern of more than 100 steps or so is more than there are slots, and Steps looks through all of it (for the notes
 * that last into the bar shown). Then the steps of its other bars take turns: HELD ones are here, but not watched, and
 * asked for again some at a time; at once after one has changed, as the others may have with it (ROTATE, an undo): those
 * are HELD_OLD until they came again. The bar shown and all that is no step keep their slots, unless those alone are too
 * many (more locks on the bar than slots): then the pattern store's others take turns too */
#define HELD 2
#define HELD_OLD 4
#define IS_HELD(c) (got[c] == HELD || got[c] == HELD_OLD)
#define IN_PATS(c) ((c) >= MIR_PATS && (c) < MIR_LOCKS)
#define IN_STEPS(c) ((c) >= MIR_PATS + MIR_CHUNKS(offsetof(patterns_t, page)) && (c) < MIR_PATS + offsetof(patterns_t, weave) / MIR_CH)
static uint8_t any_held;                             /* (something may be HELD) */
static uint32_t nheld, held_old, turn_at, turn_ms, edit_ms;   /* (held_old: of the nheld; edit_ms: when one had changed) */
static uint32_t busy_ms;                             /* when something was last on its way */
/* A message may be lost, and the FM-1 sends a value again only when it changes. So now and then its slots are compared
 * with what came for them: its clock's answer (LCP_MSG_MIRROR_INFO) has the sums of both. (Messages keep their
 * order: with nothing asked for since the question, both are of the same moment.) Its slots as far as is known here are
 * in controller.c's own table, which nothing else uses in the app */
#define CHECK_MS 2000u
#define ANSWER_MS 500u                               /* (not come in so long: lost too) */
static uint32_t check_ms;                            /* when it was last asked */
static uint8_t checking, tries;                      /* (and nothing since); how many before it had no answer */
static uint8_t check_at;                             /* 2 .. 9: the question, and which seven bits of a sum: others each time (one
                                                      * loss in 128 leaves the same seven) */
static uint8_t gen;                                  /* the project loaded: its number, as a snapshot begins with it */
static uint8_t page;                                 /* todo is what a page waits for (0: asked ahead) */
static uint8_t slot_of[MIR_N];                       /* its slot + 1, 0 not watched */
static uint32_t read_ms[MIR_N];                      /* when a draw last read it (0 never) */
static struct { uint16_t chunk; uint32_t asked; } slot[SLOTS_MAX];
static uint16_t todo[SLOTS_MAX];                     /* chunks to ask for, in order */
static uint32_t ntodo, nslots, clock_off, app_ms, drew_ms, nasks;
static int state;                                    /* MIR_* */
static uint8_t tracing, miss;
static uint8_t band_open;                            /* a bit a band that waits for something */
static uint16_t level[NTRK];                         /* the tracks' levels, as the last message had them */
#ifdef MIR_PLAY
static const uint16_t *exact;                        /* (the tests: not rounded, each frame's) */
static const uint8_t *flash;                         /* (and the kit's pads as lit as the FM-1's) */
#else
#define exact ((const uint16_t *)0)
#define flash ((const uint8_t *)0)
#endif
static uint32_t reads_n, old_n, edited;              /* (old_n: of the reads, the OLD ones; edited: on the screen, HELD_OLD) */
static uint16_t reads[1024];                         /* the chunks read by this frame's draws */
static uint8_t reading[MIR_N];
/* What each band (draw_all) was drawn from, a bit a byte of a chunk. A page draws a band again when a few values that it
 * checks have moved; on the FM-1 the rest moves with those, here it can come a message later. So of each band: the bytes
 * its drawing read, and those it reads when it has nothing to draw, its check. One that comes changed and is only
 * drawn from has the band drawn again (stale) */
#define BANDS 5
#define BYTES ((1u << MIR_CH) - 1u)
static uint32_t drawn[BANDS][MIR_SMPS], checked[BANDS][MIR_SMPS];
static uint32_t cur[MIR_SMPS];                       /* the bytes the band being drawn has read so far */
static uint16_t curs[MIR_SMPS];                      /* its chunks */
static uint32_t curs_n;
static uint8_t stale;                                /* a bit a band */
static uint32_t band_ms[BANDS];                      /* when each last drew */
static uint32_t nreads;

/* ---- the reads (every load of the pages' code, clang's trace-loads) */
static uintptr_t run_lo, run_hi, lock_a, lock_step, gath_lo, gath_hi;
static uint8_t run_by[MIR_NRUN];                     /* the runs by their address */
static uint32_t nrun;
NOTRACE static void runs_sort(void)
{
    nrun = MIR_NRUN - 2u;
    for (uint32_t i = 0; i < nrun; i++) {
        uint32_t k = i;
        for (; k && (uintptr_t)MIR_RUN[run_by[k - 1u]].p > (uintptr_t)MIR_RUN[i].p; k--)
            run_by[k] = run_by[k - 1u];
        run_by[k] = (uint8_t)i;
    }
    gath_lo = ~(uintptr_t)0, gath_hi = 0;
    for (uint32_t g = 0; g < MIR_NG; g++) {
        const uintptr_t a = (uintptr_t)MIR_G[g].p, e = a + (uintptr_t)MIR_G[g].step * MIR_G[g].n;
        gath_lo = a < gath_lo ? a : gath_lo, gath_hi = e > gath_hi ? e : gath_hi;
    }
    lock_a = (uintptr_t)synth_locks(SY, 0), lock_step = (uintptr_t)synth_locks(SY, 1) - lock_a;
    run_lo = (uintptr_t)MIR_RUN[run_by[0]].p;
    run_hi = (uintptr_t)MIR_RUN[run_by[nrun - 1u]].p + MIR_RUN[run_by[nrun - 1u]].n;
}
NOTRACE static void read_chunk(uint32_t c)
{
    if (!got[c] && !FILLS(c))
        miss = 1;
    if (!reading[c] && reads_n < sizeof reads / sizeof reads[0]) {
        reading[c] = 1;
        reads[reads_n++] = (uint16_t)c;
    }
}
/* n bytes from byte o on of the run or structure whose chunks start at c */
NOTRACE static void read_bytes(uint32_t c, uint32_t o, uint32_t n)
{
    c += o / MIR_CH, o %= MIR_CH;
    read_chunk(c);
    if (!cur[c] && curs_n < sizeof curs / sizeof curs[0])
        curs[curs_n++] = (uint16_t)c;
    cur[c] |= ((1u << n) - 1u) << o & BYTES;
    if (o + n > MIR_CH)
        read_bytes(c + 1u, 0, o + n - MIR_CH);
}
NOTRACE static void turn_next(void);
NOTRACE static void band_read(int bd, int full, int drew)   /* band's reads, as it returned (-1: nobody's) */
{
    if (full)
        memset(drawn[bd], 0, sizeof drawn[bd]);
    for (uint32_t i = 0; i < curs_n; i++) {
        if (bd >= 0)
            *(drew ? &drawn[bd][curs[i]] : &checked[bd][curs[i]]) |= cur[curs[i]];
        cur[curs[i]] = 0;
    }
    curs_n = 0;
    turn_next();
}
int mir_need_smp(int i)
{
    if (tracing)
        read_chunk(MIR_SMPS + (uint32_t)i);
    return i;
}
static void mir_wait(void) { miss = 1; }
static void gl_full(void) { mir_leave(); }
static int mir_grains(int32_t *pos, uint8_t *lvl, uint32_t n)
{
    const smp_t *sm = smp_get(smp_shown(inst_trk()));
    int k = 0;
    for (; k < MIR_GRAINS && k < (int)n && sm && mir_lv.grain[k][1]; k++)
        pos[k] = (int32_t)(((float)mir_lv.grain[k][0] + 0.5f) * (float)sm->n / (float)SLV_W), lvl[k] = mir_lv.grain[k][1];
    return k;
}
NOTRACE static void mir_held(uint32_t m[4]) { memcpy(m, sh + MC_HELD * MIR_CH, sizeof play_m); }
/* (a sample's chunks: where they are kept here) */
NOTRACE static uint32_t mir_smp_at(uint32_t i, uint8_t **p)
{
    if (i >= MIR_WAVES)
        *p = (uint8_t *)mir_wave[(i - MIR_WAVES) / MIR_WTC] + (i - MIR_WAVES) % MIR_WTC * MIR_CH;
    else if (i >= MIR_CUTS)
        *p = mir_cut[(i - MIR_CUTS) / MIR_CHUNKS(MIR_CUTB)] + (i - MIR_CUTS) % MIR_CHUNKS(MIR_CUTB) * MIR_CH;
    else
        *p = (uint8_t *)&mir_smp[i - MIR_SMPS];
    const uint32_t o = i >= MIR_WAVES ? MIR_WAVEB - (i - MIR_WAVES) % MIR_WTC * MIR_CH
                     : i >= MIR_CUTS ? MIR_CUTB - (i - MIR_CUTS) % MIR_CHUNKS(MIR_CUTB) * MIR_CH : MIR_CH;
    return o < MIR_CH ? o : MIR_CH;
}
#ifdef MIR_PLAY
#ifdef __APPLE__
extern const char data_seg[] __asm("segment$start$__DATA");
#else
extern const char data_seg[] __asm("__dso_handle") __attribute__((visibility("hidden")));   /* (crtbeginS.o's, first in .data) */
#endif
API uintptr_t mir_seen[4096];                        /* (reads of what no chunk has: tests/mirror/run.py names them) */
/* the parts of the FM-1's structures that each side has for itself: the ink, the theme, the drawing's checks, pointers */
static const struct { const void *p; uint32_t n; } OWN[] = {
    {&ui.k_n, 6}, {&ui.th, sizeof ui.th}, {&ui.bd, sizeof ui.bd}, {&ui.mr0, sizeof ui.mr0}, {&ui.frame, sizeof ui.frame},
    {&ui.k_tp, sizeof ui.k_tp}, {&ui.mdr, 1}, {ui.sig, sizeof ui.sig}, {&seq.P, sizeof seq.P}, {&seq.par, sizeof seq.par},
};
API uint32_t mir_stats[2];                           /* frames left halfway, the most reads of one */
NOTRACE static void read_unknown(uintptr_t a)
{
    if (a - (uintptr_t)cv_px < sizeof cv_px || a - (uintptr_t)gl < sizeof gl || a < (uintptr_t)data_seg || a - (uintptr_t)data_seg > 1u << 21)
        return;                                      /* (the canvas, the list; constants, the stack) */
    for (uint32_t i = 0; i < sizeof OWN / sizeof OWN[0]; i++)
        if (a - (uintptr_t)OWN[i].p < OWN[i].n)
            return;
    uint32_t h = (uint32_t)(a * 2654435761u) >> 20;
    for (int k = 0; k < 64 && mir_seen[h] != a; k++, h = (h + 1u) & 4095u)
        if (!mir_seen[h]) {
            mir_seen[h] = a;
            return;
        }
}
#else
#define read_unknown(a) ((void)0)
#endif
NOTRACE static void read_other(uintptr_t a)          /* (none of the FM-1's values) */
{
    if (!mir_mine(a))
        mir_leave();
    read_unknown(a);
}
/* Where each two bytes of the FM-1's values belong, found once: most reads are of a byte that this band has read before,
 * or of the core's own (texts, the canvas, the list). 0 its own, PLACE_SLOW both bytes are not in one chunk (read_slow finds
 * out), else the chunk's number + 1, then half the place in it in four bits */
#define PLACE_SLOW 0xFFFFu
#define PLACES (1u << 16)
_Static_assert(((MIR_SMPS + 1u) << 4 | 15u) < PLACE_SLOW && MIR_CH <= 32u, "a place in 16 bits");
static uint16_t place[PLACES];
static uintptr_t place_lo;
NOTRACE static void place_put(const uint8_t *p, uint32_t c, uint32_t o, uint32_t n)   /* n bytes of chunk c, from its byte o on */
{
    const uintptr_t a = (uintptr_t)p - place_lo;
    for (uint32_t i = 0; i < n; i++) {
        const uintptr_t w = (a + i) >> 1;
        const uint16_t v = (uint16_t)((c + 1u) << 4 | (o + i) >> 1);
        if (w >= PLACES)
            return;
        if ((a + i) & 1u)
            place[w] = (uint16_t)((o + i) & 1u && place[w] == v ? v : PLACE_SLOW);
        else
            place[w] = (uint16_t)((o + i) & 1u || i + 1u == n ? PLACE_SLOW : v);
    }
}
NOTRACE static void places(void)
{
    const uintptr_t at[] = {run_lo, gath_lo, lock_a, (uintptr_t)&proj, (uintptr_t)&pats, (uintptr_t)mir_cut, (uintptr_t)mir_wave};
    place_lo = ~(uintptr_t)1;
    for (uint32_t i = 0; i < sizeof at / sizeof *at; i++)    /* (all that read_slow knows: nothing of the FM-1's is before it) */
        if (at[i] < place_lo)
            place_lo = at[i] & ~(uintptr_t)1;
    memset(place, 0, sizeof place);
    for (uint32_t c = 0; c < MIR_SMPS; c++)
        if (!MIR_GATHERED(c)) {
            uint8_t *p;
            const uint32_t n = mir_at(c, &p);
            place_put(p, c, 0, n);
        }
    for (uint32_t g = 0; g < MIR_NG; g++)            /* (over what they are part of) */
        for (uint32_t j = 0; j < MIR_G[g].n; j++)
            place_put((const uint8_t *)MIR_G[g].p + j * MIR_G[g].step, MIR_G[g].at + j / MIR_G[g].k, j % MIR_G[g].k * MIR_G[g].h, MIR_G[g].h);
}
/* and the reads of this band: the same again says nothing new (a tag each byte: the band's turn, how many bytes) */
#define SEEN (3u << 16)
static uint8_t seen[SEEN], turn = 1;
NOTRACE static void turn_next(void)
{
    if (++turn == 64u) {
        memset(seen, 0, sizeof seen);
        turn = 1;
    }
}
__attribute__((noinline)) NOTRACE static void read_slow(uintptr_t a, uint32_t n);
__attribute__((noinline)) NOTRACE static void read_new(uintptr_t a, uint32_t n);
__attribute__((noinline)) NOTRACE static void read_many(void)
{
    if (tracing)                                     /* (else no frame to leave) */
        mir_leave();
}
__attribute__((always_inline)) NOTRACE static inline void read_at(uintptr_t a, uint32_t n)
{
    if (++nreads > READS_MAX)
        read_many();
#ifndef MIR_PLAY
    if (MIR_OWN(a))                                  /* (the most of them: letters, tables, the stack) */
        return;
#endif
    if (!tracing)
        return;
    const uintptr_t x = a - SEEN_LO;
    const uint8_t tag = (uint8_t)(turn << 2 | (n > 2u) << 1 | (n == 2u || n > 4u));
    if (x < SEEN && n <= 8u) {
        if (seen[x] == tag)
            return;
        seen[x] = tag;
    }
    read_new(a, n);
}
NOTRACE static void read_new(uintptr_t a, uint32_t n)
{
    const uintptr_t w = (a - place_lo) >> 1;
#ifndef MIR_PLAY                                     /* (the tests name what no chunk has) */
    if (MIR_OWN(a) || a - (uintptr_t)gl < sizeof gl || a - (uintptr_t)cv_px < sizeof cv_px)
        return;
#endif
    if (w < PLACES - 8u) {
        const uint32_t v = place[w];
#ifndef MIR_PLAY
        if (!v && a < IMAGE_HI)
            return;
#endif
        if (v != PLACE_SLOW && v && (n == 1u || !(a & 1u)) && (n <= 2u || place[w + n / 2u - 1u] == v + n / 2u - 1u)) {
            const uint32_t c = (v >> 4) - 1u, at = (v & 15u) * 2u + (a & 1u), m = ((1u << n) - 1u) << at;
            if ((cur[c] & m) != m)
                read_bytes(c, at, n);
            return;
        }
    }
    read_slow(a, n);
}
NOTRACE static void read_slow(uintptr_t a, uint32_t n)
{
    uintptr_t o;
    if ((o = a - (uintptr_t)&proj) < sizeof proj) {
        read_bytes(MIR_PROJ, (uint32_t)o, n);
        return;
    }
    if ((o = a - gath_lo) < gath_hi - gath_lo)       /* (the lanes, the sequencer's tracks: a few bytes of each) */
        for (uint32_t g = 0; g < MIR_NG; g++) {
            const uintptr_t q = a - (uintptr_t)MIR_G[g].p, j = q / MIR_G[g].step;
            if (j < MIR_G[g].n && q - j * MIR_G[g].step < MIR_G[g].h) {
                const uint32_t in = (uint32_t)(q - j * MIR_G[g].step), k = MIR_G[g].k;
                read_bytes(MIR_G[g].at + (uint32_t)j / k, (uint32_t)j % k * MIR_G[g].h + in, in + n <= MIR_G[g].h ? n : MIR_G[g].h - in);
                if (in + n <= MIR_G[g].h)
                    return;
                break;                               /* (and what is after it) */
            }
        }
    if ((o = a - (uintptr_t)&pats) < sizeof pats) {
        read_bytes(MIR_PATS, (uint32_t)o, n);
        return;
    }
    if ((o = a - (uintptr_t)mir_cut) < sizeof mir_cut) {
        read_chunk(MIR_CUTS + (uint32_t)(o / MIR_CUTB * MIR_CHUNKS(MIR_CUTB) + o % MIR_CUTB / MIR_CH));
        return;
    }
    if ((o = a - (uintptr_t)mir_wave) < sizeof mir_wave) {
        read_chunk(MIR_WAVES + (uint32_t)(o / MIR_WAVEB * MIR_WTC + o % MIR_WAVEB / MIR_CH));
        return;
    }
    if ((o = a - lock_a) < lock_step * NTRK) {
        const uintptr_t k = o % lock_step;
        if (k >= SYNTH_NLOCK)
            read_other(a);
        else
            read_bytes(MIR_LOCKS + (uint32_t)(o / lock_step) * MIR_CHUNKS(SYNTH_NLOCK), (uint32_t)k, n);
        return;
    }
    if (a < run_lo || a >= run_hi) {
        read_other(a);
        return;
    }
    uint32_t lo = 0, hi = nrun;                      /* the last run that starts at a or before */
    while (hi - lo > 1u) {
        const uint32_t m = (lo + hi) / 2u;
        if ((uintptr_t)MIR_RUN[run_by[m]].p <= a)
            lo = m;
        else
            hi = m;
    }
    const mir_run_t *r = &MIR_RUN[run_by[lo]];
    if ((o = a - (uintptr_t)r->p) < r->n) {
        read_bytes(r->at, (uint32_t)o, o + n <= r->n ? n : (uint32_t)(r->n - o));
    } else
        read_other(a);
}
#define LOAD(n) NOTRACE __attribute__((used)) void __sanitizer_cov_load##n(void *p) { read_at((uintptr_t)p, n); }
LOAD(1) LOAD(2) LOAD(4) LOAD(8) LOAD(16)
/* a copy, a comparison (trace.h): their reads, then the work (small ones: a loop does) */
NOTRACE static void read_all(const void *s, size_t n)
{
    if (tracing)
        for (size_t o = 0; o < n; o += 4)
            read_at((uintptr_t)s + o, n - o < 4 ? (uint32_t)(n - o) : 4u);
}
NOTRACE void *mir_copy(void *d, const void *s, size_t n)
{
    uint8_t *o = d;
    const uint8_t *p = s;
    read_all(s, n);
    if (o <= p)
        for (size_t i = 0; i < n; i++)
            o[i] = p[i];
    else
        while (n--)
            o[n] = p[n];
    return d;
}
NOTRACE int mir_differ(const void *a, const void *b, size_t n)
{
    const uint8_t *p = a, *q = b;
    read_all(a, n), read_all(b, n);
    for (; n--; p++, q++)
        if (*p != *q)
            return *p - *q;
    return 0;
}

/* ---- the list */
static void lcd_fill(uint32_t x, uint32_t y, uint32_t w, uint32_t h, uint16_t c)
{
    gl_begin(w, h, c);
    gl_blit(x, y);
}

/* ---- the chunks */
NOTRACE static void blank(uint32_t c)
{
    uint8_t *p;
    const uint32_t n = mir_at(c, &p);
    memset(p, 0, n);
}
NOTRACE static void forget(uint32_t from, uint32_t to)
{
    for (; from < to; from++)
        if (got[from] == OLD && !slot_of[from]) {
            got[from] = 0;
            if (FILLS(from))
                blank(from);
        }
}
NOTRACE static void chunk_put(uint32_t i, const uint8_t b[MIR_CH])
{
    uint8_t *p;
    if (i < MIR_SMPS) {
        const uint8_t *was = sh + i * MIR_CH;
        uint32_t n = MIR_CH, moved = got[i] ? 0 : BYTES;
        if (i >= MIR_PROJ)
            n = mir_at(i, &p), was = p;
        for (uint32_t k = 0; k < n; k++)
            moved |= (uint32_t)(was[k] != b[k]) << k;
        if (got[i] == 1 && i >= MIR_PROJ && i < MIR_PATS && __builtin_popcount(moved) >= 4) {
            const uint32_t o = (i - MIR_PROJ) * MIR_CH, at = o < offsetof(settings_t, trk) ? 0 : o - offsetof(settings_t, trk),
                           t = at / sizeof(trk_t), from = offsetof(settings_t, trk) + t * sizeof(trk_t);
            forget(MIR_PROJ + from / MIR_CH, MIR_PROJ + MIR_CHUNKS(from + sizeof(trk_t)));   /* (no knob does that: a sound loaded) */
        } else if (got[i] == 1 && i >= MIR_PATS && i < MIR_LOCKS && __builtin_popcount(moved) >= 10)
            forget(MIR_PATS, MIR_LOCKS);             /* (nor a step: a pattern pasted, cleared) */
        for (int k = 0; k < BANDS; k++)
            stale |= (uint8_t)(((moved & drawn[k][i] & ~checked[k][i]) != 0) << k);
        if (moved && (got[i] == 1 || got[i] == HELD) && IN_PATS(i)) {   /* (HELD_OLD: the same edit) */
            edit_ms = app_ms;
            for (uint32_t c = MIR_PATS; c < MIR_LOCKS; c++)
                got[c] = got[c] == HELD ? HELD_OLD : got[c];
        }
    }
    if (i < MIR_PROJ)
        memcpy(sh + i * MIR_CH, b, MIR_CH);
    if (MIR_GATHERED(i))
        mir_gather(i, (uint8_t *)b, 1);
    else {
        const uint32_t n = mir_at(i, &p);
        memcpy(p, b, n);
    }
    got[i] = 1;
    if (KEPT(i))
        stale |= 1u << 1;
}
NOTRACE static void res_there(uint32_t has)           /* what the FM-1's resource region has (its installer writes it) */
{
    static uint32_t had = 3;
    if (has == had)
        return;
    res_load();
    if (!(has & 1u))
        loom_l = LFONT_M.data = 0;
    if (!(has & 2u))
        synth_wt = 0;
    had = has;
    memset(ui.sig, 0, sizeof ui.sig);
}
/* c's value is on the screen: read just now, or by a band's last drawing */
NOTRACE static int shown(uint32_t c)
{
    if (read_ms[c] == app_ms)
        return 1;
    for (int k = 0; k < BANDS && c < MIR_SMPS; k++)
        if (drawn[k][c] && read_ms[c] >= band_ms[k])
            return 1;
    return 0;
}
NOTRACE static int in_pats(uint32_t c, const void *p, uint32_t n)   /* chunk c has some of these n bytes of pats */
{
    const uint32_t o = (uint32_t)((uintptr_t)p - (uintptr_t)&pats);
    return o < sizeof pats && c >= MIR_PATS + o / MIR_CH && c <= MIR_PATS + (o + n - 1u) / MIR_CH;
}
NOTRACE static int is_edited(uint32_t c)             /* what Steps edits: the pattern's settings (its length), the bar shown */
{
    const int t = sel_trk();
    return is_seqt(t) && (in_pats(c, tpat(t), sizeof(tpat_t)) || in_pats(c, pst(tpat(t), ui.bar * 16), 16u * sizeof(step_t)));
}
NOTRACE static int can_hold(uint32_t s)              /* slot s's chunk may wait for its turn: 2 a step, 1 if it must */
{
    const uint32_t c = slot[s].chunk;
    return c < MIR_N && IN_PATS(c) && got[c] == 1 && !is_edited(c) ? 1 + IN_STEPS(c) : 0;
}
/* slot s may be taken: nobody's, a sample's that is here, one of a page left. For a page also one still on its way that no
 * page waits for any more (which drops it on the FM-1), not for what is asked ahead */
NOTRACE static int is_free(uint32_t s)
{
    const uint32_t c = slot[s].chunk;
    return c >= MIR_N || (got[c] == 1 ? KEPT(c) || ((!read_ms[c] || app_ms - read_ms[c] > LET_GO_MS) && !shown(c)) : page && read_ms[c] != app_ms && !shown(c));
}
NOTRACE static void slot_free(uint32_t s)
{
    if (slot[s].chunk < MIR_N) {
        slot_of[slot[s].chunk] = 0;
        if (!KEPT(slot[s].chunk) && got[slot[s].chunk])
            got[slot[s].chunk] = OLD;
    }
    slot[s].chunk = 0xFFFFu;
}
NOTRACE static void let_go(uint32_t s)               /* (and the FM-1 is told to: mir_ask) */
{
    slot_free(s);
    slot[s].chunk = MIR_N;
}
NOTRACE static void live_back(void)
{
    uint8_t *p;
    for (uint32_t i = 0; i < MIR_G0; i++)
        if (got[i]) {
            const uint32_t n = mir_at(i, &p);
            memcpy(p, sh + i * MIR_CH, n);
        }
#ifdef MIR_APP                                       /* (the app shows the lists and the questions itself: here the page under them) */
    lst.open = lst.bt = ui.ask = 0;
#if LOOM_CARD
    cfb.on = 0;
#endif
#endif
    if (got[MC_MOD] == OLD) {                        /* (a pump's record keeps what it is given: not the duck there was when
                                                      * the page was left, none until it comes) */
        mir_lv.mod.duck = 0;
        if (proj.trk[AUX_BRAIN].par[TP_LTYPE] == 1 + GS_PUMP)
            mir_lv.mod.glfo = 0;
    }
    mir_nsmp = mir_lv.sys.nsmp, mir_nwt = mir_lv.sys.nwt;
    res_there(mir_lv.sys.has & 3u);
    if (smp_gen != mir_lv.sys.smp_gen) {
        smp_gen = mir_lv.sys.smp_gen;
        memset(got + MIR_SMPS, 0, sizeof got - MIR_SMPS);
        memset(mir_wave, 0, sizeof mir_wave);
        for (uint32_t k = 0; k < nslots; k++)        /* (the FM-1 sent them: not again, unless asked) */
            if (slot[k].chunk < MIR_N && KEPT(slot[k].chunk))
                slot_free(k);
        ui.sig[1] = 0;
    }
}
#define LATER(c) ((c) + (FILLS(c) ? MIR_N : 0u))      /* (what a page waits for first) */
NOTRACE static void want(uint32_t c)                 /* (in the order of their numbers: few runs to ask for) */
{
    uint32_t k = ntodo;
    if (slot_of[c] || (KEPT(c) && got[c]) || IS_HELD(c) || ntodo >= SLOTS_MAX)
        return;
    while (k && LATER(todo[k - 1u]) > LATER(c))
        k--;
    if (k && todo[k - 1u] == c)
        return;
    for (uint32_t j = ntodo++; j > k; j--)
        todo[j] = todo[j - 1u];
    todo[k] = (uint16_t)c;
}

NOTRACE static void asked(uint32_t s, uint32_t c)    /* slot s was asked to watch c (MIR_N on: nothing) */
{
    mir_slot[s].chunk = c < MIR_N ? c : MIR_OFF, mir_slot[s].sent = MIR_NEW;
    slot[s].asked = app_ms, nasks++;
    if (checking)                                    /* (the answer would be of another moment: soon again) */
        checking = 0, check_ms = app_ms + ANSWER_MS - CHECK_MS;
}
/* The FM-1's clock, off ahead of this one as an answer came, which took took ms from the question on: half of that was its
 * way here. It goes by the quickest answer; as no two clocks go as fast, by one a millisecond slower for each 16 s since */
static uint32_t clock_took, clock_ms;
NOTRACE static void clock_is(uint32_t off, uint32_t took)
{
    if (took <= clock_took + ((app_ms - clock_ms) >> 14))
        clock_off = off + took / 2u, clock_took = took, clock_ms = app_ms;
}
NOTRACE static uint32_t u7(const uint8_t *b, int n)
{
    uint32_t v = 0;
    while (n--)
        v = v << 7 | b[n];
    return v;
}
#define SUMS_END (8 + (int)MIR_SLOTS / 8)
NOTRACE static void check(const uint8_t *b)          /* an answer's: a sum for each eight slots, from b[8] on */
{
    for (uint32_t g = 0; g * 8u < nslots; g++) {
        if (b[8u + g] == mir_sum(g, check_at))
            continue;
        if (!page)
            ntodo = 0, page = 1;
        for (uint32_t s = g * 8u; s < g * 8u + 8u && s < nslots; s++) {   /* (something was lost: what is on the screen is */
            const uint32_t c = slot[s].chunk;        /* asked for again, the other slots are to watch nothing) */
            const int is = c < MIR_N && shown(c);
            let_go(s);
            if (is)
                want(c);
        }
    }
}
NOTRACE static float unlog_pk(uint32_t q)            /* controller.c ctl_pk_q backwards: a peak of 0 .. 16383 */
{
    const uint32_t l = q ? ((q - 1u) * 128u + 112u) / 113u : 0u;
    return q ? (float)(1u << (6u + (l >> 4))) * (1.0f + (float)(l & 15u) / 16.0f) : 0.0f;
}

/* ---- the app's calls (api.h) */
NOTRACE API void mir_reset(void)
{
    if (!nrun) {
        runs_sort();
        places();
        res_load();
        seq_init(&seq, &pats, epar);
    }
    memset(got, 0, sizeof got);
    memset(smp_col_lo, 0, sizeof smp_col_lo), memset(smp_col_hi, 0, sizeof smp_col_hi), memset(mir_wave, 0, sizeof mir_wave);
    memset(slot_of, 0, sizeof slot_of);
    memset(slot, 0xFF, sizeof slot);
    memset(read_ms, 0, sizeof read_ms);
    memset(level, 0, sizeof level);
    ntodo = nslots = nheld = held_old = 0;
    edit_ms = app_ms - 500u;
    band_open = 31;                                  /* (until each is drawn again: what is shown is the last link's) */
    busy_ms = app_ms, page = 1, gen = 0xFF;
    memset(mir_slot, 0xFF, sizeof mir_slot);         /* (MIR_OFF, MIR_NEW) */
    checking = tries = 0, check_ms = app_ms + ANSWER_MS - CHECK_MS, check_at = 2;
    state = MIR_WAITING;
    k_th = 0;
    ctl.ports = 1;                                   /* (ctl_rec_held: its flags are the FM-1's) */
}
NOTRACE API int mir_feed(int msg, const uint8_t *b, int n)
{
    if (msg == LCP_MSG_MIRROR_INFO && n >= 8) {
        const uint32_t s = b[2], off = (u7(b + 3, 4) | (uint32_t)b[7] << 28) - app_ms;
        if (state == MIR_RUNNING && s && u7(b, 2) == MIR_ID) {
            if (checking && n > SUMS_END && b[SUMS_END] == check_at) {   /* (not a late answer to one before) */
                checking = tries = 0;
                clock_is(off, app_ms - check_ms);
                check(b);
            }
            return state;
        }
        mir_reset();
        nslots = s < MIR_SLOTS ? s : MIR_SLOTS;
        state = !s ? MIR_WAITING : u7(b, 2) == MIR_ID ? MIR_RUNNING : MIR_OTHER;
        clock_off = off, clock_took = 0xFFFFu;       /* (till the first answer to a question of its own) */
        return state;
    }
    if (state != MIR_RUNNING)
        return state;
    if (msg == LCP_MSG_TRACK_METERS && n > NTRK) {
        for (int t = 0; t < NTRK; t++)
            level[t] = (uint16_t)unlog_pk(b[1 + t]);
    } else if (msg == LCP_MSG_STATE_BOUNDARY && n >= 3) {
        if (gen != b[2])                             /* (another project) */
            forget(0, MIR_SMPS);
        gen = b[2];
    } else if (msg == LCP_MSG_DRUM_HITS && n >= 3 && b[0] < NTRK) {
        if (b[0] == inst_trk())
            for (int k = 0; k < NDRUM; k++)
                if (u7(b + 1, 2) >> k & 1u)
                    eng_drum_hit[k] = 200;      /* (its velocity is not sent: a step's own 100) */
    } else if (msg == LCP_MSG_CHUNK) {
        const uint8_t *const end = b + n;
        while (end - b >= 3) {
            const uint32_t c = u7(b, 2), g = b[2];
            uint8_t w[MIR_CH + 7u] = {0}, *o = w;
            b += 3;
            for (uint32_t k = 0; k < (g & 7u) && k < 4u; k++, o += 7) {
                const uint32_t mask = b < end ? *b++ : 0;
                for (int x = 0; x < 7; x++)
                    if (mask >> x & 1u && b < end)
                        o[x] = *b++;
                if (g >> (3u + k) & 1u && b < end) {
                    for (int x = 0; x < 7; x++)
                        o[x] |= (uint8_t)((*b >> x & 1u) << 7);
                    b++;
                }
            }
            if (c >= MIR_N)
                continue;
            uint32_t v[MIR_CH / 4u];
            memcpy(v, w, sizeof v);
            const uint32_t h = mir_hash(v);
            for (uint32_t s = 0; s < nslots; s++)
                if (mir_slot[s].chunk == c)
                    mir_slot[s].sent = h;
            for (uint32_t x = 0; MIR_TURNED(c) && x < MIR_CH; x++)
                w[x] ^= 0xFFu;
            const int first = got[c] != 1;
            chunk_put(c, w);
            if (!slot_of[c])                         /* (its slot was taken for another while it was on its way) */
                got[c] = KEPT(c) ? 1 : OLD;
            else if (!first) {
                if (app_ms - read_ms[c] > LET_GO_MS && !shown(c))   /* (a page left: what still changes there) */
                    let_go(slot_of[c] - 1u);
            }
        }
    }
    return state;
}

static void draw_all(void)
{
    static void (*const DRAW[5])(void) = {draw_header, draw_page, draw_tag, draw_knobs, draw_footer};
    static const uint8_t SIG[5] = {0, 1, 3, 2, 4};
    static uint32_t was;                             /* the page */
    const uint32_t page = ui.page | (uint32_t)lst.open << 8 | (uint32_t)(lst.open ? lst.sub : 0) << 16 | (uint32_t)ui.card << 24;
    if (page != was) {                               /* (another's checks say nothing of this one's) */
        was = page;
        for (int i = 1; i < BANDS; i++)
            memset(drawn[i], 0, sizeof drawn[i]), memset(checked[i], 0, sizeof checked[i]);
    }
    band_read(-1, 0, 0);
    miss = 0;
    ink_follow();
    if (miss) {                                      /* (the next one clears the screen again, and draws all of it: its
                                                      * checks turned round twice would say that all was there) */
        gl_n = 0, k_th = 0;
        memset(ui.sig, 0, sizeof ui.sig);
        band_open = 31;
        return;
    }
    for (int i = 0; i < 5; i++) {
        const int32_t n = gl_n;
        if (((i == 2 || i == 3) && ((lst.open && !ui.card) || (ui.card && LARGE))) || (i == 3 && IN_APP)) {
            band_open &= (uint8_t)~(1u << i);        /* (not on the screen: it waits for nothing; the app: its own knobs) */
            continue;
        }
        band_read(-1, 0, 0);                         /* (what was read before this counts for it again: miss) */
        miss = 0;
        if (stale >> i & 1u)
            ui.sig[SIG[i]] = 0, stale &= (uint8_t)~(1u << i);
        const int full = !ui.sig[SIG[i]];
        band_read(-1, 0, 0);
        DRAW[i]();
        if (gl_n > n)
            band_ms[i] = app_ms;
        band_read(i, full, gl_n > n);
        band_open = (uint8_t)((band_open & ~(1u << i)) | (uint32_t)miss << i);
        if (miss)
            gl_n = n, ui.sig[SIG[i]] = 0;                 /* (drawn from what is not here: again when it is) */
    }
}
NOTRACE static int frame_end(int left)               /* left: halfway (guard.h) */
{
    tracing = 0;
    band_read(-1, 0, 0);                             /* (left halfway, or before the first band: the next frame reads it again) */
    ui.frame++;
    if (left) {
        gl_n = 0, k_th = 0;
        band_open = 31;                              /* (all of it is still to come) */
        memset(ui.sig, 0, sizeof ui.sig);
    }
#ifdef MIR_PLAY
    mir_stats[0] += (uint32_t)left;
    mir_stats[1] = nreads > mir_stats[1] ? nreads : mir_stats[1];
#endif
    if (!page)                                       /* (what was to be asked ahead: found again) */
        ntodo = 0, page = 1;
    old_n = 0;
    for (uint32_t i = 0; i < reads_n; i++) {
        old_n += got[reads[i]] == OLD || (!got[reads[i]] && FILLS(reads[i]));
        read_ms[reads[i]] = app_ms;
        reading[reads[i]] = 0;
        want(reads[i]);
    }
    nheld = held_old = edited = 0;
    const uint32_t from = any_held ? MIR_PATS : MIR_LOCKS;
    any_held = 0;
    for (uint32_t c = from; c < MIR_LOCKS; c++) {
        any_held |= IS_HELD(c);
        if (IS_HELD(c) && !slot_of[c]) {
            got[c] = shown(c) ? got[c] : OLD;        /* (another pattern, another page: they no longer take turns) */
            nheld += got[c] != OLD, held_old += got[c] == HELD_OLD;
        }
        edited += got[c] == HELD_OLD;
    }
    return gl_n;
}
/* (at a distance, of zeros: a text without an end that is read or written on and on finds one there, and reaches nothing
 * of who called) */
__attribute__((noinline)) static void draw_deep(void)
{
    uint8_t gap[8192];
    memset(gap, 0, sizeof gap);
    __asm__ volatile("" : : "r"(gap) : "memory");
    draw_all();
    __asm__ volatile("" : : "r"(gap) : "memory");
}
#ifdef __wasm__
NOTRACE __attribute__((noinline)) static int frame_left(void) { return frame_end(1); }
NOTRACE API int mir_left(void)
{
    SP_BACK();
    return frame_left();
}
#endif
NOTRACE API int mir_frame(uint32_t ms)
{
    static const uint16_t FIRST[] = {MC_UI, MC_LST, MC_SEQ, MC_SEL, MC_SYS};
    app_ms = ms;
    mir_ms = ms + clock_off;
    gl_n = 0, nasks = 0;
    if (state != MIR_RUNNING)
        return 0;
    for (uint32_t i = 0; i < sizeof FIRST / sizeof FIRST[0]; i++) {
        want(FIRST[i]);
        read_ms[FIRST[i]] = ms;
        if (!got[FIRST[i]])
            miss = 2;
    }
    if (miss == 2) {                                 /* (linked just now. What every page reads comes with these) */
        static const uint16_t BASE[][2] = {{MC_PAT, MC_UI2}, {MC_UI4, MC_REM}, {MC_MODN, MC_MODN}, {MC_STEP, MC_GHOST}, {MC_CTLF, MC_CTLF},
                                           {MG_LANES, MG_LOOPS_LAST}, {MIR_PROJ, MIR_PROJ + 3u}, {MIR_PATS, MIR_PATS}};
        for (uint32_t i = 0; i < sizeof BASE / sizeof BASE[0]; i++)
            for (uint32_t c = BASE[i][0]; c <= BASE[i][1]; c++)
                want(c), read_ms[c] = ms;
        miss = 0;
        return 0;
    }
    if (ms - drew_ms < 12u)                          /* (a screen of 120 Hz: what blinks and fades counts the FM-1's frames) */
        return 0;
    drew_ms = ms;
    live_back();
    for (int t = 0; t < NTRK; t++)                   /* (sent as they change: one that holds is there all the while) */
        eng_peak[t] = exact ? exact[t] : level[t];
    drum_fade();
    if (flash)
        memcpy(pad_lvl, flash, sizeof pad_lvl);
    reads_n = nreads = 0;
    stack_top = (uintptr_t)__builtin_frame_address(0) + 256u;
    SP_SAVE();
    if (MIR_MARK())
        return frame_end(1);
    tracing = 1;
    draw_deep();
    return frame_end(0);
}
API const int16_t *mir_list(void) { return gl; }
API uint8_t *mir_io(void)
{
    static uint8_t io[256];
    return io;
}

/* the i-th chunk of what may be asked for ahead: MIR_N none there, ~0 no more */
NOTRACE static uint32_t ahead(uint32_t i)
{
    enum { SOUND = sizeof(trk_t) / MIR_CH + 2u, LOCKS = MIR_CHUNKS(SYNTH_NLOCK), HEAD = 2, BAR = 16u * sizeof(step_t) / MIR_CH + 2u,
           EACH = SOUND + LOCKS + HEAD + BAR };
    const uint32_t t = ((uint32_t)sel_trk() + i / EACH) % NALLTRK;
    uint32_t k = i % EACH, o = offsetof(settings_t, trk) + t * sizeof(trk_t), n = sizeof(trk_t), at = MIR_PROJ;
    if (i >= 2u * EACH)
        return ~0u;
    if (k >= SOUND && (k -= SOUND) < LOCKS)
        return t < NTRK ? MIR_LOCKS + t * LOCKS + k : MIR_N;
    if (i % EACH >= SOUND) {
        if (t >= NSEQT)
            return MIR_N;
        k -= LOCKS, at = MIR_PATS, o = (uint32_t)((uintptr_t)tpat((int)t) - (uintptr_t)&pats), n = sizeof(tpat_t);
        if (k >= HEAD)
            k -= HEAD, o = (uint32_t)((uintptr_t)pst(tpat((int)t), ui.bar * 16) - (uintptr_t)&pats), n = 16u * sizeof(step_t);
        if (o >= sizeof pats)                        /* (no page: the empty one) */
            return MIR_N;
    }
    return o / MIR_CH + k <= (o + n - 1u) / MIR_CH ? at + o / MIR_CH + k : MIR_N;
}

/* the next command's arguments after its req (LCP_CMD_WATCH: a slot, then up to 3 runs of chunks), 0 none */
NOTRACE API int mir_ask(uint8_t *out)
{
    if (state != MIR_RUNNING || nasks >= ASKS_MAX)
        return 0;
    int late = 0;
    for (uint32_t s = 0; s < nslots; s++) {
        if (slot[s].chunk >= MIR_N || got[slot[s].chunk] == 1)
            continue;
        late = 1;                                    /* (on its way) */
        if (app_ms - slot[s].asked > ASK_AGAIN_MS) {  /* (lost there) */
            asked(s, slot[s].chunk);
            out[0] = (uint8_t)s, out[1] = 1, out[2] = slot[s].chunk & 0x7Fu, out[3] = (uint8_t)(slot[s].chunk >> 7);
            return 4;
        }
    }
    const int hush = checking && app_ms - check_ms < ANSWER_MS << tries;   /* (an answer is on its way: nothing that can wait) */
    if (!ntodo && nheld && !late && !hush && (held_old || app_ms - turn_ms >= TURN_MS)) {
        turn_ms = app_ms;
        const uint32_t most = held_old ? 2u * TURN : TURN;
        for (int lap = 0; lap < 2 && !ntodo; lap++)  /* (from where the last ended; todo stays in order) */
            for (turn_at = lap || turn_at < MIR_PATS ? MIR_PATS : turn_at; turn_at < MIR_LOCKS && ntodo < most; turn_at++)
                if (got[turn_at] == (held_old ? HELD_OLD : HELD) && !slot_of[turn_at])
                    todo[ntodo++] = (uint16_t)turn_at;
    }
    if (ntodo || late || band_open)
        busy_ms = app_ms;
    if (!hush && app_ms - busy_ms >= QUIET_MS)
        for (uint32_t i = 0, c; ntodo < AHEAD && (c = ahead(i)) != ~0u; i++)
            if (c < MIR_N && !got[c])
                want(c), page = 0;
    if (!ntodo) {
        for (uint32_t s = 0; s < nslots; s++)
            if (slot[s].chunk == MIR_N) {            /* (let go, and not taken since: no more of it) */
                out[0] = (uint8_t)s, out[1] = 0, out[2] = out[3] = 0x7F;
                for (; s < nslots && slot[s].chunk == MIR_N; s++, out[1]++) {
                    slot[s].chunk = 0xFFFFu;
                    asked(s, MIR_N);
                }
                return 4;
            }
        if (app_ms - check_ms >= (checking ? ANSWER_MS << tries : CHECK_MS)) {
            tries = checking && tries < 3u ? tries + 1u : tries;   /* (a link slower than that: longer) */
            checking = 1, check_ms = app_ms, nasks++;
            check_at = check_at < 9u ? check_at + 1u : 2u;
            out[0] = check_at;
            return 1;
        }
        return 0;
    }
    /* the first slot to take: a free one; else, of those not on the screen, the one read longest ago (and those after it
     * that were read as long ago: a page's all at once, not a message each); else a step's that can take turns, the one
     * asked for longest ago (else one that must); else the one read longest ago */
    uint32_t at = nslots, n = 0, best = 0;
    int soon = 0;                                    /* (steps on their way: they can take turns once they are here) */
    for (uint32_t s = 0; s < nslots && best < 5u << 28; s++) {
        const uint32_t c = slot[s].chunk;
        if (!page && c < MIR_N && got[c] != 1)
            continue;
        const uint32_t free = (uint32_t)is_free(s), age = free ? 0 : app_ms - read_ms[c], since = app_ms - slot[s].asked;
        const uint32_t hold = (uint32_t)can_hold(s);
        const uint32_t v = free ? 5u << 28 : !shown(c) ? 4u << 28 | (age < 1u << 28 ? age : (1u << 28) - 1u)
                         : hold ? (hold + 1u) << 28 | (since < 1u << 28 ? since : (1u << 28) - 1u) : age < 2u << 28 ? age : (2u << 28) - 1u;
        if (v > best)
            best = v, at = s;
        soon |= c < MIR_N && IN_STEPS(c) && got[c] != 1 && !is_edited(c);
    }
    if (soon && best < 3u << 28)
        return 0;
    const int turns = best >> 28 == 3u ? 2 : best >> 28 == 2u;   /* (what may be held: can_hold's) */
    const int left = best >> 28 == 4u;
    if (at == nslots || (!page && best < 4u << 28))  /* (nothing on the screen makes room for what is asked ahead) */
        return 0;                                    /* (all of them in use now) */
    const uint32_t last = left ? read_ms[slot[at].chunk] : 0;
    out[n++] = (uint8_t)at;
    for (int run = 0; run < 3 && ntodo; run++) {
        const uint32_t c = todo[0], n0 = n;
        uint32_t k = 0;
        while (ntodo && todo[0] == c + k && at < nslots && k < 127u &&
               ((!k && !run) || is_free(at) || (turns && can_hold(at) >= turns) ||
                (left && read_ms[slot[at].chunk] <= last && !shown(slot[at].chunk) && (page || got[slot[at].chunk] == 1)))) {
            const uint32_t was = slot[at].chunk;
            const int hold = turns && can_hold(at) >= turns;
            slot_free(at);
            any_held |= hold;
            if (hold)                                /* (what an edit did to it may still be on its way) */
                got[was] = app_ms - edit_ms < 500u && slot[at].asked <= edit_ms ? HELD_OLD : HELD;
            slot[at].chunk = todo[0];
            asked(at, todo[0]);
            slot_of[todo[0]] = (uint8_t)(at + 1u);
            at++, k++;
            memmove(todo, todo + 1, --ntodo * sizeof todo[0]);
        }
        if (!k)
            break;
        out[n0] = (uint8_t)k, out[n0 + 1u] = c & 0x7Fu, out[n0 + 2u] = (uint8_t)(c >> 7);
        n = n0 + 3u;
    }
    return (int)n;
}
#ifdef MIR_PLAY
API const int mir_app = IN_APP;
API void mir_play(void) { gl_play(gl, gl_n); }
API const uint16_t *mir_peaks(const uint16_t *p) { exact = p; return level; }   /* (the meters as they are; -> as they were sent) */
API const uint8_t *mir_pads(const uint8_t *p) { flash = p; return (const uint8_t *)eng_drum_hit; }   /* (the pads' flashes, the same) */
API void mir_tick(uint32_t n) { ui.frame = n; }      /* (its frames counted as the FM-1's: what moves every second one, on the same) */
#endif
API int mir_waits(void) { return state != MIR_RUNNING ? 31 : band_open; }
API int mir_build(void) { return SPOOL_BUILD; }
/* MIR_ID as a text in the file, for the tool that makes a release (tools/release_list.py): "SPOOL-8 pages 01234" */
#define DIGIT(n) (char)('0' + MIR_ID / (n) % 10u)
__attribute__((used)) static const char pages_id[] = {'S', 'P', 'O', 'O', 'L', '-', '8', ' ', 'p', 'a', 'g', 'e', 's', ' ',
                                                      DIGIT(10000u), DIGIT(1000u), DIGIT(100u), DIGIT(10u), DIGIT(1u), 0};
#if defined(MIR_JNI) || defined(MIR_TABLE)            /* (this edition's table) */
#if LOOM_CARD
__attribute__((used, visibility("default"))) const mir_core_t mir_card =
#else
__attribute__((used, visibility("default"))) const mir_core_t mir_std =
#endif
    {mir_reset, mir_feed, mir_frame, mir_list, mir_ask, mir_waits, SPOOL_BUILD};
#endif
#ifdef MIR_PLAY                                      /* (host_mirror.h: what a wait is made of, what a wrong picture lacks) */
API const char *mir_name(int i, int *at)             /* a chunk's run, and its place in it */
{
#define ROW(id, p, n) if (i >= MC_##id && i <= MC_##id##_LAST) return *at = i - MC_##id, #id;
#define GROW(id, p, step, h, k, n) if (i >= MG_##id && i <= MG_##id##_LAST) return *at = i - MG_##id, #id;
    MIR_RUNS(ROW)
    MIR_GATHERS(GROW)
#undef ROW
#undef GROW
#define REST(id) if (i >= MIR_##id) return *at = i - MIR_##id, #id;
    REST(WAVES) REST(CUTS) REST(SMPS) REST(LOCKS) REST(PATS) REST(PROJ)
#undef REST
    return "";
}
API int mir_aged(void) { return (int)old_n; }         /* the values drawn from that may not be as they are now */
API int mir_turns(void) { return edited ? (int)(app_ms - edit_ms) + 1 : 0; }   /* since an edit, with steps still to come again */
/* chunk i: bit 0 here, 1 watched, 2 on the screen, 3 read by the last frame; its bytes as they came into b */
NOTRACE API int mir_chunk(int i, uint8_t b[MIR_CH])
{
    uint8_t *p;
    memset(b, 0, MIR_CH);
    if (i < (int)MIR_PROJ && !MIR_GATHERED(i))
        memcpy(b, sh + i * MIR_CH, MIR_CH);
    else if (MIR_GATHERED(i))
        mir_gather((uint32_t)i, b, 0);
    else {
        const uint32_t n = mir_at((uint32_t)i, &p);
        memcpy(b, p, n);
        for (uint32_t k = 0; MIR_TURNED((uint32_t)i) && k < MIR_CH; k++)
            b[k] ^= 0xFFu;
    }
    return (got[i] != 0) | (slot_of[i] != 0) << 1 | shown((uint32_t)i) << 2 | (read_ms[i] == app_ms) << 3;
}
#endif
