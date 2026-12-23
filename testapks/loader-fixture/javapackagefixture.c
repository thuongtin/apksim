// The native methods of an app's class in a package under java that the platform does not have (JavaPackageTest's
// java.com.example.Widget): one found by its exported name, one registered on the class FindClass gives.
#include <jni.h>
#include <stddef.h>

static jobject registered(JNIEnv *env, jobject self, jobjectArray widgets) {
  jclass c = (*env)->GetObjectClass(env, self);
  jfieldID size = (*env)->GetFieldID(env, c, "size", "I");
  if (!size) return NULL;
  (*env)->SetIntField(env, self, size, (*env)->GetArrayLength(env, widgets));
  return (*env)->GetObjectArrayElement(env, widgets, 1);
}

JNIEXPORT jstring JNICALL Java_java_com_example_Widget_exported(JNIEnv *env, jclass c, jobject widget) {
  jmethodID tell = (*env)->GetMethodID(env, c, "tell", "()Ljava/lang/String;");
  return tell ? (jstring)(*env)->CallObjectMethod(env, widget, tell) : NULL;
}

JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *reserved) {
  JNIEnv *env;
  if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
  jclass c = (*env)->FindClass(env, "java/com/example/Widget");
  if (!c) return JNI_ERR;
  static const JNINativeMethod methods[] = {
    {"registered", "([Ljava/com/example/Widget;)Ljava/com/example/Widget;", (void *)registered},
  };
  return (*env)->RegisterNatives(env, c, methods, 1) == 0 ? JNI_VERSION_1_6 : JNI_ERR;
}
