// The app's own exception, kept over a call of Java that apksim makes inside a function of the NDK. On a device these
// functions (ATrace_*, ALooper_forThread, AAssetManager_open, ANativeWindow_*) are C++ and call no Java, so a JNI method
// may use one with an exception pending, tidying up before it returns, and its caller gets the exception. Here they
// call Java, which must not be done with one pending: hold() takes it off the thread first, and let_go() throws it
// again once what the call itself threw is cleared.
#pragma once
#include <jni.h>

// Through [jni], the JVM's function table, for code that keeps off the thread's own (native.md, `jni_orig`).
static inline jthrowable hold_by(const struct JNINativeInterface_ *jni, JNIEnv *env) {
  jthrowable app = jni->ExceptionOccurred(env);
  if (app) jni->ExceptionClear(env);
  return app;
}
static inline void let_go_by(const struct JNINativeInterface_ *jni, JNIEnv *env, jthrowable app) {
  if (!app) return;
  jni->Throw(env, app);
  jni->DeleteLocalRef(env, app);
}

static inline jthrowable hold(JNIEnv *env) { return env ? hold_by(*env, env) : NULL; }
static inline void let_go(JNIEnv *env, jthrowable app) {
  if (app) let_go_by(*env, env, app);
}
