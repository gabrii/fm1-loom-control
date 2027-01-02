/* SPDX-License-Identifier: MPL-2.0 */
/* Live Control Protocol (LCP v1) firmware module (controller.h).
 *
 * Compact unified pack-compare-emit design: each state section has ONE packer used by both
 * initial snapshots and live delta detection, keeping flash and RAM footprint minimal.
 *
 * Memory placement:
 *   - ctl main-loop state + RX buffer + delta cache + ctl_ble_q[32] in SRAM .bss (~360 B total;
 *     keeps NOINIT/.spare, .cache_ram (2-way 8192 B), and SRAM pool headroom within upstream budgets). */

/* ---- BLE SysEx TX stream (plat_ble_stream: lock-free single-producer ring) ---- */
#define CTL_BQ 32u                                     /* 32 USB-MIDI packets = 96 SysEx bytes (128 B) */
static uint32_t ctl_ble_q[CTL_BQ];
static volatile uint32_t ctl_ble_w, ctl_ble_r;
static uint8_t ctl_ble_ok;

static int ctl_ble_peek(uint32_t *pkt)
{
    uint32_t r = ctl_ble_r;
    if (r == ctl_ble_w)
        return 0;
    *pkt = ctl_ble_q[r & (CTL_BQ - 1u)];
    return 1;
}
static void ctl_ble_pop(void)
{
    if (ctl_ble_r != ctl_ble_w)
        ctl_ble_r++;
}
static int ctl_ble_mid(void)
{
    uint32_t r = ctl_ble_r;
    return r != ctl_ble_w && ((ctl_ble_q[r & (CTL_BQ - 1u)] >> 8) & 0xFFu) != 0xF0u;
}
static const struct plat_ble_stream CTL_BLE_STREAM = {ctl_ble_peek, ctl_ble_pop, ctl_ble_mid};

static void ctl_ble_push(const uint8_t *f, uint32_t n)
{
    uint32_t np = (n + 2u) / 3u, w = ctl_ble_w, i = 0, k = 0;
    if (np > CTL_BQ - (w - ctl_ble_r))
        return;
    while (i < n) {
        uint32_t rem = n - i, cin = rem > 3u ? 4u : 4u + rem;
        uint32_t b0 = f[i], b1 = rem > 1u ? f[i + 1u] : 0u, b2 = rem > 2u ? f[i + 2u] : 0u;
        i += rem > 3u ? 3u : rem;
        ctl_ble_q[(w + k++) & (CTL_BQ - 1u)] = cin | b0 << 8 | b1 << 16 | b2 << 24;
    }
    __asm__ volatile("" ::: "memory");
    ctl_ble_w = w + np;
}

/* ---- Main-loop session, RX buffer, snapshot cursor and wire-byte delta cache ---- */
#define CTL_RX_MAX 16u
#define CTL_CAPS_SUP (LCP_CAP_STATE | LCP_CAP_METERS | LCP_CAP_DRUM_HITS | LCP_CAP_AUTO_SNAP | LCP_CAP_PATSONG | LCP_CAP_MENU | \
                      LCP_CAP_MIRROR)
_Static_assert((CTL_CAPS_SUP | LCP_CAP_VERSION | LCP_CAP_THEME) == LCP_CAP_ALL, "every capability told is in LCP_CAP_ALL");

enum {
    SNAP_IDLE = 0,
    SNAP_BEGIN,
    SNAP_TRK0,
    SNAP_SEL = SNAP_TRK0 + NTRK,
    SNAP_SCENES,
    SNAP_TRANS,
    SNAP_MUTES,
    SNAP_PAT,
    SNAP_PRM0,
    SNAP_END = SNAP_PRM0 + LCP_NPARAM
};

static struct {                                  /* (the bytes first, then the halfwords: the fields used most sit where
                                                  * a short instruction reaches them) */
    uint8_t ports, caps, rev, proj_gen, seen_gen, flags, snap_stage, snap_to;
    uint8_t tw_trk, tw_pg, dw_trk, dw_pg, ext_trk, rx_n, rx_on, edited;
    uint8_t menu_gen, opt_row, opt_i;            /* (opt_row: 1 + the menu row whose values' names go out, from opt_i) */
    uint8_t meter_ms, meter_seq, snap_req, snap_sec, hello_pend;
    uint16_t tw_h, dw_h, step_t, last_ph, menu_h, usb_q_last, c_pat_h, c_apat_h;
    uint16_t mst_knob, mst_pos;                  /* (the MASTER knob as last taken; the volume as told: 0..4096) */
    uint32_t usb_sess, usb_stall_t, meter_send_t, ext_notes[4];
    uint8_t c_sel[4], c_smask[5], c_scene[6], c_trans[8], c_mute[11];
    uint8_t mpeak[NTRK], msent[NTRK];
    uint8_t c_pdesc[LCP_NPARAM], c_pval[LCP_NPARAM], c_plive[LCP_NPARAM], c_pflags[LCP_NPARAM];
    uint8_t hello_req, hello_caps;               /* (of the HELLO whose reply waits: its number, and its caps_hi) */
    uint16_t c_trk_h[NTRK], menu_id, menu_row_h[LIST_ROWS];
    uint8_t rx[CTL_RX_MAX];
} ctl;
#define CTL_F_REC_HOLD 1u
#define CTL_F_STEP_HLD 2u

static int ctl_rec_held(void) { return ctl.ports && (ctl.flags & CTL_F_REC_HOLD); }

static void ctl_end_step_hold(void)
{
    ui.held = 0;
    ui.wv_step = 0xFF;
    smv.keys = 0;
    smv.on &= smv.rot;
    ui.lockpg = ui.trickpg = 0;
    lst.open = 0;
    ctl.flags &= (uint8_t)~CTL_F_STEP_HLD;
}

/* a step pad let go soon after it went down, nothing done while it was held: a tap */
static int ctl_tapped(void) { return !ui.held_used && (uint16_t)(plat_ms() - ctl.step_t) < STEP_TAP_MS; }
static void ctl_pad_up(int w)                    /* a held step's pad let go */
{
    ui.held &= (uint16_t)~(1u << w);
    if (!ui.held) ctl_end_step_hold();
    else held_first_fix();
    ui.touched = -1;
}

static void ctl_clear_remote_holds(void)
{
    ctl.flags &= (uint8_t)~CTL_F_REC_HOLD;
    if (ctl.flags & CTL_F_STEP_HLD)
        ctl_end_step_hold();
}

#define CTL_USB_STALL_MS 600u

static int ctl_usb_dead(uint32_t now)
{
    if (!plat_usb_alive() || plat_usb_session() != ctl.usb_sess)
        return 1;
    const uint32_t q = plat_sysex_queued(), last = ctl.usb_q_last;
    ctl.usb_q_last = (uint16_t)q;
    if (q == 0u || q < last) {
        ctl.usb_stall_t = now;
        return 0;
    }
    return now - ctl.usb_stall_t >= CTL_USB_STALL_MS;
}

static void ctl_clear_ext_notes(int release_brain)
{
    if (release_brain && ctl.ext_trk == AUX_BRAIN) {
        for (int w = 0; w < 4; w++) {
            uint32_t bits = ctl.ext_notes[w];
            while (bits) {
                int n = (w << 5) + __builtin_ctz(bits);
                bits &= bits - 1u;
                engine_brain_key(n, 0);
                chord_del(n);
            }
        }
    }
    memset(ctl.ext_notes, 0, sizeof ctl.ext_notes);
}

/* ---- The screen mirror (mirror.h): the chunks watched, each with the hash of what was sent of it ---- */
#define MIR_SLOTS 96u                                /* (a page reads 87 at most, and the steps of a long pattern: they
                                                      * take turns, clients/mirror core/api.c HELD) */
#define MIR_OFF 0x1FFFu                              /* (no chunk) */
#define MIR_NEW 0x7FFFFu                             /* (not sent yet; the prime that the hashes are of: ctl_mirror) */
#include "mirror.h"
_Static_assert(MIR_N <= MIR_OFF, "a chunk's number in 13 bits");
static struct { uint32_t chunk : 13, sent : 19; } mir_slot[MIR_SLOTS];   /* (in the app: this one, as far as it knows) */
/* A chunk's hash: what its bytes leave over by a prime, 2^19 - 1, so a value of 16 bits that changes always changes it,
 * and 5535 is a factor with which any two bytes do as well. One that did not would stay old in the app */
static uint32_t mir_hash(const uint32_t w[MIR_CH / 4u])
{
    uint32_t h = 0;
    for (uint32_t k = 0; k < MIR_CH / 2u; k++)
        h = h * 5535u + (w[k / 2u] >> k % 2u * 16u & 0xFFFFu), h = (h & MIR_NEW) + (h >> 19);
    return h >= MIR_NEW ? h - MIR_NEW : h;
}
/* the sum of eight slots, from g * 8 on: what each watches and what was sent of it, seven bits of it (which: by). The app
 * has its own of what came: where they differ, a message was lost */
static uint32_t mir_sum(uint32_t g, uint32_t by)
{
    uint32_t n = 0;
    for (uint32_t s = g * 8u; s < g * 8u + 8u; s++)
        n += (mir_slot[s].chunk + mir_slot[s].sent) >> (by & 7u);
    return n & 0x7Fu;
}
static uint8_t mir_on, mir_next, mir_due;           /* the ports that watch (another app's gets none of it, and does not hold
                                                      * it up); the slot looked at first; how many of this pass are left */
static uint16_t mir_t;                               /* when the pass began */
#ifndef MIR_MS
#define MIR_MS 100u                                  /* a value that keeps changing goes out so often; */
#define MIR_IN_MS 32u                                /* just after a key, a button or a knob, so often */
#endif

static void ctl_drop_port(uint32_t port)
{
    ctl.ports &= (uint8_t)~port;
    mir_on &= (uint8_t)~port;
    ctl.hello_pend &= (uint8_t)~port;
    ctl.snap_to &= (uint8_t)~port;
    theme_drop(port);
    if (port & TO_BLE_HOST)
        ctl_ble_r = ctl_ble_w;
    if (!ctl.ports) {
        ctl.snap_stage = SNAP_IDLE;
        ctl.dw_trk = ctl.tw_trk = 0;
        ctl.last_ph = 0xFFFFu;
        ctl_clear_remote_holds();
        ctl_clear_ext_notes(1);
    }
}

/* ---- Core framing & tiny shared helpers ---- */
static uint8_t *ctl_p14(uint8_t *p, uint32_t v)
{
    p[0] = (uint8_t)(v & 0x7Fu);
    p[1] = (uint8_t)((v >> 7) & 0x7Fu);
    return p + 2;
}

static uint32_t ctl_u14(const uint8_t *p)
{
    return (uint32_t)p[0] | ((uint32_t)p[1] << 7);
}

static int ctl_trk(uint8_t x)
{
    int t = x == LCP_NONE_7 ? inst_trk() : (int)x;
    return (unsigned)t < NTRK ? t : -1;
}

static const uint8_t CTL_AUX4[4] = {AUX_BRAIN, AUX_PUNCH, AUX_WEAVE, AUX_MOD};

static int ctl_pat_trk(uint8_t x)
{
    if (x == LCP_NONE_7) {
        if (mod_sel())
            return AUX_MOD;
        int s = sel_trk();
        return (is_seqt(s) || s == AUX_WEAVE) ? s : inst_trk();
    }
    return (x < NSEQT || x == AUX_WEAVE || x == AUX_MOD) ? (int)x : -1;
}

static void ctl_enc(int role, int32_t e)         /* an encoder turned, as if by hand (SELECT, PRESETS, ALGORITHM) */
{
    int32_t ev[NE] = {0};
    ev[role] = e;
    if (e && !ui.ask)
        encoders(ev);
}
/* step a single drum key's sound (snd: 0..DL_NSOUND-1) across factory & user kits without touching the other keys */
static uint8_t kit_snd_last[DL_NSOUND];
static uint8_t kit_snd_trk = 0xFFu;
static int kit_snd_load(int k, uint8_t *img)
{
    if (k < NFKITS) {
        kit_factory(k, img);
        return 0;
    }
    return kit_load(k - NFKITS, img);
}
static int kit_snd_part(uint8_t *par, const uint8_t *img, uint32_t n, int put)
{
    if (put)
        memcpy(par, img, n);
    return put || !memcmp(par, img, n);
}
static __attribute__((noinline)) int kit_snd_io(uint8_t *par, const uint8_t *img, int snd, int put)   /* the key's
                                                  * parameters from the kit's; put 0: the same as they are? */
{
    const uint8_t *im = img + NAME_LEN + NTP_SOUND - TP_DRUM0;
    return kit_snd_part(par + TP_DRUM(snd, 0), im + TP_DRUM(snd, 0), DP_N, put) &&
           kit_snd_part(par + TP_DRUMX(snd, 0), im + TP_DRUMX(snd, 0), DPX_N, put) &&
           kit_snd_part(par + TP_DFE(snd, 0), img + KIT_LEN17 + snd * DFE_N, DFE_N, put);
}
static void kit_sound_step(int trk, int snd, int d)
{
    uint8_t img[KIT_LEN], *par = proj.trk[trk].par;
    char t[24], a[24];
    int at = -1, to, all, k;
    if (!is_drum(trk) || snd < 0 || snd >= DL_NSOUND)
        return;
    for (int i = -2; i < NKITS && at < 0; i++) {
        k = i == -2 ? (kit_snd_trk == (uint8_t)trk ? kit_snd_last[snd] : NKITS)
          : i == -1 ? ui.pick_kit
                    : i;
        if (k < NKITS && (k < NFKITS || user_kit_name[k - NFKITS][0]) &&
            kit_snd_load(k, img) >= 0 && kit_snd_io(par, img, snd, 0))
            at = k;
    }
    k = kit_next_slot(at, d, &to, &all);
    if (kit_snd_load(k, img) < 0)
        return;
    if (!(plat_ms() - kit_step_t < UNDO_RUN_MS && undo.valid && undo.kind == U_SOUND && undo.trk == trk)) {
        undo.t = plat_ms() - UNDO_RUN_MS;
        undo_sound(trk);
    }
    kit_snd_io(par, img, snd, 1);
    if (par[TP_DRUM(snd, DP_MODEL)] >= NDM)
        par[TP_DRUM(snd, DP_MODEL)] = DM_KICK;
    engine_set_all(trk);
    mark_dirty();
    kit_step_t = plat_ms();
    if (kit_snd_trk != (uint8_t)trk) {
        memset(kit_snd_last, NKITS, sizeof kit_snd_last);
        kit_snd_trk = (uint8_t)trk;
    }
    kit_snd_last[snd] = (uint8_t)k;
    kit_label(k, t);
    s_num(s_num(s_cat(a, nm_at(DL_SOUND_NAME, snd)), " ", (uint32_t)to + 1u), "/", (uint32_t)all);
    say(a, t);
}
static int ctl_kit_trk(int pref)
{
    if (pref >= 0 && is_drum(pref))
        return pref;
    for (int t = 0; t < NTRK; t++)
        if (is_drum(t))
            return t;
    return -1;
}

static __attribute__((noinline)) int ctl_on_steps(int t)   /* t's steps are what the FM-1 shows */
{
    return t == AUX_MOD ? mod_sel() && ui.page == P_MOD : t == sel_trk() && !mod_sel() && steps_page(ui.page);
}
static wvpat_t *ctl_wv(void) { return &pats.weave[pats.scene[cur_scene()].weave % NPATT]; }   /* the scene's weave */
static __attribute__((noinline)) int ctl_wv_len(const wvpat_t *wp) { return wp->len < 1 ? 16 : wp->len > WV_NSTEP ? WV_NSTEP : wp->len; }

static __attribute__((noinline)) void ctl_show_page(int p)   /* page p, no knob's value left up */
{
    ui.page = (uint8_t)p;
    ui.touched = -1;
}
static void ctl_show_mod(void)                   /* the MOD page, and back from it to where it was */
{
    if (ui.page != P_MOD) {
        ui.mod_from = ui.page;
        ctl_show_page(P_MOD);
    }
}

static int ctl_mod_len(void) { return clampi(md_len(&pats.mod[mod_pat_now()]), 1, MOD_STEPS); }
static void ctl_bump_rev(void) { ctl.rev = (uint8_t)((ctl.rev + 1u) & 0x7Fu); }
static void ctl_midi_trk(void) { eng_midi_trk = (proj.rsv[3] & OTHER_CH_OFF) ? 0xFFu : (uint8_t)inst_trk(); }

static uint8_t ctl_pk_q(uint32_t pk)
{
    if (pk <= 64u)
        return 0u;
    int msb = 31 - __builtin_clz(pk);
    int l = ((msb - 6) << 4) | (int)((pk >> (msb - 4)) & 15u);
    uint32_t q = 1u + ((uint32_t)l * 113u >> 7);
    return (uint8_t)(q > 127u ? 127u : q);
}

static uint32_t ctl_tx_free(uint32_t to)             /* the bytes a message may have now */
{
    uint32_t n = (to & TO_USB) ? plat_sysex_room() : 0xFFFFu;
    const uint32_t ble = (CTL_BQ - (ctl_ble_w - ctl_ble_r)) * 3u;
    return (to & TO_BLE_HOST) && ble < n ? ble : n;
}
static int ctl_tx_room(uint32_t to, uint32_t bytes) { return ctl_tx_free(to) >= bytes; }

static void ctl_emit(uint32_t to, uint8_t msg, const uint8_t *body, uint32_t n, int with_rev)
{
    uint8_t f[CTL_BQ * 3u];                          /* (not rp.b: a project's answer waits there, or the radio reads it) */
    uint32_t k = 6u;
    if (n + 7u + (with_rev != 0) > sizeof f)
        return;
    f[0] = 0xF0u; f[1] = LCP_HDR0; f[2] = LCP_HDR1; f[3] = LCP_HDR2;
    f[4] = LCP_VER; f[5] = msg;
    if (with_rev) {
        if (with_rev > 1)
            ctl_bump_rev();
        f[k++] = ctl.rev;
    }
    for (uint32_t i = 0; i < n; i++)
        f[k++] = body[i] & 0x7Fu;
    f[k++] = 0xF7u;
    if ((to & TO_USB) && plat_sysex_room() >= k)
        plat_sysex_send(f, k);
    if (to & TO_BLE_HOST) {
        if (ctl_ble_ok)
            ctl_ble_push(f, k);
#ifdef PLAT_HOST
        else
            plat_sysex_send(f, k);
#endif
    }
}

