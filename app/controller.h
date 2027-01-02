/* SPDX-License-Identifier: MPL-2.0 */
/* Live Control Protocol (LCP v1) — bidirectional SysEx controller link over BLE MIDI and USB MIDI.
 *
 * Wire framing (strictly 7-bit payload bytes, no channel or CC collisions):
 *   F0 7D 4C 50 <ver=01> <msg> [<payload...>] F7
 *
 *   4C 50 ("LP") avoids colliding with fm1-base's USB remote_frame() ("LC" = 7D 4C 43) and
 *   LOOM-8's sample/perf SysEx ("FL" = 7D 46 4C).
 *   0x01..0x3F  Controller -> FM-1 commands
 *   0x40..0x7F  FM-1 -> Controller replies & state notifications
 *
 * Completely silent until a controller sends HELLO. Keeps normal MIDI, sample and project SysEx (7D 46 4C),
 * fm1-base remote/debug SysEx (7D 4C 43/47/48/53/57), and project storage (PROJ_FORMAT) unchanged.
 *
 * Over Bluetooth the project SysEx (projio.c) is put together by fm1-base's ble_sysex.h, one frame at a time; LCP's
 * frames, several of which may come at once, stay with the MIDI input (app.h APP_BLE_SYSEX_LEFT, ctl_midi_pkt). */
#pragma once
#include <stdint.h>

#define LCP_HDR0 0x7Du
#define LCP_HDR1 0x4Cu  /* 'L' */
#define LCP_HDR2 0x50u  /* 'P' ("LP" — unified across USB MIDI and BLE MIDI) */
#define LCP_VER  0x01u

/* Capability / subscription bits (14-bit, sent in HELLO and HELLO_REPLY) */
#define LCP_CAP_STATE     (1u << 0)  /* live state delta notifications */
#define LCP_CAP_METERS    (1u << 1)  /* 8-track real post-fader audio meter stream */
#define LCP_CAP_DRUM_HITS (1u << 2)  /* remote kit drum hit bitmask notifications */
#define LCP_CAP_AUTO_SNAP (1u << 3)  /* HELLO automatically starts a full snapshot */
#define LCP_CAP_PATSONG   (1u << 4)  /* pattern & song progress notifications */
#define LCP_CAP_SHIFT_PRM (1u << 5)  /* legacy bit (retired: Row 1 is always Top 4 encoders) */
#define LCP_CAP_PRESETCAT (1u << 6)  /* GET_PRESETS / PRESET_LOAD are answered (nothing uses it yet, nor those) */
#define LCP_CAP_MENU      (1u << 7)  /* the SEL lists and questions mirrored (LCP_MSG_MENU / MENU_ROW) */
#define LCP_CAP_MIRROR    (1u << 8)  /* the screen's values can be watched (LCP_CMD_WATCH: mirror.h) */
#define LCP_CAP_VERSION   (1u << 9)  /* LCP_CMD_VERSION is answered: told only to an app that has the bit in its HELLO */
#define LCP_CAP_THEME     (1u << 10) /* LCP_CMD_THEME is there: told only to an app that has the bit in its HELLO */
/* All that this firmware can announce (controller.c checks it) */
#define LCP_CAP_ALL (LCP_CAP_STATE | LCP_CAP_METERS | LCP_CAP_DRUM_HITS | LCP_CAP_AUTO_SNAP | LCP_CAP_PATSONG | LCP_CAP_MENU | \
                     LCP_CAP_MIRROR | LCP_CAP_VERSION | LCP_CAP_THEME)

