/* SPDX-License-Identifier: MPL-2.0 */
/* The firmware itself beside the companion app's sample code (clients/shared samples/), for app_samples.mjs: LOOM-8 in
 * the simulator, asked over stdin, a line an answer.
 *   sx HEX          a SysEx message through app/samples.c: its answer in hex, or "-" for none
 *   restart         the FM-1 off and on, as far as the bank goes: how many entries it has then
 *   image           the bank's two windows in flash, hex
 *   project HEX,..  a project's stored objects into slot 1, loaded as the FM-1 loads them (each format's migration): "no",
 *                   or what it plays as app_card_used and ms_used_but have it for the card build (lcard.c, lmulti.c):
 *                   the sample values' mask, the 909 cymbals', the instruments'; then jacquard's tables past the built-in
 *   make SEED FMT N a project of format FMT (10..the newest), its tracks, kits and up to N lanes of locks at random from
 *                   SEED: its stored objects as "project" takes them
 *   layout          the pattern store's lengths and where its lanes are, as the formats have it
 * Built by app_samples.sh, with the flags of build.sh --host. */
#define main sim_main
#include "host/plat_host.c"
#undef main

static uint8_t raw[1 << 20];
static uint32_t unhex(const char *h, uint8_t *o, uint32_t max)
{
    uint32_t n = 0;
    unsigned v;
    while (n < max && isxdigit((unsigned char)h[0]) && isxdigit((unsigned char)h[1]) && sscanf(h, "%2x", &v) == 1)
        o[n++] = (uint8_t)v, h += 2;
    return n;
}
static void hex(const uint8_t *p, uint32_t n)
{
    while (n--)
        printf("%02x", *p++);
}
static void project(char *s)
{
    uint64_t smp = 0, wt = 0;
    uint32_t cym = 0, inst = 0;
    int nt = 0;                                      /* jacquard's built-in tables */
    store_ready();
    for (int k = 0; k < PROJ_NOBJ; k++) {
        char *e = strchr(s, ',');
        if (e)
            *e = 0;
        store_len[OBJ_PROJ(0, k)] = (int)unhex(s, store[OBJ_PROJ(0, k)], PLAT_STORE_MAX);
        if (!store_len[OBJ_PROJ(0, k)])
            store_len[OBJ_PROJ(0, k)] = -1;
        store_prev_len[OBJ_PROJ(0, k)] = -1;
        s = e ? e + 1 : s + strlen(s);
    }
    const int n = plat_store_load(OBJ_PROJ(0, 0), io_buf, sizeof io_buf);
    if (settings_unpack(n) || !settings_valid(&proj)) {
        puts("no");
        return;
    }
    project_load(0);
#if LOOM_CARD
    uint32_t m[CS_NW] = {0};
    app_card_used(m);
    for (int v = 0; v < smp_slots(); v++)
        if (m[lc_num(v) >> 5] >> (lc_num(v) & 31) & 1u)
            smp |= 1ull << v;
    for (int c = 0; c < LC_N909; c++)
        cym |= (m[(LC_909 + c) >> 5] >> ((LC_909 + c) & 31) & 1u) << c;
    inst = ms_used_insts();
#endif
    for (int t = 0; t < NTRK; t++)
        if (proj.trk[t].par[TP_ENGINE] == EG_JACQUARD) {
            wt |= 1ull << proj.trk[t].par[TP_E1];
            nt = tp_info_par(TP_E1, proj.trk[t].par)->hi + 1 - smp_wt_count();
        }
    for (int l = 0; l < NLANE; l++)
        if (pats.lane[l].used && pats.lane[l].trk < NTRK && pats.lane[l].param == TP_E1 &&
            proj.trk[pats.lane[l].trk].par[TP_ENGINE] == EG_JACQUARD)
            for (int i = 0; i < PAGE_STEPS; i++)
                if (pats.lane[l].val[i] != LOCK_NONE)
                    wt |= 1ull << pats.lane[l].val[i];
    printf("%llx %x %x %llx\n", (unsigned long long)smp, cym, inst, (unsigned long long)(wt >> nt));
}

