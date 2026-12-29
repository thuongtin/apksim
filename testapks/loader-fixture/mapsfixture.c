// libmapsfixture.so: /proc/self/maps as an app's native code reads it, against what the process knows of its own memory.
// On a Mac the file is there with --proc-maps (native/devicepaths.c, "The memory map"). ProcMapsTest and ProcMapsForkTest run it.
#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <link.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/syscall.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

#define MAPS "/proc/self/maps"
typedef struct { uintptr_t lo, hi; char prot[5]; unsigned long offset, inode; char name[1024]; } Line;
typedef struct { Line *line; int n; } Map;
static char err[600];

// apksim's dladdr and dl_iterate_phdr give a library's name alone, its maps lines the file's path, which can be opened.
static const char *base_name(const char *path) {
  const char *slash = strrchr(path, '/');
  return slash ? slash + 1 : path;
}
#define FAIL(...) do { snprintf(err, sizeof err, __VA_ARGS__); return err; } while (0)

// A system call of the library's own, as code that goes round libc makes it.
static long own_openat(const char *path) {
#ifdef __aarch64__
  register long x8 __asm__("x8") = SYS_openat, x0 __asm__("x0") = AT_FDCWD, x1 __asm__("x1") = (long)path, x2 __asm__("x2") = O_RDONLY | O_CLOEXEC;
  __asm__ volatile("svc #0" : "+r"(x0) : "r"(x8), "r"(x1), "r"(x2) : "memory", "cc");
  return x0;
#else
  long fd = syscall(SYS_openat, AT_FDCWD, path, O_RDONLY | O_CLOEXEC);
  return fd < 0 ? -errno : fd;
#endif
}
static char *read_all(int fd, size_t piece) {
  size_t size = 1 << 16, n = 0;
  char *t = malloc(size);
  for (ssize_t r; (r = read(fd, t + n, piece)) > 0;) {
    n += (size_t)r;
    if (size - n <= piece) t = realloc(t, size *= 2);
  }
  close(fd);
  t[n] = 0;
  return t;
}
static const char *parse(char *text, Map *m) {
  int size = 0;
  m->line = NULL, m->n = 0;
  for (char *s = text, *e; *s; s = e + 1) {
    if (!(e = strchr(s, '\n'))) FAIL("the last line has no end: %s", s);
    *e = 0;
    if (m->n == size) m->line = realloc(m->line, (size_t)(size = size ? size * 2 : 1024) * sizeof(Line));
    Line *l = &m->line[m->n];
    unsigned major, minor;
    int at = 0;
    l->name[0] = 0;
    if (sscanf(s, "%lx-%lx %4s %lx %x:%x %lu%n", &l->lo, &l->hi, l->prot, &l->offset, &major, &minor, &l->inode, &at) != 7) FAIL("not a line: %s", s);
    snprintf(l->name, sizeof l->name, "%s", s + at + strspn(s + at, " "));
    if (l->name[0] && at + (int)strspn(s + at, " ") != 73) FAIL("the name is not in column 73: %s", s);
    if (strspn(l->prot, "r-") < 1 || !strchr("w-", l->prot[1]) || !strchr("x-", l->prot[2]) || !strchr("ps", l->prot[3])) FAIL("protection: %s", s);
    if (l->lo >= l->hi || (l->lo | l->hi | l->offset) & 4095 || (m->n && l->lo < l[-1].hi)) FAIL("out of order, or no pages: %s", s);
    m->n++;
  }
  return m->n > 10 ? NULL : "hardly a line";
}
static const Line *line_of(const Map *m, const void *p) {
  for (int i = 0; i < m->n; i++) if ((uintptr_t)p >= m->line[i].lo && (uintptr_t)p < m->line[i].hi) return &m->line[i];
  return NULL;
}
static const char *now(Map *m) {
  int fd = open(MAPS, O_RDONLY);
  if (fd < 0) FAIL("open: errno %d", errno);
  char *t = read_all(fd, 65536);
  const char *e = parse(t, m);
  free(t);
  return e;
}

typedef struct { const Map *m; int libraries, segments; const char *bad; } Seen;
static int library(struct dl_phdr_info *i, size_t size, void *data) {
  Seen *s = data;
  s->libraries++;
  for (int k = 0; k < i->dlpi_phnum; k++) {
    const ElfW(Phdr) *p = &i->dlpi_phdr[k];
    if (p->p_type != PT_LOAD || !p->p_filesz) continue;
    uintptr_t at = i->dlpi_addr + p->p_vaddr;
    const Line *l = line_of(s->m, (void *)at);
    if (!l || strcmp(base_name(l->name), base_name(i->dlpi_name)) || l->offset + (at - l->lo) != p->p_offset || !l->inode) {
      snprintf(err, sizeof err, "%s: segment %d at %lx, offset %lx, is in %lx-%lx %s %lx %lu %s", i->dlpi_name, k, at, (long)p->p_offset, l ? l->lo : 0, l ? l->hi : 0,
               l ? l->prot : "", l ? l->offset : 0, l ? l->inode : 0, l ? l->name : "no line");
      s->bad = err;
      return 1;
    }
    if (!p->p_offset && memcmp((void *)l->lo, "\177ELF", 4)) return s->bad = "the first segment is no ELF header", 1;
    s->segments++;
  }
  return 0;
}
static int data = 1;

