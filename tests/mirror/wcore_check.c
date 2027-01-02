/* SPDX-License-Identifier: MPL-2.0 */
/* wcore_check CORE.wasm RECORDING...: a release's core in the interpreter that the apps have for it (clients/mirror/wasm). First files that
 * are no core, damaged ones, and cores that never end, fall over or read elsewhere: each call has to come back, on a stack as small as an
 * iPhone's queue has. Then what replay.mjs does for the browser: every list and request as the native core's.
 * Prints: frames, lists that differ, requests that differ, the mean time of a frame (us) */
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include "wcore.h"
static int failed;
static const char *const *args;
#define CHECK(ok, ...) if (!(ok)) fprintf(stderr, "  the interpreter: " __VA_ARGS__), fputc('\n', stderr), failed = 1
static uint8_t *slurp(const char *path, size_t *n)
{
    FILE *const f = fopen(path, "rb");
    if (!f)
        fprintf(stderr, "no %s\n", path), exit(2);
    fseek(f, 0, SEEK_END), *n = (size_t)ftell(f), fseek(f, 0, SEEK_SET);
    uint8_t *const b = malloc(*n + 1);
    *n = fread(b, 1, *n, f);
    fclose(f);
    return b;
}
/* a module with the eight functions, whose mir_frame has the given body */
static size_t made(uint8_t *o, const uint8_t *body, size_t nb)
{
    static const char *const N[] = {"mir_reset", "mir_feed", "mir_frame", "mir_list", "mir_ask", "mir_io", "mir_left", "mir_waits"};
    static const uint8_t T[] = {0, 1, 2, 3, 2, 3, 3, 3};
    static const uint8_t types[] = {1, 20, 4, 0x60, 0, 0, 0x60, 3, 0x7f, 0x7f, 0x7f, 1, 0x7f, 0x60, 1, 0x7f, 1, 0x7f, 0x60, 0, 1, 0x7f};
    uint8_t *p = o, *s;
    memcpy(p, "\0asm\1\0\0\0", 8), p += 8;
    memcpy(p, types, sizeof types), p += sizeof types;
    *p++ = 3, *p++ = 9, *p++ = 8;
    memcpy(p, T, 8), p += 8;
    memcpy(p, "\5\3\1\0\1", 5), p += 5;              /* (64 KB of memory) */
    *p++ = 7, s = p++, *p++ = 8;
    for (int i = 0; i < 8; i++) {
        const size_t l = strlen(N[i]);
        *p++ = (uint8_t)l, memcpy(p, N[i], l), p += l, *p++ = 0, *p++ = (uint8_t)i;
    }
    *s = (uint8_t)(p - s - 1);
    *p++ = 10, s = p++, *p++ = 8;
    for (int i = 0; i < 8; i++)
        if (i == 2)
            *p++ = (uint8_t)(nb + 1), *p++ = 0, memcpy(p, body, nb), p += nb;
        else if (!T[i])
            memcpy(p, "\2\0\x0b", 3), p += 3;
        else
            memcpy(p, "\4\0\x41\0\x0b", 5), p += 5;
    *s = (uint8_t)(p - s - 1);
    return (size_t)(p - o);
}
/* wants: its frame's answer. After -1 nothing runs any more */
static void odd(const char *what, int wants, const uint8_t *body, size_t n)
{
    uint8_t m[512], out[16];
    const int16_t *l = 0;
    wcore_t *const w = wcore_open(m, made(m, body, n));
    CHECK(w, "%s: not opened", what);
    if (!w)
        return;
    const int a = wcore_frame(w, 16, &l), b = wcore_frame(w, 32, &l);
    CHECK(a == wants && b == wants, "%s: %d, then %d", what, a, b);
    CHECK(wants < 0 ? wcore_waits(w) == -1 && wcore_ask(w, out) == -1 : !wcore_waits(w), "%s: what came after", what);
    wcore_close(w);
}
static uint32_t word(const uint8_t *b, size_t *i) { uint32_t v; memcpy(&v, b + *i, 4); *i += 4; return v; }
static void replay(const uint8_t *file, size_t n, const char *path, double count[4])
{
    size_t len, i = 0;
    uint8_t *const b = slurp(path, &len), out[16];
    const int16_t *list = 0;
    wcore_t *const w = wcore_open(file, n);
    int said = 0;
    CHECK(w, "the core: not opened");
    while (w && i < len) {
        const uint32_t kind = word(b, &i), ms = word(b, &i);
        if (kind == 1) {                             /* (the app links) */
            wcore_reset(w), wcore_frame(w, ms, &list);
            continue;
        }
        const size_t end = word(b, &i) + i;
        struct timespec t0, t1;
        clock_gettime(CLOCK_MONOTONIC, &t0);
        while (i < end) {
            const uint8_t *const stop = memchr(b + i, 0xF7, len - i);
            const size_t l = (size_t)(stop - b) - i;
            if (l > 6 && b[i + 1] == 0x7D && memchr("\x42\x4B\x4C\x57\x58", b[i + 5], 5))    /* (replay.mjs SENT) */
                wcore_feed(w, b[i + 5], b + i + 6, (int)l - 6);
            i += l + 1;
        }
        const int words = wcore_frame(w, ms, &list);
        clock_gettime(CLOCK_MONOTONIC, &t1);
        count[3] += (double)(t1.tv_sec - t0.tv_sec) * 1e6 + (double)(t1.tv_nsec - t0.tv_nsec) / 1e3;
        count[0]++;
        uint32_t hash = 2166136261u;
        for (int k = 0; k < words * 2; k++)
            hash = (hash ^ ((const uint8_t *)list)[k]) * 16777619u;
        const uint32_t its = word(b, &i), its_hash = word(b, &i);
        if (its != (uint32_t)words || its_hash != hash) {
            count[1]++;
            if (!said++)
                fprintf(stderr, "  %s: another list at %u ms in the interpreter\n", path, ms);
        }
        for (uint32_t k; (k = word(b, &i)); i += k)
            count[2] += wcore_ask(w, out) != (int)k || memcmp(out, b + i, k);
        count[2] += wcore_ask(w, out) != 0;
    }
    wcore_close(w), free(b);
}
static void *all(void *none)
{
    size_t n;
    uint8_t *const file = slurp(args[1], &n), *const m = malloc(n);
    double count[4] = {0};
    wcore_t *w = wcore_open(file, n);
    CHECK(w, "the core: not opened");
    wcore_close(w);
    for (size_t k = 0; k < n; k += n / 50)
        CHECK(!wcore_open(file, k), "the first %zu bytes of it: opened", k);
    CHECK(!wcore_open((const uint8_t *)"<html>not found</html>", 22), "a page: opened");
    srand(1);
#ifdef WCORE_GAS                                     /* (without a limit one that turns in circles would) */
    for (int i = 0; i < 1000; i++) {                 /* (bytes turned at random: it may open, and then has to come back from each call) */
        memcpy(m, file, n);
        for (int k = 0; k < 1 + i % 8; k++)
            m[(size_t)(((unsigned)rand() << 8) ^ (unsigned)rand()) % n] ^= (uint8_t)(1 + rand() % 255);
        if ((w = wcore_open(m, n))) {
            const int16_t *l = 0;
            wcore_reset(w), wcore_feed(w, 0x58, (const uint8_t[9]){0}, 9);
            for (uint32_t k = 0; k < 4; k++)
                wcore_frame(w, 16u * k, &l);
            wcore_close(w);
        }
    }
    odd("a frame with no end", -1, (const uint8_t[]){0x03, 0x40, 0x0c, 0, 0x0b, 0x41, 0, 0x0b}, 8);
#endif
    odd("a frame that calls itself for ever", -1, (const uint8_t[]){0x20, 0, 0x10, 2, 0x0b}, 5);
    odd("a frame that reads past its memory", 0, (const uint8_t[]){0x41, 0x7f, 0x28, 2, 0, 0x0b}, 6);    /* (left halfway) */
    odd("a frame that divides by 0", 0, (const uint8_t[]){0x41, 1, 0x41, 0, 0x6d, 0x0b}, 6);
    odd("a list longer than any is", -1, (const uint8_t[]){0x41, 0xff, 0xff, 0xff, 0x07, 0x0b}, 6);
    odd("an answer that is none", -1, (const uint8_t[]){0x41, 0x7b, 0x0b}, 3);
    for (const char *const *r = args + 2; *r; r++)
        replay(file, n, *r, count);
    printf("%.0f %.0f %.0f %.1f\n", count[0], count[1], count[2], count[3] / (count[0] + !count[0]));
    free(file), free(m);
    return none;
}
int main(int n, char **v)
{
    pthread_attr_t a;
    pthread_t t;
    if (n < 2)
        return 2;
    args = (const char *const *)v;
    pthread_attr_init(&a), pthread_attr_setstacksize(&a, 512 * 1024);
    return pthread_create(&t, &a, all, 0) || pthread_join(t, 0) || failed;
}
