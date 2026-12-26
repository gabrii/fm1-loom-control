/* SPDX-License-Identifier: MPL-2.0 */
/* LOOM Control Protocol (LCP v1) firmware module (controller.h).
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
#define CTL_CAPS_SUP (LCP_CAP_STATE | LCP_CAP_METERS | LCP_CAP_DRUM_HITS | LCP_CAP_AUTO_SNAP | LCP_CAP_PATSONG | LCP_CAP_MENU)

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

static struct {
    uint32_t usb_sess, usb_stall_t, meter_send_t, ext_notes[4];
    uint16_t c_trk_h[NTRK], usb_q_last, c_pat_h, c_apat_h, dw_h, tw_h, step_t, last_ph;
    uint8_t ports, caps, rev, proj_gen, seen_gen;
    uint8_t meter_ms, meter_seq, edited;
    uint8_t rx[CTL_RX_MAX], rx_n, rx_on;
    uint8_t snap_stage, snap_req, snap_sec, snap_to;
    uint8_t hello_pend, hello_req;
    uint8_t c_sel[4], c_smask[5], c_scene[5], c_trans[8], c_mute[11];
    uint8_t c_pdesc[LCP_NPARAM], c_pval[LCP_NPARAM], c_plive[LCP_NPARAM], c_pflags[LCP_NPARAM];
    uint8_t mpeak[NTRK], msent[NTRK];
    uint8_t ext_trk, dw_trk, dw_pg, tw_trk, tw_pg, flags;
    uint8_t menu_gen, opt_row, opt_i;            /* (opt_row: 1 + the menu row whose values' names go out, from opt_i) */
    uint16_t menu_id, menu_h, menu_row_h[LIST_ROWS];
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
    uint32_t q = plat_sysex_queued();
    if (q == 0u || q < (uint32_t)ctl.usb_q_last) {
        ctl.usb_stall_t = now;
        ctl.usb_q_last = (uint16_t)q;
        return 0;
    }
    ctl.usb_q_last = (uint16_t)q;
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

static void ctl_drop_port(uint32_t port)
{
    ctl.ports &= (uint8_t)~port;
    ctl.hello_pend &= (uint8_t)~port;
    ctl.snap_to &= (uint8_t)~port;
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

static int ctl_kit_trk(int pref)
{
    if (pref >= 0 && is_drum(pref))
        return pref;
    for (int t = 0; t < NTRK; t++)
        if (is_drum(t))
            return t;
    return -1;
}

static uint8_t ctl_pk_q(uint32_t pk)
{
    if (pk <= 64u)
        return 0u;
    int msb = 31 - __builtin_clz(pk);
    int l = ((msb - 6) << 4) | (int)((pk >> (msb - 4)) & 15u);
    uint32_t q = 1u + ((uint32_t)l * 113u >> 7);
    return (uint8_t)(q > 127u ? 127u : q);
}

static int ctl_tx_room(uint32_t to, uint32_t bytes)
{
    if ((to & TO_USB) && plat_sysex_room() < bytes)
        return 0;
    if ((to & TO_BLE_HOST) && CTL_BQ - (ctl_ble_w - ctl_ble_r) < (bytes + 2u) / 3u)
        return 0;
    return 1;
}

static void ctl_emit(uint32_t to, uint8_t msg, const uint8_t *body, uint32_t n, int with_rev)
{
    uint32_t k = 6u;
    rp.b[0] = 0xF0u; rp.b[1] = LCP_HDR0; rp.b[2] = LCP_HDR1; rp.b[3] = LCP_HDR2;
    rp.b[4] = LCP_VER; rp.b[5] = msg;
    if (with_rev) {
        if (with_rev > 1)
            ctl.rev = (uint8_t)((ctl.rev + 1u) & 0x7Fu);
        rp.b[k++] = ctl.rev;
    }
    for (uint32_t i = 0; i < n; i++)
        rp.b[k++] = body[i] & 0x7Fu;
    rp.b[k++] = 0xF7u;
    if ((to & TO_USB) && plat_sysex_room() >= k)
        plat_sysex_send(rp.b, k);
    if (to & TO_BLE_HOST) {
        if (ctl_ble_ok)
            ctl_ble_push(rp.b, k);
#ifdef PLAT_HOST
        else
            plat_sysex_send(rp.b, k);
#endif
    }
}

static void ctl_emit_hello_reply(uint32_t to, uint8_t req)
{
    int kt = ctl_kit_trk(inst_trk());
    uint8_t kn0 = kt >= 0 ? (uint8_t)(kit_note0(proj.trk[kt].par) & 0x7Fu) : KIT_NOTE0;
    uint8_t rep[12] = {req, LCP_VER, 0u, 43u, CTL_CAPS_SUP & 0x7Fu, CTL_CAPS_SUP >> 7,
                       NTRK, NSCENE, kn0, ctl.proj_gen, proj_slot < NPROJ ? proj_slot : LCP_NONE_7, ctl.rev};
    ctl_emit(to, LCP_MSG_HELLO_REPLY, rep, 12u, 0);
}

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
    if (s)
        while (n < max && s[n]) {
            uint8_t c = (uint8_t)s[n] & 0x7Fu;
            dst[++n] = c >= 0x20u ? c : ' ';
        }
    dst[0] = (uint8_t)n;
    return 1u + n;
}

/* ---- Always-mirrored Row 2 + FM-1 Top 4 Encoders (Row 1) ---- */
/* Map internal PAGE_NAME enum to stable LCP v1 wire page IDs
 * (P_EUC=38, Record Settings=39, Held Step=40, P_NOFX=41) */