/* hi: the HELLO's caps_hi. Only an app that asks for them there is told that LCP_CMD_VERSION is answered and LCP_CMD_THEME is
 * there: to one from before them, the reply is what it always was */
static void ctl_emit_hello_reply(uint32_t to, uint8_t req, uint8_t hi)
{
    int kt = ctl_kit_trk(inst_trk());
    uint8_t kn0 = kt >= 0 ? (uint8_t)(kit_note0(proj.trk[kt].par) & 0x7Fu) : KIT_NOTE0;
    uint8_t rep[12] = {req, LCP_VER, 0u, 48u, CTL_CAPS_SUP & 0x7Fu,
                       CTL_CAPS_SUP >> 7 | (hi & (LCP_CAP_VERSION | LCP_CAP_THEME) >> 7),
                       NTRK, NSCENE, kn0, ctl.proj_gen, proj_slot < NPROJ ? proj_slot : LCP_NONE_7, ctl.rev};
    ctl_emit(to, LCP_MSG_HELLO_REPLY, rep, 12u, 0);
}

/* the two numbers as a text in the image, for the tool that makes a release (tools/release_list.py) */
static const char spool_numbers[] __attribute__((used, retain)) = SPOOL_NUMBERS;
static const char pages_id[] __attribute__((used, retain)) = MIR_ID_TEXT;

static int ctl_diff_emit(uint32_t to, uint8_t msg, const uint8_t *cur, uint8_t *cache, uint32_t n, int force)
{
    if (!force && memcmp(cur, cache, n) == 0)
        return 0;
    if (!ctl_tx_room(to, n + 8u))
        return 0;
    memcpy(cache, cur, n);
    ctl_emit(to, msg, cur, n, force ? 1 : 2);
    return 1;
}

static void ctl_h16_emit(uint32_t to, uint8_t msg, const uint8_t *b, uint32_t n, uint16_t *cache, int force)
{
    uint32_t h = 2166136261u;
    for (uint32_t i = 0; i < n; i++)
        h = hash_u(h, b[i]);
    uint16_t h16 = (uint16_t)(h ^ (h >> 16));
    if ((!force && h16 == *cache) || !ctl_tx_room(to, n + 8u))
        return;
    *cache = h16;
    ctl_emit(to, msg, b, n, force ? 1 : 2);
}

static void ctl_inv_pdesc(int p0, int p1)
{
    for (int p = p0; p < p1; p++)
        ctl.c_pdesc[p] ^= 0xFFu;
}

static uint32_t ctl_put_str(uint8_t *dst, const char *s, uint32_t max)
{
    uint32_t n = 0;
    char tb[TXT_MAX];                            /* (a packed text: names.h) */
    if ((s = txt(s, tb)) != 0)
        while (n < max && s[n]) {
            uint8_t c = (uint8_t)s[n] & 0x7Fu;
            dst[++n] = c >= 0x20u ? c : ' ';
        }
    dst[0] = (uint8_t)n;
    return 1u + n;
}

/* ---- Always-mirrored Row 2 + FM-1 Top 4 Encoders (Row 1) ---- */
/* Map internal PAGE_NAME enum to stable LCP v1 wire page IDs
 * (P_EUC=38, Record Settings=39, Held Step=40, P_NOFX=41, P_CHORDS=42, P_GRID=43) */
static uint8_t ctl_wire_page(uint8_t p)
{
    return p < P_EUC ? p : p == P_EUC ? 38u : p == P_GRID ? 43u : p == P_NOFX ? 41u : p == P_CHORDS ? 42u
         : (uint8_t)(p - 2u - (p > P_CHORDS));
}

static uint8_t ctl_r2_page(void)
{
    if (rec_settings())
        return 39u;
    if (step_held() || (ui.page == P_MOD && ui.held) ||
        (steps_page(ui.page) && sel_trk() == AUX_WEAVE && ui.wv_step < WV_NSTEP))
        return 40u;
    return ctl_wire_page(ui.page);
}

typedef struct {
    int tp;
    uint8_t flags, mirrored;
    uint16_t lo, hi, val;
    int16_t live;
    const char *name;
    char txt[24];
} ctl_pdesc_t;

/* ---- What a knob or a SEL list's row is one of: names (nm's, by id, or a parameter's own texts), or an amount from its
 * first to its last ---- */
#define CTL_MAX_OPTS 126                         /* (more: turned by steps) */
#define CTL_MULTI_AT 11                          /* EG_MULTI's place in EG_ORDER */
static int ctl_eg_nth(int i) { return EG_ORDER[i + (!LOOM_CARD && i >= CTL_MULTI_AT)]; }   /* (multi: the card's) */
enum { PQ_PAGE = 0xE0, PQ_SCENE, PQ_SLOT, PQ_KEY, PQ_PATT, PQ_SHAPE, PQ_SLICE, PQ_EFFECT, PQ_KBUS, PQ_FTYPE, PQ_KITS, PQ_SOUND,
       PQ_LANE, PQ_TRACK, PQ_COND, PQ_DIV, PQ_CHSET, PQ_CHTYPE };     /* (ids past the lists' own, A_*) */
typedef struct {
    names_t nm;                                  /* (0: none) */
    int16_t n, cur, p;                           /* how many, which (-1: none of them), the parameter (-1: none) */
    uint8_t id, tgt, lst, nm0;                   /* lst 0: an amount; nm0: the first of nm's */
} ctl_opts_t;
NAMES(CTL_OFF_ON, 2, "off", "on");
static int ctl_scene_nth(int i)                  /* the i-th scene in use */
{
    int s = 0;
    while (s < NSCENE - 1 && !(pats.scene[s].used && !i--))
        s++;
    return s;
}
static void ctl_sound(ctl_opts_t *o)             /* the kits there are, or the engine's presets, and which the track has */
{
    const int st = sel_trk();
    int n, q, t;
    if (is_drum(st)) {
        if ((t = kit_place(st)) < 0 && lst.open && ui.pick_kit < NKITS)
            t = ui.pick_kit;                     /* (no name of one: the kit its sounds are, as the list has it) */
        kit_next_slot(t < 0 ? 0 : t, 0, &q, &n);
        o->id = PQ_KITS; o->cur = (int16_t)(t < 0 ? -1 : q);
    } else
        o->id = PQ_SOUND, o->cur = (int16_t)preset_place(st, &n);
    o->n = (int16_t)n;
}
/* The volume: one for the MASTER knob and the controller. The knob has a place of its own, so once the controller has set
 * another volume the knob takes over without a jump: turned, it moves that volume as far towards 0 or the most as it went
 * itself, until both are the same. At 0 (the tests' silence too) nothing but the knob brings the sound back */
#define MST_STILL 24                             /* (of 4096: a knob nobody touches reads a little up and down) */
volatile uint16_t master_own;
static uint32_t ctl_mst(void)
{
    const uint32_t m = plat_master();
    return m && master_own ? master_own - 1u : m;
}
static int ctl_mst_val(void) { return (int)((ctl.mst_pos * 127u + 2048u) >> 12); }
static void ctl_mst_to(int v)
{
    const uint32_t m = plat_master();
    if (!m)
        return;
    ctl.mst_knob = (uint16_t)m;
    master_own = (uint16_t)(((uint32_t)clampi(v, 0, 127) * 4096u + 63u) / 127u + 1u);
    ctl.mst_pos = (uint16_t)ctl_mst();
}
static void ctl_mst_poll(void)
{
    const int32_t m = (int32_t)plat_master(), was = ctl.mst_knob, d = m - was;
    if (d >= MST_STILL || d <= -MST_STILL || (!m && was)) {
        if (master_own) {
            int32_t v = master_own - 1;
            v = d > 0 ? 4096 - (4096 - v) * (4096 - m) / (4096 - was) : v * m / was;
            master_own = v - m < MST_STILL && m - v < MST_STILL ? 0u : (uint16_t)(v + 1);
        }
        ctl.mst_knob = (uint16_t)m;
    }
    const int32_t p = (int32_t)ctl_mst(), o = p - ctl.mst_pos;
    if (master_own || o >= MST_STILL || o <= -MST_STILL || p < 16)
        ctl.mst_pos = (uint16_t)p;
}
/* The top four (pid 0..3): the volume; SELECT's pages; what PRESETS picks on the page shown (as ui.c presets); ALGORITHM's
 * tracks, or the MOD page's lanes */
static void ctl_top(int pid, ctl_opts_t *o)
{
    const int st = sel_trk(), pg = ui.page, seqt = is_seqt(st) || st == AUX_WEAVE;
    uint8_t L[NALLTRK + 1], mp[NTP];
    int n = 0, cur = -1, t, q;
    sl_t sl;
    memset(o, 0, sizeof *o);
    o->lst = 1; o->p = -1;
    if (pid == LCP_P_MASTER) {
        o->lst = 0; o->tgt = MODT_MST; o->p = MS_LEVEL;   /* (a plain number, as the master's level: its texts) */
        n = 128; cur = ctl_mst_val();
    } else if (lst.open) {
        ;
    } else if (pid == LCP_P_SELECT) {
        const int g = page_group(pg), n0 = n = group_n(g), d0 = cur = grp_index(pg);
        pages_now(&n, &cur);
        o->id = n == n0 && cur == d0 ? PQ_PAGE : 0u;
        n = n < 1 ? 1 : n; cur = cur < 0 ? 0 : cur;
    } else if (pid == LCP_P_ALGO || pg == P_MIX) {
        if (mod_sel() && pg == P_MOD && (n = mod_lanes_now(L)) > 0) {
            o->id = PQ_LANE;
            cur = ui.mod_lane < n ? ui.mod_lane : n - 1;
        } else {
            o->id = PQ_TRACK;
            n = track_ring(L, 1);
            t = mod_sel() && pg != P_MIX ? AUX_MOD : st;
            for (cur = n - 1; cur >= 0 && L[cur] != t; cur--)
                ;
        }
    } else if (sl_page()) {
        if (sl_now(&sl))
            o->id = PQ_SLICE, n = sl.n, cur = sl.k;
    } else if (pg == P_ARRANGE) {
        o->id = PQ_SCENE;
        for (int s = 0; s < NSCENE; s++)
            if (pats.scene[s].used) {
                if (s == cur_scene())
                    cur = n;
                n++;
            }
    } else if (pg == P_SONG) {
        o->id = PQ_SLOT;
        n = pats.song.len + (pats.song.len < NSONG);
        cur = ui.name_slot < n ? ui.name_slot : n - 1;
    } else if (is_drum(st) && (steps_page(pg) || pg == P_EUC)) {
        o->id = PQ_KEY;
        n = DL_NSOUND; cur = ui.dsound % DL_NSOUND;
    } else if (seqt && steps_page(pg)) {
        o->id = PQ_PATT;
        n = NPATT; cur = st == AUX_WEAVE ? pats.scene[cur_scene()].weave % NPATT : pat_none(st) ? -1 : cur_pat(st);
    } else if (pg == P_MOD) {
        if ((t = mod_lane_now()) >= 0)
            o->id = PQ_SHAPE, o->nm = LANE_SHAPE_NAME, n = NLS, cur = lane_shape(&pats.lane[t]);
    } else if (slot_pg(pg) >= 0 || is_fx(st)) {
        const uint8_t *par = slot_vals(slot_pg(pg) >= 0 ? pg : fx_pg(st), mp, &t, &q);
        o->id = PQ_EFFECT;
        n = NEF;
        for (cur = NEF - 1; cur > 0 && EFX_ORDER[cur] != par[TP_SLOT[q][SL_EF]]; cur--)
            ;
    } else if ((pg == P_FILTER || pg == P_KITF) && !is_aux(st)) {
        const uint8_t *par = proj.trk[st].par;
        const tp_info_t *in = tp_info_par(q = ftype_param(st, pg), par);
        o->id = PQ_FTYPE; o->nm = in->names; n = in->hi + 1; cur = par[q];
        if (is_drum(st) && q == TP_FTYPE)
            o->id = PQ_KBUS, o->nm = CTL_OFF_ON, n = 2, cur = par[TP_FTYPE] == FT_DYNAMIC;
    } else if (pg == P_CHORDS) {
        o->id = PQ_CHSET;
        n = pad_last(st) + 1; cur = pad_set(st);
    } else if (pg >= P_ENGINE && pg <= P_PLAYERS3 && !is_aux(st) && !is_midi(st)) {
        ctl_sound(o);
        return;
    }
    o->n = (int16_t)n; o->cur = (int16_t)cur;
}
static void ctl_opt_name(const ctl_opts_t *o, int i, char *t)   /* the i-th's name, at most 23 letters */
{
    t[0] = 0;
    if (o->nm) {
        char tb[TXT_MAX];
        const char *s = txt(nm_at(o->nm, (uint32_t)(o->nm0 + i)), tb);
        for (int j = 0; j < 23 && s[j]; j++)
            t[j] = s[j], t[j + 1] = 0;
        return;
    }
    if (o->p >= 0) {                             /* a parameter's text at that value */
        uint8_t mp[NTP];
        const uint8_t *par = proj.trk[o->tgt % NALLTRK].par;
        knob_t k;
        int m = 0, x = 0, v = i + mod_lo(o->tgt, o->p), nth = 0;
        memset(&k, 0, sizeof k);
        if (o->tgt < NTRK && (o->p == TP_LX || o->p == TP_LDEST) && lfo_aims(par)) {
            memcpy(mp, par, sizeof mp);
            if (o->p == TP_LDEST)
                v = i ? par[TP_LDEST] | LD_FREE : par[TP_LDEST] & 3;
            else
                for (int j = 0; j < NLFO_TARGET; j++)
                    if (lfo_target_at(par, j, &m, &x) && nth++ == i) {
                        mp[TP_LDEST] = (uint8_t)(is_midi(o->tgt) ? par[TP_LDEST] : m | (par[TP_LDEST] & LD_FREE));
                        v = x;
                        break;
                    }
            kpar_val(&k, mp, o->p, v);
        } else
            mod_knob_v(&k, o->tgt, o->p, v);
        memcpy(t, k.val, sizeof k.val);
        return;
    }
    for (uint32_t j = 0; j < sizeof BIT_SET / sizeof BIT_SET[0]; j++)
        if (BIT_SET[j].id == o->id) {
            bpe_cat(t, i ? BIT_SET[j].on_s : BIT_SET[j].off_s);
            return;
        }
    switch (o->id) {
    case A_THEME:    { char nm[11]; theme_name(theme_at(i), nm); s_cat(t, nm); break; }
    case A_ENGINE:   s_cat(t, nm_at(EG_NAME, ctl_eg_nth(i))); break;
    case A_METER:    s_cat(t, METER_NAME[i]); break;
    case A_SCENE_AT: bpe_cat(t, i == 3 ? S_T1_END : scene_at_name(SCENE_AT[i])); break;
    case A_PUMP_BY:  { char by[8]; s_cat(t, pump_by_text(i, by)); break; }
    case A_KSWTO:    bpe_cat(t, i ? S_OSC_1_WIDTH : S_OSC_2_PITCH); break;
    case A_USB_HOST: bpe_cat(t, i ? S_HOST : S_STANDARD); break;
    case A_SAVE_TO:  proj_slot_text(i, t); break;
    case A_KIT:      kit_label(i, t); break;
    case A_SAVE_KIT: kit_label(NFKITS + i, t); break;
    case A_SAVE_PRESET:
        preset_name(NPRESETS + i, t);
        if (!user_name[i][0])
            bpe_cat(t + s_len(t), S_EMPTY_4);
        break;
    case A_MIDI_CH:  num_s((uint32_t)i + 1u, t); break;
    case A_SL_START: num_s(4u << i, t); break;
    case A_SYNC:     sync_text(i, t); break;
    case A_KNOTE:    knote_text(36 + KNOTE_LO + i, t); break;
    case A_K1LEVEL:  k1level_text(i, t); break;
    case A_ROTATE: case A_SHIFT: {               /* (never 0) */
        const int v = i - o->n / 2 + (i >= o->n / 2);
        s_num(t, o->id == A_ROTATE ? (v < 0 ? "L" : "R") : v < 0 ? "-" : "+", (uint32_t)(v < 0 ? -v : v));
        break;
    }
    case A_PASTE:    s_cat(t, i ? T(locks_only) : clip_kind == CK_BAR ? T(bar) : T(pattern)); break;
    case A_BT_FORGET: BTA(known)(i, t); break;
    case PQ_PAGE:    s_num(t, "#", ctl_wire_page((uint8_t)grp_page(page_group(ui.page), i))); break;   /* (the app names it) */
    case PQ_SCENE:   s_num(t, "S", (uint32_t)ctl_scene_nth(i) + 1u); break;
    case PQ_SLOT:    s_num(t, "S", (uint32_t)i + 1u); break;
    case PQ_KEY:     s_cat(t, nm_at(DL_SOUND_NAME, i)); break;
    case PQ_PATT:    s_num(t, "P", (uint32_t)i + 1u); break;
    case PQ_SLICE:   s_num(t, "slice ", (uint32_t)i + 1u); break;
    case PQ_EFFECT:  s_cat(t, nm_at(EF_N, EFX_ORDER[i])); break;
    case PQ_KITS:    { int to, all; kit_label(kit_next_slot(0, i, &to, &all), t); break; }
    case PQ_SOUND: {
        const char *nm = preset_name(preset_nth(proj.trk[sel_trk()].par[TP_ENGINE], i), t);
        if (nm != t)
            s_cat(t, nm);
        break;
    }
    case PQ_LANE: {
        uint8_t ix[NMODL];
        mod_lanes_now(ix);
        mod_tgt_name(lane_mod_tgt(&pats.lane[ix[i]]), pats.lane[ix[i]].param, t);
        break;
    }
    case PQ_TRACK: {
        uint8_t L[NALLTRK + 1];
        track_ring(L, 1);
        s_cat(t, L[i] == AUX_MOD ? T(MOD) : nm_at(TRACK_NAME, L[i]));
        break;
    }
    case PQ_COND:    cond_text(i, t); break;
    case PQ_DIV:     dl_name(t, i, 0); break;
    case PQ_CHSET:   s_cat(t, pad_set_name(i)); break;
    case PQ_CHTYPE:  if (i) chord_put(t, -1, CQ_MAJ + i, 0); else s_cat(t, T(maj)); break;
    default:                                     /* (a switch: lst.row[].two) */
        if (o->id && o->n == 2)
            s_cat(t, nm_at(CTL_OFF_ON, i & 1));
        break;
    }
}
/* knob j of page pg, as it stands: what it is one of */
static void ctl_knob(int pg, int j, ctl_opts_t *o)
{
    const uint8_t keep = ui.page, open = lst.open;
    knob_t kb[4];
    int tg = 0;
    memset(o, 0, sizeof *o);
    ui.page = (uint8_t)pg;
    kn_of = &kb[j];
    kn_names = 0;
    page_knobs(kb);
    kn_of = 0;
    lst.open = 0;
    o->p = (int16_t)knob_target(j, &tg);
    lst.open = open;
    ui.page = keep;
    o->tgt = (uint8_t)tg;
    if (!kb[j].name || kb[j].max <= 0 || txt0(kb[j].name) == '-')
        return;
    o->n = (int16_t)(kb[j].max + 1); o->cur = (int16_t)kb[j].num; o->lst = kb[j].lst; o->nm = kn_names;
    if (kn_names || (is_aux(tg) && !is_fx(tg) && tg != MODT_MST) ||
        (o->p >= 0 && !(tg < NTRK && lfo_aims(proj.trk[tg].par) && (o->p == TP_LX || o->p == TP_LDEST)) &&
         kb[j].max != mod_hi(tg, o->p) - mod_lo(tg, o->p)))   /* (not its value, but a place among some) */
        o->p = -1;
    if (o->p >= 0 || o->nm)
        return;
    if (pg == P_SETUP && j == 3)
        o->id = A_THEME;
    else if (s_eq(kb[j].name, T(CHANCE)))
        o->id = PQ_COND;
    else if (slot_pg(pg) >= 0 && kb[j].max == FX_DL_N - 1)
        o->id = PQ_DIV;
    else if (pg == P_CHORDS)                     /* (its other two have names) */
        o->id = j ? PQ_CHTYPE : PQ_CHSET;
}

