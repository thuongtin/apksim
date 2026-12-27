// For native-cpuclock-check.c, put into that process only (DYLD_INSERT_LIBRARIES): thread ids as a Mac has them after
// days up, past 2^28, without waiting for them. CPUCLOCK_LOW_THREAD names one id below that for which a thread is said
// to live, as one older than the count's passing 2^28 would.
#include <errno.h>
#include <libproc.h>
#include <pthread.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#define HIGH (1ULL << 28)

static int high_threadid(pthread_t t, uint64_t *id) {
  int r = pthread_threadid_np(t, id);
  if (!r) *id += HIGH;
  return r;
}
static int high_pidinfo(int pid, int flavor, uint64_t arg, void *buffer, int size) {
  if (flavor == PROC_PIDTHREADID64INFO) {
    const char *low = getenv("CPUCLOCK_LOW_THREAD");
    if (low && arg == strtoull(low, NULL, 10)) return memset(buffer, 0, (size_t)size), size;
    if (arg < HIGH) return errno = ESRCH, 0;
    arg -= HIGH;
  }
  return proc_pidinfo(pid, flavor, arg, buffer, size);
}
__attribute__((used, section("__DATA,__interpose"))) static const struct { const void *replacement, *original; } interposed[] = {
  {(const void *)high_threadid, (const void *)pthread_threadid_np},
  {(const void *)high_pidinfo, (const void *)proc_pidinfo},
};
