/* SPDX-License-Identifier: MPL-2.0 */
/* An FM-1 that only backs up and restores: the firmware's own backup.c, storage.c and ota.c with SPOOL-8's objects
 * (app/app.h), its flash in memory, driven over stdin as over its cable. It tells the companion app's tests what the
 * real one says (tests/host/app_backup_vectors.mjs):
 *   load FILE             the flash holds what this backup has
 *   sx HEX                a message from the computer
 *   run MS                that long without one
 *   answer N              what its question gets: 1 SEL, 0 HOME, -2 a minute without an answer, -1 MIDI start
 *   playing 0|1
 *   dump FILE             what the flash holds, as a backup of it
 * Each line is answered with the messages it sent, a line "sx HEX" each, and "ok". */
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#define PLAT_HOST 1
#include "app.h"
#ifndef FELUCCA_ID
#define FELUCCA_ID "FM-1_10004300"                   /* (or the SD edition's: its projects are all in this flash then) */
#endif

uint8_t loom_io_buf[3840] __attribute__((aligned(4)));
static uint8_t nor[0x100000], frame[700];
static uint32_t frame_n, t_ms, budget;
static int playing, answer = 1;

static int st_read(uint32_t off, void *dst, uint32_t n)
{
    if (off > sizeof nor || n > sizeof nor - off)
        return -1;
    memcpy(dst, nor + off, n);
    return 0;
}
static int st_erase(uint32_t off)
{
    memset(nor + off, 0xFF, 4096);
    return 0;
}
static int st_prog(uint32_t off, const void *src, uint32_t n)
{
    for (uint32_t i = 0; i < n; i++)
        nor[off + i] &= ((const uint8_t *)src)[i];
    return 0;
}
#include "storage.c"

static void load(const char *path);
static void dump(const char *path);
static void next_line(void)
{
    static char line[2048];
    unsigned b;
    printf("ok\n");
    fflush(stdout);
    if (!fgets(line, sizeof line, stdin))
        exit(0);
    line[strcspn(line, "\r\n")] = 0;
    if (!strncmp(line, "sx ", 3)) {                  /* (between its F0 and its F7) */
        frame_n = 0;
        for (const char *s = line + 5; sscanf(s, "%2x", &b) == 1 && b != 0xF7u && frame_n < sizeof frame; s += 2)
            frame[frame_n++] = (uint8_t)b;
    } else if (!strncmp(line, "run ", 4))
        budget = (uint32_t)atoi(line + 4);
    else if (!strncmp(line, "answer ", 7))
        answer = atoi(line + 7);
    else if (!strncmp(line, "playing ", 8))
        playing = atoi(line + 8);
    else if (!strncmp(line, "load ", 5))
        load(line + 5);
    else if (!strncmp(line, "dump ", 5))
        dump(line + 5);
}
static int ota_wire_send(const uint8_t *p, uint32_t n)
{
    printf("sx ");
    while (n--)
        printf("%02x", *p++);
    printf("\n");
    return 0;
}
static int ota_frame_get(const uint8_t **p, uint32_t *n)
{
    if (!frame_n) {
        if (budget)
            budget--, t_ms++;
        else
            next_line();
        return 0;
    }
    *p = frame;
    *n = frame_n;
    return 1;
}
static void ota_frame_done(void) { frame_n = 0; }
static uint32_t ota_now_ms(void) { return t_ms; }
static void ota_idle(void) {}
static int ota_erase(uint32_t off) { (void)off; return -1; }
static int ota_prog(uint32_t off, const void *p, uint32_t n) { (void)off; (void)p; (void)n; return -1; }
static int ota_fread(uint32_t off, void *p, uint32_t n) { (void)off; (void)p; (void)n; return -1; }
static void ota_show(uint32_t step, int32_t code) { (void)step; (void)code; }
static void ota_commit(const uint8_t *parm) { (void)parm; }
#include "ota.c"
#include "backup.c"

static int rs_fetch(uint32_t addr, uint8_t *dst, uint32_t n) { return ota_read(addr, dst, n); }
static int rs_note(uint32_t addr)
{
    uint8_t b[8];
    return ota_read(addr, b, 8);
}
static int rs_playing(void) { return playing; }
static void rs_begin(void)                           /* (unity.c: the head came; the rest has longer) */
{
    ota_try_ms = 5000u;
    ota_deadline = ota_now_ms() + 120000u;
}
static void rs_show(uint32_t pct) { (void)pct; }
static int rs_ask(void) { return answer; }
static void rs_reload(void) {}
static int rs_rec_erase(void) { return st_erase(RS_REC); }
static int rs_rec_prog(uint32_t off, const void *src, uint32_t n) { return st_prog(RS_REC + off, src, n); }
static int rs_rec_read(uint32_t off, void *dst, uint32_t n) { return st_read(RS_REC + off, dst, n); }
static int bu_room(void) { return 1; }
static int bu_send(const uint8_t *p, uint32_t n) { return ota_wire_send(p, n); }
static void bu_flush(void) {}
static void bu_hold(int on) { (void)on; }

static uint8_t file[BU_MAXIMG];
static void load(const char *path)
{
    FILE *f = fopen(path, "rb");
    const size_t n = f ? fread(file, 1, sizeof file, f) : 0;
    uint32_t pos = BU_HEAD;
    if (f)
        fclose(f);
    memset(nor, 0xFF, sizeof nor);
    for (uint32_t i = 0; n && i < bu_rd16(file + 6); i++) {
        const uint32_t len = bu_rd16(file + pos + 2);
        pos += BU_REC;
        if (len == BU_LEFT)
            continue;
        memcpy(loom_io_buf, file + pos, len);
        if (len && st_save(bu_obj(i), loom_io_buf, len))
            exit(2);
        pos += len;
    }
}
static void dump(const char *path)
{
    FILE *f = fopen(path, "wb");
    uint32_t n;
    memset(&bu, 0, sizeof bu);
    while (bu_next()) {
        for (; bu.n; bu.n -= n) {
            uint8_t b[256];
            n = bu.n < sizeof b ? bu.n : sizeof b;
            if (bu.p)
                memcpy(b, bu.p, n), bu.p += n;
            else
                st_read(bu.at, b, n), bu.at += n;
            bu.crc = bu_crc(bu.crc, b, n);
            fwrite(b, 1, n, f);
        }
    }
    bu.on = 0;
    fclose(f);
}

int main(void)
{
    memset(nor, 0xFF, sizeof nor);
    for (;;) {
        const uint32_t d = ota_service();
        if (d == 11u && ota_dec[2] == BU_REQ && bu_rd32(ota_dec + 6) == BU_MAGIC)   /* (main_fm1.c: usb_cmd) */
            bu_start(rs_playing());
        else if (d == 15u && ota_dec[2] == RS_REQ) {
            int begun = 0;
            bu_stop();
            ota_try_ms = 300u;
            ota_deadline = (ota_now_ms() + 3000u) | 1u;
            restore_rx(ota_rd32(ota_dec + 6), ota_rd32(ota_dec + 10), &begun);
            ota_try_ms = 5000u;
            ota_deadline = 0;
        }
        bu_step();
    }
}
