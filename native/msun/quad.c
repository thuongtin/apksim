// The long double functions of Android's libm and libc that are not in a file of their own in msun/, compiled with the
// others for Android's long double (scripts/build-msun.sh).
#include <complex.h>
#include <fenv.h>
#include <math.h>
#include "fpmath.h"

long double fabsl(long double x) { return __builtin_fabsl(x); }
long double copysignl(long double x, long double y) { return __builtin_copysignl(x, y); }
long double tgammal(long double x) { return tgamma(x); }  // as bionic's: FreeBSD has none in this precision
long double scalblnl(long double x, long n) { return scalbnl(x, n > INT_MAX ? INT_MAX : n < INT_MIN ? INT_MIN : (int)n); }
long double ldexpl(long double x, int n) { return scalbnl(x, n); }
long double nexttowardl(long double x, long double y) { return nextafterl(x, y); }
long double significandl(long double x) { return scalbnl(x, -ilogbl(x)); }
long double fdiml(long double x, long double y) { return isnan(x) ? x : isnan(y) ? y : x > y ? x - y : 0.0L; }
long double nearbyintl(long double x) {  // rintl without the inexact flag
  fenv_t env;
  fegetenv(&env);
  x = rintl(x);
  fesetenv(&env);
  return x;
}

long double creall(long double complex z) { return __real__ z; }
long double cimagl(long double complex z) { return __imag__ z; }
long double complex conjl(long double complex z) { return ~z; }

int quad_signbitl(long double x) { return signbit(x); }
int quad_isinfl(long double x) { return isinf(x); }
int quad_isnanl(long double x) { return isnan(x); }
int quad_isfinitel(long double x) { return isfinite(x); }
int quad_isnormall(long double x) { return __builtin_isnormal(x); }

// The digits of nan("0x...") into the significand, the last ones lowest.
void _scan_nan(uint32_t *words, int count, const char *s) {
  int n = 0;
  for (int i = 0; i < count; i++) words[i] = 0;
  if (s[0] == '0' && (s[1] == 'x' || s[1] == 'X')) s += 2;
  while ((s[n] >= '0' && s[n] <= '9') || ((s[n] | 32) >= 'a' && (s[n] | 32) <= 'f')) n++;
  for (int bit = 0; bit < 32 * count && --n >= 0; bit += 4) {
    words[bit / 32] |= (uint32_t)(s[n] <= '9' ? s[n] - '0' : (s[n] | 32) - 'a' + 10) << (bit % 32);
  }
}
