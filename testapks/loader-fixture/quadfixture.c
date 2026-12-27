// libquadfixture.so: Android's long double on 64-bit ABIs, an IEEE quad that calls pass whole in one vector register, 16
// bytes on the stack. Its functions' values are held against quadvalues.h, printf's and strtold's texts against exact
// ones. A shim that gives a function the host's double, or an answer of 0, fails here.
#define _GNU_SOURCE  // lgammal_r, sincosl
#include <complex.h>
#include <errno.h>
#include <fenv.h>
#include <float.h>
#include <jni.h>
#include <math.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <wchar.h>

typedef struct { uint64_t hi, lo; } Words;
typedef long double Quad1(long double), Quad2(long double, long double);
typedef long double complex Complex1(long double complex);
#include "quadvalues.h"

static char err[400];
#define FAIL(...) do { snprintf(err, sizeof err, __VA_ARGS__); return err; } while (0)

static long double quad_of(Words w) {
  uint64_t b[2] = {w.lo, w.hi};
  long double x;
  memcpy(&x, b, 16);
  return x;
}
static Words words_of(long double x) {
  uint64_t b[2];
  memcpy(b, &x, 16);
  return (Words){b[1], b[0]};
}
/** How many quads lie between two. */
static double apart(long double x, Words want) {
  Words w = words_of(x);
  if (w.hi >> 63 != want.hi >> 63) return 1e40;
  __int128 a = (__int128)(w.hi & INT64_MAX) << 64 | w.lo, b = (__int128)(want.hi & INT64_MAX) << 64 | want.lo;
  return (double)(a > b ? a - b : b - a);
}
#define SAME(what, x, want, most) do {                                                                                 \
    long double x_ = (x);                                                                                              \
    Words w_ = words_of(x_), y_ = (want);                                                                              \
    if (!(apart(x_, y_) <= (most)))                                                                                    \
      FAIL("%s is %016llx.%016llx, not %016llx.%016llx", what, (unsigned long long)w_.hi, (unsigned long long)w_.lo,   \
           (unsigned long long)y_.hi, (unsigned long long)y_.lo);                                                      \
  } while (0)
#define TRUE(x) do { if (!(x)) FAIL("not so: %s", #x); } while (0)

static const char *functions(void) {
  for (size_t i = 0; i < sizeof ONE / sizeof ONE[0]; i++) SAME(ONE[i].name, ONE[i].f(quad_of(ONE[i].x)), ONE[i].y, 3);
  for (size_t i = 0; i < sizeof TWO / sizeof TWO[0]; i++) SAME(TWO[i].name, TWO[i].f(quad_of(TWO[i].x), quad_of(TWO[i].y)), TWO[i].z, 3);
  for (size_t i = 0; i < sizeof COMPLEX / sizeof COMPLEX[0]; i++) {
    long double complex z = COMPLEX[i].f(CMPLXL(0.3L, -0.7L));
    SAME(COMPLEX[i].name, __real__ z, COMPLEX[i].re, 4096);
    SAME(COMPLEX[i].name, __imag__ z, COMPLEX[i].im, 4096);
  }
  // What else goes in and comes out: integers, pointers, a float and a double.
  volatile long double tiny = 0x1p-112L, one = 1, inf = INFINITY;
  int exp = 0, quo = 0, sign = 0;
  long double whole = 0, s = 0, c = 0;
  TRUE(frexpl(-12.5L, &exp) == -0.78125L && exp == 4);
  TRUE(modfl(-3000.125L, &whole) == -0.125L && whole == -3000);
  TRUE(remquol(29.0L, 3.0L, &quo) == -1 && (quo & 7) == (10 & 7));
  TRUE(remainderl(29.0L, 3.0L) == -1);
  TRUE(ldexpl(1.5L, 16000) == 0x1.8p16000L && scalbnl(1.5L, -16000) == 0x1.8p-16000L && scalblnl(1.5L, 40) == 0x1.8p40L);
  TRUE(ilogbl(0x1.8p-16000L) == -16000 && logbl(0x1.8p16000L) == 16000);
  TRUE(lrintl(2.5L) == 2 && llrintl(-3.5L) == -4 && lroundl(2.5L) == 3 && llroundl(-3.5L) == -4);
  TRUE(nearbyintl(4503599627370497.5L) == 4503599627370498.0L);
  TRUE(fmal(one + tiny, one - tiny, -one) == -0x1p-224L);
  TRUE(nextafterl(one, 2) == one + tiny && nexttowardl(one, 2) == one + tiny);
  TRUE(nexttoward(1.0, one + tiny) == 1.0 + DBL_EPSILON && nexttowardf(1.0f, one - tiny / 2) == 1.0f - FLT_EPSILON / 2);
  TRUE(copysignl(3, -one) == -3 && isnan(nanl("")) && lgammal_r(-0.5L, &sign) > 1.26L && sign == -1);
  TRUE(fabsl(tgammal(5) - 24) < 1e-10L);
  sincosl(0.3L, &s, &c);
  TRUE(s == sinl(0.3L) && c == cosl(0.3L));
  TRUE(fpclassify(0x1p-16390L * one) == FP_SUBNORMAL && fpclassify(inf) == FP_INFINITE);
  long double complex z = CMPLXL(3, -4);
  TRUE(cabsl(z) == 5 && creall(z) == 3 && cimagl(z) == -4 && cimagl(conjl(z)) == 4 && crealf(cprojl(z)) == 3);
  TRUE(fabsl(cargl(z) - atan2l(-4, 3)) < 1e-30L && cabsl(cpowl(z, 2) - CMPLXL(-7, -24)) < 1e-28L);
  return NULL;
}

