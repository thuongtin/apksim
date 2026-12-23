// Libraries an app keeps in a folder of its own and loads by path (assets/runpath, NativeLoaderTest): librunpathuser.so
// needs librunpathpart.so, beside it, and opens librunpathlate.so, in the folder "more", by name alone. Its DT_RUNPATH
// says where they are. librunpathnone.so (NONE) is the same without one, and does not load. The others are for a class
// loader of the app's (DexLoadingTest): librunpathfirst.so is another librunpathlate.so by the name it gives itself, and
// librunpathneeds.so finds librunpathdeep.so in "more" by its DT_RUNPATH, which needs librunpathlast.so and has none.
// librunpathasks.so needs librunpathrenamed.so by its file's name, which is not the one that library gives itself.
#include <dlfcn.h>
#include <jni.h>

#ifdef PART
int runpath_part(void) { return 40; }
#elif defined(LATE)
int runpath_late(void) { return LATE; }
#elif defined(LAST)
int runpath_last(void) { return 5; }
#elif defined(DEEP)
int runpath_last(void);
int runpath_deep(void) { return 10 + runpath_last(); }
#elif defined(NEEDS)
int runpath_deep(void);
int runpath_needs(void) { return 100 + runpath_deep(); }
#elif defined(RENAMED)
int runpath_renamed(void) { return 7; }
#elif defined(ASKS)
int runpath_renamed(void);
int runpath_asks(void) { return 200 + runpath_renamed(); }
#else
int runpath_part(void);

// What FUNCTION of LIBRARY, opened by its name alone, says; -1 when either is not found.
JNIEXPORT jint JNICALL Java_dev_apksim_plugin_PluginNative_runpathSays(JNIEnv *env, jclass c, jstring library, jstring function) {
  const char *l = (*env)->GetStringUTFChars(env, library, NULL), *f = (*env)->GetStringUTFChars(env, function, NULL);
  void *opened = dlopen(l, RTLD_NOW);
  int (*say)(void) = opened ? (int (*)(void))dlsym(opened, f) : NULL;
  (*env)->ReleaseStringUTFChars(env, library, l);
  (*env)->ReleaseStringUTFChars(env, function, f);
  return say ? say() : -1;
}

// What both libraries say, added up; -1 when the second is not found.
JNIEXPORT jint JNICALL Java_dev_apksim_composeapp_RunpathFixture_answer(JNIEnv *env, jclass c) {
  void *late = dlopen("librunpathlate.so", RTLD_NOW);
  int (*said)(void) = late ? (int (*)(void))dlsym(late, "runpath_late") : NULL;
  return said ? runpath_part() + said() : -1;
}
#endif
