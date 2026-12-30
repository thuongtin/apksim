// NDK calls from threads that are the library's own, which end afterwards: apksim attaches such a thread to the JVM to
// answer, and it must not stay a java.lang.Thread once it has ended (NdkThreadsTest, which counts them).
#include <android/asset_manager.h>
#include <android/asset_manager_jni.h>
#include <android/choreographer.h>
#include <android/hardware_buffer.h>
#include <android/looper.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <android/sensor.h>
#include <android/trace.h>
#include <err.h>
#include <errno.h>
#include <jni.h>
#include <pthread.h>
#include <SLES/OpenSLES.h>
#include <SLES/OpenSLES_Android.h>
#include <stdarg.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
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

static const char *sensors(void) {
  ASensorManager *m = ASensorManager_getInstanceForPackage("dev.apksim.composeapp");
  if (!ASensorManager_getDefaultSensor(m, ASENSOR_TYPE_ACCELEROMETER)) return "no accelerometer";
  return NULL;
}

// ---- an env the library keeps for the cleanup its thread runs as it ends ----
// A device keeps the thread attached until the library's own DetachCurrentThread, so the env it kept serves every
// destructor before that: all four rounds of a pthread key's, and a thread_local's.
extern int __cxa_thread_atexit_impl(void (*)(void *), void *, void *);
extern void *__dso_handle;

enum { AFTER, BEFORE, REATTACH, ATTACHED_FIRST };
typedef struct {
  int mode, round;
  JNIEnv *env;
  const char *(*call)(void);
} Kept;

static pthread_key_t kept_key;
static pthread_once_t kept_once = PTHREAD_ONCE_INIT;
static _Atomic(const char *) kept_fault;
static _Atomic int kept_rounds;

static void fault(const char *what) {
  const char *none = NULL;
  atomic_compare_exchange_strong(&kept_fault, &none, what);
}

// Fails rather than crashes where the thread was detached under the library.
static void use(const Kept *k) {
  JNIEnv *env = k->env, *now = NULL;
  if ((*java)->GetEnv(java, (void **)&now, JNI_VERSION_1_6) != JNI_OK || now != env) {
    fault("the thread was detached while the library still held its env");
    return;
  }
  for (int i = 0; i < 20; i++) {
    jstring s = (*env)->NewStringUTF(env, "kept");
    if (!s) return fault("NewStringUTF failed");
    jobject g = (*env)->NewGlobalRef(env, s);
    (*env)->DeleteGlobalRef(env, g);
    (*env)->DeleteLocalRef(env, s);
  }
}

static void kept_destructor(void *value) {
  Kept *k = value;
  int round = k->round++;
  atomic_fetch_add(&kept_rounds, 1);
  if (k->mode == REATTACH) {
    // Detached in the first round; the calls of the later ones work without the library's env.
    if (!round) {
      use(k);
      (*java)->DetachCurrentThread(java);
    } else if (k->call()) {
      fault("an NDK call failed in a destructor");
    }
  } else {
    use(k);
  }
  if (round < 3) {
    pthread_setspecific(kept_key, k);
    return;
  }
  if (k->mode != REATTACH && (*java)->DetachCurrentThread(java) != JNI_OK) fault("DetachCurrentThread failed");
}

static void kept_local(void *value) { use(value); }

static void make_kept_key(void) { pthread_key_create(&kept_key, kept_destructor); }

static void keep(Kept *k) {
  if (k->mode == ATTACHED_FIRST) (*java)->AttachCurrentThread(java, &k->env, NULL);
  if (k->mode == BEFORE) {
    pthread_setspecific(kept_key, k);
    __cxa_thread_atexit_impl(kept_local, k, &__dso_handle);
  }
  if (k->call()) fault("an NDK call failed");
  if ((*java)->AttachCurrentThread(java, &k->env, NULL) != JNI_OK) return fault("AttachCurrentThread failed");
  if (k->mode != BEFORE) {
    pthread_setspecific(kept_key, k);
    __cxa_thread_atexit_impl(kept_local, k, &__dso_handle);
  }
}