static uint32_t rnd;
static uint32_t below(uint32_t n)
{
    rnd ^= rnd << 13, rnd ^= rnd >> 17, rnd ^= rnd << 5;
    return rnd % n;
}
static uint8_t out[NSTREAM * PLAT_STORE_MAX + sizeof(settings_t)];
static uint32_t nout;
static int to_out(void *ctx, const uint8_t *p, uint32_t n)
{
    (void)ctx;
    memcpy(out + nout, p, n);
    nout += n;
    return 0;
}
/* what project_save writes, but in any format it ever wrote: the settings' tracks shorter, the patterns on no pages */
static void make(uint32_t seed, uint32_t fmt, int lanes)
{
    static uint8_t all[sizeof(patterns_t)], trk[sizeof proj.trk + 64];
    static const uint8_t EG[] = {EG_SAMPLE, EG_SLICE, EG_TULLE, EG_JACQUARD, EG_MULTI, EG_DRUMLINE, EG_DRUMLINE};
    const uint32_t ntp = fmt >= 39u ? NTP : fmt >= 36u ? NTP38 : fmt >= 28u ? NTP35 : fmt >= 26u ? NTP27 : fmt >= 25u ? NTP25
                       : fmt >= 24u ? NTP24 : fmt >= 23u ? NTP23 : fmt >= 22u ? NTP22 : fmt >= 19u ? NTP21
                       : fmt >= 16u ? NTP18 : fmt >= 15u ? NTP15 : NTP14;
    const uint32_t hdr = fmt >= 31u ? SET_HDR : fmt >= 30u ? SET_HDR30 : SET_HDR29;
    const uint32_t len = fmt >= 40u ? RAW_LEN : fmt >= 32u ? RAW_LEN39 : fmt >= 18u ? RAW_LEN31 : fmt >= 12u ? RAW_LEN17
                       : fmt == 11u ? RAW_LEN11 : RAW_LEN10;
    lz_sink_t sink = {to_out, 0};
    uint32_t n = 0, at;
    rnd = seed * 2654435761u | 1u;
    project_defaults();
    patterns_init(&pats);
    for (int t = 0; t < NTRK; t++) {
        uint8_t *p = proj.trk[t].par;
        p[TP_ENGINE] = below(8) ? EG[below(sizeof EG)] : (uint8_t)below(NENGINE);
        p[TP_E1] = (uint8_t)below(below(6) ? 56 : 256);
        for (int k = 0; k < NDRUM && (lanes == NLANE || p[TP_ENGINE] == EG_DRUMLINE); k++) {
            p[TP_DRUM(k, DP_MODEL)] = (uint8_t)(below(3) ? DM_SAMPLE : below(34));
            p[TP_DRUM(k, DP_K1)] = (uint8_t)below(below(6) ? 56 : 256);
        }
    }
    for (int l = 0; l < lanes; l++) {
        lane_t *ln = &pats.lane[l];
        if (!below(3))
            continue;
        ln->used = (uint8_t)(1u + below(255));
        ln->trk = (uint8_t)(below(8) ? below(NTRK) : below(0x68));
        ln->pat = (uint8_t)(below(12) ? below(NPATT) : below(256));
        ln->param = (uint16_t)(!below(6) ? below(NTP) : !below(8) ? 0xFF00u + below(256) : below(2) ? TP_E1 : TP_DRUM(below(NDRUM), DP_K1));
        for (int i = 0; i < PAGE_STEPS; i++)
            ln->val[i] = (uint8_t)(below(24) ? LOCK_NONE : below(below(8) ? 50 : 256));
    }
    proj.magic = PROJ_MAGIC;
    proj.format = fmt;
    for (int t = 0; t < NALLTRK; t++) {
        memcpy(trk + n, proj.trk[t].par, ntp);
        memcpy(trk + n + ntp, proj.trk[t].name, NAME_LEN + 4u);
        n += ntp + NAME_LEN + 4u;
    }
    if (fmt >= 34u) {
        memcpy(trk + n, proj.mixm, sizeof proj.mixm + sizeof proj.mixk);
        n += sizeof proj.mixm + sizeof proj.mixk;
    }
    hex((const uint8_t *)&proj, hdr);
    nout = 0;
    if (fmt >= 15u) {
        uint8_t l[4];
        lz_compress(trk, n, &sink);
        put32(l, nout);
        hex(l, 4);
        hex(out, nout);
    } else {
        hex(trk, n);
        for (at = hdr + n; at < SET_OLD; at++)
            hex((const uint8_t *)"", 1);
    }
    n = len;
    if (fmt >= 37u)
        memcpy(all, &pats, len);
    else {                                           /* (before 37: every pattern its own 64 steps, empty) */
        memset(all, 0, sizeof all);
        for (uint32_t k = 0; k < NSEQT * NPATT; k++)
            memcpy(all + k * OLD_TPAT + 768u, &pats.pat[k / NPATT][k % NPATT], TPAT_SET);
        n = len - PAT_GROW;
        memcpy(all + OLD_PATS, (const uint8_t *)&pats + OLD_PATS + PAT_GROW, n - OLD_PATS);
    }
    nout = STREAM_HDR;
    put32(out, PROJ_STREAM);
    put32(out + 4, n);
    put32(out + 8, crc32_of(all, n));
    lz_compress(all, n, &sink);
    put32(out + 12, nout - STREAM_HDR);
    for (at = 0; at < nout;) {
        uint32_t room = at ? PLAT_STORE_MAX - 4u : PLAT_STORE_MAX;
        if (room > nout - at)
            room = nout - at;
        printf(at ? ",02000000" : ",");
        hex(out + at, room);
        at += room;
    }
    putchar('\n');
}
int main(void)
{
    static char line[1 << 21];
    boot();
    printf("ready\n");
    fflush(stdout);
    while (fgets(line, sizeof line, stdin)) {
        line[strcspn(line, "\n")] = 0;
        if (!strncmp(line, "sx ", 3)) {
            const uint32_t n = unhex(line + 3, raw, sizeof raw);
            rp.n = 0;
            if (n > 2u && raw[0] == 0xF0 && raw[n - 1u] == 0xF7)
                smp_frame(raw + 1, n - 2u);
            if (rp.n)
                hex(rp.b, rp.n);
            else
                putchar('-');
            putchar('\n');
        } else if (!strcmp(line, "restart")) {
            sb_open = 0;
            printf("%d\n", smp_user_scan());
#if !LOOM_CARD
        } else if (!strcmp(line, "image")) {
            for (int r = 0; r < SMP_NREG; r++)
                hex(plat_data(smp_reg_off(r)), smp_reg_size(r));
            putchar('\n');
#endif
        } else if (!strncmp(line, "project ", 8))
            project(line + 8);
        else if (!strncmp(line, "make ", 5)) {
            unsigned seed = 0, fmt = PROJ_FORMAT, lanes = NLANE;
            sscanf(line + 5, "%u %u %u", &seed, &fmt, &lanes);
            make(seed, fmt, lanes < NLANE ? (int)lanes : NLANE);
        }
        else if (!strcmp(line, "layout"))
            printf("%u %u %u %u %u %u lanes %u (before 37: %u) of %u, %u B; %u instruments\n", (unsigned)RAW_LEN, (unsigned)RAW_LEN39,
                   (unsigned)RAW_LEN31, (unsigned)RAW_LEN17, (unsigned)RAW_LEN11, (unsigned)RAW_LEN10,
                   (unsigned)offsetof(patterns_t, lane), (unsigned)(offsetof(patterns_t, lane) - PAT_GROW), (unsigned)NLANE,
                   (unsigned)sizeof(lane_t), (unsigned)MS_NINST);
        fflush(stdout);
    }
    return 0;
}
