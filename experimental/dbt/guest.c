// Android arm64 code for the translator's test (host.c). Built with the NDK; nothing in it knows it is translated.
#include <arm_neon.h>
#include <pthread.h>
#include <setjmp.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#define EXPORT __attribute__((visibility("default"), noinline))

static long call(long n, long a, long b, long c) {
  register long x8 __asm__("x8") = n, x0 __asm__("x0") = a, x1 __asm__("x1") = b, x2 __asm__("x2") = c;
  __asm__ volatile("svc #0" : "+r"(x0) : "r"(x8), "r"(x1), "r"(x2) : "memory", "cc");
  return x0;
}
EXPORT uint64_t g_tp(void) { uint64_t t; __asm__ volatile("mrs %0, tpidr_el0" : "=r"(t)); return t; }
EXPORT uint64_t g_ctr(void) { uint64_t t; __asm__ volatile("mrs %0, ctr_el0" : "=r"(t)); return t; }
EXPORT long g_getpid(void) { return call(172, 0, 0, 0); }
EXPORT long g_kill(void) { return call(131, 0, 0, 0); }
EXPORT long g_write(int fd, const char *s, long n) { return call(64, fd, (long)s, n); }
EXPORT long g_bad(void) { return call(9999, 0, 0, 0); }
// Registers and flags over a system call.
EXPORT long g_svc_keeps(void) {
  long bad;
  __asm__ volatile("mov x8, #172\n mov x9, #9\n mov x16, #16\n mov x17, #17\n fmov d7, #7.0\n cmp x9, #9\n svc #0\n"
                   "cset %0, ne\n sub x9, x9, #9\n orr %0, %0, x9\n sub x16, x16, #16\n orr %0, %0, x16\n sub x17, x17, #17\n orr %0, %0, x17\n"
                   "fmov d6, #7.0\n fcmp d6, d7\n cinc %0, %0, ne\n" : "=&r"(bad) :: "x0", "x8", "x9", "x16", "x17", "v6", "v7", "cc");
  return bad;
}

// A static bionic's openat and what follows it: a failure is errno and -1, by the flags cmn leaves. [out]: x0 as the
// kernel answered it, errno (0 when it did not fail), and whether x19, x20 and x30 survived.
EXPORT long g_openat(const char *path, long *out) {
  register long x0 __asm__("x0") = -100, x1 __asm__("x1") = (long)path, x8 __asm__("x8") = 56, raw __asm__("x9"), err __asm__("x10");
  register long x2 __asm__("x2") = 0, x3 __asm__("x3") = 0, bad __asm__("x11");
  __asm__ volatile("mov x19, #19\n mov x20, #20\n mov x30, #30\n mov x10, #0\n svc #0\n mov x9, x0\n"
                   "cmn x0, #0x1000\n cneg x0, x0, hi\n b.hi 1f\n b 2f\n1: mov x10, x0\n mov x0, #-1\n2:\n"
                   "sub x19, x19, #19\n sub x20, x20, #20\n orr x11, x19, x20\n sub x30, x30, #30\n orr x11, x11, x30"
                   : "+r"(x0), "+r"(x1), "+r"(x2), "=r"(raw), "=r"(err), "=r"(bad) : "r"(x8), "r"(x3) : "x19", "x20", "x30", "memory", "cc");
  out[0] = raw, out[1] = err, out[2] = bad;
  return x0;
}
// Its fgets of a FILE that is NULL: the test for one jumps to a load through it.
EXPORT long g_null_file(void *file) {
  register void *f __asm__("x20") = file; register long r __asm__("x8");
  __asm__ volatile("cbz x20, 1f\n nop\n1: ldr x8, [x20, #0x58]" : "=r"(r) : "r"(f));
  return r;
}

EXPORT int g_fib(int n) { return n < 2 ? n : g_fib(n - 1) + g_fib(n - 2); }
// The stack protector reads tpidr_el0 + 40 in every function.
EXPORT int g_fib_guarded(int n) { volatile char b[16]; b[n & 15] = 1; return n < 2 ? n : g_fib_guarded(n - 1) + g_fib_guarded(n - 2); }