static const knob_t *ctl_kb;                         /* the page's four knobs while all are looked at (ctl_frame): worked out
                                                      * once, their texts take longer than all the rest */
static void ctl_param_resolve(int trk, int pid, ctl_pdesc_t *o)
{
    memset(o, 0, sizeof *o);
    o->tp = -1; o->live = -1; o->name = "-"; o->txt[0] = '-';
    if ((unsigned)trk >= NTRK || (unsigned)pid >= LCP_NPARAM)
        return;

    /* Row 1 (PIDs 0..3): FM-1 Top 4 Encoders (Master, Select, Presets, Algorithm) */
    if (pid < 4) {
        NAMES(CTL_TOP, 4, "master", "select", "presets", "algorithm");
        ctl_opts_t w;
        ctl_top(pid, &w);
        o->name = nm_at(CTL_TOP, pid);
        o->flags = (uint8_t)(LCP_PF_AVAIL | (pid ? LCP_PF_REL_ONLY : 0u) |
                             (pid == LCP_P_SELECT ? LCP_PF_PAGES : pid && w.n > 1 ? LCP_PF_LIST : 0u));
        o->hi = (uint16_t)(w.n > 0 ? w.n - 1 : 0);
        o->val = w.cur < 0 ? LCP_NONE_14 : (uint16_t)w.cur;
        o->txt[0] = 0;
        if (pid == LCP_P_MASTER)
            num_i(w.cur, o->txt);
        else if (lst.open)
            s_cat(o->txt, pid == LCP_P_SELECT ? T(list) : "-");
        else if (pid == LCP_P_SELECT)
            s_num(s_num(o->txt, "", (uint32_t)w.cur + 1u), "/", (uint32_t)w.n);
        else if (w.id == PQ_LANE)
            s_num(o->txt, "MOD L", (uint32_t)w.cur + 1u);
        else if (w.id == PQ_KITS || w.id == PQ_SOUND)
            s_cat(o->txt, proj.trk[sel_trk()].name);
        else if (w.cur >= 0)
            ctl_opt_name(&w, w.cur, o->txt);
        if (!o->txt[0])
            s_cat(o->txt, pid == LCP_P_ALGO ? nm_at(TRACK_NAME, sel_trk()) : "-");
        return;
    }

    /* Row 2 (PIDs 4..7): always mirror FM-1's current screen knobs (page_knobs) */
    o->mirrored = 1;
    if ((lst.open && !ui.card) || ui.ask)
        return;
    knob_t kb[4];
    if (!ctl_kb)
        page_knobs(kb);
    const knob_t *kn = (ctl_kb ? ctl_kb : kb) + (pid - 4);
    if (!kn->name || txt0(kn->name) == '-')
        return;
    o->flags = (uint8_t)(LCP_PF_AVAIL | (kn->ctr ? LCP_PF_BIPOLAR : 0u) |
                         (kn->lst == 1 ? LCP_PF_LIST : 0u) | (kn->glb ? LCP_PF_GLOBAL : 0u));
    if (kn->max > 0) {
        int32_t mx = kn->max > 16382 ? 16382 : kn->max;
        int32_t nv = kn->num < 0 ? 0 : (kn->num > mx ? mx : kn->num);
        o->hi = (uint16_t)mx;
        o->val = (uint16_t)nv;
        if (kn->live >= 0) {
            o->live = (int16_t)(kn->live > mx ? mx : kn->live);
            o->flags |= LCP_PF_LIVE;
        }
    }
    o->name = kn->name;
    o->txt[0] = 0;
    s_cat(o->txt, kn->val[0] ? kn->val : "-");
}

static __attribute__((noinline)) uint8_t ctl_h8(uint32_t h) { return (uint8_t)(h ^ (h >> 8) ^ (h >> 16)); }

static int ctl_sync_param(uint32_t to, int trk, int pid, int mode)
{
    ctl_pdesc_t d;
    uint8_t b[44];
    char nm[LABEL_MAX];
    ctl_param_resolve(trk, pid, &d);
    uint32_t dh32 = hash_s(hash_tag((uint32_t)(d.flags & ~LCP_PF_LIVE) | (uint32_t)d.lo << 8 | (uint32_t)d.hi << 16), d.name);
    uint8_t dh = ctl_h8(dh32);
    uint32_t vh32 = hash_s(hash_tag(d.val), d.txt);
    uint8_t vh = ctl_h8(vh32);
    uint8_t lv = d.live >= 0 ? (uint8_t)(d.live & 0xFEu) : 0xFFu;
    int desc = mode == 1 || (mode == 0 && dh != ctl.c_pdesc[pid]);
    if (mode == 0 && !desc && vh == ctl.c_pval[pid] && lv == ctl.c_plive[pid] && d.flags == ctl.c_pflags[pid])
        return 0;
    if (!ctl_tx_room(to, 44u))
        return 0;
    b[0] = (uint8_t)trk; b[1] = (uint8_t)pid; b[2] = d.flags;
    uint8_t *p = b + 3;
    if (desc) {
        p = ctl_p14(ctl_p14(ctl_p14(p, d.lo), d.hi), d.val);
        p += ctl_put_str(p, label(d.name, nm), 12u);   /* (as the FM-1 shows it: "Drum Filter" whole) */
    } else {
        p = ctl_p14(ctl_p14(p, d.val), d.live >= 0 ? (uint32_t)d.live : LCP_NONE_14);
    }
    p += ctl_put_str(p, d.txt, 14u);
    ctl_emit(to, desc ? LCP_MSG_PARAM_DESC : LCP_MSG_PARAM_STATE, b, (uint32_t)(p - b), mode == 1 ? 1 : 2);
    if (trk == inst_trk()) {
        ctl.c_pdesc[pid] = dh; ctl.c_pval[pid] = vh; ctl.c_plive[pid] = lv; ctl.c_pflags[pid] = d.flags;
    }
    return 1;
}

/* ---- Unified section packers (shared by snapshot and delta collector) ---- */
static void ctl_sync_track(uint32_t to, int t, int force)
{
    const uint8_t *par = proj.trk[t].par;
    uint16_t ink = trk_ink(t);
    int ks = kit_slot(t);
    uint32_t r5 = ink >> 11, g6 = (ink >> 5) & 63u, b5 = ink & 31u;
    uint8_t b[31] = {
        (uint8_t)t, (uint8_t)tp_midi_ch(par, t), par[TP_CHAN] & 1u, par[TP_ENGINE],
        ks >= 0 ? (uint8_t)ks : LCP_NONE_7,
        (uint8_t)((r5 << 2) | (r5 >> 3)), (uint8_t)((g6 << 1) | (g6 >> 5)), (uint8_t)((b5 << 2) | (b5 >> 3)),
        (ctl.edited >> t & 1u) ? LCP_PK_EDITED : 0u, 0x7Fu, 0x7Fu
    };
    uint32_t n = 11u + ctl_put_str(b + 11, proj.trk[t].name, NAME_LEN);
    b[n++] = is_drum(t) ? (uint8_t)(kit_note0(par) & 0x7Fu) : LCP_NONE_7;
    ctl_h16_emit(to, LCP_MSG_TRACK_INFO, b, n, &ctl.c_trk_h[t], force);
}

static void ctl_sync_sel(uint32_t to, int force)
{
    int it = inst_trk();
    uint8_t cur[4] = {proj.trk_sel, (uint8_t)it, (uint8_t)(ui.dsound % DL_NSOUND), ctl_r2_page()};
    const int inst_chg = cur[1] != ctl.c_sel[1];
    if (ctl_diff_emit(to, LCP_MSG_TRACK_SELECTED, cur, ctl.c_sel, 4u, force) && !force)   /* (another instrument: every
                                                                                           * knob's; else row 2's) */
        ctl_inv_pdesc(inst_chg ? 0 : 4, LCP_NPARAM);
}

static void ctl_sync_scenes(uint32_t to, int force)
{
    uint32_t m = 0;
    uint8_t mb[5];
    for (int s = 0; s < NSCENE; s++)
        if (pats.scene[s].used) m |= 1u << s;
    for (int i = 0; i < 5; i++)
        mb[i] = (uint8_t)((m >> (7 * i)) & 0x7Fu);
    ctl_diff_emit(to, LCP_MSG_SCENE_MASK, mb, ctl.c_smask, 5u, force);
    int sw = scene_when();
    uint8_t pol = sw == SCENE_END ? 1u : sw == SCENE_BARS2 ? 2u : sw == SCENE_BARS4 ? 3u : 0u;
    uint8_t cur[6] = {(uint8_t)cur_scene(), seq.cue < NSCENE ? seq.cue : LCP_NONE_7,
                      pol, ui.scene_pg & 1u, (uint8_t)theme_ix(), (uint8_t)(plat_battery() + 1)};
    ctl_diff_emit(to, LCP_MSG_SCENE_STATE, cur, ctl.c_scene, 6u, force);
}

static void ctl_sync_trans(uint32_t to, int force)
{
    uint8_t rec = (seq.count_in || seq.rec_wait) ? 2u : seq.rec ? (ui.rec_latched ? 4u : 3u) : (ui.rec_armed && !playing()) ? 1u : 0u;
    uint32_t bpm = seq.ext && seq.ext_lock ? (uint32_t)(seq.ext_bpm * 10.0f + 0.5f) : proj.tempo_x10;
    uint8_t cur[8] = {
        (uint8_t)(playing() ? 1u : (seq.clock == SEQ_CLK_RECEIVE && seq.ext ? 2u : 0u)),
        rec, (uint8_t)rec_mode(),
        (uint8_t)((seq.count_in & 0x0Fu) | ((uint32_t)count_in() << 4)),
        (uint8_t)(seq.clock | (seq.ext ? 4u : 0u) | (seq.ext_lock ? 8u : 0u)),
        seq.song_on ? 1u : 0u, 0u, 0u
    };
    ctl_p14(cur + 6, bpm);
    ctl_diff_emit(to, LCP_MSG_TRANSPORT_STATE, cur, ctl.c_trans, 8u, force);
}

static void ctl_sync_mutes(uint32_t to, int force)
{
    int kt = ctl_kit_trk(-1), ks = kt >= 0 ? kit_slot(kt) : -1;
    uint16_t km = ks >= 0 ? (seq.kmute[ks] & KIT_ALL) : 0u;
    uint16_t kx = kt >= 0 ? ((uint16_t)mix_keys(kt) & KIT_ALL) : 0u;
    uint8_t cur[11];
    uint8_t *p = ctl_p14(ctl_p14(cur, seq.mute & 0x7FFu), ui.solo & 0xFFu);
    memset(p, 0, 3u);
    for (int i = 0; i < NTRK; i++)               /* each strip's mix, three a byte */
        p[i / 3] |= (uint8_t)((proj.mixm[i] % 3u) << (i % 3 * 2));
    p += 3;
    ctl_p14(ctl_p14(p, km), kx);
    ctl_diff_emit(to, LCP_MSG_MUTE_STATE, cur, ctl.c_mute, 11u, force);
}

static int ctl_pat_used(int t, int p)
{
    if (t == AUX_WEAVE) {
        const wvpat_t *wp = &pats.weave[p];
        for (int s = 0; s < WV_NSTEP; s++)
            if (wv_mask(&wp->st[s]))
                return 1;
        return 0;
    }
    if (t == AUX_MOD) {
        for (int k = 0; k < NLANE; k++)
            if (pats.lane[k].used && lane_is_mod(&pats.lane[k]) && lane_mod_pat(&pats.lane[k]) == p)
                return 1;
        return 0;
    }
    const tpat_t *tp = &pats.pat[t][p];
    int len = tp_len(tp);
    for (int q = 0; q < NQUART; q++)
        if (tp->pg[q]) {
            int s0 = q * PAGE_STEPS, s1 = s0 + PAGE_STEPS;
            if (s1 > len) s1 = len;
            for (int s = s0; s < s1; s++)
                if (!step_empty(pat_st(&pats, tp, s)))
                    return 1;
        }
    return 0;
}

static void ctl_used_bits(uint8_t *bits, int t, int base)   /* the patterns of t in use, from bit base on, 7 a byte */
{
    for (int p = 0; p < NPATT; p++)
        if (ctl_pat_used(t, p))
            bits[(base + p) / 7] |= (uint8_t)(1u << ((base + p) % 7));
}
static __attribute__((noinline)) void ctl_pat_now(int t, uint8_t *cur, uint8_t *cue)   /* t's pattern, and the one up next */
{
    const int none = pat_none(t);
    *cur = none ? LCP_NONE_7 : (uint8_t)cur_pat(t);
    *cue = !none && playing() && seq.pcue[t] < NPATT ? seq.pcue[t] : LCP_NONE_7;
}
static void ctl_sync_pats(uint32_t to, int force)
{
    uint8_t pcur[26];
    memset(pcur + 16, 0, 10u);
    for (int t = 0; t < NTRK; t++) {
        ctl_pat_now(t, pcur + t, pcur + NTRK + t);
        ctl_used_bits(pcur + 16, t, t * NPATT);
    }
    ctl_h16_emit(to, LCP_MSG_PATTERN_STATE, pcur, 26u, &ctl.c_pat_h, force);

    uint8_t acur[13];
    memset(acur + 8, 0, 5u);
    for (int i = 0; i < 4; i++) {
        int t = CTL_AUX4[i];
        acur[4 + i] = LCP_NONE_7;
        if (t == AUX_WEAVE)
            acur[i] = (uint8_t)(pats.scene[cur_scene()].weave % NPATT);
        else if (t == AUX_MOD) {
            int sm = pats.scene_mod[cur_scene()];
            acur[i] = sm ? (uint8_t)(sm - 1) : LCP_NONE_7;
        } else
            ctl_pat_now(t, acur + i, acur + 4 + i);
        ctl_used_bits(acur + 8, t, i * NPATT);
    }
    ctl_h16_emit(to, LCP_MSG_AUX_PATTERN_STATE, acur, 13u, &ctl.c_apat_h, force);
}

static uint8_t *ctl_p16(uint8_t *p, uint16_t m)
{
    p = ctl_p14(p, m);
    *p++ = (uint8_t)((m >> 14) & 3u);
    return p;
}

