/* SPDX-License-Identifier: MPL-2.0 */
/* The screen mirror (mirror.h) in the host simulator, for tests/mirror/run.py: with SPOOL_MIRROR=LIBRARY (the companion
 * app's core, clients/mirror/build.py test) a script runs with that app linked to it. Its messages go to the core and
 * the core's requests come back; after each frame the core's picture is compared with the screen. SPOOL_MIRROR_OUT=FILE
 * gets the counts as the script ends; SPOOL_MIRROR_SHOT=FILE.ppm the first two that differ (the screen left, the
 * core's right; of page SPOOL_MIRROR_PAGE only, with SPOOL_MIRROR_STUCK two that stay so). SPOOL_MIRROR_SEEN=FILE: where
 * the pages read what no chunk has (run.py names it). SPOOL_MIRROR_REC=FILE: every message, frame and request, for
 * replay.mjs to run through the browser's build. SPOOL_MIRROR_RATE=BYTES a frame and SPOOL_MIRROR_LAG=FRAMES each way: a
 * link as slow as Bluetooth's (else what is sent is there at once). SPOOL_MIRROR_DROP=N[:SEED]: one message in N is lost, each
 * way. SPOOL_MIRROR_WHY=FILE: what each wait was made of, and of each picture that stays different the chunks that do.
 * LIBRARY can also be the build of what the app shows (build.py app): then the page is compared, and in the header what
 * the FM-1 says for a moment. SPOOL_MIRROR_WALK=FILE: what walk.py asks of a random session (hm_walk below) */
#include <dlfcn.h>
static struct {
    int (*feed)(int, const uint8_t *, int), (*frame)(uint32_t), (*ask)(uint8_t *), (*waits)(void), (*aged)(void), (*turns)(void);
    const int16_t *(*list)(void);
    void (*reset)(void), (*play)(void), (*tick)(uint32_t);
    const uint16_t *(*peaks)(const uint16_t *);
    const uint8_t *(*pads)(const uint8_t *);
    int (*chunk)(int, uint8_t *);
    const char *(*name)(int, int *);
    const uint32_t *stats;                          /* (frames left halfway) */
    const int *app;                                 /* (the page without the header, the knobs and the lists: plat_mir.h MIR_APP) */
    const uintptr_t *seen;                          /* (reads of what no chunk has) */
    uint16_t (*px)[240 * 240];                      /* what its pages draw, and its list played back (core/gfx_play.h) */
    void *so;                                       /* the library (0: the app is closed, while the cable is out) */
    long halfway;                                   /* (frames left halfway, of an app closed since) */
    unsigned long *gone;                            /* (its reads of what no chunk has) */
    int ngone;
    FILE *rec, *pic;
    uint32_t at, left, quiet;                       /* hsx_out read so far, and on its way; frames since it lacked a value */
    uint32_t moved, lacks, last;                    /* when either picture last changed; since when it lacks one; the frame before */
    int rate, lag;                                  /* the link's: bytes a frame, frames on the way */
    uint32_t drop, dice;                            /* one message in drop is lost */
    uint32_t had[8], asks_r, asks_w;                /* left as it was some frames ago; the requests on their way */
    struct { long due; uint8_t n, a[16]; } asks[256];
    uint16_t waits_ms[4096];                        /* how long each wait for a value took, on which page */
    uint8_t waits_at[4096];
    int nwaits;
    uint32_t aged_t, turns_t;                       /* since when it shows values as they were (mir_aged), has steps to ask for again (mir_turns), 0 not */
    uint32_t key, key_t;                            /* what the FM-1 shows (hm_key), since when */
    int turning, starts;                            /* (a bit each of turn_ms: not yet; the first picture of all) */
    uint16_t turn_ms[2][4096];                      /* how long after a page's turn the app had it: drawn, all as it is now */
    uint8_t turn_at[2][4096];
    int nturns[2];
    long frames, settled, bad, list_bad, waited, tx, rx, msgs;
    int worst, list_worst, wait_ms, level_ms;       /* (level_ms: hm_levels) */
    uint32_t good[NTRK], hit[NDRUM];                /* (hit: a pad's not in the app yet, since; 0 none) */
    uint8_t lit[NDRUM], drawn[NDRUM];               /* (the pads now, faded since the drawing; as it had them) */
    long says;                                      /* (frames with a message, the app's) */
    uint32_t told, asked, linked;                   /* the FM-1 answered; when it was asked to, again and first */
    int drew, old;                                  /* something drawn since the link; or not, and it said it waits for nothing */
    struct { long n, bad, stuck; int worst, far, far_ms; } page[128];   /* (stuck: neither picture moved for STUCK_MS, or a
                                                     * pixel of a still page is wrong so long; far: hm_near) */
} hm;
#define HM_BLE 96                                    /* (controller.c CTL_BQ: what waits for Bluetooth at most) */
#define HM_IN 648                                    /* (base/bsp/chip/usb.c FELUCCA_SX_IN: what the FM-1 takes in at once) */
#define ANSWER_MS 1500u                             /* (never answered in so long: a fault. A shorter script may end before it) */
#define STUCK_MS (hm.drop ? 9000u : hm.rate ? 600u : 400u)   /* (the FM-1 draws some changes 160 ms late: the mirror is first;
                                                     * over a slow link what moves all the while is up to 200 ms behind; what a
                                                     * lost message left wrong is right again in about two seconds, api.c
                                                     * CHECK_MS, and later where the question, its answer or what was asked
                                                     * for again is lost too: walk.py ends such a session with a long rest) */
