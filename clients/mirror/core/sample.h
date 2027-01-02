/* SPDX-License-Identifier: MPL-2.0 */
/* A made-up song on the pages, in any theme: what the app's theme editor shows, with an FM-1 or without one (api.h
 * mir_sample). Nothing is asked for: every value is made here, and counts as come. mir_reset ends it, as a link does.
 * Included by api.c */
#define SAMPLE_BPM 124

NOTRACE static void sample_notes(int t, const char *s)   /* a letter a step: how many semitones above C3 (a kit: the sound), a dot none */
{
    for (int i = 0; s[i]; i++) {
        step_t *const st = s[i] == '.' ? 0 : pat_stw(&pats, &pats.pat[t][0], i);
        uint8_t n = (uint8_t)(s[i] - 'a');
        if (!st)
            continue;
        if (t) {
            n += 48;
            step_set_notes(st, &n, 1, 100);
        } else {
            kit_set(st, 0);
            kit_add(st, n + 1);
            st->vel = 100;
        }
    }
}
NOTRACE static void sample_song(int pg, const uint8_t *th)
{
    static const uint8_t PAGE[MIR_SAMPLES] = {P_STEPS, P_MIX, P_FILTER};
    static const uint8_t LEVEL[NTRK] = {104, 92, 84, 66, 74, 58, 88, 50}, PAN[NTRK] = {64, 64, 50, 80, 64, 40, 90, 64};
    uint8_t *p;
    for (uint32_t i = 0; i < MIR_G0; i++)            /* (what the last FM-1 sent) */
        blank(i);
    proj.magic = 0;                                  /* (nor its settings: project_defaults) */
    project_defaults();
    memset(synth_locks(SY, 0), 0xFF, lock_step * NTRK);
    memset(mir_lv.grain, 0, sizeof mir_lv.grain);
    seq_init(&seq, &pats, epar);
    for (int t = 0; t < NALLTRK; t++) {
        if (t < NTRK)
            proj.trk[t].par[TP_LEVEL] = LEVEL[t], proj.trk[t].par[TP_PAN] = PAN[t];
        memcpy(epar[t], proj.trk[t].par, sizeof epar[t]);
    }
    sample_notes(0, "a.c.b.c.a.ca b.c."), sample_notes(1, "a..a..m.a..a.hk."), sample_notes(2, "a.......d...h..."), sample_notes(3, "m.h.p.m.h.d.h.k.");
    proj.tempo_x10 = SAMPLE_BPM * 10;
    seq.bpm = seq.ext_bpm = (float)SAMPLE_BPM;
    /* (the screen as it starts: ui_init) */
    memset(&lst, 0, sizeof lst);
    ui.bar_cut = ui.solo_tap_trk = ui.wv_step = ui.scene_seen = ui.scene_from = 0xFF;
    ui.touched = -1;
    ui.rem[0] = 60, ui.nrem = 1;
    bt.pin = -1;
    proj.trk_sel = pg ? 2 : 1;
    ui.page = PAGE[pg], ui.last_inst = proj.trk_sel;
    ui.act_t = app_ms;
    mir_lv.sys.batt = 80, mir_lv.sys.ble_linked = 1, mir_lv.sys.has = 7, mir_lv.sys.passkey = -1;
    seq.playing = 1, seq.rec = pg == 0;              /* (red: REC, and a step with a lock) */
    pats.lane[0].used = 1, pats.lane[0].trk = 1, pats.lane[0].param = TP_CUT;
    memset(pats.lane[0].val, LOCK_NONE, sizeof pats.lane[0].val);
    pats.lane[0].val[3] = pats.lane[0].val[13] = 90;
    seq.mute = pats.scene[0].mute = 1u << 5;         /* (and a track that is muted) */
    for (int t = 0; t < NSEQT; t++)
        eng_step[t] = 6;
    for (int t = 0; t < NTRK; t++)
        level[t] = (uint16_t)(LEVEL[t] * (t % 3 + 1) * 24u);
    for (uint32_t k = 0; k < TH_WORDS; k++)
        ((uint16_t *)(void *)&mir_th)[k] = (uint16_t)(th[2u * k] | th[2u * k + 1u] << 8);
    for (uint32_t i = 0; i < MIR_G0; i++) {
        const uint32_t n = mir_at(i, &p);
        memcpy(sh + i * MIR_CH, p, n);
    }
    memset(got, 1, sizeof got);
    k_th = 0;
}
NOTRACE API int mir_sample(int pg, const uint8_t *th)
{
    mir_reset();
    sample_song(pg >= 0 && pg < MIR_SAMPLES ? pg : 0, th);
    drew_ms = app_ms - 12u;
    return state = MIR_RUNNING;
}