static const char *environment(void) {
  fenv_t was, now;
  fexcept_t flags;
  volatile double zero = 0, x = 1;
  TRUE(fegetenv(&was) == 0 && fesetenv(FE_DFL_ENV) == 0);
  TRUE(!fetestexcept(FE_ALL_EXCEPT) && fegetround() == FE_TONEAREST);
  x = x / zero;
  TRUE(fetestexcept(FE_ALL_EXCEPT) == FE_DIVBYZERO);
  TRUE(fegetexceptflag(&flags, FE_ALL_EXCEPT) == 0 && feholdexcept(&now) == 0 && !fetestexcept(FE_ALL_EXCEPT));
  TRUE(fesetexceptflag(&flags, FE_DIVBYZERO) == 0 && fetestexcept(FE_ALL_EXCEPT) == FE_DIVBYZERO);
  feclearexcept(FE_ALL_EXCEPT);
  feraiseexcept(FE_INEXACT);
  TRUE(feupdateenv(&now) == 0 && fetestexcept(FE_ALL_EXCEPT) == (FE_DIVBYZERO | FE_INEXACT));
  TRUE(fesetround(FE_UPWARD) == 0);
  volatile long double third = 1;
  third = third / 3;  // the compiler's own arithmetic, in the mode just set
  TRUE(rintl(2.1L) == 3 && strtold("0.3", NULL) > 0.3L && third * 3 >= 1);
  // Rounding up at a place before the first digit puts the 1 at that place.
  char s[16];
  volatile long double tiny = 0x1p-20L;
  snprintf(s, sizeof s, "%.2Lf", tiny);
  TRUE(!strcmp(s, "0.01"));
  TRUE(fesetround(FE_DOWNWARD) == 0);
  snprintf(s, sizeof s, "%.3Lf", -tiny);
  TRUE(!strcmp(s, "-0.001"));
  TRUE(fesetenv(&was) == 0);
  TRUE(rintl(2.1L) == 2);
  // A number past a double's range is in a quad's: reading it raises nothing.
  feclearexcept(FE_ALL_EXCEPT);
  TRUE(strtold("0x1p1024", NULL) > 1e308L && wcstold(L"0x1p-1100", NULL) > 0 && !fetestexcept(FE_ALL_EXCEPT));
  // What bionic's raises: inexact for a rounded decimal, never overflow or underflow, nothing for hexadecimal or an
  // exact value, and the caller's own exceptions stay.
  TRUE(strtold("1024", NULL) == 1024 && wcstold(L"0.5", NULL) == 0.5L && isinf(strtold("0x1p16384", NULL)) && !fetestexcept(FE_ALL_EXCEPT));
  static const char *ROUNDED[] = {"0.1", "1e5000", "1e-6000"};
  for (int i = 0; i < 3; i++) {
    wchar_t wide[16];
    swprintf(wide, 16, L"%s", ROUNDED[i]);
    feclearexcept(FE_ALL_EXCEPT);
    strtold(ROUNDED[i], NULL);
    TRUE(fetestexcept(FE_ALL_EXCEPT) == FE_INEXACT);
    feclearexcept(FE_ALL_EXCEPT);
    wcstold(wide, NULL);
    TRUE(fetestexcept(FE_ALL_EXCEPT) == FE_INEXACT);
  }
  feclearexcept(FE_ALL_EXCEPT);
  feraiseexcept(FE_DIVBYZERO);
  TRUE(strtold("0.5", NULL) == 0.5L && fetestexcept(FE_ALL_EXCEPT) == FE_DIVBYZERO);
  strtold("1e5000", NULL);
  TRUE(fetestexcept(FE_ALL_EXCEPT) == (FE_DIVBYZERO | FE_INEXACT));
  feclearexcept(FE_ALL_EXCEPT);
  return NULL;
}

