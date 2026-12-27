// A library that takes its own faults, as Go and crash reporters do: its SIGSEGV and SIGBUS handlers step over the
// instruction that faulted. And one mprotect that starts below its own code, as one of a whole image does. For scripts/native-far-check.sh, which runs it through the translator (--translate-library).
#include <signal.h>
#include <stdint.h>
#include <string.h>
#include <sys/mman.h>
#include <ucontext.h>

static volatile int taken;

static void step_over(int sig, siginfo_t *info, void *context) {
  (void)info;
  taken = sig;
  ((ucontext_t *)context)->uc_mcontext.pc += 4;
}

// The signal the handler was given for a fault: a write to a page that may only be read, or a read of address 0.
int fault(int write) {
  static char stack[1 << 16];
  stack_t s = {.ss_sp = stack, .ss_size = sizeof stack};
  struct sigaction sa;
  memset(&sa, 0, sizeof sa);
  sa.sa_sigaction = step_over;
  sa.sa_flags = SA_SIGINFO | SA_ONSTACK;
  char *page = mmap(NULL, 16384, PROT_READ, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
  if (sigaltstack(&s, NULL) || sigaction(SIGSEGV, &sa, NULL) || sigaction(SIGBUS, &sa, NULL) || page == MAP_FAILED) return -1;
  taken = 0;
  if (write) __asm__ volatile("str xzr, [%0]" : : "r"(page) : "memory");
  else __asm__ volatile("ldr xzr, [%0]" : : "r"(0L) : "memory");
  return taken;
}

// Asks for read and execute from the start of the image to the end of fault()'s page. The image's start, or NULL.
extern char __ehdr_start[] __attribute__((visibility("hidden")));
char *span(void) {
  uintptr_t end = ((uintptr_t)&fault | 16383) + 1;
  return mprotect(__ehdr_start, end - (uintptr_t)__ehdr_start, PROT_READ | PROT_EXEC) ? NULL : __ehdr_start;
}
