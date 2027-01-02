/* SPDX-License-Identifier: MPL-2.0
 * A firmware's side of an install (base/bsp/chip/ota.c and base/device/res.c, the real code) on a pipe, as
 * base/bsp/tests/ldr_pipe.c has the update loader's: for the companion app's own installer
 * (clients/shared/src/androidHostTest/.../RealUpdateTest.kt) and the site's (site.mjs), each against the same FM-1.
 *
 *   updater_pipe FLASH [RES]   the firmware FELUCCA_ID over the 1 MiB file FLASH, its USB-MIDI port's SysEx on stdin and
 *                              stdout. RES: the resource file it was built with, for the region at RES_BASE. Exits 0 once it
 *                              staged the update loader (the FM-1 restarts into it), 3 at the end of stdin
 *
 * Built with -DOPEN_FIRMWARE it also does what M-VAVE's Open firmware asks for first, as base/web/fm1ota.js has it: it takes
 * no update before its state was read (command 49) and a package announced (50) */
#include <fcntl.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/select.h>
#include <time.h>
#include <unistd.h>

#define FELUCCA_OTA_DRYRUN 0
#define NOR_SIZE 0x100000u

static uint8_t *nor;

/* ---- the port */
static uint8_t in_buf[8192], frame[8192];
static uint32_t in_len, frame_full, frame_len, ota_req, eof;

static void port_poll(void)
{
    fd_set r;
    struct timeval tv = {0, 0};
    uint8_t b[4096];
    ssize_t n, i;
    FD_ZERO(&r);
    FD_SET(0, &r);
    if (eof || select(1, &r, 0, 0, &tv) <= 0)
        return;
    n = read(0, b, sizeof b);
    if (n <= 0) {
        eof = 1;
        return;
    }
    for (i = 0; i < n; i++) {
        if (b[i] == 0xF0)
            in_len = 0;
        if (in_len < sizeof in_buf)
            in_buf[in_len++] = b[i];
        if (b[i] != 0xF7 || in_buf[0] != 0xF0)
            continue;
        if (in_len == 6 && !memcmp(in_buf, "\xF0\x22\x24\x35\x7F", 5))
            ota_req = 1;
        else if (!frame_full && in_len > 2) {
            frame_len = in_len - 2;
            memcpy(frame, in_buf + 1, frame_len);
            frame_full = 1;
        }
        in_len = 0;
    }
}

static int ota_wire_send(const uint8_t *p, uint32_t n)
{
    if (fwrite(p, 1, n, stdout) != n)
        return -1;
    fflush(stdout);
    return 0;
}
static int ota_frame_get(const uint8_t **p, uint32_t *n)
{
    port_poll();
    if (!frame_full)
        return 0;
    *p = frame;
    *n = frame_len;
    return 1;
}
static void ota_frame_done(void) { frame_full = 0; }
static uint32_t ota_now_ms(void)
{
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (uint32_t)(t.tv_sec * 1000 + t.tv_nsec / 1000000);
}
static void ota_idle(void)
{
    if (eof)
        exit(3);
    usleep(100);
}

/* ---- the flash */
static int st_erase(uint32_t off)
{
    if ((off & 0xFFFu) || off > NOR_SIZE - 0x1000u)
        return -1;
    memset(nor + off, 0xFF, 0x1000);
    return 0;
}
static int st_prog(uint32_t off, const void *p, uint32_t n)
{
    uint32_t i;
    if (off >= NOR_SIZE || n > NOR_SIZE - off)
        return -1;
    for (i = 0; i < n; i++)
        nor[off + i] &= ((const uint8_t *)p)[i];
    return 0;
}
static int st_read(uint32_t off, void *p, uint32_t n)
{
    memcpy(p, nor + off, n);
    return 0;
}
static int ota_erase(uint32_t off) { return off < 0xE0000u || off >= 0xE5000u ? -1 : st_erase(off); }
static int ota_prog(uint32_t off, const void *p, uint32_t n) { return off < 0xE0000u || off + n > 0xE5000u ? -1 : st_prog(off, p, n); }
static int ota_fread(uint32_t off, void *p, uint32_t n) { return st_read(off, p, n); }
static void ota_show(uint32_t step, int32_t code)
{
    if (step == 9)
        fprintf(stderr, "update failed %d\n", (int)code);
}
static void ota_commit(const uint8_t *parm)
{
    (void)parm;
    exit(0);
}
#include "../../base/bsp/chip/ota.c"

