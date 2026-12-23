// android.os.FileObserver's native methods (dev.apksim.ShadowSimFileObserver): the kernel's inotify on Linux, and on a Mac
// the one native code gets (bionic_inotify.c), so that both hear of a file the same way.
#include <errno.h>
#include <jni.h>
#include <stdint.h>
#include <unistd.h>

#ifdef __APPLE__
void *inotify_lookup(const char *name);  // bionic_inotify.c
int inotify_reads(int fd, void *buf, size_t n, ssize_t *r);
#define A_O_CLOEXEC 02000000
static int queue(void) { return ((int (*)(int))inotify_lookup("inotify_init1"))(A_O_CLOEXEC); }
static int add(int fd, const char *path, uint32_t mask) {
  return ((int (*)(int, const char *, uint32_t))inotify_lookup("inotify_add_watch"))(fd, path, mask);
}
static void take(int fd, int wd) { ((int (*)(int, int))inotify_lookup("inotify_rm_watch"))(fd, wd); }
static ssize_t events(int fd, void *buf, size_t n) {
  ssize_t r = -1;
  while (inotify_reads(fd, buf, n, &r) && r < 0 && errno == EINTR);
  return r;
}
#else
#include <sys/inotify.h>
static int queue(void) { return inotify_init1(IN_CLOEXEC); }
static int add(int fd, const char *path, uint32_t mask) { return inotify_add_watch(fd, path, mask); }
static void take(int fd, int wd) { inotify_rm_watch(fd, wd); }
static ssize_t events(int fd, void *buf, size_t n) {
  ssize_t r;
  while ((r = read(fd, buf, n)) < 0 && errno == EINTR);
  return r;
}
#endif

JNIEXPORT jint JNICALL Java_dev_apksim_ShadowSimFileObserver_nativeQueue(JNIEnv *env, jclass c) { return queue(); }

// [path]: UTF-8 with a 0 at its end. -1: it cannot be watched.
JNIEXPORT jint JNICALL Java_dev_apksim_ShadowSimFileObserver_nativeAdd(JNIEnv *env, jclass c, jint fd, jbyteArray path, jint mask) {
  jbyte *p = (*env)->GetByteArrayElements(env, path, NULL);
  if (!p) return -1;
  int wd = add(fd, (const char *)p, (uint32_t)mask);
  (*env)->ReleaseByteArrayElements(env, path, p, JNI_ABORT);
  return wd;
}

JNIEXPORT void JNICALL Java_dev_apksim_ShadowSimFileObserver_nativeRemove(JNIEnv *env, jclass c, jint fd, jint wd) { take(fd, wd); }

// Waits for events and puts whole ones, as struct inotify_event, in [into]: how many bytes, -1 when there will be none.
JNIEXPORT jint JNICALL Java_dev_apksim_ShadowSimFileObserver_nativeRead(JNIEnv *env, jclass c, jint fd, jbyteArray into) {
  char buf[8192];
  jsize room = (*env)->GetArrayLength(env, into);
  ssize_t n = events(fd, buf, (size_t)room < sizeof buf ? (size_t)room : sizeof buf);
  if (n > 0) (*env)->SetByteArrayRegion(env, into, 0, (jsize)n, (const jbyte *)buf);
  return (jint)n;
}
