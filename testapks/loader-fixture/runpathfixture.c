// Libraries an app keeps in a folder of its own and loads by path (assets/runpath, NativeLoaderTest): librunpathuser.so
// needs librunpathpart.so, beside it, and opens librunpathlate.so, in the folder "more", by name alone. Its DT_RUNPATH
// says where they are. librunpathnone.so (NONE) is the same without one, and does not load.
#include <dlfcn.h>
#include <jni.h>

#ifdef PART
int runpath_part(void) { return 40; }
#elif defined(LATE)
int runpath_late(void) { return 2; }
#else
int runpath_part(void);

// What both libraries say, added up; -1 when the second is not found.
JNIEXPORT jint JNICALL Java_dev_apksim_composeapp_RunpathFixture_answer(JNIEnv *env, jclass c) {
  void *late = dlopen("librunpathlate.so", RTLD_NOW);
  int (*said)(void) = late ? (int (*)(void))dlsym(late, "runpath_late") : NULL;
  return said ? runpath_part() + said() : -1;
}
#endif
