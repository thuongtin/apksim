// libandroid's ASensor*: native code's sensors, those of the app's SensorManager (dev.apksim.Sensors, through
// dev.apksim.NativeSensors). A queue's events come on a thread of NativeSensors and wait here; a pipe that is readable
// while there are any is what the queue's ALooper watches. Direct channels are refused, as by a device without them.
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include "elfloader.h"
#include "javathread.h"

enum { OK = 0, BAD_VALUE = -22, NO_MEMORY = -12, EV_INPUT = 1 };
enum { ACCELEROMETER = 1, MAGNETIC_FIELD = 2, ORIENTATION = 3, GYROSCOPE = 4, GRAVITY = 9, LINEAR_ACCELERATION = 10, STEP_COUNTER = 19, HEART_RATE = 21 };

typedef struct Sensor {
  int handle, type, min_delay, mode, wake;
  float resolution;
  char *name, *vendor, *string_type;
} Sensor;
typedef const Sensor *const *SensorList;

typedef struct {  // ASensorEvent
  int32_t version, sensor, type, reserved0;
  int64_t timestamp;
  union {
    float f[16];
    uint64_t u[8];
    int8_t b[64];
  } data;
  uint32_t flags;
  int32_t reserved1[3];
} Event;
_Static_assert(sizeof(Event) == 104, "ASensorEvent");

#define ROOM 256
typedef struct Queue {
  struct Queue *next;
  int64_t id;
  void *looper;
  int rd, wr;
  unsigned first, count;
  Event events[ROOM];
} Queue;

static pthread_mutex_t mu = PTHREAD_MUTEX_INITIALIZER;  // everything below; not held in a call of Java
static Queue *queues;
static int64_t last_id;
#define MAX 64
static Sensor *known[MAX];  // each sensor ever listed, for good: an app keeps pointers to them
static int nknown;

// ---- Java -----------------------------------------------------------------------------------------------------------

static JavaVM *vm;
static jclass helper;
static jmethodID m_list, m_enable, m_disable, m_destroy;
static pthread_once_t once = PTHREAD_ONCE_INIT;
static int ready;

// The class only, at the load of a library: it is initialized at the first use.
void sensors_init(void *jenv) {
  JNIEnv *env = jenv;
  if (helper) return;
  (*env)->GetJavaVM(env, &vm);
  jclass c = (*env)->FindClass(env, "dev/apksim/NativeSensors");
  if (c) helper = (*env)->NewGlobalRef(env, c);
  else (*env)->ExceptionClear(env);
}

static int threw(JNIEnv *env) {
  if (!(*env)->ExceptionCheck(env)) return 0;
  fprintf(stderr, "[apksim] ASensor: ");
  (*env)->ExceptionDescribe(env);
  (*env)->ExceptionClear(env);
  return 1;
}

static JNIEnv *thread_env(void) { return java_env(vm); }

static int64_t now_ns(void) {
  struct timespec t;
#ifdef __APPLE__
  clock_gettime(CLOCK_MONOTONIC, &t);  // counts the time asleep, as Linux's CLOCK_BOOTTIME does
#else
  clock_gettime(CLOCK_BOOTTIME, &t);
#endif
  return (int64_t)t.tv_sec * 1000000000 + t.tv_nsec;
}

static void JNICALL on_event(JNIEnv *env, jclass c, jlong id, jint handle, jint type, jlong age, jfloatArray values, jint accuracy) {
  (void)c;
  Event e = {.version = sizeof e, .sensor = handle, .type = type, .timestamp = now_ns() - age};
  jsize n = (*env)->GetArrayLength(env, values);
  float f[16] = {0};
  (*env)->GetFloatArrayRegion(env, values, 0, n > 16 ? 16 : n, f);
  if (type == STEP_COUNTER) e.data.u[0] = (uint64_t)f[0];
  else memcpy(e.data.f, f, sizeof f);
  // The status byte of an ASensorVector and of an AHeartRateEvent.
  if ((type >= ACCELEROMETER && type <= GYROSCOPE) || type == GRAVITY || type == LINEAR_ACCELERATION) {
    e.data.f[3] = 0;
    e.data.b[12] = (int8_t)accuracy;
  } else if (type == HEART_RATE) {
    e.data.b[4] = (int8_t)accuracy;
  }
  pthread_mutex_lock(&mu);
  for (Queue *q = queues; q; q = q->next) {
    if (q->id != id) continue;
    if (q->count == ROOM) break;  // nobody reads: the new ones are lost, as when a device's socket is full
    q->events[(q->first + q->count) % ROOM] = e;
    if (!q->count++) (void)!write(q->wr, "", 1);
    break;
  }
  pthread_mutex_unlock(&mu);
}