/* Controller -> Firmware commands (0x01..0x3F) */
enum {
    LCP_CMD_HELLO            = 0x01,  /* req, caps_lo, caps_hi, meter_ms */
    LCP_CMD_GET_STATE        = 0x02,  /* req, sections (0x7F = all) */
    LCP_CMD_SELECT_TRACK     = 0x03,  /* req, trk (0..7 or 0..AUX_MOD) */
    LCP_CMD_PRESET_STEP      = 0x04,  /* req, trk (0..7 or 0x7F=active), dir (signed 7-bit)[, snd (0..10: single drum key)] */
    LCP_CMD_PRESET_LOAD      = 0x05,  /* req, trk, kind (1..4), id_lo, id_hi (nothing uses it yet) */
    LCP_CMD_GET_PRESETS      = 0x06,  /* req, kind (1..4), eng (or 0x7F), from_lo, from_hi, count (nothing uses it yet) */
    LCP_CMD_PARAM_DELTA      = 0x07,  /* req, trk (or 0x7F), pid (0..7), delta (signed 7-bit) */
    LCP_CMD_PARAM_SET        = 0x08,  /* req, trk (or 0x7F), pid (0..9), val_lo, val_hi (0..hi, as PARAM_DESC's val) */
    LCP_CMD_SCENE_SELECT     = 0x09,  /* req, scene (0..31), flags (bit0=create, bit1=now) */
    LCP_CMD_SCENE_CREATE     = 0x0A,  /* req, scene (0..31), flags (bit0=switch) */
    LCP_CMD_SCENE_PAGE       = 0x0B,  /* req, page (0, 1, or 0x7F=toggle) */
    LCP_CMD_TRANSPORT_SET    = 0x0C,  /* req, mode (0=stop,1=play,2=cont,4=toggle; 3: LCP_ERR_UNSUP) */
    LCP_CMD_RECORD_SET       = 0x0D,  /* req, mode (0=off,1=live,2=step_arm,3=toggle) */
    LCP_CMD_PANIC            = 0x0E,  /* req */
    LCP_CMD_TEMPO_SET        = 0x0F,  /* req, bpm_x10_lo, bpm_x10_hi */
    LCP_CMD_MUTE_SET         = 0x10,  /* req, kind (0=note[0..9,13],1=mix,2=solo,3=knote,4=kmix), trk, sub, val */
    LCP_CMD_PATTERN_SELECT   = 0x11,  /* req, trk (0..9,12,13 or 0x7F), pat (0..7 or 0x7F=none) */
    LCP_CMD_SONG_SLOT_SELECT = 0x12,  /* req, slot (0..63) (nothing uses it yet) */
    LCP_CMD_BYE              = 0x13,  /* req */
    LCP_CMD_DRUM_STEPS_GET   = 0x14,  /* req, trk (0..7), sound (0..10 or 0x7F=all), page (0..15) */
    LCP_CMD_DRUM_STEP_TOGGLE = 0x15,  /* req, trk (0..7), sound (0..10), step_lo, step_hi */
    LCP_CMD_SCENE_CLEAR      = 0x16,  /* req, scene (0..31) */
    LCP_CMD_PATTERN_CLEAR    = 0x17,  /* req, trk (0..9,12,13 or 0x7F), pat (0..7) */
    LCP_CMD_UI_NAV           = 0x18,  /* req, op (0=B_SEL,1=next,2=prev,3=HOME,4=GLO,5=ARP,6=EDIT,7=SEQ,8=rec_on,9=rec_off,10=mv_l,11=mv_r,12=eng+,13=eng-,14=GLO_MIX,15=FX_SENDS,16=ENV,17=LFO,18=undo,19=FX) */
    LCP_CMD_PATTERN_CLONE    = 0x19,  /* req, trk (0..9,12,13 or 0x7F), src_pat (0..7), dst_pat (0..7)[, flags] */
    LCP_CMD_TRACK_STEPS_GET  = 0x1A,  /* req, trk (0..9,12,13 or 0x7F), page (0..15, 0x7F=cur bar, 0x7E=unwatch) */
    LCP_CMD_STEP_PAD         = 0x1B,  /* req, trk (0..9,12,13 or 0x7F), page (0..15 or 0x7F), step (0..15), down (0/1) */
    LCP_CMD_BRAIN_KEY        = 0x1C,  /* req, note (1..127), on (0/1) — Conductor chord/degree key (+ hear link) */
    LCP_CMD_CLIP_PASTE       = 0x1D,  /* req, kind (0=pattern,1=bar,2=scene), src_trk, src_pat, src_idx, dst_trk, dst_pat,
                                       * dst_idx[, flags] — idx: the bar (0..15) or scene (0..31); flags bit0=go to dst,
                                       * bit1=write over a pattern or scene in use */
    LCP_CMD_PATTERN_LEN      = 0x1E,  /* req, trk (0..9,12,13 or 0x7F), len_lo, len_hi (1..256; WEAVE 64) */
    LCP_CMD_MENU_ROW         = 0x1F,  /* req, gen, row, delta (0=SEL on it, else signed 7-bit: its value turned)[, opt
                                       * [, val_lo, val_hi]] — with delta 0, opt 0x7F: send its values' names or its range;
                                       * else: turn it to that one (val, with one: past 126). Row 0x40 + pid (0..9), any
                                       * gen: the names or range of PARAM_DESC's pid (PARAM_SET picks one); 8: the
                                       * track's engine, 9: its preset or kit */
    LCP_CMD_WATCH            = 0x20,  /* req, slot, up to 3 x (count, chunk_lo, chunk_hi): the screen mirror's slots from
                                       * slot on watch these chunks (mirror.h; past the last: nothing), each sent now and whenever it changes.
                                       * With the slot alone: 0 ends the mirror, 1 starts it (no chunk watched yet), 2
                                       * and more ask for its clock and sums (nothing else changes); each answered with
                                       * MIRROR_INFO, whose slots are 0 while the mirror is off */
    LCP_CMD_VERSION          = 0x21,  /* req — answered with LCP_MSG_VERSION, a session or not */
    LCP_CMD_THEME            = 0x22   /* req, op. 0..23, up to 3 x (lo7, mid7, hi2): that word of the theme on screen and
                                       * those after it, drawn at once and kept nowhere: till another theme is picked, or
                                       * the app says BYE or is gone. 0x40 + slot (0..2): the theme on screen is that
                                       * slot's from now on, in the flash. 0x50: the changes dropped. 0x60 + slot:
                                       * answered with LCP_MSG_THEME. The words: LCP_MSG_THEME. Refused: RANGE (no such
                                       * slot, color share or letter: none of its words is taken), EMPTY (a theme to keep
                                       * without a name), STATE (words without a HELLO; the flash did not take it) */
};

