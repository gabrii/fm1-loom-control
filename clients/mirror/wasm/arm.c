/* SPDX-License-Identifier: MPL-2.0 */
/* What 32-bit ARM's compiler calls for 64 bits (its run-time ABI), which a C library isn't sure to have. Elsewhere they have names of their
 * own: tests/mirror/arm_check.c compares them with the compiler's */
#include <stdint.h>
#include <string.h>
#ifdef __arm__
#define ABI(name) __aeabi_##name
#pragma GCC visibility push(hidden)
#else
#define ABI(name) arm_##name
#endif
#define HIGH 4294967296.0
#define TOP_BITS 0xFFFFFFFFFFFFF800u                 /* (as many as a double has) */
/* (each half is exact, and so is what is rounded to float: what would be lost of it before that stays as its last bit) */
static double halves(uint64_t v) { return (double)(uint32_t)(v >> 32) * HIGH + (double)(uint32_t)v; }
static uint64_t jammed(uint64_t v) { return v >> 53 ? (v | ((v & ~TOP_BITS) + ~TOP_BITS)) & TOP_BITS : v; }
static uint64_t size_of(int64_t v) { return v < 0 ? 0u - (uint64_t)v : (uint64_t)v; }
double ABI(ul2d)(uint64_t v) { return halves(v); }
double ABI(l2d)(int64_t v) { return v < 0 ? -halves(size_of(v)) : halves((uint64_t)v); }
float ABI(ul2f)(uint64_t v) { return (float)halves(jammed(v)); }
float ABI(l2f)(int64_t v) { const float f = (float)halves(jammed(size_of(v))); return v < 0 ? -f : f; }
static uint64_t whole(double d)                      /* (wasm3 has looked that it fits) */
{
    const uint32_t hi = (uint32_t)(d / HIGH);
    return (uint64_t)hi << 32 | (uint32_t)(d - (double)hi * HIGH);
}
uint64_t ABI(d2ulz)(double d) { return whole(d); }
int64_t ABI(d2lz)(double d) { return d < 0 ? (int64_t)(0u - whole(-d)) : (int64_t)whole(d); }
uint64_t ABI(f2ulz)(float f) { return whole(f); }
int64_t ABI(f2lz)(float f) { return ABI(d2lz)(f); }
uint64_t ABI(llsl)(uint64_t v, int s)
{
    const uint32_t lo = (uint32_t)v, hi = (uint32_t)(v >> 32);
    const uint32_t up = s >= 32 ? lo << (s - 32) : s ? hi << s | lo >> (32 - s) : hi;
    return (uint64_t)up << 32 | (s >= 32 ? 0u : lo << s);
}
#ifdef __arm__
void ABI(memclr8)(void *d, size_t n) { memset(d, 0, n); }
#endif
/* the quotient, and the rest in *rest */
__attribute__((used)) static uint64_t divided(uint64_t a, uint64_t b, uint64_t *rest)
{
    uint64_t q = 0, r = 0;
    if (!((uint32_t)(a >> 32) | (uint32_t)(b >> 32)) && b) {
        *rest = (uint32_t)a % (uint32_t)b;
        return (uint32_t)a / (uint32_t)b;
    }
    for (int i = 0; i < 64; i++) {
        const int over = (int)(r >> 63);
        r = r << 1 | (a >> 63), a <<= 1, q <<= 1;
        if (over || r >= b)
            r -= b, q |= 1u;
    }
    *rest = r;
    return q;
}
__attribute__((used)) static int64_t divided_signed(int64_t a, int64_t b, int64_t *rest)
{
    uint64_t r;
    const uint64_t q = divided(size_of(a), size_of(b), &r);
    *rest = a < 0 ? (int64_t)(0u - r) : (int64_t)r;
    return (a < 0) != (b < 0) ? (int64_t)(0u - q) : (int64_t)q;
}
#ifdef __arm__                                       /* (both in registers, which C can't say) */
#define DIVMOD(name, by)                                                                                                       \
    __attribute__((naked)) void ABI(name)(void)                                                                                \
    {                                                                                                                          \
        __asm__("push {r6, lr}\n sub sp, #16\n add r6, sp, #8\n str r6, [sp]\n bl " #by "\n ldr r2, [sp, #8]\n ldr r3, [sp, #12]\n" \
                "add sp, #16\n pop {r6, pc}");                                                                                \
    }
DIVMOD(uldivmod, divided)
DIVMOD(ldivmod, divided_signed)
#else
uint64_t arm_div(uint64_t a, uint64_t b, uint64_t *rest) { return divided(a, b, rest); }
int64_t arm_div_signed(int64_t a, int64_t b, int64_t *rest) { return divided_signed(a, b, rest); }
#endif