static void find_methods(void) {
  JNIEnv *env = thread_env();
  if (!env) return;
  JNINativeMethod event = {"event", "(JIIJ[FI)V", (void *)on_event};
  m_list = (*env)->GetStaticMethodID(env, helper, "list", "()Ljava/lang/String;");
  if (m_list) m_enable = (*env)->GetStaticMethodID(env, helper, "enable", "(JIIZ)I");
  if (m_enable) m_disable = (*env)->GetStaticMethodID(env, helper, "disable", "(JI)I");
  if (m_disable) m_destroy = (*env)->GetStaticMethodID(env, helper, "destroy", "(J)V");
  if (m_destroy) (*env)->RegisterNatives(env, helper, &event, 1);
  ready = !threw(env) && m_destroy;
}
static JNIEnv *env_for_call(void) {
  if (!helper) return NULL;
  pthread_once(&once, find_methods);
  return ready ? thread_env() : NULL;
}

// ---- the sensors ----------------------------------------------------------------------------------------------------

// The sensor of a line of NativeSensors.list, which it cuts up.
static const Sensor *sensor_of(char *line) {
  char *f[9];
  for (int i = 0; i < 9; i++) {
    if (!(f[i] = strsep(&line, "\t"))) return NULL;
  }
  int handle = atoi(f[0]);
  for (int i = 0; i < nknown; i++) {
    if (known[i]->handle == handle) return known[i];
  }
  Sensor *s = nknown < MAX ? calloc(1, sizeof *s) : NULL;
  if (!s) return NULL;
  int32_t bits = atoi(f[5]);
  memcpy(&s->resolution, &bits, 4);
  s->handle = handle, s->type = atoi(f[1]), s->min_delay = atoi(f[2]), s->mode = atoi(f[3]), s->wake = atoi(f[4]);
  s->name = strdup(f[6]), s->vendor = strdup(f[7]), s->string_type = strdup(f[8]);
  return known[nknown++] = s;
}

// The sensors the app may use now. A list given out stays: a new one is made only when they are others.
static SensorList sensors_now(int *count) {
  static const Sensor **list;
  static int have;
  *count = 0;
  JNIEnv *env = env_for_call();
  if (!env) return NULL;
  jstring js = (*env)->CallStaticObjectMethodA(env, helper, m_list, NULL);
  if (threw(env) || !js) return NULL;
  const char *text = (*env)->GetStringUTFChars(env, js, NULL);
  char *copy = text ? strdup(text) : NULL, *rest = copy, *line;
  if (text) (*env)->ReleaseStringUTFChars(env, js, text);
  (*env)->DeleteLocalRef(env, js);
  const Sensor *now[MAX];
  int n = 0;
  pthread_mutex_lock(&mu);
  while (n < MAX && (line = strsep(&rest, "\n"))) {
    const Sensor *s = *line ? sensor_of(line) : NULL;
    if (s) now[n++] = s;
  }
  if (!list || n != have || memcmp(list, now, (size_t)n * sizeof *now)) {
    const Sensor **fresh = malloc((size_t)(n + 1) * sizeof *fresh);
    if (fresh) {
      memcpy(fresh, now, (size_t)n * sizeof *now);
      fresh[n] = NULL;
      list = fresh, have = n;
    }
  }
  *count = have;
  SensorList r = list;
  pthread_mutex_unlock(&mu);
  free(copy);
  return r;
}

// The same for a call of the app's, whose pending exception stays its own.
static SensorList sensors(int *count) {
  jthrowable held = java_hold(vm);
  SensorList l = sensors_now(count);
  java_throw_again(vm, held);
  return l;
}