/* Firmware -> Controller replies & state notifications (0x40..0x7F) */
enum {
    LCP_MSG_HELLO_REPLY      = 0x40,  /* req, ver, fw_maj, fw_min, caps_lo, caps_hi, ntrk, nscene, kit0, gen, slot, rev */
    LCP_MSG_ACK              = 0x41,  /* req, cmd, status (LCP_ERR_*), rev */
    LCP_MSG_STATE_BOUNDARY   = 0x42,  /* kind (0=begin,1=end), req, gen, slot, rev */
    LCP_MSG_TRACK_SELECTED   = 0x43,  /* rev, ui_trk, inst_trk, dsound, r2_page */
    LCP_MSG_TRACK_INFO       = 0x44,  /* rev, trk, ch, midi_out, eng, kslot, r7, g7, b7, pkind, pid_lo, pid_hi, nlen, name..., kit0 */
    LCP_MSG_PARAM_DESC       = 0x45,  /* rev, trk, pid, pflags, lo2, hi2, val2, nlen, name..., tlen, txt... */
    LCP_MSG_PARAM_STATE      = 0x46,  /* rev, trk, pid, pflags, val2, live2, tlen, txt... */
    LCP_MSG_SCENE_MASK       = 0x47,  /* rev, m0, m1, m2, m3, m4 (32-bit mask in 5x7b, LSB first) */
    LCP_MSG_SCENE_STATE      = 0x48,  /* rev, active, cued (0x7F=none), policy, page, theme, battery (0: not read yet, 1..4:
                                   * its 0..3 bars, 5: powered over USB) */
    LCP_MSG_TRANSPORT_STATE  = 0x49,  /* rev, play, rec, rmode, cin, clk, song_on, bpm_lo, bpm_hi */
    LCP_MSG_MUTE_STATE       = 0x4A,  /* rev, nlo, nhi, slo, shi, mx0, mx1, mx2, kmlo, kmhi, kxlo, kxhi */
    LCP_MSG_TRACK_METERS     = 0x4B,  /* seq7, p0..p7 (0..127 logarithmic -48..+6 dB) */
    LCP_MSG_DRUM_HITS        = 0x4C,  /* trk, mask_lo, mask_hi (11-bit kit hit mask) */
    LCP_MSG_PRESET_LIST      = 0x4D,  /* req, kind, total_lo, total_hi, from_lo, from_hi, count, entries... (nothing uses it yet) */
    LCP_MSG_PATTERN_STATE    = 0x4E,  /* rev, p0..p7, c0..c7 (0x7F=no cue), u0..u9 (64-bit pat-used mask) */
    LCP_MSG_SONG_STATE       = 0x4F,  /* rev, len, loop, song_on, pos, rep, slot_scene (nothing uses it yet) */
    LCP_MSG_DRUM_STEPS       = 0x50,  /* rev, trk, sound (0..10 or 0x7F=all 11x3B), page, len2, mask... */
    LCP_MSG_PLAYHEAD         = 0x51,  /* trk, step_lo, step_hi (0x7F,0x7F=stopped) */
    LCP_MSG_TRACK_STEPS      = 0x52,  /* rev, trk, page, len2, step_m3, tail_m3, held_m3 */
    LCP_MSG_AUX_PATTERN_STATE = 0x53, /* rev, p0..p3, c0..c3, u0..u4 (32-bit used mask for COND, THROW, WEAVE, MOD) */
    LCP_MSG_MENU             = 0x54,  /* flags (LCP_MF_*), gen, depth, n, sel, first_lo, first_hi, total_lo, total_hi,
                                       * nlen, title... */
    LCP_MSG_MENU_ROW         = 0x55,  /* gen, row, type (LCP_MR_*), nlen, name..., vlen, val... */
    LCP_MSG_MENU_OPTS        = 0x56,  /* gen, row, n, cur (0x7F: none), from, count, count x (len, name...); n 0:
                                       * an amount, its first's and last's texts ("": none), hi2, val2 */
    LCP_MSG_CHUNK            = 0x57,  /* one or more x (chunk_lo, chunk_hi, g, groups...): a chunk's 28 bytes, seven to a
                                       * group. g: how many groups (0..4; the rest are 0), and bit 3 + k: group k ends
                                       * with a byte of top bits. A group: a mask of its bytes that are not 0 (the first in
                                       * bit 0), those bytes' low 7 bits, [their top bits, placed as the mask's] */
    LCP_MSG_MIRROR_INFO      = 0x58,  /* id_lo, id_hi (mirror.h MIR_ID), slots (0: ended), ms (the FM-1's clock, 32 bits
                                       * in 5 x 7, low first; the last one's bit 4: the SD card edition), sums (one for
                                       * each 8 slots, 7 bits of it: of each slot's chunk, 0x1FFF none, plus the hash of
                                       * what was sent of it, 0x7FFFF nothing yet, the two shifted right by the ask's
                                       * slot & 7: controller.c mir_sum, mir_hash), then the ask's slot.
                                       * Where the app's own differ, a message was lost: it asks again */
    LCP_MSG_VERSION          = 0x59,  /* req, build_lo, build_hi (app.h SPOOL_BUILD), interface (SPOOL_INTERFACE), edition
                                       * (0 standard, 1 SD card), nlen, name..., vlen, version... A later firmware may
                                       * say more after these: an app skips what it doesn't know */
    LCP_MSG_THEME            = 0x5A   /* slot, 24 x (lo7, mid7, hi2): the theme there. Words 0..9 background, panel, panel 2,
                                       * line, faint, dim, text, past steps, recording, the project's ink; 10..17 the
                                       * tracks' inks: RGB565; 18 the ink's share in a tint, and << 8 in a half tint, 0..16
                                       * each; 19..23 its name, two letters a word (the first in the low byte), 0 after
                                       * the last of less than ten */
};