static int hm_loses(void)                           /* this message */
{
    if (!hm.drop)
        return 0;
    hm.dice = hm.dice * 1664525u + 1013904223u;
    return (hm.dice >> 8) % hm.drop == 0;
}
static void hm_w32(uint32_t v) { fwrite(&v, 4, 1, hm.rec); }
static void hm_send(const uint8_t *a, uint32_t n, uint8_t cmd)
{
    uint8_t f[40] = {0x7D, 0x4C, 0x50, 0x01, cmd, 1};
    memcpy(f + 6, a, n);
    hm.rx += n + 8u;
    if (hm_loses())
        return;
    ctl_rx(f, n + 6u, TO_USB);
}
/* ---- what waits are made of (SPOOL_MIRROR_WHY) */
static struct {
    FILE *f;
    struct { uint16_t bytes, times; uint32_t lacks, asked, came; } c[MIR_N];   /* (in this wait; times: ms, 0 none) */
    uint32_t other[128], full, frames;
} hy;
static const char *hy_name(int c)
{
    static char s[4][24];
    static int k;
    int at = 0;
    const char *n = hm.name(c, &at);
    snprintf(s[++k & 3], sizeof s[0], at ? "%s+%d" : "%s", n, at);
    return s[k & 3];
}
static void hy_came(const uint8_t *b, int n, int msg)
{
    hy.other[msg & 127] += (uint32_t)n + 7u;
    for (int i = 0; msg == LCP_MSG_CHUNK && i + 3 <= n;) {
        const int c = b[i] | b[i + 1] << 7, g = b[i + 2], at = i;
        i += 3;
        for (int k = 0; k < (g & 7); k++)
            i += 1 + __builtin_popcount(b[i]) + (g >> (3 + k) & 1);
        if (c < MIR_N)
            hy.c[c].bytes += (uint16_t)(i - at), hy.c[c].times++, hy.c[c].came = plat_ms();
    }
}
static void hy_asked(const uint8_t *a, int n)
{
    for (int r = 1; r + 2 < n; r += 3)
        for (int i = 0, c = a[r + 1] + (a[r + 2] << 7); i < a[r]; i++, c++)
            if (c < MIR_N)
                hy.c[c].asked = plat_ms();
}
static void hy_frame(void)                          /* (a frame that waits) */
{
    uint8_t b[MIR_CH];
    for (int c = 0; c < (int)MIR_N; c++)
        if (!hy.c[c].lacks && (hm.chunk(c, b) & 9) == 8)
            hy.c[c].lacks = plat_ms();
    hy.frames++, hy.full += hsx_q >= HSX_RING - 10u;
}
static void hy_end(uint32_t ms)                     /* the wait is over: what it lacked, by when each was first read; what else came */
{
    const uint32_t t0 = plat_ms() - ms;
    if (ms > 20u) {
        fprintf(hy.f, "WAIT %u ms, page %d, at %u: no room in %u of %u frames\n", ms, (lst.open ? 64 : 0) + ui.page, t0, hy.full, hy.frames);
        for (uint32_t t = t0; t <= plat_ms(); t++) {
            int any = 0;
            for (int c = 0; c < (int)MIR_N; c++)
                if (hy.c[c].lacks == t) {
                    if (!any++)
                        fprintf(hy.f, "  lacked from %u on (asked .. came, bytes):", t - t0);
                    fprintf(hy.f, " %s(%d..%d %d)", hy_name(c), hy.c[c].asked ? (int)(hy.c[c].asked - t0) : -1,
                            hy.c[c].came ? (int)(hy.c[c].came - t0) : -1, hy.c[c].bytes);
                }
            if (any)
                fprintf(hy.f, "\n");
        }
        fprintf(hy.f, "  besides (bytes x times):");
        for (int c = 0; c < (int)MIR_N; c++)
            if (hy.c[c].times && !hy.c[c].lacks)
                fprintf(hy.f, " %s(%d x%d)", hy_name(c), hy.c[c].bytes, hy.c[c].times);
        fprintf(hy.f, "\n  messages:");
        for (int i = 0; i < 128; i++)
            if (hy.other[i])
                fprintf(hy.f, " %02x %u B", i, hy.other[i]);
        fprintf(hy.f, "\n");
    }
    memset(&hy.c, 0, sizeof hy.c), memset(hy.other, 0, sizeof hy.other), hy.full = hy.frames = 0;
}
static void hy_stuck(int page)                      /* the chunks on the screen that are not as the FM-1's now */
{
    uint32_t w[MIR_CH / 4u];
    uint8_t b[MIR_CH];
    fprintf(hy.f, "STUCK page %d at %u:", page, plat_ms());
    for (int c = 0; c < (int)MIR_N; c++) {
        const int h = hm.chunk(c, b);
        if (h & 12 && (mir_get((uint32_t)c, w), memcmp(w, b, MIR_CH)))
            fprintf(hy.f, " %s(%s%s)", hy_name(c), h & 1 ? "+" : "-", h & 2 ? "w" : "");
    }
    fprintf(hy.f, "\n");
}
static void hm_open(void)
{
#define HM(f) *(void **)&hm.f = dlsym(hm.so, "mir_" #f)
    if (!(hm.so = dlopen(getenv("SPOOL_MIRROR"), RTLD_NOW))) {
        fprintf(stderr, "SPOOL_MIRROR: %s\n", dlerror());
        exit(2);
    }
    HM(feed), HM(frame), HM(ask), HM(waits), HM(list), HM(reset), HM(play), HM(peaks), HM(pads), HM(tick), HM(px), HM(stats), HM(seen), HM(app), HM(chunk), HM(name), HM(aged), HM(turns);
#undef HM
    *(int *)dlsym(hm.so, "mir_large") = !hm.rec && !hm.pic && !*hm.app;    /* (large type where a script sets it: the app itself has none) */
}
static void hm_close(void)                          /* the app is gone, with all that it had: the next starts anew */
{
    hm.halfway += *hm.stats;
    for (int i = 0; i < 4096; i++)
        if (hm.seen[i]) {
            hm.gone = realloc(hm.gone, (size_t)(hm.ngone + 1) * sizeof *hm.gone);
            hm.gone[hm.ngone++] = (unsigned long)(hm.seen[i] - (uintptr_t)hm.frame);
        }
    dlclose(hm.so);
    hm.so = 0;
}
static void hm_link(void)                           /* as the app when it links: hello, and the mirror on */
{
    hm.quiet = 0, hm.told = hm.drew = 0, hm.key = 0, hm.aged_t = hm.turns_t = 0, hm.asked = hm.linked = hm.lacks = hm.last = plat_ms();   /* (no link: nothing to wait for yet) */
    for (int t = 0; t < NTRK; t++)
        hm.good[t] = plat_ms();
    memset(hm.hit, 0, sizeof hm.hit);
    hm.at = hm.left = hsx_n, hm.asks_r = hm.asks_w;
    for (int i = 0; i < 8; i++)
        hm.had[i] = hsx_n;
    hm.reset();
    hm.frame(plat_ms());
    if (hm.rec)
        hm_w32(1), hm_w32(plat_ms());
    hm_send((const uint8_t[]){LCP_CAP_METERS | LCP_CAP_DRUM_HITS | LCP_CAP_STATE, 0, 60}, 3, LCP_CMD_HELLO);
    hm_send((const uint8_t[]){1}, 1, LCP_CMD_WATCH);
}
static void hm_out(void)
{
    const char *o = getenv("SPOOL_MIRROR_OUT");
    if (hm.so)
        hm_close();
    FILE *f = o ? fopen(o, "w") : 0;
    if (!f)
        return;
    fprintf(f, "%ld %ld %ld %d %ld %d %ld %ld %ld %ld %d %ld %d %ld\n", hm.frames, hm.settled, hm.bad, hm.worst, hm.list_bad, hm.list_worst,
            hm.waited, hm.tx, hm.msgs, hm.rx, (hm.told || !plat_usb_session() || plat_ms() - hm.linked < ANSWER_MS) && !hm.old ? hm.wait_ms : 9999, hm.halfway, hm.level_ms, hm.says);
    /* (9999: never answered, or the last link's picture given for this one's: a fault) */
    for (int i = 0; i < hm.nwaits; i++)
        fprintf(f, "%d:%d%c", hm.waits_ms[i], hm.waits_at[i], i == hm.nwaits - 1 ? '\n' : ' ');
    if (!hm.nwaits)
        fprintf(f, "\n");
    for (int k = 0; k < 2; k++, fprintf(f, "\n"))
        for (int i = 0; i < hm.nturns[k]; i++)
            fprintf(f, "%d:%d ", hm.turn_ms[k][i], hm.turn_at[k][i]);
    for (int i = 0; i < 128; i++)
        if (hm.page[i].bad)
            fprintf(f, "%d %ld %ld %d %ld %d %d\n", i, hm.page[i].bad, hm.page[i].n, hm.page[i].worst, hm.page[i].stuck,
                    hm.page[i].far, hm.page[i].far_ms);
    fclose(f);
    const char *seen = getenv("SPOOL_MIRROR_SEEN");  /* (what the pages read there and no chunk has, as places in the core) */
    FILE *g = seen ? fopen(seen, "w") : 0;
    for (int i = 0; g && i < hm.ngone; i++)
        fprintf(g, "%lx\n", hm.gone[i]);
    if (g)
        fclose(g);
}
static void hm_shot(int page)
{
    static int done;
    const char *o = getenv("SPOOL_MIRROR_SHOT"), *p = getenv("SPOOL_MIRROR_PAGE");
    FILE *f;
    if (done || !o || (p && atoi(p) != page) || !(f = fopen(o, "wb")))
        return;
    done = 1;
    fprintf(f, "P6 480 240 255\n");
    for (int i = 0; i < 480 * 240; i++) {
        const uint16_t b = (i % 480 < 240 ? fb : hm.px[0])[i / 480 * 240 + i % 240], v = (uint16_t)(b << 8 | b >> 8);
        fputc((v >> 11) * 255 / 31, f), fputc((v >> 5 & 63) * 255 / 63, f), fputc((v & 31) * 255 / 31, f);
    }
    fclose(f);
}
/* the page, its list and the track, as the FM-1 has them or as they have come to the app */
static uint32_t hm_key(int app)
{
    const uint32_t at[] = {MC_UI, MC_LST, MIR_PROJ + offsetof(settings_t, trk_sel) / MIR_CH};
    uint32_t w[3][MIR_CH / 4u];
    for (int i = 0; i < 3; i++)
        if (!app)
            mir_get(at[i], w[i]);
        else if (!(hm.chunk((int)at[i], (uint8_t *)w[i]) & 1))
            return ~0u;
    const uint8_t *l = (uint8_t *)w[1];
    return *(uint8_t *)w[0] | (l[0] ? 64u | (uint32_t)l[(uint8_t *)&lst.sub - (uint8_t *)&lst.open] << 8 : 0u) |
           (uint32_t)((uint8_t *)w[2])[offsetof(settings_t, trk_sel) % MIR_CH] << 16;
}
static void hm_turn(int lacks, int aged)
{
    const uint32_t k = hm_key(0);
    if (k != hm.key)
        hm.starts = !hm.key, hm.key = k, hm.key_t = hm.lacks = plat_ms(), hm.turning = 3;   /* (another page, its own wait) */
    if (!hm.turning || lacks || (hm.turning == 2 && aged) || hm_key(1) != k)
        return;
    for (int i = 0; i < 2; i++)
        if (hm.turning >> i & 1 && !(i && aged)) {
            hm.turning &= ~(1 << i);
            if (hm.nturns[i] < 4096)
                hm.turn_at[i][hm.nturns[i]] = (uint8_t)(k | (hm.starts ? 128u : 0u)), hm.turn_ms[i][hm.nturns[i]++] = (uint16_t)(plat_ms() - hm.key_t);
        }
}
/* The tracks' levels as the messages have them (the pictures compared are drawn from the exact ones): each within what
 * the FM-1 had in the last HM_LV frames, or for how long one was not */
