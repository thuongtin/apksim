// See dbt.h. macOS arm64 only.
//
// Guest registers and the guest's stack are the thread's own, so nearly every instruction is copied as it is. Rewritten:
// what depends on the pc (branches, adr, literal loads), what Android answers differently from macOS (tpidr_el0, svc,
// ctr_el0, ic) and x18, which macOS does not keep over a context switch.
//
// "Spilled" state, on the way between blocks: the guest's sp minus 32 holds x16, x17, x15; x15 is the guest pc wanted.
// Those 32 bytes, and as many around an instruction that names x18, are all that is asked of the guest's stack (Go's
// goroutines leave 128): dbt_c runs on a stack of the thread's own (Private).
#if defined(__APPLE__) && defined(__aarch64__)
#include "dbt.h"

#include <errno.h>
#include <libkern/OSCacheControl.h>
#include <mach/mach.h>
#include <mach/mach_vm.h>
#include <mach/thread_status.h>
#include <pthread.h>
#include <signal.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/ucontext.h>

enum { HASH_BITS = 16, TABLE = 16 << HASH_BITS, CACHE = 120 << 20, MAX_RANGES = 64, MAX_COLD = 1024, BLOCK = 256, MARGIN = 1 << 20 };  // CACHE: within a branch's 128 MB
enum { FRAME = 816, PRIVATE = 256 << 10, PRIVATE_GUARD = 16 << 10, PRIVATE_LEFT = 64 << 10 };
enum { K_LOOKUP, K_LINK, K_SVC, K_IC, K_TP, K_EXIT };
typedef struct { uint64_t x[31], sp, nzcv, pad; __uint128_t q[32]; uint64_t x15, fpsr, unused, next; } Frame;
_Static_assert(sizeof(Frame) == FRAME && offsetof(Frame, q) == 272 && offsetof(Frame, x15) == 784 && offsetof(Frame, next) == 808, "dbt_enter's offsets");
// The last 16 bytes of a thread's private stack, which is aligned to its size: where the next frame ends. A frame is
// taken by moving it down before a byte is written, so a signal's handler that is translated too takes the one below.
typedef struct { uint64_t top, unused; } Private;
typedef struct { uint64_t pc, host; } Slot;
typedef struct { uintptr_t lo, hi; uint32_t *at, *ibl, *ret; } Range;  // per instruction: offset of its copy, of its spilled entry, of its return stub
typedef struct { uint32_t *site; uint64_t arg, kind; uint32_t *back; int reg; } Cold;

int dbt_on;
uintptr_t dbt_lo, dbt_hi;
DbtStats dbt_stats;
static DbtHost host;
static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static Range ranges[MAX_RANGES];
static _Atomic int range_count;
static uint32_t *rw, *rx, *out, *end;    // out: the next free word, in the writable view
static uint64_t *guest_of;               // per word of the cache
static Slot *jumps, *returns;            // right after the cache, for adrp
static uint32_t *common, *lookup, *exit_common;  // executable view
static pthread_key_t x18_key, private_key;
__attribute__((visibility("hidden"), used)) uint32_t dbt_first_lock;
static Cold cold[MAX_COLD];
static int colds;
static uint64_t now;                     // the guest pc being translated

// The lock, held with the signals off that come from outside: a handler that is translated too would want it on the
// same thread, and wait for ever. (A fault's own signals stay on: blocked, they would end the process.)
static sigset_t hold(void) {
  sigset_t most, before;
  sigfillset(&most);
  sigdelset(&most, SIGSEGV), sigdelset(&most, SIGBUS), sigdelset(&most, SIGILL), sigdelset(&most, SIGTRAP), sigdelset(&most, SIGFPE), sigdelset(&most, SIGABRT);
  pthread_sigmask(SIG_SETMASK, &most, &before);
  pthread_mutex_lock(&lock);
  return before;
}
static void let_go(sigset_t before) {
  pthread_mutex_unlock(&lock);
  pthread_sigmask(SIG_SETMASK, &before, NULL);
}

static uint32_t *to_rx(const uint32_t *w) { return rx + (w - rw); }
static void put(uint32_t i) { guest_of[out - rw] = now; *out++ = i; }
static uint32_t b_to(const uint32_t *from_rx, const uint32_t *to_rx_) { return 0x14000000u | ((uint32_t)(to_rx_ - from_rx) & 0x3ffffff); }
static void put_b(const uint32_t *target_rx) { put(b_to(to_rx(out), target_rx)); }
static void put_mov(int r, uint64_t v) {
  int first = 1;
  for (int s = 0; s < 4; s++) {
    uint32_t part = (uint32_t)(v >> (16 * s)) & 0xffff;
    if (!part && !(first && s == 3)) continue;
    put((first ? 0xd2800000u : 0xf2800000u) | (uint32_t)s << 21 | part << 5 | (uint32_t)r);
    first = 0;
  }
}
static void put_adrp(int r, const void *target) {
  int64_t d = (int64_t)((uintptr_t)target >> 12) - (int64_t)((uintptr_t)to_rx(out) >> 12);
  put(0x90000000u | ((uint32_t)d & 3) << 29 | ((uint32_t)(d >> 2) & 0x7ffff) << 5 | (uint32_t)r);
}
static void put_tsd(int r, unsigned slot) {       // xR = this thread's value of a pthread key
  put(0xd53bd060u | (uint32_t)r);                 // mrs xR, tpidrro_el0
  put(0x927df000u | (uint32_t)r << 5 | (uint32_t)r);  // and xR, xR, #~7
  put(0xf9400000u | slot << 10 | (uint32_t)r << 5 | (uint32_t)r);
}
static void put_spill(void) { put(0xa9be47f0u); put(0xf9000befu); }    // stp x16,x17,[sp,#-32]!; str x15,[sp,#16]
static void put_unspill(void) { put(0xf9400befu); put(0xa8c247f0u); }  // ldr x15,[sp,#16]; ldp x16,x17,[sp],#32
static void put_kind(uint64_t kind, uint64_t value) { put_mov(16, kind << 32 | value); put_b(common); }