/* the steps of s0's note held on past it (c long, round len), as bits of the 16 from b0 */
static uint16_t ctl_ties(int s0, int c, int len, int b0)
{
    uint16_t tm = 0;
    if (c > len) c = len;
    for (int k = 1; k < c; k++) {
        int j = ((s0 + k) % len) - b0;
        if ((unsigned)j < 16u)
            tm |= (uint16_t)(1u << j);
    }
    return tm;
}
typedef struct {
    uint16_t m[3];                               /* the steps on, tied, held */
    int len, pg;
} ctl_page_t;
static uint16_t ctl_track_page_hash(int trk, int page, ctl_page_t *o)
{
    int slen, b0;
    uint16_t sm = 0, tm = 0, hm = 0;
    uint32_t h;
    memset(o, 0, sizeof *o);
    if (trk == AUX_WEAVE) {
        int wp_i = pats.scene[cur_scene()].weave % NPATT;
        const wvpat_t *wp = &pats.weave[wp_i];
        slen = ctl_wv_len(wp);
        page = clampi(page, 0, (slen - 1) / 16);
        b0 = page * 16;
        for (int i = 0; i < 16; i++)
            if (b0 + i < slen && wv_mask(&wp->st[b0 + i]))
                sm |= (uint16_t)(1u << i);
        for (int s0 = 0; s0 < slen; s0++)
            if (wv_mask(&wp->st[s0]))
                tm |= ctl_ties(s0, wp->st[s0].len, slen, b0);
        if (ui.wv_step < WV_NSTEP && ui.wv_step / 16 == page)
            hm = (uint16_t)(1u << (ui.wv_step % 16));
        h = hash_tag((uint32_t)wp_i | (uint32_t)slen << 8 | (uint32_t)page << 20 | 0x40000000u);
    } else if (trk == AUX_MOD) {
        if (mod_none())
            return 0x5AA5u;
        int pt = mod_pat_now(), l = mod_lane_now();
        slen = ctl_mod_len();
        page = clampi(page, 0, (slen - 1) / 16);
        b0 = page * 16;
        if (l >= 0)
            for (int i = 0; i < 16; i++)
                if (b0 + i < slen && mval(l, b0 + i) != LOCK_NONE)
                    sm |= (uint16_t)(1u << i);
        h = hash_u(hash_tag((uint32_t)pt | (uint32_t)slen << 8 | (uint32_t)page << 20 | 0x80000000u), (uint32_t)(l + 1));
    } else {
        if ((unsigned)trk >= NSEQT || pat_none(trk))
            return 0x5AA5u;
        const tpat_t *tp = tpat(trk);
        slen = clampi(shown_len(trk), 1, NSTEP);
        const int plen = clampi(tp_len(tp), 1, NSTEP);
        page = clampi(page, 0, (slen - 1) / 16);
        b0 = page * 16;
        for (int i = 0; i < 16; i++) {
            int s = b0 + i;
            if (s < slen) {
                const step_t *st = pat_st(&pats, tp, s);
                int on = pl_type(trk) == PL_RAND ? step_slot_on(&pats, tp, s) : step_on(st, trk);
                if (on) sm |= (uint16_t)(1u << i);
            }
        }
        for (int s0 = 0; s0 < plen; s0++) {
            const step_t *st = pat_st(&pats, tp, s0);
            if (!step_empty(st) && st->len)
                tm |= ctl_ties(s0, (step_len_q(st->len) + 3) / 4, plen, b0);
        }
        h = hash_tag((uint32_t)cur_pat(trk) | (uint32_t)slen << 8 | (uint32_t)page << 20);
    }
    if (trk != AUX_WEAVE && page == ui.bar)
        hm = ui.held;
    if (!ctl_on_steps(trk))
        hm = 0;
    o->m[0] = sm; o->m[1] = tm; o->m[2] = hm;
    o->len = slen;
    o->pg = page;
    h = hash_u(hash_u(hash_u(h, sm), tm), hm);
    return (uint16_t)(h ^ (h >> 16));
}

static void ctl_send_track_steps(uint32_t to, int trk, int page)
{
    ctl_page_t o;
    uint16_t h = ctl_track_page_hash(trk, page, &o);
    if (!ctl_tx_room(to, 24u))
        return;
    uint8_t b[13];
    b[0] = (uint8_t)trk; b[1] = (uint8_t)o.pg;
    uint8_t *p = ctl_p14(b + 2, (uint32_t)o.len);
    for (int i = 0; i < 3; i++)
        p = ctl_p16(p, o.m[i]);
    ctl.tw_trk = (uint8_t)(trk + 1); ctl.tw_pg = (uint8_t)o.pg; ctl.tw_h = h;
    ctl_emit(to, LCP_MSG_TRACK_STEPS, b, (uint32_t)(p - b), 1);
}

static uint16_t ctl_drum_page_hash(int trk, int page, uint16_t masks[NDRUM], int out[2])   /* out: length, bar */
{
    memset(masks, 0, NDRUM * sizeof *masks);
    out[0] = out[1] = 0;
    if (pat_none(trk))
        return 0xA55Au;
    const tpat_t *tp = tpat(trk);
    int len = tp_len(tp);
    page = clampi(page, 0, (len - 1) / 16);
    uint32_t h = hash_tag((uint32_t)cur_pat(trk) | (uint32_t)len << 8 | (uint32_t)page << 20);
    for (int i = 0; i < 16; i++) {
        int st = page * 16 + i;
        if (st < len) {
            uint32_t km = kit_mask(pat_st(&pats, tp, st));
            for (int s = 0; s < NDRUM; s++)
                if (km >> s & 1u)
                    masks[s] |= (uint16_t)(1u << i);
        }
    }
    for (int s = 0; s < NDRUM; s++) h = hash_u(h, masks[s]);
    out[0] = len;
    out[1] = page;
    return (uint16_t)(h ^ (h >> 16));
}

static void ctl_send_drum_steps(uint32_t to, int trk, int sound, int page)
{
    uint16_t masks[NDRUM];
    int o[2], all = (sound == LCP_NONE_7);
    uint16_t h = ctl_drum_page_hash(trk, page, masks, o);
    const int len = o[0], pg = o[1];
    uint32_t n = 5u + (all ? NDRUM : 1u) * 3u;
    if (!ctl_tx_room(to, n + 10u))
        return;
    uint8_t b[5 + NDRUM * 3];
    b[0] = (uint8_t)trk; b[1] = (uint8_t)sound; b[2] = (uint8_t)pg;
    uint8_t *p = ctl_p14(b + 3, (uint32_t)len);
    int s0 = all ? 0 : sound, s1 = all ? NDRUM : sound + 1;
    for (int s = s0; s < s1; s++)
        p = ctl_p16(p, masks[s]);
    if (all) { ctl.dw_trk = (uint8_t)(trk + 1); ctl.dw_pg = (uint8_t)pg; ctl.dw_h = h; }
    else if (ctl.dw_trk == (uint8_t)(trk + 1) && ctl.dw_pg == (uint8_t)pg) ctl.dw_h = h;
    ctl_emit(to, LCP_MSG_DRUM_STEPS, b, n, 1);
}

/* ---- Snapshot & command helpers ---- */
static void ctl_snap_start(uint8_t req, uint8_t sec, uint32_t to)
{
    ctl_bump_rev();
    ctl.snap_stage = SNAP_BEGIN; ctl.snap_req = req; ctl.snap_sec = sec ? sec : 0x7Fu; ctl.snap_to = (uint8_t)to;
}

static void ctl_send_ack(uint32_t to, uint8_t req, uint8_t cmd, uint8_t st)
{
    uint8_t b[4] = {req, cmd, st, ctl.rev};
    ctl_emit(to, LCP_MSG_ACK, b, 4u, 0);
}

static void ctl_rec_start_play(void)
{
    seq.count_in = (uint8_t)(count_in() == CIN_NOTE ? 0 : count_in());
    rec_begin();
    ui.rec_latched = 1;
}

static int ctl_want_bit(uint32_t cur, uint8_t v) { return v == 2u ? !cur : (v != 0u); }

static void ctl_goto_steps(int t)
{
    if (lst.open || ui.ask || ui.page == P_ARRANGE)
        return;
    if (t == AUX_MOD && mod_sel())
        ctl_show_mod();
    else if (t == sel_trk() && !mod_sel() && !steps_page(ui.page))
        ctl_show_page(P_STEPS);
}

static void ctl_clear_lanes(int t, int p)
{
    for (int k = 0; k < NLANE; k++)
        if (pats.lane[k].used) {
            if (t == AUX_MOD) {
                if (lane_is_mod(&pats.lane[k]) && lane_mod_pat(&pats.lane[k]) == p)
                    lane_clear(pats.lane, k);
            } else if (pats.lane[k].trk == t && pats.lane[k].pat == p) {
                lane_clear(pats.lane, k);
            }
        }
}

static int ctl_pat_select(int t, int p, int pasted)   /* pasted: the undo's stage is the paste's, kept */
{
    const int none = p == LCP_NONE_7;
    if (t == AUX_WEAVE && none)
        return LCP_ERR_RANGE;
    if (t < NSEQT && (none ? pat_none(t) : !pat_none(t))) {   /* (none already, or one playing to another) */
        if (!none)
            pattern_pick(t, p);
        return LCP_ERR_OK;
    }
    if (!pasted || (none && t < NSEQT))
        undo_arr();
    if (t == AUX_WEAVE) {
        pats.scene[cur_scene()].weave = (uint8_t)p;
        seq.wv_ppat = (uint8_t)p;
    } else if (t == AUX_MOD) {
        pats.scene_mod[cur_scene()] = none ? 0u : (uint8_t)(p + 1);
        if (!none)
            ui.mod_pat = (uint8_t)p;
        ui.mod_lane = 0;
        seq.mod_edit = 1;
    } else {
        pats.scene[cur_scene()].pat[t] = none ? PAT_NONE : (uint8_t)p;
        seq.pcue[t] = 0xFF;
        if (!none && p != cur_pat(t))
            seq_cue_pattern(&seq, t, p);
    }
    ui.bar = 0;
    mark_dirty();
    return LCP_ERR_OK;
}

/* ---- The clipboard: what the FM-1's COPY and PASTE do, for any source and place (its own clipboard is set too) ---- */
/* MOD's lanes of pattern sp over dp's: all of them (sb < 0), or bar sb's steps onto bar db. 1: some found no room */
static int ctl_mod_paste(int sp, int sb, int dp, int db)
{
    const int all = sb < 0, n = all ? PAGE_STEPS : 16;
    int full = 0;
    if (all) {
        pats.mod[dp] = pats.mod[sp];
        ctl_clear_lanes(AUX_MOD, dp);
    } else {
        for (int k = 0; k < NLANE; k++)
            if (lane_on(&pats.lane[k], db * 16) && lane_is_mod(&pats.lane[k]) && lane_mod_pat(&pats.lane[k]) == dp)
                memset(&pats.lane[k].val[LV(db * 16)], LOCK_NONE, 16u);
        if (md_len(&pats.mod[dp]) < (db + 1) * 16)
            md_len_set(&pats.mod[dp], (db + 1) * 16);
    }
    for (int k = 0; k < NLANE; k++) {
        const lane_t *l = &pats.lane[k];
        if (!l->used || !lane_is_mod(l) || lane_mod_pat(l) != sp || (!all && !lane_on(l, sb * 16)))
            continue;
        int from = all ? 0 : (int)LV(sb * 16), to = all ? lane_page(l) * PAGE_STEPS : db * 16;
        int d = lalloc(l->trk, (l->pat & ~7) | dp, l->param, to);
        if (d < 0) full = 1;
        else memcpy(&pats.lane[d].val[LV(to)], &l->val[from], (size_t)n);
    }
    seq.mod_edit = 1;
    return full;
}
static int ctl_paste(int kind, int st, int sp, int sb, int dt, int dp, int db, uint8_t fl)
{
    const int bar = kind == LCP_CLIP_BAR, nb = dt == AUX_WEAVE ? WV_NSTEP / 16 : NSTEP / 16;
    int full = 0;
    if (kind > LCP_CLIP_BAR || st < 0 || dt < 0 || sp >= NPATT || dp >= NPATT || (bar && (sb >= nb || db >= nb)) ||
        (st == dt && sp == dp && (!bar || sb == db)))
        return LCP_ERR_RANGE;
    if (pat_kind(st) != pat_kind(dt)) return LCP_ERR_KIND;
    if (!bar && !ctl_pat_used(st, sp)) return LCP_ERR_EMPTY;
    if (!bar && !(fl & 2u) && ctl_pat_used(dt, dp)) return LCP_ERR_STATE;
    if (dt == AUX_WEAVE) {
        wvpat_t *d = &pats.weave[dp];
        const wvpat_t *s = &pats.weave[sp];
        undo_arr_run(0);
        if (bar) {
            memcpy(d->st + db * 16, s->st + sb * 16, 16u * sizeof *d->st);
            if (d->len < (db + 1) * 16) d->len = (uint8_t)((db + 1) * 16);
        } else
            *d = *s;
    } else if (dt == AUX_MOD) {
        undo.valid = 0;                          /* (as PATTERN_CLEAR) */
        full = ctl_mod_paste(sp, bar ? sb : -1, dp, db);
    } else {
        clip_trk = (uint8_t)st;
        clip_pat = (uint8_t)sp;
        clip_kind = bar ? CK_BAR : CK_PAT;
        clip_from = (uint8_t)(bar ? sb * 16 : 0);
        clip_ok = 1;
        full = bar ? !paste_bar(dt, dp, db, 0) : paste_pat(dt, dp);
    }
    mark_dirty();
    if (!bar && (fl & 1u)) { ctl_pat_select(dt, dp, 1); ctl_goto_steps(dt); }
    return full ? LCP_ERR_PART : LCP_ERR_OK;
}
static int ctl_paste_scene(int src, int dst, uint8_t fl)
{
    if (src >= NSCENE || dst >= NSCENE || src == dst) return LCP_ERR_RANGE;
    if (!pats.scene[src].used) return LCP_ERR_EMPTY;
    if (!(fl & 2u) && pats.scene[dst].used) return LCP_ERR_STATE;
    scene_clip = (uint8_t)(src + 1);
    paste_scene(dst);
    if ((fl & 1u) && dst != cur_scene()) scene_go(dst, scene_when());
    return LCP_ERR_OK;
}
static int ctl_len_set(int t, int n)
{
    if (n < 1 || n > (t == AUX_WEAVE ? WV_NSTEP : NSTEP)) return LCP_ERR_RANGE;
    if (t == AUX_WEAVE) {
        undo_arr_run(0);
        ctl_wv()->len = (uint8_t)n;
    } else {
        if (t == AUX_MOD ? mod_none() : pat_none(t)) return LCP_ERR_STATE;
        if (t == AUX_MOD)
            undo.valid = 0;
        else {
            if (t != sel_trk() || mod_sel()) track_select(t);
            undo_pat(t, cur_pat(t), 0);
            if (shown_own(t)) {                  /* (the drum shown has its own length: that one, up to the pattern's) */
                drum_len_put(n < tp_len(tpat(t)) ? n : 0);
                if (n <= tp_len(tpat(t))) { mark_dirty(); return LCP_ERR_OK; }
            }
        }
        len_put(t, n);
    }
    mark_dirty();
    return LCP_ERR_OK;
}

