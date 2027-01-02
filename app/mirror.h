/* SPDX-License-Identifier: MPL-2.0 */
/* The screen mirror: what a companion app needs to draw this screen itself.
 *
 * No pixels and no draw calls go out. The app has these same pages compiled in (clients/mirror), so it only lacks the
 * values they read: it asks for the ones the page it shows reads (controller.h LCP_CMD_WATCH), a chunk of at most
 * MIR_CH bytes each, and gets each one now and again whenever it changes (LCP_MSG_CHUNK). What a page reads the app
 * finds out by itself, as it draws: nothing here knows about pages.
 *
 * The chunks, by number: the live values below (MIR_RUNS, in order, each split every MIR_CH bytes), the lanes' heads,
 * then the whole project (proj) and the patterns (pats). A run holds no pointer and nothing whose place in it depends
 * on one, so its bytes mean the same in the app's build (64-bit) as here. A value that changes all the time has a run
 * of its own: watched only where it is shown. Changing any of this changes MIR_ID: the app then asks for the firmware
 * (or the app) that goes with it */
#pragma once

#define MIR_CH 28u                                   /* a chunk's bytes, at most */
#define MIR_PACKED 39u                               /* a chunk in a message, at most (controller.h LCP_MSG_CHUNK) */
#define MIR_MSG 89u                                  /* a message's payload, at most: 96 bytes in all, Bluetooth's queue */

/* What lasts one frame, the loudest since the last pass (ctl_mirror): the effects' levels, a muted track's steps */
static struct { uint16_t peak[NALLTRK - NTRK]; uint8_t ghost[NTRK]; } mir_loud, mir_new;

#ifdef MIR_CORE                                      /* (the app's build: into what the pages take these from) */
#define MIR_PEAK (eng_peak + NTRK)
#define MIR_GHOST eng_ghost
#define MIR_LOAD status_load
#define MIR_THEME &mir_th
#else
#define MIR_THEME 0                                  /* (ui.th, wherever it is: mir_at) */
#define MIR_LOAD (LOOM_DEBUGPG ? (void *)status_load : (void *)&mir_lv)   /* (no Debug page, no such values: any place will do) */
#define MIR_PEAK mir_loud.peak
#define MIR_GHOST mir_loud.ghost
static const char mir_ver[12] = APP_VERSION;        /* (cut: what Setup shows) */
#endif

/* R(name, where, bytes) */
#if LOOM_CARD                                        /* (the SD card edition's: the card's files, the multisamples) */
#define MIR_CARD_RUNS(R) \
    R(CFB, &cfb, sizeof cfb) \
    R(CPICK, &cpick, sizeof cpick) \
    R(MSN, ms_name, sizeof ms_name) \
    R(MSR, ms_nrec, sizeof ms_nrec) \
    R(CARD, &mir_lv.card, sizeof mir_lv.card) \
    R(NCUT, (void *)synth_notes_cut, sizeof synth_notes_cut) \
    R(BUDG, (void *)&synth_card_budget, 4)
#define MIR_CARD MC_CARD
#define MIR_CARD_GATHERS(G) \
    G(REGS, &synth_ms[0].inst, sizeof(ms_reg_t), 6, 4, MS_NREG)   /* a region's instrument, keys, root */