// x15's entry in a table: x16 is its host address, x17 zero when there is one.
static void put_probe(int key, const Slot *table) {
  put(0xd3400000u | 2u << 16 | (HASH_BITS + 1) << 10 | (uint32_t)key << 5 | 16);  // ubfx x16, key, #2, #HASH_BITS
  put_adrp(17, table);
  put(0x8b000000u | 16u << 16 | 4u << 10 | 17u << 5 | 16);   // add x16, x17, x16, lsl #4
  put(0xa9400000u | 16u << 10 | 16u << 5 | 17);              // ldp x17, x16, [x16]: one access (LSE2)
  put(0xcb000000u | (uint32_t)key << 16 | 17u << 5 | 17);    // sub x17, x17, key
}
static void put_jump(void) {  // spilled, x15 set
  put_probe(15, jumps);
  put(0xb5000000u | 2u << 5 | 17);  // cbnz x17, +2
  put(0xd61f0200u);                 // br x16
  put_b(lookup);
}

static Range *range_of(uint64_t pc) {
  int n = atomic_load_explicit(&range_count, memory_order_acquire);
  for (int i = 0; i < n; i++) if (pc >= ranges[i].lo && pc < ranges[i].hi) return &ranges[i];
  return NULL;
}
int dbt_is_guest(uintptr_t pc) { return dbt_on && range_of(pc) != NULL; }
int dbt_next_guest(uintptr_t lo, uintptr_t hi, uintptr_t *from, uintptr_t *to) {
  int n = dbt_on ? atomic_load_explicit(&range_count, memory_order_acquire) : 0, found = 0;
  for (int i = 0; i < n; i++) {
    uintptr_t a = ranges[i].lo > lo ? ranges[i].lo : lo, b = ranges[i].hi < hi ? ranges[i].hi : hi;
    if (a < b && (!found || a < *from)) *from = a, *to = b, found = 1;
  }
  return found;
}

static void later(uint32_t *site, uint64_t arg, uint64_t kind, uint32_t *back, int reg) {
  if (colds == MAX_COLD) abort();
  cold[colds++] = (Cold){site, arg, kind, back, reg};
}
// A branch to a guest pc: straight to its copy, or to a stub that has it made and then replaces the branch.
static void put_link(uint64_t pc) {
  Range *r = range_of(pc);
  uint32_t have = r && !(pc & 3) ? r->at[(pc - r->lo) / 4] : 0;
  if (have) { put_b(rx + have); return; }
  later(out, pc, K_LINK, NULL, 0);
  put(0);
}
// Dropping what is there is not possible: other threads run in it. Every instruction of the libraries fits once or twice.
static void room(void) {
  if (end - out >= MARGIN / 4) return;
  dprintf(2, "[dbt] the code cache is full: %llu instructions in %llu KB, %llu invalidations\n", dbt_stats.insns, (uint64_t)(out - rw) * 4 >> 10, dbt_stats.invalidations);
  abort();
}
static void finish(void) {  // the stubs of what was just translated
  for (int i = 0; i < colds; i++) {
    Cold c = cold[i];
    now = guest_of[c.site - rw];
    uint32_t *here = to_rx(out), *site = to_rx(c.site);
    if (c.kind == K_TP) *c.site = 0xb4000000u | ((uint32_t)(here - site) & 0x7ffff) << 5 | (uint32_t)c.reg;  // cbz
    else *c.site = b_to(site, here);
    put_spill();
    if (c.kind == K_IC) put(0xaa0003e0u | (uint32_t)c.reg << 16 | 15);
    else put_mov(15, c.arg);
    put_kind(c.kind, (uint64_t)((c.kind == K_LINK ? c.site : c.back) - rw));
  }
  colds = 0;
}