/* ---- The SEL lists, mirrored: a header, then the rows that changed; a row's SEL and its turns come back ---- */
static int ctl_loads(int i)                      /* a sound to load (ENGINE, PRESET, KIT): from the app, as it is picked */
{
    const int id = lst.row[i].id;
    return lst.row[i].kind == LK_PICK && (id == A_ENGINE || id == A_PRESET || id == A_KIT);
}
static uint8_t ctl_menu_type(int i)
{
    const int k = lst.row[i].kind, id = lst.row[i].id;
    uint8_t t = k == LK_NOTE ? LCP_MR_NOTE : k == LK_HEAD ? LCP_MR_HEAD
              : k == LK_KNOB || ctl_loads(i) || (k == LK_PICK && pick_sets(id)) ? LCP_MR_VALUE
              : row_opens(i) ? LCP_MR_MENU       /* (after the knobs: on LOOM-8 SD a sample's opens the card, and turns) */
              : k == LK_PICK ? LCP_MR_CHOICE : LCP_MR_ACTION;
    if (lst.row[i].off || (k == LK_ACTION && id == A_EFFECT && lst.row[i].val[0] == 'n'))
        t |= LCP_MR_OFF;
    if (k == LK_KNOB && id == (P_LFO << 2 | 3) && lfo_aims(proj.trk[sel_trk()].par))
        t |= LCP_MR_OPENS;
#if LOOM_CARD
    if (list_row_sample(i))
        t |= LCP_MR_OPENS;
#endif
    return t;
}
static uint16_t ctl_h16(const uint8_t *b, uint32_t n)
{
    uint32_t h = hash_bytes(2166136261u, b, (int)n);
    h ^= h >> 16;
    return (uint16_t)(h ? h : 1u);
}
/* What row r (from CTL_ROW_KNOB on: one of the eight knobs) is one of; n 0: nothing to pick from */
#define CTL_ROW_KNOB 0x40
static void ctl_opts(int r, ctl_opts_t *o)
{
    NAMES(LEAD_NAME, 3, "2 bars", "4 bars", "8 bars");
    static const names_t OF[] = {0, FOLLOW_NAME, LANE_SHAPE_NAME, USBA_NAME, AUDITION_TEXT, END_NAME, TAIL_NAME, CLEAR_WHAT,
                                 LEAD_NAME};
    static const struct { uint8_t id, n, nm; } TAB[] = {         /* (nm: its names in OF; 0: by id) */
        {A_FOLLOW, NBM, 1}, {A_MOD_KIND, NLS, 2}, {A_USB_AUDIO, 3, 3}, {A_AUDITION, 3, 4}, {A_RISE, NENDING, 5},
        {A_TAIL, NTAIL, 6}, {A_CLEAR, 3, 7}, {A_LOOP_LEAD, 3, 8},
        {A_THEME, NTHEMES, 0}, {A_ENGINE, NENGINE - !LOOM_CARD, 0}, {A_METER, NMETER, 0}, {A_SCENE_AT, 4, 0},
        {A_PUMP_BY, NPB, 0}, {A_KSWTO, 2, 0}, {A_USB_HOST, 2, 0}, {A_SAVE_TO, NPROJ, 0}, {A_SAVE_KIT, NUSER_KITS, 0},
        {A_SAVE_PRESET, NUSER_PRESETS, 0}, {A_MIDI_CH, 16, 0}, {A_SL_START, 4, 0}, {A_SYNC, 16, 0}, {A_PASTE, 2, 0},
        {A_KNOTE, KNOTE_HI - KNOTE_LO + 1, 0}, {A_K1LEVEL, 128, 0}, {A_ROTATE, 32, 0}, {A_SHIFT, 48, 0},
    };
    const int trk = sel_trk();
    const uint8_t *par = proj.trk[trk].par;
    int id, q = -1, t = trk, lo = 0, pg, st;
    char nm[24], tb[TXT_MAX];
    memset(o, 0, sizeof *o);
    if (r >= CTL_ROW_KNOB) {
        r -= CTL_ROW_KNOB;
        if (r < 4) ctl_top(r, o);
        else if (r == LCP_P_ENGINE) {
            if (is_aux(trk) || mod_sel() || ui.ask)
                return;
            o->id = A_ENGINE; o->lst = 1; o->p = -1; o->n = NENGINE - !LOOM_CARD; o->cur = (int16_t)(o->n - 1);
            while (o->cur >= 0 && ctl_eg_nth(o->cur) != par[TP_ENGINE])
                o->cur--;
        }
        else if (r == LCP_P_SOUND) {
            if (is_aux(trk) || mod_sel() || is_midi(trk) || ui.ask)
                return;
            o->lst = 1; o->p = -1;
            ctl_sound(o);
        }
        else if (r < LCP_NPARAM && !lst.open && !ui.ask) ctl_knob(ui.page, r - 4, o);
        return;
    }
    if (!lst.open || r >= lst.n || lst.row[r].off)
        return;
    id = lst.row[r].id;
    if (lst.row[r].kind == LK_KNOB) {            /* a page's knob */
        ctl_knob(id >> 2, id & 3, o);
        return;
    }
    if (lst.row[r].kind != LK_PICK)
        return;
    o->id = (uint8_t)id; o->lst = 1; o->p = -1; o->cur = -1;
    for (uint32_t i = 0; i < sizeof TAB / sizeof TAB[0]; i++)
        if (TAB[i].id == id)
            o->nm = OF[TAB[i].nm], o->n = TAB[i].n;
    if (lst.row[r].two)                          /* (on or off, by ctl_opt_name) */
        o->n = 2;
    if (id == A_KIT || id == A_PRESET) {
        ctl_sound(o);
        return;
    }
    if (id == A_CUT && ui.name_slot < pats.song.len)   /* (a riser's lengths, or a cut's: never off) */
        o->nm = pats.song.slot[ui.name_slot].rise ? RISE_NAME : CUT_NAME, o->nm0 = 1, o->n = 3;
    else if (id == A_PLAYMODE)
        o->nm = PM_NAME, o->n = is_drum(trk) ? NPM : PM_GATED + 1;
    else if (id == A_BT_FORGET)
        while (o->n < 4 && BTA(known)(o->n, nm))
            o->n++;
    else if (id == A_KNOTE)                      /* (amounts, each with a text of its own) */
        o->cur = (int16_t)((int8_t)par[TP_KNOTE] - KNOTE_LO), o->lst = 0;
    else if (id == A_K1LEVEL)
        o->cur = (int16_t)(127 - par[TP_K1CUT] % 128), o->lst = 0;
    else if (id == A_ROTATE || id == A_SHIFT) {
        const int v = pick_amount(id == A_ROTATE ? ui.pick_rot : ui.pick_shift);
        o->cur = (int16_t)(v + o->n / 2 - (v > 0)); o->lst = 0;
    }
    else if (id == A_FTYPE) {
        const tp_info_t *in = tp_info_par(is_drum(trk) ? TP_DRUM(ui.dsound % DL_NSOUND, DP_FTYPE) : ftype_param(trk, ui.page),
                                          proj.trk[trk].par);
        o->nm = in->names; o->n = (int16_t)(in->hi + 1);
    } else if (id >= A_ME_TGT1 && id <= A_ME_LOOP2)    /* the rest: a parameter's value */
        q = TP_ME((id - A_ME_TGT1) / 3, ME_ROW[(id - A_ME_TGT1) % 3]);
    else if (id == A_MIDI_CC)
        q = midi_cc_par((txt(lst.row[r].name, tb)[5] - '1') & 7);
    else if (id >= A_SLOT_X1 && id <= A_SLOT_X4) {
        pg = slot_page(list_slot_pg(), &st);
        q = st < 0 ? MS_SLOT[SL_X1 + id - A_SLOT_X1] : TP_SLOT[pg][SL_X1 + id - A_SLOT_X1];
        t = st < 0 ? MODT_MST : st;
    } else if (id >= A_FX_HP && id <= A_FX_SEND) {
        q = id == A_FX_HP ? TP_FENV : id == A_FX_LP ? TP_CUT : TP_SEND2;
        t = list_slot_pg() == P_FX2 ? AUX_FX2 : AUX_FX1;
    } else if (id == A_PUMP_REL || id == A_LEVEL) {
        q = id == A_LEVEL ? MS_LEVEL : MS_PUMP_REL;
        t = MODT_MST;
    }
    if (q >= 0) {
        lo = mod_lo(t, q);
        o->p = (int16_t)q; o->tgt = (uint8_t)t; o->nm = 0;
        o->n = (int16_t)(mod_hi(t, q) - lo + 1); o->cur = (int16_t)(mod_val(t, q) - lo);
        o->lst = (uint8_t)(t < NALLTRK && tp_is_list(q, tp_info_par(q, proj.trk[t].par)));
        return;
    }
    for (int i = 0; i < o->n && o->cur < 0; i++) {   /* (its text is none of them: turned by steps, as before) */
        ctl_opt_name(o, i, nm);
        if (s_eq(nm, id == A_ENGINE ? nm_at(EG_NAME, par[TP_ENGINE] % NENGINE) : lst.row[r].val))   /* (the track's, not the
                                                  * one picked on the FM-1 until SEL loads it) */
            o->cur = (int16_t)i;
    }
    if (o->cur < 0)
        o->n = 0;
}
static void ctl_sync_menu(uint32_t to)
{
    uint8_t b[80], *p;
    int n = lst.open ? lst.n : 0, sel = lst.sel, first = 0, total = n, sent = 0;
    int depth = lst.bt ? 3 : lst.sub ? 1 + (sm_parent(lst.sub) != SM_TOP) : 0;
    const char *title = lst.open ? list_title() : "";
    uint8_t fl = lst.open ? LCP_MF_OPEN : 0u;
#if LOOM_CARD
    if (cfb.on) {
        first = cfb.top; total = cfb.n; sel = cfb.sel - cfb.top;
        n = clampi(total - first, 0, FB_ROWS);
        depth = 1 + (cfb.dir[0] != 0);
        title = cfb.dir[0] ? fb_dir_name() : cfb.sfz ? T(Instruments) : T(Samples);
        fl = LCP_MF_OPEN | LCP_MF_FILES;
    }
#endif
    /* another list (or other rows in it): its number changes, so a tap on the one before does nothing */
    const uint8_t idb[8] = {fl, (uint8_t)depth, lst.bt, lst.sub, ui.page, (uint8_t)sel_trk(), (uint8_t)n, (uint8_t)first};
    const uint16_t id = ctl_h16(idb, sizeof idb);
    if (id != ctl.menu_id) {
        ctl.menu_id = id;
        ctl.menu_gen = (uint8_t)((ctl.menu_gen + 1u) & 0x7Fu);
        ctl.menu_h = 0;
        ctl.opt_row = 0;
        memset(ctl.menu_row_h, 0, sizeof ctl.menu_row_h);
    }
    if (ui.ask) { fl |= LCP_MF_ASK; title = ui.ask_q; }
    b[0] = fl; b[1] = ctl.menu_gen; b[2] = (uint8_t)depth; b[3] = (uint8_t)n; b[4] = (uint8_t)sel;
    p = ctl_p14(ctl_p14(b + 5, (uint32_t)first), (uint32_t)total);
    p += ctl_put_str(p, title, 40u);
    uint16_t h = ctl_h16(b, (uint32_t)(p - b));
    if (h != ctl.menu_h) {
        if (!ctl_tx_room(to, 64u)) return;
        ctl.menu_h = h;
        ctl_emit(to, LCP_MSG_MENU, b, (uint32_t)(p - b), 0);
    }
    for (int i = 0; i < n && sent < 4; i++) {
        char nb[TXT_MAX];
        b[0] = ctl.menu_gen; b[1] = (uint8_t)i;
#if LOOM_CARD
        if (cfb.on) {
            const int r = first + i, dir = (cfb.up && r == 0) || cfb.fold[r];
            b[2] = dir ? LCP_MR_MENU : LCP_MR_ACTION;
            p = b + 3 + ctl_put_str(b + 3, cfb.name[i], 40u);
            p += ctl_put_str(p, !dir && fb_in_use(r) ? T(in_use) : "", 27u);
        } else
#endif
        {
            const char *v = list_value(i);
            b[2] = ctl_menu_type(i);
            p = b + 3 + ctl_put_str(b + 3, lst.row[i].name, 40u);
            if ((b[2] & 7u) > LCP_MR_HEAD)       /* (a row's in capitals, as list_paint shows it) */
                for (uint8_t *c = b + 4; c < p; c++)
                    *c = *c >= 'a' && *c <= 'z' ? (uint8_t)(*c - 32) : *c;
            if (ctl_loads(i)) {                  /* (what the track has) */
                ctl_opts_t o;
                ctl_opts(i, &o);
                v = proj.trk[sel_trk()].name;
                if (o.cur >= 0)
                    ctl_opt_name(&o, o.cur, nb), v = nb;
            }
            p += ctl_put_str(p, v[0] || !ctl_loads(i) ? v : "-", 27u);
        }
        h = ctl_h16(b, (uint32_t)(p - b));
        if (h == ctl.menu_row_h[i]) continue;
        if (!ctl_tx_room(to, 80u)) return;
        ctl.menu_row_h[i] = h;
        if (!(fl & LCP_MF_FILES)) {
            ctl_opts_t o;
            ctl_opts(i, &o);
            if (o.n > 1)
                b[2] |= lst.row[i].two ? LCP_MR_SWITCH : o.lst && o.n <= CTL_MAX_OPTS ? LCP_MR_LIST : LCP_MR_AMOUNT;
            else if (lst.row[i].kind == LK_KNOB || ctl_loads(i))   /* (nothing to turn there: a slot the song hasn't, a
                                                  * kit's sends, a MIDI track's preset) */
                b[2] |= LCP_MR_OFF;
        }
        ctl_emit(to, LCP_MSG_MENU_ROW, b, (uint32_t)(p - b), 0);
        sent++;
    }
    if (ctl.opt_row && !sent && ctl_tx_room(to, 64u)) {   /* what one is one of, as many names as fit at a time (BLE's
                                                           * queue: 96 B); an amount: its first's and its last's */
        ctl_opts_t o;
        char t[24];
        const int r = ctl.opt_row - 1;
        ctl_opts(r, &o);
        if (o.n < 2 || (fl & LCP_MF_FILES)) {
            ctl.opt_row = 0;
            return;
        }
        const int all = o.lst && o.n <= CTL_MAX_OPTS;
        b[0] = ctl.menu_gen; b[1] = (uint8_t)r; b[2] = all ? (uint8_t)o.n : 0u; b[3] = all && o.cur >= 0 ? (uint8_t)o.cur : LCP_NONE_7;
        b[4] = ctl.opt_i; b[5] = 0;
        p = b + 6;
        while (ctl.opt_i < (all ? o.n : 2) && p + sizeof t <= b + 56) {
            t[0] = 0;
            ctl_opt_name(&o, all || !ctl.opt_i ? ctl.opt_i : o.n - 1, t);
            ctl.opt_i++;
            p += ctl_put_str(p, t, sizeof t - 1u);
            b[5]++;
        }
        if (!all)
            p = ctl_p14(ctl_p14(p, (uint32_t)o.n - 1u), (uint32_t)clampi(o.cur, 0, o.n - 1));
        ctl_emit(to, LCP_MSG_MENU_OPTS, b, (uint32_t)(p - b), 0);
        if (ctl.opt_i >= (all ? o.n : 2))
            ctl.opt_row = 0;
    }
}
static int ctl_top_pick(const ctl_opts_t *o, int i)   /* PRESETS' or ALGORITHM's i-th, at once */
{
    const int st = sel_trk();
    uint8_t L[NALLTRK + 1];
    int to, all;
    switch (o->id) {
    case PQ_SCENE:  scene_go(ctl_scene_nth(i), scene_when()); break;
    case PQ_SLOT:   song_knob(0, i - o->cur); break;
    case PQ_KEY:    ui.dsound = (uint8_t)i; break;
    case PQ_PATT:   return ctl_pat_select(st, i, 0);
    case PQ_SHAPE:  mod_set_shape(mod_lane_now(), i); break;
    case PQ_SLICE:  sl_select(i); break;
    case PQ_EFFECT:
        to = slot_pg(ui.page) >= 0 ? ui.page : fx_pg(st);
        if (!slot_fits(to, EFX_ORDER[i], EFX[EFX_ORDER[i]].xdef[0]))
            return LCP_ERR_STATE;
        slot_effect(to, EFX_ORDER[i], 0);
        break;
    case PQ_KBUS:   set_tp(st, TP_FTYPE, i ? FT_DYNAMIC : FT_LP24); break;
    case PQ_FTYPE:  set_tp(st, ftype_param(st, ui.page), i); break;
    case PQ_KITS:
    case PQ_SOUND:
        if (o->id == PQ_KITS)
            kit_from(st, kit_next_slot(0, i, &to, &all), 0);
        else
            preset_put(st, i, o->n);
        ctl.edited &= (uint8_t)~(1u << st);
        break;
    case PQ_LANE:   ui.mod_lane = (uint8_t)i; break;
    case PQ_CHSET:  pad_set_to(i); break;
    case PQ_TRACK:
        track_ring(L, 1);
        if (L[i] == AUX_MOD)
            ui.mod_lane = 0;
        track_select(L[i]);
        break;
    default: return LCP_ERR_UNSUP;
    }
    return LCP_ERR_OK;
}
static void ctl_engine(int e)                    /* the track's engine, its first sound: as SEL on ENGINE, a list staying open */
{
    const uint8_t open = lst.open;
    const int t = sel_trk();
    if (e == proj.trk[t].par[TP_ENGINE])
        return;
    ui.pick_engine = (uint8_t)e;
    action_run(A_ENGINE);
    lst.open = open;
    if (grp_index(ui.page) < 0)
        ui.page = (uint8_t)grp_page(page_group(ui.page), 0);
    ctl.edited &= (uint8_t)~(1u << t);
    ctl_inv_pdesc(0, LCP_NPARAM);
    if (open) {
        list_build();
        for (int i = 0; i < lst.n; i++)          /* (its row may be another now) */
            if (lst.row[i].id == A_ENGINE && ctl_loads(i))
                lst.sel = (uint8_t)i;
        list_scroll(0);
    }
}
/* turned to its i-th: PRESETS and ALGORITHM at once; the rest as by hand (a choice a step at a time: some skip a value,
 * some take two clicks for one; an amount in one turn, or as near as its steps go) */
static int ctl_pick(int r, int i)
{
    ctl_opts_t o;
    const uint8_t id = lst.row[r < LIST_ROWS ? r : 0].id, knob_r = r >= CTL_ROW_KNOB, off = accel_off;
    ctl_opts(r, &o);
    if (o.n < 1)
        return LCP_ERR_RANGE;
    if (r == CTL_ROW_KNOB) {
        ctl_mst_to(i);
        return LCP_ERR_OK;
    }
    if (i >= o.n)
        return LCP_ERR_RANGE;
    if (o.id == A_ENGINE) {
        ctl_engine(ctl_eg_nth(i));
        return LCP_ERR_OK;
    }
    if ((knob_r && r > CTL_ROW_KNOB + LCP_P_SELECT && r < CTL_ROW_KNOB + 4) || o.id == PQ_KITS || o.id == PQ_SOUND) {
        kaud.on = kaud.soon = 0;                 /* (a kit being heard on the FM-1's own list: this one instead) */
        return i == o.cur ? LCP_ERR_OK : ctl_top_pick(&o, i);
    }
    accel_off = 1;
    int dir = i > o.cur ? 1 : -1, still = 0;
    for (int left = 4 * o.n; o.cur != i && left; left--) {
        const int was = o.cur, d = o.lst ? dir : i - was;
        if (!knob_r) {
            list_change(d);
            list_build();
            if (r >= lst.n || lst.row[r].id != id)
                break;
        } else if (r == CTL_ROW_KNOB + LCP_P_SELECT)
            ctl_enc(EN_SELECT, d);
        else
            knob_do(r & 3, d);
        ctl_opts(r, &o);
        if (o.n < 1 || (!o.lst && (o.cur - i < 0 ? i - o.cur : o.cur - i) >= (d < 0 ? -d : d)))
            break;
        if (knob_r && o.lst == 2 && (dir > 0 ? o.cur > i : o.cur < i)) {   /* (passed: CHANCE goes by 5 %. The nearer) */
            if ((was - i) * dir > (i - o.cur) * dir)
                knob_do(r & 3, -dir);
            break;
        }
        still = o.cur == was ? still + 1 : 0;
        if (still > 2)                           /* (its end: a row in an order of its own, the reverb's types) */
            dir = -dir, still = 0;
    }
    accel_off = off;
    return o.n > 0 && (o.cur == i || o.lst != 1) ? LCP_ERR_OK : LCP_ERR_RANGE;
}
static int ctl_ask_opts(int r)
{
    ctl_opts_t o;
    ctl_opts(r, &o);
    if (o.n < 2) return LCP_ERR_RANGE;
    ctl.opt_row = (uint8_t)(r + 1);
    ctl.opt_i = 0;
    return LCP_ERR_OK;
}
static int ctl_menu_do(uint8_t gen, int r, int d, int opt)   /* opt: -1 none, 0x7F its names or range, else 0x100 + its i-th */
{
    if (r >= CTL_ROW_KNOB) return d || opt != 0x7F ? LCP_ERR_RANGE : ctl_ask_opts(r);
    if (gen != ctl.menu_gen || ui.ask) return LCP_ERR_STATE;
#if LOOM_CARD
    if (cfb.on) {
        if (d) fb_move(d);
        else if (cfb.top + r >= cfb.n) return LCP_ERR_RANGE;
        else { cfb.sel = (int16_t)(cfb.top + r); fb_enter(); }
        return LCP_ERR_OK;
    }
#endif
    if (!lst.open) return LCP_ERR_STATE;
    if (r >= lst.n || !list_pickable(r)) return LCP_ERR_RANGE;
    if (!d && opt == 0x7F) return ctl_ask_opts(r);
    lst.sel = (uint8_t)r;
    list_scroll(0);
    list_mark();
    if (!d && opt >= 0)
        return ctl_pick(r, opt - 0x100);
    if (!d)
        list_sel();
    else if (ctl_loads(r)) {
        ctl_opts_t o;
        ctl_opts(r, &o);
        return ctl_pick(r, clampi(o.cur + d, 0, o.n - 1));
    } else {
        accel_off = 1;                           /* (as PARAM_DELTA: no acceleration of its own) */
        list_change(d);
        accel_off = 0;
    }
    return LCP_ERR_OK;
}