static char manager;  // ASensorManager: there is one
static void *get_instance(void) { return &manager; }
static void *get_instance_for(const char *package) {
  (void)package;
  return &manager;
}
static int get_list(void *m, SensorList *out) {
  if (!m) return BAD_VALUE;
  int n;
  SensorList l = sensors(&n);
  if (out) *out = l;
  return n;
}
static ssize_t get_dynamic_list(void *m, SensorList *out) {
  static const Sensor *const none[1];
  if (!m) return BAD_VALUE;
  if (out) *out = none;
  return 0;
}
static const Sensor *find(void *m, int type, int wake) {  // wake -1: either
  int n;
  SensorList l = m ? sensors(&n) : NULL;
  for (int i = 0; l && i < n; i++) {
    if (l[i]->type == type && (wake < 0 || l[i]->wake == wake)) return l[i];
  }
  return NULL;
}
static const Sensor *get_default(void *m, int type) { return find(m, type, -1); }
static const Sensor *get_default_ex(void *m, int type, uint32_t wake) { return find(m, type, (wake & 0xff) != 0); }

static const char *s_name(const Sensor *s) { return s ? s->name : NULL; }
static const char *s_vendor(const Sensor *s) { return s ? s->vendor : NULL; }
static const char *s_string_type(const Sensor *s) { return s ? s->string_type : NULL; }
static int s_type(const Sensor *s) { return s ? s->type : -1; }
static float s_resolution(const Sensor *s) { return s ? s->resolution : __builtin_nanf(""); }
static int s_min_delay(const Sensor *s) { return s ? s->min_delay : BAD_VALUE; }
static int s_fifo(const Sensor *s) { return s ? 0 : BAD_VALUE; }
static int s_mode(const Sensor *s) { return s ? s->mode : -1; }
static int s_wake(const Sensor *s) { return s && s->wake; }
static int s_handle(const Sensor *s) { return s ? s->handle : -1; }
static int s_no_direct(const Sensor *s) {
  (void)s;
  return 0;
}

// ---- queues ---------------------------------------------------------------------------------------------------------

static Queue *create_queue(void *m, void *looper, int ident, int (*cb)(int, int, void *), void *data) {
  int (*add)(void *, int, int, int, int (*)(int, int, void *), void *) = alooper_lookup("ALooper_addFd");
  int fds[2];
  if (!m || !looper) return NULL;
  jthrowable held = java_hold(vm);
  int usable = env_for_call() != NULL;
  java_throw_again(vm, held);
  if (!usable || pipe(fds)) return NULL;
  for (int i = 0; i < 2; i++) {
    fcntl(fds[i], F_SETFL, O_NONBLOCK);
    fcntl(fds[i], F_SETFD, FD_CLOEXEC);
  }
  Queue *q = calloc(1, sizeof *q);
  if (!q || add(looper, fds[0], ident, EV_INPUT, cb, data) != 1) {
    close(fds[0]);
    close(fds[1]);
    free(q);
    return NULL;
  }
  q->looper = looper, q->rd = fds[0], q->wr = fds[1];
  ((void (*)(void *))alooper_lookup("ALooper_acquire"))(looper);
  pthread_mutex_lock(&mu);
  q->id = ++last_id;
  q->next = queues;
  queues = q;
  pthread_mutex_unlock(&mu);
  return q;
}
static int destroy_queue(void *m, Queue *q) {
  if (!m || !q) return BAD_VALUE;
  jthrowable held = java_hold(vm);
  JNIEnv *env = env_for_call();
  if (env) {
    (*env)->CallStaticVoidMethodA(env, helper, m_destroy, (const jvalue[]){{.j = q->id}});
    threw(env);
  }
  java_throw_again(vm, held);
  pthread_mutex_lock(&mu);
  for (Queue **p = &queues; *p; p = &(*p)->next) {
    if (*p == q) {
      *p = q->next;
      break;
    }
  }
  pthread_mutex_unlock(&mu);
  ((int (*)(void *, int))alooper_lookup("ALooper_removeFd"))(q->looper, q->rd);
  ((void (*)(void *))alooper_lookup("ALooper_release"))(q->looper);
  close(q->rd);
  close(q->wr);
  free(q);
  return OK;
}

