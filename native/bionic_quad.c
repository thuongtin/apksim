// Android's long double on arm64, an IEEE quad (113 bits of significand) where macOS's is a double: the names of the
// functions native/msun has for it, and the text conversions of strtold and printf's %L, which are exact.
#include <errno.h>
#include <fenv.h>
#include <limits.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <wchar.h>
#include <xlocale.h>
#include "elfloader.h"

typedef unsigned __int128 u128;
#define TOP (1ull << 63)


// ---------------------------------------------------------------- numbers of any size, least significant word first
typedef struct { uint32_t *w; int n, cap; } Big;
static void big_push(Big *b, uint32_t word) {
  if (b->n == b->cap) b->w = realloc(b->w, (size_t)(b->cap = b->cap * 2 + 64) * 4);
  b->w[b->n++] = word;
}
static void big_times(Big *b, uint32_t by, uint32_t plus) {
  uint64_t carry = plus;
  for (int i = 0; i < b->n; i++) carry += (uint64_t)b->w[i] * by, b->w[i] = (uint32_t)carry, carry >>= 32;
  if (carry) big_push(b, (uint32_t)carry);
}
static void big_times_pow5(Big *b, int n) {
  for (; n >= 13; n -= 13) big_times(b, 1220703125, 0);
  for (; n > 0; n--) big_times(b, 5, 0);
}
static int big_bits(const Big *b) { return b->n ? b->n * 32 - __builtin_clz(b->w[b->n - 1]) : 0; }
static void big_shift(Big *b, int by) {  // left
  if (!b->n) return;
  int words = by / 32, bits = by % 32;
  for (int i = 0; i <= words; i++) big_push(b, 0);
  for (int i = b->n - 1; i >= 0; i--) {
    uint32_t hi = i >= words ? b->w[i - words] : 0, lo = i > words ? b->w[i - words - 1] : 0;
    b->w[i] = bits ? hi << bits | lo >> (32 - bits) : hi;
  }
  while (b->n && !b->w[b->n - 1]) b->n--;
}
static int big_compare(const Big *a, const Big *b) {
  if (a->n != b->n) return a->n < b->n ? -1 : 1;
  for (int i = a->n - 1; i >= 0; i--) if (a->w[i] != b->w[i]) return a->w[i] < b->w[i] ? -1 : 1;
  return 0;
}
static void big_minus(Big *a, const Big *b) {  // a >= b
  int64_t carry = 0;
  for (int i = 0; i < a->n; i++) {
    carry += (int64_t)a->w[i] - (i < b->n ? b->w[i] : 0);
    a->w[i] = (uint32_t)carry;
    carry >>= 32;
  }
  while (a->n && !a->w[a->n - 1]) a->n--;
}

// ---------------------------------------------------------------- rounding
// What the thread's rounding mode does with a magnitude that lies past `odd` by less than a half (-1), a half (0) or
// more (1): whether it goes up.
static int rounds_up(int negative, int odd, int half) {
  uint64_t fpcr;
  __asm__ __volatile__("mrs %0, fpcr" : "=r"(fpcr));
  switch (fpcr >> 22 & 3) {
    case 1: return !negative;  // towards plus infinity
    case 2: return negative;
    case 3: return 0;
    default: return half > 0 || (half == 0 && odd);
  }
}

