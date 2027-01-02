/* SPDX-License-Identifier: MPL-2.0 */
#pragma once
#include <stdint.h>
#ifdef __LP64__
#define PRI64_ "l"
#else
#define PRI64_ "ll"
#endif
#define PRIi32 "i"
#define PRIu32 "u"
#define PRIx32 "x"
#define PRIX32 "X"
#define PRIi64 PRI64_ "i"
#define PRIu64 PRI64_ "u"
#define PRIx64 PRI64_ "x"
#define PRIX64 PRI64_ "X"