/* chunk i's bytes into w (the rest 0) */
#ifndef MIR_CORE
/* a sample's: what the pictures say of it (made here), its slices' points and a wavetable's waves (where they are) */
static uint32_t mir_smp_at(uint32_t i, uint8_t **p)
{
    mir_smp_t *const m = (mir_smp_t *)(void *)mir_lv.raw;
    const smp_t *s;
    uint32_t o;
    if (i >= MIR_WAVES) {
        int nf = 0;
        const int8_t *w = smp_wt((int)((i - MIR_WAVES) / MIR_WTC), &nf, 0);
        o = (i - MIR_WAVES) % MIR_WTC * MIR_CH;
        *p = (uint8_t *)(uintptr_t)w + o;
        return w && o < (uint32_t)nf * SMP_WT_N ? MIR_CH : 0u;   /* (the last one's end: the next entry's, not looked at) */
    }
    if (i >= MIR_CUTS) {
        o = (i - MIR_CUTS) % MIR_CHUNKS(2u * SMP_NCUT) * MIR_CH;
        s = smp_get((int)((i - MIR_CUTS) / MIR_CHUNKS(2u * SMP_NCUT)));
        const uint32_t all = s ? 2u * s->ncut : 0u;
        if (o >= all)
            return 0;
        *p = (uint8_t *)(uintptr_t)smp_pts(s, 0, CUTS_SMP).p + o;
        return all - o < MIR_CH ? all - o : MIR_CH;
    }
    *p = (uint8_t *)m;                               /* (zeros: mir_get) */
    i -= MIR_SMPS;
    const char *nm = "";
    if (i >= MIR_NSMP) {
        int nf = 0;
        if (smp_wt((int)(i - MIR_NSMP), &nf, &nm))
            m->n = (uint32_t)nf;
    } else {
        nm = smp_name((int)i);
        if ((s = smp_get((int)i)) != 0)
            m->n = s->n, m->ls = s->ls, m->le_ncut = s->le | (uint32_t)s->ncut << 26, m->rate = s->rate, m->root = s->root, m->bars = s->bars;
    }
    for (o = 0; o < SMP_NAME - 1u && nm[o]; o++)
        m->name[o] = nm[o];
    return MIR_CH;
}
#endif
/* the names a Bluetooth page shows, in bt_nm where its rows have them; how many found, after the known ones */
static int mir_bt(int *known)
{
    int n = 0;
    *known = 0;
    if (lst.bt == 2 && !btdev_busy()) {
        while (n < BT_ROWS && btdev_found(n, bt_nm[n], 0))
            n++;
        return n;
    }
    n = bt_names(known);
    if (lst.bt == 1)
        return n - *known;
    memcpy(bt_nm[BT_ROWS - 1], btdev_name(), sizeof bt_nm[0]);   /* (no list of them: the MIDI device's name last) */
    return 0;
}
/* a pump's duck, as fine as its curve is drawn (duck_trace): it never gets to 0, and each value would be sent */
static float mir_duck(float v) { return v > 0.0f ? (float)(int)(v * 255.0f) * (1.0f / 255.0f) + 0.001f : v; }
static void mir_get(uint32_t i, uint32_t w[MIR_CH / 4u])
{
    uint8_t *p;
    memset(w, 0, MIR_CH);
    if (MIR_GATHERED(i)) {
        mir_gather(i, (uint8_t *)w, 0);
        return;
    }
    memset(&mir_lv, 0, sizeof mir_lv);               /* (what none of these sets: else the last chunk's, sent for nothing) */
    if (i == MC_SYS) {
        mir_lv.sys.batt = (int8_t)plat_battery();
        mir_lv.sys.ble_linked = (uint8_t)plat_ble_linked();
        mir_lv.sys.ble_dev = (uint8_t)plat_ble_device();
        mir_lv.sys.passkey = BT_PASSKEY();
        mir_lv.sys.bta_st = (uint8_t)BTA(state)();
        int known;
        mir_lv.sys.bta_found = (uint8_t)mir_bt(&known), mir_lv.sys.bta_known = (uint8_t)known;
        mir_lv.sys.nsmp = (uint8_t)smp_user_slots(), mir_lv.sys.nwt = (uint8_t)smp_wt_count();
        mir_lv.sys.smp_gen = smp_gen;
        mir_lv.sys.has = (uint8_t)((loom_l != 0) | !wt_missing(0) << 1 | (CYMBALS_OK() != 0) << 2 | (plat_cpu_396() != 0) << 3 |
                                     (LOOM_DEBUGPG ? 1 << 4 | engine_core2_state() << 5 : 0));
        for (int k = 0; k < NPROJ; k++)
            mir_lv.sys.away |= (uint16_t)((project_away(k) != 0) << k);
        for (int s = 0; s < 2 * NTRK + 3; s++)
            mir_lv.sys.room |= (uint32_t)((s < 2 * NTRK ? engine_slot_room(s >> 1, s & 1) : s < 2 * NTRK + 2
                                           ? engine_fx_room(s & 1) : engine_master_room()) != 0) << s;
    } else if (i == MC_MOD) {
        mir_lv.mod.glfo = engine_glfo_now();
        if (proj.trk[AUX_BRAIN].par[TP_LTYPE] == 1 + GS_PUMP)
            mir_lv.mod.glfo = -mir_duck(-mir_lv.mod.glfo);
        mir_lv.mod.duck = mir_duck(engine_duck_now(inst_trk()));
    } else if (i == MC_SLICE && !engine_slice_at(inst_trk(), &mir_lv.slice))
        mir_lv.slice.smp = -1;
    else if (i == MC_SLOT) {
        int st, q = slot_page(ui.page, &st);
        mir_lv.slot.dlen = q >= 0 ? engine_delay_len(st, q) : 0;
        for (int ef = 0; ef < NEF && q >= 0 && lst.open; ef++)
            mir_lv.slot.fits |= (uint32_t)(slot_fits(ui.page, ef, EFX[ef].xdef[0]) != 0) << ef;
        q = smp_shown(inst_trk());
        mir_lv.slot.prep = (uint8_t)smp_preparing(q);
        mir_lv.slot.miss = (uint8_t)smp_miss(q);
    } else if (i - MC_GRAIN < 2u) {
        int32_t pos[MIR_GRAINS];
        uint8_t lvl[MIR_GRAINS];
        const int t = inst_trk(), n = engine_tulle_grains(t, pos, lvl, MIR_GRAINS);
        const smp_t *sm = smp_get(smp_shown(t));
        for (int k = 0; k < n && sm; k++) {
            mir_lv.grain[k][0] = (uint8_t)((float)pos[k] * (float)SLV_W / (float)sm->n);
            mir_lv.grain[k][1] = lvl[k] | 1u;
        }
#if LOOM_CARD
    } else if (i == MC_CARD) {
        const int t = inst_trk(), in = e1_shown(t);
        engine_trk_notes(t, mir_lv.card.on);
        for (int r = 0; r < MS_NREG; r++)
            mir_lv.card.got += (uint8_t)(synth_ms[r].e && synth_ms[r].inst == in);
        mir_lv.card.sd = (uint8_t)plat_sd_state();
        mir_lv.card.load = (uint8_t)(synth_card_load() + 0.5f);
#endif
    } else if (i >= MC_BTNM && i <= MC_BTNM_LAST) {  /* the names a Bluetooth page shows: as pages.c list_bt_audio */
        int known;                                   /* fills them, or the MIDI device's, the one connected last */
        mir_bt(&known);
    }
    uint32_t n = mir_at(i, &p);
    if (n)
        memcpy(w, p, n);
    if (MIR_TURNED(i))
        for (n = MIR_CH / 4u; n--;)
            w[n] = ~w[n];
}

/* a pass over the slots, every MIR_MS: what changed since it was sent goes out, several chunks to a message, as long as
 * there is room (over Bluetooth a message a frame, about 60 bytes of it: the rest at the next ones). A chunk just asked
 * for goes at once */
static void ctl_mirror(uint32_t to)
{
    uint8_t b[MIR_MSG + MIR_PACKED];
    uint32_t n = 0, most = 0;                        /* the message being made; the most it may have */
    const uint32_t now = plat_ms();
    for (int t = 0; t < NTRK; t++) {
        if (t < NALLTRK - NTRK && ui_peak[NTRK + t] > mir_new.peak[t])
            mir_new.peak[t] = ui_peak[NTRK + t];
        if (ui_ghost[t] > mir_new.ghost[t])
            mir_new.ghost[t] = ui_ghost[t];
    }
    if (!mir_due && (uint16_t)(now - mir_t) >= (ui.frame / 2u - duck_at < 3u ? 1u : now - ui_input_ms() < 300u ? MIR_IN_MS : MIR_MS))
        mir_due = MIR_SLOTS, mir_t = (uint16_t)now, mir_loud = mir_new, memset(&mir_new, 0, sizeof mir_new);
    for (uint32_t i = 0, s = mir_next; i < MIR_SLOTS; i++, s = s + 1u < MIR_SLOTS ? s + 1u : 0u) {
        uint32_t w[MIR_CH / 4u], h;
        const uint8_t *d = (const uint8_t *)w;
        if (mir_slot[s].chunk == MIR_OFF || (i >= mir_due && mir_slot[s].sent != MIR_NEW))
            continue;
        mir_get(mir_slot[s].chunk, w);
        h = mir_hash(w);
        if (h == mir_slot[s].sent)
            continue;
        uint8_t *g = ctl_p14(b + n, mir_slot[s].chunk), *o = g + 1;
        uint32_t used = 0;
        *g = 0;
        for (uint32_t k = 0; k < 4u; k++) {          /* (seven bytes at a time: LCP_MSG_CHUNK) */
            uint8_t *m = o++;
            uint32_t top = 0;
            *m = 0;
            for (uint32_t x = 0; x < 7u; x++, d++)
                if (*d)
                    *m |= (uint8_t)(1u << x), top |= (uint32_t)(*d >> 7) << x, *o++ = *d;   /* (ctl_emit: 7 bits of it) */
            if (top)
                *o++ = (uint8_t)top, *g |= (uint8_t)(8u << k);
            if (*m)
                used = (uint32_t)(o - b), *g = (uint8_t)((*g & 0x78u) | (k + 1u));
        }
        used = used ? used : (uint32_t)(g + 1 - b);
        if (n && used > most) {                      /* (no more in this one) */
            ctl_emit(to, LCP_MSG_CHUNK, b, n, 0);
            used -= n;
            for (uint32_t k = 0; k < used; k++)
                b[k] = b[n + k];
            n = 0;
        }
        if (!n) {
            most = ctl_tx_free(to);
            if (most < used + 7u) {                  /* (from here on the next time) */
                mir_next = (uint8_t)s, mir_due = (uint8_t)(mir_due > i ? mir_due - i : 0u);
                return;
            }
            most = most - 7u < MIR_MSG ? most - 7u : MIR_MSG;
        }
        if (mir_slot[s].chunk == MC_SYS || mir_slot[s].chunk == MC_SLOT)
            ui.sig[1] = 0;                           /* (other samples in the bank, no card, a sample on its way: pictures that
                                                      * do not look for it draw again here too, as the app's do) */
        mir_slot[s].sent = h;
        n = used;
    }
    mir_due = 0;
    if (n)
        ctl_emit(to, LCP_MSG_CHUNK, b, n, 0);
}

/* THEME: words of the theme on screen, a slot kept, the changes dropped, a slot read */
__attribute__((noinline)) static uint8_t ctl_theme(const uint8_t *a, uint32_t na, uint32_t src)
{
    const uint32_t op = a[0], k = op & 15u;
    theme_t t;
    if (op < TH_WORDS) {
        uint8_t *const b = (uint8_t *)&t;
        if (!(ctl.ports & src))                      /* (nobody would say when to drop them) */
            return LCP_ERR_STATE;
        if (na < 4u || na % 3u != 1u)
            return LCP_ERR_FORMAT;
        t = *theme_now();
        for (uint32_t i = op, j = 1; j < na; i++, j += 3u) {
            const uint32_t v = ctl_u14(a + j) | (uint32_t)a[j + 2u] << 14;
            if (i >= TH_WORDS || v > 0xFFFFu)
                return LCP_ERR_RANGE;
            b[2u * i] = (uint8_t)v, b[2u * i + 1u] = (uint8_t)(v >> 8);
        }
        for (uint32_t i = 0; i < sizeof t.name; i++)
            if (t.name[i] && (uint8_t)(t.name[i] - ' ') > '~' - ' ')
                return LCP_ERR_RANGE;
        if (t.tint > 16u || t.mid > 16u)
            return LCP_ERR_RANGE;
        theme_edit(&t, src);
    } else if (op == 0x50u)
        theme_drop(15u);
    else if (k >= NTHEMES || (op & 0x50u) != 0x40u)
        return LCP_ERR_RANGE;
    else if (op < 0x50u) {
        if (!theme_now()->name[0])
            return LCP_ERR_EMPTY;
        if (store_held || theme_keep((int)k))
            return LCP_ERR_STATE;
    } else {
        uint8_t m[1u + TH_WORDS * 3u] = {(uint8_t)k}, *q = m + 1;
        t = *theme_at((int)k);
        for (uint32_t i = 0; i < sizeof t; i += 2u)
            q = ctl_p16(q, (uint16_t)(((uint8_t *)&t)[i] | ((uint8_t *)&t)[i + 1u] << 8));
        ctl_emit(src, LCP_MSG_THEME, m, sizeof m, 0);
    }
    return LCP_ERR_OK;
}

/* Minimum argument count per command (0xFF = unsupported) */
static const uint8_t CTL_MIN_NA[0x23] = {
    0xFF, 0, 0, 1, 2, 0xFF, 0xFF, 3, 4, 1, 1, 1, 1, 1, 0, 2, 4, 2, 0xFF, 0, 3, 4, 1, 2, 1, 3, 2, 4, 2, 7, 3, 3, 1, 0, 1
};