/** The quad nearest to (m + a little more, if more) * 2^(exp - 127), where m's top bit is set. */
static Quad quad_of(int negative, u128 m, int more, int exp, int *lost) {
  int biased = exp + 16383, drop = 15;
  if (biased < 1) drop += 1 - biased, biased = 0;
  if (drop > 128) more = 1, m = 0, drop = 128;
  u128 kept = drop == 128 ? 0 : m >> drop, rest = drop == 128 ? m : m & (((u128)1 << drop) - 1), half = (u128)1 << (drop - 1);
  int inexact = rest || more;
  if (inexact && rounds_up(negative, (int)kept & 1, rest > half || (rest == half && more) ? 1 : rest == half ? 0 : -1)) kept++;
  // The leading one adds itself to the exponent, and so does a carry out of the significand.
  u128 bits = biased ? ((u128)(biased - 1) << 112) + kept : kept;
  *lost = inexact;
  if (biased >= 0x7fff || (uint64_t)(bits >> 112) >= 0x7fff) {
    *lost = 1;
    bits = rounds_up(negative, 1, 1) ? (u128)0x7fff << 112 : ((u128)0x7fff << 112) - 1;
    bionic_set_errno(ERANGE);
  } else if (!biased && inexact) {
    bionic_set_errno(ERANGE);
  }
  return (Quad){(uint64_t)bits, (uint64_t)(bits >> 64) | (negative ? TOP : 0)};
}
static Quad quad_of_big(int negative, Big *n, Big *d, int exp, int *lost) {  // n / d * 2^exp
  int up = big_bits(n) - big_bits(d);
  big_shift(up > 0 ? d : n, up > 0 ? up : -up);
  exp += up;
  if (big_compare(n, d) < 0) big_shift(n, 1), exp--;
  u128 m = 0;
  for (int i = 0; i < 128; i++) {
    m <<= 1;
    if (big_compare(n, d) >= 0) big_minus(n, d), m |= 1;
    big_shift(n, 1);
  }
  return quad_of(negative, m, n->n != 0, exp, lost);
}

// ---------------------------------------------------------------- strtold
static int digit(char c) { return c >= '0' && c <= '9' ? c - '0' : (c | 32) >= 'a' && (c | 32) <= 'f' ? (c | 32) - 'a' + 10 : 16; }

/** The number in s, which strtod has found to end at end. */
static Quad parse(const char *s, const char *end) {
  while (s < end && !strchr("+-.0123456789iInN", *s)) s++;  // white space, as strtod takes it
  int negative = *s == '-';
  if (*s == '-' || *s == '+') s++;
  uint64_t sign = negative ? TOP : 0;
  if ((*s | 32) == 'i') return (Quad){0, sign | 0x7fffull << 48};
  if ((*s | 32) == 'n') {
    uint64_t lo = 0, hi = 0;
    if (s + 4 < end && s[3] == '(') {
      s += 4;
      if (s[0] == '0' && (s[1] | 32) == 'x') s += 2;
      for (; s < end && digit(*s) < 16; s++) hi = hi << 4 | lo >> 60, lo = lo << 4 | (uint64_t)digit(*s);
    }
    return (Quad){lo, sign | 0x7fff8ull << 44 | (hi & 0x7fffffffffffull)};
  }
  int hex = s[0] == '0' && (s[1] | 32) == 'x' && s + 2 < end, point = 0, digits = 0;
  if (hex) s += 2;
  long exp = 0;  // of the last digit taken
  int more = 0;
  Big n = {0};
  const int most = hex ? 40 : 11600;  // no halfway point between two quads has more digits
  for (; s < end; s++) {
    int d = digit(*s);
    if (d >= (hex ? 16 : 10)) {
      if ((*s | 32) == (hex ? 'p' : 'e')) break;
      point = 1;
      continue;
    }
    if (digits < most) {
      if (n.n || d) digits++;
      if (!n.n) { if (d) big_push(&n, (uint32_t)d); } else big_times(&n, hex ? 16 : 10, (uint32_t)d);
      exp -= point;
    } else {
      more |= d != 0;
      exp += !point;
    }
  }
  if (hex) exp *= 4;
  if (s < end) {
    long e = strtol(s + 1, NULL, 10);
    exp += e > 1000000 ? 1000000 : e < -1000000 ? -1000000 : e;
  }
  Quad r = {0, sign};
  int lost = 0;  // the text's value is not the quad's
  if (n.n) {
    if (more) big_times(&n, hex ? 16 : 10, 1), exp -= hex ? 4 : 1;  // past any halfway point, by a digit
    long size = hex ? exp + big_bits(&n) : exp + digits;  // the exponent of the leading digit, about
    if (size > (hex ? 16500 : 5000)) r = quad_of(negative, (u128)1 << 127, 0, 20000, &lost);
    else if (size < (hex ? -16600 : -5100)) r = quad_of(negative, (u128)1 << 127, 0, -20000, &lost);
    else {
      Big d = {0};
      big_push(&d, 1);
      if (!hex) big_times_pow5(exp < 0 ? &d : &n, (int)labs(exp));
      r = quad_of_big(negative, &n, &d, (int)exp, &lost);
      free(d.w);
    }
  }
  free(n.w);
  // As bionic's: inexact for a decimal that had to be rounded (too large and too small ones with it, and neither
  // overflow nor underflow), and nothing for a hexadecimal one.
  if (lost && !hex) feraiseexcept(FE_INEXACT);
  return r;
}
static Quad q_strtold(const char *s, char **end) {
  int e = errno;  // strtod's, and the exceptions it raises, are about a double's range
  fenv_t env;
  fegetenv(&env);
  char *stop;
  (void)strtod(s, &stop);
  fesetenv(&env);
  errno = e;
  if (end) *end = stop;
  return stop == s ? (Quad){0, 0} : parse(s, stop);
}
static Quad q_strtold_l(const char *s, char **end, locale_t l) { return q_strtold(s, end); }
static Quad q_wcstold(const wchar_t *s, wchar_t **end) {
  int e = errno;
  fenv_t env;
  fegetenv(&env);
  wchar_t *stop;
  (void)wcstod(s, &stop);
  fesetenv(&env);
  errno = e;
  if (end) *end = stop;
  if (stop == s) return (Quad){0, 0};
  char *text = malloc((size_t)(stop - s) + 1);
  for (int i = 0; i <= stop - s; i++) text[i] = i == stop - s ? 0 : s[i] < 128 ? (char)s[i] : ' ';
  Quad r = parse(text, text + (stop - s));
  free(text);
  return r;
}
static Quad q_wcstold_l(const wchar_t *s, wchar_t **end, locale_t l) { return q_wcstold(s, end); }

