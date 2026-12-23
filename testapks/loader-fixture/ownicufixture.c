// A plugin with an ICU of its own under the device's names (assets/ownicu, DexLoadingTest.itsOwnIcuComesBeforeTheDevices):
// libownicu.so needs libicuuc.so and opens libicui18n.so by name, and both must be the two beside it. Their functions
// have the device's names too, version included, and answer what ICU's never do.
#include <dlfcn.h>
#include <jni.h>
#include <stdint.h>
#include <stdio.h>

int32_t u_digit_78(int32_t c, int8_t radix);
#ifdef UC
int32_t u_digit_78(int32_t c, int8_t radix) { return 40; }
#elif defined(I18N)
int32_t ucol_countAvailable_78(void) { return 2; }
#else
// The system property ownicu.answers gets what the two said, "40 2" when both are the plugin's own, and whether a
// function neither has is found through the plugin's libicui18n.so and through this library, which needs libicuuc.so.
JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *reserved) {
  void *i18n = dlopen("libicui18n.so", RTLD_NOW);
  int32_t (*count)(void) = i18n ? (int32_t (*)(void))dlsym(i18n, "ucol_countAvailable_78") : NULL;
  void *self = dlopen("libownicu.so", RTLD_NOW);
  char said[60];
  snprintf(said, sizeof said, "%d %d %d %d", u_digit_78('7', 10), count ? count() : -1, i18n && dlsym(i18n, "u_foldCase_78"),
           self && dlsym(self, "u_foldCase_78"));
  JNIEnv *env;
  if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
  jclass system = (*env)->FindClass(env, "java/lang/System");
  jmethodID set = (*env)->GetStaticMethodID(env, system, "setProperty", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;");
  (*env)->CallStaticObjectMethod(env, system, set, (*env)->NewStringUTF(env, "ownicu.answers"), (*env)->NewStringUTF(env, said));
  return JNI_VERSION_1_6;
}
#endif