__attribute__((noinline)) static void ctl_rx(const uint8_t *p, uint32_t n, uint32_t src)
{
    if (n < 6u || p[0] != LCP_HDR0 || p[1] != LCP_HDR1 || p[2] != LCP_HDR2)
        return;
    uint8_t ver = p[3], cmd = p[4], req = p[5], rc = LCP_ERR_OK;
    const uint8_t *a = p + 6;
    uint32_t na = n - 6u, to = 0;               /* (to: the steps' one port; 0: all of them) */
    int t = 0, pg = 0;                           /* (the step commands': steps) */
    if (ver != LCP_VER) { ctl_send_ack(src, req, cmd, LCP_ERR_UNSUP); return; }
    if (cmd >= 0x40u) return;
    if (cmd >= sizeof CTL_MIN_NA || CTL_MIN_NA[cmd] == 0xFFu) { rc = LCP_ERR_UNSUP; goto ack; }
    if (na < CTL_MIN_NA[cmd]) { rc = LCP_ERR_FORMAT; goto ack; }

    switch (cmd) {
    case LCP_CMD_HELLO: {
        uint32_t caps = na >= 2u ? ctl_u14(a) : (LCP_CAP_STATE | LCP_CAP_METERS | LCP_CAP_AUTO_SNAP);
        uint32_t now = plat_ms();
        /* Immediately drop a dead or stalled peer transport so USB <-> BLE failover never starves */
        if (src == TO_BLE_HOST && (ctl.ports & TO_USB)) {
            if (ctl_usb_dead(now) || (plat_sysex_queued() > 0u && plat_sysex_room() < 64u))
                ctl_drop_port(TO_USB);
        }
        if (src == TO_USB) {
            ctl.usb_sess = plat_usb_session();
            ctl.usb_stall_t = now;
            ctl.usb_q_last = (uint16_t)plat_sysex_queued();
            if ((ctl.ports & TO_BLE_HOST) && !plat_ble_connected())
                ctl_drop_port(TO_BLE_HOST);
        }
        ctl.ports |= (uint8_t)src;
        ctl.caps = (uint8_t)(caps & CTL_CAPS_SUP);
        ctl.menu_h = 0;                          /* (the list open sent again, under its number: a keepalive's too) */
        memset(ctl.menu_row_h, 0, sizeof ctl.menu_row_h);
        ctl.meter_ms = (na >= 3u && a[2] >= 30u) ? a[2] : 67u;
        memset(ctl.mpeak, 0, sizeof ctl.mpeak);
        memset(ctl.msent, 0xFF, sizeof ctl.msent);   /* (none of them a level: sent whatever they are, silence too) */
        /* Defer HELLO_REPLY if sx_out_q is still draining stale packets after a force-close */
        if (ctl_tx_room(src, 20u)) {
            ctl.hello_pend &= (uint8_t)~src;
            ctl_emit_hello_reply(src, req, (uint8_t)(caps >> 7));
        } else {
            ctl.hello_pend |= (uint8_t)src;
            ctl.hello_req = req;
            ctl.hello_caps = (uint8_t)(caps >> 7);
        }
        if (caps & LCP_CAP_AUTO_SNAP)
            ctl_snap_start(req, 0x7Fu, src);
        return;
    }
    case LCP_CMD_BYE:
        ctl_drop_port(src);
        break;
    case LCP_CMD_THEME:
        rc = ctl_theme(a, na, src);
        break;
    case LCP_CMD_WATCH: {
        uint32_t s = a[0];
        if (na < 4u) {
            if (s < 2u) {                            /* (2 on: only its clock, the sums, and whether it is on) */
                mir_on = (uint8_t)(s ? mir_on | src : mir_on & ~src);
                if (s || !mir_on)
                    memset(mir_slot, 0xFF, sizeof mir_slot);
            }
            uint8_t m[8 + MIR_SLOTS / 8u + 1u] = {MIR_ID & 0x7Fu, MIR_ID >> 7, mir_on & src ? MIR_SLOTS : 0u};
            uint32_t ms = plat_ms();
            for (int i = 3; i < 8; i++, ms >>= 7)
                m[i] = (uint8_t)ms;
            m[7] |= (uint8_t)(LOOM_CARD << 4);       /* (the clock's last bits, and the edition) */
            for (uint32_t k = 0; k < MIR_SLOTS / 8u; k++)
                m[8u + k] = (uint8_t)mir_sum(k, s);
            m[8u + MIR_SLOTS / 8u] = (uint8_t)s;     /* (which question this answers) */
            ctl_emit(src, LCP_MSG_MIRROR_INFO, m, sizeof m, 0);
            return;
        }
        for (; na >= 4u; na -= 3u, a += 3)
            for (uint32_t k = 0, c = ctl_u14(a + 2); k < a[1] && s < MIR_SLOTS; k++, s++, c++)
                mir_slot[s].chunk = c < MIR_N ? c : MIR_OFF, mir_slot[s].sent = MIR_NEW;
        return;                                      /* (its answer: the chunks) */
    }
    case LCP_CMD_VERSION: {
        uint8_t m[5 + sizeof APP_NAME + sizeof APP_VERSION] = {req, SPOOL_BUILD & 0x7Fu, SPOOL_BUILD >> 7, SPOOL_INTERFACE, LOOM_CARD};
        uint32_t k = 5u + ctl_put_str(m + 5, APP_NAME, sizeof APP_NAME - 1u);
        k += ctl_put_str(m + k, APP_VERSION, sizeof APP_VERSION - 1u);
        ctl_emit(src, LCP_MSG_VERSION, m, k, 0);
        return;
    }
    case LCP_CMD_GET_STATE:
        ctl.ports |= (uint8_t)src;
        ctl_send_ack(src, req, cmd, LCP_ERR_OK);
        ctl_snap_start(req, na >= 1u ? a[0] : 0x7Fu, src);
        return;
    case LCP_CMD_SELECT_TRACK:
        if (a[0] >= NALLTRK && a[0] != AUX_MOD) rc = LCP_ERR_RANGE;
        else {
            const uint8_t was = ui.page;
            if (a[0] != ctl.ext_trk) ctl_clear_ext_notes(0);
            track_select(a[0]);
            if (a[0] == AUX_MOD) {
                ctl_show_mod();
            } else if (a[0] == AUX_PUNCH) {
                if (ui.page != P_THROWS && !(steps_page(ui.page) && ctl.tw_trk > 0))
                    ctl_show_page(P_THROWS);
            } else if (a[0] == AUX_BRAIN || a[0] == AUX_WEAVE) {
                int ok = ui.page == P_ENGINE ||
                         (a[0] == AUX_BRAIN && (ui.page == P_PLAY || ui.page == P_SUB || (ui.page == P_CHORDS && was == P_CHORDS))) ||
                         (steps_page(ui.page) && ctl.tw_trk > 0);
                if (!ok) ctl_show_page(P_ENGINE);
            }
            ctl_midi_trk();
        }
        break;
    case LCP_CMD_PRESET_STEP: {
        int t = ctl_trk(a[0]), d = (int)(int8_t)(a[1] << 1) >> 1;
        if (t < 0 || !d) rc = LCP_ERR_RANGE;
        else if (is_midi(t)) rc = LCP_ERR_UNSUP;
        else if (na >= 3) {
            int snd = a[2];
            if (!is_drum(t)) rc = LCP_ERR_UNSUP;
            else if (snd >= DL_NSOUND) rc = LCP_ERR_RANGE;
            else {
                kit_sound_step(t, snd, d);
                if (t == inst_trk()) {
                    ui.dsound = (uint8_t)snd;
                    ctl_inv_pdesc(0, LCP_NPARAM);
                }
                ctl.edited |= (uint8_t)(1u << t);
            }
        } else {
            if (is_drum(t)) kit_step(t, d);
            else preset_step(t, d);
            ctl.edited &= (uint8_t)~(1u << t);
        }
        break;
    }
    case LCP_CMD_PARAM_DELTA:
    case LCP_CMD_PARAM_SET: {
        int is_set = cmd == LCP_CMD_PARAM_SET, t = ctl_trk(a[0]), pid = a[1];
        ctl_pdesc_t d;
        if (is_set && (pid == LCP_P_ENGINE || pid == LCP_P_SOUND)) {
            rc = (uint8_t)ctl_pick(CTL_ROW_KNOB + pid, (int)ctl_u14(a + 2));
            break;
        }
        if (t < 0 || pid >= LCP_NPARAM) { rc = LCP_ERR_RANGE; break; }
        ctl_param_resolve(t, pid, &d);
        if (!(d.flags & LCP_PF_AVAIL)) { rc = LCP_ERR_UNSUP; break; }
        int dv = (int)(int8_t)(a[2] << 1) >> 1;
        if (is_set) {
            if ((rc = (uint8_t)ctl_pick(CTL_ROW_KNOB + pid, (int)ctl_u14(a + 2))) != LCP_ERR_OK) break;
        } else if (pid == LCP_P_MASTER)
            ctl_mst_to(ctl_mst_val() + dv);
        else if (dv && pid < 4) {
            static const uint8_t ENC_ROLE[3] = {EN_SELECT, EN_PRESET, EN_ALGO};
            ctl_enc(ENC_ROLE[pid - 1], dv > 0 ? 1 : -1);
        } else if (dv) {
            accel_off = 1;
            knob_do(pid & 3, dv);
            accel_off = 0;
        }
        if (pid && pid < 4) {
            ctl_midi_trk();
            ctl_sync_sel(ctl.ports | src, 0);
        }
        ctl_send_ack(src, req, cmd, LCP_ERR_OK);
        ctl_sync_param(ctl.ports | src, inst_trk(), pid, 2);
        return;
    }
    case LCP_CMD_SCENE_SELECT:
    case LCP_CMD_SCENE_CREATE: {
        int s = a[0], fl = na >= 2u ? a[1] : (cmd == LCP_CMD_SCENE_CREATE);
        if (s >= NSCENE) rc = LCP_ERR_RANGE;
        else if (cmd == LCP_CMD_SCENE_CREATE && pats.scene[s].used) rc = LCP_ERR_STATE;
        else if (cmd == LCP_CMD_SCENE_SELECT && !pats.scene[s].used && !(fl & 1)) rc = LCP_ERR_EMPTY;
        else scene_go(s, (fl & 2) || !playing() ? SCENE_NOW : scene_when());
        break;
    }
    case LCP_CMD_SCENE_PAGE:
        if (a[0] == LCP_NONE_7) ui.scene_pg = (uint8_t)((ui.scene_pg ^ 1u) & 1u);
        else if (a[0] <= 1u) ui.scene_pg = a[0];
        else rc = LCP_ERR_RANGE;
        break;
    case LCP_CMD_TRANSPORT_SET: {
        if (a[0] > 4u) { rc = LCP_ERR_RANGE; break; }
        int m = a[0] == 4u ? !playing() : (int)a[0];
        if (m == 3) { rc = LCP_ERR_UNSUP; break; }
        if (m == 0) { if (playing()) engine_transport(0); else ui.rec_armed = 0; rec_off(); }
        else if (!playing()) {
            if (m == 1) {
                seq.song_on = 0;
                if (ui.rec_armed) { ui.rec_armed = 0; ctl_rec_start_play(); }
            }
            engine_transport(m == 2 ? 2 : 3);
        }
        break;
    }
    case LCP_CMD_RECORD_SET: {
        if (a[0] > 3u) { rc = LCP_ERR_RANGE; break; }
        int m = a[0];
        if (m == 3) m = playing() ? ((ui.rec_latched || seq.rec || seq.rec_wait) ? 0 : 1) : (ui.rec_armed ? 0 : 2);
        if (m == 0) { ui.rec_armed = 0; rec_off(); }
        else if (m == 1) {
            ui.rec_armed = 0; ui.rec_latched = 1;
            if (!playing()) { seq.song_on = 0; ctl_rec_start_play(); engine_transport(3); }
            else if (!seq.rec && !seq.rec_wait) rec_begin();
        } else if (playing() || mod_sel()) rc = LCP_ERR_STATE;
        else if (!ui.rec_armed) { ui.rec_armed = 1; step_rec_start(); }
        break;
    }
    case LCP_CMD_PANIC:
        ctl_clear_ext_notes(1);
        engine_panic();
        break;
    case LCP_CMD_TEMPO_SET:
        set_tempo_x10((int)ctl_u14(a));
        break;
    case LCP_CMD_MUTE_SET: {
        uint8_t k = a[0], t = a[1], sub = a[2], v = a[3];
        if (k > 4u) { rc = LCP_ERR_RANGE; break; }
        if (k == 0u) {
            if (t >= NSEQT && t != AUX_MOD) { rc = LCP_ERR_RANGE; break; }
            int bit = t == AUX_MOD ? MOD_BIT : (int)t;
            set_mute(bit, ctl_want_bit(seq.mute >> bit & 1u, v));
        } else if (t >= NTRK) {
            rc = LCP_ERR_RANGE;
        } else if (k == 1u) {
            mix_put(t, v == 3u ? (proj.mixm[t] == MIX_ON ? MIX_MUTE : MIX_ON) : (int)(v % 3u));
            mix_send();
        } else if (k == 2u) {
            int on = ctl_want_bit(ui.solo >> t & 1u, v);
            if (sub != 1u) solo_end();
            if (on) { solo_begin(t); ui.solo_lat = sub == 1u ? (uint16_t)(ui.solo_lat | (1u << t)) : (uint16_t)(1u << t); }
            else if (sub == 1u) { ui.solo &= (uint16_t)~(1u << t); ui.solo_lat &= (uint16_t)~(1u << t); }
            mix_send();
        } else {
            int ks = kit_slot(t);
            if (sub >= DL_NSOUND || (k == 3u ? ks < 0 : !is_drum(t))) rc = LCP_ERR_RANGE;
            else {
                uint32_t cur = ((k == 3u ? seq.kmute[ks] : (uint32_t)mix_keys(t)) >> sub) & 1u;
                if ((int)cur != ctl_want_bit(cur, v)) { if (k == 3u) kit_sound_mute(t, sub); else { mix_sound(t, sub); mix_send(); } }
            }
        }
        break;
    }
    case LCP_CMD_PATTERN_SELECT: {
        int t = ctl_pat_trk(a[0]);
        if (t < 0 || (a[1] >= NPATT && a[1] != LCP_NONE_7)) rc = LCP_ERR_RANGE;
        else {
            rc = (uint8_t)ctl_pat_select(t, a[1], 0);
            if (rc == LCP_ERR_OK) ctl_goto_steps(t);
        }
        break;
    }
    case LCP_CMD_DRUM_STEPS_GET: {
        int t = ctl_trk(a[0]), snd = a[1];
        if (t < 0 || (snd >= NDRUM && snd != LCP_NONE_7) || !is_drum(t)) { rc = LCP_ERR_RANGE; break; }
        if (snd < NDRUM && t == inst_trk()) ui.dsound = (uint8_t)snd;
        ctl_send_ack(src, req, cmd, LCP_ERR_OK);
        ctl_send_drum_steps(src, t, snd, a[2]);
        return;
    }
    case LCP_CMD_DRUM_STEP_TOGGLE: {
        int t = ctl_trk(a[0]), snd = a[1], st_i = (int)ctl_u14(a + 2);
        if (t < 0 || snd >= NDRUM || !is_drum(t)) { rc = LCP_ERR_RANGE; break; }
        if (pat_none(t)) { rc = LCP_ERR_STATE; break; }
        if (st_i >= tp_len(tpat(t))) { rc = LCP_ERR_RANGE; break; }
        undo_pat(t, cur_pat(t), 0);
        step_t *st = pat_stw(&pats, tpat(t), st_i);
        if (step_empty(st)) memset(st, 0, sizeof *st);
        kit_toggle(st, snd + 1);
        if (!kit_has(st, snd + 1)) hit_sound_off(t, cur_pat(t), st_i, snd);
        step_fresh_if_empty(st);
        mark_dirty();
        ctl_bump_rev();
        ctl_send_ack(src, req, cmd, LCP_ERR_OK);
        ctl_send_drum_steps(ctl.ports | src, t, snd, st_i / 16);
        return;
    }
    case LCP_CMD_SCENE_CLEAR:
        if (a[0] >= NSCENE) rc = LCP_ERR_RANGE;
        else if (!pats.scene[a[0]].used) rc = LCP_ERR_EMPTY;
        else { ui.ask_arg = a[0]; ui.scene_from = 0xFF; act_clear_scene(); }
        break;
    case LCP_CMD_PATTERN_CLEAR: {
        int t = ctl_pat_trk(a[0]), p = a[1];
        if (t < 0 || p >= NPATT) { rc = LCP_ERR_RANGE; break; }
        if (t == AUX_WEAVE) {
            undo_arr();
            memset(pats.weave[p].st, 0, sizeof pats.weave[p].st);
        } else if (t == AUX_MOD) {
            undo.valid = 0;                      /* (MOD has no undo: nor may an older change come back for it) */
            ctl_clear_lanes(AUX_MOD, p);
            md_len_set(&pats.mod[p], 16);
            pats.mod[p].scale = TS_16;
            seq.mod_edit = 1;
        } else {
            undo_pat(t, p, 0);
            pat_free(&pats.pat[t][p]);
            if (seq.pcue[t] == p) seq.pcue[t] = 0xFF;
            ctl_clear_lanes(t, p);
        }
        mark_dirty();
        break;
    }
    case LCP_CMD_UI_NAV:
        if (a[0] > 19u) rc = LCP_ERR_FORMAT;
        else if (a[0] == 1u || a[0] == 2u) {
            int d = a[0] == 1u ? 1 : -1;
            if (lst.open) list_move(d); else page_turn(d);
        } else if (a[0] == 7u) {
            if (mod_sel()) {
                ctl_show_mod();
            } else if (ui.page == P_GRID && !lst.open) {   /* (SEQ itself turns Free Play on there) */
                ctl_show_page(P_STEPS);
            } else if (ui.page != P_STEPS) {
                button_up(B_SEQ);
            }
            ui.freeplay = 0;
        } else if (a[0] == 8u || a[0] == 9u) {
            ctl.flags = (uint8_t)((ctl.flags & ~CTL_F_REC_HOLD) | (a[0] == 8u ? CTL_F_REC_HOLD : 0u));
        } else if (a[0] == 10u || a[0] == 11u) {
            if (!step_held() || ui.sel_steps) rc = LCP_ERR_STATE;   /* (the step menu open: as OCT-, OCT+) */
            else {
                step_move(a[0] == 11u ? 1 : -1);
                t = sel_trk();
                pg = ui.bar;
                goto steps;
            }
        } else if (a[0] == 12u || a[0] == 13u) {
            if (mod_sel() || is_aux(sel_trk())) rc = LCP_ERR_UNSUP;
            else {
                ctl_engine(eg_step(proj.trk[sel_trk()].par[TP_ENGINE], a[0] == 12u ? 1 : -1));
            }
        } else if (a[0] == 14u || a[0] == 15u) {
            ui.ask = 0; lst.open = 0; ui.held = 0; ui.trickpg = 0; ui.lockpg = 0; ui.chordmode = 0;
            if (a[0] == 14u) {
                ui.pg_last[G_GLO] = P_MIX;
                ctl_show_page(P_MIX);
            } else {
                if (mod_sel() || is_fx(sel_trk()))
                    track_select(ui.last_inst);
                if (!is_aux(sel_trk())) {
                    ui.pg_last[G_FX] = P_SENDS;
                    ctl_show_page(P_SENDS);
                } else {
                    button_up(B_FX);
                }
            }
        } else if (a[0] == 18u) {
            if (!undo.valid || undo.redo) rc = LCP_ERR_EMPTY;
            do_undo(0);                          /* (nothing left: it says so) */
        } else {
            static const uint8_t NAV_BTN[20] = {B_SEL, 0, 0, B_HOME, B_GLO, B_ARP, B_EDIT,   /* (the others: above) */
                                                [16] = B_ENV, [17] = B_LFO, [19] = B_FX};
            button_up(NAV_BTN[a[0]]);
        }
        break;
    case LCP_CMD_TRACK_STEPS_GET: {
        if (a[1] == 0x7Eu) {
            ctl.tw_trk = 0;
            if (ctl.flags & CTL_F_STEP_HLD) ctl_end_step_hold();
            break;
        }
        t = ctl_pat_trk(a[0]);
        if (t < 0 || (a[1] >= NSTEP / 16 && a[1] != LCP_NONE_7)) { rc = LCP_ERR_RANGE; break; }
        ctl_page_t o;                            /* (the bar asked for, within the track's length) */
        ctl_track_page_hash(t, a[1] == LCP_NONE_7 ? (int)ui.bar : (int)a[1], &o);
        pg = o.pg;
        if (a[1] != LCP_NONE_7 && ctl_on_steps(t))
            ui.bar = (uint8_t)pg;
        to = src;                                /* (asked for: to whom asked) */
        goto steps;
    }
    case LCP_CMD_STEP_PAD: {
        const int w = a[2], down = a[3];
        wvpat_t *wp = 0;
        int slen;
        t = ctl_pat_trk(a[0]);
        if (t < 0 || w >= 16 || down > 1 || (a[1] >= NSTEP / 16 && a[1] != LCP_NONE_7)) { rc = LCP_ERR_RANGE; break; }
        const int mod = t == AUX_MOD;
        if (t == AUX_WEAVE)
            wp = ctl_wv();
        else if (mod ? mod_none() : pat_none(t)) { rc = LCP_ERR_STATE; break; }
        if (mod ? !mod_sel() : t != sel_trk() || mod_sel()) track_select(t);
        if (mod)
            ctl_show_mod();
        else if (!steps_page(ui.page))
            ctl_show_page(P_STEPS);
        slen = wp ? ctl_wv_len(wp) : mod ? ctl_mod_len() : shown_len(t);
        pg = clampi(down && a[1] != LCP_NONE_7 ? (int)a[1] : (int)ui.bar, 0, (slen - 1) / 16);
        const int s = pg * 16 + w;
        if (!wp && !mod)
            ui.freeplay = 0;
        if (down) {
            ui.bar = (uint8_t)pg;
            if (s >= slen) { rc = LCP_ERR_RANGE; break; }
        }
        if (wp) {                                /* WEAVE: one step held at a time */
            if (down) {
                ui.touched = -1;
                if (ui.wv_step >= WV_NSTEP) {
                    ui.wv_step = (uint8_t)s;
                    ui.held_used = 0;
                    ctl.step_t = (uint16_t)plat_ms();
                    ctl.flags |= CTL_F_STEP_HLD;
                } else {
                    int l = held_len(s - ui.wv_step + 1, wp->st[ui.wv_step].len);
                    if (l > 0) {
                        undo_arr();
                        wp->st[ui.wv_step].len = (uint8_t)(l > WV_NSTEP ? WV_NSTEP : l);
                        ui.held_used = 1;
                        mark_dirty();
                    }
                }
            } else if (s == ui.wv_step) {
                if (ctl_tapped()) {
                    wv_step_t *st = &wp->st[s];
                    uint32_t m;
                    undo_arr();
                    m = wv_mask(st) ? 0u : (ui.wv_last ? ui.wv_last : 1u);
                    st->m1 = (uint8_t)(m >> 8);
                    st->m0 = (uint8_t)m;
                    st->len = m ? 4 : 0;
                    mark_dirty();
                }
                ui.wv_step = 0xFF;
                ctl.flags &= (uint8_t)~CTL_F_STEP_HLD;
                ui.touched = -1;
            }
        } else if (ui.sel_steps) {               /* the step menu open, or SEL held on a lock page: its steps stay,
                                                  * let go or not (key_down, key_up) */
            if (ui.sel_lock_pat != PAT_NONE && (ui.sel_steps >> w & 1u)) {
                if (down) ui.sel_released &= (uint16_t)~(1u << w);
                else ui.sel_released |= (uint16_t)(1u << w);
                if (!down && !lst.step_sel) ui.btn_used |= 1u << B_SEL;
            }
            if (!(ui.sel_steps & ~ui.sel_released)) ctl.flags &= (uint8_t)~CTL_F_STEP_HLD;
        } else if (down) {
            if (ui.held && smv.keys) break;
            ui.touched = -1;
            smv.keys = 0;
            if (ui.held) {                       /* (MOD's steps have no length) */
                ui.len_key = (uint8_t)(!mod && !(ui.held & (ui.held - 1u)) && !ui.len_key && w > ui.held_first ? w + 1 : 0);
                if (ui.len_key) ui.held_used = 0;
                ui.held_multi = 1;
            } else {
                ui.held_first = (uint8_t)w;
                ui.held_used = ui.held_multi = ui.held_pg = ui.len_key = 0;
                ctl.step_t = (uint16_t)plat_ms();
            }
            ui.held |= (uint16_t)(1u << w);
            ui.key_t[WHITE_K[w]] = plat_ms();    /* (step_length_pending's) */
            ctl.flags |= CTL_F_STEP_HLD;
        } else if (smv.keys >> w & 1u) {
            smv.keys &= (uint16_t)~(1u << w);
            if (!smv.keys) { ctl_end_step_hold(); ui.touched = -1; }
        } else if (ui.held >> w & 1u) {
            if (ui.len_key && (w == ui.len_key - 1 || w == ui.held_first)) {
                if (step_length_pending())
                    step_length_to(ui.len_key - 1);
                ui.held_used = 1;
                ui.len_key = 0;
            }
            if (!ui.held_multi && ctl_tapped()) {
                if (mod) mod_step_tap(w);
                else step_toggle(w);
            }
            ctl_pad_up(w);
        }
        goto steps;
    }
    case LCP_CMD_PATTERN_CLONE: {                /* (CLIP_PASTE's before it: a pattern, on its own track) */
        int t = ctl_pat_trk(a[0]);
        rc = t < 0 || a[1] == a[2] ? LCP_ERR_RANGE
           : (uint8_t)ctl_paste(LCP_CLIP_PATTERN, t, a[1], 0, t, a[2], 0, na >= 4u ? a[3] : 1u);
        break;
    }
    case LCP_CMD_CLIP_PASTE: {
        uint8_t fl = na >= 8u ? a[7] : 1u;
        rc = (uint8_t)(a[0] == LCP_CLIP_SCENE ? ctl_paste_scene(a[3], a[6], fl)
                                              : ctl_paste(a[0], ctl_pat_trk(a[1]), a[2], a[3], ctl_pat_trk(a[4]), a[5], a[6], fl));
        break;
    }
    case LCP_CMD_PATTERN_LEN: {
        int t = ctl_pat_trk(a[0]), len = (int)ctl_u14(a + 1);
        rc = (uint8_t)(t < 0 ? LCP_ERR_RANGE : ctl_len_set(t, len));
        break;
    }
    case LCP_CMD_MENU_ROW:
        rc = (uint8_t)ctl_menu_do(a[0], a[1], (int)(int8_t)(a[2] << 1) >> 1,
                                   na >= 6u ? 0x100 + (int)ctl_u14(a + 4) : na < 4u ? -1 : a[3] == 0x7Fu ? 0x7F : 0x100 + a[3]);
        break;
    case LCP_CMD_BRAIN_KEY: {
        int note = a[0], on = a[1];
        if (note < 1 || note > 127 || on > 1) { rc = LCP_ERR_RANGE; break; }
        int was_down = ctl.ext_trk == AUX_BRAIN && (ctl.ext_notes[(unsigned)note >> 5] >> (note & 31) & 1u);
        engine_brain_key(note, on);
        ctl_ext_note(AUX_BRAIN, note, on);
        if (on) {
            chord_remember(note);
            if (sel_trk() == AUX_BRAIN && ui.rec_armed && !playing())
                step_rec_key(note);
        } else {
            chord_del(note);
            if (was_down && sel_trk() == AUX_BRAIN && ui.rec_armed && !playing())
                step_rec_key_up();
        }
        break;
    }
    }
ack:
    ctl_send_ack(src, req, cmd, rc);
    return;
steps:                                           /* a step command's: ACKed, then track t's steps of bar pg */
    ctl_send_ack(src, req, cmd, LCP_ERR_OK);
    ctl_send_track_steps(to ? to : ctl.ports | src, t, pg);
}

