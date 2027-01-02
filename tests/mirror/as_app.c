/* SPDX-License-Identifier: MPL-2.0 */
/* as_app CORE (SIM.rec NEW.rec ONE.rec)...: the simulator's recordings (record.py), whose lists are the tests' build's, with the lists
 * and the requests of the core that the apps have. NEW: each scenario in a core of its own, as the simulator had it, whose requests have
 * to be the same. ONE: all of them in one core, one after another, as links in the app: it keeps the last one's picture. The files too.
 * Prints for each: scenarios, frames, requests in NEW that aren't as the simulator's */
#include <dlfcn.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/wait.h>
#include <unistd.h>
#include "api.h"
static const mir_core_t *core;
static uint8_t *b;
static size_t size;
static int *differ, *frames;                         /* (shared with each scenario's own process) */
static void slurp(const char *path)
{
    FILE *const f = fopen(path, "rb");
    if (!f)
        fprintf(stderr, "as_app: no %s\n", path), exit(2);
    fseek(f, 0, SEEK_END), size = (size_t)ftell(f), rewind(f);
    free(b), b = malloc(size);
    if (fread(b, 1, size, f) != size)
        exit(2);
    fclose(f);
}
static uint32_t word(size_t *i) { uint32_t w; memcpy(&w, b + *i, 4), *i += 4; return w; }
static void put(FILE *f, uint32_t w) { fwrite(&w, 4, 1, f); }
static void play(size_t i, size_t end, FILE *f)
{
    while (i < end) {
        const uint32_t kind = word(&i), ms = word(&i);
        put(f, kind), put(f, ms);
        if (kind == 1u) {
            core->reset(), core->frame(ms);
            continue;
        }
        const uint32_t n = word(&i);
        put(f, n), fwrite(b + i, 1, n, f);
        for (const size_t stop = i + n; i < stop;) {
            size_t e = i;
            while (b[e] != 0xF7)
                e++;
            const int msg = b[i + 5];
            if (e - i > 6 && b[i + 1] == 0x7D && (msg == 0x42 || msg == 0x4B || msg == 0x4C || msg == 0x57 || msg == 0x58))
                core->feed(msg, b + i + 6, (int)(e - i) - 6);
            i = e + 1;
        }
        const int words = core->frame(ms);
        const uint8_t *const l = (const uint8_t *)core->list();
        uint32_t h = 2166136261u;
        for (int k = 0; k < words * 2; k++)
            h = (h ^ l[k]) * 16777619u;
        put(f, (uint32_t)words), put(f, h), i += 8, ++*frames;
        uint8_t out[16];
        for (int k, more = 1; (k = core->ask(out)) | more;) {
            const uint32_t was = more ? word(&i) : 0u;
            *differ += was != (uint32_t)k || memcmp(out, b + i, was);
            i += was, more = was != 0u;
            if (k)
                put(f, (uint32_t)k), fwrite(out, 1, (size_t)k, f);
        }
        put(f, 0);
    }
}
static void with_length(FILE *f, size_t i, size_t end)
{
    const long at = ftell(f);
    put(f, 0), play(i, end, f);
    const long now = ftell(f);
    fseek(f, at, SEEK_SET), put(f, (uint32_t)(now - at - 4)), fseek(f, now, SEEK_SET);
}
int main(int n, char **v)
{
    void *const so = n > 4 && n % 3 == 2 ? dlopen(v[1], RTLD_NOW) : 0;
    if (!so)
        return fprintf(stderr, "as_app: %s\n", n > 1 ? dlerror() : "CORE (SIM.rec NEW.rec ONE.rec)..."), 2;
    core = dlsym(so, "mir_std");
    if (!core)
        core = dlsym(so, "mir_card");
    differ = mmap(0, 8, PROT_READ | PROT_WRITE, MAP_ANON | MAP_SHARED, -1, 0), frames = differ + 1;
    for (int k = 2; k < n; k += 3) {
        int count = *frames = *differ = 0;
        FILE *const f = fopen(v[k + 1], "wb");
        slurp(v[k]);
        for (size_t i = 0; i < size; count++) {
            const size_t len = word(&i);
            fflush(f);
            const pid_t its = fork();                /* (this process's core stays untouched) */
            if (!its)
                with_length(f, i, i + len), fclose(f), _exit(0);
            int how;
            if (waitpid(its, &how, 0) != its || how)
                return fprintf(stderr, "as_app: scenario %d: %d\n", count, how), 1;
            fseek(f, 0, SEEK_END), i += len;
        }
        fclose(f);
        printf("%d %d %d\n", count, *frames, *differ);
    }
    for (int k = 2; k < n; k += 3) {
        FILE *const f = fopen(v[k + 2], "wb");
        slurp(v[k]);
        for (size_t i = 0; i < size;) {
            const size_t len = word(&i);
            with_length(f, i, i + len), i += len;
        }
        fclose(f);
    }
    return 0;
}