static uint8_t ctl_wire_page(uint8_t p)
{
    return p < P_EUC ? p : p == P_EUC ? 38u : p == P_NOFX ? 41u : (uint8_t)(p - 1u);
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

static void ctl_lfo_set(int t, int nth)
{
    const uint8_t *par = proj.trk[t].par;
    int m = par[TP_LDEST], x = par[TP_LX], n = 0;
    for (int i = 0; i < NLFO_TARGET; i++)
        if (lfo_target_at(par, i, &m, &x) && n++ == nth) {
            lfo_put(t, is_midi(t) ? par[TP_LDEST] : m | (par[TP_LDEST] & LD_FREE), x);
            return;
        }
}

static void ctl_presets_text(char *dst)
{
    int st = sel_trk();
    dst[0] = 0;
    if (lst.open) {
        s_cat(dst, "-");
        return;
    }
    if (ui.page == P_ARRANGE) {
        s_num(dst, "S", (uint32_t)cur_scene() + 1u);
    } else if (ui.page == P_SONG) {
        int slot = ui.name_slot < pats.song.len ? ui.name_slot : pats.song.len;
        s_num(dst, "S", (uint32_t)slot + 1u);
    } else if (ui.page == P_STEPS || ui.page == P_BAR || ui.page == P_EUC) {
        if (is_drum(st))
            s_cat(dst, DL_SOUND_NAME[ui.dsound % DL_NSOUND]);
        else if (is_seqt(st) && !pat_none(st))
            s_num(dst, "P", (uint32_t)cur_pat(st) + 1u);
        else if (st == AUX_WEAVE)
            s_num(dst, "P", (uint32_t)(pats.scene[cur_scene()].weave % NPATT) + 1u);
    } else if (ui.page == P_MOD) {
        int l = mod_lane_now();
        if (l >= 0)
            s_cat(dst, LANE_SHAPE_NAME[lane_shape(&pats.lane[l])]);
    } else if (ui.page == P_MIX) {
        s_cat(dst, TRACK_NAME[st]);
    } else if (slot_pg(ui.page) >= 0 || is_fx(st)) {
        uint8_t mp[NTP];
        int ft, q;
        const uint8_t *sp = slot_vals(slot_pg(ui.page) >= 0 ? ui.page : fx_pg(st), mp, &ft, &q);
        s_cat(dst, EFX[sp[TP_SLOT[q][SL_EF]] % NEF].name);
    } else if ((ui.page == P_FILTER || ui.page == P_KITF) && !is_aux(st)) {
        const uint8_t *par = proj.trk[st].par;
        int fq = ftype_param(st, ui.page);
        const tp_info_t *fi = tp_info_par(fq, par);
        if (is_drum(st) && fq == TP_FTYPE)
            s_cat(dst, par[TP_FTYPE] == FT_DYNAMIC ? "on" : "off");
        else if (fi && fi->names)
            s_cat(dst, fi->names[par[fq] % (fi->hi + 1)]);
    } else if (!is_aux(st) && !is_midi(st)) {
        s_cat(dst, proj.trk[st].name);
    }
    if (!dst[0])
        s_cat(dst, "-");
}

static void ctl_param_resolve(int trk, int pid, ctl_pdesc_t *o)
{
    memset(o, 0, sizeof *o);
    o->tp = -1; o->live = -1; o->name = "-"; o->txt[0] = '-';
    if ((unsigned)trk >= NTRK || (unsigned)pid >= LCP_NPARAM)
        return;

    /* Row 1 (PIDs 0..3): FM-1 Top 4 Encoders (Master, Select, Presets, Algorithm) */
    if (pid < 4) {
        o->txt[0] = 0;
        if (pid == LCP_P_MASTER) {
            o->flags = LCP_PF_AVAIL;
            o->hi = 127u;
            o->val = proj.master[MS_LEVEL];
            o->name = "master";
            num_i(proj.master[MS_LEVEL], o->txt);
        } else if (pid == LCP_P_SELECT) {
            o->flags = LCP_PF_AVAIL | LCP_PF_REL_ONLY;
            o->name = "select";
            if (lst.open) {
                s_cat(o->txt, "list");
            } else {
                int n = group_n(page_group(ui.page)), d = grp_index(ui.page);
                pages_now(&n, &d);
                if (n < 1) n = 1;
                if (d < 0) d = 0;
                char *e = num_s((uint32_t)(d + 1), o->txt);
                *e++ = '/';
                num_s((uint32_t)n, e);
            }
        } else if (pid == LCP_P_PRESETS) {
            o->flags = LCP_PF_AVAIL | LCP_PF_REL_ONLY;
            o->name = "presets";
            ctl_presets_text(o->txt);
        } else {
            o->flags = LCP_PF_AVAIL | LCP_PF_REL_ONLY;
            o->name = "algo";
            if (mod_sel()) {
                if (ui.page == P_MOD && mod_lane_now() >= 0)
                    s_num(o->txt, "MOD L", (uint32_t)ui.mod_lane + 1u);
                else
                    s_cat(o->txt, "MOD");
            } else {
                s_cat(o->txt, TRACK_NAME[sel_trk()]);
            }
        }
        return;
    }

    /* Row 2 (PIDs 4..7): always mirror FM-1's current screen knobs (page_knobs) */
    o->mirrored = 1;
    if ((lst.open && !ui.card) || ui.ask)
        return;
    knob_t kb[4];
    page_knobs(kb);
    const knob_t *kn = &kb[pid - 4];
    if (!kn->name || kn->name[0] == '-')
        return;
    o->flags = (uint8_t)(LCP_PF_AVAIL | (kn->ctr ? LCP_PF_BIPOLAR : 0u) |
                         (kn->lst ? LCP_PF_LIST : 0u) | (kn->glb ? LCP_PF_GLOBAL : 0u));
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

static int ctl_sync_param(uint32_t to, int trk, int pid, int mode)
{
    ctl_pdesc_t d;
    uint8_t b[44];
    ctl_param_resolve(trk, pid, &d);
    uint32_t dh32 = hash_s(hash_u(2166136261u, (uint32_t)(d.flags & ~LCP_PF_LIVE) | (uint32_t)d.lo << 8 | (uint32_t)d.hi << 16), d.name);
    uint8_t dh = (uint8_t)(dh32 ^ (dh32 >> 8) ^ (dh32 >> 16));
    uint32_t vh32 = hash_s(hash_u(2166136261u, d.val), d.txt);
    uint8_t vh = (uint8_t)(vh32 ^ (vh32 >> 8) ^ (vh32 >> 16));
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
        p += ctl_put_str(p, d.name, 10u);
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
    int ui_chg = !force && cur[0] != ctl.c_sel[0];
    int inst_chg = !force && cur[1] != ctl.c_sel[1];
    int ds_chg = !force && cur[2] != ctl.c_sel[2];
    int pg_chg = !force && cur[3] != ctl.c_sel[3];
    if (ctl_diff_emit(to, LCP_MSG_TRACK_SELECTED, cur, ctl.c_sel, 4u, force)) {
        if (inst_chg)
            ctl_inv_pdesc(0, LCP_NPARAM);
        else if (ds_chg || pg_chg || ui_chg)
            ctl_inv_pdesc(4, 8);
    }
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
    uint8_t cur[5] = {(uint8_t)cur_scene(), seq.cue < NSCENE ? seq.cue : LCP_NONE_7,
                      pol, ui.scene_pg & 1u, (uint8_t)theme_ix()};
    ctl_diff_emit(to, LCP_MSG_SCENE_STATE, cur, ctl.c_scene, 5u, force);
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
    for (int g = 0; g < 3; g++) {
        int i = g * 3;
        *p++ = (uint8_t)((proj.mixm[i] % 3u) | (proj.mixm[i + 1] % 3u) << 2 |
                         (i + 2 < NTRK ? (proj.mixm[i + 2] % 3u) << 4 : 0u));
    }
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

static void ctl_sync_pats(uint32_t to, int force)
{
    uint8_t pcur[26];
    memset(pcur + 16, 0, 10u);
    for (int t = 0; t < NTRK; t++) {
        int none = pat_none(t);
        pcur[t] = none ? LCP_NONE_7 : (uint8_t)cur_pat(t);
        pcur[NTRK + t] = !none && playing() && seq.pcue[t] < NPATT ? seq.pcue[t] : LCP_NONE_7;
        for (int p = 0; p < NPATT; p++)
            if (ctl_pat_used(t, p)) {
                int bit = t * NPATT + p;
                pcur[16 + bit / 7] |= (uint8_t)(1u << (bit % 7));
            }
    }
    ctl_h16_emit(to, LCP_MSG_PATTERN_STATE, pcur, 26u, &ctl.c_pat_h, force);

    uint8_t acur[13];
    memset(acur + 8, 0, 5u);
    for (int i = 0; i < 4; i++) {
        int t = CTL_AUX4[i];
        if (t == AUX_WEAVE) {
            acur[i] = (uint8_t)(pats.scene[cur_scene()].weave % NPATT);
            acur[4 + i] = LCP_NONE_7;
        } else if (t == AUX_MOD) {
            int sm = pats.scene_mod[cur_scene()];
            acur[i] = sm ? (uint8_t)(sm - 1) : LCP_NONE_7;
            acur[4 + i] = LCP_NONE_7;
        } else {
            int none = pat_none(t);
            acur[i] = none ? LCP_NONE_7 : (uint8_t)cur_pat(t);
            acur[4 + i] = !none && playing() && seq.pcue[t] < NPATT ? seq.pcue[t] : LCP_NONE_7;
        }
        for (int p = 0; p < NPATT; p++)
            if (ctl_pat_used(t, p)) {
                int bit = i * NPATT + p;
                acur[8 + bit / 7] |= (uint8_t)(1u << (bit % 7));
            }
    }
    ctl_h16_emit(to, LCP_MSG_AUX_PATTERN_STATE, acur, 13u, &ctl.c_apat_h, force);
}

static uint8_t *ctl_p16(uint8_t *p, uint16_t m)
{
    p = ctl_p14(p, m);
    *p++ = (uint8_t)((m >> 14) & 3u);
    return p;
}

static uint16_t ctl_track_page_hash(int trk, int page, uint16_t out[3], int *out_len, int *out_pg)
{
    out[0] = out[1] = out[2] = 0;
    if (trk == AUX_WEAVE) {
        int wp_i = pats.scene[cur_scene()].weave % NPATT;
        const wvpat_t *wp = &pats.weave[wp_i];
        int slen = wp->len < 1 ? 16 : wp->len > WV_NSTEP ? WV_NSTEP : wp->len;
        page = clampi(page, 0, (slen - 1) / 16);
        int b0 = page * 16;
        uint16_t sm = 0, tm = 0;
        for (int i = 0; i < 16; i++)
            if (b0 + i < slen && wv_mask(&wp->st[b0 + i]))
                sm |= (uint16_t)(1u << i);
        for (int s0 = 0; s0 < slen; s0++) {
            const wv_step_t *st = &wp->st[s0];
            if (!wv_mask(st)) continue;
            int c = st->len ? st->len : 1;
            if (c < 2) continue;
            if (c > slen) c = slen;
            for (int k = 1; k < c; k++) {
                int j = ((s0 + k) % slen) - b0;
                if ((unsigned)j < 16u)
                    tm |= (uint16_t)(1u << j);
            }
        }
        uint16_t hm = (sel_trk() == AUX_WEAVE && steps_page(ui.page) &&
                       ui.wv_step < WV_NSTEP && ui.wv_step / 16 == page)
                      ? (uint16_t)(1u << (ui.wv_step % 16)) : 0u;
        out[0] = sm; out[1] = tm; out[2] = hm;
        if (out_len) *out_len = slen;
        if (out_pg) *out_pg = page;
        uint32_t h = hash_u(2166136261u, (uint32_t)wp_i | (uint32_t)slen << 8 | (uint32_t)page << 20 | 0x40000000u);
        h = hash_u(hash_u(hash_u(h, sm), tm), hm);
        return (uint16_t)(h ^ (h >> 16));
    }
    if (trk == AUX_MOD) {
        if (mod_none()) {
            if (out_len) *out_len = 0;
            if (out_pg) *out_pg = 0;
            return 0x5AA5u;
        }
        int pt = mod_pat_now(), l = mod_lane_now();
        int slen = clampi(md_len(&pats.mod[pt]), 1, MOD_STEPS);
        page = clampi(page, 0, (slen - 1) / 16);
        int b0 = page * 16;
        uint16_t sm = 0;
        if (l >= 0)
            for (int i = 0; i < 16; i++)
                if (b0 + i < slen && mval(l, b0 + i) != LOCK_NONE)
                    sm |= (uint16_t)(1u << i);
        uint16_t hm = (mod_sel() && ui.page == P_MOD && page == ui.bar) ? ui.held : 0u;
        out[0] = sm; out[1] = 0; out[2] = hm;
        if (out_len) *out_len = slen;
        if (out_pg) *out_pg = page;
        uint32_t h = hash_u(2166136261u, (uint32_t)pt | (uint32_t)slen << 8 | (uint32_t)page << 20 | 0x80000000u);
        h = hash_u(hash_u(hash_u(h, (uint32_t)(l + 1)), sm), hm);
        return (uint16_t)(h ^ (h >> 16));
    }
    if ((unsigned)trk >= NSEQT || pat_none(trk)) {
        if (out_len) *out_len = 0;
        if (out_pg) *out_pg = 0;
        return 0x5AA5u;
    }
    const tpat_t *tp = tpat(trk);
    int slen = clampi(shown_len(trk), 1, NSTEP), plen = clampi(tp_len(tp), 1, NSTEP);
    page = clampi(page, 0, (slen - 1) / 16);
    int b0 = page * 16;
    uint16_t sm = 0, tm = 0;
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
        if (step_empty(st)) continue;
        int c = st->len ? (step_len_q(st->len) + 3) / 4 : 1;
        if (c < 2) continue;
        if (c > plen) c = plen;
        for (int k = 1; k < c; k++) {
            int j = ((s0 + k) % plen) - b0;
            if ((unsigned)j < 16u)
                tm |= (uint16_t)(1u << j);
        }
    }
    uint16_t hm = (trk == sel_trk() && steps_page(ui.page) && page == ui.bar) ? ui.held : 0u;
    out[0] = sm; out[1] = tm; out[2] = hm;
    if (out_len) *out_len = slen;
    if (out_pg) *out_pg = page;
    uint32_t h = hash_u(2166136261u, (uint32_t)cur_pat(trk) | (uint32_t)slen << 8 | (uint32_t)page << 20);
    h = hash_u(hash_u(hash_u(h, sm), tm), hm);
    return (uint16_t)(h ^ (h >> 16));
}

static void ctl_send_track_steps(uint32_t to, int trk, int page)
{
    uint16_t m[3];
    int len = 16, pg = 0;
    uint16_t h = ctl_track_page_hash(trk, page, m, &len, &pg);
    if (!ctl_tx_room(to, 24u))
        return;
    uint8_t b[13];
    b[0] = (uint8_t)trk; b[1] = (uint8_t)pg;
    uint8_t *p = ctl_p14(b + 2, (uint32_t)len);
    for (int i = 0; i < 3; i++)
        p = ctl_p16(p, m[i]);
    ctl.tw_trk = (uint8_t)(trk + 1); ctl.tw_pg = (uint8_t)pg; ctl.tw_h = h;
    ctl_emit(to, LCP_MSG_TRACK_STEPS, b, (uint32_t)(p - b), 1);
}

static uint16_t ctl_drum_page_hash(int trk, int page, uint16_t masks[NDRUM], int *out_len, int *out_pg)
{
    if (pat_none(trk)) {
        memset(masks, 0, NDRUM * sizeof *masks);
        if (out_len) *out_len = 0;
        if (out_pg) *out_pg = 0;
        return 0xA55Au;
    }
    const tpat_t *tp = tpat(trk);
    int len = tp_len(tp);
    page = clampi(page, 0, (len - 1) / 16);
    uint32_t h = hash_u(2166136261u, (uint32_t)cur_pat(trk) | (uint32_t)len << 8 | (uint32_t)page << 20);
    memset(masks, 0, NDRUM * sizeof *masks);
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
    if (out_len) *out_len = len;
    if (out_pg) *out_pg = page;
    return (uint16_t)(h ^ (h >> 16));
}

static void ctl_send_drum_steps(uint32_t to, int trk, int sound, int page)
{
    uint16_t masks[NDRUM];
    int len = 16, pg = 0, all = (sound == LCP_NONE_7);
    uint16_t h = ctl_drum_page_hash(trk, page, masks, &len, &pg);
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
    ctl.rev = (uint8_t)((ctl.rev + 1u) & 0x7Fu);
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
    if (t == AUX_MOD && mod_sel() && ui.page != P_MOD) {
        ui.mod_from = ui.page;
        ui.page = P_MOD;
        ui.touched = -1;
    } else if (t == sel_trk() && !mod_sel() && !steps_page(ui.page)) {
        ui.page = P_STEPS;
        ui.touched = -1;
    }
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
    if (t == AUX_WEAVE) {
        if (p == LCP_NONE_7)
            return LCP_ERR_RANGE;
        if (!pasted)
            undo_arr();
        pats.scene[cur_scene()].weave = (uint8_t)p;
        seq.wv_ppat = (uint8_t)p;
        ui.bar = 0;
        mark_dirty();
        return LCP_ERR_OK;
    }
    if (t == AUX_MOD) {
        if (!pasted)
            undo_arr();
        pats.scene_mod[cur_scene()] = p == LCP_NONE_7 ? 0u : (uint8_t)(p + 1);
        if (p != LCP_NONE_7)
            ui.mod_pat = (uint8_t)p;
        ui.mod_lane = 0;
        ui.bar = 0;
        seq.mod_edit = 1;
        mark_dirty();
        return LCP_ERR_OK;
    }
    if (p == LCP_NONE_7) {
        if (!pat_none(t)) {
            undo_arr();
            pats.scene[cur_scene()].pat[t] = PAT_NONE;
            seq.pcue[t] = 0xFF;
            ui.bar = 0;
            mark_dirty();
        }
    } else if (pat_none(t)) {
        if (!pasted)
            undo_arr();
        pats.scene[cur_scene()].pat[t] = (uint8_t)p;
        seq.pcue[t] = 0xFF;
        if (p != cur_pat(t))
            seq_cue_pattern(&seq, t, p);
        ui.bar = 0;
        mark_dirty();
    } else {
        pattern_pick(t, p);
    }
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
        pats.weave[pats.scene[cur_scene()].weave % NPATT].len = (uint8_t)n;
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
static uint8_t ctl_menu_type(int i)
{
    const int k = lst.row[i].kind, id = lst.row[i].id;
    uint8_t t = k == LK_NOTE ? LCP_MR_NOTE : k == LK_HEAD ? LCP_MR_HEAD : k == LK_MENU ? LCP_MR_MENU
              : k == LK_KNOB || (k == LK_PICK && pick_sets(id)) ? LCP_MR_VALUE : k == LK_PICK ? LCP_MR_CHOICE : LCP_MR_ACTION;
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
    uint32_t h = 2166136261u;
    while (n--) h = hash_u(h, *b++);
    h ^= h >> 16;
    return (uint16_t)(h ? h : 1u);
}
/* The names a row's value is one of (none: an amount, or too many): from the tables its own text comes from */
#define CTL_MAX_OPTS 40
#define CTL_MULTI_AT 11                          /* EG_MULTI's place in EG_ORDER */
typedef struct { const char *const *nm; uint8_t n, id; } ctl_opts_t;   /* (nm 0: ctl_opt_name writes them by id) */
static void ctl_opt_name(const ctl_opts_t *o, int i, char *t)
{
    t[0] = 0;
    if (o->nm) {
        for (int j = 0; j < 23 && o->nm[i][j]; j++)
            t[j] = o->nm[i][j], t[j + 1] = 0;
        return;
    }
    for (uint32_t j = 0; j < sizeof BIT_SET / sizeof BIT_SET[0]; j++)
        if (BIT_SET[j].id == o->id) {
            bpe_cat(t, i ? BIT_SET[j].on_s : BIT_SET[j].off_s);
            return;
        }
    switch (o->id) {
    case A_THEME:    s_cat(t, THEMES[i].name); break;
    case A_ENGINE:   s_cat(t, EG_NAME[EG_ORDER[i + (!LOOM_CARD && i >= CTL_MULTI_AT)]]); break;   /* (multi: the card's) */
    case A_METER:    s_cat(t, METER_NAME[i]); break;
    case A_SCENE_AT: bpe_cat(t, i == 3 ? S_T1_END : scene_at_name(SCENE_AT[i])); break;
    case A_PUMP_BY:  { char by[8]; s_cat(t, pump_by_text(i, by)); break; }
    case A_KSWTO:    bpe_cat(t, i ? S_OSC_1_WIDTH : S_OSC_2_PITCH); break;
    case A_USB_HOST: bpe_cat(t, i ? S_HOST : S_STANDARD); break;
    case A_SAVE_TO:  proj_slot_text(i, t); break;
    case A_KIT:      kit_label(i, t); break;
    case A_SAVE_KIT: kit_label(NFKITS + i, t); break;
    default: break;
    }
}
static int ctl_opts(int r, ctl_opts_t *o)        /* row r's: the one it has now, -1 none to pick from */
{
    static const char *const OFF_ON[2] = {"off", "on"};
    static const char *const LEAD[3] = {"2 bars", "4 bars", "8 bars"};
    static const struct { uint8_t id, n; const char *const *nm; } TAB[] = {
        {A_FOLLOW, NBM, FOLLOW_NAME}, {A_MOD_KIND, NLS, LANE_SHAPE_NAME}, {A_USB_AUDIO, 3, USBA_NAME},
        {A_AUDITION, 3, AUDITION_TEXT}, {A_RISE, NENDING, END_NAME}, {A_TAIL, NTAIL, TAIL_NAME},
        {A_CLEAR, 3, CLEAR_WHAT}, {A_LOOP_LEAD, 3, LEAD}, {A_MIDI_OUT, 2, OFF_ON}, {A_PUMP_ACC, 2, OFF_ON},
        {A_BT_MIDI, 2, OFF_ON}, {A_BT_AUDIO, 2, OFF_ON}, {A_KIT_FILTER, 2, OFF_ON}, {A_LARGE_TYPE, 2, OFF_ON},
        {A_ME_LOOP1, 2, OFF_ON}, {A_ME_LOOP2, 2, OFF_ON},
        {A_THEME, NTHEMES, 0}, {A_ENGINE, NENGINE - !LOOM_CARD, 0}, {A_METER, NMETER, 0}, {A_SCENE_AT, 4, 0}, {A_PUMP_BY, NPB, 0},
        {A_KSWTO, 2, 0}, {A_USB_HOST, 2, 0}, {A_SAVE_TO, NPROJ, 0}, {A_KIT, NKITS, 0}, {A_SAVE_KIT, NUSER_KITS, 0},
    };
    const int k = lst.row[r].kind, id = lst.row[r].id, trk = sel_trk();
    const char *v = lst.row[r].val;
    char t[24];
    o->nm = 0; o->n = 0; o->id = (uint8_t)id;
    if (lst.row[r].off || (k != LK_KNOB && k != LK_PICK))
        return -1;
    if (k == LK_KNOB) {                          /* a page's knob: the names it is drawn from */
        const int pg = id >> 2, j = id & 3;
        const uint8_t keep = ui.page;
        knob_t kb[4];
        ui.page = (uint8_t)pg;
        kn_of = &kb[j];
        kn_names = 0;
        page_knobs(kb);
        kn_of = 0;
        const int p = kn_names || is_aux(trk) ? -1 : tp_page_param(pg, j, trk);
        ui.page = keep;
        o->nm = kn_names;
        o->n = kn_names ? kn_n : 0;
        if (pg == P_SETUP && j == 3)
            o->id = A_THEME, o->n = NTHEMES;
        else if (p >= 0) {
            const tp_info_t *in = tp_info_par(p, proj.trk[trk].par);
            if (in->kind == PK_NAMES && !in->lo)
                o->nm = in->names, o->n = (uint8_t)(in->hi + 1u);
        }
        if (!o->n && kb[j].lst && kb[j].max == 1)    /* (one of two: off and on, if its text says so) */
            o->nm = OFF_ON, o->n = 2;
    } else {
        for (uint32_t i = 0; i < sizeof TAB / sizeof TAB[0]; i++)
            if (TAB[i].id == id)
                o->nm = TAB[i].nm, o->n = TAB[i].n;
        for (uint32_t i = 0; i < sizeof BIT_SET / sizeof BIT_SET[0]; i++)
            if (BIT_SET[i].id == id)
                o->n = 2;
        if (id == A_CUT && ui.name_slot < pats.song.len)   /* (a riser's lengths, or a cut's: never off) */
            o->nm = (pats.song.slot[ui.name_slot].rise ? RISE_NAME : CUT_NAME) + 1, o->n = 3;
        if (id == A_PLAYMODE && is_drum(trk))
            o->nm = PM_NAME, o->n = NPM;
        else if (id == A_FTYPE) {
            const int q = is_drum(trk) ? TP_DRUM(ui.dsound % DL_NSOUND, DP_FTYPE) : ftype_param(trk, ui.page);
            const tp_info_t *in = tp_info_par(q, proj.trk[trk].par);
            o->nm = in->names; o->n = (uint8_t)(in->hi + 1u);
        }
    }
    if (o->n < 2 || o->n > CTL_MAX_OPTS)
        return -1;
    for (int i = 0; i < o->n; i++) {             /* (its text is none of them: turned by steps, as before) */
        ctl_opt_name(o, i, t);
        if (s_eq(t, v))
            return i;
    }
    return -1;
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
        title = cfb.dir[0] ? fb_dir_name() : cfb.sfz ? "Instruments" : "Samples";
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
        char nb[BPE_STR_MAX + 1];
        b[0] = ctl.menu_gen; b[1] = (uint8_t)i;
#if LOOM_CARD
        if (cfb.on) {
            const int r = first + i, dir = (cfb.up && r == 0) || cfb.fold[r];
            b[2] = dir ? LCP_MR_MENU : LCP_MR_ACTION;
            p = b + 3 + ctl_put_str(b + 3, cfb.name[i], 40u);
            p += ctl_put_str(p, !dir && fb_in_use(r) ? "in use" : "", 27u);
        } else
#endif
        {
            b[2] = ctl_menu_type(i);
            p = b + 3 + ctl_put_str(b + 3, row_name(i, nb), 40u);
            p += ctl_put_str(p, lst.row[i].val, 27u);
        }
        h = ctl_h16(b, (uint32_t)(p - b));
        if (h == ctl.menu_row_h[i]) continue;
        if (!ctl_tx_room(to, 80u)) return;
        ctl.menu_row_h[i] = h;
        if (!(fl & LCP_MF_FILES)) {
            ctl_opts_t o;
            if (ctl_opts(i, &o) >= 0)
                b[2] |= LCP_MR_LIST;
        }
        ctl_emit(to, LCP_MSG_MENU_ROW, b, (uint32_t)(p - b), 0);
        sent++;
    }
    if (ctl.opt_row && !sent && ctl_tx_room(to, 64u)) {   /* a row's values, as many names as fit at a time (BLE's queue: 96 B) */
        ctl_opts_t o;
        char t[24];
        const int r = ctl.opt_row - 1, cur = r < n && !(fl & LCP_MF_FILES) ? ctl_opts(r, &o) : -1;
        if (cur < 0) {
            ctl.opt_row = 0;
            return;
        }
        b[0] = ctl.menu_gen; b[1] = (uint8_t)r; b[2] = o.n; b[3] = (uint8_t)cur; b[4] = ctl.opt_i; b[5] = 0;
        p = b + 6;
        while (ctl.opt_i < o.n && p + sizeof t <= b + 56) {
            ctl_opt_name(&o, ctl.opt_i++, t);
            p += ctl_put_str(p, t, sizeof t - 1u);
            b[5]++;
        }
        ctl_emit(to, LCP_MSG_MENU_OPTS, b, (uint32_t)(p - b), 0);
        if (ctl.opt_i >= o.n)
            ctl.opt_row = 0;
    }
}
/* the value turned to its i-th: as by hand, a step at a time (some skip a value, some take two clicks for one) */
static int ctl_menu_pick(int r, int i)
{
    ctl_opts_t o;
    int cur = ctl_opts(r, &o);
    const uint8_t id = lst.row[r].id;
    if (cur < 0 || i >= o.n)
        return LCP_ERR_RANGE;
    for (int left = 4 * o.n; cur >= 0 && cur != i && left; left--) {
        for (int k = 0; k < 4; k++)
            ui.enc_t[EN_K1 + k] = plat_ms() - 1000u;
        list_change(i > cur ? 1 : -1);
        list_build();
        if (r >= lst.n || lst.row[r].id != id)
            break;
        cur = ctl_opts(r, &o);
    }
    return cur == i ? LCP_ERR_OK : LCP_ERR_RANGE;
}
static int ctl_menu_do(uint8_t gen, int r, int d, int opt)
{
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
    if (!d && opt == 0x7F) {
        ctl_opts_t o;
        if (ctl_opts(r, &o) < 0) return LCP_ERR_RANGE;
        ctl.opt_row = (uint8_t)(r + 1);
        ctl.opt_i = 0;
        return LCP_ERR_OK;
    }
    lst.sel = (uint8_t)r;
    list_scroll(0);
    list_mark();
    if (!d && opt >= 0)
        return ctl_menu_pick(r, opt);
    if (!d)
        list_sel();
    else {
        for (int i = 0; i < 4; i++)
            ui.enc_t[EN_K1 + i] = plat_ms() - 1000u;   /* (as PARAM_DELTA: no acceleration of its own) */
        list_change(d);
    }
    return LCP_ERR_OK;
}

/* Minimum argument count per command (0xFF = unsupported) */
static const uint8_t CTL_MIN_NA[0x20] = {
    0xFF, 0, 0, 1, 2, 0xFF, 0xFF, 3, 4, 1, 1, 1, 1, 1, 0, 2, 4, 2, 0xFF, 0, 3, 4, 1, 2, 1, 3, 2, 4, 2, 7, 3, 3
};

__attribute__((noinline)) static void ctl_rx(const uint8_t *p, uint32_t n, uint32_t src)
{
    if (n < 6u || p[0] != LCP_HDR0 || p[1] != LCP_HDR1 || p[2] != LCP_HDR2)
        return;
    uint8_t ver = p[3], cmd = p[4], req = p[5], rc = LCP_ERR_OK;
    const uint8_t *a = p + 6;
    uint32_t na = n - 6u;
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
        memset(ctl.msent, 0, sizeof ctl.msent);
        /* Defer HELLO_REPLY if sx_out_q is still draining stale packets after a force-close */
        if (ctl_tx_room(src, 20u)) {
            ctl.hello_pend &= (uint8_t)~src;
            ctl_emit_hello_reply(src, req);
        } else {
            ctl.hello_pend |= (uint8_t)src;
            ctl.hello_req = req;
        }
        if (caps & LCP_CAP_AUTO_SNAP)
            ctl_snap_start(req, 0x7Fu, src);
        return;
    }
    case LCP_CMD_BYE:
        ctl_drop_port(src);
        break;
    case LCP_CMD_GET_STATE:
        ctl.ports |= (uint8_t)src;
        ctl_send_ack(src, req, cmd, LCP_ERR_OK);
        ctl_snap_start(req, na >= 1u ? a[0] : 0x7Fu, src);
        return;
    case LCP_CMD_SELECT_TRACK:
        if (a[0] >= NALLTRK && a[0] != AUX_MOD) rc = LCP_ERR_RANGE;
        else {
            if (a[0] != ctl.ext_trk) ctl_clear_ext_notes(0);
            track_select(a[0]);
            if (a[0] == AUX_MOD) {
                if (ui.page != P_MOD) { ui.mod_from = ui.page; ui.page = P_MOD; ui.touched = -1; }
            } else if (a[0] == AUX_PUNCH) {
                if (ui.page != P_THROWS && !(steps_page(ui.page) && ctl.tw_trk > 0)) {
                    ui.page = P_THROWS;
                    ui.touched = -1;
                }
            } else if (a[0] == AUX_BRAIN || a[0] == AUX_WEAVE) {
                int ok = ui.page == P_ENGINE ||
                         (a[0] == AUX_BRAIN && (ui.page == P_PLAY || ui.page == P_SUB)) ||
                         (steps_page(ui.page) && ctl.tw_trk > 0);
                if (!ok) { ui.page = P_ENGINE; ui.touched = -1; }
            }
            eng_midi_trk = (proj.rsv[3] & OTHER_CH_OFF) ? 0xFFu : (uint8_t)inst_trk();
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
        if (t < 0 || pid >= LCP_NPARAM) { rc = LCP_ERR_RANGE; break; }
        ctl_param_resolve(t, pid, &d);
        if (!(d.flags & LCP_PF_AVAIL)) { rc = LCP_ERR_UNSUP; break; }
        int dv = (int)(int8_t)(a[2] << 1) >> 1, k4 = pid & 3;
        if (pid == LCP_P_MASTER) {
            int nv = is_set ? (int)ctl_u14(a + 2) : (int)proj.master[MS_LEVEL] + dv;
            master_to(MS_LEVEL, clampi(nv, 0, 127));
        } else if (pid < 4) {
            if (is_set) { rc = LCP_ERR_UNSUP; break; }
            if (dv) {
                static const uint8_t ENC_ROLE[3] = {EN_SELECT, EN_PRESET, EN_ALGO};
                ui_enc(ENC_ROLE[pid - 1], dv > 0 ? 1 : -1);
                eng_midi_trk = (proj.rsv[3] & OTHER_CH_OFF) ? 0xFFu : (uint8_t)inst_trk();
                ctl_sync_sel(ctl.ports | src, 0);
            }
        } else if (d.mirrored) {
            if (is_set) {
                int tp = tp_page_param(ui.page, k4, t);
                if (tp < 0) { rc = LCP_ERR_UNSUP; break; }
                if (tp == TP_LX && lfo_aims(proj.trk[t].par))
                    ctl_lfo_set(t, (int)ctl_u14(a + 2));
                else if (tp == TP_LDEST && lfo_aims(proj.trk[t].par))
                    lfo_put(t, is_midi(t) ? (ctl_u14(a + 2) != 0)
                                          : ((proj.trk[t].par[TP_LDEST] & 3) | (ctl_u14(a + 2) ? LD_FREE : 0)),
                            proj.trk[t].par[TP_LX]);
                else
                    set_tp(t, tp, (int)ctl_u14(a + 2));
            } else if (dv) {
                ui.enc_t[EN_K1 + k4] = plat_ms() - 1000u;
                knob_do(k4, dv);
            }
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
                if (ui.rec_armed) { ui.rec_armed = 0; if (count_in()) ctl_rec_start_play(); }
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
        ctl.rev = (uint8_t)((ctl.rev + 1u) & 0x7Fu);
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
        if (a[0] > 18u) rc = LCP_ERR_FORMAT;
        else if (a[0] == 1u || a[0] == 2u) {
            int d = a[0] == 1u ? 1 : -1;
            if (lst.open) list_move(d); else page_turn(d);
        } else if (a[0] == 7u) {
            if (mod_sel()) {
                if (ui.page != P_MOD) { ui.mod_from = ui.page; ui.page = P_MOD; ui.touched = -1; }
            } else if (ui.page != P_STEPS) {
                button_up(B_SEQ);
            }
            ui.freeplay = 0;
        } else if (a[0] == 8u || a[0] == 9u) {
            ctl.flags = (uint8_t)((ctl.flags & ~CTL_F_REC_HOLD) | (a[0] == 8u ? CTL_F_REC_HOLD : 0u));
        } else if (a[0] == 10u || a[0] == 11u) {
            if (!step_held()) rc = LCP_ERR_STATE;
            else {
                step_move(a[0] == 11u ? 1 : -1);
                ctl_send_ack(src, req, cmd, LCP_ERR_OK);
                ctl_send_track_steps(ctl.ports | src, sel_trk(), ui.bar);
                return;
            }
        } else if (a[0] == 12u || a[0] == 13u) {
            if (mod_sel() || is_aux(sel_trk())) rc = LCP_ERR_UNSUP;
            else {
                int t = sel_trk(), ne = eg_step(proj.trk[t].par[TP_ENGINE], a[0] == 12u ? 1 : -1);
                if (ne != proj.trk[t].par[TP_ENGINE]) {
                    ui.pick_engine = (uint8_t)ne;
                    action_run(A_ENGINE);
                    if (grp_index(ui.page) < 0)
                        ui.page = (uint8_t)grp_page(page_group(ui.page), 0);
                    ctl.edited &= (uint8_t)~(1u << t);
                    ctl_inv_pdesc(0, LCP_NPARAM);
                }
            }
        } else if (a[0] == 14u) {
            ui.ask = 0; lst.open = 0; ui.held = 0; ui.trickpg = 0; ui.lockpg = 0; ui.chordmode = 0;
            ui.page = ui.pg_last[G_GLO] = P_MIX;
            ui.touched = -1;
        } else if (a[0] == 15u) {
            ui.ask = 0; lst.open = 0; ui.held = 0; ui.trickpg = 0; ui.lockpg = 0; ui.chordmode = 0;
            if (mod_sel() || is_fx(sel_trk()))
                track_select(ui.last_inst);
            if (!is_aux(sel_trk())) {
                ui.page = ui.pg_last[G_FX] = P_SENDS;
                ui.touched = -1;
            } else {
                button_up(B_FX);
            }
        } else if (a[0] == 16u) {
            button_up(B_ENV);
        } else if (a[0] == 17u) {
            button_up(B_LFO);
        } else if (a[0] == 18u) {
            if (!undo.valid || undo.redo) rc = LCP_ERR_EMPTY;
            do_undo(0);                          /* (nothing left: it says so) */
        } else {
            static const uint8_t NAV_BTN[7] = {B_SEL, 0, 0, B_HOME, B_GLO, B_ARP, B_EDIT};
            button_up(NAV_BTN[a[0]]);
        }
        break;
    case LCP_CMD_TRACK_STEPS_GET: {
        if (a[1] == 0x7Eu) {
            ctl.tw_trk = 0;
            if (ctl.flags & CTL_F_STEP_HLD) ctl_end_step_hold();
            break;
        }
        int t = ctl_pat_trk(a[0]);
        if (t < 0 || (a[1] >= NSTEP / 16 && a[1] != LCP_NONE_7)) { rc = LCP_ERR_RANGE; break; }
        int slen = 0;
        if (t == AUX_WEAVE) {
            int wlen = pats.weave[pats.scene[cur_scene()].weave % NPATT].len;
            slen = wlen < 1 ? 16 : wlen > WV_NSTEP ? WV_NSTEP : wlen;
        } else if (t == AUX_MOD) {
            slen = mod_none() ? 0 : clampi(md_len(&pats.mod[mod_pat_now()]), 1, MOD_STEPS);
        } else if (!pat_none(t)) {
            slen = clampi(shown_len(t), 1, NSTEP);
        }
        int pg = a[1] == LCP_NONE_7 ? (int)ui.bar : (int)a[1];
        pg = slen > 0 ? clampi(pg, 0, (slen - 1) / 16) : 0;
        int on_t = (t == AUX_MOD) ? (mod_sel() && ui.page == P_MOD) : (t == sel_trk() && steps_page(ui.page));
        if (on_t && a[1] != LCP_NONE_7)
            ui.bar = (uint8_t)pg;
        ctl_send_ack(src, req, cmd, LCP_ERR_OK);
        ctl_send_track_steps(src, t, pg);
        return;
    }
    case LCP_CMD_STEP_PAD: {
        int t = ctl_pat_trk(a[0]), w = a[2], down = a[3];
        if (t < 0 || w >= 16 || down > 1 || (a[1] >= NSTEP / 16 && a[1] != LCP_NONE_7)) { rc = LCP_ERR_RANGE; break; }
        if (t == AUX_WEAVE) {
            wvpat_t *wp = &pats.weave[pats.scene[cur_scene()].weave % NPATT];
            int slen = wp->len < 1 ? 16 : wp->len > WV_NSTEP ? WV_NSTEP : wp->len;
            if (sel_trk() != AUX_WEAVE || mod_sel()) track_select(AUX_WEAVE);
            if (!steps_page(ui.page)) { ui.page = P_STEPS; ui.touched = -1; }
            int pg = down && a[1] != LCP_NONE_7 ? (int)a[1] : (int)ui.bar;
            pg = clampi(pg, 0, (slen - 1) / 16);
            int s = pg * 16 + w;
            if (down) {
                ui.bar = (uint8_t)pg;
                if (s >= slen) { rc = LCP_ERR_RANGE; break; }
                ui.touched = -1;
                if (ui.wv_step >= WV_NSTEP) {
                    ui.wv_step = (uint8_t)s;
                    ui.held_used = 0;
                    ctl.step_t = (uint16_t)plat_ms();
                    ctl.flags |= CTL_F_STEP_HLD;
                } else {
                    int l = s - ui.wv_step + 1;
                    if (l > 0) {
                        undo_arr();
                        wp->st[ui.wv_step].len = (uint8_t)(l > WV_NSTEP ? WV_NSTEP : l);
                        ui.held_used = 1;
                        mark_dirty();
                    }
                }
            } else if (s == ui.wv_step) {
                if (!ui.held_used && (uint16_t)(plat_ms() - ctl.step_t) < STEP_TAP_MS) {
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
            ctl_send_ack(src, req, cmd, LCP_ERR_OK);
            ctl_send_track_steps(ctl.ports | src, AUX_WEAVE, pg);
            return;
        }
        if (t == AUX_MOD) {
            if (mod_none()) { rc = LCP_ERR_STATE; break; }
            if (!mod_sel()) track_select(AUX_MOD);
            if (ui.page != P_MOD) { ui.mod_from = ui.page; ui.page = P_MOD; ui.touched = -1; }
            int slen = clampi(md_len(&pats.mod[mod_pat_now()]), 1, MOD_STEPS);
            int pg = down && a[1] != LCP_NONE_7 ? (int)a[1] : (int)ui.bar;
            pg = clampi(pg, 0, (slen - 1) / 16);
            if (down) {
                ui.bar = (uint8_t)pg;
                if (pg * 16 + w >= slen) { rc = LCP_ERR_RANGE; break; }
                ui.touched = -1;
                if (!ui.held) {
                    ui.held_first = (uint8_t)w;
                    ui.held_used = ui.held_multi = 0;
                    ctl.step_t = (uint16_t)plat_ms();
                } else {
                    ui.held_multi = 1;
                }
                ui.held |= (uint16_t)(1u << w);
                ctl.flags |= CTL_F_STEP_HLD;
            } else if (ui.held >> w & 1u) {
                if (!ui.held_used && !ui.held_multi && (uint16_t)(plat_ms() - ctl.step_t) < STEP_TAP_MS)
                    mod_step_tap(w);
                ui.held &= (uint16_t)~(1u << w);
                if (!ui.held) ctl_end_step_hold();
                else held_first_fix();
                ui.touched = -1;
            }
            ctl_send_ack(src, req, cmd, LCP_ERR_OK);
            ctl_send_track_steps(ctl.ports | src, AUX_MOD, pg);
            return;
        }
        if (pat_none(t)) { rc = LCP_ERR_STATE; break; }
        if (t != sel_trk() || mod_sel()) track_select(t);
        if (!steps_page(ui.page)) { ui.page = P_STEPS; ui.touched = -1; }
        ui.freeplay = 0;
        int slen = shown_len(t), pg = down && a[1] != LCP_NONE_7 ? (int)a[1] : (int)ui.bar;
        pg = clampi(pg, 0, (slen > 0 ? slen - 1 : 0) / 16);
        if (down) {
            ui.bar = (uint8_t)pg;
            if (pg * 16 + w >= slen) { rc = LCP_ERR_RANGE; break; }
            if (ui.held && smv.keys) break;
            ui.touched = -1;
            smv.keys = 0;
            if (ui.held) {
                ui.len_key = (uint8_t)(!(ui.held & (ui.held - 1u)) && !ui.len_key && w > ui.held_first ? w + 1 : 0);
                if (ui.len_key) ui.held_used = 0;
                ui.held_multi = 1;
            } else {
                ui.held_first = (uint8_t)w;
                ui.held_used = ui.held_multi = ui.held_pg = ui.len_key = 0;
                ctl.step_t = (uint16_t)plat_ms();
            }
            ui.held |= (uint16_t)(1u << w);
            ctl.flags |= CTL_F_STEP_HLD;
        } else if (smv.keys >> w & 1u) {
            smv.keys &= (uint16_t)~(1u << w);
            if (!smv.keys) { ctl_end_step_hold(); ui.touched = -1; }
        } else if (ui.held >> w & 1u) {
            if (ui.len_key && (ui.held >> (ui.len_key - 1) & 1u) && (w == ui.len_key - 1 || w == ui.held_first)) {
                if (!ui.held_used)
                    step_length_to(ui.len_key - 1);
                ui.held_used = 1;
                ui.len_key = 0;
            }
            if (!ui.held_used && !ui.held_multi && (uint16_t)(plat_ms() - ctl.step_t) < STEP_TAP_MS)
                step_toggle(w);
            ui.held &= (uint16_t)~(1u << w);
            if (!ui.held) ctl_end_step_hold();
            else held_first_fix();
            ui.touched = -1;
        }
        ctl_send_ack(src, req, cmd, LCP_ERR_OK);
        ctl_send_track_steps(ctl.ports | src, t, pg);
        return;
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
        rc = (uint8_t)ctl_menu_do(a[0], a[1], (int)(int8_t)(a[2] << 1) >> 1, na >= 4u ? a[3] : -1);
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
                ctl_emit_hello_reply(HP[i], ctl.hello_req);
                ctl.hello_pend &= (uint8_t)~HP[i];
            }
        if (ctl.hello_pend)
            return;
    }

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
        for (int p = 0; p < LCP_NPARAM && pb > 0; p++)
            if (ctl_sync_param(to, it, p, 0)) pb--;
        if (ctl.dw_trk > 0) {
            int dt = ctl.dw_trk - 1;
            if (dt < NTRK && is_drum(dt)) {
                uint16_t dm[NDRUM];
                if (ctl_drum_page_hash(dt, ctl.dw_pg, dm, 0, 0) != ctl.dw_h)
                    ctl_send_drum_steps(to, dt, LCP_NONE_7, ctl.dw_pg);
            } else ctl.dw_trk = 0;
        }
        if (ctl.tw_trk > 0) {
            int tt = ctl_pat_trk(LCP_NONE_7);
            int on_steps = (tt == AUX_MOD) ? (mod_sel() && ui.page == P_MOD)
                                           : (tt == sel_trk() && !mod_sel() && steps_page(ui.page));
            int tpg = on_steps ? (int)ui.bar : (int)ctl.tw_pg;
            if (ctl.tw_trk != (uint8_t)(tt + 1)) {
                ctl.tw_trk = (uint8_t)(tt + 1);
                tpg = on_steps ? (int)ui.bar : 0;
                ctl.tw_h ^= 0xFFFFu;
            }
            uint16_t tm[3];
            if (ctl_track_page_hash(tt, tpg, tm, 0, 0) != ctl.tw_h)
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
                    int wlen = pats.weave[pats.scene[cur_scene()].weave % NPATT].len;
                    wlen = wlen < 1 ? 16 : wlen > WV_NSTEP ? WV_NSTEP : wlen;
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