static void *keeper(void *arg) {
  keep(arg);
  return NULL;
}

// The same from a callback of OpenSL ES, on a thread that is not the library's.
static _Atomic int sl_kept;
static void sl_done(SLAndroidSimpleBufferQueueItf q, void *context) {
  (void)q;
  if (!atomic_exchange(&sl_kept, 1)) keep(context);
}

static const char *sles_callback(Kept *k) {
  SLObjectItf engine, mix, player;
  SLEngineItf e;
  if (slCreateEngine(&engine, 0, NULL, 0, NULL, NULL) || (*engine)->Realize(engine, SL_BOOLEAN_FALSE) ||
      (*engine)->GetInterface(engine, SL_IID_ENGINE, &e) || (*e)->CreateOutputMix(e, &mix, 0, NULL, NULL) ||
      (*mix)->Realize(mix, SL_BOOLEAN_FALSE))
    return "no OpenSL ES engine";
  SLDataLocator_AndroidSimpleBufferQueue buffers = {SL_DATALOCATOR_ANDROIDSIMPLEBUFFERQUEUE, 2};
  SLDataFormat_PCM pcm = {SL_DATAFORMAT_PCM, 1, SL_SAMPLINGRATE_16, SL_PCMSAMPLEFORMAT_FIXED_16,
                          SL_PCMSAMPLEFORMAT_FIXED_16, SL_SPEAKER_FRONT_CENTER, SL_BYTEORDER_LITTLEENDIAN};
  SLDataSource source = {&buffers, &pcm};
  SLDataLocator_OutputMix out = {SL_DATALOCATOR_OUTPUTMIX, mix};
  SLDataSink sink = {&out, NULL};
  const SLInterfaceID ids[] = {SL_IID_BUFFERQUEUE};
  const SLboolean required[] = {SL_BOOLEAN_TRUE};
  SLPlayItf play;
  SLAndroidSimpleBufferQueueItf queue;
  static short silence[320];
  if ((*e)->CreateAudioPlayer(e, &player, &source, &sink, 1, ids, required) ||
      (*player)->Realize(player, SL_BOOLEAN_FALSE) || (*player)->GetInterface(player, SL_IID_PLAY, &play) ||
      (*player)->GetInterface(player, SL_IID_BUFFERQUEUE, &queue) || (*queue)->RegisterCallback(queue, sl_done, k) ||
      (*play)->SetPlayState(play, SL_PLAYSTATE_PLAYING) || (*queue)->Enqueue(queue, silence, sizeof silence))
    return "no OpenSL ES player";
  for (int i = 0; i < 5000 && !atomic_load(&sl_kept); i++) usleep(1000);
  (*player)->Destroy(player);
  (*mix)->Destroy(mix);
  (*engine)->Destroy(engine);
  return atomic_load(&sl_kept) ? NULL : "no OpenSL ES callback";
}

// ---- a thread the library attaches itself, whose pthread key's destructor detaches it: the NDK's own advice ----
#define OWN_NAME "own-attached"
#define OWN_ROUNDS 4  // PTHREAD_DESTRUCTOR_ITERATIONS
typedef struct {
  const char *how;
  JNIEnv *env;
  int rounds;
} Own;
static pthread_key_t own_key;
static pthread_once_t own_once = PTHREAD_ONCE_INIT;
static _Atomic(const char *) own_fault;
static _Atomic int own_rounds;
static jobject own_group;

static int own_is(const Own *o, const char *how) { return !strcmp(o->how, how); }
static void own_failed(const char *what) {
  const char *none = NULL;
  atomic_compare_exchange_strong(&own_fault, &none, what);
}

static JNIEnv *own_attach(int daemon) {
  JNIEnv *env = NULL;
  JavaVMAttachArgs args = {JNI_VERSION_1_6, OWN_NAME, own_group};
  jint r = daemon ? (*java)->AttachCurrentThreadAsDaemon(java, &env, &args) : (*java)->AttachCurrentThread(java, &env, &args);
  if (r != JNI_OK) own_failed("the thread was not attached");
  return r == JNI_OK ? env : NULL;
}

