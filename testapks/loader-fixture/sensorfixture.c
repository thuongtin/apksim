// libsensorfixture.so: libandroid's sensors as an effects or game library uses them: the default accelerometer, a queue
// on the thread's ALooper, read by ident and by callback, its rate, and what wrong calls answer.
#include <android/looper.h>
#include <android/sensor.h>
#include <jni.h>
#include <math.h>
#include <pthread.h>
#include <stdio.h>
#include <string.h>
#include <time.h>

static char err[300];
#define FAIL(...) do { snprintf(err, sizeof err, __VA_ARGS__); return err; } while (0)
#define TRUE(x) do { if (!(x)) FAIL("line %d: not so: %s", __LINE__, #x); } while (0)

static int64_t now(clockid_t c) {
  struct timespec t;
  clock_gettime(c, &t);
  return (int64_t)t.tv_sec * 1000000000 + t.tv_nsec;
}

static const char *lists(ASensorManager *m) {
  ASensorList list = NULL;
  int n = ASensorManager_getSensorList(m, &list);
  TRUE(n > 0 && list);
  TRUE(ASensorManager_getSensorList(m, NULL) == n);
  const ASensor *a = ASensorManager_getDefaultSensor(m, ASENSOR_TYPE_ACCELEROMETER);
  TRUE(a);
  int found = 0;
  for (int i = 0; i < n; i++) {
    TRUE(ASensor_getName(list[i])[0] && ASensor_getVendor(list[i])[0]);
    found |= list[i] == a;
  }
  TRUE(found);
  TRUE(ASensor_getType(a) == ASENSOR_TYPE_ACCELEROMETER);
  TRUE(!strcmp(ASensor_getStringType(a), "android.sensor.accelerometer"));
  TRUE(ASensor_getReportingMode(a) == AREPORTING_MODE_CONTINUOUS);
  TRUE(ASensor_getMinDelay(a) > 0 && ASensor_getResolution(a) > 0 && !ASensor_isWakeUpSensor(a));
  TRUE(ASensorManager_getDefaultSensorEx(m, ASENSOR_TYPE_ACCELEROMETER, false) == a);
  TRUE(!ASensorManager_getDefaultSensor(m, 12345));
  return NULL;
}

// Events of `s` until `want` came or 5 s passed; how many, and how long from the first to the last.
static int collect(ASensorEventQueue *q, int want, ASensorEvent *last, double *ms) {
  int got = 0;
  int64_t first = 0, end = now(CLOCK_MONOTONIC) + 5000000000LL;
  while (got < want && now(CLOCK_MONOTONIC) < end) {
    if (ALooper_pollOnce(200, NULL, NULL, NULL) != 7) continue;
    ASensorEvent e;
    while (ASensorEventQueue_getEvents(q, &e, 1) > 0) {
      if (!got++) first = now(CLOCK_MONOTONIC);
      *last = e;
    }
  }
  *ms = (double)(now(CLOCK_MONOTONIC) - first) / 1e6;
  return got;
}

static const char *events(ASensorManager *m, ALooper *looper) {
  const ASensor *a = ASensorManager_getDefaultSensor(m, ASENSOR_TYPE_ACCELEROMETER);
  TRUE(!ASensorManager_createEventQueue(m, NULL, 7, NULL, NULL));
  ASensorEventQueue *q = ASensorManager_createEventQueue(m, looper, 7, NULL, NULL);
  TRUE(q);
  ASensorEvent e = {0};
  TRUE(ASensorEventQueue_hasEvents(q) <= 0);
  TRUE(ASensorEventQueue_getEvents(q, &e, 1) == 0);
  TRUE(ASensorEventQueue_setEventRate(q, a, 20000) < 0);  // it does not run
  TRUE(ASensorEventQueue_disableSensor(q, NULL) < 0);
  TRUE(ASensorEventQueue_enableSensor(q, a) == 0);
  TRUE(ASensorEventQueue_setEventRate(q, a, -1) < 0);
  TRUE(ASensorEventQueue_setEventRate(q, a, 20000) == 0);
  double ms;
  int got = collect(q, 30, &e, &ms);
  if (got < 30) FAIL("%d events in 5 s", got);
  if (ms < 300 || ms > 3000) FAIL("30 events 20 ms apart took %.0f ms", ms);
  TRUE(e.version == sizeof e && e.type == ASENSOR_TYPE_ACCELEROMETER && e.sensor == ASensor_getHandle(a));
  double g = sqrt(e.acceleration.x * e.acceleration.x + e.acceleration.y * e.acceleration.y + e.acceleration.z * e.acceleration.z);
  if (fabs(g - ASENSOR_STANDARD_GRAVITY) > 1) FAIL("gravity is %.2f", g);
  TRUE(e.acceleration.status == ASENSOR_STATUS_ACCURACY_HIGH || e.acceleration.status == ASENSOR_STATUS_ACCURACY_MEDIUM);
  int64_t age = now(CLOCK_BOOTTIME) - e.timestamp;
  if (age < 0 || age > 1000000000) FAIL("the last event is %lld ns old", (long long)age);
  TRUE(ASensorEventQueue_disableSensor(q, a) == 0);
  while (ALooper_pollOnce(100, NULL, NULL, NULL) == 7) ASensorEventQueue_getEvents(q, &e, 1);
  TRUE(ASensorEventQueue_hasEvents(q) <= 0);
  TRUE(ALooper_pollOnce(100, NULL, NULL, NULL) == ALOOPER_POLL_TIMEOUT);  // no more after it stops
  TRUE(ASensorManager_destroyEventQueue(m, q) == 0);
  return NULL;
}

