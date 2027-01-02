/* SPDX-License-Identifier: MPL-2.0 */
#include <stdlib.h>
#include <string.h>
#include "wasm3.h"
#include "wcore.h"
#define LIST_MAX 24576                               /* core/gfx_list.h GL_MAX */
#define IO 256                                       /* core/api.h mir_io */
#define STACK (64 * 1024)                            /* wasm3's own, for the calls in one another */
#define LEFT (-2)                                    /* a trap */
#ifndef WCORE_GAS
#define WCORE_GAS 0                                  /* (the tests: the most that a call may run, in wasm3's gas. In the apps 0, no limit and
                                                      * no count, which would take a sixth of the time: the file is one of ours) */
#endif
struct wcore {
    IM3Environment env;
    IM3Runtime rt;
    IM3Module mod;
    IM3Function reset, feed, frame, list, ask, io, left, waits;
    uint32_t io_at;
    int dead;
    uint8_t *file;                                   /* (read from as long as it runs) */
};
/* n bytes of the core's memory at a place that it names: 0 outside of it */
static uint8_t *at(wcore_t *w, uint32_t a, uint32_t n)
{
    size_t size = 0;
    uint8_t *const m = m3_GetMemory(w->mod, &size, 0);
    return m && a <= size && n <= size - a ? m + a : 0;
}
static int call(wcore_t *w, IM3Function f, uint32_t n, uint32_t a, uint32_t b, uint32_t c)
{
    const void *args[3] = {&a, &b, &c};
    int32_t v = 0;
    const void *ret[1] = {&v};
    if (w->dead)
        return -1;
#if WCORE_GAS
    m3_SetGasLimit(w->rt, WCORE_GAS);
#endif
    const M3Result bad = m3_Call(f, n, args);
    if (bad && !strncmp(bad, "[trap]", 6) && bad != m3Err_trapOutOfGas && bad != m3Err_trapStackOverflow)
        return LEFT;
    if (bad || (m3_GetRetCount(f) && m3_GetResults(f, 1, ret)))
        w->dead = 1;
    return w->dead || v < 0 ? -1 : v;
}
static int must(wcore_t *w, int v)                   /* (only a frame may be left) */
{
    w->dead |= v == LEFT;
    return v == LEFT ? -1 : v;
}
wcore_t *wcore_open(const uint8_t *file, size_t n)
{
    wcore_t *const w = calloc(1, sizeof *w);
    IM3Module m = 0;
    if (!w || !(w->file = malloc(n)) || !(w->env = m3_NewEnvironment()) || !(w->rt = m3_NewRuntime(w->env, STACK, 0)))
        goto no;
    memcpy(w->file, file, n);
#if WCORE_GAS
    m3_SetGasLimit(w->rt, WCORE_GAS);
#endif
    if (m3_ParseModule(w->env, &m, w->file, (uint32_t)n))
        goto no;
    if (m3_LoadModule(w->rt, m)) {
        m3_FreeModule(m);
        goto no;
    }
    w->mod = m;
    const struct { const char *name; IM3Function *f; uint8_t args, rets; } F[] = {
        {"mir_reset", &w->reset, 0, 0}, {"mir_feed", &w->feed, 3, 1}, {"mir_frame", &w->frame, 1, 1}, {"mir_list", &w->list, 0, 1},
        {"mir_ask", &w->ask, 1, 1}, {"mir_io", &w->io, 0, 1}, {"mir_left", &w->left, 0, 1}, {"mir_waits", &w->waits, 0, 1}};
    for (size_t i = 0; i < sizeof F / sizeof F[0]; i++) {
        if (m3_FindFunction(F[i].f, w->rt, F[i].name) || m3_GetArgCount(*F[i].f) != F[i].args || m3_GetRetCount(*F[i].f) != F[i].rets)
            goto no;
        for (uint32_t k = 0; k < F[i].args; k++)
            if (m3_GetArgType(*F[i].f, k) != c_m3Type_i32)
                goto no;
        if (F[i].rets && m3_GetRetType(*F[i].f, 0) != c_m3Type_i32)
            goto no;
    }
    w->io_at = (uint32_t)must(w, call(w, w->io, 0, 0, 0, 0));
    if (!w->dead && at(w, w->io_at, IO))
        return w;
no:
    wcore_close(w);
    return 0;
}
void wcore_close(wcore_t *w)
{
    if (!w)
        return;
    if (w->rt)
        m3_FreeRuntime(w->rt);
    if (w->env)
        m3_FreeEnvironment(w->env);
    free(w->file), free(w);
}
void wcore_reset(wcore_t *w) { must(w, call(w, w->reset, 0, 0, 0, 0)); }
int wcore_feed(wcore_t *w, int msg, const uint8_t *body, int n)
{
    uint8_t *const io = at(w, w->io_at, IO);
    if (!io || n < 0)
        return -1;
    n = n < IO ? n : IO;
    memcpy(io, body, (size_t)n);
    return must(w, call(w, w->feed, 3, (uint32_t)msg, w->io_at, (uint32_t)n));
}
int wcore_frame(wcore_t *w, uint32_t ms, const int16_t **list)
{
    int n = call(w, w->frame, 1, ms, 0, 0);
    if (n == LEFT)                                   /* (halfway: core/guard.h) */
        n = must(w, call(w, w->left, 0, 0, 0, 0));
    w->dead |= n < 0;
    if (n <= 0)
        return n;
    const int l = n <= LIST_MAX ? must(w, call(w, w->list, 0, 0, 0, 0)) : -1;
    *list = l < 0 ? 0 : (const int16_t *)at(w, (uint32_t)l, (uint32_t)n * 2u);
    w->dead |= !*list;
    return w->dead ? -1 : n;
}
int wcore_ask(wcore_t *w, uint8_t out[16])
{
    const int n = must(w, call(w, w->ask, 1, w->io_at, 0, 0));
    const uint8_t *const io = at(w, w->io_at, 16);
    w->dead |= n < 0 || n > 16 || !io;
    if (w->dead)
        return -1;
    memcpy(out, io, 16);
    return n;
}
int wcore_waits(wcore_t *w) { return must(w, call(w, w->waits, 0, 0, 0, 0)); }