static const char *texts(void) {
  for (size_t i = 0; i < sizeof TEXTS / sizeof TEXTS[0]; i++) {
    char *end;
    SAME(TEXTS[i].text, strtold(TEXTS[i].text, &end), TEXTS[i].x, 0);
    if (*end) FAIL("strtold(\"%s\") ends at \"%s\"", TEXTS[i].text, end);
    wchar_t wide[80];
    swprintf(wide, 80, L"  %sz", TEXTS[i].text);
    wchar_t *wend;
    SAME(TEXTS[i].text, wcstold(wide, &wend), TEXTS[i].x, 0);
    if (*wend != 'z') FAIL("wcstold(\"%s\") ends at %d", TEXTS[i].text, (int)(wend - wide));
  }
  errno = 0;
  TRUE(strtold("1e4932", NULL) < INFINITY && strtold("1e400", NULL) > 1e399L && errno == 0);
  TRUE(isinf(strtold("-1e5000", NULL)) && errno == ERANGE);
  errno = 0;
  TRUE(strtold("1e-6000", NULL) == 0 && errno == ERANGE);
  long double read = 0;
  volatile long double beside[3] = {0, 7, 7};  // 16 bytes are written, and none after
  long double second = 0;
  int first = 0;
  TRUE(sscanf("4 2.5", "%2$d %1$Lf", &second, &first) == 2 && first == 4 && second == 2.5L);
  errno = 0;
  TRUE(snprintf(NULL, 0, "%.2147483647Lf", 1.5L) == -1 && errno == ENOMEM);
  // %Lg drops the zeros, so a precision near INT_MAX prints a small value's few digits.
  TRUE(snprintf(NULL, 0, "%.2147483647Lg", 0.05L) == snprintf(NULL, 0, "%.200Lg", 0.05L) && snprintf(NULL, 0, "%.200Lg", 0.05L) > 0);
  TRUE(sscanf("x 0.125 5", "x %Lf %Lg %Lg", (long double *)&beside[0], &read, (long double *)&beside[1]) == 2 && beside[0] == 0.125L && read == 5 && beside[1] == 7);

  static const struct { const char *format; long double x; const char *want; } PRINTED[] = {
      {"%Lf", 1.5L, "1.500000"}, {"%.40Lf", 0.1L, "0.1000000000000000000000000000000000048148"},
      {"%.36Lg", 3.14159265358979323846264338327950288L, "3.1415926535897932384626433832795028"},
      {"%Lg", 1e4000L, "1e+4000"}, {"%.3Le", -1e-4000L, "-1.000e-4000"}, {"%.0Lf", 2.5L, "2"}, {"%.0Lf", 3.5L, "4"},
      {"%#.0Lf", 3, "3."}, {"%+012.2Lf", 3.14159L, "+00000003.14"}, {"%-10.1Lf|", 2.25L, "2.2       |"}, {"% Lg", 100000, " 100000"},
      {"%Lg", 1000000, "1e+06"}, {"%Lg", 0.0001L, "0.0001"}, {"%#Lg", 1, "1.00000"}, {"%LG", 1e-10L, "1E-10"},
      {"%.2Lf", 9.999L, "10.00"}, {"%.2Le", 9.999L, "1.00e+01"}, {"%Lf", -0.0L, "-0.000000"}, {"%.3Lg", 0, "0"},
      {"%.1Lf", 0.05L, "0.1"}, {"%.1Lf", 0.04L, "0.0"}, {"%.0Lf", 0.6L, "1"}, {"%6.0Lf", 0.4L, "     0"},
      {"%La", 1, "0x1p+0"}, {"%La", 0x1.8p-16000L, "0x1.8p-16000"}, {"%.2LA", 0x1.ffffp3L, "0X2.00P+3"},
      {"%.20Lf", 12345678901234567890.5L, "12345678901234567890.50000000000000000000"}, {"%08Lf", INFINITY, "     inf"}, {"%LF", -INFINITY, "-INF"},
  };
  for (size_t i = 0; i < sizeof PRINTED / sizeof PRINTED[0]; i++) {
    char s[120];
    int n = snprintf(s, sizeof s, PRINTED[i].format, PRINTED[i].x);
    if (strcmp(s, PRINTED[i].want) || n != (int)strlen(s)) FAIL("printf(\"%s\") writes \"%s\" (%d), not \"%s\"", PRINTED[i].format, s, n, PRINTED[i].want);
  }
  // Eight in registers and the rest on the stack, among integers that go there too, at 16 bytes each.
  char s[200];
  snprintf(s, sizeof s, "%d %d %d %d %d %d %d %Lg %Lg %Lg %Lg %Lg %Lg %Lg %Lg %d %Lg %d %d %Lg %g", 1, 2, 3, 4, 5, 6, 7, 1.5L,
           2.5L, 3.5L, 4.5L, 5.5L, 6.5L, 7.5L, 8.5L, 8, 9.5L, 9, 10, 10.5L, 11.5);
  if (strcmp(s, "1 2 3 4 5 6 7 1.5 2.5 3.5 4.5 5.5 6.5 7.5 8.5 8 9.5 9 10 10.5 11.5")) FAIL("printf of many writes \"%s\"", s);
  char many[8000];
  TRUE(snprintf(many, sizeof many, "%.10Lf", LDBL_MAX) == 4944 && !strncmp(many, "11897314953572317650857593266280070161964690526416", 50));
  return NULL;
}

JNIEXPORT jstring JNICALL Java_dev_apksim_composeapp_QuadFixture_check(JNIEnv *env, jobject self, jstring part) {
  (void)self;
  const char *name = (*env)->GetStringUTFChars(env, part, NULL);
  const char *why = !strcmp(name, "functions") ? functions() : !strcmp(name, "environment") ? environment() : texts();
  (*env)->ReleaseStringUTFChars(env, part, name);
  return (*env)->NewStringUTF(env, why ? why : "ok");
}