// Which 5-bit fields of an instruction name general registers; 0 for the classes that have none, or are not known here.
enum { D = 1, N = 2, M = 4, A = 8 };
static int fields(uint32_t i) {
  int v = i >> 26 & 1;
  if ((i & 0x1c000000) == 0x10000000) {  // data processing, immediate
    switch (i >> 23 & 7) {
      case 2: case 4: case 6: return D | N;
      case 5: return D;
      case 7: return D | N | M;
      default: return 0;
    }
  }
  if ((i & 0x0e000000) == 0x0a000000) {  // data processing, registers
    if ((i & 0x1f000000) == 0x1b000000) return D | N | M | A;
    if ((i & 0x1fe00000) == 0x1a400000) return i & 0x800 ? N : N | M;    // ccmp
    if ((i & 0x5fe00000) == 0x5ac00000) return D | N;                     // one source
    return D | N | M;
  }
  if ((i & 0xbe000000) == 0x0c000000) return i & 1u << 23 ? N | M : N;    // SIMD structures; M is 31 without a register
  if ((i & 0x3f000000) == 0x08000000) return D | N | M | A;               // exclusive, ordered; 31 where there is none
  if ((i & 0x3a000000) == 0x28000000) return v ? N : D | N | A;  // pairs
  if ((i & 0x3b000000) == 0x39000000) return v ? N : D | N;
  if ((i & 0x3b200c00) == 0x38200800) return (v ? 0 : D) | N | M;
  if ((i & 0x3f200c00) == 0x38200000) return D | N | M;                   // atomics
  if ((i & 0x3b200000) == 0x38000000) return v ? N : D | N;
  if ((i & 0xbfe08400) == 0x0e000400) {                                   // between a general register and a lane
    int op = i >> 11 & 15;
    return op == 1 || op == 3 ? N : op == 5 || op == 7 ? D : 0;           // dup, ins; smov, umov
  }
  if ((i & 0x7f20fc00) == 0x1e200000 || (i & 0x7f200000) == 0x1e000000) {  // between a general register and a float
    int op = i >> 16 & 7;
    return op == 2 || op == 3 || op == 7 ? N : D;
  }
  return 0;
}
static int uses_x18(uint32_t i, int f) {
  return (f & D && (i & 31) == 18) || (f & N && (i >> 5 & 31) == 18) || (f & M && (i >> 16 & 31) == 18) || (f & A && (i >> 10 & 31) == 18);
}
// Where 31 is sp, not zero: 1 read (or a base), 2 written.
static int uses_sp(uint32_t i) {
  int n = (i >> 5 & 31) == 31, d = (i & 31) == 31, flags = i >> 29 & 1;
  if ((i & 0x1f000000) == 0x11000000 || (i & 0x1fe00000) == 0x0b200000) return n | (d && !flags) << 1;  // add, sub
  if ((i & 0x1f800000) == 0x12000000) return (d && (i >> 29 & 3) != 3) << 1;                           // and, orr, eor
  if ((i & 0x0a000000) != 0x08000000 || !n) return 0;
  int pair = (i & 0x3a000000) == 0x28000000, single = (i & 0x3b200000) == 0x38000000, simd = (i & 0xbe000000) == 0x0c000000;
  return 1 | ((pair && i >> 23 & 1) || (single && i >> 10 & 1) || (simd && i >> 23 & 1)) << 1;         // writeback
}
// x18 lives in a pthread slot. Around an instruction that names it: two registers it does not name are saved on the
// stack, S gets x18 and T the thread's slots; a third, U, stands for sp, which the saving moved.
typedef struct { int s, t, u; } Spare;
static Spare x18_begin(uint32_t i, int sp, int load) {
  uint32_t used = 1u << (i & 31) | 1u << (i >> 5 & 31) | 1u << (i >> 10 & 31) | 1u << (i >> 16 & 31);
  if ((i & 0x3a000000) == 0x28000000 || (i & 0x3f000000) == 0x08000000) used |= 2u << (i & 31) | 2u << (i >> 16 & 31);  // casp's second ones
  Spare r = {8, 0, 0};
  while (used >> r.s & 1) r.s++;
  for (r.t = r.s + 1; used >> r.t & 1; r.t++) {}
  for (r.u = r.t + 1; used >> r.u & 1; r.u++) {}
  dbt_stats.x18++;
  put(0xa9be0000u | (uint32_t)r.t << 10 | 31u << 5 | (uint32_t)r.s);           // stp xS, xT, [sp, #-32]!
  if (sp) {
    put(0xf9000be0u | (uint32_t)r.u);                                         // str xU, [sp, #16]
    put(0x910083e0u | (uint32_t)r.u);                                         // add xU, sp, #32
  }
  put(0xd53bd060u | (uint32_t)r.t), put(0x927df000u | (uint32_t)r.t << 5 | (uint32_t)r.t);
  if (load) put(0xf9400000u | (uint32_t)x18_key << 10 | (uint32_t)r.t << 5 | (uint32_t)r.s);
  return r;
}
static void x18_end(Spare r, int sp, int store) {
  if (store) put(0xf9000000u | (uint32_t)x18_key << 10 | (uint32_t)r.t << 5 | (uint32_t)r.s);
  if (sp) put(0xf9400be0u | (uint32_t)r.u);                                    // ldr xU, [sp, #16]
  put(0xa8c20000u | (uint32_t)r.t << 10 | 31u << 5 | (uint32_t)r.s);           // ldp xS, xT, [sp], #32
}
static void put_x18(uint32_t i, int f, int sp) {
  Spare r = x18_begin(i, sp, 1);
  if (f & D && (i & 31) == 18) i = (i & ~31u) | (uint32_t)r.s;
  if (f & N && (i >> 5 & 31) == 18) i = (i & ~(31u << 5)) | (uint32_t)r.s << 5;
  else if (sp) i = (i & ~(31u << 5)) | (uint32_t)r.u << 5;
  if (f & A && (i >> 10 & 31) == 18) i = (i & ~(31u << 10)) | (uint32_t)r.s << 10;
  if (f & M && (i >> 16 & 31) == 18) i = (i & ~(31u << 16)) | (uint32_t)r.s << 16;
  put(i);
  x18_end(r, sp, 1);
}