/* ACK / ERROR status codes */
enum {
    LCP_ERR_OK     = 0,
    LCP_ERR_RANGE  = 1,
    LCP_ERR_UNSUP  = 2,
    LCP_ERR_STATE  = 3,
    LCP_ERR_EMPTY  = 4,
    LCP_ERR_FORMAT = 5,
    LCP_ERR_KIND   = 6,                /* CLIP_PASTE: a kit's onto a synth, another aux track's, ... */
    LCP_ERR_PART   = 7                 /* pasted, some locks left out (no lane free, or to or from COND) */
};

/* What CLIP_PASTE carries */
enum { LCP_CLIP_PATTERN, LCP_CLIP_BAR, LCP_CLIP_SCENE };

/* The menu on the screen: flags, and a row's type */
#define LCP_MF_OPEN   (1u << 0)  /* a list is open */
#define LCP_MF_ASK    (1u << 1)  /* a yes/no question (the title): UI_NAV 0 yes, 3 no */
#define LCP_MF_FILES  (1u << 2)  /* the card's files: rows are a window of total, from first */
enum {
    LCP_MR_NOTE,                       /* a line that says something */
    LCP_MR_HEAD,                       /* a section's name */
    LCP_MR_ACTION,                     /* SEL does it */
    LCP_MR_MENU,                       /* SEL opens it */
    LCP_MR_VALUE,                      /* a value, turned at once */
    LCP_MR_CHOICE                      /* a value to pick, then SEL does it */
};
#define LCP_MR_OFF    (1u << 3)  /* there, not usable now */
#define LCP_MR_OPENS  (1u << 4)  /* a value SEL opens a list for */
#define LCP_MR_AMOUNT (1u << 6)  /* a value from a first to a last: MENU_ROW opt 0x7F sends them */
#define LCP_MR_LIST   (1u << 5)  /* a value out of a few names: MENU_ROW opt 0x7F sends them */
#define LCP_MR_SWITCH (LCP_MR_LIST | LCP_MR_AMOUNT)   /* both: on or off, SEL changes it (its two names as LIST's) */

