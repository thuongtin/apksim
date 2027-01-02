// librawfixture.so: what a library without the C library under it does (Go's runtime: WireGuard's libwg-go, gomobile's
// libgojni). System calls by its own instruction, a word of its own in the thread block, stacks of a few hundred bytes.
// A library of its own, as the loader rewrites only libraries that contain `svc`: libloaderfixture.so must stay one
// that does not. Written from the kernel's and bionic's documented behaviour; not compared with a device yet.
#include <android/log.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <linux/futex.h>
#include <pthread.h>
#include <signal.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/eventfd.h>
#include <sys/epoll.h>
#include <sys/fsuid.h>
#include <sys/mman.h>
#include <sys/inotify.h>
#include <sys/prctl.h>
#include <sys/resource.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/sysmacros.h>
#include <sys/times.h>
#include <sys/timerfd.h>
#include <sys/wait.h>
#include <time.h>
#include <ucontext.h>
#include <unistd.h>

#include "rawcall.h"

// setresuid and setresgid are functions (Go's syscall package imports them): an app may set the ids it has, no others.
static const char *ids(void) {
  uid_t r = 7, e = 7, s = 7;
  CHECK(!getresuid(&r, &e, &s) && r == getuid() && e == geteuid() && s == getuid());
  gid_t rg = 7, eg = 7, sg = 7;
  CHECK(!getresgid(&rg, &eg, &sg) && rg == getgid() && eg == getegid() && sg == getgid());
  uid_t same = (uid_t)-1;
  CHECK(setresuid(same, same, same) == 0 && setresgid((gid_t)-1, (gid_t)-1, (gid_t)-1) == 0);
  CHECK(setresuid(getuid(), same, getuid()) == 0 && setresgid(getgid(), getgid(), (gid_t)-1) == 0);
  CHECK(RAW(__NR_setresuid, -1, -1, -1) == 0 && RAW(__NR_setresgid, getgid(), -1, -1) == 0);
  CHECK(setfsuid(same) == (int)getuid() && setfsgid((gid_t)-1) == (int)getgid());
  if (getuid() == 0) return "ok";  // in a container as root the rest would work, and change the process
  errno = 0;
  CHECK(setresuid(0, 0, 0) == -1 && errno == EPERM);
  errno = 0;
  CHECK(setresgid(same, getgid() + 1, same) == -1 && errno == EPERM);
  CHECK(RAW(__NR_setresuid, -1, 0, -1) == -EPERM);
  CHECK(setfsuid(0) == (int)r && setfsuid(same) == (int)r && RAW(__NR_setfsgid, 0) == (long)rg);
  CHECK(getuid() == r && getgid() == rg);
  return "ok";
}

#ifdef __aarch64__
// A syscall (`nr`) with a known value in every register but the number's and x18 (the platform's), on a stack with `room` bytes
// above an unreadable page. Returns a bit per register that changed; *result is the call's.
uint64_t raw_registers(void *stack, long *result, long nr);
__asm__(".text\n.p2align 2\n.globl raw_registers\n.hidden raw_registers\n.type raw_registers, %function\nraw_registers:\n"
    "  stp x29, x30, [sp, #-160]!\n  stp x19, x20, [sp, #16]\n  stp x21, x22, [sp, #32]\n  stp x23, x24, [sp, #48]\n"
    "  stp x25, x26, [sp, #64]\n  stp x27, x28, [sp, #80]\n  stp d8, d9, [sp, #96]\n  stp d10, d11, [sp, #112]\n"
    "  stp d12, d13, [sp, #128]\n  stp d14, d15, [sp, #144]\n"
    "  mov x8, x2\n"
    "  mov x9, sp\n  stp x9, x1, [x0, #-16]!\n  mov sp, x0\n"
    ".irp r, 0,1,2,3,4,5,6,7,9,10,11,12,13,14,15,16,17,19,20,21,22,23,24,25,26,27,28,29,30\n  mov x\\r, #(0x1230 + \\r)\n.endr\n"
    ".irp r, 0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23,24,25,26,27,28,29,30,31\n  movi v\\r\\().16b, #(0x40 + \\r)\n.endr\n"
    "  cmp x1, x1\n"  // Z and C
    "  svc #0\n"
    "  mov x8, #0\n  b.ne 1f\n  b.cc 1f\n  b 2f\n1:\n  orr x8, x8, #1\n2:\n"
    ".irp r, 1,2,3,4,5,6,7,9,10,11,12,13,14,15,16,17,19,20,21,22,23,24,25,26,27,28,29,30\n"
    "  sub x\\r, x\\r, #0x1, lsl #12\n  sub x\\r, x\\r, #(0x230 + \\r)\n  cbz x\\r, 3f\n  orr x8, x8, #(1 << \\r)\n3:\n.endr\n"
    ".irp r, 0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23,24,25,26,27,28,29,30,31\n"
    "  mov x9, v\\r\\().d[0]\n  mov x10, v\\r\\().d[1]\n  mov w11, #(0x40 + \\r)\n  mov x12, #0x0101010101010101\n  mul x11, x11, x12\n"
    "  cmp x9, x11\n  ccmp x10, x11, #0, eq\n  b.eq 4f\n  orr x8, x8, #(1 << (32 + \\r))\n4:\n.endr\n"
    "  ldp x9, x1, [sp], #16\n  mov sp, x9\n  str x0, [x1]\n  mov x0, x8\n"
    "  ldp d14, d15, [sp, #144]\n  ldp d12, d13, [sp, #128]\n  ldp d10, d11, [sp, #112]\n  ldp d8, d9, [sp, #96]\n"
    "  ldp x27, x28, [sp, #80]\n  ldp x25, x26, [sp, #64]\n  ldp x23, x24, [sp, #48]\n  ldp x21, x22, [sp, #32]\n"
    "  ldp x19, x20, [sp, #16]\n  ldp x29, x30, [sp], #160\n  ret\n"
    ".size raw_registers, .-raw_registers\n");

static void **thread_slot(void) {
  char *tp;
  __asm__ volatile("mrs %0, tpidr_el0" : "=r"(tp));
  return (void **)(tp + 16);  // bionic's TLS_SLOT_APP, free for an app since Android 10
}
static uint64_t thread_guard(void) {
  char *tp;
  __asm__ volatile("mrs %0, tpidr_el0" : "=r"(tp));
  return *(uint64_t *)(tp + 40);
}
#endif