// ---------------------------------------------------------------- printf's %Lf, %Le, %Lg and %La
// failed: no memory, or more text than printf can count (a width or precision of the app's).
typedef struct { char *s; size_t n, cap; int failed; } Text;
static void put(Text *t, char c, long times) {
  if (times <= 0 || t->failed) return;
  if (t->n + (size_t)times > INT_MAX) {
    t->failed = 1;
    return;
  }
  if (t->n + (size_t)times + 1 > t->cap) {
    size_t cap = (t->n + (size_t)times) * 2 + 64;
    char *s = realloc(t->s, cap);
    if (!s) {
      t->failed = 1;
      return;
    }
    t->s = s, t->cap = cap;
  }
  memset(t->s + t->n, c, (size_t)times);
  t->n += (size_t)times;
}
static void put_text(Text *t, const char *s, long n) { for (long i = 0; i < n; i++) put(t, s[i], 1); }

/** The digits of a value other than 0, exactly (memory to free); *exp is the power of ten of the first. */
static char *digits_of(u128 m, int exp2, int *count, int *exp) {
  while (exp2 < 0 && !(m & 1)) m >>= 1, exp2++;
  Big b = {0};
  for (; m; m >>= 32) big_push(&b, (uint32_t)m);
  if (exp2 >= 0) big_shift(&b, exp2);
  else big_times_pow5(&b, -exp2);
  int size = b.n * 10 + 10, at = size;
  char *s = malloc((size_t)size);
  if (!s) {
    free(b.w);
    return NULL;
  }
  while (b.n) {
    uint64_t rest = 0;
    for (int i = b.n - 1; i >= 0; i--) rest = rest << 32 | b.w[i], b.w[i] = (uint32_t)(rest / 1000000000), rest %= 1000000000;
    while (b.n && !b.w[b.n - 1]) b.n--;
    for (int i = 0; i < 9 && (b.n || rest); i++, rest /= 10) s[--at] = (char)('0' + rest % 10);
  }
  free(b.w);
  memmove(s, s + at, (size_t)(*count = size - at));
  *exp = *count - 1 + (exp2 < 0 ? exp2 : 0);
  return s;
}
/** Keeps n digits, n below 1 when the place to round at is before the first. When rounding up leaves a single 1 ahead of
 *  the digits there were, the number of places it is ahead; else 0. */
