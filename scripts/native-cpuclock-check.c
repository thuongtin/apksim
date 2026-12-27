// The shim's CPU clocks of a thread whose id does not fit the clock's number (native/bionic.c), with such ids from
// native-highthreadids.c. Run by native-loader-check.sh:
//   DYLD_INSERT_LIBRARIES=libdevicepaths.dylib:highthreadids.dylib cpuclock-check libelfloader.dylib
#include <dlfcn.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <time.h>
#include <unistd.h>

#define CHECK(expr) do { if (!(expr)) { fprintf(stderr, "failed, line %d: %s (guest errno %d)\n", __LINE__, #expr, *location()); exit(1); } } while (0)
enum { LOW = 100000, ROOM = 1 << 28, CHURN = 5000, TOGETHER = 16 };

static int (*clock_of)(pthread_t, int *);
static int (*read_clock)(int, struct timespec *);
static int (*thread_number)(void);
static int *(*location)(void);

static long long ns(int id) {
  struct timespec t;
  return read_clock(id, &t) ? -1 : t.tv_sec * 1000000000LL + t.tv_nsec;
}
static long long own_ns(void) {
  struct timespec t;
  clock_gettime(CLOCK_THREAD_CPUTIME_ID, &t);
  return t.tv_sec * 1000000000LL + t.tv_nsec;
}
static int number_in(int id) { return ~(id >> 3); }
// A join may return a moment before the kernel has done with the thread.
static int gone(int id) {
  for (int i = 0; i < 100 && ns(id) != -1; i++) usleep(10000);
  *location() = 0;
  return ns(id) == -1 && *location() == 22;  // Android's EINVAL
}

typedef struct { _Atomic int stage; int tid; long burn; } Worker;
static void *work(void *p) {
  Worker *w = p;
  w->tid = thread_number();
  while (own_ns() < w->burn);
  w->stage = 1;
  while (w->stage == 1) usleep(1000);
  return NULL;
}
static pthread_t start(Worker *w, long burn) {
  pthread_t t;
  *w = (Worker){.burn = burn};
  CHECK(!pthread_create(&t, NULL, work, w));
  while (!w->stage) usleep(100);
  return t;
}
static void stop(Worker *w, pthread_t t) {
  w->stage = 2;
  CHECK(!pthread_join(t, NULL));
}

static pthread_t together[TOGETHER];
static int seen[TOGETHER][TOGETHER];
static _Atomic int go, done;
static void *ask_for_all(void *p) {
  long me = (long)p;
  while (!go) usleep(100);
  for (int i = 0; i < TOGETHER; i++) CHECK(!clock_of(together[i], &seen[me][i]));
  done++;
  while (go == 1) usleep(1000);
  return NULL;
}

int main(int argc, char **argv) {
  if (argc != 2) return 2;
  void *lib = dlopen(argv[1], RTLD_NOW | RTLD_LOCAL);
  if (!lib) { fprintf(stderr, "%s\n", dlerror()); return 2; }
  void *(*lookup)(const char *) = dlsym(lib, "bionic_lookup");
  if (!lookup) return 2;
  location = lookup("__errno");
  clock_of = lookup("pthread_getcpuclockid");
  read_clock = lookup("clock_gettime");
  thread_number = lookup("gettid");
  if (!location || !clock_of || !read_clock || !thread_number) return 2;

  Worker busy, idle;
  pthread_t a = start(&busy, 40000000), b = start(&idle, 0);
  CHECK(busy.tid >= ROOM);  // the interposed ids are in place
  int first, again, second;
  int r = clock_of(a, &first);
  if (r) { fprintf(stderr, "failed: no clock for thread %d: %d\n", busy.tid, r); return 1; }
  CHECK(first < 0 && (first & 7) == 6);
  CHECK(number_in(first) >= LOW && number_in(first) < ROOM);
  CHECK(number_in(first) != atoi(getenv("CPUCLOCK_LOW_THREAD")));  // a live thread's own number
  CHECK(!clock_of(a, &again) && again == first);
  CHECK(!clock_of(b, &second) && second != first);
  CHECK(ns(first) >= 39000000 && ns(second) >= 0 && ns(second) < 20000000);
  CHECK(ns((first & ~3) | 1) >= 0 && ns((first & ~3) | 1) <= ns(first) + 20000000);  // user time alone
  stop(&busy, a);
  CHECK(gone(first));

  int mine;
  CHECK(!clock_of(pthread_self(), &mine));
  long long before = own_ns(), own = ns(mine), after = own_ns();
  CHECK(own >= before && own <= after);

  // More threads than the table holds, one after another: an ended thread's place is taken again, its clock is not.
  int last = 0;
  for (int i = 0; i < CHURN; i++) {
    Worker w;
    pthread_t t = start(&w, 0);
    int id;
    CHECK(!clock_of(t, &id) && id != first && id != last && ns(id) >= 0);
    stop(&w, t);
    last = id;
  }
  CHECK(gone(first) && gone(last));
  CHECK(!clock_of(b, &again) && again == second && ns(second) >= 0);
  stop(&idle, b);

  for (long i = 0; i < TOGETHER; i++) CHECK(!pthread_create(&together[i], NULL, ask_for_all, (void *)i));
  go = 1;
  while (done < TOGETHER) usleep(1000);
  for (int i = 0; i < TOGETHER; i++)
    for (int j = 0; j < TOGETHER; j++) CHECK(seen[i][j] == seen[0][j] && (j == 0 || seen[0][j] != seen[0][j - 1]));
  go = 2;
  for (int i = 0; i < TOGETHER; i++) CHECK(!pthread_join(together[i], NULL));
  puts("ok: CPU clocks of threads whose ids do not fit a clock's number");
}
