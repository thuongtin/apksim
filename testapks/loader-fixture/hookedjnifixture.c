// An app that puts a JNI function table of its own on a thread, as the JNI monitor of a large messaging app does: its
// variadic functions take their arguments as Android passes them and forward to the table it found there. ART calls
// none of them for its own work (FindClass, ATrace), so neither may apksim, whose C code is compiled for the host's
// calling convention: macOS passes variadic arguments on the stack, where these functions do not look.
#include <android/trace.h>
#include <jni.h>
#include <stdarg.h>

static const struct JNINativeInterface *saved;
static int hooked_calls, found, echoed, after_find, traced, after_trace;

static jobject hooked_call_static_object(JNIEnv *env, jclass c, jmethodID m, ...) {
  hooked_calls++;
  va_list args;
  va_start(args, m);
  jobject r = saved->CallStaticObjectMethodV(env, c, m, args);
  va_end(args);
  return r;
}

static void hooked_call_static_void(JNIEnv *env, jclass c, jmethodID m, ...) {
  hooked_calls++;
  va_list args;
  va_start(args, m);
  saved->CallStaticVoidMethodV(env, c, m, args);
  va_end(args);
}

JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *reserved) {
  static struct JNINativeInterface hooked;
  JNIEnv *env;
  if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
  saved = *env;
  hooked = *saved;
  hooked.CallStaticObjectMethod = hooked_call_static_object;
  hooked.CallStaticVoidMethod = hooked_call_static_void;
  *env = &hooked;

  jclass c = (*env)->FindClass(env, "dev/apksim/composeapp/HookedJniFixture");
  found = c != NULL;
  after_find = hooked_calls;
  // With a trace running (the test starts one) each of these reaches Java.
  traced = ATrace_isEnabled();
  ATrace_beginSection("hooked");
  ATrace_beginAsyncSection("hooked", 7);
  ATrace_setCounter("hooked", 1LL << 40);
  ATrace_endAsyncSection("hooked", 7);
  ATrace_endSection();
  after_trace = hooked_calls;
  // The library's own call goes through its table, with its arguments.
  if (c) {
    jmethodID echo = (*env)->GetStaticMethodID(env, c, "echo", "(Ljava/lang/String;)Ljava/lang/String;");
    jstring s = (*env)->NewStringUTF(env, "through the hook");
    jobject back = echo ? (*env)->CallStaticObjectMethod(env, c, echo, s) : NULL;
    echoed = back && (*env)->IsSameObject(env, back, s) && hooked_calls == after_trace + 1;
  }

  *env = saved;  // the thread is the test's
  return JNI_VERSION_1_6;
}

// Whether a trace was on for the calls above: without one they prove nothing.
JNIEXPORT jboolean JNICALL Java_dev_apksim_composeapp_HookedJniFixture_traced(JNIEnv *env, jclass c) { return traced != 0; }

// 0, or which step was wrong.
JNIEXPORT jint JNICALL Java_dev_apksim_composeapp_HookedJniFixture_check(JNIEnv *env, jclass c) {
  if (!found) return 1;
  if (after_find) return 2;
  if (after_trace != after_find) return 3;
  return echoed ? 0 : 4;
}