typedef struct {
  ASensorEventQueue *queue;
  int calls;
  float light;
} Heard;
static int on_events(int fd, int what, void *data) {
  (void)fd, (void)what;
  Heard *h = data;
  ASensorEvent e;
  while (ASensorEventQueue_getEvents(h->queue, &e, 1) > 0) h->light = e.light;
  h->calls++;
  return 1;
}
static const char *callbacks(ASensorManager *m, ALooper *looper) {
  const ASensor *light = ASensorManager_getDefaultSensor(m, ASENSOR_TYPE_LIGHT);
  TRUE(light && ASensor_getReportingMode(light) == AREPORTING_MODE_ON_CHANGE);
  Heard h = {.light = -1};
  h.queue = ASensorManager_createEventQueue(m, looper, 0, on_events, &h);
  TRUE(h.queue);
  TRUE(ASensorEventQueue_registerSensor(h.queue, light, 20000, 0) == 0);
  for (int i = 0; i < 50 && !h.calls; i++) ALooper_pollOnce(100, NULL, NULL, NULL);
  TRUE(h.calls > 0 && h.light >= 0);  // the value it has now, at once
  TRUE(ASensorManager_destroyEventQueue(m, h.queue) == 0);  // with the sensor on
  int calls = h.calls;
  ALooper_pollOnce(200, NULL, NULL, NULL);
  TRUE(h.calls == calls);
  return NULL;
}

// Gravity and linear acceleration are vectors like the accelerometer's, with a status.
static const char *vectors(ASensorManager *m, ALooper *looper) {
  for (int type = 9; type <= 10; type++) {
    const ASensor *s = ASensorManager_getDefaultSensor(m, type);
    TRUE(s);
    ASensorEventQueue *q = ASensorManager_createEventQueue(m, looper, 7, NULL, NULL);
    TRUE(q && ASensorEventQueue_registerSensor(q, s, 20000, 0) == 0);
    ASensorEvent e = {0};
    double ms;
    TRUE(collect(q, 1, &e, &ms) >= 1);
    TRUE(e.type == type && e.vector.status == ASENSOR_STATUS_ACCURACY_HIGH);
    TRUE(ASensorManager_destroyEventQueue(m, q) == 0);
  }
  return NULL;
}

static const char *all(void) {
  ASensorManager *m = ASensorManager_getInstanceForPackage("dev.apksim.composeapp");
  TRUE(m);
  ALooper *looper = ALooper_prepare(ALOOPER_PREPARE_ALLOW_NON_CALLBACKS);
  const char *e = lists(m);
  if (!e) e = events(m, looper);
  if (!e) e = vectors(m, looper);
  return e ? e : callbacks(m, looper);
}

static void *asks(void *count) {
  *(int *)count = ASensorManager_getSensorList(ASensorManager_getInstanceForPackage("dev.apksim.composeapp"), NULL);
  return NULL;
}

// Threads of the app's own that ask for the sensors and end, and a call made with an exception pending.
JNIEXPORT jstring JNICALL Java_dev_apksim_composeapp_SensorFixture_threads(JNIEnv *env, jobject thiz) {
  (void)thiz;
  int sensors = 0;
  for (int i = 0; i < 30; i++) {
    pthread_t t;
    if (pthread_create(&t, NULL, asks, &sensors)) return (*env)->NewStringUTF(env, "no thread");
    pthread_join(t, NULL);
    if (sensors <= 0) return (*env)->NewStringUTF(env, "no sensors on a thread of the app's own");
  }
  (*env)->ThrowNew(env, (*env)->FindClass(env, "java/lang/IllegalStateException"), "the caller's");
  int n = ASensorManager_getSensorList(ASensorManager_getInstanceForPackage("dev.apksim.composeapp"), NULL);
  int kept = (*env)->ExceptionCheck(env);
  (*env)->ExceptionClear(env);
  return (*env)->NewStringUTF(env, n > 0 && kept ? "ok" : "the pending exception is gone");
}

JNIEXPORT jstring JNICALL Java_dev_apksim_composeapp_SensorFixture_check(JNIEnv *env, jobject thiz) {
  (void)thiz;
  const char *e = all();
  return (*env)->NewStringUTF(env, e ? e : "ok");
}
