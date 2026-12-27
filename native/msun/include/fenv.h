// bionic's <fenv.h> for arm64 (native/msun): the types and numbers an app is built with, which are not macOS's.
#pragma once
#include <sys/types.h>
typedef struct { uint32_t __control, __status; } fenv_t;  // FPCR, FPSR
typedef uint32_t fexcept_t;
#define FE_INVALID 0x01
#define FE_DIVBYZERO 0x02
#define FE_OVERFLOW 0x04
#define FE_UNDERFLOW 0x08
#define FE_INEXACT 0x10
#define FE_DENORMAL 0x80
#define FE_ALL_EXCEPT (FE_DIVBYZERO | FE_INEXACT | FE_INVALID | FE_OVERFLOW | FE_UNDERFLOW | FE_DENORMAL)
#define FE_TONEAREST 0
#define FE_UPWARD 1
#define FE_DOWNWARD 2
#define FE_TOWARDZERO 3
extern const fenv_t __fe_dfl_env;
#define FE_DFL_ENV (&__fe_dfl_env)
int feclearexcept(int), fegetexceptflag(fexcept_t *, int), feraiseexcept(int), fesetexceptflag(const fexcept_t *, int), fetestexcept(int);
int fegetround(void), fesetround(int), fegetenv(fenv_t *), feholdexcept(fenv_t *), fesetenv(const fenv_t *), feupdateenv(const fenv_t *);
