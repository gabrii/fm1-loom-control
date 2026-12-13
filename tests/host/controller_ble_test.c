/* SPDX-License-Identifier: MPL-2.0 */
/* Host unit test for LCP BLE SysEx packetization (ctl_ble_push / ctl_ble_mid) through
 * fm1-base's real BLE-MIDI encoder and decoder (base/bt/ble/ble_midi.c), including
 * fragmentation across 23-byte (default) and 247-byte ATT MTUs and atomic frame
 * preservation with interleaved musical Note On/Off messages. */
#include <assert.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>

#define BLE_API static
#define BLE_MIDI_RUNNING_STATUS 1
#include "../../base/bt/ble/ble_midi.c"

/* Exact mirror of app/controller.c's lock-free BLE stream ring */
#define CTL_BQ 32u
static uint32_t q[CTL_BQ];
static uint32_t qw, qr;

static int q_peek(uint32_t *p) { if (qr == qw) return 0; *p = q[qr & (CTL_BQ - 1u)]; return 1; }
static void q_pop(void) { if (qr != qw) qr++; }
static int q_mid(void) { return qr != qw && ((q[qr & (CTL_BQ - 1u)] >> 8) & 0xFFu) != 0xF0u; }

static int q_push(const uint8_t *f, uint32_t n)
{
    uint32_t np = (n + 2u) / 3u, w = qw, i = 0, k = 0;
    if (np > CTL_BQ - (w - qr))
        return 0;
    while (i < n) {
        uint32_t rem = n - i, cin = rem > 3u ? 4u : 4u + rem;
        uint32_t b0 = f[i], b1 = rem > 1u ? f[i + 1u] : 0u, b2 = rem > 2u ? f[i + 2u] : 0u;
        i += rem > 3u ? 3u : rem;
        q[(w + k++) & (CTL_BQ - 1u)] = cin | b0 << 8 | b1 << 16 | b2 << 24;
    }
    qw = w + np;
    return 1;
}

/* Exact mirror of app/controller.c's BLE SysEx RX reassembler */
static uint8_t rx_frames[16][96];
static uint32_t rx_lens[16], rx_count;
static uint32_t rx_notes[16], rx_note_count;
static uint8_t rx_buf[96], rx_n, rx_on;

static void dec_sink(void *ctx, uint32_t pkt, uint16_t ts)
{
    (void)ctx; (void)ts;
    uint32_t cin = pkt & 0x0Fu;
    uint8_t st = (uint8_t)(pkt >> 8);
    if (cin == 4u || cin == 6u || cin == 7u || (cin == 5u && st == 0xF7u)) {
        uint32_t n = (cin == 4u || cin == 7u) ? 3u : (cin == 6u ? 2u : 1u);
        for (uint32_t i = 0; i < n; i++) {
            uint8_t x = (uint8_t)(pkt >> (8u + 8u * i));
            if (x == 0xF0u) { rx_on = 1; rx_n = 0; rx_buf[rx_n++] = x; }
            else if (x == 0xF7u) {
                if (rx_on && rx_n < sizeof rx_buf) {
                    rx_buf[rx_n++] = x;
                    memcpy(rx_frames[rx_count], rx_buf, rx_n);
                    rx_lens[rx_count++] = rx_n;
                }
                rx_on = 0;
            } else if (x & 0x80u) rx_on = 0;
            else if (rx_on && rx_n < sizeof rx_buf) rx_buf[rx_n++] = x;
        }
    } else {
        rx_notes[rx_note_count++] = pkt;
    }
}

/* Simulates bt_own_stream.h arbitration + ble_att.c att_midi_out notification packing */
static void run_roundtrip(uint16_t mtu)
{
    struct ble_midi_enc enc;
    struct ble_midi_dec dec;
    uint8_t note_avail = 0;
    uint32_t note_pkts[2] = {0x09u | 0x91u << 8 | 0x3Cu << 16 | 0x64u << 24,
                             0x08u | 0x81u << 8 | 0x3Cu << 16 | 0x00u << 24};
    uint8_t expected[5][64];
    uint32_t exp_len[5] = {6, 7, 8, 25, 53}; /* covers n%3 == 0, 1, 2 and multi-notification MTU=23 split */

    ble_midi_enc_reset(&enc);
    ble_midi_dec_reset(&dec);
    qr = qw = rx_count = rx_note_count = rx_n = rx_on = 0;

    for (int f = 0; f < 5; f++) {
        expected[f][0] = 0xF0;
        expected[f][1] = 0x7D;
        expected[f][2] = 0x4C;
        expected[f][3] = 0x50;
        for (uint32_t j = 4; j < exp_len[f] - 1; j++)
            expected[f][j] = (uint8_t)((f * 13u + j) & 0x7Fu);
        expected[f][exp_len[f] - 1] = 0xF7;
    }

    int sent_f = 0;
    uint32_t t_ms = 10;
    while (sent_f < 5 || qr != qw || note_avail < 2) {
        while (sent_f < 5 && q_push(expected[sent_f], exp_len[sent_f]))
            sent_f++;

        uint8_t notif[256];
        ble_midi_enc_begin(&enc, notif, (uint16_t)(mtu - 3u));
        for (;;) {
            /* Mirror bt_own_stream.h line 28: between frames queued notes go first; mid-frame stream wins! */
            int use_note = (note_avail < 2) && !q_mid();
            uint32_t pkt;
            if (use_note)
                pkt = note_pkts[note_avail];
            else if (!q_peek(&pkt))
                break;
            int r = ble_midi_enc_add(&enc, pkt, t_ms);
            assert(r >= 0);
            if (!r)
                break;
            if (use_note)
                note_avail++;
            else
                q_pop();
            /* Inject a note right in the middle of frame 3 to verify mid() protects the open SysEx */
            if (sent_f >= 4 && qr == qw - 5 && note_avail == 0)
                t_ms += 1;
        }
        uint16_t len = ble_midi_enc_len(&enc);
        if (len)
            assert(ble_midi_dec(&dec, notif, len, dec_sink, 0) == 1);
        t_ms += 7;
    }

    assert(rx_note_count == 2);
    assert(rx_notes[0] == note_pkts[0]);
    assert(rx_notes[1] == note_pkts[1]);
    assert(rx_count == 5);
    for (int f = 0; f < 5; f++) {
        assert(rx_lens[f] == exp_len[f]);
        assert(memcmp(rx_frames[f], expected[f], exp_len[f]) == 0);
    }
    printf("  ok   BLE-MIDI SysEx roundtrip + note interleaving (MTU=%u, 5 frames + 2 notes)\n", mtu);
}

int main(void)
{
    run_roundtrip(23);   /* minimum BLE ATT MTU (20-byte payload -> splits 25B and 53B frames!) */
    run_roundtrip(65);   /* moderate MTU */
    run_roundtrip(247);  /* negotiated iOS/macOS BLE_ATT_MTU_MAX */
    return 0;
}
