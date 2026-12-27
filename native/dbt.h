// A same-ISA translator (arm64 to arm64) for chosen app libraries: their bytes stay as the file has them, readable and
// never executable, and a translated copy runs. docs/internals/native.md "Running a library through a translator".
#pragma once
#include <stddef.h>
#include <stdint.h>

typedef struct {
  unsigned tp_slot;                    // pthread key that holds the guest's tpidr_el0
  void (*first_use)(void);             // gives this thread one
  void (*svc)(uint64_t *x, uint64_t next);  // a Linux system call: x0..x30, answered in x[0]; next: the guest pc after it
} DbtHost;
typedef struct { uint64_t insns, bytes, misses, links, svcs, faults, exits, invalidations, x18, x18_left; } DbtStats;

extern int dbt_on;                     // some library is translated
extern uintptr_t dbt_lo, dbt_hi;       // the translated code, where a return address of a guest's call into the host lies
extern DbtStats dbt_stats;
int dbt_init(const DbtHost *host);
int dbt_add(uintptr_t lo, uintptr_t hi);   // guest code: the caller has made it readable and not executable
void dbt_invalidate(uintptr_t lo, uintptr_t hi);
int dbt_is_guest(uintptr_t pc);
// The first part of [lo, hi) that is guest code, in [*from, *to); 0 when none of it is.
int dbt_next_guest(uintptr_t lo, uintptr_t hi, uintptr_t *from, uintptr_t *to);
// For the check of a full cache: as if only this much were left.
void dbt_room_left(size_t bytes);
void *dbt_entry(const void *fn);           // what the host calls fn by: fn itself when it is not a guest's
const void *dbt_guest(const void *pc);     // the guest pc of one in the translated code; others unchanged
// For a handler the library set: a fault's registers in translated code made those of the guest instruction, x18 and
// all (other pcs: unchanged), and what the handler leaves in x18 taken back.
void dbt_unexpand(void *ucontext);
void dbt_set_x18(uint64_t value);
int dbt_fault(void *ucontext);             // 1: the host had jumped to guest code, and goes on in its translation
