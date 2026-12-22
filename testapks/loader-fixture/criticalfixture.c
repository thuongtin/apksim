// @CriticalNative methods (CriticalFixture.kt): ART calls these with the arguments alone, no JNIEnv* and no class. A
// large video app's native code writes through its first argument, a pointer; called as JNI calls, that was the class,
// whose header it zeroed, and the next garbage collection crashed.
#include <jni.h>
#include <stdint.h>

#define FIXTURE(name) Java_dev_apksim_composeapp_CriticalFixture_##name

// Found by name.
JNIEXPORT jlong JNICALL FIXTURE(cell)(void) {
  static jlong cell;
  return (jlong)(uintptr_t)&cell;
}
JNIEXPORT void JNICALL FIXTURE(store)(jlong cell, jlong value) { *(jlong *)(uintptr_t)cell = value; }
JNIEXPORT jlong JNICALL FIXTURE(load)(jlong cell) { return *(jlong *)(uintptr_t)cell; }

// Registered in JNI_OnLoad. Each argument has its own weight, so one in another's place changes the sum.
static jint six(jint a, jlong b, jint c, jlong d, jint e, jlong f) { return (jint)(a + 10 * b + 100 * c + 1000 * d + 10000 * e + 100000 * f); }

// Two more integers than six fit in the registers env and the class would take on arm64 (x86_64: none more).
static jlong eight(jint a, jint b, jint c, jint d, jint e, jint f, jbyte g, jshort h) {
  return a + 10LL * b + 100LL * c + 1000LL * d + 10000LL * e + 100000LL * f + 1000000LL * g + 10000000LL * h;
}

// Integers and floating point values of every size, both past their registers.
static jdouble mixed(jbyte a, jdouble p, jshort b, jfloat q, jchar c, jdouble r, jboolean d, jfloat s, jint e, jdouble t, jlong f, jfloat u, jbyte g,
                     jdouble v, jshort h, jfloat w, jint i, jfloat x, jbyte j, jdouble y, jlong k) {
  jlong integers = a + 2LL * b + 3LL * c + 5LL * d + 7LL * e + 11LL * f + 13LL * g + 17LL * h + 19LL * i + 23LL * j + 29LL * k;
  return (double)integers + (p + 2 * q + 3 * r + 5 * s + 7 * t + 11 * u + 13 * v + 17 * w + 19 * x + 23 * y) / 1024;
}

static jfloat half(jfloat x) { return x / 2; }
static jboolean negative(jint x) { return x < 0; }

// Not annotated: called as JNI calls.
static jint ordinary(JNIEnv *env, jclass c, jint x) { return (*env)->GetVersion(env) >= JNI_VERSION_1_6 && c ? x + 1 : -1; }

JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *reserved) {
  JNIEnv *env;
  if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
  // No code has used this class yet: registering must neither miss its annotations nor run its static initializer.
  jclass c = (*env)->FindClass(env, "dev/apksim/composeapp/CriticalMethods");
  if (!c) return JNI_ERR;
  const JNINativeMethod methods[] = {
      {"six", "(IJIJIJ)I", (void *)six},
      {"eight", "(IIIIIIBS)J", (void *)eight},
      {"mixed", "(BDSFCDZFIDJFBDSFIFBDJ)D", (void *)mixed},
      {"half", "(F)F", (void *)half},
      {"negative", "(I)Z", (void *)negative},
      {"ordinary", "(I)I", (void *)ordinary},
  };
  return (*env)->RegisterNatives(env, c, methods, sizeof methods / sizeof *methods) == JNI_OK ? JNI_VERSION_1_6 : JNI_ERR;
}