static const char *check(void) {
  Map m;
  const char *e;
  // The same through a system call of its own in pieces of 7 bytes, open and stdio.
  long fd = own_openat(MAPS);
  if (fd < 0) FAIL("svc openat: %ld", fd);
  char *t = read_all((int)fd, 7);
  if ((e = parse(t, &m))) return e;
  int by_svc = m.n;
  free(t), free(m.line);
  FILE *f = fopen(MAPS, "r");
  if (!f) FAIL("fopen: errno %d", errno);
  char line[2048];
  int by_stdio = 0;
  while (fgets(line, sizeof line, f)) by_stdio++;
  fclose(f);
  if (by_stdio < by_svc * 9 / 10 || by_stdio > by_svc * 11 / 10) FAIL("%d lines by a system call, %d by stdio", by_svc, by_stdio);
  // One open file is one moment: read again from its start it says the same.
  fd = open(MAPS, O_RDONLY);
  char a[4096], b[4096];
  void *later = mmap(NULL, 1 << 20, PROT_READ, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
  ssize_t n = read((int)fd, a, sizeof a), again = lseek((int)fd, 0, SEEK_SET) ? -1 : read((int)fd, b, sizeof b);
  close((int)fd);
  munmap(later, 1 << 20);
  if (n <= 0 || n != again || memcmp(a, b, (size_t)n)) FAIL("read twice: %zd and %zd bytes", n, again);

  // Every library is where dl_iterate_phdr says, by its name; this one's code can run and its data be written.
  if ((e = now(&m))) return e;
  Seen s = {&m, 0, 0, NULL};
  dl_iterate_phdr(library, &s);
  if (s.bad) return s.bad;
  Dl_info self;
  if (!dladdr((void *)check, &self)) FAIL("dladdr");
  const Line *code = line_of(&m, (void *)check), *own = line_of(&m, &data);
  if (!code || strcmp(code->prot, "r-xp") || strcmp(base_name(code->name), base_name(self.dli_fname))) FAIL("the code: %s %s", code ? code->prot : "none", code ? code->name : "");
  if (!own || strcmp(own->prot, "rw-p")) FAIL("the data: %s", own ? own->prot : "none");
  free(m.line);

  // Protections are those of the moment it is opened.
  size_t page = (size_t)sysconf(_SC_PAGESIZE);
  char *p = mmap(NULL, 3 * page, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
  static const struct { int prot; const char *text; } prots[] = {{PROT_NONE, "---p"}, {PROT_READ, "r--p"}, {PROT_READ | PROT_WRITE, "rw-p"}, {PROT_READ | PROT_EXEC, "r-xp"}};
  for (int i = 0; i < 4; i++) {
    if (mprotect(p + page, page, prots[i].prot)) FAIL("mprotect: errno %d", errno);
    if ((e = now(&m))) return e;
    const Line *l = line_of(&m, p + page);
    if (!l || strcmp(l->prot, prots[i].text) || l->name[0]) FAIL("memory of protection %s: %s %s", prots[i].text, l ? l->prot : "none", l ? l->name : "");
    if (i && (l->lo != (uintptr_t)p + page || l->hi != l->lo + page)) FAIL("one page of protection %s: %lx-%lx", prots[i].text, l->lo, l->hi);
    free(m.line);
  }
  munmap(p, 3 * page);
  if ((e = now(&m))) return e;
  free(m.line);
  if (open(MAPS, O_RDWR) >= 0) FAIL("opened to be written");
  snprintf(err, sizeof err, "ok: %d libraries, %d segments", s.libraries, s.segments);
  return err;
}

// A child forked while another thread reads its map reads its own at once: it does not wait for that thread, which it
// does not have.
static atomic_int reading, stop_reading;
static void drain(const char *path) {
  char b[4096];
  int fd = open(path, O_RDONLY);
  if (fd < 0) return;
  while (read(fd, b, sizeof b) > 0) {}
  close(fd);
}
static void *keep_reading(void *unused) {
  (void)unused;
  while (!atomic_load(&stop_reading)) {
    atomic_store(&reading, 1);
    drain("/proc/self/smaps");
  }
  return NULL;
}
static long now_ms(void) {
  struct timespec t;
  clock_gettime(CLOCK_MONOTONIC, &t);
  return t.tv_sec * 1000 + t.tv_nsec / 1000000;
}
static const char *forked(void) {
  pthread_t reader;
  atomic_store(&reading, 0), atomic_store(&stop_reading, 0);
  if (pthread_create(&reader, NULL, keep_reading, NULL)) FAIL("no thread");
  while (!atomic_load(&reading)) usleep(1000);
  const char *bad = NULL;
  int children = 0;
  for (; children < 16 && !bad; children++) {
    usleep(3000 + 1000 * (children % 7));  // at a different place in the other thread's reading each time
    pid_t child = fork();
    if (!child) {
      alarm(30);
      long from = now_ms();
      drain(MAPS);
      _exit(now_ms() - from < 1500 ? 0 : 1);
    }
    int status = 0;
    if (child < 0 || waitpid(child, &status, 0) != child) bad = "no child";
    else if (!WIFEXITED(status) || WEXITSTATUS(status)) bad = "waited for the parent's reader";
  }
  atomic_store(&stop_reading, 1);
  pthread_join(reader, NULL);
  if (bad) FAIL("child %d: %s", children, bad);
  snprintf(err, sizeof err, "ok: %d children", children);
  return err;
}

JNIEXPORT jstring JNICALL Java_dev_apksim_composeapp_MapsFixture_forked(JNIEnv *env, jobject self) {
  (void)self;
  return (*env)->NewStringUTF(env, forked());
}

JNIEXPORT jstring JNICALL Java_dev_apksim_composeapp_MapsFixture_check(JNIEnv *env, jobject self) {
  (void)self;
  return (*env)->NewStringUTF(env, check());
}
