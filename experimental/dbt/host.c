// The translator (native/dbt.c) in an ordinary process: loads guest.so twice, as executable code and as data to
// translate, checks every case and times both. Usage: host guest.so
#include <sys/wait.h>
#include <sys/time.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <libkern/OSCacheControl.h>
#include <mach/thread_status.h>
#include <pthread.h>
#include <setjmp.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/ucontext.h>
#include <time.h>
#include <unistd.h>
#include "../../native/dbt.h"

typedef struct { uint32_t type, flags; uint64_t off, vaddr, paddr, filesz, memsz, align; } Phdr;
typedef struct { uint32_t name; uint8_t info, other; uint16_t shndx; uint64_t value, size; } Sym;
typedef struct { uint64_t off, info; int64_t add; } Rela;
typedef struct { char *base; Sym *sym; const char *str; size_t syms; uintptr_t code_lo, code_hi; uint64_t code_off; } Lib;

static void fail_(const char *what) { perror(what); exit(2); }
static void *import(const char *n) {
  void *p = dlsym(RTLD_DEFAULT, n);
  if (!p) fprintf(stderr, "no import %s\n", n);
  return p;
}
static Lib load(const char *file, size_t size, int translate) {
  Lib l = {0};
  const Phdr *ph = (const Phdr *)(file + *(const uint64_t *)(file + 32));
  int n = *(const uint16_t *)(file + 56);
  uint64_t span = 0, *d = NULL, rela[2] = {0}, relasz[2] = {0};
  for (int i = 0; i < n; i++) if (ph[i].type == 1 && ph[i].vaddr + ph[i].memsz > span) span = ph[i].vaddr + ph[i].memsz;
  l.base = mmap(NULL, (span + 16383) & ~16383ull, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANON, -1, 0);
  for (int i = 0; i < n; i++) {
    if (ph[i].type == 1) memcpy(l.base + ph[i].vaddr, file + ph[i].off, ph[i].filesz);
    if (ph[i].type == 2) d = (uint64_t *)(l.base + ph[i].vaddr);
  }
  for (; *d; d += 2) switch (*d) {
    case 5: l.str = l.base + d[1]; break;
    case 6: l.sym = (Sym *)(l.base + d[1]); break;
    case 7: rela[0] = d[1]; break;
    case 8: relasz[0] = d[1]; break;
    case 23: rela[1] = d[1]; break;
    case 2: relasz[1] = d[1]; break;
  }
  l.syms = (size_t)((Sym *)l.str - l.sym);
  for (int k = 0; k < 2; k++) for (Rela *r = (Rela *)(l.base + rela[k]), *e = (Rela *)((char *)r + relasz[k]); r < e; r++) {
    Sym *s = &l.sym[r->info >> 32];
    uint64_t v = (uint32_t)r->info == 1027 ? (uint64_t)l.base : s->shndx ? (uint64_t)l.base + s->value : (uint64_t)import(l.str + s->name);
    *(uint64_t *)(l.base + r->off) = v + (uint64_t)r->add;
  }
  for (int i = 0; i < n; i++) if (ph[i].type == 1 && ph[i].flags & 1) {
    uintptr_t lo = (uintptr_t)l.base + (ph[i].vaddr & ~16383ull), hi = ((uintptr_t)l.base + ph[i].vaddr + ph[i].memsz + 16383) & ~16383ull;
    l.code_lo = (uintptr_t)l.base + ph[i].vaddr, l.code_hi = l.code_lo + ph[i].filesz, l.code_off = ph[i].off;
    sys_icache_invalidate((void *)lo, hi - lo);
    if (mprotect((void *)lo, hi - lo, translate ? PROT_READ : PROT_READ | PROT_EXEC)) fail_("mprotect");
    if (translate) dbt_add(lo, hi);
  }
  return l;
}
static void *find(Lib *l, const char *name) {
  for (Sym *s = l->sym; (char *)s < l->str; s++) if (s->shndx && !strcmp(l->str + s->name, name)) return l->base + s->value;
  fprintf(stderr, "no %s\n", name);
  exit(2);
}

