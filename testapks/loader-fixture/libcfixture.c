// Part of libloaderfixture.so: bionic calls whose structs, constants or calling convention differ from the host C
// library's, so that finding the host's function by name is wrong. Every struct a call fills is followed by guard
// bytes: the host's is often larger than Android's (a statfs of 2168 bytes against 120 on macOS), and the rest of it
// landed on whatever the caller kept next to it. Also the variadic functions (Android passes their arguments in
// registers, macOS on the stack) and dlopen's failures. A device passes all of it. NativeLoaderTest runs it.
#define _GNU_SOURCE
#include <android/dlext.h>
#include <dirent.h>
#include <dlfcn.h>
#include <elf.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <link.h>
#include <limits.h>
#include <math.h>
#include <linux/futex.h>
#include <malloc.h>
#include <net/if.h>
#include <netinet/in.h>
#include <pthread.h>
#include <sched.h>
#include <signal.h>
#include <stdarg.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/epoll.h>
#include <sys/eventfd.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/resource.h>
#include <sys/sysmacros.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/statfs.h>
#include <sys/statvfs.h>
#include <sys/syscall.h>
#include <sys/sysinfo.h>
#include <sys/time.h>
#include <sys/timerfd.h>
#include <sys/uio.h>
#include <sys/utsname.h>
#include <sys/wait.h>
#include <termios.h>
#include <uchar.h>
#include <unistd.h>
#include <wchar.h>
#include <zlib.h>

static char err[400];
#define FAIL(...) do { snprintf(err, sizeof err, __VA_ARGS__); return err; } while (0)

// The struct, filled with 0xA5 like the bytes after it.
#define GUARDED(T, name) struct { T v; unsigned char after[2600]; } name; memset(&name, 0xA5, sizeof name)
#define INTACT(name) intact(name.after, sizeof name.after)
static int intact(const unsigned char *p, size_t n) {
  for (size_t i = 0; i < n; i++) if (p[i] != 0xA5) return 0;
  return 1;
}

static const char *check_uname(void) {
  GUARDED(struct utsname, u);
  if (uname(&u.v)) FAIL("uname: errno %d", errno);
  if (!INTACT(u)) FAIL("uname wrote past struct utsname");
  if (strcmp(u.v.sysname, "Linux")) FAIL("uname's sysname is \"%.60s\"", u.v.sysname);
#if defined(__aarch64__)
  if (strcmp(u.v.machine, "aarch64")) FAIL("uname's machine is \"%.60s\"", u.v.machine);
#else
  if (strcmp(u.v.machine, "x86_64")) FAIL("uname's machine is \"%.60s\"", u.v.machine);
#endif
  int major = 0, minor = -1;
  if (sscanf(u.v.release, "%d.%d", &major, &minor) != 2 || major < 3) FAIL("uname's release is \"%.60s\"", u.v.release);
  return "ok";
}

static const char *check_statfs(const char *dir) {
  int fd = open(dir, O_RDONLY | O_DIRECTORY);
  if (fd < 0) FAIL("open(%s): errno %d", dir, errno);
#define SAME(what, call, T)                                                                                       \
  do {                                                                                                            \
    GUARDED(T, s);                                                                                                \
    if (call) FAIL(what ": errno %d", errno);                                                                     \
    if (!INTACT(s)) FAIL(what " wrote past its struct");                                                          \
    if (s.v.f_bsize < 512 || s.v.f_bsize > (1 << 24) || s.v.f_frsize < 512 || s.v.f_frsize > (1 << 24))           \
      FAIL(what ": f_bsize %lu, f_frsize %lu", (unsigned long)s.v.f_bsize, (unsigned long)s.v.f_frsize);           \
    if (s.v.f_blocks * s.v.f_frsize < (1u << 24) || s.v.f_bavail > s.v.f_blocks || s.v.f_bfree > s.v.f_blocks)     \
      FAIL(what ": %lu blocks, %lu free", (unsigned long)s.v.f_blocks, (unsigned long)s.v.f_bfree);                \
  } while (0)
  SAME("statfs", statfs(dir, &s.v), struct statfs);
  SAME("statfs64", statfs64(dir, &s.v), struct statfs64);
  SAME("fstatfs", fstatfs(fd, &s.v), struct statfs);
  SAME("fstatfs64", fstatfs64(fd, &s.v), struct statfs64);
  SAME("statvfs", statvfs(dir, &s.v), struct statvfs);
  SAME("statvfs64", statvfs64(dir, &s.v), struct statvfs64);
  SAME("fstatvfs", fstatvfs(fd, &s.v), struct statvfs);
  SAME("fstatvfs64", fstatvfs64(fd, &s.v), struct statvfs64);
  struct statvfs v;
  if (statvfs(dir, &v) || v.f_namemax != 255) FAIL("statvfs: f_namemax %lu", v.f_namemax);
  errno = 0;
  if (statfs("/no/such/folder", &(struct statfs){0}) != -1 || errno != ENOENT) FAIL("statfs of no folder: errno %d", errno);
  close(fd);
  return "ok";
}

static const char *check_times(void) {
  GUARDED(struct timeval, t);
  if (gettimeofday(&t.v, NULL)) FAIL("gettimeofday: errno %d", errno);
  if (!INTACT(t)) FAIL("gettimeofday wrote past struct timeval");
  if (t.v.tv_usec < 0 || t.v.tv_usec >= 1000000) FAIL("gettimeofday gave %ld microseconds", (long)t.v.tv_usec);
  if (t.v.tv_sec < 1600000000) FAIL("gettimeofday gave %ld seconds", (long)t.v.tv_sec);
  GUARDED(struct rusage, r);
  if (getrusage(RUSAGE_SELF, &r.v)) FAIL("getrusage: errno %d", errno);
  if (!INTACT(r)) FAIL("getrusage wrote past struct rusage");
  if (r.v.ru_utime.tv_usec < 0 || r.v.ru_utime.tv_usec >= 1000000) FAIL("getrusage: ru_utime %ld us", (long)r.v.ru_utime.tv_usec);
  // Kilobytes on Linux, bytes on macOS.
  if (r.v.ru_maxrss < 1024 || r.v.ru_maxrss > 64L << 20) FAIL("getrusage: ru_maxrss %ld kB", r.v.ru_maxrss);
  return "ok";
}

// errno set to 0 and read through one pointer around a call, as the compiler does with __errno()'s answer (the function
// is const): a failure has to reach that copy.
static const char *check_socket_errno(void) {
  int *volatile where = &errno;
  int sv[2];
  char b[8];
  if (socketpair(AF_UNIX, SOCK_STREAM | SOCK_NONBLOCK, 0, sv)) FAIL("socketpair: errno %d", errno);
#define FAILS(call, want) *where = 0; if ((call) != -1 || *where != (want)) FAIL(#call ": errno %d, not %d", *where, want)
  FAILS(recv(sv[0], b, sizeof b, 0), EAGAIN);
  FAILS(recvfrom(sv[0], b, sizeof b, 0, NULL, NULL), EAGAIN);
  struct iovec part = {b, sizeof b};
  FAILS(recvmsg(sv[0], &(struct msghdr){.msg_iov = &part, .msg_iovlen = 1}, 0), EAGAIN);
  FAILS(read(sv[0], b, sizeof b), EAGAIN);
  FAILS(connect(-1, (struct sockaddr *)&(struct sockaddr_in){.sin_family = AF_INET}, sizeof(struct sockaddr_in)), EBADF);
  FAILS(accept(-1, NULL, NULL), EBADF);
  FAILS(send(-1, b, 1, 0), EBADF);
  FAILS(sendmsg(-1, &(struct msghdr){.msg_iov = &part, .msg_iovlen = 1}, 0), EBADF);
  FAILS(write(-1, b, 1), EBADF);
  FAILS(getsockopt(-1, SOL_SOCKET, SO_ERROR, b, &(socklen_t){4}), EBADF);
  FAILS(getpeername(-1, (struct sockaddr *)&(struct sockaddr_storage){0}, &(socklen_t){sizeof(struct sockaddr_storage)}), EBADF);
  struct ifreq none = {.ifr_name = "nosuch0"};
  FAILS(ioctl(sv[0], SIOCGIFINDEX, &none), ENODEV);
  int timer = timerfd_create(CLOCK_MONOTONIC, TFD_NONBLOCK), epoll = epoll_create1(0);
  uint64_t expired;
  if (timer < 0 || epoll < 0) FAIL("timerfd_create, epoll_create1: errno %d", errno);
  FAILS(read(timer, &expired, sizeof expired), EAGAIN);
  FAILS(close(-1), EBADF);  // with an epoll instance open, which looks up every fd that closes
  FAILS(dup(-1), EBADF);
  char *end = NULL;
  *where = 0;
  if (strtol("99999999999999999999999999999", &end, 10) != LONG_MAX || *where != ERANGE)
    FAIL("strtol overflow: errno %d, not %d", *where, ERANGE);
  *where = EEXIST;
  if (strtol("4242", &end, 10) != 4242 || *where != EEXIST)
    FAIL("strtol(4242) clobbered errno: %d", *where);
  *where = 0;
  if (strtod("1e500", &end) != HUGE_VAL || *where != ERANGE)
    FAIL("strtod overflow: errno %d, not %d", *where, ERANGE);
  *where = 0;
  FILE *missing = fopen("/no/such/folder/file", "r");
  if (missing || *where != ENOENT) {
    if (missing) fclose(missing);
    FAIL("fopen missing: errno %d, not %d", *where, ENOENT);
  }
  char longname[300];
  longname[0] = '/';
  memset(longname + 1, 'a', sizeof longname - 2);
  longname[sizeof longname - 1] = '\0';
  *where = 0;
  FILE *toolong = fopen(longname, "r");
  if (toolong || *where != ENAMETOOLONG) {
    if (toolong) fclose(toolong);
    FAIL("fopen longname: errno %d, not %d", *where, ENAMETOOLONG);
  }
  const char *base_tmp = getenv("TMPDIR");
  char tbuf[512];
  snprintf(tbuf, sizeof tbuf, "%s/esyncXXXXXX", base_tmp && *base_tmp ? base_tmp : "/tmp");
  if (!mkdtemp(tbuf)) FAIL("mkdtemp: errno %d", errno);
  char child[544];
  snprintf(child, sizeof child, "%s/f", tbuf);
  int cfd = open(child, O_CREAT | O_WRONLY, 0600);
  if (cfd < 0) {
    rmdir(tbuf);
    FAIL("open child: errno %d", errno);
  }
  close(cfd);
  FAILS(rmdir(tbuf), ENOTEMPTY);
  DIR *dp = opendir(tbuf);
  if (!dp) {
    unlink(child);
    rmdir(tbuf);
    FAIL("opendir: errno %d", errno);
  }
  *where = 0;
  while (readdir(dp)) {}
  int eof_zero = *where;
  rewinddir(dp);
  *where = EEXIST;
  while (readdir(dp)) {}
  int eof_keep = *where;
  closedir(dp);
  unlink(child);
  rmdir(tbuf);
  if (eof_zero != 0) FAIL("readdir at EOF (from 0): errno %d", eof_zero);
  if (eof_keep != EEXIST) FAIL("readdir at EOF (from EEXIST): errno %d", eof_keep);
  // Variadic/stack arguments (>8 args) survive the errno-sync trampoline intact.
  char vbuf[128] = {0};
  if (snprintf(vbuf, sizeof vbuf, "%d,%d,%d,%d,%d,%d,%d,%d,%d,%d", 1, 2, 3, 4, 5, 6, 7, 8, 9, 10) <= 0 ||
      strcmp(vbuf, "1,2,3,4,5,6,7,8,9,10") != 0)
    FAIL("snprintf 10 args: got %s", vbuf);
#undef FAILS
  close(timer);
  close(epoll);
  close(sv[0]);
  close(sv[1]);
  return "ok";
}

static const char *check_termios(void) {
  int p[2];
  if (pipe(p)) FAIL("pipe failed");
  GUARDED(struct termios, t);
  errno = 0;
  if (tcgetattr(p[0], &t.v) != -1 || errno != ENOTTY) FAIL("tcgetattr on a pipe: errno %d", errno);
  if (!INTACT(t)) FAIL("tcgetattr wrote past struct termios");
  tcgetattr(0, &t.v);  // a terminal here when apksim runs in one
  if (!INTACT(t)) FAIL("tcgetattr(0) wrote past struct termios");
  errno = 0;
  if (tcgetattr(-1, &t.v) != -1 || errno != EBADF) FAIL("tcgetattr(-1): errno %d", errno);
  close(p[0]);
  close(p[1]);
  return "ok";
}

static const char *check_sigaltstack(void) {
  GUARDED(stack_t, old);
  if (sigaltstack(NULL, &old.v)) FAIL("sigaltstack(NULL): errno %d", errno);
  if (!INTACT(old)) FAIL("sigaltstack wrote past stack_t");
  if (old.v.ss_flags & ~(SS_DISABLE | SS_ONSTACK)) FAIL("sigaltstack: ss_flags %#x", old.v.ss_flags);
  static char stack[65536];
  stack_t ss = {.ss_sp = stack, .ss_size = sizeof stack}, now;
  if (sigaltstack(&ss, NULL)) FAIL("sigaltstack(64 KB): errno %d", errno);
  if (sigaltstack(NULL, &now) || now.ss_sp != stack || now.ss_size != sizeof stack || now.ss_flags) FAIL("the stack set is not the one reported");
  errno = 0;
  ss.ss_size = 16;
  if (sigaltstack(&ss, NULL) != -1 || errno != ENOMEM) FAIL("a 16-byte stack: errno %d", errno);
  if (sigaltstack(&old.v, NULL)) FAIL("sigaltstack (restore): errno %d", errno);
  if (sigaltstack(NULL, &now) || (now.ss_flags & SS_DISABLE) != (old.v.ss_flags & SS_DISABLE)) FAIL("the old stack was not restored");
  return "ok";
}

static const char *check_rlimits(void) {
  GUARDED(struct rlimit, files);
  if (getrlimit(RLIMIT_NOFILE, &files.v)) FAIL("getrlimit(NOFILE): errno %d", errno);
  if (!INTACT(files)) FAIL("getrlimit wrote past struct rlimit");
  if (files.v.rlim_cur < 64 || files.v.rlim_cur != (rlim_t)sysconf(_SC_OPEN_MAX))
    FAIL("getrlimit(NOFILE) is %lu, sysconf(_SC_OPEN_MAX) %ld", (unsigned long)files.v.rlim_cur, sysconf(_SC_OPEN_MAX));
  struct rlimit same = files.v, again;
  if (setrlimit(RLIMIT_NOFILE, &same)) FAIL("setrlimit(NOFILE) to itself: errno %d", errno);
  if (prlimit(0, RLIMIT_NOFILE, NULL, &again)) FAIL("prlimit(NOFILE): errno %d", errno);
  if (again.rlim_cur != files.v.rlim_cur) FAIL("prlimit(NOFILE) is %lu", (unsigned long)again.rlim_cur);
  struct rlimit as;
  if (getrlimit(RLIMIT_AS, &as)) FAIL("getrlimit(AS): errno %d", errno);
  // No limit, unless the container or shell this runs in has one; macOS's own RLIM_INFINITY is another number.
  if (as.rlim_cur == 0x7fffffffffffffffUL) FAIL("getrlimit(AS) is macOS's RLIM_INFINITY");
  errno = 0;
  if (getrlimit(99, &as) != -1 || errno != EINVAL) FAIL("getrlimit(99): errno %d", errno);
  return "ok";
}