static int keep_digits(char *s, int *count, long n, int negative) {
  if (n >= *count) return 0;
  int half = -1, more = 0;  // what is cut off, against a half
  long before = n < 0 ? -n : 0;  // zeros between the place to round at and the first digit
  if (n >= 0) {
    for (int i = (int)n + 1; i < *count; i++) more |= s[i] != '0';
    half = s[n] > '5' || (s[n] == '5' && more) ? 1 : s[n] == '5' ? 0 : -1;
    more |= s[n] != '0';
  } else {
    more = 1;
    n = 0;
  }
  *count = (int)n;
  if (!more || !rounds_up(negative, n && s[n - 1] & 1, half)) return 0;
  while (n && s[n - 1] == '9') s[--n] = '0';
  if (n) return s[n - 1]++, 0;
  s[0] = '1';
  if (!*count) *count = 1;
  return 1 + (int)before;
}
static void put_exponent(Text *t, char letter, int exp, int least) {
  char s[16];
  put_text(t, s, snprintf(s, sizeof s, "%c%c%0*d", letter, exp < 0 ? '-' : '+', least, abs(exp)));
}

/** What printf writes for the quad at q with this conversion (in memory to free; *len its length; NULL when it cannot be
 *  made). prec < 0: none given. */
char *quad_print(const uint64_t q[2], const char *flags, int width, int prec, char conv, int *len) {
  int negative = q[1] >> 63, biased = (int)(q[1] >> 48 & 0x7fff), upper = conv < 'a';
  int left = strchr(flags, '-') != NULL, zero = strchr(flags, '0') != NULL && !left, alt = strchr(flags, '#') != NULL;
  u128 m = (u128)(q[1] & 0xffffffffffffull) << 64 | q[0];
  Text t = {0};  // without sign and padding
  const char *prefix = "";
  conv |= 32;
  if (biased == 0x7fff) {
    if (m) negative = 0, flags = "";
    zero = 0;
    put_text(&t, m ? upper ? "NAN" : "nan" : upper ? "INF" : "inf", 3);
  } else if (conv == 'a') {
    prefix = upper ? "0X" : "0x";
    int exp = biased ? biased - 16383 : -16382;
    if (biased) m |= (u128)1 << 112;
    else if (m) while (!(m >> 112)) m <<= 1, exp--;
    else exp = 0;
    int hex = 28;
    if (prec < 0) while (hex && !(m >> (4 * (28 - hex)) & 15)) hex--;
    else if (prec < 28) {
      int drop = 4 * (28 - prec);
      u128 rest = m & (((u128)1 << drop) - 1), half = (u128)1 << (drop - 1);
      m >>= drop;
      if (rest && rounds_up(negative, (int)m & 1, rest > half ? 1 : rest == half ? 0 : -1)) m++;
      m <<= drop;  // which may make it 0x2.: so it does on Android
      hex = prec;
    }
    put(&t, (char)('0' + (int)(m >> 112)), 1);
    if (hex || prec > 0 || alt) put(&t, '.', 1);
    for (int i = 1; i <= hex; i++) put(&t, (upper ? "0123456789ABCDEF" : "0123456789abcdef")[(int)(m >> (112 - 4 * i)) & 15], 1);
    put(&t, '0', prec - hex);
    put_exponent(&t, upper ? 'P' : 'p', exp, 1);
  } else {
    if (biased) m |= (u128)1 << 112;
    int count = 0, exp = 0;
    char *s = m ? digits_of(m, (biased ? biased : 1) - 16383 - 112, &count, &exp) : NULL;
    t.failed = m && !s;
    int strip = conv == 'g' && !alt;
    if (prec < 0) prec = 6;
    long places = prec;  // %g's count of them can pass an int: a small value's precision near INT_MAX
    if (conv == 'g') {
      if (!prec) prec = places = 1;
      if (s) exp += keep_digits(s, &count, prec, negative);
      if (exp < -4 || exp >= prec) conv = 'e', places--;
      else conv = 'f', places -= 1 + exp;
      while (strip && count && s[count - 1] == '0') count--;
      int needed = conv == 'e' ? count - 1 : count - 1 - exp;
      if (strip) places = needed < 0 ? 0 : needed < places ? needed : places;
    } else if (s) {
      exp += keep_digits(s, &count, conv == 'e' ? places + 1 : exp + 1 + places, negative);
    }
    if (!count) exp = 0;
    // Digit i counts from the first; those outside [0, count) are zeros.
    long first = conv == 'e' ? 0 : exp < 0 ? exp : 0, whole = conv == 'e' ? 1 : exp < 0 ? 1 : exp + 1;
    if (whole + places > INT_MAX) t.failed = 1;  // said before writing 2 GB of it
    for (long i = first, n = 0; !t.failed && n < whole + places; i++, n++) {
      if (n == whole) put(&t, '.', 1);
      put(&t, i >= 0 && i < count ? s[i] : '0', 1);
    }
    if (!places && alt) put(&t, '.', 1);
    if (conv == 'e') put_exponent(&t, upper ? 'E' : 'e', exp, 2);
    free(s);
  }
  const char *sign = negative ? "-" : strchr(flags, '+') ? "+" : strchr(flags, ' ') ? " " : "";
  long pad = (long)width - (long)(strlen(sign) + strlen(prefix) + t.n);
  Text out = {0};
  if (!left && !zero) put(&out, ' ', pad);
  put_text(&out, sign, (long)strlen(sign));
  put_text(&out, prefix, (long)strlen(prefix));
  if (zero) put(&out, '0', pad);
  put_text(&out, t.s, (long)t.n);
  if (left) put(&out, ' ', pad);
  free(t.s);
  if (t.failed || out.failed) {
    free(out.s);
    return NULL;
  }
  *len = (int)out.n;
  return out.s;
}

