/* SPDX-License-Identifier: MPL-2.0 */
#pragma once
int *__errno(void);
#define errno (*__errno())
#define ERANGE 34
