// JNI's UTF-8 as ART has it: a character outside the BMP (an emoji) is one 4-byte sequence, where the JNI specification
// and HotSpot have a surrogate pair of 3 bytes each, which nothing that reads UTF-8 takes.
#include <jni.h>
#include <stdlib.h>
#include <string.h>

static jbyteArray bytes_of(JNIEnv *env, const char *data, jsize n) {
  jbyteArray a = (*env)->NewByteArray(env, n);
  if (a) (*env)->SetByteArrayRegion(env, a, 0, n, (const jbyte *)data);
  return a;
}

JNIEXPORT jbyteArray JNICALL Java_dev_apksim_composeapp_StringFixture_chars(JNIEnv *env, jclass c, jstring s) {
  const char *u = (*env)->GetStringUTFChars(env, s, NULL);
  if (!u) return NULL;
  jbyteArray a = bytes_of(env, u, (jsize)strlen(u));
  (*env)->ReleaseStringUTFChars(env, s, u);
  return a;
}

JNIEXPORT jint JNICALL Java_dev_apksim_composeapp_StringFixture_length(JNIEnv *env, jclass c, jstring s) {
  return (*env)->GetStringUTFLength(env, s);
}

// The first [room] bytes of a buffer of 0x55 after GetStringUTFRegion: what it wrote, its NUL, and what it left alone.
JNIEXPORT jbyteArray JNICALL Java_dev_apksim_composeapp_StringFixture_region(JNIEnv *env, jclass c, jstring s, jint start,
                                                                             jint length, jint room) {
  size_t size = (size_t)room + 3 * (size_t)(length > 0 ? length : 0) + 1;
  char *buf = malloc(size);
  if (!buf) return NULL;
  memset(buf, 0x55, size);
  (*env)->GetStringUTFRegion(env, s, start, length, buf);
  jbyteArray a = (*env)->ExceptionCheck(env) ? NULL : bytes_of(env, buf, room);
  free(buf);
  return a;
}

JNIEXPORT jstring JNICALL Java_dev_apksim_composeapp_StringFixture_make(JNIEnv *env, jclass c, jbyteArray utf) {
  jsize n = (*env)->GetArrayLength(env, utf);
  char *u = calloc(1, (size_t)n + 1);
  if (!u) return NULL;
  (*env)->GetByteArrayRegion(env, utf, 0, n, (jbyte *)u);
  jstring s = (*env)->NewStringUTF(env, u);
  free(u);
  return s;
}

// ThrowNew with the bytes GetStringUTFChars gave, as code that passes a message on does.
JNIEXPORT void JNICALL Java_dev_apksim_composeapp_StringFixture_raise(JNIEnv *env, jclass c, jstring message) {
  const char *u = (*env)->GetStringUTFChars(env, message, NULL);
  if (!u) return;
  (*env)->ThrowNew(env, (*env)->FindClass(env, "java/lang/IllegalStateException"), u);
  (*env)->ReleaseStringUTFChars(env, message, u);
}

// U+10437 (a letter outside the BMP), exported under its UTF-16 name, so apksim binds it by name and signature.
JNIEXPORT jint JNICALL Java_dev_apksim_composeapp_StringFixture__0d801_0dc37(JNIEnv *env, jclass c) {
  return 7;
}
