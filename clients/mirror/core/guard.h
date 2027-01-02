/* SPDX-License-Identifier: MPL-2.0 */
/* A frame left halfway. The values come one message after another, so for a moment a page can have some that never were
 * together on the FM-1 (a track that is another now, with the pattern of the one before), and its code, which trusts them,
 * would read far outside of a table: the end of the app. The core sees the address of each read before it is made
 * (api.c read_at), so one outside of the core's own memory, or a loop that finds no end, has the frame left where it is:
 * nothing of it is shown, and the next one draws again.
 * A text without an end is written past its place on the stack: the compiler checks for that as a function returns
 * (-fstack-protector-strong), and the frame is left then too.
 *   MIR_MARK()   0 now, and 1 when mir_leave comes back to it (a browser: never. The call traps, which JavaScript
 *                catches, and calls mir_left: core/api.h)
 *   mir_mine(a)  is a in the core's memory: its image (code, constants, data) or the stack since the frame began */
#pragma once
static uint8_t tracing;                              /* the pages are drawing */
static uintptr_t stack_top;
#if defined __wasm__
extern char __heap_base[];
#define IMAGE_LO 16u
#define MIR_OWN(a) ((a) < place_lo && (a) >= IMAGE_LO)   /* (the stack, constants) */
extern char __global_base[];
#define SEEN_LO ((uintptr_t)__global_base)
#define IMAGE_HI ((uintptr_t)__heap_base)            /* (constants, data and the stack) */
#define MIR_MARK() 0
#define mir_leave() __builtin_trap()
static uint32_t wasm_sp;                             /* (a trap leaves it where it was) */
#define SP_SAVE() __asm__ volatile("global.get __stack_pointer\n\tlocal.set %0" : "=r"(wasm_sp))
#define SP_BACK() __asm__ volatile("local.get %0\n\tglobal.set __stack_pointer" : : "r"(wasm_sp))
#else
#define SP_SAVE() ((void)0)
#ifdef __APPLE__
extern const char image_lo[] __asm("segment$start$__TEXT"), image_hi[] __asm("segment$end$__DATA");
#else
extern const char image_lo[] __asm("__ehdr_start") __attribute__((visibility("hidden")));
extern const char image_hi[] __asm("_end") __attribute__((visibility("hidden")));
#endif
#define IMAGE_LO ((uintptr_t)image_lo)
#define MIR_OWN(a) ((a) - IMAGE_LO < place_lo - IMAGE_LO)   /* (constants, and data before the FM-1's) */
#define SEEN_LO place_lo
#define IMAGE_HI ((uintptr_t)image_hi)
/* the registers that a call keeps, the stack and the way back */
#if defined __aarch64__
#define REGS 22
#define SAVE "stp x19, x20, [x0]\n stp x21, x22, [x0, #16]\n stp x23, x24, [x0, #32]\n stp x25, x26, [x0, #48]\n" \
             "stp x27, x28, [x0, #64]\n stp x29, x30, [x0, #80]\n mov x9, sp\n str x9, [x0, #96]\n" \
             "stp d8, d9, [x0, #112]\n stp d10, d11, [x0, #128]\n stp d12, d13, [x0, #144]\n stp d14, d15, [x0, #160]\n" \
             "mov w0, #0\n ret"
#define BACK "ldp x19, x20, [x0]\n ldp x21, x22, [x0, #16]\n ldp x23, x24, [x0, #32]\n ldp x25, x26, [x0, #48]\n" \
             "ldp x27, x28, [x0, #64]\n ldp x29, x30, [x0, #80]\n ldr x9, [x0, #96]\n mov sp, x9\n" \
             "ldp d8, d9, [x0, #112]\n ldp d10, d11, [x0, #128]\n ldp d12, d13, [x0, #144]\n ldp d14, d15, [x0, #160]\n" \
             "mov w0, #1\n ret"
#elif defined __x86_64__
#define REGS 8
#define SAVE "movq %rbx, (%rdi)\n movq %rbp, 8(%rdi)\n movq %r12, 16(%rdi)\n movq %r13, 24(%rdi)\n movq %r14, 32(%rdi)\n" \
             "movq %r15, 40(%rdi)\n leaq 8(%rsp), %rdx\n movq %rdx, 48(%rdi)\n movq (%rsp), %rdx\n movq %rdx, 56(%rdi)\n" \
             "xorl %eax, %eax\n ret"
#define BACK "movq (%rdi), %rbx\n movq 8(%rdi), %rbp\n movq 16(%rdi), %r12\n movq 24(%rdi), %r13\n movq 32(%rdi), %r14\n" \
             "movq 40(%rdi), %r15\n movq 48(%rdi), %rsp\n movl $1, %eax\n jmpq *56(%rdi)"
#elif defined __arm__
#define REGS 26
#define SAVE "mov r12, sp\n stmia r0!, {r4-r11, r12, lr}\n vstmia r0, {d8-d15}\n movs r0, #0\n bx lr"
#define BACK "ldmia r0!, {r4-r11, r12, lr}\n mov sp, r12\n vldmia r0, {d8-d15}\n movs r0, #1\n bx lr"
#else
#error "guard.h: this processor's registers"
#endif
static uintptr_t mark[REGS];
__attribute__((naked, noinline, used, returns_twice)) static int mark_set(uintptr_t *r) { __asm__(SAVE); }
__attribute__((naked, noinline, used, noreturn)) static void mark_back(uintptr_t *r) { __asm__(BACK); }
#define MIR_MARK() mark_set(mark)
#define mir_leave() mark_back(mark)
#endif
__attribute__((used, visibility("hidden"))) uintptr_t __stack_chk_guard = (uintptr_t)0x5A00C3E1964DB287ull;
__attribute__((used, visibility("hidden"), noreturn, no_sanitize("coverage"))) void __stack_chk_fail(void)
{
    if (!tracing)                                    /* (no frame to leave) */
        __builtin_trap();
    mir_leave();
}
__attribute__((no_sanitize("coverage"))) static inline int mir_mine(uintptr_t a)
{
    const uintptr_t here = (uintptr_t)__builtin_frame_address(0);
    return a - IMAGE_LO < IMAGE_HI - IMAGE_LO || a - here < stack_top - here;
}