static void own_detach(void) {
  JNIEnv *env = NULL;
  if ((*java)->DetachCurrentThread(java) != JNI_OK) own_failed("DetachCurrentThread failed");
  if ((*java)->GetEnv(java, (void **)&env, JNI_VERSION_1_6) != JNI_EDETACHED) own_failed("a detached thread has an env");
}

// The thread is still the one the library attached, with the name, the group and the kind it asked for.
static void own_check(JNIEnv *env, int daemon) {
  JNIEnv *now = NULL;
  if ((*java)->GetEnv(java, (void **)&now, JNI_VERSION_1_6) != JNI_OK || now != env)
    return own_failed("the thread is not attached in its key's destructor");
  jclass type = (*env)->FindClass(env, "java/lang/Thread");
  jobject thread = (*env)->CallStaticObjectMethod(env, type,
      (*env)->GetStaticMethodID(env, type, "currentThread", "()Ljava/lang/Thread;"));
  jstring name = (*env)->CallObjectMethod(env, thread, (*env)->GetMethodID(env, type, "getName", "()Ljava/lang/String;"));
  jobject group = (*env)->CallObjectMethod(env, thread,
      (*env)->GetMethodID(env, type, "getThreadGroup", "()Ljava/lang/ThreadGroup;"));
  const char *chars = (*env)->GetStringUTFChars(env, name, NULL);
  if (strcmp(chars, OWN_NAME)) own_failed("the thread lost its name");
  (*env)->ReleaseStringUTFChars(env, name, chars);
  if (!(*env)->IsSameObject(env, group, own_group)) own_failed("the thread lost its group");
  if ((*env)->CallBooleanMethod(env, thread, (*env)->GetMethodID(env, type, "isDaemon", "()Z")) != daemon)
    own_failed("the thread is not the kind it was attached as");
}

// More than any thread's allocation buffer: the JVM has to give this thread a new one, for which it asks who it is.
// Nothing is asked first, so where the JVM no longer knows the thread, the process ends here.
static void own_allocate(JNIEnv *env) {
  for (int i = 0; i < 4096; i++) {
    jstring s = (*env)->NewStringUTF(env, "as the thread ends");
    jbyteArray a = (*env)->NewByteArray(env, 8192);
    if (!s || !a) return own_failed("nothing was allocated");
    (*env)->DeleteLocalRef(env, a);
    (*env)->DeleteLocalRef(env, s);
  }
}

static void own_destructor(void *value) {
  Own *o = value;
  atomic_fetch_add(&own_rounds, 1);
  int round = ++o->rounds;
  if (own_is(o, "java")) {  // a Java thread, which the JVM itself has detached by now
    JNIEnv *env = NULL;
    if ((*java)->GetEnv(java, (void **)&env, JNI_VERSION_1_6) != JNI_EDETACHED) own_failed("a Java thread that ended has an env");
  } else if (own_is(o, "attaches")) {
    JNIEnv *env = own_attach(0);
    if (!env) return;
    own_allocate(env);
    own_check(env, 0);
    own_detach();
  } else if (own_is(o, "allocates")) {
    own_allocate(o->env);
    own_detach();
  } else if (own_is(o, "ending")) {  // the process may be ending too: nothing is checked
    (*o->env)->NewStringUTF(o->env, "as the thread ends");
    (*java)->DetachCurrentThread(java);
    free(o);
  } else if (own_is(o, "resets")) {
    // Sets its value again each time, for ever: it is asked four times, and still attached in the last.
    own_check(o->env, 0);
    pthread_setspecific(own_key, o);
    if (round == OWN_ROUNDS) own_detach();
  } else {
    own_check(o->env, own_is(o, "daemon"));
    own_detach();
    if (own_is(o, "ndk") && asset()) own_failed("an NDK call failed in a destructor");  // which attaches the thread again
  }
}