#else
#define MIR_CARD MC_SLOT
#define MIR_CARD_RUNS(R)
#define MIR_CARD_GATHERS(G)
#endif
#define MIR_RUNS(R) \
    R(UI, &ui.page, 28)                               /* (then the ink: each side its own, ink_follow) */ \
    R(LST, &lst.open, 7)                             /* (up to the rows, which each side makes) */ \
    R(SEQ, (void *)&seq.playing, 26) \
    R(SEL, &proj_slot, 1) \
    R(SYS, &mir_lv.sys, sizeof mir_lv.sys) \
    R(PAT, (void *)seq.ppat, 28) \
    R(BTN, &ui.btn, 8) \
    R(UI2, &ui.wv_step, __builtin_offsetof(__typeof__(ui), mdr) - __builtin_offsetof(__typeof__(ui), wv_step)) \
    R(UI3, &ui.solo_lat, 10) \
    R(UI4, &ui.msg_until, 12) \
    R(REM, ui.rem, sizeof ui.rem + sizeof ui.chord) \
    R(MSG, ui.msg, sizeof ui.msg) \
    R(ASK, ui.ask_q, sizeof ui.ask_q) \
    R(KM, ui.kmode, sizeof ui.kmode + sizeof ui.knote) \
    R(KEYT, ui.key_t, sizeof ui.key_t)               /* (a step's length by a tap: step_length_pending) */ \
    R(BPM, &seq.bpm, 8)                               /* (and a clock's from outside) */ \
    R(VER, (void *)mir_ver, sizeof mir_ver) \
    R(TICK, &seq.step_tick, 4) \
    R(BAR, &seq.bar16, 3) \
    R(CUEL, &seq.bar_six, 8)                          /* (how far into the bar, track 1's span: when a cued scene comes) */ \
    R(MODP, &seq.mod_pat, 2) \
    R(MODN, &seq.mod_n, 2) \
    R(MODT, seq.mod_lane, 24) \
    R(CL, (void *)&seq.cl_on, 2) \
    R(VOICE, (void *)&eng_voices, 1) \
    R(VMAX, (void *)&eng_voices_max, 1) \
    R(TRIPS, (void *)&eng_guard_count, 4) \
    R(BRAIN, (void *)&seq.brain_chord, 4) \
    R(STEP, (void *)eng_step, NSEQT) \
    R(PEAK, MIR_PEAK, (NALLTRK - NTRK) * 2) \
    R(GHOST, MIR_GHOST, NTRK) \
    R(MV, &mv, sizeof mv) \
    R(MVG, &mv_guard, 1) \
    R(MVS, mv_snap, sizeof mv_snap) \
    R(MOD, &mir_lv.mod, sizeof mir_lv.mod) \
    R(SLICE, &mir_lv.slice, sizeof mir_lv.slice) \
    R(HELD, play_m, sizeof play_m) \
    R(DRUM, eng_drum, sizeof eng_drum) \
    R(KITS, (void *)&eng_kit_silent, 1) \
    R(PUND, (void *)&eng_punch_drum, 4) \
    R(PUNM, (void *)&eng_punch_mel, 4) \
    R(CLIP, (void *)&eng_clip, sizeof eng_clip) \
    R(PUMP, (void *)&eng_pump_db, 4) \
    R(HITM, (void *)eng_midi_hit, sizeof eng_midi_hit) \
    R(KAUD, &kaud.soon, 5) \
    R(SLOTK, &slot_known, 2) \
    R(SLOTH, &slot_have, 2) \
    R(SLOTT, slot_tempo, sizeof slot_tempo) \
    R(SLOTS, slot_scenes, sizeof slot_scenes) \
    R(LOOPL, &loop_lead, 1) \
    R(CLIPO, &clip_ok, 1) \
    R(CLIPT, &clip_trk, 1) \
    R(CLIPP, &clip_pat, 1) \
    R(CLIPK, &clip_kind, 1) \
    R(CLIPF, &clip_from, 1) \
    R(CLIPS, &snd_clip, 1) \
    R(CLIPD, &key_clip, 1) \
    R(CLIPDK, &key_clip_k, 1) \
    R(CLIPSC, &scene_clip, 1) \
    R(SMV, &smv, sizeof smv) \
    R(ROTC, &rot_c, 2) \
    R(ROTK, &rot_k, 2) \
    R(BT, &bt, sizeof bt) \
    R(UPRE, user_name, sizeof user_name) \
    R(UKIT, user_kit_name, sizeof user_kit_name) \
    R(PLAYER, &seq.player, sizeof seq.player) \
    R(LOCK, lock_on, sizeof lock_on) \
    R(EPAR, epar, sizeof epar) \
    R(SLOT, &mir_lv.slot, sizeof mir_lv.slot) \
    R(GRAIN, mir_lv.grain, sizeof mir_lv.grain) \
    R(CTLF, &ctl.flags, 1) \
    R(COLK, &smp_col_for, 4) \
    R(COLL, smp_col_lo, sizeof smp_col_lo) \
    R(COLH, smp_col_hi, sizeof smp_col_hi) \
    R(BTNM, bt_nm, sizeof bt_nm) \
    R(LOAD, MIR_LOAD, 12) \
    R(LFOP, &lfo_run, sizeof lfo_run) \
    R(PICF, &pic_at, 4) \
    R(MVSUS, &mv_sus, 4) \
    R(THEME, MIR_THEME, sizeof(theme_t)) \
    MIR_CARD_RUNS(R)