/* Logical parameter IDs: Row 1 = FM-1 Top 4 Encoders, Row 2 = Screen-mirrored K1..K4 */
enum {
    LCP_P_MASTER  = 0,  /* The volume, 0..127: the MASTER knob's, or what the controller set until that knob turns */
    LCP_P_SELECT  = 1,  /* SELECT encoder (pages / list scroll) */
    LCP_P_PRESETS = 2,  /* PRESETS encoder (page-contextual preset/sound/scene/pattern/fx step) */
    LCP_P_ALGO    = 3,  /* ALGORITHM encoder (track / MOD lane / list value step) */
    LCP_P_K1      = 4,  /* Mirrored FM-1 Knob 1 */
    LCP_P_K2      = 5,  /* Mirrored FM-1 Knob 2 */
    LCP_P_K3      = 6,  /* Mirrored FM-1 Knob 3 */
    LCP_P_K4      = 7,  /* Mirrored FM-1 Knob 4 */
    LCP_NPARAM    = 8,
    LCP_P_ENGINE  = 8,  /* The track's engine: no knob, only asked about (MENU_ROW 0x48) and picked (PARAM_SET) */
    LCP_P_SOUND   = 9   /* Its preset or kit, in the same way (0x49): PRESETS turns those only on some pages */
};