#define HM_LV 16
static void hm_levels(const uint16_t *app, const uint8_t *pads)
{
    const int turned = hm.turning || hm_key(0) != hm.key;   /* (a hit as the track is turned to: its message comes before the
                                                     * track does, and lights no pad of the one before) */
    static uint16_t was[HM_LV][NTRK];
    static uint32_t n;
    memcpy(was[n++ % HM_LV], ui_peak, sizeof was[0]);
    for (int t = 0; t < NTRK; t++) {
        int lo = 65535, hi = 0;
        for (int i = 0; i < HM_LV; i++)
            lo = was[i][t] < lo ? was[i][t] : lo, hi = was[i][t] > hi ? was[i][t] : hi;
        if (app[t] >= lo - lo / 8 - 64 && app[t] <= hi + hi / 8 + 64)   /* (a sixteenth of an octave a step; 64: the lowest) */
            hm.good[t] = plat_ms();
        else if ((int)(plat_ms() - hm.good[t]) > hm.level_ms)
            hm.level_ms = (int)(plat_ms() - hm.good[t]);
    }
    for (int k = 0; k < NDRUM; k++) {
        if (pad_lvl[k] > hm.lit[k] && !hm.hit[k])
            hm.hit[k] = plat_ms();
        hm.drawn[k] = hm.lit[k], hm.lit[k] = pad_lvl[k];
        if (pads[k] || eng_hit_trk != inst_trk() || turned)    /* (another kit held: its hits light keys, no pad) */
            hm.hit[k] = 0;
        else if (hm.hit[k] && (int)(plat_ms() - hm.hit[k]) > hm.level_ms)
            hm.level_ms = (int)(plat_ms() - hm.hit[k]);
    }
}
/* What moves by itself (a dial, a playhead, a curve that scrolls) is allowed to be a frame or two off, which "stuck" can't
 * tell from a picture that runs apart from the FM-1's: so each pixel of the app's must be one that the FM-1 showed there
 * HM_NEAR frames before or after, and each of the FM-1's one that the app did (or what only moves would not be missed).
 * The most that were not, and for how long at a stretch some were not */