// ---------------------------------------------------------------- symbol table
// (declared as data: only their addresses are taken here, and C has no type here for their arguments)
extern char
    quad___fe_dfl_env, quad_acoshl, quad_acosl, quad_asinhl, quad_asinl, quad_atan2l, quad_atanhl, quad_atanl,
    quad_cabsl, quad_cacoshl, quad_cacosl, quad_cargl, quad_casinhl, quad_casinl, quad_catanhl, quad_catanl,
    quad_cbrtl, quad_ccoshl, quad_ccosl, quad_ceill, quad_cexpl, quad_cimagl, quad_clogl, quad_conjl, quad_copysignl,
    quad_coshl, quad_cosl, quad_cpowl, quad_cprojl, quad_creall, quad_csinhl, quad_csinl, quad_csqrtl, quad_ctanhl,
    quad_ctanl, quad_erfcl, quad_erfl, quad_exp2l, quad_expl, quad_expm1l, quad_fabsl, quad_fdiml,
    quad_fedisableexcept, quad_feenableexcept, quad_fegetenv, quad_fegetexcept, quad_fegetexceptflag,
    quad_feholdexcept, quad_fesetenv, quad_fesetexceptflag, quad_feupdateenv, quad_floorl, quad_fmal, quad_fmaxl,
    quad_fminl, quad_fmodl, quad_frexpl, quad_hypotl, quad_ilogbl, quad_isfinitel, quad_isinfl, quad_isnanl,
    quad_isnormall, quad_ldexpl, quad_lgammal, quad_lgammal_r, quad_llrintl, quad_log10l, quad_log1pl, quad_log2l,
    quad_logbl, quad_logl, quad_lrintl, quad_modfl, quad_nanl, quad_nearbyintl, quad_nextafterl, quad_nexttoward,
    quad_nexttowardf, quad_nexttowardl, quad_powl, quad_remainderl, quad_remquol, quad_rintl, quad_roundl,
    quad_scalblnl, quad_scalbnl, quad_signbitl, quad_significandl, quad_sincosl, quad_sinhl, quad_sinl,
    quad_tanhl, quad_tanl, quad_tgammal, quad_truncl;
