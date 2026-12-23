// Calls the NDK functions apksim answers through Java, with an exception of the app's pending: a JNI method that failed
// ends its trace section, closes and frees before it returns, and its caller is to get the exception. On a device none
// of these touch JNI, so they work and leave it alone.
#include <android/asset_manager_jni.h>
#include <android/bitmap.h>
#include <android/data_space.h>
#include <android/looper.h>
#include <android/trace.h>
#include <jni.h>
#include <string.h>
#include <unistd.h>

static JNIEnv *writer;
static bool written(void *context, const void *data, size_t size) {
  *(int *)context = (*writer)->ExceptionCheck(writer) && size;  // the app's function sees its exception too
  return true;
}

// Throws [thrown], calls [name], and returns with whatever is pending then. worked[0]: whether the call did its work.
JNIEXPORT void JNICALL Java_dev_apksim_composeapp_PendingFixture_call(JNIEnv *env, jclass c, jstring name, jthrowable thrown,
                                                                      jobject assets, jbooleanArray worked) {
  const char *fn = (*env)->GetStringUTFChars(env, name, NULL);
  if (!fn) return;
  AAssetManager *manager = AAssetManager_fromJava(env, assets);
  AAsset *stored = AAssetManager_open(manager, "loader-fixture/stored.ogg", AASSET_MODE_UNKNOWN);
  jboolean *ok = (*env)->GetBooleanArrayElements(env, worked, NULL);
  if (!ok) return;
  (*env)->Throw(env, thrown);

  *ok = JNI_TRUE;  // a trace call has nothing to answer
  if (!strcmp(fn, "ATrace_beginSection")) {
    ATrace_beginSection("pending");
  } else if (!strcmp(fn, "ATrace_endSection")) {
    ATrace_endSection();
  } else if (!strcmp(fn, "ATrace_beginAsyncSection")) {
    ATrace_beginAsyncSection("pending", 7);
  } else if (!strcmp(fn, "ATrace_endAsyncSection")) {
    ATrace_endAsyncSection("pending", 7);
  } else if (!strcmp(fn, "ATrace_setCounter")) {
    ATrace_setCounter("pending", 1);
  } else if (!strcmp(fn, "ALooper_forThread")) {
    *ok = ALooper_forThread() != NULL;
  } else if (!strcmp(fn, "AAssetManager_open")) {
    AAsset *a = AAssetManager_open(manager, "loader-fixture/text.txt", AASSET_MODE_BUFFER);
    *ok = a && AAsset_getLength(a) > 0;
    if (a) AAsset_close(a);
  } else if (!strcmp(fn, "AAssetManager_openDir")) {
    AAssetDir *d = AAssetManager_openDir(manager, "loader-fixture");
    *ok = d && AAssetDir_getNextFileName(d);
    if (d) AAssetDir_close(d);
  } else if (!strcmp(fn, "AAsset_openFileDescriptor")) {
    off_t start, length;
    int fd = stored ? AAsset_openFileDescriptor(stored, &start, &length) : -1;
    *ok = fd >= 0 && length > 0;
    if (fd >= 0) close(fd);
  } else if (!strcmp(fn, "AndroidBitmap_compress")) {
    static const uint32_t pixels[4] = {0xff0000ff, 0xff00ff00, 0xffff0000, 0xffffffff};
    AndroidBitmapInfo info = {2, 2, 8, ANDROID_BITMAP_FORMAT_RGBA_8888, ANDROID_BITMAP_FLAGS_ALPHA_OPAQUE};
    int seen = 0;
    writer = env;
    *ok = AndroidBitmap_compress(&info, ADATASPACE_SRGB, pixels, ANDROID_BITMAP_COMPRESS_FORMAT_PNG, 100, &seen, written) ==
              ANDROID_BITMAP_RESULT_SUCCESS && seen;
  } else {
    *ok = JNI_FALSE;
  }

  if (stored) AAsset_close(stored);
  (*env)->ReleaseBooleanArrayElements(env, worked, ok, 0);
  (*env)->ReleaseStringUTFChars(env, name, fn);
}

JNIEXPORT jboolean JNICALL Java_dev_apksim_composeapp_PendingFixture_traced(JNIEnv *env, jclass c) { return ATrace_isEnabled(); }
