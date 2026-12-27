// Run with libdevicepaths on macOS, with an empty folder to stand for the slot's sdcard. A test run maps no shared
// storage, so the fixture APK cannot see this: the mapping is turned on here by the call DevicePaths.map makes.
#include <dlfcn.h>
#include <fcntl.h>
#include <jni.h>
#include <stdio.h>
#include <sys/stat.h>
#include <unistd.h>

static jmethodID no_method(JNIEnv *e, jclass c, const char *n, const char *s) { (void)e, (void)c, (void)n, (void)s; return NULL; }
static jboolean no_exception(JNIEnv *e) { (void)e; return JNI_FALSE; }
static const char *chars(JNIEnv *e, jstring s, jboolean *copy) { (void)e, (void)copy; return (const char *)s; }
static void release(JNIEnv *e, jstring s, const char *c) { (void)e, (void)s, (void)c; }

int main(int argc, char **argv) {
  if (argc != 2) return 2;
  jboolean (*map)(JNIEnv *, jclass, jstring, jstring) = dlsym(RTLD_DEFAULT, "Java_dev_apksim_DevicePaths_nativeMap");
  struct JNINativeInterface_ table = {.GetStaticMethodID = no_method, .ExceptionCheck = no_exception,
      .GetStringUTFChars = chars, .ReleaseStringUTFChars = release};
  JNIEnv env = &table;
  if (!map || !map(&env, NULL, (jstring)argv[1], NULL)) {
    fprintf(stderr, "libdevicepaths did not take the folder\n");
    return 1;
  }
  char host[1024];
  snprintf(host, sizeof host, "%s/node", argv[1]);
  struct stat s;
  if (mkfifoat(AT_FDCWD, "/sdcard/node", 0600) || stat(host, &s) || !S_ISFIFO(s.st_mode)) {
    perror("mkfifoat at a device path");
    return 1;
  }
  unlink(host);
  puts("a FIFO at a device path was made in the slot's folder");
  return 0;
}