#define HM_NEAR (hm.rate ? 13 : 7)                   /* (a value that keeps changing goes out every MIR_MS: 100 ms; and is up to
                                                     * 96 ms on its way over a slow link) */
/* Over a slow link a curve that scrolls is one of a moment between two of the FM-1's, and no pixel of its edges is the same:
 * there each is to lie between what the other screen showed right around it in those n frames */
static int hm_between(const uint16_t (*scr)[240 * 240], int n, int at, uint16_t v)
{
    int lo[3] = {255, 255, 255}, hi[3] = {0, 0, 0}, in = 1;
    for (int i = 0; i < n * 9; i++) {
        const int x = at % 240 + i % 3 - 1, y = at / 240 + i / 3 % 3 - 1;
        const uint16_t b = scr[i / 9][(y < 0 ? 0 : y > 239 ? 239 : y) * 240 + (x < 0 ? 0 : x > 239 ? 239 : x)], w = (uint16_t)(b << 8 | b >> 8);
        const int c[3] = {w >> 11, w >> 5 & 63, w & 31};
        for (int k = 0; k < 3; k++)
            lo[k] = c[k] < lo[k] ? c[k] : lo[k], hi[k] = c[k] > hi[k] ? c[k] : hi[k];
    }
    const uint16_t w = (uint16_t)(v << 8 | v >> 8);
    const int c[3] = {w >> 11, w >> 5 & 63, w & 31};
    for (int k = 0; k < 3; k++)
        in &= c[k] >= lo[k] && c[k] <= hi[k];
    return in;
}
static void hm_near(int page, int settled)
{
    static uint16_t scr[27][240 * 240], app[27][240 * 240];
    static int pg[27];
    const int N = 2 * HM_NEAR + 1;
    static long at, since[128];
    static uint8_t miss[240 * 240], lack[240 * 240];
    const int k = (int)(at % N), m = (int)((at + N - HM_NEAR) % N);
    memcpy(scr[k], fb, sizeof scr[k]), memcpy(app[k], hm.px[0], sizeof app[k]);
    pg[k] = settled ? page : -1;
    if (++at < N)
        return;
    for (int i = 0; i < N; i++)
        if (pg[i] != pg[m] || pg[m] < 0) {           /* (another page meanwhile, or a value on its way) */
            if (pg[i] >= 0 && pg[m] >= 0)
                since[pg[m]] = 0;                    /* (left: the next visit counts anew) */
            return;
        }
    int far = 0;
    if (memcmp(scr[m], app[m], sizeof scr[m])) {
        memset(miss, 1, sizeof miss), memset(lack, 1, sizeof lack);
        for (int i = 0; i < N; i++)
            for (int x = 0; x < 240 * 240; x++)
                miss[x] &= (uint8_t)(scr[i][x] != app[m][x]), lack[x] &= (uint8_t)(app[i][x] != scr[m][x]);
        for (int x = 0; x < 240 * 240; x++)
            far += (miss[x] && !(hm.rate && hm_between(scr, N, x, app[m][x]))) || (lack[x] && !(hm.rate && hm_between(app, N, x, scr[m][x])));
        far = hm.rate && far < 100 ? 0 : far;        /* (the steep side of a dip: less than a mark or a playhead has. What stands
                                                     * still and is not the same, by a pixel, is "stuck") */
    }
    if (!far)
        since[pg[m]] = 0;
    else if (!since[pg[m]])
        since[pg[m]] = plat_ms();
    const int ms = far ? (int)(plat_ms() - since[pg[m]]) : 0;
    hm.page[pg[m]].far = far > hm.page[pg[m]].far ? far : hm.page[pg[m]].far;
    hm.page[pg[m]].far_ms = ms > hm.page[pg[m]].far_ms ? ms : hm.page[pg[m]].far_ms;
}
static int hm_far(uint16_t a, uint16_t b)           /* more than a list's rounding apart */
{
    const int x = (uint16_t)(a << 8 | a >> 8), y = (uint16_t)(b << 8 | b >> 8);
    return abs((x >> 11) - (y >> 11)) > 3 || abs((x >> 5 & 63) - (y >> 5 & 63)) > 7 || abs((x & 31) - (y & 31)) > 3;
}
/* walk.py's: a line for each thing seen the first time:
 *   v VIEW    the screen's view (hm_view); o VIEW: one that could be opened there: a page of the track's, a list's submenu
 *   s, p PAGE LIST KIND MS PIXELS X0 Y0 X1 Y1 WRONG LINE   two pictures that stay different; in part, while the rest moves (a
 *             pixel that neither has changed for PART_MS and that differs); when, how many, their corners, the values that the
 *             app has otherwise (hm_wrong; -: none, then something is not drawn again), the script's line
 *   w PAGE LIST KIND MS 0 0 0 0 0 WRONG LINE   a value waited for longer than it may take (no delay: STUCK_MS)
 * A page is told of once, so is a list on it. Over a slow link, or one that loses
 * messages (STUCK_MS), all of it may take LATE_MS more */
