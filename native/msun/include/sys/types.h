// What native/msun's files need of bionic's <sys/types.h> and <sys/cdefs.h>.
#pragma once
#include <stddef.h>
#include <stdint.h>
typedef uint32_t __uint32_t, u_int32_t;
typedef uint64_t __uint64_t, u_int64_t;
typedef int32_t __int32_t;
typedef int64_t __int64_t;
typedef double __double_t;
typedef float __float_t;
#define __unused __attribute__((__unused__))
#define __CONCAT1(x, y) x##y
#define __CONCAT(x, y) __CONCAT1(x, y)
#define __always_inline __attribute__((__always_inline__)) inline
#define __predict_false(x) __builtin_expect((x) != 0, 0)
#define __strong_reference(sym, alias) struct quad_no_alias  // ldexpl and nexttowardl are in quad.c