static int64_t sext(uint64_t v, int bits) { return (int64_t)(v << (64 - bits)) >> (64 - bits); }

// Copies code from pc on, up to where control leaves for good. The lock is held.
static void translate(Range *r, uint64_t pc) {
  uint32_t *start = out;
  room();
  for (int n = 0;; n++, pc += 4) {
    now = pc;
    if (pc >= r->hi || n == BLOCK || r->at[(pc - r->lo) / 4]) { put_link(pc); break; }
    uint32_t i = *(const uint32_t *)pc;
    r->at[(pc - r->lo) / 4] = (uint32_t)(out - rw);
    dbt_stats.insns++;
    if ((i & 0x7c000000) == 0x14000000) {                 // b, bl
      uint64_t to = pc + (uint64_t)sext((uint64_t)(i & 0x3ffffff) << 2, 28);
      if (i >> 31) put_mov(30, pc + 4);
      put_link(to);
      break;
    }
    int bcond = (i & 0xff000000) == 0x54000000, tb = (i & 0x7e000000) == 0x36000000;
    if (bcond || tb || (i & 0x7e000000) == 0x34000000) {  // b.cond, tbz, cbz: the opposite one skips a branch
      uint64_t to = pc + (uint64_t)(tb ? sext((uint64_t)(i >> 5 & 0x3fff) << 2, 16) : sext((uint64_t)(i >> 5 & 0x7ffff) << 2, 21));
      if (!bcond && (i & 31) == 18) {                     // both ways give the registers back first
        Spare r18 = x18_begin(i, 0, 1);
        put((((tb ? i & ~(0x3fffu << 5) : i & ~(0x7ffffu << 5)) ^ 1u << 24) & ~31u) | 3u << 5 | (uint32_t)r18.s);
        x18_end(r18, 0, 0);
        put_link(to);
        x18_end(r18, 0, 0);
        continue;
      }
      if (bcond && (i & 14) == 14) { put_link(to); break; }  // always
      put(((tb ? i & ~(0x3fffu << 5) : i & ~(0x7ffffu << 5)) ^ (bcond ? 1u : 1u << 24)) | 2u << 5);
      put_link(to);
      continue;
    }
    if ((i & 0xff9ffc1f) == 0xd61f0000 && (i >> 21 & 3) != 3) {  // br, blr, ret
      int reg = i >> 5 & 31;
      put_spill();
      if (reg == 18) put_tsd(15, (unsigned)x18_key);
      else if (reg != 15) put(0xaa0003e0u | (uint32_t)reg << 16 | 15);
      if ((i >> 21 & 3) == 1) put_mov(30, pc + 4);
      put_jump();
      break;
    }
    if ((i & 0x1f000000) == 0x10000000) {                 // adr, adrp
      int64_t d = sext((uint64_t)(i >> 5 & 0x7ffff) << 2 | (i >> 29 & 3), 21);
      uint64_t v = i >> 31 ? (pc & ~4095ull) + (uint64_t)(d * 4096) : pc + (uint64_t)d;
      if ((i & 31) == 18) {
        Spare r18 = x18_begin(18, 0, 0);
        put_mov(r18.s, v);
        x18_end(r18, 0, 1);
      } else if ((i & 31) != 31) {
        put_mov(i & 31, v);
      }
      continue;
    }
    if ((i & 0x3b000000) == 0x18000000) {                 // a literal, read where it is
      uint64_t from = pc + (uint64_t)sext((uint64_t)(i >> 5 & 0x7ffff) << 2, 21);
      int opc = i >> 30, t = i & 31;
      if (i & 1u << 26 && opc == 3) {
        put(i);                                           // unallocated: it faults here as it would there
      } else if (i & 1u << 26) {
        static const uint32_t load[] = {0xbd400000u, 0xfd400000u, 0x3dc00000u};
        put(0xf81f0ff0u);                                 // str x16, [sp, #-16]!
        put_mov(16, from);
        put(load[opc] | 16u << 5 | (uint32_t)t);
        put(0xf84107f0u);                                 // ldr x16, [sp], #16
      } else if (opc != 3 && t != 31) {
        static const uint32_t load[] = {0xb9400000u, 0xf9400000u, 0xb9800000u};
        Spare r18 = {0, 0, 0};
        if (t == 18) r18 = x18_begin(18, 0, 0), t = r18.s;
        put_mov(t, from);
        put(load[opc] | (uint32_t)t << 5 | (uint32_t)t);
        if (r18.s) x18_end(r18, 0, 1);
      }
      continue;
    }
    if ((i & 0xffe0001f) == 0xd4000001) {                 // svc
      later(out, pc + 4, K_SVC, NULL, 0);
      put(0);
      cold[colds - 1].back = out;
      put_unspill();
      continue;
    }
    if ((i & 0xffc00000) == 0xd5000000) {                 // system: mrs, msr, dc, ic
      // x18 as their register goes through a spare one, for those rewritten here and those copied alike.
      Spare r18 = {0, 0, 0};
      uint32_t j = i;
      int reads = i >> 21 & 1;  // the L bit: the register is written
      if ((i & 31) == 18) r18 = x18_begin(i, 0, !reads), j = (i & ~31u) | (uint32_t)r18.s;
      int reg = j & 31;
      if ((j & 0xffffffe0) == 0xd53bd040) {                // mrs xN, tpidr_el0
        uint32_t *retry = out;
        put_tsd(reg, host.tp_slot);
        later(out, 0, K_TP, retry, reg);
        put(0);
      } else if ((j & 0xffffffe0) == 0xd53b0020) {         // ctr_el0: 64-byte lines, clean both
        put(0xb20e83e0u | (uint32_t)reg);
      } else if ((j & 0xffffffe0) == 0xd50b7520) {         // ic ivau, xN
        later(out, 0, K_IC, NULL, reg);
        put(0);
        cold[colds - 1].back = out;
        put_unspill();
      } else {
        put(j);
      }
      if (r18.s) x18_end(r18, 0, reads);
      continue;
    }
    if ((i & 0xffe00000) == 0xd4200000 || !(i >> 16)) { put(i); break; }  // brk, udf
    int f = fields(i);
    if (uses_x18(i, f)) {
      int sp = uses_sp(i);
      if (sp < 2) { put_x18(i, f, sp); continue; }
      dbt_stats.x18_left++;
    }
    put(i);
  }
  finish();
  sys_icache_invalidate(to_rx(start), (size_t)(out - start) * 4);
  dbt_stats.bytes = (uint64_t)(out - rw) * 4;
  static uint64_t next = 1 << 14;
  if (dbt_stats.insns < next) return;
  next += next / 4;
  dprintf(2, "[dbt] %llu instructions in %llu KB; %llu system calls, %llu faults into code, %llu invalidations, x18 %llu (left %llu)\n",
          dbt_stats.insns, dbt_stats.bytes >> 10, dbt_stats.svcs, dbt_stats.faults, dbt_stats.invalidations, dbt_stats.x18, dbt_stats.x18_left);
}