static void make_own_key(void) { pthread_key_create(&own_key, own_destructor); }

static void *own_thread(void *arg) {
  Own *o = arg;
  if (own_is(o, "ndk-first")) {
    if (asset()) own_failed("an NDK call failed");
    (*java)->DetachCurrentThread(java);
  }
  if (own_is(o, "again")) {
    for (int i = 0; i < 5; i++) {
      if (!own_attach(i & 1)) return NULL;
      own_detach();
    }
  }
  if (own_is(o, "key-first") || own_is(o, "attaches")) pthread_setspecific(own_key, o);
  if (own_is(o, "attaches")) return NULL;
  if (!(o->env = own_attach(own_is(o, "daemon")))) return NULL;
  if (!own_is(o, "key-first")) pthread_setspecific(own_key, o);
  return NULL;
}

static jstring own_result(JNIEnv *env, int rounds) {
  char what[64];
  const char *fault = atomic_load(&own_fault);
  if (fault) return (*env)->NewStringUTF(env, fault);
  int ran = atomic_load(&own_rounds);
  if (ran == rounds) return (*env)->NewStringUTF(env, "ok");
  snprintf(what, sizeof what, "%d destructor calls, not %d", ran, rounds);
  return (*env)->NewStringUTF(env, what);
}

// ---- apksim detaches a thread once, however often it attached it ----
static const struct JNIInvokeInterface *real_vm;
static pthread_t watched;
static _Atomic int detaches;
static jint counting_detach(JavaVM *vm) {
  if (pthread_equal(pthread_self(), watched)) atomic_fetch_add(&detaches, 1);
  return real_vm->DetachCurrentThread(vm);
}
static void *reattached(void *unused) {
  (void)unused;
  watched = pthread_self();
  for (int i = 0; i < 20; i++) {
    window_size();
    real_vm->DetachCurrentThread(java);  // the library's own, which is not counted
  }
  window_size();
  return NULL;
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
             {"trace", trace}, {"own", own}, {"sensors", sensors}};

static const char *(*call_named(const char *name))(void) {
  for (size_t i = 0; i < sizeof CALLS / sizeof *CALLS; i++)
    if (!strcmp(name, CALLS[i].name)) return CALLS[i].call;
  return NULL;
}