/* Parameter descriptor flags */
#define LCP_PF_AVAIL    (1u << 0)  /* control is active for this engine/track */
#define LCP_PF_REL_ONLY (1u << 1)  /* relative/stepped encoder (no absolute scalar bar) */
#define LCP_PF_BIPOLAR  (1u << 2)  /* center-zero control (pan, bipolar amount, etc.) */
#define LCP_PF_LIVE     (1u << 3)  /* live parameter lock / automation currently active */
#define LCP_PF_PAGES    (1u << 4)  /* one of a row of pages: dots, the one shown lit (SELECT) */
#define LCP_PF_LIST     (1u << 5)  /* discrete choice list (render switch-style pill in outlined track) */
#define LCP_PF_GLOBAL   (1u << 6)  /* project-wide knob (render in theme aux accent) */

/* Preset / kit identity kinds */
enum {
    LCP_PK_UNKNOWN = 0,
    LCP_PK_FACTORY = 1,
    LCP_PK_USER    = 2,
    LCP_PK_FKIT    = 3,
    LCP_PK_UKIT    = 4
};
#define LCP_PK_EDITED (1u << 3)  /* OR'd into pkind when track sound was edited after load */

/* Sentinel values */
#define LCP_NONE_7  0x7Fu
#define LCP_NONE_14 0x3FFFu

/* The mirror's values that are not in memory as they are: worked out when they are watched (controller.c mir_get). The
 * app's build of the pages takes them from here (clients/mirror live.h) */
#define MIR_GRAINS 16                                /* (as many as the picture shows: pages.c TL_SHOWN) */
#ifdef MIR_CORE
static struct {
#else
static union {
#endif
    struct {
        int8_t batt;                   /* plat_battery */
        uint8_t ble_linked, ble_dev;
        uint8_t bta_st, bta_known, bta_found;   /* Bluetooth audio: its state, its devices (their names: MC_BTNM) */
        uint8_t nsmp, nwt;             /* the player's samples, wavetables */
        uint16_t smp_gen;              /* moves when any may have changed */
        uint8_t has;                   /* there: 1 the big letters, 2 the wavetables, 4 the 909 cymbals; 8 the CPU at 396 MHz;
                                        * 16 the Debug page */
        uint16_t away;                 /* the projects out of reach (project_away), a bit a slot */
        uint32_t room;                 /* a bit each effect that has its memory: the tracks' slots, FX 1, FX 2, the master */
        int32_t passkey;
    } sys;
    struct { float glfo, duck; } mod;  /* the shared LFO now, the selected track's duck */
    synth_slice_t slice;               /* where the selected track's sample is (smp -1: not playing) */
    struct {                           /* the slot page's slot: */
        uint32_t fits;                 /* a bit each effect that finds its memory in it (pages.c slot_fits; its list open) */
        int32_t dlen;                  /* its delay's (engine_delay_len) */
        uint8_t prep, miss;            /* the selected track's sample: being made, why there is none (pages.c) */
    } slot;
    uint8_t grain[MIR_GRAINS][2];      /* tulle's grains sounding: the column of the picture, the level (0: none) */
#if LOOM_CARD
    struct {                           /* the card: */
        uint32_t on[4];                /* the notes the track sounds (engine_trk_notes) */
        uint8_t got;                   /* its multisample's regions there */
        uint8_t sd;                    /* plat_sd_state */
        uint8_t load;                  /* synth_card_load, to the nearest whole */
    } card;
#endif
    uint32_t raw[7];                   /* (a chunk made there: controller.c mir_smp_at) */
} mir_lv;

/* Hooks called from app.c / pages.c / ui.c / midicc.c / project.c */
static void ctl_init(void);
static void ctl_proj_changed(void);
static void ctl_midi_pkt(uint32_t pkt);
static int  ctl_sysex(const uint8_t *p, uint32_t n);
static void ctl_ext_note(int trk, int raw_note, int on);
static uint32_t ctl_ext_keys_mask(int trk);
static int  ctl_rec_held(void);
static void ctl_frame(void);