#define MIR_CHUNKS(n) (((uint32_t)(n) + MIR_CH - 1u) / MIR_CH)
/* G(name, where the first is, bytes of each, how many in a chunk, all): the same few bytes of each lane or track, so that
 * a page that looks through all of them asks for a few chunks, not one a lane */
#define MIR_GATHERS(G) \
    G(LANES, &pats.lane[0], sizeof(lane_t), 6, 4, NLANE)        /* all of lane_t before its values */ \
    G(LOOPS, &seq.t[0].bq_go, sizeof(seq_trk_t), 3, 9, NSEQT)   /* a loop asked for: bq_go, bq_f, bq_e */ \
    G(WOVEN, &seq.t[0].wv_on, sizeof(seq_trk_t), 1, 28, NSEQT) \
    G(NSTEP, &seq.t[0].nstep, sizeof(seq_trk_t), 4, 7, NSEQT) \
    MIR_CARD_GATHERS(G)
/* each run's first chunk: MC_UI, MC_LST ... */
#define MIR_ENUM(id, p, n) MC_##id, MC_##id##_LAST = MC_##id + (int)MIR_CHUNKS(n) - 1,
#define MIR_GENUM(id, p, step, h, k, n) MG_##id, MG_##id##_LAST = MG_##id + ((n) + (k) - 1) / (k) - 1,
#define MIR_WTC MIR_CHUNKS(SMP_WT_FMAX * SMP_WT_N)
#define MIR_NSMP (SMP_NFROWS + SMP_NUSER)
enum {
    MIR_RUNS(MIR_ENUM)
    MIR_G0, MIR_G0_ = MIR_G0 - 1,
    MIR_GATHERS(MIR_GENUM)
    MIR_PROJ,
    MIR_PATS = MIR_PROJ + MIR_CHUNKS(sizeof proj),
    MIR_LOCKS = MIR_PATS + MIR_CHUNKS(sizeof pats),   /* the locks in effect, a track after another (synth_locks) */
    /* the samples, as their numbers say (the same until smp_gen moves: a chunk that came is kept): what a picture says of
     * each (mir_smp_t), the wavetables of the player's after them; the slices' points; the wavetables' waves */
    MIR_SMPS = MIR_LOCKS + NTRK * MIR_CHUNKS(SYNTH_NLOCK),
    MIR_CUTS = MIR_SMPS + MIR_NSMP + SMP_NWT,
    MIR_WAVES = MIR_CUTS + MIR_NSMP * MIR_CHUNKS(2 * SMP_NCUT),
    MIR_N = MIR_WAVES + SMP_NWT * MIR_WTC
};
#undef MIR_ENUM
#undef MIR_GENUM
_Static_assert(MIR_N < 16384, "a chunk's number in 14 bits (LCP_MSG_CHUNK)");
_Static_assert(offsetof(lane_t, val) == 6, "the lanes' heads");
#ifndef MIR_SMP_T                                    /* (clients/mirror smp.h) */
#define MIR_SMP_T
typedef struct { uint32_t n, ls, le_ncut; uint16_t rate; uint8_t root, bars; char name[SMP_NAME]; } mir_smp_t;
#endif
_Static_assert(sizeof(mir_smp_t) == MIR_CH, "a sample's chunk");
typedef struct { void *p; uint16_t at, n; } mir_run_t;   /* its first chunk, its bytes */
#define MIR_ROW(id, p, n) {(void *)(p), MC_##id, (uint16_t)(n)},
static const mir_run_t MIR_RUN[] = {
    MIR_RUNS(MIR_ROW)
    {&proj, MIR_PROJ, sizeof proj},
    {0, MIR_PATS, 0},                                /* (pats: more bytes than n holds: mir_at) */
};
#undef MIR_ROW
#define MIR_NRUN (sizeof MIR_RUN / sizeof MIR_RUN[0])