static void prepare(JNIEnv *env, jobject asset_manager, jobject surface) {
  (*env)->GetJavaVM(env, &java);
  assets = AAssetManager_fromJava(env, (*env)->NewGlobalRef(env, asset_manager));
  // Each test brings its own Surface and releases it: a window kept from an earlier one has no size, as on a device.
  if (window) ANativeWindow_release(window);
  window = ANativeWindow_fromSurface(env, surface);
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

// "ok", or what went wrong: THREADS threads, one after the other, which the library attaches in a group of its own and
// detaches in a pthread key's destructor. All have ended, destructors and all, when this returns.
JNIEXPORT jstring JNICALL Java_dev_apksim_composeapp_NdkThreadFixture_ownThreads(JNIEnv *env, jobject self, jstring how,
    jobject group, jobject asset_manager, jobject surface) {
  char chosen[16];
  const char *chars = (*env)->GetStringUTFChars(env, how, NULL);
  snprintf(chosen, sizeof chosen, "%s", chars);
  (*env)->ReleaseStringUTFChars(env, how, chars);
  prepare(env, asset_manager, surface);
  own_group = (*env)->NewGlobalRef(env, group);
  pthread_once(&own_once, make_own_key);
  atomic_store(&own_fault, NULL);
  atomic_store(&own_rounds, 0);
  for (int i = 0; i < THREADS; i++) {
    Own o = {chosen, NULL, 0};
    pthread_t thread;
    if (pthread_create(&thread, NULL, own_thread, &o)) return (*env)->NewStringUTF(env, "pthread_create failed");
    pthread_join(thread, NULL);
  }
  (*env)->DeleteGlobalRef(env, own_group);
  own_group = NULL;
  return own_result(env, !strcmp(chosen, "resets") ? THREADS * OWN_ROUNDS : THREADS);
}

// The same key on the calling thread, a Java one; then whether its destructor ran once that thread had ended.
JNIEXPORT void JNICALL Java_dev_apksim_composeapp_NdkThreadFixture_setOnAJavaThread(JNIEnv *env, jobject self) {
  static Own o;
  (*env)->GetJavaVM(env, &java);
  pthread_once(&own_once, make_own_key);
  atomic_store(&own_fault, NULL);
  atomic_store(&own_rounds, 0);
  o = (Own){"java", env, 0};
  pthread_setspecific(own_key, &o);
}
JNIEXPORT jstring JNICALL Java_dev_apksim_composeapp_NdkThreadFixture_afterTheJavaThread(JNIEnv *env, jobject self) {
  for (int i = 0; i < 10000 && !atomic_load(&own_rounds); i++) usleep(1000);  // Thread.join returns before they run
  return own_result(env, 1);
}

static _Atomic int ended;
static void *brief(void *unused) {
  (void)unused;
  // Every other one is attached by the library, and detached as it ends.
  static _Atomic int turn;
  if (atomic_fetch_add(&turn, 1) & 1) {
    Own *o = malloc(sizeof *o);
    *o = (Own){"ending", NULL, 0};
    if ((o->env = own_attach(0))) pthread_setspecific(own_key, o);
  }
  asset();
  window_size();
  trace();
  atomic_fetch_add(&ended, 1);
  return NULL;
}
static void *stay(void *unused) {  // attached for as long as the process lasts
  own_attach(1);
  for (;;) pause();
  return unused;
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

// Threads that call the NDK and end without stopping, for as long as the process lasts, and one that stays attached: it
// quits among them. Returns once some have ended.
JNIEXPORT jstring JNICALL Java_dev_apksim_composeapp_NdkThreadFixture_keepEnding(JNIEnv *env, jobject self,
    jobject asset_manager, jobject surface) {
  prepare(env, asset_manager, surface);
  pthread_once(&own_once, make_own_key);
  pthread_t thread;
  if (pthread_create(&thread, NULL, stay, NULL)) return (*env)->NewStringUTF(env, "pthread_create failed");
  pthread_detach(thread);
  if (pthread_create(&thread, NULL, churn, NULL)) return (*env)->NewStringUTF(env, "pthread_create failed");
  pthread_detach(thread);
  for (int i = 0; i < 10000 && atomic_load(&ended) < 50; i++) usleep(1000);
  return (*env)->NewStringUTF(env, atomic_load(&ended) >= 50 ? "ok" : "the threads did not run");
}

// "ok", or what went wrong: threads that keep an env and use it in their cleanup as they end (the modes above), after
// the named call, or ("sles") on the thread that runs an OpenSL ES callback.
JNIEXPORT jstring JNICALL Java_dev_apksim_composeapp_NdkThreadFixture_keptEnv(JNIEnv *env, jobject self,
    jstring name, jint mode, jobject asset_manager, jobject surface) {
  const char *chars = (*env)->GetStringUTFChars(env, name, NULL);
  int callback = !strcmp(chars, "sles");
  const char *(*call)(void) = callback ? asset : call_named(chars);
  (*env)->ReleaseStringUTFChars(env, name, chars);
  if (!call) return (*env)->NewStringUTF(env, "no such call");
  prepare(env, asset_manager, surface);
  pthread_once(&kept_once, make_kept_key);
  atomic_store(&kept_fault, NULL);
  atomic_store(&kept_rounds, 0);
  int threads = callback ? 1 : THREADS;
  static Kept kept[THREADS];
  for (int i = 0; i < threads; i++) {
    kept[i] = (Kept){mode, 0, NULL, call};
    if (callback) {
      atomic_store(&sl_kept, 0);
      const char *e = sles_callback(&kept[i]);
      if (e) return (*env)->NewStringUTF(env, e);
    } else {
      pthread_t thread;
      if (pthread_create(&thread, NULL, keeper, &kept[i])) return (*env)->NewStringUTF(env, "pthread_create failed");
      pthread_join(thread, NULL);
    }
  }
  // The thread of a player ends after Destroy returns.
  for (int i = 0; i < 5000 && atomic_load(&kept_rounds) < 4 * threads; i++) usleep(1000);
  if (atomic_load(&kept_fault)) return (*env)->NewStringUTF(env, atomic_load(&kept_fault));
  if (atomic_load(&kept_rounds) != 4 * threads) {
    char what[64];
    snprintf(what, sizeof what, "%d destructor rounds of %d", atomic_load(&kept_rounds), 4 * threads);
    return (*env)->NewStringUTF(env, what);
  }
  return (*env)->NewStringUTF(env, "ok");
}

// How often apksim detached a thread it had to attach again and again, as that thread ended.
JNIEXPORT jint JNICALL Java_dev_apksim_composeapp_NdkThreadFixture_detachesOfAReattachedThread(JNIEnv *env,
    jobject self, jobject asset_manager, jobject surface) {
  prepare(env, asset_manager, surface);
  static struct JNIInvokeInterface counting;
  real_vm = *java;
  counting = *real_vm;
  counting.DetachCurrentThread = counting_detach;
  atomic_store(&detaches, 0);
  *java = &counting;
  pthread_t thread;
  int made = !pthread_create(&thread, NULL, reattached, NULL);
  if (made) pthread_join(thread, NULL);
  *java = real_vm;
  return made ? atomic_load(&detaches) : -1;
}

// ---- the process ends from a thread the NDK call attached ----
// The destructor of a key needs a lock the leaving thread holds. A device runs no key's destructor under exit(), so the
// process ends; run there, it never would.
static pthread_key_t leaving_key;
static pthread_mutex_t leaving_lock = PTHREAD_MUTEX_INITIALIZER;
static void leaving_destructor(void *value) {
  (void)value;
  pthread_mutex_lock(&leaving_lock);
  pthread_mutex_unlock(&leaving_lock);
}

static void leave_va(int how_v, ...) {
  va_list args;
  va_start(args, how_v);
  if (how_v) verr(7, "leaving by %s", args);
  verrx(7, "leaving by %s", args);
}

static void *leaving(void *arg) {
  const char *how = arg;
  if (asset()) return NULL;
  pthread_setspecific(leaving_key, arg);
  pthread_mutex_lock(&leaving_lock);
  if (!strcmp(how, "exit")) exit(7);
  // err and verr add errno's words: bionic's "Success" for 0, and "Try again" where the Mac's words differ.
  if (!strcmp(how, "err")) { errno = 0; err(7, "leaving by %s", how); }
  if (!strcmp(how, "errx")) errx(7, "leaving by %s", how);
  if (!strcmp(how, "verr")) { errno = EAGAIN; leave_va(1, how); }
  if (!strcmp(how, "verrx")) leave_va(0, how);
  pthread_mutex_unlock(&leaving_lock);
  return NULL;
}

// Ends the process with status 7 by the named call; returns only with what went wrong.
JNIEXPORT jstring JNICALL Java_dev_apksim_composeapp_NdkThreadFixture_leaveFromAThread(JNIEnv *env, jobject self,
    jstring how, jobject asset_manager, jobject surface) {
  static char chosen[8];
  const char *chars = (*env)->GetStringUTFChars(env, how, NULL);
  snprintf(chosen, sizeof chosen, "%s", chars);
  (*env)->ReleaseStringUTFChars(env, how, chars);
  prepare(env, asset_manager, surface);
  pthread_key_create(&leaving_key, leaving_destructor);
  pthread_t thread;
  if (pthread_create(&thread, NULL, leaving, chosen)) return (*env)->NewStringUTF(env, "pthread_create failed");
  pthread_join(thread, NULL);
  return (*env)->NewStringUTF(env, "the process did not end");
}