static uint32_t *copy_of(uint64_t pc) {  // the lock is held; NULL for what is not a guest's
  Range *r = pc & 3 ? NULL : range_of(pc);
  if (!r) return NULL;
  uint32_t *at = &r->at[(pc - r->lo) / 4];
  if (!*at) translate(r, pc);
  return rx + *at;
}
static uint32_t *spilled_entry(uint64_t pc) {
  uint32_t *body = copy_of(pc);
  if (!body) return NULL;
  Range *r = range_of(pc);
  uint32_t *at = &r->ibl[(pc - r->lo) / 4];
  if (!*at) {
    *at = (uint32_t)(out - rw);
    uint32_t *from = out;
    now = pc;
    put_unspill();
    put_b(body);
    sys_icache_invalidate(to_rx(from), (size_t)(out - from) * 4);
  }
  return rx + *at;
}
static void set(Slot *table, uint64_t pc, const void *to) {
  Slot *s = &table[pc >> 2 & ((1u << HASH_BITS) - 1)];
  __asm__ volatile("stp %1, %2, [%0]" :: "r"(s), "r"(pc), "r"(to) : "memory");  // one access (LSE2)
}

__attribute__((visibility("hidden"), used)) const void *dbt_c(Frame *f, uint64_t arg, uint64_t what) {
  int saved = errno;
  // Frames a handler left with siglongjmp are never given back: far down, the next one starts from the top again.
  if (((uintptr_t)f & (PRIVATE - 1)) < PRIVATE_LEFT) {
    Private *p = (Private *)(((uintptr_t)f | (PRIVATE - 1)) + 1) - 1;
    f->next = p->top = (uint64_t)p;
  }
  uint32_t kind = (uint32_t)(what >> 32), at = (uint32_t)what;
  const uint32_t *to = NULL;
  switch (kind) {
    case K_SVC:
      atomic_fetch_add_explicit((_Atomic uint64_t *)&dbt_stats.svcs, 1, memory_order_relaxed);
      host.svc(f->x, arg);
      errno = saved;
      return rx + at;
    case K_TP: {  // the retry unspills nothing: go through a stub that does
      host.first_use();
      sigset_t before = hold();
      room();
      uint32_t *from = out;
      now = guest_of[at];
      put_unspill();
      put_b(rx + at);
      sys_icache_invalidate(to_rx(from), 12);
      let_go(before);
      errno = saved;
      return to_rx(from);
    }
    case K_IC:
      dbt_invalidate(arg & ~63ull, (arg & ~63ull) + 64);
      errno = saved;
      return rx + at;
  }
  sigset_t before = hold();
  if (kind == K_EXIT) {  // the host returns to x30: where it is a guest's, a stub that goes on there
    dbt_stats.exits++;
    uint64_t back = f->x[30];
    uint32_t *stub = NULL;
    Range *r = back & 3 ? NULL : range_of(back);
    if (r) {  // made once: two calls whose returns share a slot of the table come here every time
      uint32_t *made = &r->ret[(back - r->lo) / 4];
      if (!*made) {
        room();
        stub = out;
        now = back;
        put_mov(30, back);
        put_link(back);
        finish();
        sys_icache_invalidate(to_rx(stub), (size_t)(out - stub) * 4);
        *made = (uint32_t)(stub - rw);
      }
      stub = rx + *made;
    }
    set(returns, back, stub ? (void *)stub : (void *)back);
    to = exit_common;
  } else {
    if (kind == K_LINK) dbt_stats.links++; else dbt_stats.misses++;
    to = spilled_entry(arg);
    if (!to) to = exit_common;
    else if (kind == K_LINK) {
      atomic_store_explicit((_Atomic uint32_t *)(rw + at), b_to(rx + at, copy_of(arg)), memory_order_release);
      sys_icache_invalidate(rx + at, 4);
    }
    if (kind == K_LOOKUP) set(jumps, arg, to);
  }
  let_go(before);
  errno = saved;
  return to;
}