#define PART_MS 1500u
#define LATE_MS (hm.drop ? 7500u : 2500u)
static FILE *hw;
static int hm_first(uint32_t v)                     /* v (not 0) is new */
{
    static uint32_t had[1u << 14];
    uint32_t h = v * 2654435761u >> 18;
    for (; had[h]; h = (h + 1u) & ((1u << 14) - 1u))
        if (had[h] == v)
            return 0;
    had[h] = v;
    return 1;
}
/* page | list << 6 (0 none, 1 its top, 2, 3 Bluetooth's, 4 + SM_*) | whose << 13 (an engine; 16 on: the other tracks) |
 * over it << 18: 1 a step held, 2 its tricks, 3 its locks, 4 its chord, 5 a button's card, 6 a question, 7 a file list */
static uint32_t hm_view(int page, int list, int over)
{
    const int t = proj.trk_sel;
    return (uint32_t)(page | list << 6 | (t < NTRK ? proj.trk[t].par[TP_ENGINE] % NENGINE : 16 + t - NTRK) << 13 | over << 18);
}
/* the values that the app has otherwise than the FM-1 (run+byte): ? it was sent and does not have it, ! the FM-1 does
 * not know that it is to send it */
static void hm_wrong(FILE *f)
{
    static uint8_t in[MIR_SMPS];
    int n = 0;
    memset(in, 0, sizeof in);
    for (uint32_t s = 0; s < MIR_SLOTS; s++)
        if (mir_slot[s].chunk < MIR_SMPS)
            in[mir_slot[s].chunk] = 1;
    for (uint32_t c = 0; c < MIR_SMPS; c++) {
        uint32_t w[MIR_CH / 4u], b[MIR_CH / 4u], k = 0;
        const int is = hm.chunk((int)c, (uint8_t *)b), has = (is & 1) && (is & 6);   /* (one of a page left: as it was then) */
        int at;
        if (!has && !in[c])
            continue;
        mir_get(c, w);
        if (has && !memcmp(b, w, MIR_CH))
            continue;
        while (has && ((uint8_t *)b)[k] == ((uint8_t *)w)[k])
            k++;
        if (n++ < 9)
            fprintf(f, "%s%s%s+%u", n > 1 ? "," : "", !has ? "?" : !in[c] ? "!" : "", hm.name((int)c, &at),
                    (unsigned)(k + MIR_CH * (c < MIR_PROJ ? 0u : c - (c < MIR_PATS ? MIR_PROJ : c < MIR_LOCKS ? MIR_PATS : MIR_LOCKS))));
    }
    fprintf(f, "%s ", n ? "" : "-");
}
static void hm_walk(void)
{
    static uint32_t since[240 * 240];
    static uint16_t was[2][240 * 240];
    static uint8_t told[3][NPAGES][128];
    static int on = -1;
    if (on < 0) {
        const char *o = getenv("SPOOL_MIRROR_WALK");
        on = o && (hw = fopen(o, "w")) != 0;
    }
    if (!on)
        return;
    const int list = !lst.open ? 0 : lst.bt ? 1 + lst.bt : lst.sub ? 4 + lst.sub : 1;
    int over = ui.ask ? 6 : ui.card ? 5 : ui.trickpg ? 2 : ui.lockpg ? 3 : ui.chordmode ? 4 : ui.held ? 1 : 0;
#if LOOM_CARD
    over = cfb.on ? 7 : over;
#endif
    uint32_t v = hm_view(ui.page, list, over);
    if (hm_first(v | 1u << 31))
        fprintf(hw, "v %x\n", (unsigned)v);
    if (!lst.open && !(hm.frames & 7))
        for (int g = 0; g < (int)NPAGE_BTN; g++) {
            const int b = PAGE_BTN[g].btn, t = sel_trk();   /* (page_button: the others have the track picked last) */
            if (mod_sel() ? PAGE_BTN[g].first != P_MOD && b != B_HOME && b != B_GLO
                          : PAGE_BTN[g].first == P_MOD || (is_fx(t) && b != B_GLO) ||
                                (is_aux(t) && (b == B_ENV || b == B_LFO || (b == B_ARP && t == AUX_WEAVE))))
                continue;
            for (int i = 0; i < group_n(g); i++)
                if (hm_first((v = hm_view(grp_page(g, i), 0, 0)) | 1u << 30))
                    fprintf(hw, "o %x\n", (unsigned)v);
        }
    else if (lst.open && !lst.bt)
        for (int r = 0; r < lst.n; r++) {
            const int k = lst.row[r].kind, id = lst.row[r].id;
            const int to = k == LK_MENU ? 4 + id : k == LK_KNOB && id == (P_LFO << 2 | 3) && lfo_aims(proj.trk[sel_trk()].par) ? 4 + SM_LFOT
                         : k == LK_ACTION && (id == A_BT_ADEV || id == A_BT_DEVICE) ? (id == A_BT_ADEV ? 2 : 3) : 0;
            if (to && hm_first((v = hm_view(ui.page, to, 0)) | 1u << 30))
                fprintf(hw, "o %x\n", (unsigned)v);
        }
    const uint32_t now = plat_ms(), late = hm.rate || hm.drop ? LATE_MS : 0;
    const int stuck = hm.quiet >= 2 && now - hm.moved > STUCK_MS + late;
    int n = 0, x0 = 240, y0 = 240, x1 = 0, y1 = 0;
    /* (Mix opens a frame or two later in the app: a peak in them is not in its marks, 8 wide in each strip, which hold a
     * second and fall for two) */
    static uint32_t opened;
    static int at = -1;
    if (ui.page != at)
        at = ui.page, opened = now;
    const int marks = at == P_MIX && now - opened < 4500u ? 240 * (20 + (large_type() ? 8 : 0) + MIX_TOP + MIX_H) : 0;
    for (int i = 0; i < 240 * 240; i++) {
        const int in = i % 240 - 5 - (i % 240 > 160 ? 14 : 0);   /* (draw_mix's strips, 19 apart) */
        const uint16_t a = fb[i], b = i >= 240 * 20 && i < marks && in >= 0 && in % 19 < 8 && in < 190 ? a : hm.px[0][i];
        if (a == b || a != was[0][i] || b != was[1][i])
            since[i] = now;
        was[0][i] = a, was[1][i] = b;
        if (a != b && (stuck || now - since[i] > PART_MS + late)) {
            const int x = i % 240, y = i / 240;
            n++, x0 = x < x0 ? x : x0, x1 = x > x1 ? x : x1, y0 = y < y0 ? y : y0, y1 = y > y1 ? y : y1;
        }
    }
    const int waits = hm.waits() && now - hm.lacks > STUCK_MS + late, what = waits ? 2 : !stuck;
    if ((n || waits) && !told[what][ui.page][list]) {
        told[what][ui.page][list] = 1;
        fprintf(hw, "%c %d %d %d %u %d %d %d %d %d ", "spw"[what], ui.page, list, (int)(hm_view(0, 0, 0) >> 13), (unsigned)now,
                n, x0, y0, x1, y1);
        hm_wrong(hw);
        fputs(plat_host_line, hw);
        hm_shot(ui.page | (lst.open ? 64 : 0));
    }
    fflush(hw);
}
/* ui.c, before the FM-1 sends (ctl_frame): the room it finds is Bluetooth's (controller.c ctl_ble_q), not the USB ring's,
 * which the simulator empties each millisecond: what doesn't fit is made later, from the values as they are then */
