#!/usr/bin/env python3
"""Writes quadvalues.h: values of the long double functions for quadfixture.c, as IEEE quads, from mpmath (pip install
mpmath) at 1000 bits, so that no C library is asked what is right."""
import mpmath as mp

mp.mp.prec = 1000


def quad(x):
    """The nearest quad, as (high, low) words."""
    x = mp.mpf(x)
    if x == 0:
        return 0, 0
    sign, x = (1 << 127, -x) if x < 0 else (0, x)
    exp = int(mp.floor(mp.log(x, 2)))
    if mp.ldexp(1, exp) > x:
        exp -= 1
    elif mp.ldexp(1, exp + 1) <= x:
        exp += 1
    m = int(mp.nint(mp.ldexp(x, 112 - max(exp, -16382))))  # half to even
    bits = m if exp < -16382 else m + ((exp + 16382) << 112)
    bits |= sign
    return bits >> 64, bits & (1 << 64) - 1


def value(words):
    bits = words[0] << 64 | words[1]
    exp, m = bits >> 112 & 0x7fff, bits & (1 << 112) - 1
    x = mp.ldexp(mp.mpf(m + (1 << 112) if exp else m), max(exp, 1) - 16383 - 112)
    return -x if bits >> 127 else x


small, all_, over1 = ["0.1", "-0.7", "0.99"], ["0.3", "-1.7", "12.5", "3000.125", "1e-30"], ["1.1", "2.5", "1e25"]
positive = ["0.3", "1.7", "12.5", "1e300", "1e-4000"]
one = {
    "sinl": (mp.sin, all_ + ["1e40"]), "cosl": (mp.cos, all_ + ["1e40"]), "tanl": (mp.tan, all_),
    "asinl": (mp.asin, small), "acosl": (mp.acos, small), "atanl": (mp.atan, all_),
    "sinhl": (mp.sinh, all_), "coshl": (mp.cosh, all_), "tanhl": (mp.tanh, all_),
    "asinhl": (mp.asinh, all_), "acoshl": (mp.acosh, over1), "atanhl": (mp.atanh, small),
    "expl": (mp.exp, all_ + ["11000"]), "exp2l": (lambda x: mp.power(2, x), all_), "expm1l": (mp.expm1, all_),
    "logl": (mp.log, positive), "log2l": (lambda x: mp.log(x) / mp.log(2), positive), "log10l": (mp.log10, positive),
    "log1pl": (mp.log1p, ["0.3", "-0.7", "12.5"]),  # Android's loses bits of a tiny one
    "sqrtl": (mp.sqrt, positive), "cbrtl": (mp.cbrt, positive), "erfl": (mp.erf, all_[:3]), "erfcl": (mp.erfc, all_[:3]),
    "lgammal": (lambda x: mp.log(abs(mp.gamma(x))), ["0.3", "-1.7", "12.5", "3000.125"]),
    "floorl": (mp.floor, all_), "ceill": (mp.ceil, all_), "rintl": (mp.nint, all_), "fabsl": (abs, all_),
    "truncl": (lambda x: mp.sign(x) * mp.floor(abs(x)), all_),
    "roundl": (lambda x: mp.sign(x) * mp.floor(abs(x) + mp.mpf(1) / 2), all_),
}
two = {
    "powl": (mp.power, [("1.7", "30.3"), ("0.3", "1000.5"), ("3000.125", "-1.7"), ("2", "0.5")]),
    "atan2l": (mp.atan2, [("0.3", "-1.7"), ("-12.5", "1e-30")]),
    "hypotl": (mp.hypot, [("0.3", "-1.7"), ("1e4000", "1e4000")]),
    "fmodl": (lambda x, y: x - y * mp.floor(x / y), [("3000.125", "0.7"), ("1e40", "3.7")]),
    "fmaxl": (max, [("0.3", "-1.7"), ("0.3", "0.30000000000000000000000000001")]),
    "fminl": (min, [("0.3", "-1.7"), ("0.3", "0.30000000000000000000000000001")]),
    "fdiml": (lambda x, y: max(x - y, 0), [("0.3", "-1.7"), ("-1.7", "0.3")]),
}
complex_ = {n: getattr(mp, f) for n, f in {
    "cexpl": "exp", "clogl": "log", "csqrtl": "sqrt", "csinl": "sin", "ccosl": "cos", "ctanl": "tan", "csinhl": "sinh",
    "ccoshl": "cosh", "ctanhl": "tanh", "casinl": "asin", "cacosl": "acos", "catanl": "atan", "casinhl": "asinh",
    "cacoshl": "acosh", "catanhl": "atanh"}.items()}
texts = ["3.14159265358979323846264338327950288419716939937510", "0.1", "-1e-4940", "1.18973149535723176508575932662800702e4932",
         "6.475175119438025110924438958227646552e-4966", "123456789012345678901234567890123456789", "1e4000",
         "0x1.23456789abcdef0123456789abcdp+77", "0x1.00000000000000000000000000008p0", "0x1.00000000000000000000000000018p0"]


def c(x):
    return "{0x%016xull, 0x%016xull}" % quad(x)


def text_value(s):
    if not s.startswith("0x"):
        return mp.mpf(s)
    digits, exp = s[2:].split("p")
    whole, part = (digits + ".").split(".")[:2]
    return mp.ldexp(mp.mpf(int(whole + part, 16)), int(exp) - 4 * len(part))


print("// Written by quadvalues.py: do not edit. A quad is {its high word, its low word}.")
print("static const struct { const char *name; Quad1 *f; Words x, y; } ONE[] = {")
for name, (f, xs) in one.items():
    for x in xs:
        q = quad(x)
        print('    {"%s", %s, {0x%016xull, 0x%016xull}, %s},' % (name, name, *q, c(f(value(q)))))
print("};\nstatic const struct { const char *name; Quad2 *f; Words x, y, z; } TWO[] = {")
for name, (f, xs) in two.items():
    for x, y in xs:
        x, y = quad(x), quad(y)
        print('    {"%s", %s, {0x%016xull, 0x%016xull}, {0x%016xull, 0x%016xull}, %s},' % (name, name, *x, *y, c(f(value(x), value(y)))))
print("};\n// Of 0.3 - 0.7i.\nstatic const struct { const char *name; Complex1 *f; Words re, im; } COMPLEX[] = {")
z = mp.mpc(value(quad("0.3")), value(quad("-0.7")))
for name, f in complex_.items():
    print('    {"%s", %s, %s, %s},' % (name, name, c(f(z).real), c(f(z).imag)))
print("};\nstatic const struct { const char *text; Words x; } TEXTS[] = {")
for s in texts:
    print('    {"%s", %s},' % (s, c(text_value(s))))
print("};")