// Spilled, x15 the argument, the spill's fourth word kind and value, x17 this thread's Private or 0: every register kept
// over dbt_c, then on at its answer, still spilled. A thread's first time makes its stack, on one all threads share.
void dbt_enter(void);
#define QS(op) \
  "  " op " q0, q1, [x17, #0]\n  " op " q2, q3, [x17, #32]\n  " op " q4, q5, [x17, #64]\n  " op " q6, q7, [x17, #96]\n" \
  "  " op " q8, q9, [x17, #128]\n  " op " q10, q11, [x17, #160]\n  " op " q12, q13, [x17, #192]\n  " op " q14, q15, [x17, #224]\n" \
  "  " op " q16, q17, [x17, #256]\n  " op " q18, q19, [x17, #288]\n  " op " q20, q21, [x17, #320]\n  " op " q22, q23, [x17, #352]\n" \
  "  " op " q24, q25, [x17, #384]\n  " op " q26, q27, [x17, #416]\n  " op " q28, q29, [x17, #448]\n  " op " q30, q31, [x17, #480]\n"
// The guest's registers and the spill at x17 to the frame at x16, which becomes the stack; x2 is then kind and value.
#define SAVE \
  "  stp x0, x1, [x16, #0]\n  stp x2, x3, [x16, #16]\n  stp x4, x5, [x16, #32]\n  stp x6, x7, [x16, #48]\n" \
  "  stp x8, x9, [x16, #64]\n  stp x10, x11, [x16, #80]\n  stp x12, x13, [x16, #96]\n  str x14, [x16, #112]\n" \
  "  stp x18, x19, [x16, #144]\n  stp x20, x21, [x16, #160]\n  stp x22, x23, [x16, #176]\n  stp x24, x25, [x16, #192]\n" \
  "  stp x26, x27, [x16, #208]\n  stp x28, x29, [x16, #224]\n  str x30, [x16, #240]\n" \
  "  ldp x0, x1, [x17]\n  ldp x3, x2, [x17, #16]\n  str x3, [x16, #120]\n  stp x0, x1, [x16, #128]\n" \
  "  add x0, x17, #32\n  mrs x1, nzcv\n  stp x0, x1, [x16, #248]\n" \
  "  mrs x1, fpsr\n  str x15, [x16, #784]\n  str x1, [x16, #792]\n" \
  "  mov sp, x16\n  add x17, sp, #272\n" QS("stp")
// Everything but x15 to x17 and sp, from the frame at sp.
#define RESTORE \
  "  add x17, sp, #272\n" QS("ldp") \
  "  ldr x1, [sp, #792]\n  msr fpsr, x1\n  ldr x1, [sp, #256]\n  msr nzcv, x1\n" \
  "  ldp x0, x1, [sp, #0]\n  ldp x2, x3, [sp, #16]\n  ldp x4, x5, [sp, #32]\n  ldp x6, x7, [sp, #48]\n" \
  "  ldp x8, x9, [sp, #64]\n  ldp x10, x11, [sp, #80]\n  ldp x12, x13, [sp, #96]\n  ldr x14, [sp, #112]\n" \
  "  ldp x18, x19, [sp, #144]\n  ldp x20, x21, [sp, #160]\n  ldp x22, x23, [sp, #176]\n  ldp x24, x25, [sp, #192]\n" \
  "  ldp x26, x27, [sp, #208]\n  ldp x28, x29, [sp, #224]\n  ldr x30, [sp, #240]\n"