EXPORT uint64_t g_mix(const uint8_t *p, size_t n, int rounds) {  // a hash: straight code, tight loop
  uint64_t h = 0xcbf29ce484222325u;
  for (int r = 0; r < rounds; r++)
    for (size_t i = 0; i < n; i++) h = (h ^ p[i]) * 0x100000001b3u, h ^= h >> 29;
  return h;
}
EXPORT float g_neon(float *a, const float *b, size_t n, int rounds) {
  float32x4_t s = vdupq_n_f32(0);
  for (int r = 0; r < rounds; r++)
    for (size_t i = 0; i + 4 <= n; i += 4) {
      float32x4_t v = vfmaq_n_f32(vld1q_f32(a + i), vld1q_f32(b + i), 0.5f);
      s = vaddq_f32(s, v);
    }
  return vaddvq_f32(s);
}
typedef int (*Op)(int, int);
static int op0(int a, int b) { return a + b; }
static int op1(int a, int b) { return a ^ b; }
static int op2(int a, int b) { return a - b * 3; }
static int op3(int a, int b) { return (a << 3 | (int)((unsigned)a >> 29)) + b; }
static Op volatile ops[4] = {op0, op1, op2, op3};
EXPORT int g_indirect(int n) { int a = 1; for (int i = 0; i < n; i++) a = ops[a >> 3 & 3](a, i); return a; }
EXPORT int g_switch(int n) {
  int a = 0;
  for (int i = 0; i < n; i++) switch ((a ^ i) & 7) {
    case 0: a += i; break; case 1: a ^= 0x55; break; case 2: a -= 3; break; case 3: a *= 5; break;
    case 4: a = ~a; break; case 5: a += a >> 3; break; case 6: a ^= i << 2; break; default: a++; }
  return a;
}
static int compare(const void *a, const void *b) { int x = *(const int *)a, y = *(const int *)b; return (x > y) - (x < y); }
EXPORT int g_qsort(void) {  // guest -> host -> guest
  int v[500];
  unsigned s = 1;
  for (int i = 0; i < 500; i++) v[i] = (int)(s = s * 1103515245 + 12345) >> 8;
  qsort(v, 500, sizeof *v, compare);
  for (int i = 1; i < 500; i++) if (v[i - 1] > v[i]) return 0;
  return 1;
}
EXPORT int g_host_calls(int (*f)(int), int n) { int s = 0; for (int i = 0; i < n; i++) s += f(i); return s; }

static jmp_buf *jump;
static __attribute__((noinline)) void deep(int n) { if (!n) longjmp(*jump, 42); deep(n - 1); __asm__ volatile(""); }
EXPORT int g_longjmp(void *space) { jump = space; volatile int kept = 7; int r = setjmp(*jump); if (!r) deep(20); return r + kept; }