static pthread_key_t key;
static void first_use(void) { uint64_t *b = calloc(64, 8); b[16 + 5] = 0x5afe; pthread_setspecific(key, b + 16); }
static volatile int jump_out;
static long (*guest_pid)(void);
static volatile long usr1_pid;
static void svc(uint64_t *x, uint64_t next) {
  switch (x[8]) {
    case 131: x[0] = (uint64_t)-raise(SIGUSR1); break;  // tgkill: the handler runs inside the system call
    case 56: {  // openat
      int fd = open((const char *)x[1], (int)x[2]);
      x[0] = fd < 0 ? (uint64_t)-(int64_t)errno : (uint64_t)fd;
      break;
    }
    case 64: x[0] = (uint64_t)write((int)x[0], (void *)x[1], x[2]); break;
    case 172: x[0] = (uint64_t)getpid(); break;
    default: x[0] = (uint64_t)-38;
  }
}
static uintptr_t dbt_guest_pid;
static jmp_buf out_of_svc;
static void on_usr1(int sig) { if (jump_out) longjmp(out_of_svc, 1); usr1_pid = guest_pid(); }
static int ticks;
// Translated anew each time, so that the handler wants the translator's lock.
static void on_tick(int sig) { dbt_invalidate(dbt_guest_pid, dbt_guest_pid + 64); if (guest_pid() == getpid()) ticks++; }
static uintptr_t crash_pc, crash_fn, crash_address;
static sigjmp_buf after;
static void on_fault(int sig, siginfo_t *info, void *context) {
  if (dbt_fault(context)) return;
  _STRUCT_ARM_THREAD_STATE64 *s = &((ucontext_t *)context)->uc_mcontext->__ss;
  uintptr_t pc = (uintptr_t)arm_thread_state64_get_pc(*s);
  crash_pc = (uintptr_t)dbt_guest((void *)pc);
  if (crash_fn && crash_pc >= crash_fn && crash_pc < crash_fn + 64) { crash_fn = 0, crash_address = (uintptr_t)info->si_addr; siglongjmp(after, 1); }
  fprintf(stderr, "signal %d pc %lx guest %lx addr %p\n", sig, pc, crash_pc, info->si_addr);
  _exit(3);
}

static double seconds(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return (double)t.tv_sec + (double)t.tv_nsec * 1e-9; }
static int bad;
#define CHECK(what, ok) do { int o_ = (ok); printf("%-34s %s\n", what, o_ ? "ok" : "WRONG"); fflush(stdout); bad += !o_; } while (0)
#define CALL(fn, type, ...) (((type)(fn))(__VA_ARGS__))
#define TIME(what, name, type, ...) do { \
  double t_[2] = {1e9, 1e9}; int same = 1; __typeof__(CALL(find(&n, name), type, __VA_ARGS__)) r_[2]; \
  for (int k = 0; k < 7; k++) for (int w = 0; w < 2; w++) { \
    void *f_ = dbt_entry(find(w ? &g : &n, name)); double t0 = seconds(); r_[w] = CALL(f_, type, __VA_ARGS__); \
    t0 = seconds() - t0; if (t0 < t_[w]) t_[w] = t0; } \
  same = !memcmp(&r_[0], &r_[1], sizeof r_[0]); bad += !same; \
  printf("%-34s native %8.3f ms  translated %8.3f ms  x%.2f %s\n", what, t_[0] * 1e3, t_[1] * 1e3, t_[1] / t_[0], same ? "" : "DIFFERENT"); } while (0)
static int host_fn(int i) { return i ^ 3; }