/* ---- the resource region, and what backup.c and storage.c give it */
#ifndef FM1B_RES_LEN
#define FM1B_RES_LEN (RES_SIZE - 32u - 0x620u)     /* (ldr_pipe.c's) */
#endif
#define FM1B_RES_BASE RES_BASE
#define FM1B_RES_CRC res_own
#define APP_RES_BASE RES_BASE
#define APP_RES_SECTORS (RES_SIZE / ST_SECTOR)
#define ST_SECTOR 0x1000u
#define PLAT_DATA_LO 0x97000u
#define PLAT_DATA_HI 0xE0000u
#define RS_OK_ADDR 0xC0000000u
#define RS_FAIL_ADDR 0xCF000000u
enum { RS_E_FETCH = 2, RS_E_ERASE = 7, RS_E_PROG = 8, RS_E_PLAYING = 10 };
static uint32_t res_own;
static uint8_t bu_buf[512], st_buf[256];
static const uint8_t *plat_data(uint32_t off) { return nor + off; }
static uint32_t st_crc32(const void *p, uint32_t n)
{
    const uint8_t *b = p;
    uint32_t c = 0xFFFFFFFFu, k;
    while (n--)
        for (c ^= *b++, k = 0; k < 8; k++)
            c = c & 1u ? 0xEDB88320u ^ (c >> 1) : c >> 1;
    return ~c;
}
static int rs_playing(void) { return 0; }
static void rs_begin(void) {}
static void rs_screen(const char *a, const char *b) { (void)a; (void)b; }
static void rs_show(uint32_t pct) { (void)pct; }
static int rs_fetch(uint32_t addr, uint8_t *dst, uint32_t n) { return ota_read(addr, dst, n); }
static int rs_note(uint32_t addr)
{
    uint8_t b[8];
    return ota_read(addr, b, 8);
}
#include "../../base/device/res.c"

static uint32_t armed = 1;
#ifdef OPEN_FIRMWARE
static void open_commands(uint32_t d)
{
    /* (its state is longer than what ota_send_msg sends at most) */
    static uint8_t state[6 + 47 + 1] = {0, 0x59, 49, 47, 0, 0, 'F', 'M', 'C', '1', 9, 0x5A, 0}, wire[2 + 2 * sizeof state] = {0xF0};
    uint8_t no = 1, s = 0;
    uint32_t i;
    if (d == 7u && ota_dec[2] == 49u) {
        for (i = 6; i < sizeof state - 1u; i++)
            s += state[i];
        state[i] = (uint8_t)~s;
        i = 1u + ota_pack7(state, sizeof state, wire + 1);
        wire[i++] = 0xF7;
        ota_wire_send(wire, i);
    }
    if (d == 7u + 38u && ota_dec[2] == 50u) {
        armed = ota_dec[6] == 1u && ota_dec[7] == state[6 + 5];
        no = !armed;
        ota_send_msg(50, &no, 1);
    }
}
#endif

int main(int argc, char **argv)
{
    static uint8_t head[32];
    int fd, begun;
    FILE *f;
    if (argc < 2 || (fd = open(argv[1], O_RDWR)) < 0)
        return 2;
    nor = mmap(0, NOR_SIZE, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
    if (nor == MAP_FAILED)
        return 2;
    if (argc > 2) {
        if (!(f = fopen(argv[2], "rb")) || fread(head, 1, sizeof head, f) != sizeof head || fclose(f))
            return 2;
        res_own = ota_rd32(head + 8);
    }
    ota_boot_cleanup();
    res_check();
#ifdef OPEN_FIRMWARE
    armed = 0;
#endif
    for (;;) {
        uint32_t d = ota_service();
        if (d == 15u && ota_dec[2] == RES_REQ)
            fprintf(stderr, "resources %d\n", res_rx(ota_rd32(ota_dec + 6), ota_rd32(ota_dec + 10), &begun));
#ifdef OPEN_FIRMWARE
        open_commands(d);
#endif
        if (ota_req && armed) {
            ota_req = 0;
            ota_session();
        }
        ota_idle();
    }
}