// x15 goes over in the spill's fourth word while x15 and x17 give the frame back, last of all what is read from it.
__asm__(".text\n.p2align 2\n_dbt_enter:\n"
    "  cbz x17, 1f\n  mov x16, sp\n  eor x16, x16, x17\n  lsr x16, x16, #18\n  cbz x16, 4f\n"
    "  ldr x16, [x17]\n  sub x16, x16, #816\n  str x16, [x17]\n  add x17, x16, #816\n  str x17, [x16, #808]\n  mov x17, sp\n"
    "5:\n" SAVE
    "  mov x0, sp\n  mov x1, x15\n  bl _dbt_c\n  mov x16, x0\n" RESTORE
    "  ldr x17, [sp, #248]\n  ldr x15, [sp, #784]\n  str x15, [x17, #-8]\n  ldr x15, [sp, #808]\n"
    "  sub x17, x17, #32\n  mov sp, x17\n  orr x17, x15, #0x3ffff\n  stur x15, [x17, #-15]\n"
    "  ldr x15, [sp, #24]\n  br x16\n"
    // On the private stack already: a handler that is translated too, called there. The frame goes below its own.
    "4:\n  sub sp, sp, #816\n  ldr x16, [x17]\n  str x16, [sp, #808]\n  mov x16, sp\n  str x16, [x17]\n  add x17, sp, #816\n  b 5b\n"
    // The first time. x15 and the spill are kept, so it can start again from _dbt_enter.
    "1:\n  adrp x17, _dbt_first_lock@PAGE\n  add x17, x17, _dbt_first_lock@PAGEOFF\n"
    "2:\n  mov w16, #1\n  swpa w16, w16, [x17]\n  cbz w16, 3f\n  yield\n  b 2b\n"
    "3:\n  adrp x16, _dbt_first_stack@PAGE\n  add x16, x16, _dbt_first_stack@PAGEOFF\n  add x16, x16, #15, lsl #12\n  mov x17, sp\n" SAVE
    "  bl _dbt_first\n  mov x16, x0\n" RESTORE
    "  ldr x15, [sp, #784]\n  ldr x17, [sp, #248]\n  sub x17, x17, #32\n  mov sp, x17\n"
    "  adrp x17, _dbt_first_lock@PAGE\n  add x17, x17, _dbt_first_lock@PAGEOFF\n  stlr wzr, [x17]\n"
    "  mov x17, x16\n  b _dbt_enter\n");
__attribute__((visibility("hidden"), used, aligned(16))) char dbt_first_stack[64 << 10];

static void private_free(void *p) { munmap((char *)p + sizeof(Private) - PRIVATE, PRIVATE); }
__attribute__((visibility("hidden"), used)) Private *dbt_first(void) {
  int saved = errno;
  sigset_t before, most;  // a handler that is translated too would want the stack this runs on
  sigfillset(&most), sigdelset(&most, SIGSEGV), sigdelset(&most, SIGBUS);
  pthread_sigmask(SIG_SETMASK, &most, &before);
  mach_vm_address_t a = 0;
  if (mach_vm_map(mach_task_self(), &a, PRIVATE, PRIVATE - 1, VM_FLAGS_ANYWHERE, MEMORY_OBJECT_NULL, 0, FALSE, VM_PROT_DEFAULT, VM_PROT_ALL, VM_INHERIT_COPY)
      || mprotect((void *)a, PRIVATE_GUARD, PROT_NONE)) {
    dprintf(2, "[dbt] no memory for a thread\n");
    abort();
  }
  Private *p = (Private *)(a + PRIVATE) - 1;
  p->top = (uint64_t)p;
  if (pthread_setspecific(private_key, p)) abort();
  pthread_sigmask(SIG_SETMASK, &before, NULL);
  errno = saved;
  return p;
}

// A fork's child has copies of both views, no longer of the same memory: the executable one is made again.
static int map_rx(mach_vm_address_t *b, int flags) {
  vm_prot_t cur, max;
  return mach_vm_remap(mach_task_self(), b, CACHE + 2 * TABLE, 0, flags, mach_task_self(), (mach_vm_address_t)rw, FALSE, &cur, &max, VM_INHERIT_COPY)
      || mprotect((void *)*b, CACHE, PROT_READ | PROT_EXEC);
}
static sigset_t fork_mask;
static void fork_begins(void) { sigset_t before = hold(); fork_mask = before; }
static void fork_done(void) { let_go(fork_mask); }
static void fork_child(void) {
  mach_vm_address_t b = (mach_vm_address_t)rx;
  if (map_rx(&b, VM_FLAGS_FIXED | VM_FLAGS_OVERWRITE)) abort();
  dbt_first_lock = 0;
  let_go(fork_mask);
}

int dbt_init(const DbtHost *h) {
  if (dbt_on) return 0;
  host = *h;
  if (pthread_key_create(&x18_key, NULL) || pthread_key_create(&private_key, private_free)) return -1;
  if (x18_key >= 4096 || private_key >= 4096 || h->tp_slot >= 4096) return -1;
  // Two views of the same memory, so that no thread has to change its own JIT write protection (HotSpot keeps that).
  size_t size = CACHE + 2 * TABLE;
  mach_vm_address_t a = 0, b = 0;
  if (mach_vm_allocate(mach_task_self(), &a, size, VM_FLAGS_ANYWHERE)) return -1;
  rw = (uint32_t *)a;
  if (map_rx(&b, VM_FLAGS_ANYWHERE) || pthread_atfork(fork_begins, fork_done, fork_child)) return -1;
  rx = (uint32_t *)b, out = rw + 4, end = rw + CACHE / 4;
  jumps = (Slot *)(b + CACHE), returns = (Slot *)(b + CACHE + TABLE);
  guest_of = mmap(NULL, CACHE * 2, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANON, -1, 0);
  if (guest_of == MAP_FAILED) return -1;
  common = to_rx(out);
  put(0xf9000ff0u);                                      // str x16, [sp, #24]
  put_tsd(17, (unsigned)private_key);
  put(0x58000000u | 2u << 5 | 16), put(0xd61f0200u);     // ldr x16, +8; br x16
  uint64_t enter = (uint64_t)&dbt_enter;
  put((uint32_t)enter), put((uint32_t)(enter >> 32));
  lookup = to_rx(out);
  put(0xd2800010u), put_b(common);                       // mov x16, #0
  exit_common = to_rx(out);
  put_probe(30, returns);
  put(0xb4000000u | 4u << 5 | 17);                       // cbz x17, found
  put_mov(16, (uint64_t)K_EXIT << 32), put_b(common), put(0xd503201fu);
  if (to_rx(out) - exit_common != 5 + 4) abort();
  put(0xaa1003feu), put(0xaa0f03f0u);                    // mov x30, x16; mov x16, x15
  put(0xf9400befu), put(0xf94007f1u), put(0x910083ffu);  // x15, x17, sp back
  put(0xd61f0200u);
  sys_icache_invalidate(rx, 4096);
  dbt_lo = b, dbt_hi = b + CACHE;
  dbt_on = 1;
  return 0;
}