static const char *check_multibyte(void) {
  // "a", e acute, the euro sign, an emoji outside the BMP.
  static const char text[] = "a\xc3\xa9\xe2\x82\xac\xf0\x9f\x98\x80";
  static const wchar_t wide[] = {'a', 0xe9, 0x20ac, 0x1f600, 0};
  GUARDED(mbstate_t, st);
  memset(&st.v, 0, sizeof st.v);
  const char *p = text;
  for (int i = 0; i < 4; i++) {
    wchar_t c = 0;
    size_t n = mbrtowc(&c, p, strlen(p), &st.v);
    if (n != (size_t)(i + 1) || c != wide[i]) FAIL("mbrtowc %d: %zd, U+%04x", i, n, c);
    p += n;
  }
  // A character a byte at a time: the state holds what came before.
  wchar_t c = 0;
  if (mbrtowc(&c, "\xe2", 1, &st.v) != (size_t)-2 || mbsinit(&st.v)) FAIL("mbrtowc of the first of three bytes");
  if (mbrtowc(&c, "\x82", 1, &st.v) != (size_t)-2) FAIL("mbrtowc of the second of three bytes");
  if (mbrtowc(&c, "\xac", 1, &st.v) != 1 || c != 0x20ac || !mbsinit(&st.v)) FAIL("mbrtowc of the third byte: U+%04x", c);
  errno = 0;
  if (mbrtowc(&c, "\xff", 1, &st.v) != (size_t)-1 || errno != EILSEQ) FAIL("mbrtowc of 0xff: errno %d", errno);
  memset(&st.v, 0, sizeof st.v);
  if (mbrtowc(&c, "\xc0\x80", 2, &st.v) != (size_t)-1) FAIL("mbrtowc took an overlong NUL");
  memset(&st.v, 0, sizeof st.v);
  if (mbrlen(text + 1, 8, &st.v) != 2) FAIL("mbrlen");
  if (mbrtowc(&c, "", 1, &st.v) != 0 || c != 0) FAIL("mbrtowc of NUL");
  wchar_t out[16];
  const char *src = text;
  if (mbsrtowcs(NULL, &src, 0, &st.v) != 4 || src != text) FAIL("mbsrtowcs(NULL) counts wrong");
  if (mbsrtowcs(out, &src, 16, &st.v) != 4 || src || wmemcmp(out, wide, 5)) FAIL("mbsrtowcs");
  src = text;
  if (mbsnrtowcs(out, &src, 4, 16, &st.v) != 2 || out[1] != 0xe9) FAIL("mbsnrtowcs of four bytes");
  memset(&st.v, 0, sizeof st.v);
  char mb[16];
  if (wcrtomb(mb, 0x20ac, &st.v) != 3 || memcmp(mb, "\xe2\x82\xac", 3)) FAIL("wcrtomb");
  errno = 0;
  if (wcrtomb(mb, 0x110000, &st.v) != (size_t)-1 || errno != EILSEQ) FAIL("wcrtomb past Unicode: errno %d", errno);
  const wchar_t *wsrc = wide;
  if (wcsrtombs(NULL, &wsrc, 0, &st.v) != 10) FAIL("wcsrtombs(NULL) counts wrong");
  if (wcsrtombs(mb, &wsrc, sizeof mb, &st.v) != 10 || wsrc || strcmp(mb, text)) FAIL("wcsrtombs");
  wsrc = wide;
  if (wcsrtombs(mb, &wsrc, 5, &st.v) != 3 || wsrc != wide + 2) FAIL("wcsrtombs into five bytes");
  wsrc = wide;
  if (wcsnrtombs(mb, &wsrc, 2, sizeof mb, &st.v) != 3) FAIL("wcsnrtombs of two");
  char16_t u16[2] = {0, 0};
  if (mbrtoc16(&u16[0], text + 6, 4, &st.v) != 4 || mbrtoc16(&u16[1], "x", 1, &st.v) != (size_t)-3 || u16[0] != 0xd83d || u16[1] != 0xde00)
    FAIL("mbrtoc16 gave %04x %04x", u16[0], u16[1]);
  size_t first = c16rtomb(mb, 0xd83d, &st.v);
  if (first != 0 || c16rtomb(mb, 0xde00, &st.v) != 4 || memcmp(mb, text + 6, 4)) FAIL("c16rtomb");
  char32_t u32 = 0;
  if (mbrtoc32(&u32, text + 6, 4, &st.v) != 4 || u32 != 0x1f600) FAIL("mbrtoc32");
  if (c32rtomb(mb, 0xe9, &st.v) != 2) FAIL("c32rtomb");
  if (!INTACT(st)) FAIL("a multibyte function wrote past mbstate_t");
  if (mbstowcs(out, text, 16) != 4 || wcstombs(mb, wide, sizeof mb) != 10) FAIL("mbstowcs, wcstombs");
  if (mbtowc(&c, text + 3, 3) != 3 || c != 0x20ac || wctomb(mb, 0xe9) != 2) FAIL("mbtowc, wctomb");
  return "ok";
}

