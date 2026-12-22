// @CriticalNative: ART calls such a static native method with its (primitive) arguments alone, where the JVM always puts
// JNIEnv* and the class first. ClassTranslator marks one with ACC_STRICT, which means nothing on a native method, and
// both JNI bridges (jnibridge.c, linux/jnibridge_linux.c) ask here which methods of a RegisterNatives are marked.
#pragma once
#include <jni.h>
#include <jvmti.h>
#include <stdlib.h>
#include <string.h>

#define CRITICAL_MODIFIERS (0x0008 | 0x0100 | 0x0800)  // static native strictfp

// The arguments and the result are primitive: ART takes no others, and most classes' natives need no look at the class.
static int critical_signature(const char *sig) { return sig && !strpbrk(sig, "L["); }

// One byte for each of the n methods, 1 for a critical one, for the caller to free; NULL when there is none. link is
// ElfLoader.link, for a class no code has used yet: JVMTI lists the methods of a linked class only, and JNI's own way to
// a method's id would run the class's static initializer, which ART's RegisterNatives does not.
static char *critical_methods(JNIEnv *env, jvmtiEnv *jvmti, jclass elf_loader, jmethodID link, jclass c, const JNINativeMethod *methods, jint n) {
  int candidates = 0;
  for (jint i = 0; i < n; i++) candidates += critical_signature(methods[i].signature);
  if (!candidates || !jvmti || !link || !c) return NULL;
  jint count = 0;
  jmethodID *ids = NULL;
  jvmtiError e = (*jvmti)->GetClassMethods(jvmti, c, &count, &ids);
  if (e == JVMTI_ERROR_CLASS_NOT_PREPARED) {
    (*env)->CallStaticVoidMethodA(env, elf_loader, link, &(jvalue){.l = c});
    (*env)->ExceptionClear(env);
    e = (*jvmti)->GetClassMethods(jvmti, c, &count, &ids);
  }
  if (e != JVMTI_ERROR_NONE) return NULL;
  char *found = NULL;
  for (jint k = 0; k < count; k++) {
    jint modifiers = 0;
    char *name = NULL, *sig = NULL;
    if ((*jvmti)->GetMethodModifiers(jvmti, ids[k], &modifiers) || (modifiers & CRITICAL_MODIFIERS) != CRITICAL_MODIFIERS) continue;
    if ((*jvmti)->GetMethodName(jvmti, ids[k], &name, &sig, NULL)) continue;
    for (jint i = 0; i < n; i++) {
      if (!critical_signature(methods[i].signature) || strcmp(methods[i].name, name) || strcmp(methods[i].signature, sig)) continue;
      if (!found && !(found = calloc((size_t)n, 1))) break;
      found[i] = 1;
    }
    (*jvmti)->Deallocate(jvmti, (unsigned char *)name);
    (*jvmti)->Deallocate(jvmti, (unsigned char *)sig);
  }
  (*jvmti)->Deallocate(jvmti, (unsigned char *)ids);
  return found;
}