// The kernel changes x0 alone and uses none of the caller's stack.
static const char *registers(void) {
#ifdef __aarch64__
  size_t page = (size_t)sysconf(_SC_PAGESIZE);
  char *p = mmap(NULL, 2 * page, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
  CHECK(p != MAP_FAILED && !mprotect(p, page, PROT_NONE));
  thread_guard();  // a goroutine runs on a thread that has been in the library before
  for (int i = 0; i < 1000; i++) {
    long pid = 0, tid = 0;
    uint64_t changed = raw_registers(p + page + 128, &pid, __NR_getpid);
    if (changed) FAIL("getpid registers changed: x/flags 0x%x, v 0x%x", (unsigned)changed, (unsigned)(changed >> 32));
    CHECK(pid == getpid());
    changed = raw_registers(p + page + 128, &tid, __NR_gettid);
    if (changed) FAIL("gettid registers changed: x/flags 0x%x, v 0x%x", (unsigned)changed, (unsigned)(changed >> 32));
    CHECK(tid == gettid());
  }
  munmap(p, 2 * page);
#endif
  return "ok";
}

#ifdef __aarch64__
static __thread int local = 5;
static pthread_barrier_t together;
static void *slot_thread(void *arg) {
  static const char *const bad = "not this thread's";
  if (*thread_slot()) return "a new thread's slot is not empty";
  *thread_slot() = arg;
  local = (int)(intptr_t)arg;
  uint64_t guard = thread_guard();
  pthread_barrier_wait(&together);  // every thread's is written
  for (int i = 0; i < 200; i++) {
    if (*thread_slot() != arg || local != (int)(intptr_t)arg || thread_guard() != guard || !guard) return (void *)bad;
    RAW(__NR_sched_yield);
  }
  return NULL;
}
#endif

// Go keeps its current goroutine in this slot: read back on another thread, or not writable at all, it cannot run.
static const char *threadSlot(void) {
#ifdef __aarch64__
  void *before = *thread_slot();
  *thread_slot() = &local;
  pthread_t t[8];
  pthread_barrier_init(&together, NULL, 8);
  for (intptr_t i = 0; i < 8; i++) CHECK(!pthread_create(&t[i], NULL, slot_thread, (void *)(i + 100)));
  void *failed = NULL;
  for (int i = 0; i < 8; i++) {
    void *r = NULL;
    pthread_join(t[i], &r);
    if (r) failed = r;
  }
  pthread_barrier_destroy(&together);
  if (failed) FAIL("%s", (char *)failed);
  CHECK(*thread_slot() == &local && local == 5);
  *thread_slot() = before;
#endif
  return "ok";
}

static _Atomic int word;
static void *waker(void *arg) {
  struct timespec t = {0, 30000000};
  RAW(__NR_nanosleep, &t, 0);
  word = 1;
  return (void *)RAW(__NR_futex, &word, FUTEX_WAKE | FUTEX_PRIVATE_FLAG, 1);
}
// Two threads wait for one bit each: a wake for one of the bits, of one thread, has to reach the thread that waits for it.
static _Atomic int go[2], gone[2];
static void *bit_waiter(void *arg) {
  int i = (int)(intptr_t)arg;
  while (!go[i]) RAW(__NR_futex, &word, FUTEX_WAIT_BITSET | FUTEX_PRIVATE_FLAG, 0, 0, 0, 1 << i);
  gone[i] = 1;
  return NULL;
}
static const char *futex(void) {
  word = 0;
  CHECK(RAW(__NR_futex, &word, FUTEX_WAIT | FUTEX_PRIVATE_FLAG, 1, 0) == -EAGAIN);
  struct timespec none = {0, 0}, some = {0, 20000000}, from, to;
  CHECK(RAW(__NR_futex, &word, FUTEX_WAIT | FUTEX_PRIVATE_FLAG, 0, &none) == -ETIMEDOUT);
  clock_gettime(CLOCK_MONOTONIC, &from);
  CHECK(RAW(__NR_futex, &word, FUTEX_WAIT | FUTEX_PRIVATE_FLAG, 0, &some) == -ETIMEDOUT);
  clock_gettime(CLOCK_MONOTONIC, &to);
  CHECK((to.tv_sec - from.tv_sec) * 1000000000 + to.tv_nsec - from.tv_nsec >= 19000000);
  CHECK(RAW(__NR_futex, &word, FUTEX_WAKE | FUTEX_PRIVATE_FLAG, 1) == 0);
  pthread_t t;
  CHECK(!pthread_create(&t, NULL, waker, NULL));
  while (!word) RAW(__NR_futex, &word, FUTEX_WAIT | FUTEX_PRIVATE_FLAG, 0, 0);
  pthread_join(t, NULL);
  pthread_t waiters[2];
  struct timespec settle = {0, 50000000}, tick = {0, 5000000};
  word = 0;
  for (int i = 0; i < 2; i++) {
    go[i] = gone[i] = 0;
    CHECK(!pthread_create(&waiters[i], NULL, bit_waiter, (void *)(intptr_t)i));
    RAW(__NR_nanosleep, &settle, 0);  // so that they wait in this order
  }
  go[1] = 1;
  RAW(__NR_futex, &word, FUTEX_WAKE_BITSET | FUTEX_PRIVATE_FLAG, 1, 0, 0, 2);
  for (int i = 0; i < 400 && !gone[1]; i++) RAW(__NR_nanosleep, &tick, 0);
  int reached = gone[1];
  go[0] = 1;
  word = 1;  // one on its way into its wait after this wake is not let in, and looks at `go` again
  RAW(__NR_futex, &word, FUTEX_WAKE | FUTEX_PRIVATE_FLAG, 2);
  for (int i = 0; i < 2; i++) pthread_join(waiters[i], NULL);
  CHECK(reached);
  CHECK(RAW(__NR_futex, &word, FUTEX_WAIT_BITSET | FUTEX_PRIVATE_FLAG, 1, &none, 0, 0) == -EINVAL);  // no bits
  CHECK(RAW(__NR_futex, &word, FUTEX_WAKE_BITSET | FUTEX_PRIVATE_FLAG, 1, 0, 0, 0) == -EINVAL);
  return "ok";
}

// A deadline so far away that the shim reads its clock again on the way: the wait ends at the deadline, not at that look.
// The shim compares whole seconds and looks again only when more than 5 are left, so less than 6 s from now may not do.
static const char *futexFar(void) {
  static _Atomic int alone;
  struct timespec deadline, now;
  clock_gettime(CLOCK_MONOTONIC, &deadline);
  deadline.tv_sec += 7;
  long r;
  do r = RAW(__NR_futex, &alone, FUTEX_WAIT_BITSET | FUTEX_PRIVATE_FLAG, 0, &deadline, 0, ~0u);
  while (r == 0 || r == -EINTR);  // a wake-up nobody sent is allowed
  CHECK(r == -ETIMEDOUT);
  clock_gettime(CLOCK_MONOTONIC, &now);
  CHECK(now.tv_sec > deadline.tv_sec || (now.tv_sec == deadline.tv_sec && now.tv_nsec >= deadline.tv_nsec));
  return "ok";
}

typedef struct { uint64_t ino; int64_t off; uint16_t reclen; uint8_t type; char name[]; } Dirent;
static const char *files(const char *dir) {
  char path[600], buf[4096], folder[500];
  snprintf(folder, sizeof folder, "%s/raw", dir);
  errno = EXDEV;
  CHECK(RAW(__NR_openat, AT_FDCWD, "/no/such/file", O_RDONLY) == -ENOENT);
  CHECK(errno == EXDEV);  // the C library's, which a system call does not know
  RAW(__NR_mkdirat, AT_FDCWD, folder, 0700);
  CHECK(RAW(__NR_mkdirat, AT_FDCWD, folder, 0700) == -EEXIST);
  // Names of every length, which the host lays out otherwise: more of them than one buffer takes.
  int want = 0, seen = 0, links = 0;
  for (int i = 1; i <= 150; i++, want++) {
    memset(buf, 'a' + i % 26, (size_t)i), buf[i] = 0;
    snprintf(path, sizeof path, "%s/%s", folder, buf);
    long fd = RAW(__NR_openat, AT_FDCWD, path, O_CREAT | O_RDWR | O_CLOEXEC, 0600);
    CHECK(fd >= 0 && RAW(__NR_write, fd, "0123456789", 10) == 10);
    if (i == 1) {
      struct stat st;
      CHECK(RAW(__NR_fstat, fd, &st) == 0 && st.st_size == 10 && S_ISREG(st.st_mode));
      CHECK(RAW(__NR_lseek, fd, 4, SEEK_SET) == 4 && RAW(__NR_read, fd, buf, 100) == 6 && buf[0] == '4');
      CHECK(RAW(__NR_pread64, fd, buf, 3, 2) == 3 && buf[0] == '2');
      long copy = RAW(__NR_dup3, fd, 200, O_CLOEXEC);
      CHECK(copy == 200 && fcntl(200, F_GETFD) == FD_CLOEXEC && RAW(__NR_close, 200) == 0);
      CHECK(RAW(__NR_dup3, fd, fd, 0) == -EINVAL);
      CHECK(RAW(__NR_dup3, 1, 1, 0) == -EINVAL && RAW(__NR_dup3, 9999, 2, 0) == -EBADF);
      CHECK((RAW(__NR_fcntl, fd, F_GETFL) & O_ACCMODE) == O_RDWR && RAW(__NR_fcntl, 987, F_GETFL) == -EBADF);
    }
    CHECK(RAW(__NR_close, fd) == 0);
  }
  long d = RAW(__NR_openat, AT_FDCWD, folder, O_RDONLY | O_DIRECTORY | O_CLOEXEC), n;
  CHECK(d >= 0);
  while ((n = RAW(__NR_getdents64, d, buf, sizeof buf)) > 0) {
    for (long at = 0; at < n;) {
      Dirent *e = (Dirent *)(buf + at);
      size_t len = strlen(e->name);
      CHECK(e->reclen >= 20 + len && e->reclen % 8 == 0 && at + e->reclen <= n);
      if (!strcmp(e->name, ".") || !strcmp(e->name, "..")) links++;
      else {
        CHECK(e->ino && e->type == 8 /* DT_REG */ && len >= 1 && len <= 150 && e->name[0] == (char)('a' + len % 26));
        snprintf(path, sizeof path, "%s/%s", folder, e->name);
        seen++;
      }
      at += e->reclen;
    }
  }
  if (n) FAIL("getdents64 returned %ld", n);
  RAW(__NR_close, d);
  if (seen != want || links != 2) FAIL("getdents64 gave %d files of %d, %d links", seen, want, links);
  CHECK(RAW(__NR_unlinkat, AT_FDCWD, path, 0) == 0 && RAW(__NR_unlinkat, AT_FDCWD, path, 0) == -ENOENT);
  long cwd = RAW(__NR_getcwd, buf, sizeof buf);
  CHECK(cwd == (long)strlen(buf) + 1 && RAW(__NR_getcwd, buf, 1) == -ERANGE);
  return "ok";
}

// Answers that are the kernel's own, not the C library's of that name; and what Go's runtime sizes itself by.
static const char *kernel(void) {
  uint64_t cpus[16] = {0};
  long n = RAW(__NR_sched_getaffinity, 0, sizeof cpus, cpus);
  CHECK(n >= 8 && n <= (long)sizeof cpus && n % 8 == 0 && cpus[0]);
  CHECK(RAW(__NR_gettid) == gettid() && RAW(__NR_getpid) == getpid() && RAW(__NR_getuid) == getuid());
  struct timespec a, b;
  CHECK(!clock_gettime(CLOCK_MONOTONIC, &a) && RAW(__NR_clock_gettime, CLOCK_MONOTONIC, &b) == 0);
  CHECK((b.tv_sec - a.tv_sec) * 1000000000 + b.tv_nsec - a.tv_nsec < 1000000000 && (b.tv_sec > a.tv_sec || b.tv_nsec >= a.tv_nsec));
  long page = sysconf(_SC_PAGESIZE);
  char *p = (char *)RAW(__NR_mmap, 0, page, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
  CHECK((unsigned long)p < -4096UL);
  *p = 1;
  unsigned char in_core = 0;
  CHECK(RAW(__NR_mincore, p, 1, &in_core) == 0 && (in_core & 1));
  if (page > 4096) CHECK(RAW(__NR_mincore, p + 4096, 1, &in_core) == -EINVAL && mincore(p + 4096, 1, &in_core) == -1);
  CHECK(RAW(__NR_munmap, p, page) == 0);
  long fd = RAW(__NR_openat, AT_FDCWD, "/proc/self/auxv", O_RDONLY);
  uint64_t aux[128] = {0}, auxv_page = 0, hwcap = 0;
  CHECK(fd >= 0 && RAW(__NR_read, fd, aux, sizeof aux - 16) > 0);
  for (int i = 0; aux[i]; i += 2) {
    if (aux[i] == 6) auxv_page = aux[i + 1];
    if (aux[i] == 16) hwcap = aux[i + 1];
  }
  RAW(__NR_close, fd);
  CHECK(auxv_page == (uint64_t)page && hwcap);
  struct { uint64_t handler, flags, restorer, mask; } act = {1, 1, 1, 1};
  CHECK(RAW(__NR_rt_sigaction, SIGUSR2, 0, &act, 8) == 0 && act.restorer != 1);
  CHECK(RAW(__NR_rt_sigaction, 99, 0, &act, 8) == -EINVAL);
  CHECK(RAW(499, 0) == -ENOSYS);  // none has this number
  errno = 0;
  CHECK(syscall(499) == -1 && errno == ENOSYS && syscall(__NR_getpid) == getpid());
  return "ok";
}

// A fault in Go code (a nil pointer's field) is a panic the code may recover from: the runtime's SIGSEGV handler, on the
// alternate stack the runtime set, changes the interrupted registers and returns into its panic code. The handler here
// does the same on a stack and in a context of which it checks what Go reads. Faults of other code stay the process's: a
// null pointer in Java, which the JVM finds this way.
#ifdef __aarch64__
long raw_fault(void *address);
extern char raw_fault_at[], raw_fault_handled[];
__asm__(".text\n.p2align 2\n.globl raw_fault\n.hidden raw_fault\n.type raw_fault, %function\nraw_fault:\n"
    "  mov x9, #0x1234\n.globl raw_fault_at\n.hidden raw_fault_at\nraw_fault_at:\n  ldr x0, [x0]\n  mov x0, #-1\n  ret\n"
    ".globl raw_fault_handled\n.hidden raw_fault_handled\nraw_fault_handled:\n  mov x0, x1\n  ret\n"
    ".size raw_fault, .-raw_fault\n");
static char handler_stack[65536] __attribute__((aligned(16)));
static const char *handler_failed;
static void on_fault(int sig, siginfo_t *info, void *context) {
  ucontext_t *uc = context;
  char here;
  handler_failed = sig != SIGSEGV && sig != SIGBUS ? "another signal" : info->si_signo != sig ? "si_signo"
                 : info->si_addr != (void *)16 || uc->uc_mcontext.fault_address != 16 ? "the address"
                 : &here < handler_stack || &here >= handler_stack + sizeof handler_stack ? "not on the alternate stack"
                 : uc->uc_mcontext.pc != (uintptr_t)raw_fault_at ? "pc" : uc->uc_mcontext.regs[9] != 0x1234 ? "x9"
                 : uc->uc_mcontext.regs[0] != 16 ? "x0" : RAW(__NR_getpid) != getpid() ? "a system call in the handler" : NULL;
  uc->uc_mcontext.regs[1] = 4321;
  uc->uc_mcontext.pc = (uintptr_t)raw_fault_handled;
}
static const char *fault(int own_call) {  // Go sets its handler with a system call of its own
  stack_t stack = {.ss_sp = handler_stack, .ss_size = sizeof handler_stack}, old;
  struct sigaction act, before;
  memset(&act, 0, sizeof act);
  act.sa_sigaction = on_fault;
  act.sa_flags = SA_SIGINFO | SA_ONSTACK;
  struct { void *handler; unsigned long flags; void *restorer; uint64_t mask; } raw_act = {on_fault, SA_SIGINFO | SA_ONSTACK, 0, 0}, raw_before;
  CHECK(!sigaltstack(&stack, &old));
  if (own_call) CHECK(RAW(__NR_rt_sigaction, SIGSEGV, (long)&raw_act, (long)&raw_before, 8) == 0);
  else CHECK(!sigaction(SIGSEGV, &act, &before));
  for (int i = 0; i < 100; i++) {
    long r = raw_fault((void *)16);
    if (r != 4321 || handler_failed) FAIL("round %d: returned %ld, %s", i, r, handler_failed ? handler_failed : "the handler found nothing wrong");
  }
  if (own_call) CHECK(RAW(__NR_rt_sigaction, SIGSEGV, (long)&raw_before, 0, 8) == 0);
  else CHECK(!sigaction(SIGSEGV, &before, NULL));
  old.ss_flags &= ~SS_ONSTACK;
  CHECK(!sigaltstack(&old, NULL));
  return "ok";
}
#else
static const char *fault(int own_call) { (void)own_call; return "ok"; }
#endif

// Go's network poller.
static const char *events(void) {
  long ep = RAW(__NR_epoll_create1, EPOLL_CLOEXEC), ev = RAW(__NR_eventfd2, 0, EFD_CLOEXEC | EFD_NONBLOCK);
  CHECK(ep >= 0 && ev >= 0);
  struct epoll_event in = {.events = EPOLLIN, .data.u64 = 0x123456789abcull}, out = {0};
  uint64_t v = 3;
  CHECK(RAW(__NR_epoll_ctl, ep, EPOLL_CTL_ADD, ev, &in) == 0 && RAW(__NR_epoll_ctl, ep, EPOLL_CTL_ADD, ev, &in) == -EEXIST);
  CHECK(RAW(__NR_epoll_pwait, ep, &out, 1, 0, 0) == 0 && RAW(__NR_read, ev, &v, 8) == -EAGAIN);
  CHECK(RAW(__NR_write, ev, &v, 8) == 8 && RAW(__NR_epoll_pwait, ep, &out, 1, 1000, 0) == 1 && out.data.u64 == in.data.u64);
  v = 0;
  CHECK(RAW(__NR_read, ev, &v, 8) == 8 && v == 3 && RAW(__NR_close, ev) == 0 && RAW(__NR_close, ep) == 0);
  return "ok";
}

// An event loop's timer (Chromium's network stack makes its timers so): made, armed, waited for with epoll, and read.
static const char *timer(void) {
  long t = RAW(__NR_timerfd_create, CLOCK_MONOTONIC, TFD_CLOEXEC | TFD_NONBLOCK), ep = RAW(__NR_epoll_create1, EPOLL_CLOEXEC);
  if (t < 0) FAIL("timerfd_create gave %ld", t);
  struct epoll_event in = {.events = EPOLLIN, .data.u64 = 77}, out = {0};
  uint64_t count = 0;
  CHECK(ep >= 0 && RAW(__NR_epoll_ctl, ep, EPOLL_CTL_ADD, t, &in) == 0);
  CHECK(RAW(__NR_read, t, &count, 8) == -EAGAIN && RAW(__NR_epoll_pwait, ep, &out, 1, 0, 0) == 0);
  struct itimerspec once = {.it_value = {0, 20000000}};
  struct timespec from, to;
  clock_gettime(CLOCK_MONOTONIC, &from);
  CHECK(RAW(__NR_timerfd_settime, t, 0, &once, 0) == 0);
  CHECK(RAW(__NR_epoll_pwait, ep, &out, 1, 5000, 0) == 1 && out.data.u64 == 77);
  clock_gettime(CLOCK_MONOTONIC, &to);
  CHECK((to.tv_sec - from.tv_sec) * 1000000000 + to.tv_nsec - from.tv_nsec >= 19000000);
  CHECK(RAW(__NR_read, t, &count, 8) == 8 && count == 1 && RAW(__NR_read, t, &count, 8) == -EAGAIN);
  CHECK(RAW(__NR_timerfd_settime, ep, 0, &once, 0) == -EINVAL);  // a descriptor that is no timer
  CHECK(RAW(__NR_close, t) == 0 && RAW(__NR_close, ep) == 0);
  return "ok";
}

// What a scheduling policy allows, and this thread's policy. SCHED_FIFO is 1.
static const char *policies(void) {
  CHECK(RAW(__NR_sched_getscheduler, 0) == 0);
  CHECK(RAW(__NR_sched_get_priority_max, 1) == 99 && RAW(__NR_sched_get_priority_min, 1) == 1);
  CHECK(RAW(__NR_sched_get_priority_max, 0) == 0 && RAW(__NR_sched_get_priority_min, 77) == -EINVAL);
  return "ok";
}

// Naming anonymous memory (PR_SET_VMA_ANON_NAME), as allocators and crash reporters do with a page they just mapped: one
// gave the page back when the kernel refused, and had no memory. Both ways to make the call.
static const char *memoryNames(void) {
  enum { SET_VMA = 0x53564d41, ANON_NAME = 0 };
  size_t page = (size_t)sysconf(_SC_PAGESIZE);
  char *p = mmap(NULL, 2 * page, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0), longest[81];
  CHECK(p != MAP_FAILED);
  memset(longest, 'n', 80), longest[80] = 0;
  errno = 0;
  if (prctl(SET_VMA, ANON_NAME, p, page, "a page: (named)")) FAIL("naming a page: errno %d", errno);
  CHECK(!prctl(SET_VMA, ANON_NAME, p, 2 * page, longest + 1));  // 79 characters
  CHECK(!prctl(SET_VMA, ANON_NAME, p, page - 1, NULL));         // the length is rounded up; no name takes it away
  CHECK(!prctl(SET_VMA, ANON_NAME, p, 0, "nothing"));
  CHECK(prctl(SET_VMA, ANON_NAME, p + 1, page, "inside a page") == -1 && errno == EINVAL);
  CHECK(prctl(SET_VMA, ANON_NAME, p, page, longest) == -1 && errno == EINVAL);
  CHECK(prctl(SET_VMA, ANON_NAME, p, page, "[no brackets]") == -1 && errno == EINVAL);
  CHECK(prctl(SET_VMA, ANON_NAME, p, page, "one\nline") == -1 && errno == EINVAL);
  CHECK(prctl(SET_VMA, ANON_NAME, p, (size_t)-1, "past the end") == -1 && errno == EINVAL);
  errno = 0;  // EINVAL is left from the line above
  CHECK(prctl(SET_VMA, 1, p, page, "another request") == -1 && errno == EINVAL);
  CHECK(RAW(__NR_prctl, SET_VMA, ANON_NAME, p, page, "raw") == 0 && RAW(__NR_prctl, SET_VMA, ANON_NAME, p + 1, page, "raw") == -EINVAL);
  p[0] = p[page] = 1;  // still ours to use
  CHECK(!munmap(p, 2 * page));
  return "ok";
}

// A library that sends its stderr to the log (gomobile's start-up does, as many an app's JNI_OnLoad): a pipe over 2, read
// by a thread that logs. Where the log is stderr itself, the line it logs goes into the pipe it came from, until the
// pipe is full and every thread that prints waits for ever.
static const char *output(void) {
  int fds[2], saved = dup(2);
  CHECK(saved >= 0 && !pipe(fds));
  CHECK(dup2(fds[1], 2) == 2);
  static char line[1000];
  memset(line, 'x', sizeof line - 1);
  for (int i = 0; i < 100; i++) __android_log_write(ANDROID_LOG_DEBUG, "rawfixture", line);  // more than a pipe holds
  CHECK(dup2(saved, 2) == 2);
  errno = 0;
  CHECK(dup2(987, 2) == -1 && errno == EBADF);
  close(saved), close(fds[0]), close(fds[1]);
  return "ok";
}

// Processes, as a library with bionic linked into it makes them and waits for them.
// A child made by the call itself that ends with `code` once it has read a byte of `gate`.
static long child(int gate, int code) {
  long pid = RAW(__NR_clone, SIGCHLD);
  if (pid) return pid;
  char c;
  RAW(__NR_read, gate, &c, 1);
  for (;;) RAW(__NR_exit, code);  // bionic's _exit in such a library is this call or exit_group
}
static const char *children(void) {
  int gate[2], status = 0x5a5a5a5a, before;
  struct rusage use;
  long pid, me = RAW(__NR_getpid);
  // No such child. Not asked about any child (-1): the process may have others.
  CHECK(RAW(__NR_wait4, me, &status, 0, 0) == -ECHILD && RAW(__NR_wait4, me, &status, WNOHANG, 0) == -ECHILD && status == 0x5a5a5a5a);
  CHECK(RAW(__NR_wait4, me, &status, 0x100, 0) == -EINVAL);
  CHECK(pipe(gate) == 0);
  // One that still runs, and one that has ended.
  pid = child(gate[0], 7);
  if (pid < 0) FAIL("clone gave %ld", pid);
  CHECK(RAW(__NR_wait4, pid, &status, WNOHANG, 0) == 0 && status == 0x5a5a5a5a);
  siginfo_t info;
  memset(&info, 0x55, sizeof info);
  CHECK(RAW(__NR_waitid, P_PID, pid, &info, WEXITED | WNOHANG, 0) == 0 && info.si_pid == 0 && info.si_signo == 0);
  CHECK(RAW(__NR_waitid, P_PID, pid, &info, WNOHANG, 0) == -EINVAL);
  CHECK(write(gate[1], "x", 1) == 1);
  CHECK(RAW(__NR_waitid, P_PID, pid, &info, WEXITED | WNOWAIT, 0) == 0);  // Go waits so, and reaps it afterwards
  if (info.si_signo != SIGCHLD || info.si_code != CLD_EXITED || info.si_status != 7 || info.si_pid != pid || info.si_uid != getuid())
    FAIL("waitid: signal %d, code %d, status %d", info.si_signo, info.si_code, info.si_status);
  memset(&use, 0xff, sizeof use);
  CHECK(RAW(__NR_wait4, pid, &status, 0, &use) == pid);
  if (!WIFEXITED(status) || WEXITSTATUS(status) != 7) FAIL("status %#x of a child that ended with 7", status);
  CHECK(use.ru_utime.tv_sec >= 0 && use.ru_utime.tv_sec < 60 && use.ru_utime.tv_usec >= 0 && use.ru_utime.tv_usec < 1000000);
  CHECK(use.ru_stime.tv_sec >= 0 && use.ru_stime.tv_usec >= 0 && use.ru_stime.tv_usec < 1000000);
  if (use.ru_maxrss <= 0 || use.ru_maxrss > 64l << 20) FAIL("ru_maxrss %ld is not in kB", use.ru_maxrss);
  CHECK(RAW(__NR_wait4, pid, &status, 0, 0) == -ECHILD);  // reaped
  // Stopped, going on, and ended by a signal: the numbers in the status are Linux's (SIGSTOP 19), by the call and by the function.
  pid = child(gate[0], 7);
  CHECK(pid > 0 && kill((pid_t)pid, SIGSTOP) == 0 && RAW(__NR_wait4, pid, &status, WUNTRACED, 0) == pid);
  if (!WIFSTOPPED(status) || WSTOPSIG(status) != SIGSTOP) FAIL("status %#x of a stopped child", status);
  CHECK(kill((pid_t)pid, SIGCONT) == 0 && waitpid((pid_t)pid, &status, WCONTINUED) == pid);
  if (!WIFCONTINUED(status)) FAIL("status %#x of a continued child", status);
  CHECK(kill((pid_t)pid, SIGSTOP) == 0 && waitid(P_PID, (id_t)pid, &info, WSTOPPED) == 0);
  if (info.si_code != CLD_STOPPED || info.si_status != SIGSTOP) FAIL("waitid of a stopped child: code %d, status %d", info.si_code, info.si_status);
  CHECK(kill((pid_t)pid, SIGUSR1) == 0 && kill((pid_t)pid, SIGCONT) == 0);  // 10, 30 on macOS
  CHECK(waitid(P_PID, (id_t)pid, &info, WEXITED | WNOWAIT) == 0);
  if (info.si_code != CLD_KILLED || info.si_status != SIGUSR1) FAIL("waitid of a killed child: code %d, status %d", info.si_code, info.si_status);
  CHECK(wait4((pid_t)pid, &status, 0, &use) == pid && WIFSIGNALED(status));
  if (WTERMSIG(status) != SIGUSR1) FAIL("status %#x of a child killed by signal 10", status);
  pid = child(gate[0], 7);
  CHECK(pid > 0 && kill((pid_t)pid, SIGKILL) == 0 && wait4((pid_t)pid, &status, 0, &use) == pid);
  if (!WIFSIGNALED(status) || WTERMSIG(status) != SIGKILL) FAIL("status %#x of a killed child", status);
  errno = 0;
  CHECK(waitpid((pid_t)pid, &status, 0) == -1 && errno == ECHILD);
  // What a child is: its own numbers, its parent's child.
  before = (int)me;
  int its = 0, told = 0;
#ifdef __aarch64__
  pid = RAW(__NR_clone, SIGCHLD | CLONE_CHILD_SETTID | CLONE_PARENT_SETTID, 0, &told, 0, &its);
#else
  pid = RAW(__NR_clone, SIGCHLD | CLONE_CHILD_SETTID | CLONE_PARENT_SETTID, 0, &told, &its, 0);
#endif
  if (!pid) {
    long id = RAW(__NR_getpid);
    int code = id == before || id != getpid() ? 1 : RAW(__NR_gettid) != id || gettid() != id ? 2 : RAW(__NR_getppid) != before ? 3
             : its != id ? 4 : RAW(__NR_setsid) != id ? 5 : 0;
    for (;;) RAW(__NR_exit_group, code);
  }
  CHECK(pid > 0 && told == pid && its == 0 && RAW(__NR_wait4, pid, &status, 0, 0) == pid);
  if (status) FAIL("status %#x: what a child knows of itself", status);
  CHECK(close(gate[0]) == 0 && close(gate[1]) == 0);
  return "ok";
}

#ifdef __aarch64__
// bionic's vfork, as it is in a library that has it linked in: it looks for the thread's pthread_internal_t in the thread
// block and forgets the process's id kept there. Its popen is made with this.
int own_vfork(void) __attribute__((returns_twice));
__asm__(".text\n.p2align 2\n.globl own_vfork\n.hidden own_vfork\n.type own_vfork, %function\nown_vfork:\n"
    "  mrs x0, tpidr_el0\n  ldr x0, [x0, #8]\n  str wzr, [x0, #20]\n"
    "  mov x0, #0x4111\n  mov x1, xzr\n  mov x2, xzr\n  mov x3, xzr\n  mov x4, xzr\n  mov x8, #220\n  svc #0\n  ret\n"
    ".size own_vfork, .-own_vfork\n");
#else
#define own_vfork vfork
#endif
static const char *own_popen(const char *program, char *const argv[], char *out, size_t room, int *status) {
  int fds[2];
  CHECK(RAW(__NR_pipe2, fds, O_CLOEXEC) == 0);
  extern char **environ;
  int pid = own_vfork();
  if (!pid) {
    RAW(__NR_dup3, fds[1], 1, 0);
    RAW(__NR_write, 1, "+", 1);
    RAW(__NR_execve, program, argv, environ);
    for (;;) RAW(__NR_exit, 127);
  }
  CHECK(pid > 0 && close(fds[1]) == 0);
  size_t n = 0;
  for (ssize_t r; n < room - 1 && (r = read(fds[0], out + n, room - 1 - n)) > 0;) n += (size_t)r;
  out[n] = 0;
  CHECK(close(fds[0]) == 0 && RAW(__NR_wait4, pid, status, 0, 0) == pid);
  return NULL;
}
static const char *ownPopen(void) {
#ifdef __aarch64__
  uintptr_t *tp;
  __asm__("mrs %0, tpidr_el0" : "=r"(tp));
  if (!tp[1]) FAIL("the thread block has no thread");
  if (((int *)tp[1])[4] != gettid()) FAIL("the thread's id is %d, gettid says %d", ((int *)tp[1])[4], gettid());
#endif
  char out[64];
  int status = -1;
  const char *bad = own_popen("/bin/echo", (char *[]){"echo", "said", NULL}, out, sizeof out, &status);
  if (bad) return bad;
  if (strcmp(out, "+said\n") || status) FAIL("echo: \"%s\", status %#x", out, status);
  bad = own_popen("/system/bin/no-such-program", (char *[]){"no", NULL}, out, sizeof out, &status);
  if (bad) return bad;
  if (strcmp(out, "+") || !WIFEXITED(status) || WEXITSTATUS(status) != 127) FAIL("no program: \"%s\", status %#x", out, status);
  return "ok";
}

// Calls that answered ENOSYS although the function of the same name was there, and statx, which Rust's std asks first.
static const char *moreCalls(const char *dir) {
  char path[600];
  snprintf(path, sizeof path, "%s/statx-check", dir);
  int fd = open(path, O_CREAT | O_TRUNC | O_RDWR, 0600);
  CHECK(fd >= 0 && write(fd, "12345", 5) == 5);
  struct stat s;
  struct statx x;
  memset(&x, 0x55, sizeof x);
  CHECK(fstat(fd, &s) == 0);
  long r = RAW(__NR_statx, AT_FDCWD, path, AT_STATX_SYNC_AS_STAT, STATX_BASIC_STATS, &x);
  if (r) FAIL("statx gave %ld", r);
  CHECK((x.stx_mask & STATX_BASIC_STATS) == STATX_BASIC_STATS && x.stx_size == 5 && x.stx_mode == s.st_mode && x.stx_ino == s.st_ino);
  CHECK(x.stx_nlink == 1 && x.stx_uid == s.st_uid && x.stx_mtime.tv_sec == s.st_mtim.tv_sec && x.stx_mtime.tv_nsec == (unsigned)s.st_mtim.tv_nsec);
  CHECK(x.stx_blocks == (uint64_t)s.st_blocks && makedev(x.stx_dev_major, x.stx_dev_minor) == s.st_dev);
  memset(&x, 0, sizeof x);
  CHECK(RAW(__NR_statx, fd, "", AT_EMPTY_PATH, STATX_SIZE, &x) == 0 && x.stx_size == 5);
  CHECK(RAW(__NR_statx, fd, "", 0, STATX_SIZE, &x) == -ENOENT);
  CHECK(RAW(__NR_statx, AT_FDCWD, path, 0x8, STATX_SIZE, &x) == -EINVAL && RAW(__NR_statx, AT_FDCWD, path, AT_STATX_SYNC_TYPE, STATX_SIZE, &x) == -EINVAL);
  long watch = RAW(__NR_inotify_init1, IN_CLOEXEC | IN_NONBLOCK), id = RAW(__NR_inotify_add_watch, watch, dir, IN_DELETE);
  CHECK(watch >= 0 && id > 0 && RAW(__NR_inotify_rm_watch, watch, id) == 0 && close((int)watch) == 0);
  CHECK(close(fd) == 0 && unlink(path) == 0);
  CHECK(RAW(__NR_statx, AT_FDCWD, path, 0, STATX_SIZE, &x) == -ENOENT);
  struct tms t = {-1, -1, -1, -1};
  CHECK(RAW(__NR_times, &t) != -ENOSYS && t.tms_utime > 0 && t.tms_cutime >= 0);
  CHECK(RAW(__NR_statx, 0, 0, 0, STATX_BASIC_STATS, 0) == -EFAULT);  // Rust's std: whether there is one
  int priority = -1;
  CHECK(RAW(__NR_sched_getparam, 0, &priority) == 0 && priority == 0);
  return "ok";
}

// Its own `svc` that takes execute permission from the page it is on (issue 1289): refused on a Mac, whose way back from
// the call would be a SIGBUS. The svc is written here, not in raw(), to be on this function's page.
__attribute__((noinline, aligned(16384))) static const char *mprotect_self(void) {
#ifdef __aarch64__
  long page = sysconf(_SC_PAGESIZE);
  register long x8 __asm__("x8") = 226, x0 __asm__("x0") = (long)&mprotect_self & ~(page - 1);
  register long x1 __asm__("x1") = page, x2 __asm__("x2") = PROT_READ | PROT_WRITE;
  __asm__ volatile("svc #0" : "+r"(x0) : "r"(x8), "r"(x1), "r"(x2) : "memory", "cc");
  long r = x0;
  if (r != -EACCES) FAIL("mprotect gave %ld", r);
#endif
  return "ok";
}

#ifndef FUTEX_LOCK_PI2
#define FUTEX_LOCK_PI2 13
#endif
static struct { _Atomic uint32_t lock; _Atomic uint32_t done; const char *err; } raw_pi;
static void *raw_pi_waiter(void *arg) {
  (void)arg;
  uint32_t self = (uint32_t)RAW(__NR_gettid);
  struct timespec deadline;
  clock_gettime(CLOCK_REALTIME, &deadline);
  deadline.tv_sec += 5;
  long r = RAW(__NR_futex, &raw_pi.lock, FUTEX_LOCK_PI | FUTEX_PRIVATE_FLAG, 0, &deadline, 0, 0);
  if (r != 0) {
    raw_pi.err = "raw FUTEX_LOCK_PI failed in waiter";
    atomic_store(&raw_pi.done, 1);
    return NULL;
  }
  uint32_t w = atomic_load(&raw_pi.lock);
  if ((w & FUTEX_TID_MASK) != self) {
    raw_pi.err = "raw FUTEX_LOCK_PI handed wrong tid to waiter";
  }
  long ur = RAW(__NR_futex, &raw_pi.lock, FUTEX_UNLOCK_PI | FUTEX_PRIVATE_FLAG, 0, 0, 0, 0);
  if (ur != 0 && !raw_pi.err) raw_pi.err = "raw FUTEX_UNLOCK_PI failed in waiter";
  atomic_store(&raw_pi.done, 1);
  return NULL;
}

// Raw PI futex with userspace fast-path acquisition: acquiring the lock word with RAW(__NR_gettid) and unlocking via
// raw FUTEX_UNLOCK_PI must work on the Android main thread (where arm64 Linux swaps tid with pid) and wake a waiter.
static const char *piFutex(void) {
  uint32_t self = (uint32_t)RAW(__NR_gettid);
  CHECK(self != 0);
  // Direct raw lock + unlock cycle.
  atomic_store(&raw_pi.lock, 0);
  CHECK(RAW(__NR_futex, &raw_pi.lock, FUTEX_LOCK_PI | FUTEX_PRIVATE_FLAG, 0, 0, 0, 0) == 0);
  CHECK((atomic_load(&raw_pi.lock) & FUTEX_TID_MASK) == self);
  CHECK(RAW(__NR_futex, &raw_pi.lock, FUTEX_UNLOCK_PI | FUTEX_PRIVATE_FLAG, 0, 0, 0, 0) == 0);
  CHECK(atomic_load(&raw_pi.lock) == 0);
  // Userspace fast-path acquire (puts virtual tid in lock word) + contended raw unlock to a waiting thread.
  atomic_store(&raw_pi.lock, self);
  atomic_store(&raw_pi.done, 0);
  raw_pi.err = NULL;
  pthread_t t;
  CHECK(!pthread_create(&t, NULL, raw_pi_waiter, NULL));
  for (int i = 0; i < 5000 && !(atomic_load(&raw_pi.lock) & FUTEX_WAITERS) && !atomic_load(&raw_pi.done); i++) usleep(1000);
  CHECK(atomic_load(&raw_pi.lock) & FUTEX_WAITERS);
  long ur = RAW(__NR_futex, &raw_pi.lock, FUTEX_UNLOCK_PI | FUTEX_PRIVATE_FLAG, 0, 0, 0, 0);
  pthread_join(t, NULL);
  if (ur != 0) FAIL("raw FUTEX_UNLOCK_PI after userspace fast-path lock returned %ld (tid %u)", ur, self);
  if (raw_pi.err) FAIL("%s", raw_pi.err);
  CHECK(atomic_load(&raw_pi.lock) == 0);
  // Raw scheduler/tgkill calls with raw gettid must also succeed.
  CHECK(RAW(__NR_tgkill, RAW(__NR_getpid), self, 0) == 0);
  uint64_t cpus[16] = {0};
  long an = RAW(__NR_sched_getaffinity, self, sizeof cpus, cpus);
  CHECK(an >= 8 && an <= (long)sizeof cpus && cpus[0]);
#ifdef __aarch64__
  // On arm64 Linux, raw openat/readlinkat on /proc must agree with raw gettid on the Android main thread.
  if (!access("/proc/thread-self/stat", R_OK)) {
    char pbuf[128], main_comm[64] = "", raw_comm[64] = "", stat_buf[256] = "", want[64];
    snprintf(pbuf, sizeof pbuf, "/proc/self/task/%u/comm", self);
    FILE *cf = fopen(pbuf, "re");
    CHECK(cf != NULL);
    size_t cn = fread(main_comm, 1, sizeof main_comm - 1, cf);
    fclose(cf);
    main_comm[cn] = 0;
    long rfd = RAW(__NR_openat, AT_FDCWD, pbuf, O_RDONLY | O_CLOEXEC, 0);
    CHECK(rfd >= 0);
    long rrn = RAW(__NR_read, rfd, raw_comm, sizeof raw_comm - 1);
    RAW(__NR_close, rfd);
    CHECK(rrn > 0);
    raw_comm[rrn] = 0;
    if (strcmp(raw_comm, main_comm)) FAIL("raw openat(%s) gave \"%s\", want \"%s\"", pbuf, raw_comm, main_comm);

    snprintf(pbuf, sizeof pbuf, "/proc/self/task/%u/stat", self);
    rfd = RAW(__NR_openat, AT_FDCWD, pbuf, O_RDONLY | O_CLOEXEC, 0);
    CHECK(rfd >= 0);
    rrn = RAW(__NR_read, rfd, stat_buf, sizeof stat_buf - 1);
    RAW(__NR_close, rfd);
    CHECK(rrn > 0);
    stat_buf[rrn] = 0;
    snprintf(want, sizeof want, "%u (", self);
    if (strncmp(stat_buf, want, strlen(want))) FAIL("raw openat(%s) gave \"%.40s\"", pbuf, stat_buf);

    char link_buf[64] = "";
    long rl = RAW(__NR_readlinkat, AT_FDCWD, "/proc/thread-self", link_buf, sizeof link_buf - 1);
    snprintf(want, sizeof want, "%u/task/%u", self, self);
    CHECK(rl == (long)strlen(want));
    link_buf[rl] = 0;
    if (strcmp(link_buf, want)) FAIL("raw readlinkat(/proc/thread-self) gave \"%s\", want \"%s\"", link_buf, want);
  }
#endif
  return "ok";
}

#ifdef __x86_64__
#ifndef SA_RESTORER
#define SA_RESTORER 0x04000000
#endif
void raw_sigreturn_trampoline(void);
__asm__(".text\n.p2align 4\n.globl raw_sigreturn_trampoline\n.hidden raw_sigreturn_trampoline\n"
    ".type raw_sigreturn_trampoline, %function\nraw_sigreturn_trampoline:\n  movq $15, %rax\n  syscall\n"
    ".size raw_sigreturn_trampoline, .-raw_sigreturn_trampoline\n");
#endif

static __thread int sig_is_main_tls;
static _Atomic int sig_hits, sig_was_main;
static _Atomic long sig_raw_tid;
static void on_timer_sig(int signo) {
  (void)signo;
  atomic_store(&sig_was_main, sig_is_main_tls);
  atomic_store(&sig_raw_tid, RAW(__NR_gettid));
  atomic_fetch_add(&sig_hits, 1);
}

// Verifies on Linux that timer_create (libc, syscall, and arm64 raw svc) with SIGEV_THREAD_ID and fcntl(F_SETOWN_EX)
// with F_OWNER_TID deliver signals to the Android main thread rather than the JVM's initial launcher thread.
static const char *timerTid(void) {
  int (*fn_timer_create)(clockid_t, struct sigevent *, timer_t *) = dlsym(RTLD_DEFAULT, "timer_create");
  int (*fn_timer_settime)(timer_t, int, const struct itimerspec *, struct itimerspec *) = dlsym(RTLD_DEFAULT, "timer_settime");
  int (*fn_timer_delete)(timer_t) = dlsym(RTLD_DEFAULT, "timer_delete");
  if (!fn_timer_create || !fn_timer_settime || !fn_timer_delete) FAIL("missing timer_* symbols");

  pid_t pid = getpid();
  pid_t tid = gettid();
  CHECK(tid == pid);

  uint64_t urg_bit = 1ull << (SIGURG - 1), old_mask = 0;
  CHECK(RAW(__NR_rt_sigprocmask, SIG_UNBLOCK, &urg_bit, &old_mask, 8) == 0);
  struct { void *handler; unsigned long flags; void *restorer; uint64_t mask; } act = {
      on_timer_sig,
#ifdef __x86_64__
      SA_RESTART | SA_RESTORER, raw_sigreturn_trampoline,
#else
      SA_RESTART, NULL,
#endif
      0}, old_act = {0};
  CHECK(RAW(__NR_rt_sigaction, SIGURG, &act, &old_act, 8) == 0);
  sig_is_main_tls = 1;

  struct itimerspec one_ms = {.it_value = {0, 1000000}};
  const char *bad = NULL;

  // 1. libc timer_create with SIGEV_THREAD_ID.
  atomic_store(&sig_hits, 0), atomic_store(&sig_was_main, 0), atomic_store(&sig_raw_tid, 0);
  struct sigevent sev = {0};
  sev.sigev_notify = SIGEV_THREAD_ID;
  sev.sigev_signo = SIGURG;
  sev.sigev_notify_thread_id = tid;
  timer_t tmr = 0;
  if (fn_timer_create(CLOCK_MONOTONIC, &sev, &tmr) != 0) bad = "libc timer_create failed";
  else {
    if (fn_timer_settime(tmr, 0, &one_ms, NULL) != 0) bad = "libc timer_settime failed";
    else {
      for (int i = 0; i < 2000 && atomic_load(&sig_hits) == 0; i++) usleep(1000);
      if (atomic_load(&sig_hits) == 0) bad = "libc timer_create signal never arrived";
      else if (atomic_load(&sig_was_main) != 1) bad = "libc timer_create signal landed on wrong thread";
#ifdef __aarch64__
      else if (atomic_load(&sig_raw_tid) != pid) bad = "libc timer_create handler saw wrong raw gettid";
#endif
    }
    fn_timer_delete(tmr);
  }

  // 2. syscall(__NR_timer_create) with SIGEV_THREAD_ID.
  if (!bad) {
    atomic_store(&sig_hits, 0), atomic_store(&sig_was_main, 0), atomic_store(&sig_raw_tid, 0);
    int ktmr = -1;
    if (syscall(__NR_timer_create, CLOCK_MONOTONIC, &sev, &ktmr) != 0) bad = "SYS_timer_create failed";
    else {
      if (syscall(__NR_timer_settime, ktmr, 0, &one_ms, NULL) != 0) bad = "SYS_timer_settime failed";
      else {
        for (int i = 0; i < 2000 && atomic_load(&sig_hits) == 0; i++) usleep(1000);
        if (atomic_load(&sig_hits) == 0) bad = "SYS_timer_create signal never arrived";
        else if (atomic_load(&sig_was_main) != 1) bad = "SYS_timer_create signal landed on wrong thread";
#ifdef __aarch64__
        else if (atomic_load(&sig_raw_tid) != pid) bad = "SYS_timer_create handler saw wrong raw gettid";
#endif
      }
      (void)syscall(__NR_timer_delete, ktmr);
    }
  }

#ifdef __aarch64__
  // 3. arm64 raw svc #0 __NR_timer_create (107) with SIGEV_THREAD_ID.
  if (!bad) {
    atomic_store(&sig_hits, 0), atomic_store(&sig_was_main, 0), atomic_store(&sig_raw_tid, 0);
    struct sigevent rsev = {0};
    rsev.sigev_notify = SIGEV_THREAD_ID;
    rsev.sigev_signo = SIGURG;
    rsev.sigev_notify_thread_id = (pid_t)RAW(__NR_gettid);
    int ktmr = -1;
    if (RAW(__NR_timer_create, CLOCK_MONOTONIC, &rsev, &ktmr) != 0) bad = "raw timer_create failed";
    else {
      if (RAW(__NR_timer_settime, ktmr, 0, &one_ms, 0) != 0) bad = "raw timer_settime failed";
      else {
        for (int i = 0; i < 2000 && atomic_load(&sig_hits) == 0; i++) usleep(1000);
        if (atomic_load(&sig_hits) == 0) bad = "raw timer_create signal never arrived";
        else if (atomic_load(&sig_was_main) != 1) bad = "raw timer_create signal landed on wrong thread";
        else if (atomic_load(&sig_raw_tid) != pid) bad = "raw timer_create handler saw wrong raw gettid";
      }
      RAW(__NR_timer_delete, ktmr);
    }
  }
#endif

  // 4. fcntl(F_SETOWN_EX) with F_OWNER_TID + F_SETSIG(SIGURG) + O_ASYNC on a pipe (libc, syscall, and arm64 raw).
  for (int mode = 0; mode < 3 && !bad; mode++) {
#ifndef __aarch64__
    if (mode == 2) continue;
#endif
    int p[2];
    if (pipe(p) != 0) { bad = "pipe failed for F_SETOWN_EX"; break; }
    struct f_owner_ex ex = {.type = F_OWNER_TID, .pid = mode == 2 ? (pid_t)RAW(__NR_gettid) : tid};
    struct f_owner_ex got = {.type = -1, .pid = -1};
    long sr = mode == 0 ? fcntl(p[0], F_SETOWN_EX, &ex)
            : mode == 1 ? syscall(__NR_fcntl, p[0], F_SETOWN_EX, &ex)
            : RAW(__NR_fcntl, p[0], F_SETOWN_EX, &ex);
    long gr = mode == 0 ? fcntl(p[0], F_GETOWN_EX, &got)
            : mode == 1 ? syscall(__NR_fcntl, p[0], F_GETOWN_EX, &got)
            : RAW(__NR_fcntl, p[0], F_GETOWN_EX, &got);
    if (sr != 0 || gr != 0 || got.type != F_OWNER_TID || got.pid != tid) {
      bad = mode == 0 ? "libc F_SETOWN_EX/F_GETOWN_EX mismatch"
          : mode == 1 ? "SYS_fcntl F_SETOWN_EX/F_GETOWN_EX mismatch"
          : "raw fcntl F_SETOWN_EX/F_GETOWN_EX mismatch";
    } else if (fcntl(p[0], F_SETSIG, SIGURG) != 0 || fcntl(p[0], F_SETFL, fcntl(p[0], F_GETFL) | O_ASYNC) != 0) {
      bad = "F_SETSIG/O_ASYNC setup failed";
    } else {
      atomic_store(&sig_hits, 0), atomic_store(&sig_was_main, 0), atomic_store(&sig_raw_tid, 0);
      if (write(p[1], "x", 1) != 1) bad = "pipe write for F_SETOWN_EX failed";
      else {
        for (int i = 0; i < 2000 && atomic_load(&sig_hits) == 0; i++) usleep(1000);
        if (atomic_load(&sig_hits) == 0) bad = "F_SETOWN_EX signal never arrived";
        else if (atomic_load(&sig_was_main) != 1) bad = "F_SETOWN_EX signal landed on wrong thread";
      }
    }
    close(p[0]), close(p[1]);
  }

  sig_is_main_tls = 0;
  RAW(__NR_rt_sigaction, SIGURG, &old_act, 0, 8);
  RAW(__NR_rt_sigprocmask, SIG_SETMASK, &old_mask, 0, 8);
  return bad ? bad : "ok";
}

#ifdef __aarch64__
static struct {
  _Atomic uint32_t lock;
  _Atomic int hits, bad, release;
  long want_tid, pid;
} reent;

static void on_reent_sig(int signo) {
  (void)signo;
  long t = RAW(__NR_gettid);
  long r = RAW(__NR_tgkill, reent.pid, t, 0);
  if (sig_is_main_tls != 1 || t != reent.want_tid || r != 0) atomic_store(&reent.bad, 1);
  atomic_fetch_add(&reent.hits, 1);
}

static void *reent_holder(void *arg) {
  (void)arg;
  if (RAW(__NR_futex, &reent.lock, FUTEX_LOCK_PI | FUTEX_PRIVATE_FLAG, 0, 0, 0, 0) != 0) {
    atomic_store(&reent.bad, 2);
    return NULL;
  }
  atomic_store(&reent.release, 1);
  // Wait for the main thread to block inside raw FUTEX_LOCK_PI (setting FUTEX_WAITERS).
  for (int i = 0; i < 5000 && !(atomic_load(&reent.lock) & FUTEX_WAITERS); i++) usleep(1000);
  if (!(atomic_load(&reent.lock) & FUTEX_WAITERS)) {
    atomic_store(&reent.bad, 3);
  } else {
    for (int round = 1; round <= 5; round++) {
      if (RAW(__NR_tgkill, reent.pid, reent.want_tid, SIGURG) != 0) {
        atomic_store(&reent.bad, 4);
        break;
      }
      for (int i = 0; i < 2000 && atomic_load(&reent.hits) < round; i++) usleep(1000);
      if (atomic_load(&reent.hits) < round) {
        atomic_store(&reent.bad, 5);
        break;
      }
    }
  }
  if (RAW(__NR_futex, &reent.lock, FUTEX_UNLOCK_PI | FUTEX_PRIVATE_FLAG, 0, 0, 0, 0) != 0) {
    atomic_store(&reent.bad, 6);
  }
  return NULL;
}

// Reentrancy of the arm64 raw dispatcher: while the Android main thread is blocked inside an intercepted raw PI futex,
// a signal handler on the same thread invokes raw gettid and raw tgkill without clobbering the outer call's frame.
static const char *reentrant(void) {
  long pid = RAW(__NR_getpid), self = RAW(__NR_gettid);
  CHECK(pid > 0 && self == pid);
  atomic_store(&reent.lock, 0);
  atomic_store(&reent.hits, 0);
  atomic_store(&reent.bad, 0);
  atomic_store(&reent.release, 0);
  reent.want_tid = self;
  reent.pid = pid;

  uint64_t urg_bit = 1ull << (SIGURG - 1), old_mask = 0;
  CHECK(RAW(__NR_rt_sigprocmask, SIG_UNBLOCK, &urg_bit, &old_mask, 8) == 0);
  struct { void *handler; unsigned long flags; void *restorer; uint64_t mask; } act = {on_reent_sig, SA_RESTART, NULL, 0}, old_act = {0};
  CHECK(RAW(__NR_rt_sigaction, SIGURG, &act, &old_act, 8) == 0);
  sig_is_main_tls = 1;

  pthread_t t;
  const char *bad = NULL;
  if (pthread_create(&t, NULL, reent_holder, NULL) != 0) {
    bad = "pthread_create failed";
  } else {
    for (int i = 0; i < 5000 && !atomic_load(&reent.release) && !atomic_load(&reent.bad); i++) usleep(1000);
    struct timespec deadline;
    clock_gettime(CLOCK_REALTIME, &deadline);
    deadline.tv_sec += 5;
    long r = RAW(__NR_futex, &reent.lock, FUTEX_LOCK_PI | FUTEX_PRIVATE_FLAG, 0, &deadline, 0, 0);
    pthread_join(t, NULL);
    if (r != 0) bad = "outer raw FUTEX_LOCK_PI failed after nested signal";
    else if ((atomic_load(&reent.lock) & FUTEX_TID_MASK) != (uint32_t)self) bad = "outer raw FUTEX_LOCK_PI got wrong owner tid";
    else if (RAW(__NR_futex, &reent.lock, FUTEX_UNLOCK_PI | FUTEX_PRIVATE_FLAG, 0, 0, 0, 0) != 0) bad = "outer raw FUTEX_UNLOCK_PI failed";
    else if (atomic_load(&reent.bad) != 0) bad = "nested signal handler or helper reported failure";
    else if (atomic_load(&reent.hits) != 5) bad = "nested signal handler did not run 5 times";
  }

  sig_is_main_tls = 0;
  RAW(__NR_rt_sigaction, SIGURG, &old_act, 0, 8);
  RAW(__NR_rt_sigprocmask, SIG_SETMASK, &old_mask, 0, 8);
  if (bad) FAIL("%s (hits=%d bad=%d)", bad, atomic_load(&reent.hits), atomic_load(&reent.bad));
  return "ok";
}
#else
static const char *reentrant(void) { return "ok"; }
#endif

const char *check_thread_ids(const char *name);  // threadidfixture.c

long raw_write_on_stack(void *stack, int fd, const void *buf, size_t len);
ssize_t call_write_on_stack(void *stack, ssize_t (*fn)(int, const void *, size_t), int fd, const void *buf, size_t len);
#ifdef __aarch64__
__asm__(".text\n.p2align 2\n.globl raw_write_on_stack\n.hidden raw_write_on_stack\n.type raw_write_on_stack, %function\nraw_write_on_stack:\n"
    "  stp x19, x30, [sp, #-16]!\n  mov x19, sp\n  mov sp, x0\n"
    "  mov x0, x1\n  mov x1, x2\n  mov x2, x3\n  mov x8, #64\n  svc #0\n"
    "  mov sp, x19\n  ldp x19, x30, [sp], #16\n  ret\n"
    ".size raw_write_on_stack, .-raw_write_on_stack\n"
    ".p2align 2\n.globl call_write_on_stack\n.hidden call_write_on_stack\n.type call_write_on_stack, %function\ncall_write_on_stack:\n"
    "  stp x19, x30, [sp, #-16]!\n  mov x19, sp\n  mov sp, x0\n"
    "  mov x16, x1\n  mov x0, x2\n  mov x1, x3\n  mov x2, x4\n  blr x16\n"
    "  mov sp, x19\n  ldp x19, x30, [sp], #16\n  ret\n"
    ".size call_write_on_stack, .-call_write_on_stack\n");
#else
__asm__(".text\n.p2align 4\n.globl raw_write_on_stack\n.hidden raw_write_on_stack\n.type raw_write_on_stack, @function\nraw_write_on_stack:\n"
    "  pushq %rbx\n  movq %rsp, %rbx\n  movq %rdi, %rsp\n"
    "  movl %esi, %edi\n  movq %rdx, %rsi\n  movq %rcx, %rdx\n  movl $1, %eax\n  syscall\n"
    "  movq %rbx, %rsp\n  popq %rbx\n  ret\n"
    ".size raw_write_on_stack, .-raw_write_on_stack\n"
    ".p2align 4\n.globl call_write_on_stack\n.hidden call_write_on_stack\n.type call_write_on_stack, @function\ncall_write_on_stack:\n"
    "  pushq %rbx\n  movq %rsp, %rbx\n  movq %rdi, %rsp\n"
    "  movq %rsi, %rax\n  movl %edx, %edi\n  movq %rcx, %rsi\n  movq %r8, %rdx\n  callq *%rax\n"
    "  movq %rbx, %rsp\n  popq %rbx\n  ret\n"
    ".size call_write_on_stack, .-call_write_on_stack\n");
#endif

static void on_pipe(int sig, siginfo_t *info, void *context) {
  (void)sig; (void)info; (void)context;
}

// Go's c-shared runtime gives each OS thread an alternate signal stack, unblocks SIGPIPE with a raw rt_sigprocmask, and
// calls bionic's sigaction with SA_ONSTACK. HotSpot catches SIGPIPE in user space to ignore it: without SA_ONSTACK on
// that host handler, writing to a broken pipe or reset socket from a small goroutine stack pushes the signal frame past
// the bottom of the goroutine stack into the next one.
static char pipe_err[256];
static void *pipe_worker(void *arg) {
  (void)arg;
  size_t page = (size_t)sysconf(_SC_PAGESIZE), canary_len = 16384, room = 1024, map_len = page + canary_len + 4096;
  unsigned char *alt = mmap(NULL, 65536, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
  unsigned char *p = mmap(NULL, map_len, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
  if (alt == MAP_FAILED || p == MAP_FAILED) {
    if (alt != MAP_FAILED) munmap(alt, 65536);
    if (p != MAP_FAILED) munmap(p, map_len);
    snprintf(pipe_err, sizeof pipe_err, "mmap failed");
    return pipe_err;
  }
  if (mprotect(p, page, PROT_NONE)) {
    munmap(p, map_len), munmap(alt, 65536);
    snprintf(pipe_err, sizeof pipe_err, "mprotect failed");
    return pipe_err;
  }
  stack_t stack = {.ss_sp = alt, .ss_size = 65536}, old_stack;
  if (sigaltstack(&stack, &old_stack)) {
    snprintf(pipe_err, sizeof pipe_err, "sigaltstack: errno %d", errno);
    munmap(p, map_len), munmap(alt, 65536);
    return pipe_err;
  }
  struct sigaction act, before;
  memset(&act, 0, sizeof act);
  act.sa_sigaction = on_pipe;
  act.sa_flags = SA_SIGINFO | SA_ONSTACK;
  if (sigaction(SIGPIPE, &act, &before)) {
    snprintf(pipe_err, sizeof pipe_err, "sigaction: errno %d", errno);
    old_stack.ss_flags &= ~SS_ONSTACK;
    sigaltstack(&old_stack, NULL);
    munmap(p, map_len), munmap(alt, 65536);
    return pipe_err;
  }
  uint64_t pipe_mask = 1ull << (SIGPIPE - 1), old_mask = 0;
  if (RAW(__NR_rt_sigprocmask, SIG_UNBLOCK, &pipe_mask, &old_mask, 8)) {
    snprintf(pipe_err, sizeof pipe_err, "rt_sigprocmask failed");
    sigaction(SIGPIPE, &before, NULL);
    old_stack.ss_flags &= ~SS_ONSTACK;
    sigaltstack(&old_stack, NULL);
    munmap(p, map_len), munmap(alt, 65536);
    return pipe_err;
  }
  (void)write(-1, "", 0);  // resolve imports and errno TLS before switching sp
  int fds[2];
  if (pipe(fds)) {
    snprintf(pipe_err, sizeof pipe_err, "pipe: errno %d", errno);
    RAW(__NR_rt_sigprocmask, SIG_SETMASK, &old_mask, 0, 8);
    sigaction(SIGPIPE, &before, NULL);
    old_stack.ss_flags &= ~SS_ONSTACK;
    sigaltstack(&old_stack, NULL);
    munmap(p, map_len), munmap(alt, 65536);
    return pipe_err;
  }
  close(fds[0]);
  unsigned char *canary = p + page, *stack_lo = canary + canary_len, *small_sp = stack_lo + room;
  char byte = 'x';
  const char *bad = NULL;
  for (int mode = 0; mode < 2 && !bad; mode++) {
    memset(canary, 0xa5, canary_len);
    errno = 0;
    long r = mode == 0 ? raw_write_on_stack(small_sp, fds[1], &byte, 1)
                       : (long)call_write_on_stack(small_sp, write, fds[1], &byte, 1);
    int w_errno = errno;
    size_t touched = 0;
    for (size_t i = 0; i < canary_len; i++) {
      if (canary[i] != 0xa5) { touched = canary_len - i; break; }
    }
    if (mode == 0 && r != -EPIPE) {
      snprintf(pipe_err, sizeof pipe_err, "raw write returned %ld, expected %d", r, -EPIPE);
      bad = pipe_err;
    } else if (mode == 1 && (r != -1 || w_errno != EPIPE)) {
      snprintf(pipe_err, sizeof pipe_err, "write returned %ld (errno %d), expected -1 (EPIPE)", r, w_errno);
      bad = pipe_err;
    } else if (touched) {
      snprintf(pipe_err, sizeof pipe_err, "SIGPIPE (%s) overflowed %zu bytes below stack base", mode == 0 ? "raw" : "libc", touched);
      bad = pipe_err;
    }
  }
  close(fds[1]);
  RAW(__NR_rt_sigprocmask, SIG_SETMASK, &old_mask, 0, 8);
  sigaction(SIGPIPE, &before, NULL);
  old_stack.ss_flags &= ~SS_ONSTACK;
  sigaltstack(&old_stack, NULL);
  munmap(p, map_len);
  munmap(alt, 65536);
  return (void *)bad;
}

static const char *pipeStack(void) {
  pthread_t t;
  CHECK(!pthread_create(&t, NULL, pipe_worker, NULL));
  void *r = NULL;
  CHECK(!pthread_join(t, &r));
  if (r) return (const char *)r;
  return "ok";
}

JNIEXPORT jstring JNICALL Java_dev_apksim_composeapp_RawFixture_check(JNIEnv *env, jobject self, jstring jname, jstring jdir) {
  (void)self;
  const char *name = (*env)->GetStringUTFChars(env, jname, NULL), *dir = (*env)->GetStringUTFChars(env, jdir, NULL);
  const char *r = check_thread_ids(name);
  if (!strcmp(name, "ids")) r = ids();
  if (!strcmp(name, "registers")) r = registers();
  if (!strcmp(name, "threadSlot")) r = threadSlot();
  if (!strcmp(name, "futex")) r = futex();
  if (!strcmp(name, "futexFar")) r = futexFar();
  if (!strcmp(name, "piFutex")) r = piFutex();
  if (!strcmp(name, "timerTid")) r = timerTid();
  if (!strcmp(name, "reentrant")) r = reentrant();
  if (!strcmp(name, "files")) r = files(dir);
  if (!strcmp(name, "kernel")) r = kernel();
  if (!strcmp(name, "fault")) r = fault(0);
  if (!strcmp(name, "rawFault")) r = fault(1);
  if (!strcmp(name, "events")) r = events();
  if (!strcmp(name, "timer")) r = timer();
  if (!strcmp(name, "policies")) r = policies();
  if (!strcmp(name, "memoryNames")) r = memoryNames();
  if (!strcmp(name, "mprotectSelf")) r = mprotect_self();
  if (!strcmp(name, "output")) r = output();
  if (!strcmp(name, "children")) r = children();
  if (!strcmp(name, "ownPopen")) r = ownPopen();
  if (!strcmp(name, "moreCalls")) r = moreCalls(dir);
  if (!strcmp(name, "pipeStack")) r = pipeStack();
  (*env)->ReleaseStringUTFChars(env, jname, name);
  (*env)->ReleaseStringUTFChars(env, jdir, dir);
  return (*env)->NewStringUTF(env, r);
}