static _Atomic long exclusive, lse;
__attribute__((target("lse"))) static void add_lse(void) { __asm__ volatile("ldaddal %0, xzr, [%1]" :: "r"(1l), "r"(&lse) : "memory"); }
static void add_exclusive(void) {
  long v; int f;
  __asm__ volatile("1: ldaxr %0, [%2]\n add %0, %0, #1\n stlxr %w1, %0, [%2]\n cbnz %w1, 1b" : "=&r"(v), "=&r"(f) : "r"(&exclusive) : "memory");
}
static void *worker(void *arg) {
  long bad = 0;
  uint64_t tp = g_tp();
  for (int i = 0; i < 200000; i++) { add_exclusive(); add_lse(); if (!(i & 1023)) bad += g_tp() != tp || g_getpid() <= 0; }
  *(uint64_t *)arg = tp;
  return (void *)bad;
}
EXPORT int g_threads(void) {
  pthread_t t[8]; uint64_t tp[8]; void *r; int bad = 0;
  exclusive = lse = 0;
  for (int i = 0; i < 8; i++) if (pthread_create(&t[i], NULL, worker, &tp[i])) return -1;
  for (int i = 0; i < 8; i++) pthread_join(t[i], &r), bad += r != NULL;
  for (int i = 0; i < 8; i++) for (int j = 0; j < i; j++) bad += tp[i] == tp[j];
  return !bad && exclusive == 1600000 && lse == 1600000;
}
EXPORT long g_x18(long n) {  // x18 as a general register, over time slices
  long r;
  __asm__ volatile("mov x18, #0\n1: add x18, x18, %1\n eor x18, x18, #1\n subs %1, %1, #1\n b.ne 1b\n mov %0, x18" : "=r"(r), "+r"(n) :: "x18", "cc");
  return r;
}
// x18 in every other way compilers and hand-written code name it (a bundled FFmpeg keeps a table's address there): a
// base, an index, with sp, in pairs, lanes and floats, tested by a branch, from adr and a literal, in exclusives, atomics.
#define MIX(R) " eor x0, x0, x" R "\n ror x0, x0, #7\n mul x0, x0, x3\n"
#define FORMS(name, R, CLOBBER) \
__attribute__((target("lse"))) EXPORT uint64_t name(uint64_t seed, uint64_t *m) { \
  register uint64_t h __asm__("x0") = seed, *p __asm__("x1") = m; \
  __asm__ volatile("mov x3, #0x5bd1\n movk x3, #0xe995, lsl #16\n sub sp, sp, #96\n mov x5, sp\n" \
    " and x" R ", x0, #0xff\n movk w" R ", #0xbebf, lsl #16\n" MIX(R) \
    " str x" R ", [sp, #40]\n ldr w" R ", [sp, #44]\n" MIX(R) " ldr x" R ", [sp, #40]\n" MIX(R) \
    " stp x0, x" R ", [sp, #16]\n ldp x" R ", x4, [sp, #16]\n" MIX(R) " eor x0, x0, x4\n" \
    " add x" R ", sp, #48\n str x0, [x" R "]\n ldr x4, [sp, #48]\n sub x" R ", x" R ", x5\n" MIX(R) " eor x0, x0, x4\n" \
    " and x" R ", x0, #7\n ldr x4, [x1, x" R ", lsl #3]\n add x0, x0, x4\n str x0, [x1, w" R ", uxtw #3]\n add x" R ", x1, w" R ", uxtw #3\n ldr x" R ", [x" R "]\n" MIX(R) \
    " cmp w" R ", #7\n csel x" R ", x0, x3, hi\n" MIX(R) " tst w" R ", #0xffffff00\n cinc x0, x0, ne\n cmn w" R ", #1\n cinc x0, x0, hs\n" \
    " and w" R ", w0, #1\n cbz w" R ", 1f\n add x0, x0, #11\n1: cbnz w" R ", 2f\n add x0, x0, #13\n2: tbz w" R ", #0, 3f\n eor x0, x0, #0xf0\n3: tbnz w" R ", #0, 4f\n eor x0, x0, #0xf00\n4:\n" \
    " mov x" R ", x0\n fmov d0, x" R "\n mov v0.d[1], x" R "\n dup v1.4h, w" R "\n fmov x" R ", d1\n" MIX(R) " umov w" R ", v0.h[5]\n" MIX(R) " mov x" R ", v0.d[1]\n" MIX(R) \
    " scvtf s2, w" R "\n fmov w" R ", s2\n" MIX(R) " fcvtzs w" R ", s2\n" MIX(R) " ucvtf d2, x" R ", #3\n fmov x" R ", d2\n" MIX(R) \
    " mov x" R ", x1\n ld2 {v2.8h, v3.8h}, [x" R "], #32\n st2 {v3.8h, v4.8h}, [x" R "]\n mov x4, #8\n ld1 {v5.h}[2], [x" R "], x4\n str q3, [x" R ", #-8]!\n sub x" R ", x" R ", x1\n" MIX(R) \
    " fmov x" R ", d5\n" MIX(R) " ldr x" R ", [x1, #8]!\n" MIX(R) " mov x" R ", x1\n ldr x4, [x" R "], #8\n eor x0, x0, x4\n sub x" R ", x" R ", x1\n" MIX(R) \
    " adr x" R ", 5f\n ldr x4, [x" R "]\n eor x0, x0, x4\n ldr x" R ", 5f\n" MIX(R) " ldr w" R ", 5f\n" MIX(R) " ldrsw x" R ", 5f\n" MIX(R) " adrp x" R ", 5f\n add x" R ", x" R ", :lo12:5f\n ldr x" R ", [x" R "]\n" MIX(R) \
    " b 6f\n .p2align 3\n5: .quad 0x8899aabbccddeeff\n" \
    "6: ldaxr x" R ", [x1]\n add x" R ", x" R ", #3\n stlxr w4, x" R ", [x1]\n cbnz w4, 6b\n" MIX(R) " mov x" R ", #5\n ldaddal x" R ", x4, [x1]\n eor x0, x0, x4\n cas x4, x" R ", [x1]\n ldar x" R ", [x1]\n" MIX(R) \
    " adr x" R ", 7f\n br x" R "\n brk #1\n7: add x0, x0, #1\n adr x" R ", 8f\n mov x4, x30\n blr x" R "\n b 9f\n8: ret\n9: mov x30, x4\n add sp, sp, #96\n" \
    : "+r"(h), "+r"(p) :: "x3", "x4", "x5", CLOBBER, "x30", "v0", "v1", "v2", "v3", "v4", "v5", "memory", "cc"); \
  return h; \
}
FORMS(g_x18_forms, "18", "x18")
FORMS(g_x28_forms, "28", "x28")  // the same in a register macOS keeps: what the answer is
// x18 as the register of a system instruction: what the translator answers itself and what it copies. On a thread of its
// own, whose first mrs of tpidr_el0 is the one into x18.
static void *system_x18(void *arg) {
  uint64_t *out = arg;
  __asm__ volatile("mrs x18, tpidr_el0\n ldr x9, [x18, #40]\n stp x18, x9, [%0]\n mrs x18, ctr_el0\n str x18, [%0, #16]\n"
                   " mov x18, #0x60000000\n msr nzcv, x18\n mov x18, #0\n mrs x18, nzcv\n str x18, [%0, #24]\n"
                   " mov x18, %0\n dc cvau, x18\n dsb ish\n ic ivau, x18\n dsb ish\n isb\n str x18, [%0, #32]\n" ::"r"(out) : "x9", "x18", "memory", "cc");
  out[5] = out[0] == g_tp();
  return NULL;
}
EXPORT int g_x18_system(void) {
  uint64_t out[6] = {0};
  pthread_t t;
  if (pthread_create(&t, NULL, system_x18, out) || pthread_join(t, NULL)) return -1;
  return (out[5] != 1) | (out[1] != 0x5afe) << 1 | (out[2] != 0x0004000400040004u) << 2 | (out[3] != 0x60000000) << 3 |
         (out[4] != (uint64_t)out) << 4;
}
EXPORT long g_literals(void) {
  long a, b; double d;
  __asm__ volatile("ldr %0, 1f\n ldrsw %1, 2f\n ldr %d2, 3f\n b 4f\n .p2align 3\n1: .quad 0x1122334455667788\n3: .double 2.5\n2: .word -5\n4:" : "=r"(a), "=r"(b), "=w"(d));
  return a == 0x1122334455667788 && b == -5 && d == 2.5;
}
// The library's own code, as its self-check would read it.
extern const char __ehdr_start[] __attribute__((visibility("hidden")));
EXPORT uint64_t g_self_hash(size_t from, size_t n) { return g_mix((const uint8_t *)__ehdr_start + from, n, 1); }
EXPORT int g_patched(void) { return 1; }
EXPORT void g_flush(void *p) { __asm__ volatile("dc cvau, %0\n dsb ish\n ic ivau, %0\n dsb ish\n isb" :: "r"(p) : "memory"); }
EXPORT int g_crash(int *p) { return *p + 1; }
// LDR (literal, SIMD&FP) with opc 11, which the architecture does not allocate.
EXPORT void g_no_literal(void) { __asm__ volatile(".inst 0xdc000000"); }