static const char *check_files(const char *dir) {
  char a[512], b[512];
  snprintf(a, sizeof a, "%s/libcfixture", dir);
  snprintf(b, sizeof b, "%s/libcfixture/file", dir);
  unlink(b);
  rmdir(a);
  int at = open(dir, O_RDONLY | O_DIRECTORY);
  if (at < 0) FAIL("open(%s): errno %d", dir, errno);
  if (mkdirat(at, "libcfixture", 0700)) FAIL("mkdirat: errno %d", errno);
  int fd = openat(at, "libcfixture/file", O_RDWR | O_CREAT, 0600);
  if (fd < 0) FAIL("openat: errno %d", errno);
  // Writes that msync(MS_SYNC) must keep: Linux's 4 is macOS's MS_KILLPAGES.
  size_t page = (size_t)sysconf(_SC_PAGESIZE);
  if (ftruncate(fd, (off_t)page)) FAIL("ftruncate: errno %d", errno);
  char *m = mmap(NULL, page, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
  if (m == MAP_FAILED) FAIL("mmap: errno %d", errno);
  memset(m, 'x', page);
  if (msync(m, page, MS_SYNC)) FAIL("msync(MS_SYNC): errno %d", errno);
  if (m[0] != 'x' || m[page - 1] != 'x') FAIL("msync(MS_SYNC) lost the mapping's writes");
  char back = 0;
  if (pread(fd, &back, 1, (off_t)page - 1) != 1 || back != 'x') FAIL("msync(MS_SYNC) did not reach the file");
  errno = 0;
  if (msync(m, page, MS_SYNC | MS_ASYNC) != -1 || errno != EINVAL) FAIL("msync(MS_SYNC|MS_ASYNC): errno %d", errno);
  munmap(m, page);
  // utimensat's UTIME_OMIT and UTIME_NOW have other values on macOS, as AT_FDCWD has.
  struct timespec set[2] = {{1000, 0}, {2000, 0}}, omit[2] = {{0, UTIME_OMIT}, {3000, 0}};
  struct stat s;
  if (utimensat(AT_FDCWD, b, set, 0) || utimensat(at, "libcfixture/file", omit, 0)) FAIL("utimensat: errno %d", errno);
  if (stat(b, &s) || s.st_mtim.tv_sec != 3000) FAIL("utimensat set mtime to %ld", (long)s.st_mtim.tv_sec);
  struct timespec now[2] = {{0, UTIME_OMIT}, {0, UTIME_NOW}};
  if (futimens(fd, now) || fstat(fd, &s) || s.st_mtim.tv_sec < 1600000000) FAIL("futimens(UTIME_NOW) set mtime to %ld", (long)s.st_mtim.tv_sec);
  close(fd);
  if (faccessat(at, "libcfixture/file", R_OK, 0)) FAIL("faccessat: errno %d", errno);
  // AT_FDCWD is -100 here and -2 on macOS: a relative path is where that shows.
  errno = 0;
  if (faccessat(AT_FDCWD, "no-such-file-here", F_OK, 0) != -1 || errno != ENOENT) FAIL("faccessat(AT_FDCWD): errno %d", errno);
  errno = 0;
  if (unlinkat(AT_FDCWD, "no-such-file-here", 0) != -1 || errno != ENOENT) FAIL("unlinkat(AT_FDCWD): errno %d", errno);
  errno = 0;
  if (unlinkat(at, "libcfixture", AT_REMOVEDIR) != -1 || (errno != ENOTEMPTY && errno != EEXIST)) FAIL("unlinkat of a full folder: errno %d", errno);
  if (unlinkat(at, "libcfixture/file", 0)) FAIL("unlinkat(file): errno %d", errno);
  if (unlinkat(at, "libcfixture", AT_REMOVEDIR)) FAIL("unlinkat(AT_REMOVEDIR): errno %d", errno);
  if (!access(a, F_OK)) FAIL("unlinkat(AT_REMOVEDIR) left the folder");
  close(at);
  return "ok";
}

// Another thread's record past the room being set aside, which must still be there after: fallocate never shortens a file.
static struct { int fd; atomic_int go, done; } room_race;
static void *room_writer(void *rounds) {
  for (int i = 1; i <= (int)(intptr_t)rounds; i++) {
    while (atomic_load(&room_race.go) < i) sched_yield();
    for (volatile int k = i * 37 % 4000; k > 0; k--) {}
    pwrite(room_race.fd, "room", 4, 1 << 20);
    atomic_store(&room_race.done, i);
  }
  return NULL;
}

// Room set aside for a file that is mapped and written to after (Realm, issue 1179): posix_fallocate, whose error is its
// answer, and fallocate.
static const char *check_room(const char *dir) {
  char f[512], b[8];
  struct stat s;
  snprintf(f, sizeof f, "%s/libcfixture.room", dir);
  int fd = open(f, O_RDWR | O_CREAT | O_TRUNC, 0600);
  if (fd < 0) FAIL("open(%s): errno %d", f, errno);
  unlink(f);
  if (write(fd, "apksim", 6) != 6) FAIL("write: errno %d", errno);
  errno = 77;
  int r = posix_fallocate(fd, 0, 1 << 20);
  if (r || errno != 77) FAIL("posix_fallocate(0, 1 MB): %d, errno %d", r, errno);
  if (fstat(fd, &s) || s.st_size != 1 << 20 || s.st_blocks * 512 < 1 << 20) FAIL("then the file has %ld bytes and %ld blocks", (long)s.st_size, (long)s.st_blocks);
  memset(b, 9, sizeof b);
  if (pread(fd, b, 8, 0) != 8 || memcmp(b, "apksim\0\0", 8) || pread(fd, b, 1, (1 << 20) - 1) != 1 || b[0]) FAIL("what was in the file is not, or what is new is not 0");
  if ((r = posix_fallocate64(fd, 4096, 4096)) || fstat(fd, &s) || s.st_size != 1 << 20) FAIL("posix_fallocate64 inside the file: %d, %ld bytes", r, (long)s.st_size);
  if ((r = posix_fallocate(fd, 1 << 20, 100)) || fstat(fd, &s) || s.st_size != (1 << 20) + 100) FAIL("posix_fallocate past the end: %d, %ld bytes", r, (long)s.st_size);
  if (fallocate(fd, FALLOC_FL_KEEP_SIZE, 0, 2 << 20) || fstat(fd, &s) || s.st_size != (1 << 20) + 100) FAIL("fallocate(KEEP_SIZE): errno %d, %ld bytes", errno, (long)s.st_size);
  if (fallocate64(fd, 0, 0, 2 << 20) || fstat(fd, &s) || s.st_size != 2 << 20) FAIL("fallocate64: errno %d, %ld bytes", errno, (long)s.st_size);
  if (syscall(SYS_fallocate, fd, 0, (off_t)0, (off_t)(2 << 20) + 1) || fstat(fd, &s) || s.st_size != (2 << 20) + 1) FAIL("SYS_fallocate: errno %d, %ld bytes", errno, (long)s.st_size);
  int p[2], ro = open("/dev/null", O_RDONLY);
  if (ro < 0 || pipe(p)) FAIL("open or pipe: errno %d", errno);
  if ((r = posix_fallocate(fd, 0, 0)) != EINVAL || (r = posix_fallocate(fd, -1, 5)) != EINVAL) FAIL("posix_fallocate of nothing: %d", r);
  if ((r = posix_fallocate(-1, 0, 5)) != EBADF || (r = posix_fallocate(ro, 0, 5)) != EBADF) FAIL("posix_fallocate of a file that is not open, or to read: %d", r);
  if ((r = posix_fallocate(p[1], 0, 5)) != ESPIPE) FAIL("posix_fallocate of a pipe: %d", r);
  errno = 0;
  if (fallocate(fd, 0, 0, INT64_MAX) != -1 || (errno != EFBIG && errno != ENOSPC)) FAIL("fallocate of too much: errno %d", errno);
  if (fstat(fd, &s) || s.st_size != (2 << 20) + 1) FAIL("a call that failed left %ld bytes", (long)s.st_size);
  close(fd), close(ro), close(p[0]), close(p[1]);
  enum { ROUNDS = 1000 };
  pthread_t t;
  int lost = 0, failed = 0;
  atomic_store(&room_race.go, 0), atomic_store(&room_race.done, 0);
  if ((room_race.fd = open(f, O_RDWR | O_CREAT | O_TRUNC, 0600)) < 0) FAIL("open(%s): errno %d", f, errno);
  unlink(f);
  if (pthread_create(&t, NULL, room_writer, (void *)(intptr_t)ROUNDS)) FAIL("pthread_create");
  for (int i = 1; i <= ROUNDS; i++) {
    failed += ftruncate(room_race.fd, 0) != 0;
    atomic_store(&room_race.go, i);
    failed += posix_fallocate(room_race.fd, 0, 1 << 20) != 0;
    while (atomic_load(&room_race.done) < i) sched_yield();
    lost += pread(room_race.fd, b, 4, 1 << 20) != 4 || memcmp(b, "room", 4);
  }
  pthread_join(t, NULL);
  close(room_race.fd);
  if (lost || failed) FAIL("posix_fallocate cut off what another thread wrote past it %d times of %d, and %d calls failed", lost, ROUNDS, failed);
  // The room for a file opened to append to is where it was asked for too.
  if ((fd = open(f, O_RDWR | O_CREAT | O_TRUNC | O_APPEND, 0600)) < 0) FAIL("open(%s): errno %d", f, errno);
  unlink(f);
  if (write(fd, "apksim", 6) != 6 || (r = posix_fallocate(fd, 0, 4096)) || fstat(fd, &s) || s.st_size != 4096) FAIL("posix_fallocate of a file to append to: %d, %ld bytes", r, (long)s.st_size);
  close(fd);
  return "ok";
}

static void on_signal(int sig) { (void)sig; }
static const char *check_signals(void) {
  if (kill(getpid(), 0)) FAIL("kill(self, 0): errno %d", errno);
  struct sigaction sa = {.sa_handler = on_signal}, old;
  if (sigaction(SIGUSR1, &sa, &old)) FAIL("sigaction: errno %d", errno);
  // SIGUSR1 is 10 here, which macOS calls SIGBUS.
  if (raise(SIGUSR1) || kill(getpid(), SIGUSR1) || pthread_kill(pthread_self(), SIGUSR1)) FAIL("raising SIGUSR1 failed: errno %d", errno);
  sigaction(SIGUSR1, &old, NULL);
  if (raise(SIGCHLD)) FAIL("raise(SIGCHLD) failed");  // 17, macOS's SIGSTOP; ignored by default
  if (tgkill(getpid(), gettid(), 0)) FAIL("tgkill(0): errno %d", errno);
  errno = 0;
  if (tgkill(getpid(), gettid(), 99) != -1 || errno != EINVAL) FAIL("tgkill(99): errno %d", errno);
  if (pthread_kill(pthread_self(), 99) != EINVAL) FAIL("pthread_kill(99) was not EINVAL");
  // The real-time signals: bionic keeps the first for itself (seven in Android 5, ten in Android 16), glibc two.
  int first = SIGRTMIN, last = SIGRTMAX;
  if (first < 32 + 7 || first > 48 || last != 64) FAIL("SIGRTMIN is %d, SIGRTMAX %d", first, last);
  sigset_t set;
  sigemptyset(&set);
  if (sigaddset(&set, first) || sigaddset(&set, last) || !sigismember(&set, first) || !sigismember(&set, last) || sigismember(&set, first + 1)) FAIL("sigaddset(SIGRTMIN, SIGRTMAX)");
  if (sigaction(first, &sa, &old) || old.sa_handler != SIG_DFL) FAIL("sigaction(SIGRTMIN): errno %d", errno);
  int r = pthread_kill(pthread_self(), first);
  if (r || raise(first) || tgkill(getpid(), gettid(), first)) FAIL("sending SIGRTMIN with a handler set: %d, errno %d", r, errno);
  sigaction(first, &old, NULL);
  return "ok";
}

static int call_vswprintf(wchar_t *out, size_t n, const wchar_t *f, ...) {
  va_list v;
  va_start(v, f);
  int r = vswprintf(out, n, f, v);
  va_end(v);
  return r;
}
static int call_vdprintf(int fd, const char *f, ...) {
  va_list v;
  va_start(v, f);
  int r = vdprintf(fd, f, v);
  va_end(v);
  return r;
}

#pragma clang diagnostic ignored "-Wformat-truncation"
// bionic's "%1$d": arguments by position, each read once by the type its conversions give it, then used in any order.
#pragma clang diagnostic push
#pragma clang diagnostic ignored "-Wformat"
static const char *check_positional(void) {
  char s[256];
  if (snprintf(s, sizeof s, "%2$s %1$s", "world", "hello") != 11 || strcmp(s, "hello world")) FAIL("positional strings gave \"%s\"", s);
  snprintf(s, sizeof s, "%1$d %1$d %1$#x %%", 7);
  if (strcmp(s, "7 7 0x7 %")) FAIL("a repeated position gave \"%s\"", s);
  snprintf(s, sizeof s, "%1$*2$d|%4$-*3$s|%5$.*6$f|%1$*7$d|", 42, 6, 5, "ab", 3.14159, 2, -4);
  if (strcmp(s, "    42|ab   |3.14|42  |")) FAIL("positional widths gave \"%s\"", s);
  snprintf(s, sizeof s, "%2$-5d|%1$05d|%3$+.3d|", 3, 4, 5);
  if (strcmp(s, "4    |00003|+005|")) FAIL("flags after a position gave \"%s\"", s);
  snprintf(s, sizeof s, "%1$d %3$d", 1, 2, 3);
  if (strcmp(s, "1 3")) FAIL("a position nothing names gave \"%s\"", s);
  // Past the registers, both kinds, last first.
  snprintf(s, sizeof s,
           "%20$.1f %19$d %18$.1f %17$d %16$.1f %15$d %14$.1f %13$d %12$.1f %11$d %10$.1f %9$d %8$.1f %7$d %6$.1f %5$d %4$.1f %3$d %2$.1f %1$d",
           1, 1.5, 2, 2.5, 3, 3.5, 4, 4.5, 5, 5.5, 6, 6.5, 7, 7.5, 8, 8.5, 9, 9.5, 10, 10.5);
  if (strcmp(s, "10.5 10 9.5 9 8.5 8 7.5 7 6.5 6 5.5 5 4.5 4 3.5 3 2.5 2 1.5 1")) FAIL("positions past the registers gave \"%s\"", s);
#ifdef __aarch64__  // on x86_64 the Linux host's long double is the x87's, not Android's quad: %Lf reads it wrong there
  snprintf(s, sizeof s, "%3$d %2$.3Lf %1$.2Lf %2$.1Lf", (long double)1.5, (long double)2.25, 5);
  if (strcmp(s, "5 2.250 1.50 2.2")) FAIL("positional long doubles gave \"%s\"", s);
  // Nine long doubles are one more than the registers hold.
  snprintf(s, sizeof s, "%10$d %9$.0Lf %8$.0Lf%7$.0Lf%6$.0Lf%5$.0Lf%4$.0Lf%3$.0Lf%2$.0Lf%1$.0Lf", (long double)1, (long double)2,
           (long double)3, (long double)4, (long double)5,
           (long double)6, (long double)7, (long double)8, (long double)9, 10);
  if (strcmp(s, "10 9 87654321")) FAIL("long doubles past the registers gave \"%s\"", s);
#endif
  snprintf(s, sizeof s, "%2$lld %1$c %3$p %4$zu", 'x', 1234567890123LL, (void *)0x10, sizeof(int));
  if (strcmp(s, "1234567890123 x 0x10 4")) FAIL("positional sizes gave \"%s\"", s);
  // Without positions the host is given the conversion as written; one too long for that is rebuilt.
  snprintf(s, sizeof s, "%000000000000000000000000000000000000000000000000000000005d|", 3);
  if (strcmp(s, "00003|")) FAIL("a long conversion gave \"%s\"", s);
  // A '*' that takes no argument: a number after it wins, or a second one does. apksim's printf only (a Mac's, known by
  // bionic's words for an error): on Linux these are glibc's to answer.
  if (!strcmp(strerror(EAGAIN), "Try again")) {
    int (*volatile plain)(char *, size_t, const char *, ...) = snprintf;  // the compiler refuses these formats
    plain(s, sizeof s, "%*5d|%d", 10, 42);
    if (strcmp(s, "   10|42")) FAIL("a number after '*' gave \"%s\"", s);
    plain(s, sizeof s, "%**d|%d", 4, 7, 42);
    if (strcmp(s, "   7|42")) FAIL("two '*' gave \"%s\"", s);
    plain(s, sizeof s, "%*3.1f|%d", 2.5, 42);
    if (strcmp(s, "2.5|42")) FAIL("a number after '*' before %%f gave \"%s\"", s);
  }
  wchar_t w[64];
  if (swprintf(w, 64, L"%2$ls %1$d %3$.2f %1$*4$d|", 5, L"w", 1.5, 3) != 13 || wcscmp(w, L"w 5 1.50   5|")) FAIL("positional swprintf");
  char *heap = NULL;
  if (asprintf(&heap, "%2$s=%1$d", 3, "n") != 3 || !heap || strcmp(heap, "n=3")) FAIL("positional asprintf");
  free(heap);
  errno = EAGAIN;
  snprintf(s, sizeof s, "%2$d %m %1$d", 1, 2);
  char wanted[128];
  snprintf(wanted, sizeof wanted, "2 %s 1", strerror(EAGAIN));  // bionic's words on a Mac, glibc's on Linux
  if (strcmp(s, wanted)) FAIL("%%m among positions gave \"%s\"", s);
  return "ok";
}
#pragma clang diagnostic pop

// Fields longer than any buffer a formatter might use, up to and past what an int counts: bionic writes every byte and
// returns the length, or -1 with ENOMEM. Zeros and padding past INT_MAX cost nothing into a small buffer.
static const char *check_long_fields(void) {
  if (strcmp(strerror(EAGAIN), "Try again")) return "ok";  // apksim's printf only: on Linux these are glibc's to answer
  static char s[20000];
  int (*volatile p)(char *, size_t, const char *, ...) = snprintf;  // the compiler refuses some of these formats
#define LONG(format, value, length, start, end)                                                                  \
  do {                                                                                                           \
    memset(s, '?', sizeof s);                                                                                    \
    int n_ = p(s, sizeof s, format, value);                                                                      \
    if (n_ != (length) || (int)strlen(s) != n_ || strncmp(s, start, strlen(start)) || strcmp(s + n_ - strlen(end), end)) \
      FAIL("printf(\"%s\") returned %d, wrote %zu: \"%.40s\"", format, n_, strlen(s), s);                         \
  } while (0)
  LONG("%.600f", 1.0, 602, "1.000", "000");
  LONG("%0700d", 5, 700, "000", "005");
  LONG("%-700d|", -5, 701, "-5  ", "  |");
  LONG("%+.600d", 5, 601, "+000", "005");
  LONG("%#.600x", 255, 602, "0x000", "0ff");
  LONG("%#0700x", 255, 700, "0x000", "0ff");
  LONG("%.600e", 1.5, 606, "1.5000", "000e+00");
  LONG("%#.600g", 2.0, 601, "2.000", "000");
  LONG("%.600g", 0.5, 3, "0.5", "0.5");
  LONG("%1000.2f", -1e300, 1000, "   ", ".00");
  LONG("%0600f", -__builtin_inf(), 600, "   ", " -inf");
  LONG("%600s", "x", 600, "   ", "  x");
  LONG("%.1100f", 0x1p-1074, 1102, "0.000", "625" "00000000000000000000000000");
  errno = 0;
  if (p(NULL, 0, "%.600f", 1e300) != 902) FAIL("%%.600f of 1e300");
#define MOST(format, value)                                                                        \
  do {                                                                                             \
    memset(s, '?', 32);                                                                            \
    int n_ = p(s, 16, format, value);                                                              \
    if (n_ != INT_MAX || strlen(s) != 15 || s[16] != '?') FAIL("printf(\"%s\") returned %d", format, n_); \
  } while (0)
#define TOO_MUCH(format, value)                                                        \
  do {                                                                                 \
    errno = 0;                                                                         \
    int n_ = p(s, 16, format, value);                                                  \
    if (n_ != -1 || errno != ENOMEM) FAIL("printf(\"%s\") returned %d, errno %d", format, n_, errno); \
  } while (0)
  MOST("%.2147483647d", 7);
  MOST("%2147483647d", 7);
  MOST("%-2147483647s", "x");
  MOST("%.2147483645f", 0.5);
  MOST("%#.2147483646g", 1.5);
  TOO_MUCH("%.2147483647f", 1.0);
  TOO_MUCH("%.2147483647e", 1.0);
  TOO_MUCH("%.2147483647a", 1.0);
  TOO_MUCH("%#.2147483647g", 1.5);
  TOO_MUCH("%2147483647d!", 7);
  TOO_MUCH("!%2147483647s", "x");
  TOO_MUCH("%99999999999d", 7);
  TOO_MUCH("%.99999999999f", 1.0);
  if (p(s, 16, "%.2147483647g|%.2147483647s", 1.5, "ab") != 6 || strcmp(s, "1.5|ab")) FAIL("INT_MAX with nothing to add gave \"%s\"", s);
  wchar_t w[16];
  if (swprintf(w, 16, L"%.2147483647d", 7) != -1 || swprintf(w, 16, L"%2147483647d", 7) != -1) FAIL("wide printf of INT_MAX characters was not -1");
  errno = 0;
  if (swprintf(w, 16, L"%.2147483647f", 1.0) != -1 || errno != ENOMEM) FAIL("wide printf past INT_MAX: errno %d", errno);
#ifdef __aarch64__  // Android's quad long double
  LONG("%.600Lf", 1.0L, 602, "1.000", "000");
  LONG("%0700Lf", -1.5L, 700, "-000", "1.500000");
  LONG("%.17100Lf", __LDBL_DENORM_MIN__, 17102, "0.000", "000");
  if (s[2 + 16493] != '5') FAIL("the last decimal of the least long double is %c", s[2 + 16493]);
  MOST("%.2147483645Lf", 0.5L);
  TOO_MUCH("%#.2147483647Lg", 1.0L);
  TOO_MUCH("%.2147483647Lf", 1.5L);
  if (p(s, 16, "%.2147483647Lg", 1.5L) != 3 || strcmp(s, "1.5")) FAIL("%%.2147483647Lg gave \"%s\"", s);
#endif
  return "ok";
}

static const char *check_variadics(const char *dir) {
  wchar_t w[64];
  // More arguments than registers, integers and doubles mixed.
  int n = swprintf(w, 64, L"%d %s %ls %.2f %c %d %d %d %.1f", 7, "narrow", L"wide_", 1.5, 'z', 2, 3, 4, 9.25);
  if (n != 31 || wcscmp(w, L"7 narrow wide_ 1.50 z 2 3 4 9.2")) FAIL("swprintf gave %d characters", n);
  if (call_vswprintf(w, 64, L"%5d|%-4ls|%06.2f", 42, L"w", 3.14159) != 17 || wcscmp(w, L"   42|w   |003.14")) FAIL("vswprintf");
  if (swprintf(w, 4, L"%d", 12345) != -1) FAIL("swprintf into a short buffer was not -1");
  char s[700];
  char raw[4] = {'a', 'b', 'c', 'd'};  // no NUL: the precision bounds the read
  if (snprintf(s, sizeof s, "%.*s|%-6.3s|", 4, raw, raw) != 12 || strcmp(s, "abcd|abc   |")) FAIL("snprintf(%%.*s) gave \"%s\"", s);
  char *heap = NULL;
  if (asprintf(&heap, "%s-%d-%.3f", "asprintf", 5, 0.125) != 16 || !heap || strcmp(heap, "asprintf-5-0.125")) FAIL("asprintf gave \"%.60s\"", heap ? heap : "(null)");
  free(heap);
  int p[2];
  if (pipe(p)) FAIL("pipe failed");
  if (dprintf(p[1], "%s %d;", "dprintf", 11) != 11) FAIL("dprintf");
  if (call_vdprintf(p[1], "%s %.1f", "vdprintf", 2.5) != 12) FAIL("vdprintf");
  memset(s, 0, sizeof s);
  if (read(p[0], s, sizeof s) != 23 || strcmp(s, "dprintf 11;vdprintf 2.5")) FAIL("dprintf wrote \"%s\"", s);
  close(p[0]);
  close(p[1]);
  int a = 0, b = 0;
  wchar_t word[16];
  if (swscanf(L"12 euro 0x1f", L"%d %15ls %x", &a, word, &b) != 3 || a != 12 || b != 31 || wcscmp(word, L"euro")) FAIL("swscanf read %d and %d", a, b);
  char path[512];
  snprintf(path, sizeof path, "%s/libcfixture.txt", dir);
  FILE *f = fopen(path, "w+e");
  if (!f) FAIL("fopen: errno %d", errno);
  // Longer than any fixed buffer a formatter might use.
  static char big[9001];
  memset(big, 'b', 9000);
  if (fprintf(f, "%s", big) != 9000 || fflush(f) || ftell(f) != 9000) FAIL("fprintf of 9000 characters wrote %ld", ftell(f));
  fclose(f);
  f = fopen(path, "we");
  if (!f || fwprintf(f, L"%ls %d", L"w", 77) != 4) FAIL("fwprintf");
  fclose(f);
  memset(s, 0, sizeof s);
  f = fopen(path, "re");
  if (!f || !fgets(s, sizeof s, f) || strcmp(s, "w 77")) FAIL("fwprintf wrote \"%s\"", s);
  fclose(f);
  gzFile z = gzopen(path, "wb");
  if (!z || gzprintf(z, "%s:%d:%.1f", "gz", 3, 4.5) != 8) FAIL("gzprintf");
  gzclose(z);
  memset(s, 0, sizeof s);
  z = gzopen(path, "rb");
  if (!z || gzread(z, s, 64) != 8 || strcmp(s, "gz:3:4.5")) FAIL("gzprintf wrote \"%s\"", s);
  gzclose(z);
  unlink(path);
  errno = 0;
  if (execl("/no/such/program", "program", "one", "two", (char *)NULL) != -1 || errno != ENOENT) FAIL("execl: errno %d", errno);
  const char *fields = check_long_fields();
  if (strcmp(fields, "ok")) return fields;
  return check_positional();
}

// A Java method of 100 ints, called by JNI's variadic function: some Kotlin constructors take more.
static const char *check_long_call(JNIEnv *env, jobject fixture) {
  char signature[] = "(IIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIIII)Z";
  jclass c = (*env)->GetObjectClass(env, fixture);
  jmethodID many = (*env)->GetStaticMethodID(env, c, "many", signature);
  if (!many) FAIL("no many()");
#define TEN(n) n, n + 1, n + 2, n + 3, n + 4, n + 5, n + 6, n + 7, n + 8, n + 9
  if (!(*env)->CallStaticBooleanMethod(env, c, many, TEN(0), TEN(10), TEN(20), TEN(30), TEN(40), TEN(50), TEN(60), TEN(70), TEN(80), TEN(90))) {
    FAIL("a method of 100 arguments got others");
  }
  return "ok";
}

// The scanf family stores through as many pointers as the format has. A UUID parser's has 17: apksim passed 12 on, and
// the rest was stored through whatever was on the stack.
#define UUID "00112233-4455-6677-8899-aabbccddeeff"
#define UUID_FORMAT(x, n) x x x x "-" x x "-" x x "-" x x "-" x x x x x x n
#define UUID_POINTERS(u, n) &u[0], &u[1], &u[2], &u[3], &u[4], &u[5], &u[6], &u[7], &u[8], &u[9], &u[10], &u[11], &u[12], &u[13], &u[14], &u[15], &n
static int call_vsscanf(const char *s, const char *f, ...) {
  va_list v;
  va_start(v, f);
  int r = vsscanf(s, f, v);
  va_end(v);
  return r;
}
static int call_vfscanf(FILE *in, const char *f, ...) {
  va_list v;
  va_start(v, f);
  int r = vfscanf(in, f, v);
  va_end(v);
  return r;
}
static int call_vswscanf(const wchar_t *s, const wchar_t *f, ...) {
  va_list v;
  va_start(v, f);
  int r = vswscanf(s, f, v);
  va_end(v);
  return r;
}
static int call_vfwscanf(FILE *in, const wchar_t *f, ...) {
  va_list v;
  va_start(v, f);
  int r = vfwscanf(in, f, v);
  va_end(v);
  return r;
}
static const char *check_scans(const char *dir) {
  char path[512];
  snprintf(path, sizeof path, "%s/libcfixture-uuid.txt", dir);
  FILE *f = fopen(path, "w+e");
  if (!f) FAIL("fopen: errno %d", errno);
  if (fputs(UUID, f) < 0) FAIL("fputs: errno %d", errno);
  static const char *const names[] = {"sscanf", "vsscanf", "fscanf", "vfscanf", "swscanf", "vswscanf", "fwscanf", "vfwscanf"};
  for (int i = 0; i < 8; i++) {
    unsigned char u[17];
    memset(u, 0xee, sizeof u);
    int n = -1, r = -1;
    if (i == 6 && !(f = freopen(path, "re", f))) FAIL("freopen: errno %d", errno);  // a stream is of bytes or of wide characters
    rewind(f);
    static const char format[] = UUID_FORMAT("%2hhx", "%n");
    static const wchar_t wide[] = UUID_FORMAT(L"%2hhx", L"%n");
    switch (i) {
      case 0: r = sscanf(UUID, format, UUID_POINTERS(u, n)); break;
      case 1: r = call_vsscanf(UUID, format, UUID_POINTERS(u, n)); break;
      case 2: r = fscanf(f, format, UUID_POINTERS(u, n)); break;
      case 3: r = call_vfscanf(f, format, UUID_POINTERS(u, n)); break;
      case 4: r = swscanf(L"" UUID, wide, UUID_POINTERS(u, n)); break;
      case 5: r = call_vswscanf(L"" UUID, wide, UUID_POINTERS(u, n)); break;
      case 6: r = fwscanf(f, wide, UUID_POINTERS(u, n)); break;
      case 7: r = call_vfwscanf(f, wide, UUID_POINTERS(u, n)); break;
    }
    if (r != 16 || n != 36) FAIL("%s of a UUID gave %d and %d characters", names[i], r, n);
    for (int k = 0; k < 16; k++) if (u[k] != k * 0x11) FAIL("%s of a UUID: byte %d is %02x", names[i], k, u[k]);
    if (u[16] != 0xee) FAIL("%s of a UUID wrote past it", names[i]);
  }
  fclose(f);
  unlink(path);
  // What takes a pointer and what takes none: %*, %%, and sets with a ] or a %d of their own. The last one's is on the
  // stack, so one too many or too few before it is another's.
  int a = 0, b = 0, c = 0, d = 0, e = 0, last = 0, end = 0;
  char set[8] = "", not[8] = "", s[8] = "";
  int r = sscanf("1 2 3% ]%d zy] 4 5 word 6 7", "%d %*d %d%% %[]%d] %[^]]] %*[0-9] %d %*s %d %d%n%s", &a, &b, set, not, &c, &d, &e, &end, s);
  if (r != 7 || a != 1 || b != 3 || strcmp(set, "]%d") || strcmp(not, "zy") || c != 5 || d != 6 || e != 7 || end != 27 || s[0]) FAIL("sscanf with %%*, %%%% and sets gave %d: %d %d \"%s\" \"%s\" %d %d %d, %d characters", r, a, b, set, not, c, d, e, end);
  // More than any list written out: 40 numbers and the count.
  int many[41];
  memset(many, 0, sizeof many);
#undef TEN
#define TEN "%d%d%d%d%d%d%d%d%d%d"
#define AT(i) &many[i], &many[i + 1], &many[i + 2], &many[i + 3], &many[i + 4], &many[i + 5], &many[i + 6], &many[i + 7], &many[i + 8], &many[i + 9]
  r = sscanf(" 1 2 3 4 5 6 7 8 9 10 1 2 3 4 5 6 7 8 9 10 1 2 3 4 5 6 7 8 9 10 1 2 3 4 5 6 7 8 9 10", TEN TEN TEN TEN "%n", AT(0), AT(10), AT(20), AT(30), &last);
  if (r != 40 || last != 84) FAIL("sscanf of 40 numbers gave %d, %d characters", r, last);
  for (int i = 0; i < 41; i++) if (many[i] != (i < 40 ? i % 10 + 1 : 0)) FAIL("sscanf of 40 numbers: number %d is %d", i, many[i]);
  // Fewer than the format has: only those are stored.
  a = b = -1;
  if (sscanf("8 x", "%d %d", &a, &b) != 1 || a != 8 || b != -1 || sscanf("", "%d", &a) != EOF) FAIL("sscanf of a short text gave %d and %d", a, b);
  return "ok";
}

// Characters past ASCII through %ls and %lc: Android's locale is always UTF-8.
static const char *check_wide_text(void) {
  wchar_t w[16], word[16];
  char s[700];
  if (swprintf(w, 16, L"%4ls|%s", L"\u20ac", "\xc3\xa9") != 6 || wcscmp(w, L"   \u20ac|\u00e9")) FAIL("swprintf(%%ls, %%s)");
  if (snprintf(s, sizeof s, "%ls|%6.2ls|%lc", L"\u00e9\u20ac", L"abcd", (wint_t)0x20ac) != 5 + 1 + 6 + 1 + 3 ||
      strcmp(s, "\xc3\xa9\xe2\x82\xac|    ab|\xe2\x82\xac")) FAIL("snprintf(%%ls, %%lc) gave \"%s\"", s);
  static wchar_t lots[601];
  wmemset(lots, 'q', 600);
  if (snprintf(s, sizeof s, "%ls", lots) != 600 || strlen(s) != 600) FAIL("snprintf of 600 wide characters gave %zu", strlen(s));
  if (swscanf(L"\u20acuro", L"%15ls", word) != 1 || wcscmp(word, L"\u20acuro")) FAIL("swscanf(%%ls)");
  return "ok";
}

static const char *check_dlopen(const char *dir) {
  dlerror();
  void *self = dlopen(NULL, RTLD_NOW);
  if (!self || !dlsym(self, "getpid")) FAIL("dlopen(NULL) does not give the process's libraries");
  void *libc = dlopen("libc.so", RTLD_NOW);
  if (!libc || dlsym(libc, "getpid") != dlsym(RTLD_DEFAULT, "getpid")) FAIL("dlopen(libc.so)");
  // A system library's handle finds the library's own function, not one of that name an app's library defines: this one
  // defines getpagesize (loaderfixture.c, interposing it).
  Dl_info info;
  void *pagesize = dlsym(libc, "getpagesize");
  if (pagesize && dladdr(pagesize, &info) && info.dli_fname && strstr(info.dli_fname, "loaderfixture")) FAIL("dlsym(libc.so, getpagesize) is this library's own");
  static const char *system_libs[] = {"libm.so", "libdl.so", "liblog.so", "libandroid.so", "libz.so", "libEGL.so", "libGLESv2.so", "libnativewindow.so"};
  for (size_t i = 0; i < sizeof system_libs / sizeof system_libs[0]; i++)
    if (!dlopen(system_libs[i], RTLD_NOW)) FAIL("dlopen(%s): %s", system_libs[i], dlerror());
  if (!dlsym(dlopen("libnativewindow.so", RTLD_NOW), "AHardwareBuffer_allocate")) FAIL("dlsym(libnativewindow.so, AHardwareBuffer_allocate): %s", dlerror());
  // The APK's own libraries, by name and through a folder that holds no such file.
  if (!dlopen("libloaderfixture.so", RTLD_NOW | RTLD_NOLOAD)) FAIL("dlopen(libloaderfixture.so, RTLD_NOLOAD): %s", dlerror());
  if (dlerror()) FAIL("dlerror after a dlopen that worked");
  static const char *absent[] = {"libdoesnotexist.so", "libOpenCL.so", "/vendor/lib64/libOpenCL.so", "/no/such/folder/libnope.so"};
  for (size_t i = 0; i < sizeof absent / sizeof absent[0]; i++) {
    if (dlopen(absent[i], RTLD_NOW)) {
      if (i == 0 || i == 3) FAIL("dlopen(%s) gave a handle", absent[i]);
      continue;  // a device may have OpenCL
    }
    const char *e = dlerror();
    if (!e || !strstr(e, strrchr(absent[i], '/') ? strrchr(absent[i], '/') + 1 : absent[i])) FAIL("dlerror after dlopen(%s): %s", absent[i], e ? e : "NULL");
    if (dlerror()) FAIL("dlerror did not clear the error");
  }
  if (dlopen("libdoesnotexist.so", RTLD_NOW | RTLD_NOLOAD)) FAIL("dlopen(RTLD_NOLOAD) of no library gave a handle");
  if (dlsym(RTLD_DEFAULT, "no_such_symbol_here")) FAIL("dlsym found a symbol nobody has");
  dlerror();
  // Functions of macOS, glibc and the JVM that Android has not.
  static const char *hosts[] = {"mach_absolute_time", "NSLog", "gnu_get_libc_version", "JNI_CreateJavaVM"};
  for (size_t i = 0; i < sizeof hosts / sizeof hosts[0]; i++) {
    if (dlsym(RTLD_DEFAULT, hosts[i])) FAIL("dlsym found %s", hosts[i]);
    const char *why = dlerror();
    if (!why || !strstr(why, hosts[i])) FAIL("dlerror after dlsym(%s): %s", hosts[i], why ? why : "NULL");
  }
  if (dlsym(RTLD_DEFAULT, "no_such_symbol_here")) FAIL("dlsym found a symbol nobody has");
  const char *e = dlerror();
  if (!e || !strstr(e, "no_such_symbol_here")) FAIL("dlerror after dlsym: %s", e ? e : "NULL");
  (void)dir;
  return "ok";
}

// android_dlopen_ext as bionic's (superpack opens its archives with it, a loader of compressed libraries gives it a
// descriptor), and the linker's entrances with a caller's address that crash reporters look up in libdl.so. DIR/ext has
// libonloadext.so, whose onload_ext is 13, in a file of its own and 4096 bytes into another.
static int ext_value(void *library) {
  int (*f)(void) = library ? (int (*)(void))dlsym(library, "onload_ext") : NULL;
  return f ? f() : -1;
}
static int count_library(struct dl_phdr_info *info, size_t size, void *n) { return ++*(int *)n, 0; }
static const char *check_dlopen_ext(const char *dir) {
  char path[600], holder[600];
  snprintf(path, sizeof path, "%s/ext/libext.so", dir);
  snprintf(holder, sizeof holder, "%s/ext/holder", dir);
  dlerror();
  void *self = android_dlopen_ext("libloaderfixture.so", RTLD_NOW, NULL);
  if (!self || self != dlopen("libloaderfixture.so", RTLD_NOW)) FAIL("without info it is not dlopen: %s", dlerror());
  android_dlextinfo info = {.flags = 0};
  if (android_dlopen_ext("libloaderfixture.so", RTLD_NOW, &info) != self) FAIL("with no flags it is not dlopen: %s", dlerror());
  if (android_dlopen_ext("libdoesnotexist.so", RTLD_NOW, NULL)) FAIL("a library that is not there gave a handle");
  const char *why = dlerror();
  if (!why || !strstr(why, "libdoesnotexist.so")) FAIL("dlerror for a library that is not there: %s", why ? why : "NULL");

  info = (android_dlextinfo){.flags = ANDROID_DLEXT_USE_LIBRARY_FD, .library_fd = open(path, O_RDONLY | O_CLOEXEC)};
  void *by_fd = android_dlopen_ext("libextdescriptor.so", RTLD_NOW, &info);
  if (ext_value(by_fd) != 13) FAIL("from a descriptor: %s", dlerror());
  if (fcntl(info.library_fd, F_GETFD) < 0) FAIL("the caller's descriptor was closed");
  close(info.library_fd);
  info = (android_dlextinfo){.flags = ANDROID_DLEXT_USE_LIBRARY_FD | ANDROID_DLEXT_USE_LIBRARY_FD_OFFSET, .library_fd = open(holder, O_RDONLY | O_CLOEXEC), .library_fd_offset = 4096};
  void *inside = android_dlopen_ext("libextinside.so", RTLD_NOW, &info);
  if (ext_value(inside) != 13) FAIL("from the middle of a file: %s", dlerror());
  if (dlsym(inside, "onload_ext") == dlsym(by_fd, "onload_ext")) FAIL("two files are one library");
  // A path given with a descriptor is only a name: which library it is, the file and the offset say.
  if (android_dlopen_ext("/none/libsame.so", RTLD_NOW, &info) != inside) FAIL("the same place in a file is loaded twice");
  int whole = open(path, O_RDONLY | O_CLOEXEC);
  android_dlextinfo other = {.flags = ANDROID_DLEXT_USE_LIBRARY_FD, .library_fd = whole};
  if (android_dlopen_ext("/none/libsame.so", RTLD_NOW | RTLD_NOLOAD, &other) != by_fd) FAIL("one name for two files gave the first: %s", dlerror());
  other.flags |= ANDROID_DLEXT_FORCE_LOAD;
  if (android_dlopen_ext("/none/libsame.so", RTLD_NOW | RTLD_NOLOAD, &other) || !(why = dlerror()) || !strstr(why, "RTLD_NOLOAD")) FAIL("RTLD_NOLOAD loaded: %s", why ? why : "NULL");
  close(whole);
  if (dlopen("libonloadext.so", RTLD_NOW) != by_fd) FAIL("it is not found by its own name: %s", dlerror());
  other = (android_dlextinfo){.flags = ANDROID_DLEXT_USE_LIBRARY_FD, .library_fd = -1};
  if (android_dlopen_ext("libloaderfixture2.so", RTLD_NOW, &other) || !(why = dlerror()) || !strstr(why, "fd -1")) FAIL("no descriptor: %s", why ? why : "NULL");
  info.library_fd_offset = 0;
  if (android_dlopen_ext("libextnoelf.so", RTLD_NOW, &info) || !dlerror()) FAIL("what is no library gave a handle");
  info.library_fd_offset = 100;
  if (android_dlopen_ext("libextodd.so", RTLD_NOW, &info) || !(why = dlerror()) || !strstr(why, "page-aligned")) FAIL("an odd offset: %s", why ? why : "NULL");
  close(info.library_fd);

  void *first = dlopen(path, RTLD_NOW);
  info = (android_dlextinfo){.flags = ANDROID_DLEXT_FORCE_LOAD};
  void *again = android_dlopen_ext(path, RTLD_NOW, &info);
  if (ext_value(first) != 13 || ext_value(again) != 13) FAIL("a second copy: %s", dlerror());
  if (dlsym(first, "onload_ext") == dlsym(again, "onload_ext")) FAIL("FORCE_LOAD gave the copy that was loaded");
  if (first != by_fd || dlopen(path, RTLD_NOW) != first || dlopen("libonloadext.so", RTLD_NOW) != first) FAIL("the second copy took the first one's name");
  // Nor its functions: a search of all libraries finds the first one's (on a device it finds none), and so does a library
  // that needs it, loaded after the copy, for its imports and with RTLD_NEXT. A copy itself finds its own.
  void *of_first = dlsym(first, "onload_ext"), *any = dlsym(RTLD_DEFAULT, "onload_ext");
  dlerror();
  if (any && any != of_first) FAIL("RTLD_DEFAULT found the second copy's");
  void *(*own)(void) = (void *(*)(void))dlsym(again, "onload_ext_default");
  if (!own || own() != dlsym(again, "onload_ext")) FAIL("the second copy does not find its own function");
  void *user = dlopen("libonloadextuser.so", RTLD_NOW);
  void *(*import)(void) = user ? (void *(*)(void))dlsym(user, "onload_ext_import") : NULL;
  void *(*next)(void) = user ? (void *(*)(void))dlsym(user, "onload_ext_next") : NULL;
  if (!import || !next) FAIL("libonloadextuser.so: %s", dlerror());
  if (import() != of_first) FAIL("a library loaded later took the second copy's function");
  if (!android_dlopen_ext(path, RTLD_NOW, &info)) FAIL("a third copy: %s", dlerror());
  if (next() != of_first) FAIL("RTLD_NEXT found the third copy's");

  info = (android_dlextinfo){.flags = 0x100000};
  if (android_dlopen_ext(path, RTLD_NOW, &info) || !(why = dlerror()) || !strstr(why, "invalid extended flags")) FAIL("an unknown flag: %s", why ? why : "NULL");
  info = (android_dlextinfo){.flags = ANDROID_DLEXT_USE_LIBRARY_FD_OFFSET};
  if (android_dlopen_ext(path, RTLD_NOW, &info) || !(why = dlerror()) || !strstr(why, "invalid extended flag combination")) FAIL("an offset with no descriptor: %s", why ? why : "NULL");

  void *libdl = dlopen("libdl.so", RTLD_NOW);
  void *(*loader_dlopen)(const char *, int, const void *) = (void *(*)(const char *, int, const void *))dlsym(libdl, "__loader_dlopen");
  void *(*loader_open_ext)(const char *, int, const android_dlextinfo *, const void *) =
      (void *(*)(const char *, int, const android_dlextinfo *, const void *))dlsym(libdl, "__loader_android_dlopen_ext");
  void *(*loader_dlsym)(void *, const char *, const void *) = (void *(*)(void *, const char *, const void *))dlsym(libdl, "__loader_dlsym");
  int (*loader_dladdr)(const void *, Dl_info *) = (int (*)(const void *, Dl_info *))dlsym(libdl, "__loader_dladdr");
  char *(*loader_dlerror)(void) = (char *(*)(void))dlsym(libdl, "__loader_dlerror");
  int (*loader_iterate)(int (*)(struct dl_phdr_info *, size_t, void *), void *) =
      (int (*)(int (*)(struct dl_phdr_info *, size_t, void *), void *))dlsym(libdl, "__loader_dl_iterate_phdr");
  if (!loader_dlopen || !loader_open_ext || !loader_dlsym || !loader_dladdr || !loader_dlerror || !loader_iterate) FAIL("libdl.so lacks an entrance: %s", dlerror());
  const void *here = (const void *)check_dlopen_ext;
  if (loader_dlopen("libloaderfixture.so", RTLD_NOW, here) != self || loader_open_ext("libloaderfixture.so", RTLD_NOW, NULL, here) != self) FAIL("__loader_dlopen: %s", dlerror());
  if (loader_dlsym(by_fd, "onload_ext", here) != dlsym(by_fd, "onload_ext")) FAIL("__loader_dlsym");
  if (loader_dlopen("libdoesnotexist.so", RTLD_NOW, here) || !loader_dlerror()) FAIL("__loader_dlopen of no library");
  Dl_info where;
  int libraries = 0;
  if (!loader_dladdr(here, &where) || !where.dli_fname || !strstr(where.dli_fname, "loaderfixture")) FAIL("__loader_dladdr");
  loader_iterate(count_library, &libraries);
  if (libraries < 2) FAIL("__loader_dl_iterate_phdr saw %d libraries", libraries);
  return "ok";
}

// Whether a probe for a system library apksim has nothing of finds it (a device has these).
static const char *probe_unimplemented(void) {
  static const char *libs[] = {"libvulkan.so", "libaaudio.so", "libneuralnetworks.so", "/system/lib64/libvulkan.so"};
  for (size_t i = 0; i < sizeof libs / sizeof libs[0]; i++)
    if (dlopen(libs[i], RTLD_NOW)) FAIL("dlopen(%s) gave a handle", libs[i]);
  return "none";
}

// What every app process of a device has in its environment and file system: ANDROID_ROOT, the /proc/self/exe link
// (the Dart VM lstats and reads it as it starts, and copied -1 bytes when it was not there) and the system's fonts
// (Skia's Android font manager: /system/etc/fonts.xml, then each file under $ANDROID_ROOT/fonts).
static const char *check_device_files(const char *dir) {
  const char *root = getenv("ANDROID_ROOT");
  if (!root || strcmp(root, "/system")) FAIL("ANDROID_ROOT is %s", root ? root : "NULL");
  struct stat s;
  if (lstat("/proc/self/exe", &s)) FAIL("lstat(/proc/self/exe): errno %d", errno);
  if (!S_ISLNK(s.st_mode)) FAIL("/proc/self/exe has mode %o, not a link's", (unsigned)s.st_mode);
  char exe[256];
  ssize_t n = readlink("/proc/self/exe", exe, sizeof exe - 1);
  if (n <= 0) FAIL("readlink(/proc/self/exe): %zd, errno %d", n, errno);
  exe[n] = 0;
  if (strncmp(exe, "/system/bin/app_process", 23)) FAIL("/proc/self/exe is %s", exe);
  // As much is written as is said: many read it into zeroed memory and take that for a string.
  char zeroed[256] = "", in_own[256] = "";
  int own = open("/proc/self", O_RDONLY | O_DIRECTORY);
  if (own < 0) FAIL("open(/proc/self): errno %d", errno);
  if (readlink("/proc/self/exe", zeroed, sizeof zeroed - 1) != n || strcmp(zeroed, exe)) FAIL("/proc/self/exe in zeroed memory is %s", zeroed);
  if (readlinkat(own, "exe", in_own, sizeof in_own - 1) != n || strcmp(in_own, exe)) FAIL("exe in /proc/self in zeroed memory is %s", in_own);
  char part[8] = "";
  if (readlink("/proc/self/exe", part, 7) != 7 || strcmp(part, "/system")) FAIL("the first 7 bytes of /proc/self/exe are %s", part);
  if (readlinkat(own, "exe", part, 7) != 7 || strcmp(part, "/system")) FAIL("the first 7 bytes of exe in /proc/self are %s", part);
  close(own);
  // Where it leads: a program, which an app may read and run but not change, in a folder (Swift's Foundation makes its
  // main bundle of that folder, and traps without one).
  char real[PATH_MAX] = "";
  if (!realpath("/proc/self/exe", real) || strncmp(real, "/system/bin/app_process", 23)) FAIL("realpath(/proc/self/exe): %s, errno %d", real, errno);
  const char *ways[] = {"/proc/self/exe", exe};
  for (int i = 0; i < 2; i++) {
    char magic[4] = "";
    if (stat(ways[i], &s) || !S_ISREG(s.st_mode)) FAIL("stat(%s): errno %d, mode %o", ways[i], errno, (unsigned)s.st_mode);
    if (access(ways[i], R_OK | X_OK) || !access(ways[i], W_OK)) FAIL("access(%s): errno %d", ways[i], errno);
    int p = open(ways[i], O_RDONLY | O_CLOEXEC);
    if (p < 0 || read(p, magic, 4) != 4 || memcmp(magic, "\177ELF", 4)) FAIL("open(%s): %d, errno %d; it starts with %.4s", ways[i], p, errno, magic);
    char own_name[32], says[256] = "";
    snprintf(own_name, sizeof own_name, "/proc/self/fd/%d", p);
    if (readlink(own_name, says, sizeof says - 1) < 0 || strcmp(says, exe)) FAIL("the descriptor of %s is of %s, errno %d", ways[i], says, errno);
    close(p);
    if (open(ways[i], O_RDWR) >= 0) FAIL("%s can be written to", ways[i]);
  }
  if (stat("/system/bin", &s) || !S_ISDIR(s.st_mode)) FAIL("stat(/system/bin): errno %d, mode %o", errno, (unsigned)s.st_mode);
  if (open("/system/bin/apksim-none", O_CREAT | O_WRONLY, 0600) >= 0) FAIL("a new file in /system/bin");
  // The same by a name from the folder's descriptor, and from the working folder (issue 1135).
  char link[512];
  static const char *const folders[] = {"/system/bin", "/system/fonts", "/proc/self", "/apex/com.android.conscrypt/cacerts"};
  int was = open(".", O_RDONLY | O_DIRECTORY);
  for (int i = 0; i < 4; i++) {
    int in = open(folders[i], O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    if (in < 0) FAIL("open(%s): errno %d", folders[i], errno);
    const char *did = NULL;
    if (openat(in, "apksim-none", O_CREAT | O_WRONLY, 0600) >= 0) did = "openat", unlinkat(in, "apksim-none", 0);
    else if (!mkdirat(in, "./apksim-none", 0700)) did = "mkdirat", unlinkat(in, "apksim-none", AT_REMOVEDIR);
    else if (!symlinkat("x", in, "apksim-none")) did = "symlinkat", unlinkat(in, "apksim-none", 0);
    else if (i == 0 && openat(in, strrchr(exe, '/') + 1, O_RDWR) >= 0) did = "openat of the program";
    else if (i == 0 && !faccessat(in, strrchr(exe, '/') + 1, W_OK, 0)) did = "faccessat of the program";
    else if (i == 0) {
      int program = openat(in, strrchr(exe, '/') + 1, O_RDONLY);
      if (program < 0) did = "no openat to read the program";
      else close(program);
    }
    if (!did && was >= 0 && !fchdir(in)) {
      if (open("apksim-none", O_CREAT | O_WRONLY, 0600) >= 0) did = "open", unlink("apksim-none");
      else if (!mkdir("apksim-none", 0700)) did = "mkdir", rmdir("apksim-none");
      if (fchdir(was)) FAIL("back to the working folder: errno %d", errno);
    }
    close(in);
    if (did) FAIL("%s in %s changed it", did, folders[i]);
  }
  // But a descriptor's name leads to its file, which may be written to if the descriptor may.
  char name[16];
  snprintf(link, sizeof link, "%s/libcfixture.written", dir);
  int file = open(link, O_RDWR | O_CREAT | O_TRUNC, 0600), fds = open("/proc/self/fd", O_RDONLY | O_DIRECTORY);
  snprintf(name, sizeof name, "%d", file);
  DIR *listed = opendir("/proc/self/fd");  // a Mac's folder has what there was at the last listing
  if (listed) closedir(listed);
  int again = openat(fds, name, O_RDWR);
  if (file < 0 || fds < 0 || again < 0 || write(again, "x", 1) != 1) FAIL("%s in /proc/self/fd to write to: %d, errno %d", name, again, errno);
  if (faccessat(fds, name, W_OK, 0)) FAIL("faccessat of %s in /proc/self/fd: errno %d", name, errno);
  close(again);
  if (was >= 0 && !fchdir(fds)) {
    FILE *w = fopen(name, "r+");
    int no = access(name, W_OK), e = errno;
    if (fchdir(was)) FAIL("back to the working folder: errno %d", errno);
    if (!w || no) FAIL("%s from the working folder /proc/self/fd: fopen %d, access %d, errno %d", name, w != NULL, no, e);
    fclose(w);
  }
  close(file), unlink(link);
  int ends[2];  // the same of a pipe, which is no file to make or find there
  char through = 0;
  if (pipe(ends)) FAIL("pipe: errno %d", errno);
  snprintf(name, sizeof name, "%d", ends[1]);
  again = openat(fds, name, O_WRONLY);
  if (again < 0 || write(again, "x", 1) != 1 || fcntl(ends[0], F_SETFL, O_NONBLOCK) || read(ends[0], &through, 1) != 1 || through != 'x') FAIL("a pipe's %s in /proc/self/fd: %d, errno %d", name, again, errno);
  close(again), close(ends[0]), close(ends[1]), close(fds);
  if (was >= 0) close(was);
  // A link an app makes to a program says what it was given, whether or not the program is there.
  static const char *programs[] = {"/system/bin/sh", "/system/bin/app_process64", "/system/bin"};
  char to[PATH_MAX];
  snprintf(link, sizeof link, "%s/libcfixture.program", dir);
  for (int i = 0; i < 6; i++) {
    const char *program = programs[i / 2];
    unlink(link);
    if (i % 2 ? symlinkat(program, AT_FDCWD, link) : symlink(program, link)) FAIL("a link to %s: errno %d", program, errno);
    if ((n = readlink(link, to, sizeof to - 1)) < 0) FAIL("readlink of a link to %s: errno %d", program, errno);
    to[n] = 0;
    if (strcmp(to, program)) FAIL("a link to %s says %s", program, to);
  }
  unlink(link);
  FILE *f = fopen("/system/etc/fonts.xml", "r");
  if (!f) FAIL("fopen(/system/etc/fonts.xml): errno %d", errno);
  static char xml[8192];
  size_t got = fread(xml, 1, sizeof xml - 1, f);
  fclose(f);
  xml[got] = 0;
  if (!strstr(xml, "<familyset")) FAIL("/system/etc/fonts.xml has no <familyset> in its first %zu bytes", got);
  char path[256];
  snprintf(path, sizeof path, "%s/fonts/Roboto-Regular.ttf", root);
  int fd = open(path, O_RDONLY);
  if (fd < 0) FAIL("open(%s): errno %d", path, errno);
  unsigned char head[4] = {9, 9, 9, 9};
  ssize_t r = read(fd, head, sizeof head);
  close(fd);
  if (r != 4 || memcmp(head, "\0\1\0\0", 4)) FAIL("%s does not start as a TrueType file (%zd bytes read)", path, r);
  if (stat(path, &s) || !S_ISREG(s.st_mode) || s.st_size < 1000) FAIL("stat(%s): errno %d, mode %o", path, errno, (unsigned)s.st_mode);
  DIR *d = opendir("/system/fonts");
  if (!d) FAIL("opendir(/system/fonts): errno %d", errno);
  int fonts = 0;
  for (struct dirent *e; (e = readdir(d));) fonts += strstr(e->d_name, ".ttf") != NULL;
  closedir(d);
  if (fonts < 10) FAIL("/system/fonts lists %d .ttf files", fonts);
  return "ok";
}

static int kept(const struct dirent *e) {
  DIR *d = opendir("/");  // a filter that reads a folder of its own
  if (d) readdir(d), closedir(d);
  return e->d_name[0] != '.';
}
static int backwards(const struct dirent **a, const struct dirent **b) { return -alphasort(a, b); }

// scandir, scandirat and readdir_r, which give the caller entries of its own to keep: a text engine lists its fonts so.
static const char *check_folder_lists(const char *dir) {
  static const char *names[] = {"b.ttf", "Z.ttf", "\xc4\x91.ttf", "a.ttf", ".hidden"}, *sorted[] = {"Z.ttf", "a.ttf", "b.ttf", "folder", "\xc4\x91.ttf"};
  char in[PATH_MAX], path[PATH_MAX + 64];
  snprintf(in, sizeof in, "%s/libcfixture.lists", dir);
  if (mkdir(in, 0700) && errno != EEXIST) FAIL("mkdir: errno %d", errno);
  for (int i = 0; i < 5; i++) {
    snprintf(path, sizeof path, "%s/%s", in, names[i]);
    close(open(path, O_CREAT | O_WRONLY, 0600));
  }
  snprintf(path, sizeof path, "%s/folder", in);
  mkdir(path, 0700);
  int from = open(dir, O_RDONLY | O_DIRECTORY);
  for (int how = 0; how < 3; how++) {
    struct dirent **list = NULL;
    int n = how == 0 ? scandir(in, &list, kept, alphasort) : how == 1 ? scandir(in, &list, kept, backwards) : scandirat(from, "libcfixture.lists", &list, kept, alphasort);
    if (n != 5) FAIL("way %d lists %d entries, errno %d", how, n, errno);
    for (int i = 0; i < n; i++) {
      const char *want = sorted[how == 1 ? n - 1 - i : i];
      if (strcmp(list[i]->d_name, want)) FAIL("way %d: entry %d is %s, not %s", how, i, list[i]->d_name, want);
      if (list[i]->d_type != (strcmp(want, "folder") ? DT_REG : DT_DIR) || !list[i]->d_ino) FAIL("%s: type %d, ino %llu", want, list[i]->d_type, (unsigned long long)list[i]->d_ino);
    }
    while (n) free(list[--n]);
    free(list);
  }
  close(from);
  struct dirent **all = NULL;
  int n = scandir(in, &all, NULL, NULL);
  if (n != 8) FAIL("without a filter: %d entries, errno %d", n, errno);  // ".", ".." and .hidden too
  while (n) free(all[--n]);
  free(all);
  snprintf(path, sizeof path, "%s/none", in);
  errno = 0;
  if ((n = scandir(path, &all, NULL, alphasort)) != -1 || errno != ENOENT) FAIL("a folder that is not there: %d, errno %d", n, errno);
  DIR *d = opendir(in);
  if (!d) FAIL("opendir: errno %d", errno);
  struct dirent one, *e = NULL;
  int entries = 0, r;
#pragma clang diagnostic push
#pragma clang diagnostic ignored "-Wdeprecated-declarations"
  while (!(r = readdir_r(d, &one, &e)) && e) entries += e == &one && one.d_name[0];
#pragma clang diagnostic pop
  if (r || e || entries != 8) FAIL("readdir_r: %d, %d entries", r, entries);
  rewinddir(d);
  entries = 0;
  for (struct dirent64 *e64; (e64 = readdir64(d));) entries += e64->d_name[0] != 0;
  closedir(d);
  if (entries != 8) FAIL("readdir64: %d entries", entries);
  for (int i = 0; i < 5; i++) {
    snprintf(path, sizeof path, "%s/%s", in, names[i]);
    unlink(path);
  }
  snprintf(path, sizeof path, "%s/folder", in);
  rmdir(path), rmdir(in);
  return "ok";
}

// The calls a Rust async runtime (tokio, through mio) makes as it is built, in its order: the poller, its waker, the
// signal pipe's two ends and a duplicate of the reading one, each registered edge-triggered. One of them failing is the
// runtime's creation failing, which an app's Rust library unwraps.
static const char *check_async_runtime(void) {
  int ep = epoll_create1(EPOLL_CLOEXEC);
  if (ep < 0) FAIL("epoll_create1: errno %d", errno);
  int waker = eventfd(0, EFD_CLOEXEC | EFD_NONBLOCK);
  if (waker < 0) FAIL("eventfd: errno %d", errno);
  struct epoll_event ev = {.events = EPOLLIN | EPOLLRDHUP | EPOLLET, .data.u64 = 1};
  if (epoll_ctl(ep, EPOLL_CTL_ADD, waker, &ev)) FAIL("epoll_ctl(waker): errno %d", errno);
  int pair[2];
  if (socketpair(AF_UNIX, SOCK_STREAM | SOCK_NONBLOCK | SOCK_CLOEXEC, 0, pair)) FAIL("socketpair: errno %d", errno);
  int copy = fcntl(pair[0], F_DUPFD_CLOEXEC, 3);
  if (copy < 0) FAIL("fcntl(F_DUPFD_CLOEXEC): errno %d", errno);
  // The registry the runtime keeps is a duplicate of the poller's descriptor: the same epoll instance.
  int registry = fcntl(ep, F_DUPFD_CLOEXEC, 3);
  if (registry < 0) FAIL("fcntl(epoll, F_DUPFD_CLOEXEC): errno %d", errno);
  ev.data.u64 = 2;
  if (epoll_ctl(registry, EPOLL_CTL_ADD, copy, &ev)) FAIL("epoll_ctl(the duplicate, signal pipe): errno %d", errno);
  if (epoll_ctl(ep, EPOLL_CTL_ADD, copy, &ev) != -1 || errno != EEXIST) FAIL("the duplicate is another epoll: adding twice gave errno %d", errno);
  struct epoll_event got[4];
  if (epoll_wait(ep, got, 4, 0) != 0) FAIL("events before anything was written");
  uint64_t one = 1;
  if (write(waker, &one, sizeof one) != sizeof one) FAIL("write(waker): errno %d", errno);
  if (write(pair[1], "x", 1) != 1) FAIL("write(signal pipe): errno %d", errno);
  int n = epoll_wait(ep, got, 4, 1000), seen = 0;
  for (int i = 0; i < n; i++) seen |= (int)got[i].data.u64;
  if (seen != 3) FAIL("epoll_wait: %d events, tokens %d", n, seen);
  // The duplicate outlives the first descriptor, and a dup's own duplicate is the instance too.
  close(ep);
  int third = dup(registry);
  if (third < 0) FAIL("dup(epoll): errno %d", errno);
  close(registry);
  if (write(pair[1], "y", 1) != 1) FAIL("write(signal pipe): errno %d", errno);
  n = epoll_wait(third, got, 4, 1000);
  if (n != 1 || got[0].data.u64 != 2) FAIL("epoll_wait on a duplicate: %d events", n);
  if (epoll_ctl(third, EPOLL_CTL_DEL, copy, NULL)) FAIL("epoll_ctl(DEL) on a duplicate: errno %d", errno);
  close(copy), close(pair[0]), close(pair[1]), close(waker), close(third);
  return "ok";
}

// Rust's thread parking and its mutexes and condition variables (std, parking_lot, so every tokio worker): the futex
// system call with FUTEX_WAIT_BITSET, whose deadline is absolute on CLOCK_MONOTONIC. Answered with ENOSYS, each parked
// thread took it for a wake-up and asked again: a core per idle thread.
static _Atomic uint32_t futex_word;
static void *futex_waker(void *arg) {
  (void)arg;
  usleep(60000);
  atomic_store(&futex_word, 1);
  syscall(SYS_futex, &futex_word, FUTEX_WAKE | FUTEX_PRIVATE_FLAG, 1);
  return NULL;
}
static long ms_since(const struct timespec *start) {
  struct timespec now;
  clock_gettime(CLOCK_MONOTONIC, &now);
  return (now.tv_sec - start->tv_sec) * 1000 + (now.tv_nsec - start->tv_nsec) / 1000000;
}
static const char *check_futex(void) {
  struct timespec start, deadline;
  clock_gettime(CLOCK_MONOTONIC, &start);
  deadline = start;
  deadline.tv_nsec += 80 * 1000000;
  if (deadline.tv_nsec >= 1000000000) deadline.tv_nsec -= 1000000000, deadline.tv_sec++;
  atomic_store(&futex_word, 0);
  long r;
  do {
    errno = 0;
    r = syscall(SYS_futex, &futex_word, FUTEX_WAIT_BITSET | FUTEX_PRIVATE_FLAG, 0, &deadline, NULL, FUTEX_BITSET_MATCH_ANY);
  } while (r == 0 || (r == -1 && errno == EINTR));  // a wake-up nobody sent is allowed; the deadline stays
  if (r != -1 || errno != ETIMEDOUT) FAIL("FUTEX_WAIT_BITSET until a deadline: %ld, errno %d", r, errno);
  long waited = ms_since(&start);
  if (waited < 70 || waited > 5000) FAIL("FUTEX_WAIT_BITSET until a deadline 80 ms away returned after %ld ms", waited);
  errno = 0;
  r = syscall(SYS_futex, &futex_word, FUTEX_WAIT_BITSET | FUTEX_PRIVATE_FLAG, 0, &deadline, NULL, FUTEX_BITSET_MATCH_ANY);
  if (r != -1 || errno != ETIMEDOUT) FAIL("FUTEX_WAIT_BITSET with a deadline that has passed: %ld, errno %d", r, errno);
  atomic_store(&futex_word, 5);
  errno = 0;
  r = syscall(SYS_futex, &futex_word, FUTEX_WAIT_BITSET | FUTEX_PRIVATE_FLAG, 0, NULL, NULL, FUTEX_BITSET_MATCH_ANY);
  if (r != -1 || errno != EAGAIN) FAIL("FUTEX_WAIT_BITSET on a word that changed: %ld, errno %d", r, errno);
  // Parked with no deadline until another thread wakes it: few returns, not one per turn of a spinning loop.
  atomic_store(&futex_word, 0);
  clock_gettime(CLOCK_MONOTONIC, &start);
  pthread_t waker;
  if (pthread_create(&waker, NULL, futex_waker, NULL)) FAIL("pthread_create failed");
  int returns = 0;
  while (atomic_load(&futex_word) == 0) {
    errno = 0;
    r = syscall(SYS_futex, &futex_word, FUTEX_WAIT_BITSET | FUTEX_PRIVATE_FLAG, 0, NULL, NULL, FUTEX_BITSET_MATCH_ANY);
    if (r == -1 && errno != EAGAIN && errno != EINTR) { pthread_join(waker, NULL); FAIL("FUTEX_WAIT_BITSET with no deadline: errno %d", errno); }
    if (++returns > 1000) { pthread_join(waker, NULL); FAIL("FUTEX_WAIT_BITSET returned %d times before anything woke it", returns); }
  }
  pthread_join(waker, NULL);
  waited = ms_since(&start);
  if (waited < 50) FAIL("woken after %ld ms by a thread that waits 60", waited);
  if (syscall(SYS_futex, &futex_word, FUTEX_WAKE_BITSET | FUTEX_PRIVATE_FLAG, 1, NULL, NULL, FUTEX_BITSET_MATCH_ANY) != 0) FAIL("FUTEX_WAKE_BITSET with nobody waiting: errno %d", errno);
  return "ok";
}

// Functions whose system call was there and whose own name was not. renameat2 is looked up: bionic has it since API 30.
static const char *check_sleep_and_rename(const char *dir) {
  struct timespec start, until, t = {0, 60 * 1000000};
  clock_gettime(CLOCK_MONOTONIC, &start);
  errno = 7;
  int r = clock_nanosleep(CLOCK_MONOTONIC, 0, &t, &t);  // the same struct for what is left, as Rust gives it
  long waited = ms_since(&start);
  if (r || errno != 7 || waited < 55 || waited > 5000) FAIL("clock_nanosleep for 60 ms: %d, errno %d, after %ld ms", r, errno, waited);
  for (int clock = CLOCK_REALTIME; clock <= CLOCK_MONOTONIC; clock++) {
    clock_gettime(CLOCK_MONOTONIC, &start);
    clock_gettime(clock, &until);
    until.tv_nsec += 60 * 1000000;
    if (until.tv_nsec >= 1000000000) until.tv_nsec -= 1000000000, until.tv_sec++;
    r = clock_nanosleep(clock, TIMER_ABSTIME, &until, NULL);
    waited = ms_since(&start);
    if (r || waited < 55 || waited > 5000) FAIL("clock_nanosleep until a time on clock %d: %d after %ld ms", clock, r, waited);
    r = clock_nanosleep(clock, TIMER_ABSTIME, &until, NULL);
    if (r) FAIL("clock_nanosleep until a time that has passed, clock %d: %d", clock, r);
  }
  t = (struct timespec){0, 1000000000};
  r = clock_nanosleep(CLOCK_MONOTONIC, 0, &t, NULL);
  if (r != EINVAL || errno != 7) FAIL("clock_nanosleep with too many nanoseconds: %d, errno %d", r, errno);
  t = (struct timespec){0, 1};
  if ((r = clock_nanosleep(CLOCK_THREAD_CPUTIME_ID, 0, &t, NULL)) != EINVAL) FAIL("clock_nanosleep on the thread's CPU clock: %d", r);

  int (*rename2)(int, const char *, int, const char *, unsigned) = dlsym(RTLD_DEFAULT, "renameat2");
  if (!rename2) FAIL("no renameat2");
  char from[600], to[600];
  snprintf(from, sizeof from, "%s/rename2-from", dir);
  snprintf(to, sizeof to, "%s/rename2-to", dir);
  unlink(to);
  int fd = open(from, O_CREAT | O_WRONLY, 0600);
  if (fd < 0) FAIL("open %s: errno %d", from, errno);
  close(fd);
  r = rename2(AT_FDCWD, from, AT_FDCWD, to, 0);
  if (r || access(to, F_OK) || !access(from, F_OK)) FAIL("renameat2: %d, errno %d", r, errno);
  errno = 0;
  r = rename2(AT_FDCWD, from, AT_FDCWD, to, 0);
  if (r != -1 || errno != ENOENT) FAIL("renameat2 of a file that is gone: %d, errno %d", r, errno);
  unlink(to);
  return "ok";
}

// preadv and pwritev under the names bionic has for a 64-bit offset (API 24): several buffers, past a 32-bit offset, with
// the file's own position left alone.
static const char *check_vectors64(const char *dir) {
  ssize_t (*write_at)(int, const struct iovec *, int, off64_t) = dlsym(RTLD_DEFAULT, "pwritev64");
  ssize_t (*read_at)(int, const struct iovec *, int, off64_t) = dlsym(RTLD_DEFAULT, "preadv64");
  if (!write_at || !read_at) FAIL("no pwritev64 or preadv64");
  char path[600], first[3] = "", second[5] = "";
  snprintf(path, sizeof path, "%s/vectors64", dir);
  int fd = open(path, O_CREAT | O_TRUNC | O_RDWR, 0600);
  if (fd < 0) FAIL("open %s: errno %d", path, errno);
  const off64_t at = (1ll << 32) + 5;  // the file is a hole up to there
  struct iovec out[] = {{(void *)"ab", 2}, {(void *)"cdef", 4}}, in[] = {{first, 2}, {second, 4}};
  ssize_t wrote = write_at(fd, out, 2, at), got = read_at(fd, in, 2, at);
  off64_t position = lseek64(fd, 0, SEEK_CUR), size = lseek64(fd, 0, SEEK_END);
  close(fd);
  unlink(path);
  if (wrote != 6 || got != 6 || strcmp(first, "ab") || strcmp(second, "cdef")) FAIL("pwritev64 %zd, preadv64 %zd: %s %s", wrote, got, first, second);
  if (position || size != at + 6) FAIL("after them: position %lld, size %lld", (long long)position, (long long)size);
  errno = 0;
  got = read_at(-1, in, 2, 0);
  if (got != -1 || errno != EBADF) FAIL("preadv64 of no file: %zd, errno %d", got, errno);
  return "ok";
}

// epoll_pwait with a sigset64_t (API 28).
static const char *check_epoll_pwait64(void) {
  int (*wait64)(int, struct epoll_event *, int, int, const sigset64_t *) = dlsym(RTLD_DEFAULT, "epoll_pwait64");
  if (!wait64) FAIL("no epoll_pwait64");
  int ep = epoll_create1(0), ev = eventfd(0, EFD_NONBLOCK);
  struct epoll_event in = {.events = EPOLLIN, .data.u64 = 7}, out = {0};
  sigset64_t none = {0};
  int added = epoll_ctl(ep, EPOLL_CTL_ADD, ev, &in), early = wait64(ep, &out, 1, 0, &none);
  int woke = eventfd_write(ev, 1), ready = wait64(ep, &out, 1, 5000, &none);
  close(ev);
  close(ep);
  if (added || woke || early || ready != 1 || out.data.u64 != 7) FAIL("epoll_pwait64: %d %d, %d events before, %d after", added, woke, early, ready);
  return "ok";
}

// A stream of an app's own functions. funopen64 is looked up, not imported: apksim on Linux has neither name.
typedef struct { char text[32]; int64_t at; int closed; } Cookie;
static int cookie_read(void *c, char *to, int n) {
  Cookie *k = c;
  int left = (int)strlen(k->text) - (int)k->at;
  if (n > left) n = left;
  memcpy(to, k->text + k->at, n);
  k->at += n;
  return n;
}
static int cookie_write(void *c, const char *from, int n) {
  Cookie *k = c;
  if (k->at + n >= (int64_t)sizeof k->text) return -1;
  memcpy(k->text + k->at, from, n);
  k->at += n;
  return n;
}
static fpos64_t cookie_seek(void *c, fpos64_t to, int whence) { return whence == SEEK_SET ? ((Cookie *)c)->at = to : -1; }
static int cookie_close(void *c) { return ((Cookie *)c)->closed++; }
static const char *check_cookie_stream(void) {
  FILE *(*open64)(const void *, int (*)(void *, char *, int), int (*)(void *, const char *, int),
                  fpos64_t (*)(void *, fpos64_t, int), int (*)(void *)) = dlsym(RTLD_DEFAULT, "funopen64");
  if (!open64) FAIL("no funopen64");
  Cookie k = {0};
  FILE *f = open64(&k, NULL, cookie_write, NULL, cookie_close);
  if (!f) FAIL("funopen64 to write: errno %d", errno);
  if (fputs("written", f) < 0 || fclose(f) || strcmp(k.text, "written") || k.closed != 1) FAIL("wrote '%s', closed %d times", k.text, k.closed);
  k.at = 0;
  f = open64(&k, cookie_read, NULL, cookie_seek, cookie_close);
  if (!f) FAIL("funopen64 to read: errno %d", errno);
  char got[32] = "";
  if (!fgets(got, sizeof got, f) || strcmp(got, "written")) FAIL("read '%s'", got);
  // Its offsets are 64-bit.
  if (fseeko(f, 5000000000, SEEK_SET) || k.at != 5000000000) FAIL("a seek to 5000000000 went to %lld (errno %d)", (long long)k.at, errno);
  if (fclose(f) || k.closed != 2) FAIL("closed %d times", k.closed);
  return "ok";
}

static const char *check_system_lib_path(const char *zpath) {
  if (!zpath || !*zpath) return "empty libz path";
  int fd = open(zpath, O_RDONLY);
  if (fd < 0) FAIL("open(%s): errno %d", zpath, errno);
  Elf64_Ehdr eh;
  ssize_t n = read(fd, &eh, sizeof eh);
  close(fd);
  if (n != (ssize_t)sizeof eh) FAIL("short ELF header (%zd)", n);
  if (memcmp(eh.e_ident, ELFMAG, SELFMAG) || eh.e_ident[EI_CLASS] != ELFCLASS64 || eh.e_type != ET_DYN || eh.e_phnum < 2) {
    FAIL("unexpected ELF header for %s: type=%u phnum=%u", zpath, (unsigned)eh.e_type, (unsigned)eh.e_phnum);
  }
  void *h = dlopen(zpath, RTLD_NOW);
  if (!h) FAIL("dlopen(%s): %s", zpath, dlerror());
  const char *(*zv)(void) = (const char *(*)(void))dlsym(h, "zlibVersion");
  if (!zv || !zv() || zv()[0] != '1') FAIL("dlsym(zlibVersion) failed on %s", zpath);
  return "ok";
}

// hostfixture.c
const char *check_numbers(void);
const char *check_sqrtl_ieee(void);
const char *check_locale(void);
const char *check_glob(const char *dir);
const char *check_traceme(void);
const char *check_proc(void);
const char *check_proc_lists(const char *folder);
const char *check_page_maps(const char *name);
const char *check_proc_maps(const char *folder, int named, int by_kernel);
const char *check_main_tid(void);
const char *check_java_names_last(JNIEnv *env);
const char *check_text(const char *dir);
const char *check_transfers(const char *dir);
const char *check_messages(void);
const char *check_attributes(const char *dir);
const char *check_pushed(const char *dir);
// What the C library and the kernel say of memory and processors, against sysconf and /proc/meminfo; and libdl's check of
// an indirect call between libraries built with CFI, which lets one to a library without it through.
extern void __cfi_slowpath(uint64_t type, void *function);
extern void __cfi_slowpath_diag(uint64_t type, void *function, void *details);
// Asks for errno's place again, where one function keeps the pointer it got.
static __attribute__((noinline)) int errno_now(void) { return errno; }
static const char *check_memory_calls(void) {
  // The errno of a call before them stays, from the first on.
  if (!close(-1) || errno_now() != EBADF) FAIL("close(-1): errno %d", errno_now());
  if (sysconf(_SC_PHYS_PAGES) <= 0 || errno_now() != EBADF) FAIL("sysconf(_SC_PHYS_PAGES) left errno %d", errno_now());
  GUARDED(struct sysinfo, s);
  if (sysinfo(&s.v) || errno_now() != EBADF) FAIL("sysinfo: errno %d", errno_now());
  if (!INTACT(s)) FAIL("sysinfo wrote past struct sysinfo");
  unsigned long total = s.v.totalram * s.v.mem_unit, pages = (unsigned long)sysconf(_SC_PHYS_PAGES) * (unsigned long)sysconf(_SC_PAGESIZE);
  unsigned long apart = total > pages ? total - pages : pages - total;
  if (total < 256ul << 20 || apart > total / 8) FAIL("sysinfo's memory is %lu bytes, sysconf's %lu", total, pages);
  if (s.v.freeram == 0 || s.v.freeram > s.v.totalram || s.v.uptime <= 0 || s.v.procs == 0)
    FAIL("sysinfo: %lu of %lu free, up %ld s, %d processes", (unsigned long)s.v.freeram, (unsigned long)s.v.totalram, (long)s.v.uptime, s.v.procs);
  char line[200] = "";
  FILE *f = fopen("/proc/meminfo", "r");
  unsigned long kb = 0;
  if (!f || !fgets(line, sizeof line, f) || sscanf(line, "MemTotal: %lu", &kb) != 1) FAIL("/proc/meminfo begins \"%.60s\"", line);
  fclose(f);
  if (kb != total >> 10) FAIL("sysinfo's memory is %lu kB, /proc/meminfo's %lu", total >> 10, kb);
  struct sysinfo raw = {0};
  if (syscall(__NR_sysinfo, &raw) || raw.totalram != s.v.totalram || raw.mem_unit != s.v.mem_unit) FAIL("the system call gave %lu bytes", (unsigned long)raw.totalram);
  // A process that may open no more files is told the same.
  struct sysinfo again;
  pid_t child = fork();
  if (!child) {
    struct rlimit none = {0, 0};
    if (setrlimit(RLIMIT_NOFILE, &none) || open("/dev/null", O_RDONLY) >= 0) _exit(2);
    _exit(sysinfo(&again) || again.totalram != s.v.totalram || (unsigned long)sysconf(_SC_PHYS_PAGES) * (unsigned long)sysconf(_SC_PAGESIZE) != pages);
  }
  int status = -1;
  if (child < 0 || waitpid(child, &status, 0) != child) FAIL("a process to ask in: errno %d", errno);
  if (status) FAIL("without a free file descriptor the memory is another: status %#x", status);

  if (get_nprocs() != sysconf(_SC_NPROCESSORS_ONLN) || get_nprocs_conf() != sysconf(_SC_NPROCESSORS_CONF))
    FAIL("get_nprocs %d, get_nprocs_conf %d", get_nprocs(), get_nprocs_conf());
  if (get_phys_pages() != sysconf(_SC_PHYS_PAGES) || get_avphys_pages() <= 0 || get_avphys_pages() > get_phys_pages())
    FAIL("get_phys_pages %ld, get_avphys_pages %ld", get_phys_pages(), get_avphys_pages());

  enum { MB = 1 << 20, BLOCKS = 32 };
  void *blocks[BLOCKS];
  struct mallinfo before = mallinfo();
  for (int i = 0; i < BLOCKS; i++) memset(blocks[i] = malloc(MB), 1, MB);
  struct mallinfo after = mallinfo();
  for (int i = 0; i < BLOCKS; i++) free(blocks[i]);
  // Other threads allocate and free meanwhile: half is enough to tell that they are counted.
  if (after.uordblks < before.uordblks + BLOCKS / 2 * MB) FAIL("32 MB took mallinfo's uordblks from %zu to %zu", before.uordblks, after.uordblks);
  if (after.hblkhd < after.uordblks) FAIL("mallinfo: %zu bytes used of %zu", after.uordblks, after.hblkhd);

  __cfi_slowpath(0x1234, (void *)strlen);
  __cfi_slowpath_diag(0x1234, (void *)strlen, NULL);
  return "ok";
}

// The CPU time of a process and of any of its threads, by the clocks Linux numbers after them.
static _Atomic int clock_stage;
static long long clock_ns(clockid_t id) {
  struct timespec t;
  return clock_gettime(id, &t) ? -1 : t.tv_sec * 1000000000LL + t.tv_nsec;
}
static void *burn(void *tid) {
  *(int *)tid = gettid();
  while (clock_ns(CLOCK_THREAD_CPUTIME_ID) < 40000000);
  clock_stage = 1;
  while (clock_stage == 1) usleep(1000);
  return NULL;
}
static const char *check_cpu_clocks(void) {
  clockid_t other = 0, own = 0, process = 0, named = 0;
  int tid = 0;
  pthread_t t;
  clock_stage = 0;
  if (pthread_create(&t, NULL, burn, &tid)) FAIL("no thread");
  while (!clock_stage) usleep(1000);
  int r = pthread_getcpuclockid(t, &other);
  long long spent = clock_ns(other), user = clock_ns(((clockid_t)~tid << 3) | 5);
  usleep(50000);
  long long idle = clock_ns(other) - spent;
  struct timespec step = {0, 0};
  int res = clock_getres(other, &step);
  clock_stage = 2;
  pthread_join(t, NULL);
  if (r || other != (((clockid_t)~tid << 3) | 6)) FAIL("pthread_getcpuclockid gives %d, clock %d of thread %d", r, other, tid);
  if (spent < 39000000 || spent > 2000000000) FAIL("a thread that used 40 ms of CPU used %lld ns", spent);
  if (idle < 0 || idle > 20000000) FAIL("50 ms asleep are %lld ns of CPU", idle);
  if (user < 0 || user > spent + 20000000) FAIL("%lld ns of user time in %lld", user, spent);
  if (res || step.tv_sec || step.tv_nsec <= 0) FAIL("clock_getres of a thread's clock: %d, %ld ns", res, step.tv_nsec);
  // A join may return a moment before the kernel has done with the thread.
  for (int i = 0; i < 100 && clock_ns(other) != -1; i++) usleep(10000);
  errno = 0;
  if (clock_ns(other) != -1 || errno != EINVAL) FAIL("the clock of a thread that ended still goes (errno %d)", errno);
  if (pthread_getcpuclockid(pthread_self(), &own)) FAIL("no clock for this thread");
  long long before = clock_ns(CLOCK_THREAD_CPUTIME_ID), mine = clock_ns(own), after = clock_ns(CLOCK_THREAD_CPUTIME_ID);
  if (mine < before || mine > after) FAIL("this thread's clock says %lld ns, between %lld and %lld", mine, before, after);
  if (clock_getcpuclockid(0, &process) || clock_getcpuclockid(getpid(), &named)) FAIL("no clock for this process");
  before = clock_ns(CLOCK_PROCESS_CPUTIME_ID), mine = clock_ns(process);
  long long same = clock_ns(named);
  after = clock_ns(CLOCK_PROCESS_CPUTIME_ID);
  if (mine < before || same < mine || after < same) FAIL("the process's clock says %lld and %lld ns, between %lld and %lld", mine, same, before, after);
  if ((r = clock_getcpuclockid(INT_MAX / 16, &named)) != ESRCH) FAIL("the clock of no process: %d", r);
  return "ok";
}

// What an archive's reader makes: a file under a new name, and the entries that are not plain files.
static const char *check_new_files(const char *dir) {
  char path[4096], again[4096];
  struct stat s;
  for (int suffix = 0; suffix <= 4; suffix += 4) {
    snprintf(path, sizeof path, "%s/new.XXXXXX%s", dir, suffix ? ".tmp" : "");
    strcpy(again, path);
    int fd = suffix ? mkstemps64(path, suffix) : mkstemp64(path);
    if (fd < 0) FAIL("mkstemp%s64: errno %d", suffix ? "s" : "", errno);
    int bad = !strcmp(path, again) || strcmp(path + strlen(path) - suffix, again + strlen(again) - suffix) || write(fd, "ab", 2) != 2 ||
              lseek(fd, 0, SEEK_SET) || read(fd, again, 2) != 2 || fstat(fd, &s) || !S_ISREG(s.st_mode) || (s.st_mode & 0777) != 0600;
    close(fd);
    unlink(path);
    if (bad) FAIL("mkstemp%s64 made %s, mode %o", suffix ? "s" : "", path, s.st_mode);
  }
  snprintf(path, sizeof path, "%s/absent/new.XXXXXX", dir);
  errno = 0;
  if (mkstemp64(path) != -1 || errno != ENOENT) FAIL("mkstemp64 in no folder: errno %d", errno);
  snprintf(path, sizeof path, "%s/absent/new.XXXXXX", dir);  // a failed call may have filled in the X's (glibc does)
  errno = 0;
  if (mkstemp(path) != -1 || errno != ENOENT) FAIL("mkstemp in no folder: errno %d", errno);

  snprintf(path, sizeof path, "%s/node", dir);
  unlink(path);
  mode_t mask = umask(022);
  int r = mknod(path, S_IFIFO | 0666, 0), e = errno, there = stat(path, &s);
  umask(mask);
  if (r || there || !S_ISFIFO(s.st_mode) || (s.st_mode & 0777) != 0644) FAIL("mknod of a FIFO: %d (errno %d), mode %o", r, e, s.st_mode);
  errno = 0;
  if (mknod(path, S_IFIFO | 0600, 0) != -1 || errno != EEXIST) FAIL("a FIFO that is there: errno %d", errno);
  unlink(path);
  if (mknod(path, S_IFREG | 0640, 0) || stat(path, &s) || !S_ISREG(s.st_mode) || s.st_size) FAIL("mknod of a file: errno %d, mode %o", errno, s.st_mode);
  errno = 0;
  if (mknod(path, 0600, 0) != -1 || errno != EEXIST) FAIL("a file that is there: errno %d", errno);
  unlink(path);
  // A device's file takes CAP_MKNOD, which an app lacks. On Linux the call is the host's, and as root it makes the node.
  errno = 0;
  r = mknod(path, S_IFCHR | 0600, makedev(1, 3)), e = errno, there = stat(path, &s);
  if (r ? e != EPERM || !there : there || !S_ISCHR(s.st_mode)) FAIL("mknod of /dev/null: %d (errno %d)", r, e);
  unlink(path);
  int at = open(dir, O_RDONLY | O_DIRECTORY);
  if (mkfifoat(at, "node", 0600) || fstatat(at, "node", &s, 0) || !S_ISFIFO(s.st_mode)) FAIL("mkfifoat: errno %d", errno);
  unlinkat(at, "node", 0);
  if (mknodat(at, "node", S_IFREG | 0600, 0) || stat(path, &s) || !S_ISREG(s.st_mode)) FAIL("mknodat: errno %d", errno);
  close(at);
  if (mkfifoat(AT_FDCWD, path, 0600) != -1 || errno != EEXIST) FAIL("mkfifoat of a name that is there: errno %d", errno);
  unlink(path);
  if (syscall(__NR_mknodat, AT_FDCWD, path, S_IFIFO | 0600, 0) || stat(path, &s) || !S_ISFIFO(s.st_mode)) FAIL("the system call: errno %d", errno);
  unlink(path);
  return "ok";
}

// The watchdog a crash reporter sets in the process it forks: SIGALRM ends that process, and never the app's.
static void on_alarm(int s) { (void)s; }
static int alarmed_child(int which) {
  pid_t child = fork();
  if (!child) {
    if (which == 1 && (alarm(60) || alarm(0) - 59 > 1)) _exit(9);  // set, then taken back
    if (which == 2) signal(SIGALRM, on_alarm);
    if (which != 1) alarm(1);
    for (int i = 0; i < (which ? 15 : 50); i++) usleep(100000);
    _exit(5);
  }
  int status = -1;
  return child < 0 || waitpid(child, &status, 0) != child ? -1 : status;
}
static const char *check_child_alarm(void) {
  int status = alarmed_child(0);
  if (!WIFSIGNALED(status) || WTERMSIG(status) != SIGALRM) FAIL("a child past its alarm ended with %#x", status);
  if ((status = alarmed_child(1)) != 5 << 8) FAIL("a child that took its alarm back ended with %#x", status);
  if ((status = alarmed_child(2)) != 5 << 8) FAIL("a child with a handler for it ended with %#x", status);
  return "ok";
}

const char *check_char_devices(void);
const char *check_unix_rights(void);
const char *check_multinetwork_dns(void);
// processorfixture.c
const char *check_processors(void);
const char *check_kernel_files(void);
const char *check_own_memory(void);
const char *check_walk(const char *dir);
const char *check_fts(const char *dir);
const char *check_fts_device(void);
// sharedfixture.c
const char *check_shared_memory(void);
// futexfixture.c
const char *check_pi_futex(void);
const char *check_pi_futex_owner(void);
const char *check_pi_futex_contended(void);
const char *check_pi_futex_shared(void);
// signalfixture.c
const char *check_signal_masks(void);
const char *check_signal_queue(void);
const char *check_signalfd(void);
const char *check_process_signals(void);
const char *check_forked_signals(void);
const char *check_block_all(int block);
const char *check_thread_end(void);
const char *check_thread_number(void);

JNIEXPORT jstring JNICALL Java_dev_apksim_composeapp_LoaderFixture_checkLibc(JNIEnv *env, jobject self, jstring jname, jstring jdir) {
  const char *name = (*env)->GetStringUTFChars(env, jname, NULL), *dir = (*env)->GetStringUTFChars(env, jdir, NULL);
  const char *r = !strcmp(name, "uname")          ? check_uname()
                  : !strcmp(name, "statfs")       ? check_statfs(dir)
                  : !strcmp(name, "times")        ? check_times()
                  : !strcmp(name, "socketErrno")  ? check_socket_errno()
                  : !strcmp(name, "termios")      ? check_termios()
                  : !strcmp(name, "sigaltstack")  ? check_sigaltstack()
                  : !strcmp(name, "rlimits")      ? check_rlimits()
                  : !strcmp(name, "multibyte")    ? check_multibyte()
                  : !strcmp(name, "files")        ? check_files(dir)
                  : !strcmp(name, "signals")      ? check_signals()
                  : !strcmp(name, "variadics")    ? check_variadics(dir)
                  : !strcmp(name, "longCall")     ? check_long_call(env, self)
                  : !strcmp(name, "scans")        ? check_scans(dir)
                  : !strcmp(name, "wideText")     ? check_wide_text()
                  : !strcmp(name, "numbers")      ? check_numbers()
                  : !strcmp(name, "sqrtlIeee")    ? check_sqrtl_ieee()
                  : !strcmp(name, "locale")       ? check_locale()
                  : !strcmp(name, "glob")         ? check_glob(dir)
                  : !strcmp(name, "traceme")      ? check_traceme()
                  : !strcmp(name, "proc")         ? check_proc()
                  : !strcmp(name, "procLists")    ? check_proc_lists(dir)
                  : !strcmp(name, "maps4k")       ? check_page_maps("libpagefixture4k.so")
                  : !strcmp(name, "mapsMoved")    ? check_page_maps("libpagefixturenorelro.so")
                  : !strcmp(name, "procMaps")     ? check_proc_maps(dir, 0, 1)
                  : !strcmp(name, "procMapsNamed") ? check_proc_maps(dir, 1, 1)
                  : !strcmp(name, "procMapsMac")  ? check_proc_maps(dir, 1, 0)
                  : !strcmp(name, "mainTid")      ? check_main_tid()
                  : !strcmp(name, "javaNames")    ? check_java_names_last(env)
                  : !strcmp(name, "text")         ? check_text(dir)
                  : !strcmp(name, "transfers")    ? check_transfers(dir)
                  : !strcmp(name, "messages")     ? check_messages()
                  : !strcmp(name, "attributes")   ? check_attributes(dir)
                  : !strcmp(name, "pushed")       ? check_pushed(dir)
                  : !strcmp(name, "processors")   ? check_processors()
                  : !strcmp(name, "kernelFiles")  ? check_kernel_files()
                  : !strcmp(name, "ownMemory")    ? check_own_memory()
                  : !strcmp(name, "walk")         ? check_walk(dir)
                  : !strcmp(name, "fts")          ? check_fts(dir)
                  : !strcmp(name, "ftsDevice")    ? check_fts_device()
                  : !strcmp(name, "sharedMemory") ? check_shared_memory()
                  : !strcmp(name, "signalMasks")  ? check_signal_masks()
                  : !strcmp(name, "signalQueue")  ? check_signal_queue()
                  : !strcmp(name, "signalfd")     ? check_signalfd()
                  : !strcmp(name, "processSignals") ? check_process_signals()
                  : !strcmp(name, "forkedSignals") ? check_forked_signals()
                  : !strcmp(name, "blockAll")     ? check_block_all(1)
                  : !strcmp(name, "unblockAll")   ? check_block_all(0)
                  : !strcmp(name, "dlopen")       ? check_dlopen(dir)
                  : !strcmp(name, "dlopenExt")    ? check_dlopen_ext(dir)
                  : !strcmp(name, "unimplemented") ? probe_unimplemented()
                  : !strcmp(name, "deviceFiles")  ? check_device_files(dir)
                  : !strcmp(name, "folderLists")  ? check_folder_lists(dir)
                  : !strcmp(name, "asyncRuntime") ? check_async_runtime()
                  : !strcmp(name, "futex")        ? check_futex()
                  : !strcmp(name, "sleepAndRename") ? check_sleep_and_rename(dir)
                  : !strcmp(name, "vectors64") ? check_vectors64(dir)
                  : !strcmp(name, "epollPwait64") ? check_epoll_pwait64()
                  : !strcmp(name, "cookieStream") ? check_cookie_stream()
                  : !strcmp(name, "piFutex")      ? check_pi_futex()
                  : !strcmp(name, "piFutexOwner") ? check_pi_futex_owner()
                  : !strcmp(name, "piFutexContended") ? check_pi_futex_contended()
                  : !strcmp(name, "piFutexShared") ? check_pi_futex_shared()
                  : !strcmp(name, "threadEnd")    ? check_thread_end()
                  : !strcmp(name, "threadNumber") ? check_thread_number()
                  : !strcmp(name, "room")         ? check_room(dir)
                  : !strcmp(name, "memoryCalls") ? check_memory_calls()
                  : !strcmp(name, "charDevices")  ? check_char_devices()
                  : !strcmp(name, "systemLibPath") ? check_system_lib_path(dir)
                  : !strcmp(name, "unixRights")   ? check_unix_rights()
                  : !strcmp(name, "multinetworkDns") ? check_multinetwork_dns()
                  : !strcmp(name, "cpuClocks")    ? check_cpu_clocks()
                  : !strcmp(name, "newFiles")     ? check_new_files(dir)
                  : !strcmp(name, "childAlarm")   ? check_child_alarm()
                                                  : "no such check";
  (*env)->ReleaseStringUTFChars(env, jname, name);
  (*env)->ReleaseStringUTFChars(env, jdir, dir);
  return (*env)->NewStringUTF(env, r);
}
