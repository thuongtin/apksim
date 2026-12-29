// Calls into Java from threads that are not Java's: a native library's own, or one apksim made for it.
//
// A thread attached to the JVM has to be detached as it ends, or its java.lang.Thread stays for good. On a Mac the
// destructor of a pthread key is too late: HotSpot finds its thread through thread-local storage, which is gone by then,
// and DetachCurrentThread does nothing. A thread-local destructor (_tlv_atexit) still has it. It runs before any pthread
// key's destructor, and the app's may use a JNIEnv it kept, so those are run first (bionic.c).
#ifndef APKSIM_JAVATHREAD_H
#define APKSIM_JAVATHREAD_H

#include <jni.h>
#include <pthread.h>

static void java_detach(void *vm) { (*(JavaVM *)vm)->DetachCurrentThread((JavaVM *)vm); }
#ifdef __APPLE__
extern void _tlv_atexit(void (*fn)(void *), void *arg);
void bionic_run_key_destructors(void);
static inline void java_run_app_destructors(void) { bionic_run_key_destructors(); }
// Registered once a thread: an app may detach a thread apksim attached, again and again, and each next call attaches it.
static __thread int java_ends;
static void java_detach_last(void *vm) {
  java_run_app_destructors();  // java_ends still set: one of theirs that calls in again registers nothing more
  java_ends = 0;
  java_detach(vm);
}
static void java_detach_at_end(JavaVM *vm) {
  if (java_ends) return;
  java_ends = 1;
  _tlv_atexit(java_detach_last, vm);
}
#else
// Linux's thread-local storage lasts through the destructors of pthread keys, where the detach is one of them.
static inline void java_run_app_destructors(void) {}
static pthread_key_t java_key;
static pthread_once_t java_once = PTHREAD_ONCE_INIT;
static void java_make_key(void) { pthread_key_create(&java_key, java_detach); }
static void java_detach_at_end(JavaVM *vm) {
  pthread_once(&java_once, java_make_key);
  pthread_setspecific(java_key, vm);
}
#endif

// This thread's env: attached as a daemon if it was not, until it ends.
static inline JNIEnv *java_env(JavaVM *vm) {
  JNIEnv *env = NULL;
  if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) == JNI_OK) return env;
  if ((*vm)->AttachCurrentThreadAsDaemon(vm, (void **)&env, NULL) != JNI_OK) return NULL;
  java_detach_at_end(vm);
  return env;
}

// A call of the app's into the NDK leaves its pending exception alone, as on a device where the call never reaches Java:
// java_hold sets it aside for apksim's own calls, java_throw_again puts it back.
static inline jthrowable java_hold(JavaVM *vm) {
  JNIEnv *env = vm ? java_env(vm) : NULL;
  jthrowable held = env ? (*env)->ExceptionOccurred(env) : NULL;
  if (held) (*env)->ExceptionClear(env);
  return held;
}
static inline void java_throw_again(JavaVM *vm, jthrowable held) {
  JNIEnv *env = held ? java_env(vm) : NULL;
  if (!env) return;
  (*env)->Throw(env, held);
  (*env)->DeleteLocalRef(env, held);
}

#endif
