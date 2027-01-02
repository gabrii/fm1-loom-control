/* SPDX-License-Identifier: MPL-2.0
 * For updater_pipe.c and base/bsp/tests/ldr_pipe.c, before all else in them (cc -include). Like the FM-1's USB port they hold
 * one message, and drop the next if that one wasn't taken yet. A program on a busy computer is late far more often than an
 * FM-1, and what it drops then is another message each time. So here the next one waits in the pipe. (What an install does
 * about a lost one is tested where the test says which: InstallerTest.kt, RealUpdateTest.kt) */
#include <sys/select.h>
#include <unistd.h>

/* no more than to the end of one message */
static ssize_t read_message(int fd, unsigned char *b, size_t most)
{
    size_t n = 0;
    while (n < most && read(fd, b + n, 1) == 1)
        if (b[n++] == 0xF7)
            break;
    return (ssize_t)n;
}
#define read(fd, b, most) read_message(fd, b, most)
#define select(n, r, w, e, t) (frame_full ? 0 : select(n, r, w, e, t))
