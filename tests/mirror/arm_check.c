/* SPDX-License-Identifier: MPL-2.0 */
/* clients/mirror/wasm/arm.c, which only a phone of 32 bits calls, against this computer's own: run.py builds and runs it. */
#include <stdio.h>
#include <stdlib.h>
#include "../../clients/mirror/wasm/arm.c"
static uint64_t seed = 1;
static uint64_t any(void)                            /* (of each length, and next to what is round) */
{
    seed = seed * 6364136223846793005u + 1442695040888963407u;
    const uint64_t v = seed ^ seed >> 29, n = seed >> 58;
    return (v >> n) + (seed >> 40 & 1u ? (1ull << (63u - n)) + (seed >> 41 & 3u) - 1u : 0u);
}
#define SAME(what, a, b) if ((a) != (b)) printf("FAIL %s of %llx and %llx\n", what, (long long)x, (long long)y), bad++
int main(void)
{
    int bad = 0;
    for (int i = 0; i < 4000000 && bad < 10; i++) {
        const uint64_t x = any(), y = any();
        const int64_t sx = (int64_t)x, sy = (int64_t)y;
        uint64_t r;
        int64_t sr;
        SAME("ul2d", arm_ul2d(x), (double)x);
        SAME("l2d", arm_l2d(sx), (double)sx);
        SAME("ul2f", arm_ul2f(x), (float)x);
        SAME("l2f", arm_l2f(sx), (float)sx);
        const double d = (double)(x >> 1) / (double)(1u << (y & 15u));
        SAME("d2ulz", arm_d2ulz(d), (uint64_t)d);
        if ((float)d < 0x1p63f) {
            SAME("d2lz", arm_d2lz(-d), (int64_t)-d);
            SAME("f2ulz", arm_f2ulz((float)d), (uint64_t)(float)d);
            SAME("f2lz", arm_f2lz((float)-d), (int64_t)(float)-d);
        }
        SAME("llsl", arm_llsl(x, (int)(y & 63u)), x << (y & 63u));
        if (y) {
            SAME("a quotient", arm_div(x, y, &r), x / y);
            SAME("a rest", r, x % y);
            if (!(sx == INT64_MIN && sy == -1)) {
                SAME("a signed quotient", arm_div_signed(sx, sy, &sr), sx / sy);
                SAME("a signed rest", sr, sx % sy);
            }
        }
    }
    return printf("%s\n", bad ? "FAIL: arm.c" : "ok: what 32-bit ARM's compiler calls for 64 bits"), bad != 0;
}
