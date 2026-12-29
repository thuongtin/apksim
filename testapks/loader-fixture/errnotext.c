// Host-side probe of the text a library gets for an errno: bionic's words (libc/private/bionic_errdefs.h,
// libc/bionic/strerror.cpp) by Android's numbers from strerror, strerror_l, both strerror_r's, perror and %m.
#include <dlfcn.h>
#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

static int failures;
static void same(const char *what, int code, const char *want, const char *got) {
  if (got && !strcmp(want, got)) return;
  fprintf(stderr, "errnotext failed: %s of %d is \"%s\", not \"%s\"\n", what, code, got ? got : "(null)", want);
  failures++;
}
static void is(const char *what, int code, long want, long got) {
  if (want == got) return;
  fprintf(stderr, "errnotext failed: %s of %d is %ld, not %ld\n", what, code, got, want);
  failures++;
}

int main(int argc, char **argv) {
  if (argc != 2) return 2;
  void *lib = dlopen(argv[1], RTLD_NOW | RTLD_LOCAL);
  if (!lib) { fprintf(stderr, "%s\n", dlerror()); return 2; }
  void *(*lookup)(const char *) = dlsym(lib, "bionic_lookup");
  if (!lookup) return 2;
  int *(*location)(void) = lookup("__errno");
  char *(*str)(int) = lookup("strerror");
  char *(*str_l)(int, void *) = lookup("strerror_l");
  int (*posix)(int, char *, size_t) = lookup("strerror_r");
  char *(*gnu)(int, char *, size_t) = lookup("__gnu_strerror_r");
  void (*perr)(const char *) = lookup("perror");
  // A library passes variadic arguments as AAPCS does, in registers: a prototype without "..." does that here too.
  int (*print)(char *, size_t, const char *, long, long) = lookup("snprintf");
  if (!location || !str || !str_l || !posix || !gnu || !perr || !print) return 2;
  int *guest = location();  // one cached __errno() pointer, as compiled code keeps

  static const struct { int code; const char *text; } all[] = {
      {0, "Success"}, {2, "No such file or directory"}, {11, "Try again"}, {12, "Out of memory"},
      {35, "Resource deadlock would occur"}, {41, "Unknown error 41"}, {58, "Unknown error 58"},
      {95, "Operation not supported on transport endpoint"}, {133, "Memory page has hardware error"},
      {134, "Unknown error 134"}, {9999, "Unknown error 9999"}, {-1, "Unknown error -1"},
      {-2147483647 - 1, "Unknown error -2147483648"},
  };
  for (size_t i = 0; i < sizeof all / sizeof all[0]; i++) {
    int code = all[i].code;
    const char *want = all[i].text;
    size_t length = strlen(want);
    char buf[128], cut[128];
    *guest = 7;
    same("strerror", code, want, str(code));
    same("strerror_l", code, want, str_l(code, NULL));
    is("errno after strerror", code, 7, *guest);
    is("strerror_r", code, 0, posix(code, buf, sizeof buf));
    same("strerror_r", code, want, buf);
    is("strerror_r with just room", code, 0, posix(code, buf, length + 1));
    // Too short by the NUL alone, and by more: ERANGE (34), what fits, and errno as it was.
    snprintf(cut, sizeof cut, "%.*s", (int)length - 1, want);
    is("strerror_r a byte short", code, 34, posix(code, buf, length));
    same("strerror_r a byte short", code, cut, buf);
    strcpy(buf, "as it was");
    is("strerror_r with no room", code, 34, posix(code, buf, 0));
    same("strerror_r with no room", code, "as it was", buf);
    is("__gnu_strerror_r's buffer", code, 1, gnu(code, buf, sizeof buf) == buf);
    same("__gnu_strerror_r", code, want, buf);
    snprintf(cut, sizeof cut, "%.4s", want);
    same("__gnu_strerror_r cut", code, cut, gnu(code, buf, 5));
    is("__gnu_strerror_r with no room", code, 1, gnu(code, buf, 0) == buf);
    is("errno after the strerror_r's", code, 7, *guest);
  }

  // perror and %m say the errno the library has, which it may have set itself.
  for (size_t i = 0; i < sizeof all / sizeof all[0]; i++) {
    int code = all[i].code;
    char got[256], want[256];
    *guest = code;
    print(got, sizeof got, "%s: %m", (long)"why", 0);
    snprintf(want, sizeof want, "why: %s", all[i].text);
    same("%m", code, want, got);
    static const char *const messages[] = {"why", "", NULL};
    for (int m = 0; m < 3; m++) {
      int fds[2];
      if (pipe(fds)) return 2;
      fflush(stderr);
      int saved = dup(2);
      dup2(fds[1], 2);
      *guest = code;
      perr(messages[m]);
      int after = *guest;
      fflush(stderr);
      dup2(saved, 2);
      close(saved);
      close(fds[1]);
      ssize_t n = read(fds[0], got, sizeof got - 1);
      close(fds[0]);
      got[n > 0 ? n : 0] = 0;
      snprintf(want, sizeof want, "%s%s\n", m == 0 ? "why: " : "", all[i].text);
      same("perror", code, want, got);
      is("errno after perror", code, code, after);
    }
  }
  // A number the library stored stays that number, also one whose value the Mac gives to another errno: for %m, which
  // says strerror's words for it, through the pointer it kept and through __errno() asked again.
  for (int code = 1; code <= 133; code++) {
    char got[256], want[256];
    *guest = code;
    print(got, sizeof got, "%m", 0, 0);
    snprintf(want, sizeof want, "%s", str(code));
    same("%m stored", code, want, got);
    is("the kept pointer after %m", code, code, *guest);
    is("__errno() again", code, code, *location());
  }
  // And a call that then fails with the Mac's number of that value is heard: Android's ELOOP (40) is the Mac's 62.
  char loop[] = "/tmp/errnotext-XXXXXX";
  int (*open_)(const char *, int, long) = lookup("open");
  int made = mkstemp(loop);
  if (!open_ || made < 0 || close(made) || unlink(loop) || symlink(loop, loop)) return 2;
  *guest = 62;
  is("open of a link to itself", ELOOP, -1, open_(loop, 0, 0));
  unlink(loop);
  char heard[128];
  print(heard, sizeof heard, "%m", 0, 0);
  same("%m after a failed open, with 62 stored before", 40, str(40), heard);
  is("errno after that open", 40, 40, *guest);

  // %m takes no argument, has a string's width, precision and flags, and "%%m" is only text.
  char got[128];
  *guest = 11;
  print(got, sizeof got, "[%11m|%-11m|%.3m]%%m %ld %ld", 1, 2);
  same("%m with a width and a precision", 11, "[  Try again|Try again  |Try]%m 1 2", got);
  is("errno after %m", 11, 11, *guest);

  if (failures) return 1;
  puts("errnotext: ok");
  return 0;
}
