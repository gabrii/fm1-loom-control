/* SPDX-License-Identifier: MIT
 * The chord banks: A22's, by abektes (github.com/abektes/a22, core/chordsets.c at b9ba0b8), which derives from h1:
 * Copyright (c) 2026 Jake Handy, MIT License (LICENSING.md). How they are kept and played here is LOOM-8's own */
/* The chord pads (P_PADS; Steps with INPUT on pads): 24 sets of eight chords, a white key each. A chord is so many semitones
 * above the scene's key and one of chords.h's qualities, both in a byte, so its notes and its name come from the same
 * table the rest of LOOM-8 names chords by. The root is where the keys have it (the lowest F to E they reach at this
 * octave), the others above it in close position: a ninth an octave up, m11's eleventh too */
#ifndef LOOM_PADSETS_H
#define LOOM_PADSETS_H
#include "chords.h"

#define NPAD 8                                       /* a set's chords: white keys 1 to 8 */
#define NPADSET 24
#define PAD_MAX 5                                    /* a chord's notes, at most */
#define PAD(r, q) ((uint8_t)((CQ_##q - 1 - (CQ_##q > CQ_5 ? 2 : 0)) * 12 + (r)))   /* (mMaj7 and 5: in no set, and with them a
                                                      * byte would not do) */