int main(int argc, char **argv) {
  int fd = open(argv[1], O_RDONLY);
  struct stat st;
  if (fd < 0 || fstat(fd, &st)) fail_(argv[1]);
  char *file = mmap(NULL, (size_t)st.st_size, PROT_READ, MAP_PRIVATE, fd, 0);
  pthread_key_create(&key, NULL);
  if (dbt_init(&(DbtHost){(unsigned)key, first_use, svc})) fail_("dbt_init");
  struct sigaction sa = {.sa_sigaction = on_fault, .sa_flags = SA_SIGINFO};
  sigaction(SIGBUS, &sa, NULL), sigaction(SIGSEGV, &sa, NULL);
  Lib n = load(file, (size_t)st.st_size, 0), g = load(file, (size_t)st.st_size, 1);

  typedef uint64_t (*U)(void); typedef long (*L)(void); typedef int (*I)(void); typedef int (*II)(int);
  typedef uint64_t (*Hash)(size_t, size_t); typedef uint64_t (*Mix)(const void *, size_t, int);
  typedef float (*Neon)(float *, const float *, size_t, int); typedef int (*Cb)(int (*)(int), int);
  U tp = (U)find(&g, "g_tp");   // called at the guest's address: by the fault
  uint64_t t = tp();
  CHECK("mrs tpidr_el0", t && t == (uint64_t)pthread_getspecific(key) && tp() == t);
  CHECK("mrs ctr_el0", ((U)find(&g, "g_ctr"))() == 0x0004000400040004u);
  CHECK("svc getpid", ((L)find(&g, "g_getpid"))() == getpid());
  CHECK("svc write", ((long (*)(int, const char *, long))find(&g, "g_write"))(1, "written by the guest\n", 21) == 21);
  CHECK("svc unknown: -ENOSYS", ((L)find(&g, "g_bad"))() == -38);
  CHECK("svc keeps registers and flags", ((L)find(&g, "g_svc_keeps"))() == 0);
  CHECK("literals", ((L)find(&g, "g_literals"))() == 1);
  CHECK("qsort: guest, host, guest", ((I)find(&g, "g_qsort"))() == 1);
  long space[64];
  CHECK("setjmp, longjmp", ((int (*)(void *))find(&g, "g_longjmp"))(space) == 49);
  CHECK("8 threads, ldaxr and LSE", ((I)find(&g, "g_threads"))() == 1);
  long want = 0; for (long i = 30000000; i; i--) want = (want + i) ^ 1;
  CHECK("x18 over time slices", ((long (*)(long))find(&g, "g_x18"))(30000000) == want);
  {
    typedef uint64_t (*Forms)(uint64_t, uint64_t *);
    Forms cpu = (Forms)find(&n, "g_x28_forms"), dbt = (Forms)dbt_entry(find(&g, "g_x18_forms"));
    int wrong = 0;
    for (uint64_t seed = 0; seed < 1000000; seed++) {
      uint64_t m[2][16];
      for (int k = 0; k < 2; k++) for (int j = 0; j < 16; j++) m[k][j] = (seed + (uint64_t)j) * 0x9e3779b97f4a7c15u;
      wrong += dbt(seed, m[0]) != cpu(seed, m[1]) || memcmp(m[0], m[1], sizeof m[0]) != 0;
    }
    int system = ((I)dbt_entry(find(&g, "g_x18_system")))();
    CHECK("x18 in mrs, msr, dc and ic", !system);
    if (system) printf("  wrong 0x%x (tp, load, ctr, nzcv, x18 after)\n", system);
    CHECK("x18 in every form, 1M seeds", !wrong && !dbt_stats.x18_left);
    if (wrong || dbt_stats.x18_left) printf("  %d differ, %llu left\n", wrong, dbt_stats.x18_left);
  }
  size_t size = g.code_hi - g.code_lo, at = g.code_lo - (uintptr_t)g.base;
  uint64_t of_file = CALL(find(&n, "g_mix"), Mix, file + g.code_off, size, 1);
  CHECK("own code hashes as the file's", ((Hash)find(&g, "g_self_hash"))(at, size) == of_file);
  int (*crash)(int *) = (int (*)(int *))find(&g, "g_crash");
  crash_fn = (uintptr_t)crash;
  if (!sigsetjmp(after, 1)) { crash((int *)16); CHECK("a fault's guest pc", 0); }
  else CHECK("a fault's guest pc", crash_pc == (uintptr_t)crash);
  sigaction(SIGILL, &sa, NULL);
  void (*no_literal)(void) = (void (*)(void))find(&g, "g_no_literal");
  crash_fn = (uintptr_t)no_literal;
  if (!sigsetjmp(after, 1)) { ((void (*)(void))dbt_entry((void *)no_literal))(); CHECK("an unallocated literal load faults", 0); }
  else CHECK("an unallocated literal load faults", crash_pc == (uintptr_t)no_literal);
  long (*openat_)(const char *, long *) = (long (*)(const char *, long *))find(&g, "g_openat");
  long got[3];
  CHECK("openat of no file: -2, errno 2, -1", openat_("/no/such/file", got) == -1 && got[0] == -ENOENT && got[1] == ENOENT && !got[2]);
  long opened = openat_(argv[1], got);
  CHECK("openat of a file: its number", opened > 2 && got[0] == opened && !got[1] && !got[2]);
  close((int)opened);
  for (int w = 0; w < 2; w++) {  // as the CPU, and translated
    long (*null_file)(void *) = (long (*)(void *))find(w ? &g : &n, "g_null_file");
    crash_fn = (uintptr_t)null_file, crash_address = 0;
    if (!sigsetjmp(after, 1)) null_file(NULL), crash_address = 0;
    CHECK(w ? "a NULL FILE faults, translated" : "a NULL FILE faults, by the CPU", crash_address == 0x58 && *(uint32_t *)crash_pc == 0xf9402e88);
  }
  I patched = (I)find(&g, "g_patched");
  int before = patched();
  uintptr_t page = (uintptr_t)patched & ~16383ul;
  mprotect((void *)page, 16384, PROT_READ | PROT_WRITE);
  uint32_t *w = (uint32_t *)patched;
  while ((*w & 0xffe0001f) != 0x52800000) w++;
  *w = 0x52800000 | 2 << 5;
  mprotect((void *)page, 16384, PROT_READ);
  int stale = patched();
  ((void (*)(void *))find(&g, "g_flush"))(w);
  CHECK("code written, then ic ivau", before == 1 && stale == 1 && patched() == 2);

  long small[2] = {0, -1};
  CHECK("128 bytes of stack", ((long (*)(long *))find(&g, "g_small_stack"))(small) == 0 && small[0] == getpid() + 42 && small[1] == 0);
  int (*far)(int (*)(int), long) = (int (*)(int (*)(int), long))find(&g, "g_far_calls");
  far(host_fn, 2);
  uint64_t bytes = dbt_stats.bytes = 0;
  far(host_fn, 200000);
  I one = (I)find(&g, "g_patched");
  dbt_invalidate((uintptr_t)one, (uintptr_t)one + 4), one();  // has the size counted
  CHECK("returns that share a slot take no room", dbt_stats.exits > 200000 && dbt_stats.bytes < 4 << 20 && !bytes);
  // A handler that is translated too, inside a system call; then one that leaves it, more often than the stack has frames.
  guest_pid = (long (*)(void))dbt_entry(find(&g, "g_getpid"));
  L kill_ = (L)find(&g, "g_kill");
  signal(SIGUSR1, on_usr1);
  int nested = 1;
  for (int i = 0; i < 1000; i++) usr1_pid = 0, nested &= kill_() == 0 && usr1_pid == getpid();
  CHECK("a signal inside a system call", nested);
  jump_out = 1;
  for (volatile int i = 0; i < 1000; i++) if (!setjmp(out_of_svc)) kill_(), nested = 0;
  jump_out = 0;
  CHECK("a handler that leaves it by longjmp", nested && guest_pid() == getpid());
  // Signals at any point of a translation, whose handler has code to translate too.
  dbt_guest_pid = (uintptr_t)find(&g, "g_getpid");
  signal(SIGALRM, on_tick);
  struct itimerval every = {{0, 200}, {0, 200}}, never = {0};
  setitimer(ITIMER_REAL, &every, NULL);
  uintptr_t bad_ = (uintptr_t)find(&g, "g_bad");
  void *bad_entry = dbt_entry((void *)bad_);
  for (double t = seconds() + 1; seconds() < t;) dbt_invalidate(bad_, bad_ + 64), ((L)bad_entry)();
  setitimer(ITIMER_REAL, &never, NULL);
  CHECK("signals while code is translated", ticks > 500);

  // A full cache: a child of its own writes over the same code until there is no room, says so and ends.
  fflush(stdout);
  int words[2], status = 0;
  static char last[16384];  // the line about it comes after one for each quarter more code
  pipe(words);
  pid_t child = fork();
  if (!child) {
    signal(SIGABRT, SIG_DFL), dup2(words[1], 2);
    uintptr_t sw = (uintptr_t)find(&g, "g_switch");
    void *sw_entry = dbt_entry((void *)sw);
    dbt_room_left(1 << 20);
    for (;;) dbt_invalidate(sw, sw + 512), ((II)sw_entry)(16);
  }
  close(words[1]);
  for (ssize_t n, have = 0; have < (ssize_t)sizeof last - 1 && (n = read(words[0], last + have, sizeof last - 1 - have)) > 0; have += n) {}
  close(words[0]);
  waitpid(child, &status, 0);
  if (!strstr(last, "full")) printf("status %x: %s\n", status, last);
  CHECK("a full cache ends the process and says so", WIFSIGNALED(status) && WTERMSIG(status) == SIGABRT && strstr(last, "full"));

  static uint8_t data[65536]; static float fa[4096], fb[4096];
  for (int i = 0; i < 65536; i++) data[i] = (uint8_t)(i * 31);
  for (int i = 0; i < 4096; i++) fa[i] = (float)i, fb[i] = (float)(i % 17);
  TIME("hash, tight loop", "g_mix", Mix, data, sizeof data, 200);
  TIME("NEON", "g_neon", Neon, fa, fb, 4096, 5000);
  TIME("fib(30): calls and returns", "g_fib", II, 30);
  TIME("indirect calls", "g_indirect", II, 3000000);
  TIME("switch", "g_switch", II, 3000000);
  TIME("host function, 1M calls", "g_host_calls", Cb, host_fn, 1000000);
  void *fg = dbt_entry(find(&g, "g_fib_guarded"));
  double t0 = seconds(); ((II)fg)(30); printf("fib(30), stack guard: translated %.3f ms\n", (seconds() - t0) * 1e3);
  t0 = seconds(); for (int i = 0; i < 100000; i++) tp(); printf("host calls the guest's address (a fault each): %.2f us\n", (seconds() - t0) * 10);
  L pid = (L)dbt_entry(find(&g, "g_getpid"));
  t0 = seconds(); for (int i = 0; i < 1000000; i++) pid(); printf("svc getpid: %.1f ns\n", (seconds() - t0) * 1e3);
  DbtStats s = dbt_stats;
  printf("translated %llu instructions into %llu bytes; misses %llu links %llu exits %llu svc %llu faults %llu x18 %llu (left %llu)\n",
         s.insns, s.bytes, s.misses, s.links, s.exits, s.svcs, s.faults, s.x18, s.x18_left);
  printf(bad ? "%d WRONG\n" : "all right\n", bad);
  return bad != 0;
}
