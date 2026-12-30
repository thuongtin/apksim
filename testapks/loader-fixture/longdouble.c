// Host-side probe of %Lf, %Lg, %Le and %La on memory that is not zero (run with dirtymalloc.c inserted): the text
// quad_print makes ends in a NUL, and printf writes what belongs to it and nothing from the memory behind it.
#include <dlfcn.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

typedef uint64_t Quad __attribute__((vector_size(16)));  // Android's long double, in a register as Android has it

enum { ROOM = 40000 };
static int failures;

int main(int argc, char **argv) {
  if (argc != 2) return 2;
  unsigned char *volatile fresh = malloc(64);  // volatile: or clang reads what it likes from new memory
  if (!fresh || !fresh[0] || !fresh[63]) {
    fputs("longdouble failed: new memory is zero here, so this proves nothing (insert dirtymalloc.c's)\n", stderr);
    return 1;
  }
  free(fresh);
  void *lib = dlopen(argv[1], RTLD_NOW | RTLD_LOCAL);
  if (!lib) { fprintf(stderr, "%s\n", dlerror()); return 2; }
  void *(*lookup)(const char *) = dlsym(lib, "bionic_lookup");
  char *(*quad)(const uint64_t *, const char *, int, char, int *) = dlsym(lib, "quad_print");
  if (!lookup || !quad) return 2;
  // A library passes variadic arguments as AAPCS does, in registers: a prototype without "..." does that here too.
  int (*print)(char *, size_t, const char *, Quad) = lookup("snprintf");
  if (!print) return 2;

  const Quad one = {0, 0x3fffull << 48}, minus = {0, 0xbfffull << 48}, zero = {0, 0};
  const Quad inf = {0, 0x7fffull << 48}, nan = {0, 0x7fff8ull << 44};
  // The text wanted is before, then `zeros` zeros, then after.
  const struct { const char *format; Quad value; const char *before; int zeros; const char *after; } cases[] = {
      {"%.2Lf", one, "1.00", 0, ""},
      {"%Lf", one, "1.000000", 0, ""},
      {"%Lg", one, "1", 0, ""},
      {"%Le", one, "1.000000e+00", 0, ""},
      {"%La", one, "0x1p+0", 0, ""},
      {"%Lf", zero, "0.000000", 0, ""},
      {"%.0Lf", zero, "0", 0, ""},
      {"%#.0Lf", zero, "0.", 0, ""},
      {"%Lg", zero, "0", 0, ""},
      {"%Le", zero, "0.000000e+00", 0, ""},
      {"%La", zero, "0x0p+0", 0, ""},
      {"%Lf", inf, "inf", 0, ""},
      {"%+Lg", inf, "+inf", 0, ""},
      {"%.600Le", inf, "inf", 0, ""},
      {"%La", inf, "inf", 0, ""},
      {"%LF", nan, "NAN", 0, ""},
      {"%Lg", nan, "nan", 0, ""},
      {"%.600Le", nan, "nan", 0, ""},
      {"%La", nan, "nan", 0, ""},
      {"%010.2Lf|", minus, "-000001.00|", 0, ""},
      {"%-10.2Lf|", one, "1.00      |", 0, ""},
      {"%.600Lf", one, "1.", 600, ""},
      {"%.17100Lf", one, "1.", 17100, ""},
      {"%.17100Lf", zero, "0.", 17100, ""},
      {"%#.600Lg", one, "1.", 599, ""},
      {"%.600Le", one, "1.", 600, "e+00"},
      {"%.17100Le", one, "1.", 17100, "e+00"},
      {"%.600La", one, "0x1.", 600, "p+0"},
      {"%.17100La", zero, "0x0.", 17100, "p+0"},
  };
  static char want[ROOM], got[ROOM];
  for (size_t i = 0; i < sizeof cases / sizeof cases[0]; i++) {
    size_t n = (size_t)snprintf(want, ROOM, "%s", cases[i].before);
    memset(want + n, '0', (size_t)cases[i].zeros);
    n += (size_t)cases[i].zeros;
    n += (size_t)snprintf(want + n, ROOM - n, "%s", cases[i].after);
    memset(got, '#', ROOM);
    int length = print(got, ROOM, cases[i].format, cases[i].value);
    size_t clean = n + 1;  // the first byte past the NUL that was written on
    while (clean < ROOM && got[clean] == '#') clean++;
    if (length != (int)n || memcmp(want, got, n + 1) || clean != ROOM) {
      fprintf(stderr, "longdouble failed: %s (case %zu) returned %d, not %zu, wrote \"%.40s\"%s\n", cases[i].format, i,
              length, n, got, clean != ROOM ? " and past the end" : "");
      failures++;
    }
  }

  static const struct { char conv; int prec; } texts[] = {{'f', 2}, {'g', -1}, {'e', -1}, {'a', -1}, {'f', 17000}};
  for (size_t i = 0; i < sizeof texts / sizeof texts[0]; i++) {
    int length;
    char *text = quad((const uint64_t *)&one, "", texts[i].prec, texts[i].conv, &length);
    if (!text) return 2;
    if (text[length]) {
      fprintf(stderr, "longdouble failed: quad_print's text for %%L%c, precision %d, ends without a NUL\n",
              texts[i].conv, texts[i].prec);
      failures++;
    }
    free(text);
  }
  if (failures) return 1;
  puts("longdouble: ok");
  return 0;
}