int dbt_add(uintptr_t lo, uintptr_t hi) {
  sigset_t before = hold();
  int n = range_count;
  size_t size = (hi - lo) * 3;
  uint32_t *maps = n < MAX_RANGES ? mmap(NULL, size, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANON, -1, 0) : MAP_FAILED;
  if (maps != MAP_FAILED) {
    ranges[n] = (Range){lo, hi, maps, maps + (hi - lo) / 4, maps + (hi - lo) / 2};
    atomic_store_explicit(&range_count, n + 1, memory_order_release);
  }
  let_go(before);
  return maps == MAP_FAILED ? -1 : 0;
}

// The guest wrote code: every copy of an instruction there becomes a branch to a new translation.
void dbt_invalidate(uintptr_t lo, uintptr_t hi) {
  sigset_t before = hold();
  for (uintptr_t pc = lo; pc < hi; pc += 4) {
    Range *r = range_of(pc);
    if (!r) {  // code of the app's own making runs as it is
      sys_icache_invalidate((void *)pc, 4);
      continue;
    }
    uint32_t *at = &r->at[(pc - r->lo) / 4], old = *at;
    if (!old) continue;
    dbt_stats.invalidations++;
    room();
    *at = 0;  // the spilled entry branches to the old copy, and so to the new
    now = pc;
    uint32_t *from = out;
    later(rw + old, pc, K_LINK, NULL, 0);
    finish();
    sys_icache_invalidate(to_rx(from), (size_t)(out - from) * 4);
    sys_icache_invalidate(rx + old, 4);
  }
  let_go(before);
}

void dbt_room_left(size_t bytes) { end = out + (MARGIN + bytes) / 4; }

void *dbt_entry(const void *fn) {
  if (!dbt_is_guest((uintptr_t)fn)) return (void *)fn;
  int saved = errno;
  sigset_t before = hold();
  void *p = copy_of((uintptr_t)fn);
  let_go(before);
  errno = saved;
  return p;
}
const void *dbt_guest(const void *pc) {
  uintptr_t p = (uintptr_t)pc;
  return p >= dbt_lo && p < dbt_hi ? (const void *)guest_of[(p - dbt_lo) / 4] : pc;
}
// A fault inside an instruction's expansion finds the registers it borrowed still holding its own values and sp moved.
// Told by the words before the faulting one, as x18_begin wrote them: [stp; [str, add;]] mrs; and; ldr.
void dbt_unexpand(void *context) {
  _STRUCT_ARM_THREAD_STATE64 *s = &((ucontext_t *)context)->uc_mcontext->__ss;
  uintptr_t pc = (uintptr_t)arm_thread_state64_get_pc(*s);
  if (pc < dbt_lo || pc >= dbt_hi) return;
  const uint32_t *at = (const uint32_t *)pc;
  s->__x[18] = (uint64_t)pthread_getspecific(x18_key);
  if (pc < dbt_lo + 16 || (at[-1] & 0xfffffc00u) != (0xf9400000u | (uint32_t)x18_key << 10)) return;
  uint32_t S = at[-1] & 31, T = at[-1] >> 5 & 31;
  if (at[-3] != (0xd53bd060u | T) || at[-2] != (0x927df000u | T << 5 | T)) return;
  const uint64_t *saved = (const uint64_t *)arm_thread_state64_get_sp(*s);
  s->__x[S] = saved[0], s->__x[T] = saved[1];
  if ((at[-4] & ~31u) == 0x910083e0u) s->__x[at[-4] & 31] = saved[2];
  arm_thread_state64_set_sp(*s, (uintptr_t)saved + 32);
}
void dbt_set_x18(uint64_t value) { pthread_setspecific(x18_key, (const void *)value); }
int dbt_fault(void *context) {
  _STRUCT_ARM_THREAD_STATE64 *s = &((ucontext_t *)context)->uc_mcontext->__ss;
  uintptr_t pc = (uintptr_t)arm_thread_state64_get_pc(*s);
  if (!dbt_is_guest(pc)) return 0;
  atomic_fetch_add_explicit((_Atomic uint64_t *)&dbt_stats.faults, 1, memory_order_relaxed);
  arm_thread_state64_set_pc_fptr(*s, dbt_entry((void *)pc));
  return 1;
}
#endif