static int enable(Queue *q, const Sensor *s, int32_t us, int only_running) {
  if (!q || !s || us < 0) return BAD_VALUE;
  jthrowable held = java_hold(vm);
  JNIEnv *env = env_for_call();
  int r = BAD_VALUE;
  if (env) {
    r = (*env)->CallStaticIntMethodA(env, helper, m_enable,
                                     (const jvalue[]){{.j = q->id}, {.i = s->handle}, {.i = us}, {.z = (jboolean)only_running}});
    if (threw(env)) r = BAD_VALUE;
  }
  java_throw_again(vm, held);
  return r;
}
static int enable_sensor(Queue *q, const Sensor *s) { return enable(q, s, 200000, 0); }  // SENSOR_DELAY_NORMAL
static int register_sensor(Queue *q, const Sensor *s, int32_t us, int64_t latency) {
  return latency < 0 ? BAD_VALUE : enable(q, s, us, 0);  // no batches: no sensor here has a FIFO
}
static int set_rate(Queue *q, const Sensor *s, int32_t us) { return enable(q, s, us, 1); }
static int disable_sensor(Queue *q, const Sensor *s) {
  if (!q || !s) return BAD_VALUE;
  jthrowable held = java_hold(vm);
  JNIEnv *env = env_for_call();
  int r = BAD_VALUE;
  if (env) {
    r = (*env)->CallStaticIntMethodA(env, helper, m_disable, (const jvalue[]){{.j = q->id}, {.i = s->handle}});
    if (threw(env)) r = BAD_VALUE;
  }
  java_throw_again(vm, held);
  return r;
}
static int has_events(Queue *q) {
  if (!q) return BAD_VALUE;
  pthread_mutex_lock(&mu);
  int r = q->count > 0;
  pthread_mutex_unlock(&mu);
  return r;
}
static ssize_t get_events(Queue *q, Event *out, size_t max) {
  if (!q || !out) return BAD_VALUE;
  size_t n = 0;
  pthread_mutex_lock(&mu);
  int had = q->count > 0;
  for (; n < max && q->count; n++, q->count--) {
    out[n] = q->events[q->first];
    q->first = (q->first + 1) % ROOM;
  }
  char c;
  if (had && !q->count) (void)!read(q->rd, &c, 1);
  pthread_mutex_unlock(&mu);
  return (ssize_t)n;
}
static int additional_info(Queue *q, uint32_t on) {  // no sensor here has any to tell
  (void)on;
  return q ? OK : BAD_VALUE;
}

static int no_channel(void) { return NO_MEMORY; }  // what a manager gives whose service makes no direct connection
static void destroy_channel(void *m, int id) { (void)m, (void)id; }
static int no_report(void) { return BAD_VALUE; }

void *sensors_lookup(const char *name) {
  if (strncmp(name, "ASensor", 7)) return NULL;
#define E(name, fn) {name, (void *)(fn)}
  static const struct { const char *name; void *fn; } table[] = {
      E("ASensorManager_getInstance", get_instance), E("ASensorManager_getInstanceForPackage", get_instance_for),
      E("ASensorManager_getSensorList", get_list), E("ASensorManager_getDynamicSensorList", get_dynamic_list),
      E("ASensorManager_getDefaultSensor", get_default), E("ASensorManager_getDefaultSensorEx", get_default_ex),
      E("ASensorManager_createEventQueue", create_queue), E("ASensorManager_destroyEventQueue", destroy_queue),
      E("ASensorManager_createSharedMemoryDirectChannel", no_channel),
      E("ASensorManager_createHardwareBufferDirectChannel", no_channel),
      E("ASensorManager_destroyDirectChannel", destroy_channel), E("ASensorManager_configureDirectReport", no_report),
      E("ASensorEventQueue_registerSensor", register_sensor), E("ASensorEventQueue_enableSensor", enable_sensor),
      E("ASensorEventQueue_disableSensor", disable_sensor), E("ASensorEventQueue_setEventRate", set_rate),
      E("ASensorEventQueue_hasEvents", has_events), E("ASensorEventQueue_getEvents", get_events),
      E("ASensorEventQueue_requestAdditionalInfoEvents", additional_info),
      E("ASensor_getName", s_name), E("ASensor_getVendor", s_vendor), E("ASensor_getStringType", s_string_type),
      E("ASensor_getType", s_type), E("ASensor_getResolution", s_resolution), E("ASensor_getMinDelay", s_min_delay),
      E("ASensor_getFifoMaxEventCount", s_fifo), E("ASensor_getFifoReservedEventCount", s_fifo),
      E("ASensor_getReportingMode", s_mode), E("ASensor_isWakeUpSensor", s_wake), E("ASensor_getHandle", s_handle),
      E("ASensor_isDirectChannelTypeSupported", s_no_direct), E("ASensor_getHighestDirectReportRateLevel", s_no_direct),
  };
#undef E
  for (size_t i = 0; i < sizeof table / sizeof table[0]; i++) {
    if (!strcmp(name, table[i].name)) return table[i].fn;
  }
  return NULL;
}
