/* SPDX-License-Identifier: MPL-2.0 */
#pragma once
#include <stddef.h>
void *memcpy(void *restrict, const void *restrict, size_t), *memmove(void *, const void *, size_t), *memset(void *, int, size_t);
int memcmp(const void *, const void *, size_t), strcmp(const char *, const char *), strncmp(const char *, const char *, size_t);
size_t strlen(const char *);
