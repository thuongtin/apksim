// The :plugin module's native libraries (testapks/composeapp/plugin), which DexLoadingTest's loaded code loads from its
// own class loader's library path: libpluginfixture.so, and (PART) the library it needs, which has the name of one of
// the test app's own on purpose (libonloadgrand.so): a loader's libraries need each other, not the app's of that name.
#include <android/dlext.h>
#include <dlfcn.h>
#include <jni.h>
#include <stdio.h>

#ifdef PART
int plugin_part(void) { return 40; }

// Opens libpluginfixture.so from a descriptor, by the name such callers give it, and has it open another by name alone.
JNIEXPORT jstring JNICALL Java_dev_apksim_plugin_PluginNative_depOpensThrough(JNIEnv *env, jclass c, jint fd, jstring name) {
  char by[32];
  snprintf(by, sizeof by, "/proc/self/fd/%d", fd);
  android_dlextinfo info = {.flags = ANDROID_DLEXT_USE_LIBRARY_FD, .library_fd = fd};
  void *library = android_dlopen_ext(by, RTLD_NOW, &info);
  void *(*open)(const char *) = library ? (void *(*)(const char *))dlsym(library, "plugin_open") : NULL;
  if (!open) return (*env)->NewStringUTF(env, dlerror());
  const char *n = (*env)->GetStringUTFChars(env, name, NULL);
  void *found = open(n);
  (*env)->ReleaseStringUTFChars(env, name, n);
  return found ? NULL : (*env)->NewStringUTF(env, dlerror());
}

JNIEXPORT jint JNICALL Java_dev_apksim_plugin_PluginNative_depAnswer(JNIEnv *env, jclass c) { return plugin_part(); }
#else
int plugin_part(void);

void *plugin_open(const char *name) {
  void *volatile found = dlopen(name, RTLD_NOW);  // no tail call: dlopen looks at who called it
  return found;
}

static int loads;

JNIEXPORT jint JNICALL Java_dev_apksim_plugin_PluginNative_answer(JNIEnv *env, jclass c) { return plugin_part() + 2; }

JNIEXPORT jint JNICALL Java_dev_apksim_plugin_PluginNative_loads(JNIEnv *env, jclass c) { return loads; }

static jint registered(JNIEnv *env, jclass c, jint n) { return n * 2; }

// As most JNI libraries start: a class of the loader that loads the library, found by name, and its natives registered.
JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *reserved) {
  JNIEnv *env;
  loads++;
  if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
  jclass c = (*env)->FindClass(env, "dev/apksim/plugin/PluginNative");
  if (!c) return JNI_ERR;
  JNINativeMethod m = {"registered", "(I)I", (void *)registered};
  return (*env)->RegisterNatives(env, c, &m, 1) == JNI_OK ? JNI_VERSION_1_6 : JNI_ERR;
}
#endif