/* the sets: eight families of three */
static const char *const PADFAM_N[NPADSET / 3] = {"pop ", "ballad ", "soul ", "lofi ", "jazz ", "cinema ", "house ", "dark "};
static const uint8_t PADSETS[NPADSET][NPAD] = {
    {PAD(0, MAJ), PAD(7, MAJ), PAD(9, MIN), PAD(5, MAJ), PAD(2, MIN), PAD(4, MIN), PAD(5, ADD9), PAD(7, SUS4)},   /* pop 1 */
    {PAD(0, ADD9), PAD(4, M7), PAD(9, M7), PAD(5, ADD9), PAD(2, M7), PAD(7, SUS4), PAD(7, MAJ), PAD(10, MAJ)},   /* pop 2 */
    {PAD(0, MIN), PAD(8, MAJ), PAD(3, MAJ), PAD(10, MAJ), PAD(5, MIN), PAD(7, MIN), PAD(8, ADD9), PAD(10, SUS4)},   /* pop 3 */
    {PAD(0, MAJ), PAD(4, MIN), PAD(5, MAJ7), PAD(7, SUS4), PAD(9, M7), PAD(2, M7), PAD(5, M6), PAD(7, MAJ)},   /* ballad 1 */
    {PAD(0, ADD9), PAD(9, MADD9), PAD(5, MAJ9), PAD(7, 7SUS4), PAD(4, M7), PAD(4, 7), PAD(2, M9), PAD(5, 6)},   /* ballad 2 */
    {PAD(0, MADD9), PAD(3, MAJ7), PAD(8, MAJ7), PAD(10, SUS4), PAD(5, M7), PAD(7, 7SUS4), PAD(7, 7), PAD(8, ADD9)},   /* ballad 3 */
    {PAD(0, MAJ7), PAD(4, M7), PAD(9, M7), PAD(2, M9), PAD(5, MAJ7), PAD(7, 9), PAD(4, 7), PAD(8, MAJ7)},   /* soul 1 */
    {PAD(0, 6), PAD(9, 7), PAD(2, M7), PAD(7, 9), PAD(5, MAJ9), PAD(6, DIM7), PAD(4, M7), PAD(5, M6)},   /* soul 2 */
    {PAD(0, M7), PAD(5, 9), PAD(8, MAJ7), PAD(7, 7), PAD(3, MAJ9), PAD(10, 6), PAD(2, M7B5), PAD(5, M9)},   /* soul 3 */
    {PAD(0, MAJ9), PAD(2, M9), PAD(4, M7), PAD(5, MAJ9), PAD(9, M9), PAD(7, 7SUS4), PAD(9, 7), PAD(5, M6)},   /* lofi 1 */
    {PAD(0, M9), PAD(5, M7), PAD(8, MAJ7), PAD(10, 7), PAD(3, MAJ7), PAD(2, M7B5), PAD(7, 7), PAD(1, MAJ7)},   /* lofi 2 */
    {PAD(0, M11), PAD(10, 6), PAD(8, MAJ9), PAD(7, M7), PAD(5, M9), PAD(3, MAJ9), PAD(2, M7), PAD(1, MAJ9)},   /* lofi 3 */
    {PAD(2, M7), PAD(7, 9), PAD(0, MAJ9), PAD(9, 7), PAD(5, MAJ7), PAD(11, M7B5), PAD(4, 7), PAD(9, M7)},   /* jazz 1 */
    {PAD(0, MAJ7), PAD(3, DIM7), PAD(2, M9), PAD(1, 7), PAD(4, M7), PAD(10, 9), PAD(5, M6), PAD(8, MAJ7)},   /* jazz 2 */
    {PAD(2, M7B5), PAD(7, 7), PAD(0, M6), PAD(5, M7), PAD(10, 9), PAD(3, MAJ7), PAD(8, MAJ7), PAD(11, DIM7)},   /* jazz 3 */
    {PAD(0, MIN), PAD(8, MAJ), PAD(5, MIN), PAD(7, MAJ), PAD(3, MAJ), PAD(10, MAJ), PAD(1, MAJ), PAD(0, SUS2)},   /* cinema 1 */
    {PAD(0, SUS2), PAD(8, MAJ), PAD(10, MAJ), PAD(0, MAJ), PAD(5, MIN), PAD(3, MAJ), PAD(7, SUS4), PAD(2, MAJ)},   /* cinema 2 */
    {PAD(0, MADD9), PAD(4, MAJ), PAD(8, MAJ7), PAD(3, AUG), PAD(5, MADD9), PAD(1, MAJ7), PAD(6, MIN), PAD(7, SUS4)},   /* cinema 3 */
    {PAD(0, M7), PAD(3, MAJ7), PAD(5, M7), PAD(7, M7), PAD(8, MAJ7), PAD(10, 6), PAD(0, M9), PAD(5, 9)},   /* house 1 */
    {PAD(0, M9), PAD(10, M9), PAD(8, MAJ9), PAD(7, M9), PAD(5, M9), PAD(3, MAJ9), PAD(2, M7), PAD(10, 7SUS4)},   /* house 2 */
    {PAD(0, MAJ7), PAD(2, M7), PAD(4, M7), PAD(5, MAJ7), PAD(7, 7SUS4), PAD(9, M7), PAD(5, 6), PAD(10, MAJ7)},   /* house 3 */
    {PAD(0, MIN), PAD(1, MAJ), PAD(5, MIN), PAD(7, DIM), PAD(8, MAJ), PAD(3, MIN), PAD(6, MAJ), PAD(0, SUS2)},   /* dark 1 */
    {PAD(0, MADD9), PAD(6, DIM), PAD(8, MIN), PAD(1, MAJ7), PAD(5, M6), PAD(7, 7), PAD(11, DIM7), PAD(3, AUG)},   /* dark 2 */
    {PAD(0, M7), PAD(10, M7), PAD(8, MAJ7), PAD(1, MAJ7), PAD(5, M11), PAD(6, MAJ7), PAD(3, MIN), PAD(7, 7SUS4)},   /* dark 3 */
};
#undef PAD
static inline int pad_quality(int set, int pad)      /* CQ_* */
{
    const int q = PADSETS[set][pad] / 12 + 1;
    return q < CQ_MMAJ7 ? q : q + 2;
}
static inline int pad_root(int set, int pad, int key) { return (key + PADSETS[set][pad] % 12) % 12; }   /* its pitch class */
/* a pad's notes from the lowest, on keys whose first is LOW; how many (what is past 127 is left out) */
static inline int pad_notes(int set, int pad, int key, int low, uint8_t *nt)
{
    const int q = pad_quality(set, pad), root = low + ((pad_root(set, pad, key) - low) % 12 + 12) % 12;
    const int up = q == CQ_M11 ? 5 : q == CQ_ADD9 || q == CQ_MADD9 || q == CQ_9 || q == CQ_M9 || q == CQ_MAJ9 ? 2 : -1;
    int n = 0;
    for (int i = 0; i < 12; i++)
        if ((CH_MASK[q - 1] >> i & 1u) && i != up && root + i < 128)
            nt[n++] = (uint8_t)(root + i);
    if (up >= 0 && root + 12 + up < 128)
        nt[n++] = (uint8_t)(root + 12 + up);
    return n;
}
#endif