typedef struct { const char *name; void *fn; } Entry;
#define E(a, b) {a, (void *)b}
// sqrtl is not here: bionic_libc.c's raises FE_INVALID, which compiler-rt's arithmetic under msun does not.
void *quad_lookup(const char *name) {
  static const Entry table[] = {
      E("strtold", q_strtold), E("strtold_l", q_strtold_l), E("wcstold", q_wcstold), E("wcstold_l", q_wcstold_l),
      E("__fe_dfl_env", &quad___fe_dfl_env), E("__isfinitel", &quad_isfinitel), E("__isinfl", &quad_isinfl),
      E("__isnanl", &quad_isnanl), E("__isnormall", &quad_isnormall), E("__signbitl", &quad_signbitl),
      E("acoshl", &quad_acoshl), E("acosl", &quad_acosl), E("asinhl", &quad_asinhl), E("asinl", &quad_asinl),
      E("atan2l", &quad_atan2l), E("atanhl", &quad_atanhl), E("atanl", &quad_atanl), E("cabsl", &quad_cabsl),
      E("cacoshl", &quad_cacoshl), E("cacosl", &quad_cacosl), E("cargl", &quad_cargl), E("casinhl", &quad_casinhl),
      E("casinl", &quad_casinl), E("catanhl", &quad_catanhl), E("catanl", &quad_catanl), E("cbrtl", &quad_cbrtl),
      E("ccoshl", &quad_ccoshl), E("ccosl", &quad_ccosl), E("ceill", &quad_ceill), E("cexpl", &quad_cexpl),
      E("cimagl", &quad_cimagl), E("clogl", &quad_clogl), E("conjl", &quad_conjl), E("copysignl", &quad_copysignl),
      E("coshl", &quad_coshl), E("cosl", &quad_cosl), E("cpowl", &quad_cpowl), E("cprojl", &quad_cprojl),
      E("creall", &quad_creall), E("csinhl", &quad_csinhl), E("csinl", &quad_csinl), E("csqrtl", &quad_csqrtl),
      E("ctanhl", &quad_ctanhl), E("ctanl", &quad_ctanl), E("erfcl", &quad_erfcl), E("erfl", &quad_erfl),
      E("exp2l", &quad_exp2l), E("expl", &quad_expl), E("expm1l", &quad_expm1l), E("fabsl", &quad_fabsl),
      E("fdiml", &quad_fdiml), E("fedisableexcept", &quad_fedisableexcept), E("feenableexcept", &quad_feenableexcept),
      E("fegetenv", &quad_fegetenv), E("fegetexcept", &quad_fegetexcept), E("fegetexceptflag", &quad_fegetexceptflag),
      E("feholdexcept", &quad_feholdexcept), E("fesetenv", &quad_fesetenv),
      E("fesetexceptflag", &quad_fesetexceptflag), E("feupdateenv", &quad_feupdateenv), E("floorl", &quad_floorl),
      E("fmal", &quad_fmal), E("fmaxl", &quad_fmaxl), E("fminl", &quad_fminl), E("fmodl", &quad_fmodl),
      E("frexpl", &quad_frexpl), E("hypotl", &quad_hypotl), E("ilogbl", &quad_ilogbl), E("isinfl", &quad_isinfl),
      E("isnanl", &quad_isnanl), E("ldexpl", &quad_ldexpl), E("lgammal", &quad_lgammal),
      E("lgammal_r", &quad_lgammal_r), E("llrintl", &quad_llrintl), E("log10l", &quad_log10l),
      E("log1pl", &quad_log1pl), E("log2l", &quad_log2l), E("logbl", &quad_logbl), E("logl", &quad_logl),
      E("lrintl", &quad_lrintl), E("modfl", &quad_modfl), E("nanl", &quad_nanl), E("nearbyintl", &quad_nearbyintl),
      E("nextafterl", &quad_nextafterl), E("nexttoward", &quad_nexttoward), E("nexttowardf", &quad_nexttowardf),
      E("nexttowardl", &quad_nexttowardl), E("powl", &quad_powl), E("remainderl", &quad_remainderl),
      E("remquol", &quad_remquol), E("rintl", &quad_rintl), E("roundl", &quad_roundl), E("scalblnl", &quad_scalblnl),
      E("scalbnl", &quad_scalbnl), E("significandl", &quad_significandl), E("sincosl", &quad_sincosl),
      E("sinhl", &quad_sinhl), E("sinl", &quad_sinl), E("tanhl", &quad_tanhl),
      E("tanl", &quad_tanl), E("tgammal", &quad_tgammal), E("truncl", &quad_truncl),
  };
  for (size_t i = 0; i < sizeof table / sizeof table[0]; i++) {
    if (!strcmp(table[i].name, name)) return table[i].fn;
  }
  return NULL;
}