static void host_mirror_room(void)
{
    const uint32_t q = hsx_n - hm.left;
    if (hm.rate) {
        hsx_q = q < HM_BLE ? HSX_RING - (HM_BLE - q) / 3u : HSX_RING;   /* (packets of 3) */
        ctl.usb_stall_t = plat_ms();                 /* (never empty: a USB port that stands still, ctl_usb_dead, it is not) */
    }
}
static void host_mirror(void)                       /* (ui.c, at the end of each frame) */
{
    static int on = -1;
    if (on < 0) {
        const char *rec = getenv("SPOOL_MIRROR_REC");
        if ((on = getenv("SPOOL_MIRROR") != 0) != 0) {
            hm.rec = rec ? fopen(rec, "wb") : 0;
            hm.rate = getenv("SPOOL_MIRROR_RATE") ? atoi(getenv("SPOOL_MIRROR_RATE")) : 0;
            hm.lag = getenv("SPOOL_MIRROR_LAG") ? atoi(getenv("SPOOL_MIRROR_LAG")) & 7 : 0;
            hy.f = getenv("SPOOL_MIRROR_WHY") ? fopen(getenv("SPOOL_MIRROR_WHY"), "w") : 0;
            const char *const drop = getenv("SPOOL_MIRROR_DROP"), *const seed = drop ? strchr(drop, ':') : 0;
            hm.drop = drop ? (uint32_t)atoi(drop) : 0, hm.dice = seed ? (uint32_t)atoi(seed + 1) : 1u;
            hm.pic = getenv("SPOOL_MIRROR_PIC") ? fopen(getenv("SPOOL_MIRROR_PIC"), "wb") : 0;
            atexit(hm_out);
        }
    }
    if (!on)
        return;
    if (!plat_usb_session() && !hm.rec) {           /* (the script's usb unplug: the app closed; at usb plug opened again,
                                                     * the FM-1 as it was. Recorded: the same one goes on) */
        if (hm.so)
            hm_close();
        return;
    }
    if (!hm.so) {
        hm_open();
        hm_link();
    }
    if (!ctl.ports || !mir_on) {                    /* (it restarted: the app links again) */
        hm_link();
        return;
    }
    if (hm.at > hsx_n)                              /* (the script's own sysex_out) */
        hm.at = hm.left = 0, memset(hm.had, 0, sizeof hm.had);
    const long tx = hm.tx;
    const uint32_t from = hm.at;
    hm.left = !hm.rate || hsx_n - hm.left < (uint32_t)hm.rate ? hsx_n : hm.left + (uint32_t)hm.rate;
    hm.had[hm.frames & 7] = hm.left;
    const uint32_t there = hm.lag ? hm.had[(hm.frames - hm.lag) & 7] : hm.left;
    while (hm.at < there) {
        const uint8_t *f = hsx_out + hm.at;
        uint32_t n = 1;
        while (hm.at + n < hsx_n && f[n - 1] != 0xF7)
            n++;
        if (hm.at + n > there)                      /* (its last bytes are still to come) */
            break;
        hm.at += n;
        hm.tx += n, hm.msgs++;
        if (hm_loses())
            continue;
        if (n > 7 && f[1] == 0x7D && f[2] == 0x4C && f[3] == 0x50)
            hm.told |= f[5] == LCP_MSG_MIRROR_INFO, hm.feed(f[5], f + 6, (int)n - 7), hy_came(f + 6, (int)n - 7, f[5]);
    }
    if (!hm.told && plat_ms() - hm.asked >= 500u)   /* (its answer lost, the ring full: again, as ScreenMirror.kt) */
        hm.asked = plat_ms(), hm_send((const uint8_t[]){1}, 1, LCP_CMD_WATCH);
    if (hm.rec)
        hm_w32(2), hm_w32(plat_ms()), hm_w32(hm.at - from), fwrite(hsx_out + from, 1, hm.at - from, hm.rec);
    if (hm.at > HSX_KEEP / 2u) {                    /* (what has been read makes room) */
        const uint32_t at = hm.at;
        memmove(hsx_out, hsx_out + at, hsx_n - at);
        hsx_n -= at, hm.left -= at, hm.at = 0;
        for (int i = 0; i < 8; i++)
            hm.had[i] -= hm.had[i] < at ? hm.had[i] : at;
    }
    if (!hm.rec)
        hm_levels(hm.peaks(ui_peak), hm.pads(hm.drawn)), hm.tick(ui.frame);   /* (the meters come rounded: compared as they are) */
    const int words = hm.frame(plat_ms());
    hm.drew |= words > 0, hm.old |= !hm.drew && !hm.waits();
    if (hm.rec) {
        uint32_t h = 2166136261u;
        const uint8_t *l = (const uint8_t *)hm.list();
        for (int i = 0; i < words * 2; i++)
            h = (h ^ l[i]) * 16777619u;
        hm_w32((uint32_t)words), hm_w32(h);
    }
    hm.play();
    uint8_t a[16];
    for (int n; (n = hm.ask(a)) > 0;) {
        if (hm.rec)
            hm_w32((uint32_t)n), fwrite(a, 1, (size_t)n, hm.rec);
        hy_asked(a, n);
        const uint32_t w = hm.asks_w++ & 255;
        hm.asks[w].due = hm.frames + hm.lag, hm.asks[w].n = (uint8_t)n;
        memcpy(hm.asks[w].a, a, (size_t)n);
    }
    for (uint32_t in = 0; hm.asks_r != hm.asks_w && hm.asks[hm.asks_r & 255].due <= hm.frames; hm.asks_r++)
        if ((in += hm.asks[hm.asks_r & 255].n + 10u) <= HM_IN)   /* (F0 to F7, two bytes of its length; what is over is lost) */
            hm_send(hm.asks[hm.asks_r & 255].a, hm.asks[hm.asks_r & 255].n, LCP_CMD_WATCH);
    if (hm.rec)
        hm_w32(0);
    hm.frames++;
    if (plat_ms() - hm.last > 100u)                 /* (the FM-1's main loop held, reading its card: its screen stood still too) */
        hm.lacks += plat_ms() - hm.last, hm.aged_t += hm.aged_t ? plat_ms() - hm.last : 0, hm.turns_t += hm.turns_t ? plat_ms() - hm.last : 0;
    hm.last = plat_ms();
    hm.waited += hm.waits() != 0;
    if (!hm.told)
        hm.lacks = plat_ms();                       /* (a value's wait: from the answer on) */
    const int aged = hm.aged(), turns = hm.turns();
    hm_turn(hm.waits(), aged);
    hm.quiet = hm.waits() || (aged && !hm.rate) || hm.tx - tx > (long)HSX_RING ? 0 : hm.quiet + 1;   /* (much changed at once: more is to come) */
    hsx_q = 0;
    host_mirror_room();
    hm.aged_t = aged ? hm.aged_t ? hm.aged_t : plat_ms() : 0;   /* (drawn from values as they were: a wait too, for the most it may last) */
    if (aged && (int)(plat_ms() - hm.aged_t) > hm.wait_ms)
        hm.wait_ms = (int)(plat_ms() - hm.aged_t);
    hm.turns_t = turns ? hm.turns_t ? hm.turns_t : plat_ms() : 0;   /* (and steps that take turns, after an edit: since then, or since one */
    const int since = turns && (int)(plat_ms() - hm.turns_t) + 1 < turns ? (int)(plat_ms() - hm.turns_t) + 1 : turns;   /* lost its slot) */
    hm.wait_ms = since > hm.wait_ms ? since : hm.wait_ms;
    if (hm.waits()) {
        if (hy.f)
            hy_frame();
        if ((int)(plat_ms() - hm.lacks) > hm.wait_ms)
            hm.wait_ms = (int)(plat_ms() - hm.lacks);
    } else {
        if (plat_ms() - hm.lacks > 20u && hm.nwaits < 4096)
            hm.waits_at[hm.nwaits] = (uint8_t)((lst.open ? 64 : 0) + ui.page), hm.waits_ms[hm.nwaits++] = (uint16_t)(plat_ms() - hm.lacks);
        if (hy.f)
            hy_end(plat_ms() - hm.lacks);
        hm.lacks = plat_ms();
    }
    static uint16_t was[2][240 * 240];
    const int from_px = *hm.app ? 240 * 20 : 0, to_px = 240 * (*hm.app ? TAG_Y + TAG_H : 240);   /* (what is compared: the
                                                     * app's page, to the foot of the line under its picture) */
    const size_t npx = (size_t)(to_px - from_px) * 2u;
    if (memcmp(was[0], fb + from_px, npx) || memcmp(was[1], hm.px[0] + from_px, npx))
        memcpy(was[0], fb + from_px, npx), memcpy(was[1], hm.px[0] + from_px, npx), hm.moved = plat_ms();
    if (!*hm.app)
        hm_walk();
    const int page = (lst.open ? 64 : 0) + ui.page;
    if (hm.pic) {                                   /* (the app's picture alone, whatever type the FM-1 has: run.py's types) */
        uint32_t h = 2166136261u;
        for (int i = 0; i < 240 * 240; i++)
            h = (h ^ hm.px[0][i]) * 16777619u;
        const uint32_t w[3] = {plat_ms(), hm.quiet < 2 ? 0xFFFFFFFFu : (uint32_t)page, h};
        fwrite(w, 4, 3, hm.pic);
        if (getenv("SPOOL_MIRROR_PIC_MS") && (uint32_t)atoi(getenv("SPOOL_MIRROR_PIC_MS")) == plat_ms())
            hm_shot(page);
        return;
    }
    /* since when each pixel differs: a wrong step beside a playhead that moves on. From when the app has the page (till
     * then it waits), and only on the pages of the sequencer, where nothing runs by itself (an LFO's wave, a kit's flashes fading, the meters: each side has its own; Arrange's
     * fall from the top when it is drawn within 250 ms of a start, as only this one can) */
    static uint32_t odd[240 * 240];
    int none = 0;                                   /* (the app's: the page under a list; the small type is all it has) */
    if (*hm.app) {
        none = lst.open || ui.ask || large_type();
#if LOOM_CARD
        none |= cfb.on;
#endif
    }
    const int still = lst.open || (ui.page <= P_GRID && (ui.page != P_ARRANGE || plat_ms() > 2500u)) || ui.page == P_THROWS ||
                      (ui.page >= P_PLAYERS && ui.page <= P_WEAVE) || ui.page == P_MOD || ui.page == P_NOFX;
    if (!*hm.app)                                   /* (whose pictures glide; not while one counts in percent) */
        hm_near(page, hm.quiet >= 2 && !smp_preparing(smp_shown(inst_trk())));
    for (int i = from_px; i < to_px; i++)
        odd[i] = !still || none || (hm.turning & 1) || fb[i] == hm.px[0][i] ? 0 : odd[i] ? odd[i] : hm.quiet < 2 ? 0 : plat_ms();
    if (hm.quiet < 2 || none)
        return;
    int bad = 0, list = 0, old = 0;
    static uint32_t apart;                          /* (since when that header differs: the page's changes are not its own) */
    if (*hm.app) {                                  /* its header: what the FM-1 says, else nothing */
        const int says = plat_ms() < ui.msg_until || BT_PASSKEY() >= 0 || ((seq.count_in || seq.rec_wait) && playing());
        for (int i = 0; i < from_px; i++)
            bad += hm.px[0][i] != (says ? fb[i] : hm.px[0][0]);
        hm.says += says;
        apart = !bad ? 0 : apart ? apart : plat_ms();
        old = apart && plat_ms() - apart > STUCK_MS;
    }
    const int head = bad;
    for (int i = from_px; i < to_px; i++)
        old += odd[i] && plat_ms() - odd[i] > STUCK_MS,
        bad += fb[i] != hm.px[0][i], list += hm.px[0][i] != hm.px[1][i] && hm_far(hm.px[0][i], hm.px[1][i]);
    hm.settled++, hm.page[page].n++;
    hm.bad += bad != 0, hm.page[page].bad += bad != 0, hm.list_bad += list != 0;
    hm.worst = bad > hm.worst ? bad : hm.worst, hm.list_worst = list > hm.list_worst ? list : hm.list_worst;
    hm.page[page].worst = bad > hm.page[page].worst ? bad : hm.page[page].worst;
    if (!bad)
        return;
    const int stuck = !aged && !turns && (old || (bad > head && plat_ms() - hm.moved > STUCK_MS));   /* (aged: a wait, which has its limit) */
    if (stuck && hy.f)
        hy_stuck(page);
    hm.page[page].stuck += stuck;
    if (stuck || !(getenv("SPOOL_MIRROR_STUCK") || hw))
        hm_shot(page);
}