#define MIR_GROW(id, p, step, h, k, n) {(void *)(p), step, h, k, n, MG_##id},
static const struct { void *p; uint16_t step; uint8_t h, k, n; uint16_t at; } MIR_G[] = {MIR_GATHERS(MIR_GROW)};
#undef MIR_GROW
#define MIR_NG (sizeof MIR_G / sizeof MIR_G[0])
#define MIR_GATHERED(i) ((i) >= MIR_G0 && (i) < MIR_PROJ)
/* the locks go with each bit turned: "no lock" is 0xFF, most of them, and only a zero costs nothing on the link */
#define MIR_TURNED(i) ((i) - (uint32_t)MIR_LOCKS < (uint32_t)(MIR_SMPS - MIR_LOCKS))
/* a gathered chunk from the live values (put 0) or into them */
static void mir_gather(uint32_t i, uint8_t *b, int put)
{
    uint32_t g = MIR_NG - 1u;
    while (i < MIR_G[g].at)
        g--;
    const uint32_t h = MIR_G[g].h;
    uint32_t j = (i - MIR_G[g].at) * MIR_G[g].k;
    for (const uint32_t to = j + MIR_G[g].k; j < to && j < MIR_G[g].n; j++, b += h) {
        uint8_t *p = (uint8_t *)MIR_G[g].p + j * MIR_G[g].step;
        put ? memcpy(p, b, h) : memcpy(b, p, h);
    }
}
static uint32_t mir_smp_at(uint32_t i, uint8_t **p);   /* a sample's: controller.c, or the app's (clients/mirror smp.c) */
/* any other chunk: where it is, and its bytes */
static uint32_t mir_at(uint32_t i, uint8_t **p)
{
    if (i >= MIR_SMPS)
        return mir_smp_at(i, p);
    if (i >= MIR_LOCKS) {
        const uint32_t k = i - MIR_LOCKS, o = k % MIR_CHUNKS(SYNTH_NLOCK) * MIR_CH, left = SYNTH_NLOCK - o;
        *p = synth_locks(SY, (int)(k / MIR_CHUNKS(SYNTH_NLOCK))) + o;
        return left < MIR_CH ? left : MIR_CH;
    }
    if (i >= MIR_PATS) {
        const uint32_t o = (i - MIR_PATS) * MIR_CH, left = (uint32_t)sizeof pats - o;
        *p = (uint8_t *)&pats + o;
        return left < MIR_CH ? left : MIR_CH;
    }
    const mir_run_t *r = &MIR_RUN[MIR_NRUN - 2u];
    while (i < r->at)
        r--;
    const uint32_t o = (i - r->at) * MIR_CH, left = r->n - o;
#ifdef MIR_CORE
    *p = (uint8_t *)r->p + o;
#else
    *p = (uint8_t *)(r->p ? r->p : ui.th) + o;
#endif
    return left < MIR_CH ? left : MIR_CH;
}

/* what the app's build must share with the firmware for the chunks, and the texts they pick, to mean the same: every
 * run's place and size, the project, the texts' pool. Fields that change places inside a run do not show in any of these:
 * raise MIR_REV then */
#define MIR_REV 1u
#define MIR_IDR(id, p, n) + (MC_##id + 1u) * (uint32_t)(n) * 7u
#define MIR_ID (((0u MIR_RUNS(MIR_IDR)) + ((MIR_N * 31u + (uint32_t)sizeof proj) * 31u + PROJ_FORMAT) * 31u + \
                 (uint32_t)sizeof BPE_TEXT * 5u + NPAGES * 64u + NEF * 8u + NENGINE + MIR_REV * 131u) % 16381u)
/* as a text in the image (controller.c), and so in the app's core of these pages: the tool that makes a release
 * (tools/release_list.py) compares the two. "SPOOL-8 pages 03921" */
#define MIR_ID_DIGIT(n) (char)('0' + MIR_ID / (n) % 10u)
#define MIR_ID_TEXT {'S', 'P', 'O', 'O', 'L', '-', '8', ' ', 'p', 'a', 'g', 'e', 's', ' ', MIR_ID_DIGIT(10000u), \
                     MIR_ID_DIGIT(1000u), MIR_ID_DIGIT(100u), MIR_ID_DIGIT(10u), MIR_ID_DIGIT(1u), 0}