// A system call and a call through a register with 128 bytes of stack left, as a goroutine may
// have: what is below stays as it was. On a thread of its own, for its first time too.
static int leaf(int i) { return i + 1; }
static void *on_small(void *arg) {
  static __attribute__((aligned(16384))) char pages[2 * 16384];
  long *out = arg;
  char *top = pages + 16384 + 128;
  for (int i = 0; i < 16384; i++) pages[i] = 0x5a;
  register long a __asm__("x0") = 0; register char *s __asm__("x21") = top;
  __asm__ volatile("mov x22, sp\n mov sp, x21\n mov x8, #172\n svc #0\n mov x23, x0\n mov x0, #41\n blr %2\n mov sp, x22\n add x0, x0, x23"
                   : "+r"(a), "+r"(s) : "r"(leaf) : "x1", "x2", "x3", "x4", "x5", "x6", "x7", "x8", "x9", "x10", "x11", "x12", "x13", "x14", "x15",
                     "x16", "x17", "x22", "x23", "x30", "memory", "cc");
  out[0] = a, out[1] = 0;
  for (int i = 0; i < 16384; i++) out[1] += pages[i] != 0x5a;
  return NULL;
}
EXPORT long g_small_stack(long *out) {
  pthread_t t;
  if (pthread_create(&t, NULL, on_small, out)) return -1;
  return pthread_join(t, NULL);
}

// Two calls into the host whose returns are 256 KB apart, so in one slot of the translator's table.
__asm__(".text\n.p2align 4\n.globl g_far_calls\n.type g_far_calls, %function\ng_far_calls:\n"
        " stp x29, x30, [sp, #-32]!\n stp x19, x20, [sp, #16]\n mov x19, x0\n mov x20, x1\n mov w0, #0\n"
        "1: blr x19\n b 2f\n .space 262144 - 8\n2: blr x19\n subs x20, x20, #1\n b.ne 1b\n"
        " ldp x19, x20, [sp, #16]\n ldp x29, x30, [sp], #32\n ret\n.size g_far_calls, . - g_far_calls\n");