/* ---- Entry points ---- */
static void ctl_init(void)
{
    uint8_t gen = ctl.proj_gen;
    memset(&ctl, 0, sizeof ctl);
    ctl.proj_gen = ctl.seen_gen = gen;
    ctl.meter_ms = 67u;
    ctl.last_ph = 0xFFFFu;
    ctl.ext_trk = 0xFFu;
    mir_on = 0;
    ctl_ble_w = ctl_ble_r = 0;
    ctl_ble_ok = (uint8_t)(plat_ble_stream(&CTL_BLE_STREAM) != 0);
}

static void ctl_proj_changed(void)
{
    ctl.proj_gen = (uint8_t)((ctl.proj_gen + 1u) & 0x7Fu);
    ctl.edited = 0;
    ctl.dw_trk = 0;
    ctl.tw_trk = 0;
    ctl_clear_remote_holds();
    ctl.last_ph = 0xFFFFu;
    ctl_clear_ext_notes(1);
}

static void ctl_ext_note(int trk, int raw_note, int on)
{
    if (!ctl.ports || (unsigned)raw_note > 127u)
        return;
    uint32_t bit = 1u << (raw_note & 31);
    if (!on) {
        if (trk == ctl.ext_trk)
            ctl.ext_notes[(unsigned)raw_note >> 5] &= ~bit;
        return;
    }
    if (trk != ctl.ext_trk) {
        ctl_clear_ext_notes(0);
        ctl.ext_trk = (uint8_t)trk;
    }
    ctl.ext_notes[(unsigned)raw_note >> 5] |= bit;
    if (!is_drum(trk) && trk == sel_trk() && !ui.keys) {
        while (raw_note < key_note(0) && ui.oct > -4) ui.oct--;
        while (raw_note > key_note(26) && ui.oct < 4) ui.oct++;
    }
}

static uint32_t ctl_ext_keys_mask(int trk)
{
    if (!ctl.ports || trk != ctl.ext_trk || (unsigned)trk > AUX_BRAIN)
        return 0u;
    uint32_t m = 0u;
    if (is_drum(trk)) {
        int n0 = kit_note0(proj.trk[trk].par);
        for (int d = 0; d < NDRUM; d++) {
            int n = n0 + d;
            if ((unsigned)n <= 127u && (ctl.ext_notes[(unsigned)n >> 5] >> (n & 31) & 1u))
                m |= 1u << BLACK_K[d];
        }
        return m;
    }
    int lo = key_note(0), hi = key_note(26);
    for (int w = 0; w < 4; w++) {
        uint32_t bits = ctl.ext_notes[w];
        while (bits) {
            int n = (w << 5) + __builtin_ctz(bits);
            bits &= bits - 1u;
            if (n >= lo && n <= hi)
                m |= 1u << (n - lo);
        }
    }
    return m;
}

static int ctl_sysex(const uint8_t *p, uint32_t n)
{
    if (n < 5u || p[0] != LCP_HDR0 || p[1] != LCP_HDR1 || p[2] != LCP_HDR2) return 0;
    ctl_rx(p, n, TO_USB);
    return 1;
}

static void ctl_midi_pkt(uint32_t pkt)
{
    uint32_t cin = pkt & 0x0Fu, n = (cin == 4u || cin == 7u) ? 3u : (cin == 6u ? 2u : 1u);
    for (uint32_t i = 0; i < n; i++) {
        uint8_t x = (uint8_t)(pkt >> (8u + 8u * i));
        if (x == 0xF0u) { ctl.rx_on = 1u; ctl.rx_n = 0u; }
        else if (x == 0xF7u) { if (ctl.rx_on) { ctl.rx_on = 0u; ctl_rx(ctl.rx, ctl.rx_n, TO_BLE_HOST); } }
        else if (x & 0x80u) ctl.rx_on = 0u;
        else if (ctl.rx_on) { if (ctl.rx_n < CTL_RX_MAX) ctl.rx[ctl.rx_n++] = x; else ctl.rx_on = 0u; }
    }
}

/* ---- Main-loop service ---- */
static void (*const CTL_SYNC_FN[5])(uint32_t, int) = {
    ctl_sync_sel, ctl_sync_scenes, ctl_sync_trans, ctl_sync_mutes, ctl_sync_pats
};

__attribute__((noinline)) static void ctl_frame(void)
{
    ctl_mst_poll();
    if (!ctl.ports) return;
    uint32_t now = plat_ms();
    if ((ctl.ports & TO_BLE_HOST) && !plat_ble_connected())
        ctl_drop_port(TO_BLE_HOST);
    if ((ctl.ports & TO_USB) && ctl_usb_dead(now))
        ctl_drop_port(TO_USB);
    if (!ctl.ports) return;
    uint32_t to = ctl.ports;

    /* Flush any deferred HELLO_REPLY before streaming snapshot or live deltas */
    if (ctl.hello_pend) {
        static const uint8_t HP[2] = {TO_USB, TO_BLE_HOST};
        ctl.hello_pend &= (uint8_t)to;
        for (int i = 0; i < 2; i++)
            if ((ctl.hello_pend & HP[i]) && ctl_tx_room(HP[i], 20u)) {
                ctl_emit_hello_reply(HP[i], ctl.hello_req, ctl.hello_caps);
                ctl.hello_pend &= (uint8_t)~HP[i];
            }
        if (ctl.hello_pend)
            return;
    }

    if (mir_on & to)                                 /* (before a project's snapshot: the screen shows it at once) */
        ctl_mirror(mir_on & to);

    if (ctl.proj_gen != ctl.seen_gen) { ctl.seen_gen = ctl.proj_gen; ctl_snap_start(0u, 0x7Fu, to); }

    if (ctl.snap_stage != SNAP_IDLE) {
        uint32_t sto = ctl.snap_to & ctl.ports;
        int budget = 4;
        if (!sto) { ctl.snap_stage = SNAP_IDLE; return; }
        while (ctl.snap_stage != SNAP_IDLE && budget-- > 0 && ctl_tx_room(sto, 50u)) {
            uint8_t st = ctl.snap_stage;
            if (st == SNAP_BEGIN || st == SNAP_END) {
                uint8_t b[5] = {st == SNAP_END, ctl.snap_req, ctl.proj_gen, proj_slot < NPROJ ? proj_slot : LCP_NONE_7, ctl.rev};
                ctl_emit(sto, LCP_MSG_STATE_BOUNDARY, b, 5u, 0);
                if (st == SNAP_END) { ctl.snap_stage = SNAP_IDLE; break; }
            } else if (st < SNAP_SEL) { if (ctl.snap_sec & 1u) ctl_sync_track(sto, st - SNAP_TRK0, 1); }
            else if (st <= SNAP_PAT) { int idx = st - SNAP_SEL; if (ctl.snap_sec & (1u << idx)) CTL_SYNC_FN[idx](sto, 1); }
            else { if (ctl.snap_sec & 32u) ctl_sync_param(sto, inst_trk(), st - SNAP_PRM0, 1); }
            ctl.snap_stage = (uint8_t)(st + 1u);
        }
        return;
    }

    if (ctl.caps & LCP_CAP_STATE) {
        int it = inst_trk(), pb = 4;
        ctl_sync_sel(to, 0);
        for (int t = 0; t < NTRK; t++) ctl_sync_track(to, t, 0);
        for (int i = 1; i < ((ctl.caps & LCP_CAP_PATSONG) ? 5 : 4); i++) CTL_SYNC_FN[i](to, 0);
        knob_t kb[4];
        page_knobs(kb);
        ctl_kb = kb;
        for (int p = 0; p < LCP_NPARAM && pb > 0; p++)
            if (ctl_sync_param(to, it, p, 0)) pb--;
        ctl_kb = 0;
        if (ctl.dw_trk > 0) {
            int dt = ctl.dw_trk - 1;
            if (dt < NTRK && is_drum(dt)) {
                uint16_t dm[NDRUM];
                int o[2];
                if (ctl_drum_page_hash(dt, ctl.dw_pg, dm, o) != ctl.dw_h)
                    ctl_send_drum_steps(to, dt, LCP_NONE_7, ctl.dw_pg);
            } else ctl.dw_trk = 0;
        }
        if (ctl.tw_trk > 0) {
            int tt = ctl_pat_trk(LCP_NONE_7);
            const int on_steps = ctl_on_steps(tt);
            int tpg = on_steps ? (int)ui.bar : (int)ctl.tw_pg;
            if (ctl.tw_trk != (uint8_t)(tt + 1)) {
                ctl.tw_trk = (uint8_t)(tt + 1);
                tpg = on_steps ? (int)ui.bar : 0;
                ctl.tw_h ^= 0xFFFFu;
            }
            ctl_page_t o;
            if (ctl_track_page_hash(tt, tpg, &o) != ctl.tw_h)
                ctl_send_track_steps(to, tt, tpg);
        }
        if (ctl.caps & LCP_CAP_MENU) ctl_sync_menu(to);
        int pt = ctl.tw_trk > 0 ? (ctl.tw_trk - 1) : ctl_kit_trk(it);
        if (pt >= 0) {
            int ppos = -1;
            if (playing()) {
                if (pt < NSEQT && !pat_none(pt))
                    ppos = shown_pos(pt);
                else if (pt == AUX_WEAVE) {
                    int wlen = ctl_wv_len(ctl_wv());
                    ppos = (int)((seq.step_tick + (uint32_t)wlen - 1u) % (uint32_t)wlen);
                } else if (pt == AUX_MOD && !mod_none() && seq.mod_pat == mod_pat_now())
                    ppos = (int)seq.mod_pos;
            }
            uint16_t ph = ppos >= 0 ? (uint16_t)(((uint32_t)pt << 9) | (uint32_t)(ppos & 0x1FFu)) : 0xFFFFu;
            if (ph != ctl.last_ph && ctl_tx_room(to, 12u)) {
                ctl.last_ph = ph;
                uint8_t b[3] = {(uint8_t)pt, LCP_NONE_7, LCP_NONE_7};
                if (ph != 0xFFFFu) ctl_p14(b + 1, ph & 0x1FFu);
                ctl_emit(to, LCP_MSG_PLAYHEAD, b, 3u, 0);
            }
        }
    }

    if (ctl.caps & LCP_CAP_METERS) {
        for (int t = 0; t < NTRK; t++) {
            uint8_t q = ctl_pk_q(ui_peak[t]);
            if (q > ctl.mpeak[t]) ctl.mpeak[t] = q;
        }
        if (now - ctl.meter_send_t >= ctl.meter_ms && ctl_tx_room(to, 18u)) {
            ctl.meter_send_t = now;
            if (memcmp(ctl.mpeak, ctl.msent, NTRK) != 0) {
                uint8_t b[1 + NTRK];
                b[0] = ctl.meter_seq = (uint8_t)((ctl.meter_seq + 1u) & 0x7Fu);
                memcpy(ctl.msent, ctl.mpeak, NTRK);
                memcpy(b + 1, ctl.mpeak, NTRK);
                ctl_emit(to, LCP_MSG_TRACK_METERS, b, 1u + NTRK, 0);
            }
            memset(ctl.mpeak, 0, NTRK);
        }
    }

    if (ctl.caps & LCP_CAP_DRUM_HITS) {
        for (int t = 0; t < NTRK; t++) {
            uint16_t h = eng_kit_hit[t];
            if (h && ctl_tx_room(to, 12u)) {
                uint8_t b[3] = {(uint8_t)t, 0u, 0u};
                ctl_p14(b + 1, h & 0x7FFu);
                eng_kit_hit[t] = 0;
                ctl_emit(to, LCP_MSG_DRUM_HITS, b, 3u, 0);
            }
        }
    }
}
