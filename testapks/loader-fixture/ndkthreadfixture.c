// NDK calls from threads that are the library's own, which end afterwards: apksim attaches such a thread to the JVM to
// answer, and it must not stay a java.lang.Thread once it has ended (NdkThreadsTest, which counts them).
#include <android/asset_manager.h>
#include <android/asset_manager_jni.h>
#include <android/choreographer.h>
#include <android/hardware_buffer.h>
#include <android/looper.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <android/trace.h>
#include <jni.h>
#include <pthread.h>
#include <stdatomic.h>
#include <string.h>
#include <unistd.h>

#define THREADS 30

static JavaVM *java;
static AAssetManager *assets;
static ANativeWindow *window;

static const char *asset(void) {
  AAsset *a = AAssetManager_open(assets, "ownicu/arm64-v8a/libicuuc.so", AASSET_MODE_BUFFER);
  if (!a) return "AAssetManager_open found no asset";
  int some = AAsset_getLength(a) > 0;
  AAsset_close(a);
  return some ? NULL : "an empty asset";
}

static const char *window_size(void) {
  return ANativeWindow_getWidth(window) == 32 && ANativeWindow_getHeight(window) == 24 ? NULL : "the window's size is wrong";
}

static const char *buffer(void) {
  AHardwareBuffer_Desc d = {16, 16, 1, AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM, AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE, 0, 0, 0};
  AHardwareBuffer *b = NULL;
  if (AHardwareBuffer_allocate(&d, &b) || !b) return "AHardwareBuffer_allocate failed";
  AHardwareBuffer_release(b);
  return NULL;
}

static void frame(int64_t time, void *told) { (void)time, atomic_store((_Atomic int *)told, 1); }
static const char *choreographer(void) {
  _Atomic int told = 0;
  if (!ALooper_prepare(0)) return "ALooper_prepare gave none";
  AChoreographer *c = AChoreographer_getInstance();
  if (!c) return "AChoreographer_getInstance gave none";
  AChoreographer_postFrameCallback64(c, frame, &told);
  for (int i = 0; i < 500 && !atomic_load(&told); i++) ALooper_pollOnce(10, NULL, NULL, NULL);
  return atomic_load(&told) ? NULL : "no frame callback";
}

static const char *trace(void) {
  ATrace_beginSection("a thread of the library's");
  ATrace_endSection();
  return NULL;
}

// The library attaches and detaches the thread itself around the calls: apksim leaves it as the library has it.
static const char *own(void) {
  JNIEnv *env = NULL, *after = NULL;
  for (int i = 0; i < 3; i++) {
    if ((*java)->AttachCurrentThread(java, &env, NULL) != JNI_OK) return "AttachCurrentThread failed";
    const char *e = window_size();
    if (!e) e = asset();
    if (!e && ((*java)->GetEnv(java, (void **)&after, JNI_VERSION_1_6) != JNI_OK || after != env))
      e = "a thread the library attached did not stay so";
    if ((*java)->DetachCurrentThread(java) != JNI_OK) return "DetachCurrentThread failed";
    if (e) return e;
    // Detached again: apksim attaches it for this one.
    if ((e = window_size())) return e;
    if ((*java)->DetachCurrentThread(java) != JNI_OK) return "DetachCurrentThread failed";
  }
  // And once more, left attached by apksim alone.
  return window_size();
}

typedef struct {
  const char *(*call)(void);
  const char *result;
} Task;

static void *run(void *arg) {
  Task *t = arg;
  t->result = t->call();
  return NULL;
}

static const struct {
  const char *name;
  const char *(*call)(void);
} CALLS[] = {{"assets", asset}, {"window", window_size}, {"buffer", buffer}, {"choreographer", choreographer},
             {"trace", trace}, {"own", own}};

static const char *(*call_named(const char *name))(void) {
  for (size_t i = 0; i < sizeof CALLS / sizeof *CALLS; i++)
    if (!strcmp(name, CALLS[i].name)) return CALLS[i].call;
  return NULL;
}

static void prepare(JNIEnv *env, jobject asset_manager, jobject surface) {
  (*env)->GetJavaVM(env, &java);
  assets = AAssetManager_fromJava(env, (*env)->NewGlobalRef(env, asset_manager));
  if (!window) window = ANativeWindow_fromSurface(env, surface);
  ANativeWindow_setBuffersGeometry(window, 32, 24, 0);
}

// "ok", or what went wrong: THREADS threads, one after the other, each making the named call and ending.
JNIEXPORT jstring JNICALL Java_dev_apksim_composeapp_NdkThreadFixture_endedThreads(JNIEnv *env, jobject self,
    jstring name, jobject asset_manager, jobject surface) {
  const char *chars = (*env)->GetStringUTFChars(env, name, NULL);
  const char *(*call)(void) = call_named(chars);
  (*env)->ReleaseStringUTFChars(env, name, chars);
  if (!call) return (*env)->NewStringUTF(env, "no such call");
  prepare(env, asset_manager, surface);
  for (int i = 0; i < THREADS; i++) {
    Task t = {call, NULL};
    pthread_t thread;
    if (pthread_create(&thread, NULL, run, &t)) return (*env)->NewStringUTF(env, "pthread_create failed");
    pthread_join(thread, NULL);
    if (t.result) return (*env)->NewStringUTF(env, t.result);
  }
  return (*env)->NewStringUTF(env, "ok");
}

static _Atomic int ended;
static void *brief(void *unused) {
  (void)unused;
  asset();
  window_size();
  trace();
  atomic_fetch_add(&ended, 1);
  return NULL;
}
static void *churn(void *unused) {
  (void)unused;
  for (;;) {
    pthread_t thread;
    if (!pthread_create(&thread, NULL, brief, NULL)) pthread_detach(thread);
    usleep(500);
  }
  return NULL;
}

// Threads that call the NDK and end without stopping, for as long as the process lasts: it quits among them. Returns
// once some have ended.
JNIEXPORT jstring JNICALL Java_dev_apksim_composeapp_NdkThreadFixture_keepEnding(JNIEnv *env, jobject self,
    jobject asset_manager, jobject surface) {
  prepare(env, asset_manager, surface);
  pthread_t thread;
  if (pthread_create(&thread, NULL, churn, NULL)) return (*env)->NewStringUTF(env, "pthread_create failed");
  pthread_detach(thread);
  for (int i = 0; i < 10000 && atomic_load(&ended) < 50; i++) usleep(1000);
  return (*env)->NewStringUTF(env, atomic_load(&ended) >= 50 ? "ok" : "the threads did not run");
}
