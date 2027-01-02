/* SPDX-License-Identifier: MPL-2.0 */
/* Android's C library as far as wasm3 and wcore.c need it: there is no NDK (../../build.py, BIONIC) */
#pragma once
#define assert(x) ((void)0)
#define static_assert _Static_assert
