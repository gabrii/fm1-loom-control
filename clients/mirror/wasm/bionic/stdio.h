/* SPDX-License-Identifier: MPL-2.0 */
#pragma once
#include <stdarg.h>
#include <stddef.h>
typedef struct __sFILE FILE;
extern FILE *stdout, *stderr;
int printf(const char *, ...), fprintf(FILE *, const char *, ...), snprintf(char *, size_t, const char *, ...);
int vsnprintf(char *, size_t, const char *, va_list);
/* (m3_host.h's reading of a file, which nothing calls) */
enum { SEEK_SET, SEEK_CUR, SEEK_END };
FILE *fopen(const char *, const char *);
int fseek(FILE *, long, int), fclose(FILE *);
long ftell(FILE *);
size_t fread(void *, size_t, size_t, FILE *);
