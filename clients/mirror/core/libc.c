/* SPDX-License-Identifier: MPL-2.0 */
/* What the compiler itself calls of the C library (a struct copied, cleared), for the targets built without one (the
 * browser, Android). The code's own copies: trace.h */
#include <stddef.h>
#include <stdint.h>
#define FN __attribute__((used, visibility("hidden"), no_builtin))
#undef memcpy
#undef memmove
#undef memcmp
#ifdef __wasm_bulk_memory__
FN void *memmove(void *d, const void *s, size_t n)
{
    __asm__ volatile("local.get %0\n local.get %1\n local.get %2\n memory.copy 0, 0" : : "r"(d), "r"(s), "r"(n) : "memory");
    return d;
}
FN void *memset(void *d, int c, size_t n)
{
    __asm__ volatile("local.get %0\n local.get %1\n local.get %2\n memory.fill 0" : : "r"(d), "r"(c), "r"(n) : "memory");
    return d;
}
#else
FN void *memmove(void *d, const void *s, size_t n)
{
    uint8_t *o = d;
    const uint8_t *p = s;
    if (o <= p)
        for (size_t i = 0; i < n; i++)
            o[i] = p[i];
    else
        while (n--)
            o[n] = p[n];
    return d;
}
#endif
FN void *memcpy(void *restrict d, const void *restrict s, size_t n) { return memmove(d, s, n); }
#ifndef __wasm_bulk_memory__
FN void *memset(void *d, int c, size_t n)
{
    for (uint8_t *o = d; n--; )
        *o++ = (uint8_t)c;
    return d;
}
#endif
FN int memcmp(const void *a, const void *b, size_t n)
{
    const uint8_t *p = a, *q = b;
    for (; n--; p++, q++)
        if (*p != *q)
            return *p - *q;
    return 0;
}
#if defined(__arm__)                                 /* (what 32-bit ARM's compiler calls instead: its run-time ABI) */
#define SAME(name, of) __typeof__(of) name __attribute__((used, visibility("hidden"), alias(#of)))
FN void __aeabi_memset(void *d, size_t n, int c) { memset(d, c, n); }
FN void __aeabi_memclr(void *d, size_t n) { memset(d, 0, n); }
SAME(__aeabi_memcpy, memcpy);
SAME(__aeabi_memcpy4, memcpy);
SAME(__aeabi_memcpy8, memcpy);
SAME(__aeabi_memmove, memmove);
SAME(__aeabi_memmove4, memmove);
SAME(__aeabi_memmove8, memmove);
SAME(__aeabi_memset4, __aeabi_memset);
SAME(__aeabi_memset8, __aeabi_memset);
SAME(__aeabi_memclr4, __aeabi_memclr);
SAME(__aeabi_memclr8, __aeabi_memclr);
/* 64 bits shifted, in halves */
#define PAIR(lo, hi) ((uint64_t)(uint32_t)(hi) << 32 | (uint32_t)(lo))
FN uint64_t __aeabi_llsl(uint64_t v, int s)
{
    const uint32_t lo = (uint32_t)v, hi = ((const uint32_t *)&v)[1];
    return s >= 32 ? PAIR(0, lo << (s - 32)) : s ? PAIR(lo << s, hi << s | lo >> (32 - s)) : v;
}
FN uint64_t __aeabi_llsr(uint64_t v, int s)
{
    const uint32_t lo = (uint32_t)v, hi = ((const uint32_t *)&v)[1];
    return s >= 32 ? PAIR(hi >> (s - 32), 0) : s ? PAIR(lo >> s | hi << (32 - s), hi >> s) : v;
}
FN int64_t __aeabi_lasr(int64_t v, int s)
{
    const uint32_t lo = (uint32_t)v;
    const int32_t hi = ((const int32_t *)&v)[1];
    return (int64_t)(s >= 32 ? PAIR(hi >> (s - 32), hi >> 31) : s ? PAIR(lo >> s | (uint32_t)hi << (32 - s), hi >> s) : (uint64_t)v);
}
#endif
