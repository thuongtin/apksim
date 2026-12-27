// A library that takes its own faults, as Go and crash reporters do: its SIGSEGV and SIGBUS handlers step over the
// instruction that faulted. And one mprotect that starts below its own code, as one of a whole image does. For scripts/native-far-check.sh, which runs it through the translator (--translate-library).
#include <signal.h>
#include <stdint.h>
#include <string.h>
#include <sys/mman.h>
#include <ucontext.h>

static volatile int taken;
static volatile uint64_t seen_sp, seen_x18;

static void step_over(int sig, siginfo_t *info, void *context) {
  (void)info;
  taken = sig;
  ucontext_t *u = context;
  seen_sp = u->uc_mcontext.sp, seen_x18 = u->uc_mcontext.regs[18];
  if (seen_x18 == 8) u->uc_mcontext.regs[18] = 5;
  u->uc_mcontext.pc += 4;
}

static int take_faults(void) {
  static char stack[1 << 16];
  stack_t s = {.ss_sp = stack, .ss_size = sizeof stack};
  struct sigaction sa;
  memset(&sa, 0, sizeof sa);
  sa.sa_sigaction = step_over;
  sa.sa_flags = SA_SIGINFO | SA_ONSTACK;
  return sigaltstack(&s, NULL) || sigaction(SIGSEGV, &sa, NULL) || sigaction(SIGBUS, &sa, NULL);
}

// The signal the handler was given for a fault: a write to a page that may only be read, or a read of address 0.
int fault(int write) {
  char *page = mmap(NULL, 16384, PROT_READ, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
  if (take_faults() || page == MAP_FAILED) return -1;
  taken = 0;
  if (write) __asm__ volatile("str xzr, [%0]" : : "r"(page) : "memory");
  else __asm__ volatile("ldr xzr, [%0]" : : "r"(0L) : "memory");
  return taken;
}

// A fault on an instruction that names x18, which the translator rewrites around two registers of its own (x8 and x9
// here). The handler must be given this code's sp and x18, and what it puts in x18 must be there after. out: sp before,
// x8, x9, x18 and sp after.
void x18_fault(uint64_t *out) __attribute__((visibility("hidden")));
__asm__(".text\n.hidden x18_fault\n.type x18_fault, %function\nx18_fault:\n"
        "  mov x5, x18\n  mov x8, #1\n  mov x9, #2\n  mov x18, #8\n  mov x2, sp\n  str x2, [x0]\n"
        "  ldr x1, [x18]\n"
        "  mov x3, sp\n  stp x8, x9, [x0, #8]\n  stp x18, x3, [x0, #24]\n  mov x18, x5\n  ret\n"
        ".size x18_fault, . - x18_fault\n");
int x18(void) {
  uint64_t out[5] = {0};
  if (take_faults()) return -1;
  x18_fault(out);
  return (seen_sp != out[0]) | (seen_x18 != 8) << 1 | (out[1] != 1 || out[2] != 2) << 2 | (out[3] != 5) << 3 | (out[4] != out[0]) << 4;
}

// Asks for read and execute from the start of the image to the end of fault()'s page. The image's start, or NULL.
extern char __ehdr_start[] __attribute__((visibility("hidden")));
char *span(void) {
  uintptr_t end = ((uintptr_t)&fault | 16383) + 1;
  return mprotect(__ehdr_start, end - (uintptr_t)__ehdr_start, PROT_READ | PROT_EXEC) ? NULL : __ehdr_start;
}
