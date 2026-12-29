// libOpenSLES for loaded ELF code, on macOS and Linux alike: an engine, its output mix, players that play and recorders
// that fill buffers of PCM through a buffer queue. The sound goes through a dev.apksim.video.OpenSles, an AudioTrack or
// an AudioRecord, so it is muted, mixed, tapped and granted as an app's other sound is. Answers follow the results
// Android's own implementation gives, including those for what a device refuses. Not here, and refused as a feature a
// device may lack: decoding from a URI, a file or a buffer queue, seeking, mute/solo by channel, prefetch status, the
// audio effects, MIDI, 3D sound, LEDs and vibrators (docs/internals/native.md "OpenSL ES").
//
// Arguments: a 16-bit one (SLmillibel, SLpermille) is taken as 32 bits and cut here, as an Android caller leaves the
// rest of the register undefined and clang on a Mac takes it as extended.
#include <errno.h>
#include <jni.h>
#include <math.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "elfloader.h"
#include "javathread.h"

typedef uint32_t Result;
enum {
  OK = 0, PRECONDITIONS = 1, INVALID = 2, NO_MEMORY = 3, RESOURCE = 4, INSUFFICIENT = 7, CONTENT_UNSUPPORTED = 9,
  UNSUPPORTED = 12, CONTROL_LOST = 16
};
enum { UNREALIZED = 1, REALIZED = 2 };
enum { STOPPED = 1, PAUSED = 2, PLAYING = 3, RECORDING = 3 };
enum { AT_END = 1, AT_MARKER = 2, AT_PERIOD = 4, MOVING = 8, STALLED = 16, EVENTS = 31, RECORD_EVENTS = 63 };
enum { ASYNC_TERMINATION = 2 };
enum { MAX_CHANNELS = 8, AHEAD_MS = 40, CHUNK_MS = 10 };
#define TIME_UNKNOWN 0xffffffffu
#define DEFAULT_OUTPUT 0xfffffffeu
#define DEFAULT_INPUT 0xffffffffu

typedef const struct {
  uint32_t low;
  uint16_t mid, high, seq;
  uint8_t node[6];
} *Iid;
typedef struct Object Object;
typedef struct Itf { const void *const *vtbl; Object *o; } Itf;  // what the app has: a pointer to a pointer to functions
typedef const Itf *Self;

enum Kind { ENGINE, MIX, PLAYER, RECORDER };
enum Slot { OBJECT, DYNAMIC, ENGINE_ITF, MIX_ITF, REVERB, PLAY, QUEUE, VOLUME, SEND, CONFIG, RECORD, SLOTS };

typedef void (*ObjectCallback)(Self, const void *, uint32_t event, Result, uint32_t param, void *itf);
typedef void (*EventCallback)(Self, void *, uint32_t event);
typedef void (*QueueCallback)(Self, void *);
typedef struct { const uint8_t *data; uint32_t size; } Buffer;

struct Object {
  enum Kind kind;
  Itf itf[SLOTS];
  uint32_t exposed;  // bits of the slots GetInterface answers
  uint32_t gotten;
  pthread_mutex_t lock;  // held for no call of the app's or of Java
  pthread_cond_t changed;
  int refs;     // the app's and each thread's
  int dead;     // Destroy was called: a thread leaves, and touches no buffer of the app's
  int running;  // callbacks of the app's that are running
  int users;    // a mix's: the players that play into it
  uint32_t state;
  int32_t priority, preemptable;
  ObjectCallback on_object;
  void *on_object_context;

  // A player or a recorder
  uint32_t rate, channels, bits, encoding;  // encoding: AudioFormat's, of what Java takes
  int is_float;
  uint32_t frame_in, frame_out;  // bytes of a frame, the app's and Java's
  Object *mix;
  int32_t stream, preset, performance;
  jobject java;
  uint8_t *chunk;         // CHUNK_MS of sound, a direct buffer to Java
  jobject chunk_buffer;
  uint32_t chunk_frames;
  uint32_t mode;  // STOPPED...
  Buffer *queue;
  uint32_t capacity, front, count, index, consumed;
  int pending;  // a buffer is finished and its callback has not run
  int flush;
  QueueCallback on_queue;
  void *on_queue_context;
  EventCallback on_event;
  void *on_event_context;
  uint32_t events, marker, period, next_period;
  int marker_set, marker_passed;
  uint32_t limit;
  uint32_t written, base;  // frames given to Java since its last flush, and which of them position 0 is
  int ended;               // what was written plays out, then position is 0 again
  uint64_t recorded;
  int32_t level, position;
  int muted, stereo, new_volume;
  int32_t send_direct, send_level;
  int send_on;
};

static __thread Object *calling;  // whose callback this thread is in

// ---- Java -----------------------------------------------------------------------------------------------------------

static JavaVM *vm;
static jclass sles;
static jmethodID m_player, m_recorder, m_start, m_pause, m_flush, m_write, m_played, m_read, m_volume, m_release;

// The class only, at the load of a library: its methods are looked up, and it is initialized, at the first use.
void opensles_init(void *jenv) {
  JNIEnv *env = jenv;
  if (sles) return;
  (*env)->GetJavaVM(env, &vm);
  jclass c = (*env)->FindClass(env, "dev/apksim/video/OpenSles");
  if (c) sles = (*env)->NewGlobalRef(env, c);
  else (*env)->ExceptionClear(env);
}

static int threw(JNIEnv *env) {
  if (!(*env)->ExceptionCheck(env)) return 0;
  fprintf(stderr, "[apksim] OpenSL ES: ");
  (*env)->ExceptionDescribe(env);
  (*env)->ExceptionClear(env);
  return 1;
}

static pthread_once_t once = PTHREAD_ONCE_INIT;
static int have_methods;
static JNIEnv *thread_env(void) { return java_env(vm); }
static void find_methods(void) {
  JNIEnv *env = thread_env();
  if (!env) return;
  m_player = (*env)->GetStaticMethodID(env, sles, "player", "(IIII)Ldev/apksim/video/OpenSles;");
  if (m_player) m_recorder = (*env)->GetStaticMethodID(env, sles, "recorder", "(IIII)Ldev/apksim/video/OpenSles;");
  if (m_recorder) m_start = (*env)->GetMethodID(env, sles, "start", "()V");
  if (m_start) m_pause = (*env)->GetMethodID(env, sles, "pause", "()V");
  if (m_pause) m_flush = (*env)->GetMethodID(env, sles, "flush", "()V");
  if (m_flush) m_write = (*env)->GetMethodID(env, sles, "write", "(Ljava/nio/ByteBuffer;I)I");
  if (m_write) m_played = (*env)->GetMethodID(env, sles, "played", "()I");
  if (m_played) m_read = (*env)->GetMethodID(env, sles, "read", "(Ljava/nio/ByteBuffer;I)I");
  if (m_read) m_volume = (*env)->GetMethodID(env, sles, "volume", "(F)V");
  if (m_volume) m_release = (*env)->GetMethodID(env, sles, "release", "()V");
  have_methods = !threw(env) && m_release;
}
static JNIEnv *env_for_call(void) {
  if (!sles) return NULL;
  pthread_once(&once, find_methods);
  return have_methods ? thread_env() : NULL;
}

static void call(JNIEnv *env, Object *o, jmethodID m) {
  (*env)->CallVoidMethodA(env, o->java, m, NULL);
  threw(env);
}
static uint32_t played(JNIEnv *env, Object *o) {
  uint32_t n = (uint32_t)(*env)->CallIntMethodA(env, o->java, m_played, NULL);
  return threw(env) ? 0 : n;
}
static int transfer(JNIEnv *env, Object *o, jmethodID m, uint32_t offset, uint32_t bytes) {
  if (offset) memmove(o->chunk, o->chunk + offset, bytes);
  int n = (*env)->CallIntMethodA(env, o->java, m, (const jvalue[]){{.l = o->chunk_buffer}, {.i = (jint)bytes}});
  return threw(env) ? -1 : n;
}

// The end of a thread of apksim's. A callback of the app's may have attached it itself, which java_env does not see.
static void thread_done(void) {
  java_run_app_destructors();  // of what a callback of the app's left on this thread
  if (vm) (*vm)->DetachCurrentThread(vm);
}

// ---- objects --------------------------------------------------------------------------------------------------------

static void lock(Object *o) { pthread_mutex_lock(&o->lock); }
static void unlock(Object *o) { pthread_mutex_unlock(&o->lock); }

// Waits, with the lock, for a change or this long.
static void wait_ms(Object *o, uint32_t ms) {
  struct timespec t;
  clock_gettime(CLOCK_REALTIME, &t);
  t.tv_nsec += (long)ms * 1000000;
  t.tv_sec += t.tv_nsec / 1000000000;
  t.tv_nsec %= 1000000000;
  pthread_cond_timedwait(&o->changed, &o->lock, &t);
}

static void unref(Object *o) {
  lock(o);
  int left = --o->refs;
  unlock(o);
  if (left) return;
  jthrowable held = o->java || o->chunk_buffer ? java_hold(vm) : NULL;
  JNIEnv *env = o->java || o->chunk_buffer ? env_for_call() : NULL;
  if (env) {
    if (o->java) {
      call(env, o, m_release);
      (*env)->DeleteGlobalRef(env, o->java);
    }
    if (o->chunk_buffer) (*env)->DeleteGlobalRef(env, o->chunk_buffer);
  }
  java_throw_again(vm, held);
  pthread_mutex_destroy(&o->lock);
  pthread_cond_destroy(&o->changed);
  free(o->queue);
  free(o->chunk);
  free(o);
}

// Runs a callback of the app's; with the lock before and after, not during.
#define CALLBACK(o, invoke) do { \
    Object *outer = calling; \
    calling = (o); \
    (o)->running++; \
    unlock(o); \
    invoke; \
    lock(o); \
    (o)->running--; \
    calling = outer; \
    pthread_cond_broadcast(&(o)->changed); \
  } while (0)

static void event(Object *o, uint32_t what) {
  EventCallback fn = o->on_event;
  void *context = o->on_event_context;
  if (!fn || !(o->events & what) || o->dead) return;
  Self self = &o->itf[o->kind == PLAYER ? PLAY : RECORD];
  CALLBACK(o, ((EventCallback)DBT_ENTRY(fn))(self, context, what));
}

static void queue_callback(Object *o) {
  o->pending = 0;
  QueueCallback fn = o->on_queue;
  void *context = o->on_queue_context;
  if (fn && !o->dead) CALLBACK(o, ((QueueCallback)DBT_ENTRY(fn))(&o->itf[QUEUE], context));
}

static uint32_t to_ms(const Object *o, uint64_t frames) { return (uint32_t)(frames * 1000 / o->rate); }

static void position_events(Object *o, uint32_t ms) {
  if (o->marker_set && !o->marker_passed && ms >= o->marker) {
    o->marker_passed = 1;
    event(o, AT_MARKER);
  }
  if ((o->events & AT_PERIOD) && o->period && ms >= o->next_period) {
    o->next_period = ms - ms % o->period + o->period;
    event(o, AT_PERIOD);
  }
}

// The front buffer is done with.
static void dequeue(Object *o) {
  o->front = (o->front + 1) % o->capacity;
  o->count--;
  o->index++;
  o->consumed = 0;
  o->pending = 1;
}

// ---- a player's thread: the only one to change what its output does ----------------------------------------------------

// Frames of the app's to Java's.
static void convert(const Object *o, uint8_t *to, const uint8_t *from, uint32_t frames) {
  uint32_t samples = frames * o->channels;
  if (o->frame_in == o->frame_out) {
    memcpy(to, from, (size_t)frames * o->frame_in);
    return;
  }
  for (uint32_t i = 0; i < samples; i++) {  // packed 24 bits
    int32_t v = (int32_t)((uint32_t)from[i * 3] << 8 | (uint32_t)from[i * 3 + 1] << 16 | (uint32_t)from[i * 3 + 2] << 24);
    float f = (float)v / 2147483648.f;
    memcpy(to + i * 4, &f, 4);
  }
}
static void ints_to_floats(const Object *o, uint8_t *data, uint32_t frames) {
  if (o->bits != 32 || o->is_float) return;
  for (uint32_t i = 0; i < frames * o->channels; i++) {
    int32_t v;
    memcpy(&v, data + i * 4, 4);
    float f = (float)((double)v / 2147483648.);
    memcpy(data + i * 4, &f, 4);
  }
}

// Gives Java what the chunk has, in full unless playing ends. The output holds more than is ever ahead, so it takes it at once.
static void write_chunk(JNIEnv *env, Object *o, uint32_t frames) {
  uint32_t done = 0, bytes = frames * o->frame_out;
  while (done < bytes && !o->dead) {
    unlock(o);
    int n = transfer(env, o, m_write, 0, bytes - done);
    if (n > 0 && (uint32_t)n < bytes - done) memmove(o->chunk, o->chunk + n, bytes - done - (uint32_t)n);
    lock(o);
    if (n < 0) {  // it plays nothing: keep the time it would take
      wait_ms(o, frames * 1000 / o->rate + 1);
      return;
    }
    done += (uint32_t)n;
    o->written += (uint32_t)n / o->frame_out;
    if (done < bytes) wait_ms(o, 5);
  }
}

static void *player_main(void *arg) {
  Object *o = arg;
  JNIEnv *env = env_for_call();
  int going = 0;
  lock(o);
  while (env && !o->dead) {
    if (o->new_volume) {
      o->new_volume = 0;
      float gain = o->muted || o->level == -32768 ? 0 : powf(10, (float)o->level / 2000);
      unlock(o);
      (*env)->CallVoidMethodA(env, o->java, m_volume, (const jvalue[]){{.f = gain}});
      threw(env);
      lock(o);
      continue;
    }
    int playing = o->mode == PLAYING;
    if (playing && o->pending) {
      queue_callback(o);
      continue;
    }
    uint32_t ahead = 0;
    if (going) {
      unlock(o);
      uint32_t head = played(env, o);
      lock(o);
      ahead = o->written - head;
      if (playing && !o->ended) {
        int32_t at = (int32_t)(head - o->base);
        position_events(o, to_ms(o, at > 0 ? (uint32_t)at : 0));
        if (o->mode != PLAYING || o->pending || o->dead) continue;
      }
    }
    if (o->mode == PAUSED && !o->ended) {
      if (going || o->flush) {
        int flush = o->flush, was = going;
        o->flush = going = 0;
        unlock(o);
        if (was) call(env, o, m_pause);
        if (flush) call(env, o, m_flush);
        lock(o);
        if (flush) o->written = o->base = 0;
        continue;
      }
    } else if (playing && o->count) {
      if (o->flush) {  // cleared while stopped and playing again before this thread saw it: what was written goes unheard
        int was = going;
        o->flush = going = o->ended = 0;
        unlock(o);
        if (was) call(env, o, m_pause);
        call(env, o, m_flush);
        lock(o);
        o->written = o->base = 0;
        continue;
      }
      if (o->ended) {  // goes on before what was left had played out
        o->ended = 0;
        o->base = o->written;
      }
      if (!going) {
        going = 1;
        unlock(o);
        call(env, o, m_start);
        lock(o);
        event(o, MOVING);
        continue;
      }
      uint32_t most = o->rate * AHEAD_MS / 1000;
      if (ahead > most) {
        wait_ms(o, (ahead - most) * 1000 / o->rate + 1);
        continue;
      }
      Buffer *b = &o->queue[o->front];
      uint32_t frames = (b->size - o->consumed) / o->frame_in;
      if (frames > o->chunk_frames) frames = o->chunk_frames;
      convert(o, o->chunk, b->data + o->consumed, frames);
      ints_to_floats(o, o->chunk, frames);
      o->consumed += frames * o->frame_in;
      if (b->size - o->consumed < o->frame_in) dequeue(o);
      if (frames) write_chunk(env, o, frames);
      continue;
    } else if (o->ended || (playing && going)) {
      if (ahead) {  // the end is when the last frame is heard: an app may destroy the player on being told
        wait_ms(o, ahead * 1000 / o->rate + 1);
        continue;
      }
      if (!o->ended) {  // ran out: Android stops the track, so that it starts sooner with the next buffer
        o->ended = 1;
        event(o, AT_END);
        continue;
      }
      int was = going;
      going = 0;
      unlock(o);
      if (was) call(env, o, m_pause);
      call(env, o, m_flush);
      lock(o);
      o->written = o->base = 0;
      o->ended = o->flush = 0;
      continue;
    } else {
      o->flush = 0;  // stopped and played out: there is nothing left to drop
    }
    pthread_cond_wait(&o->changed, &o->lock);
  }
  unlock(o);
  unref(o);
  thread_done();
  return NULL;
}

// ---- a recorder's thread -----------------------------------------------------------------------------------------------

static void *recorder_main(void *arg) {
  Object *o = arg;
  JNIEnv *env = env_for_call();
  int going = 0;
  lock(o);
  while (env && !o->dead) {
    if ((o->mode == RECORDING) != going) {
      going = !going;
      unlock(o);
      call(env, o, going ? m_start : m_pause);
      lock(o);
      if (going) event(o, MOVING);
      continue;
    }
    if (!going) {
      pthread_cond_wait(&o->changed, &o->lock);
      continue;
    }
    unlock(o);
    int n = transfer(env, o, m_read, 0, o->chunk_frames * o->frame_out);
    lock(o);
    if (n <= 0) {
      wait_ms(o, CHUNK_MS);
      continue;
    }
    o->recorded += (uint32_t)n / o->frame_out;
    // Sound that finds no buffer queued is lost, as on a device.
    for (uint32_t from = 0; from < (uint32_t)n && o->count && !o->dead && o->mode == RECORDING;) {
      Buffer *b = &o->queue[o->front];
      uint32_t bytes = b->size - o->consumed;
      if (bytes > (uint32_t)n - from) bytes = (uint32_t)n - from;
      memcpy((uint8_t *)b->data + o->consumed, o->chunk + from, bytes);
      from += bytes;
      o->consumed += bytes;
      if (o->consumed < b->size) continue;
      dequeue(o);
      queue_callback(o);
    }
    position_events(o, to_ms(o, o->recorded));
  }
  unlock(o);
  unref(o);
  thread_done();
  return NULL;
}

// ---- SLObjectItf ------------------------------------------------------------------------------------------------------

static Result realize_java(Object *o) {
  if (o->kind != PLAYER && o->kind != RECORDER) return OK;
  JNIEnv *env = env_for_call();
  if (!env) return RESOURCE;
  int player = o->kind == PLAYER;
  jvalue args[] = {{.i = (jint)o->rate}, {.i = (jint)o->channels}, {.i = (jint)o->encoding}, {.i = player ? o->stream : o->preset}};
  jobject java = (*env)->CallStaticObjectMethodA(env, sles, player ? m_player : m_recorder, args);
  if (threw(env)) return CONTENT_UNSUPPORTED;
  if (!java) return CONTENT_UNSUPPORTED;  // what a device says when AudioTrack or AudioRecord is refused
  o->java = (*env)->NewGlobalRef(env, java);
  (*env)->DeleteLocalRef(env, java);
  o->chunk_frames = o->rate * CHUNK_MS / 1000;
  size_t size = (size_t)o->chunk_frames * o->frame_out;
  o->chunk = malloc(size);
  jobject buffer = o->chunk ? (*env)->NewDirectByteBuffer(env, o->chunk, (jlong)size) : NULL;
  if (buffer) {
    o->chunk_buffer = (*env)->NewGlobalRef(env, buffer);
    (*env)->DeleteLocalRef(env, buffer);
  }
  Result result = NO_MEMORY;
  if (!threw(env) && o->chunk_buffer) {
    pthread_attr_t attr;
    pthread_t thread;
    pthread_attr_init(&attr);
    pthread_attr_setdetachstate(&attr, PTHREAD_CREATE_DETACHED);
    pthread_attr_setstacksize(&attr, 2 << 20);  // the app's callback and the JVM's frames
    lock(o);
    o->refs++;
    unlock(o);
    if (!pthread_create(&thread, &attr, player ? player_main : recorder_main, o)) result = OK;
    else unref(o);
    pthread_attr_destroy(&attr);
  }
  if (result == OK) return OK;
  call(env, o, m_release);
  (*env)->DeleteGlobalRef(env, o->java);
  if (o->chunk_buffer) (*env)->DeleteGlobalRef(env, o->chunk_buffer);
  free(o->chunk);
  o->java = o->chunk_buffer = NULL;
  o->chunk = NULL;
  return result;
}

static Result realize(Object *o) {
  if (o->kind != PLAYER && o->kind != RECORDER) return OK;
  jthrowable held = java_hold(vm);
  Result r = realize_java(o);
  java_throw_again(vm, held);
  return r;
}

static void *tell_realized(void *arg) {
  Object *o = arg;
  lock(o);
  ObjectCallback fn = o->on_object;
  void *context = o->on_object_context;
  if (fn && !o->dead) CALLBACK(o, ((ObjectCallback)DBT_ENTRY(fn))(&o->itf[OBJECT], context, ASYNC_TERMINATION, OK, REALIZED, NULL));
  unlock(o);
  unref(o);
  thread_done();
  return NULL;
}

static Result object_realize(Self self, uint32_t async) {
  Object *o = self->o;
  lock(o);
  int fresh = o->state == UNREALIZED;
  if (fresh) o->state = 0;  // being realized
  unlock(o);
  if (!fresh) return PRECONDITIONS;
  Result r = realize(o);
  lock(o);
  o->state = r == OK ? REALIZED : UNREALIZED;
  ObjectCallback fn = async ? o->on_object : NULL;
  void *context = o->on_object_context;
  pthread_t thread;
  if (fn && r == OK && o->kind != ENGINE) {  // from another thread, which an app that holds a lock here counts on
    o->refs++;
    if (!pthread_create(&thread, NULL, tell_realized, o)) {
      pthread_detach(thread);
      fn = NULL;
    } else {
      o->refs--;
    }
  }
  uint32_t state = o->state;
  unlock(o);
  if (fn) ((ObjectCallback)DBT_ENTRY(fn))(self, context, ASYNC_TERMINATION, r, state, NULL);
  return async ? OK : r;
}
static Result object_resume(Self self, uint32_t async) { (void)self; (void)async; return PRECONDITIONS; }  // never suspended
static Result object_get_state(Self self, uint32_t *out) {
  if (!out) return INVALID;
  lock(self->o);
  *out = self->o->state ? self->o->state : UNREALIZED;
  unlock(self->o);
  return OK;
}

static Iid const *iid_named(const char *name);
static int same(Iid a, Iid b) { return a == b || (a && b && !memcmp(a, b, 16)); }

// The interfaces of each kind of object: those every one has, and those the app asks for.
static const struct { const char *iid; enum Slot slot; uint8_t always, on_request; } itfs[] = {
#define ON(kind) (1 << kind)
    {"SL_IID_OBJECT", OBJECT, ON(ENGINE) | ON(MIX) | ON(PLAYER) | ON(RECORDER), 0},
    {"SL_IID_DYNAMICINTERFACEMANAGEMENT", DYNAMIC, ON(ENGINE) | ON(MIX) | ON(PLAYER) | ON(RECORDER), 0},
    {"SL_IID_ENGINE", ENGINE_ITF, ON(ENGINE), 0},
    {"SL_IID_OUTPUTMIX", MIX_ITF, ON(MIX), 0},
    {"SL_IID_ENVIRONMENTALREVERB", REVERB, 0, ON(MIX)},
    {"SL_IID_PLAY", PLAY, ON(PLAYER), 0},
    {"SL_IID_RECORD", RECORD, ON(RECORDER), 0},
    {"SL_IID_BUFFERQUEUE", QUEUE, 0, ON(PLAYER)},
    {"SL_IID_ANDROIDSIMPLEBUFFERQUEUE", QUEUE, 0, ON(PLAYER) | ON(RECORDER)},
    {"SL_IID_VOLUME", VOLUME, 0, ON(PLAYER)},
    {"SL_IID_EFFECTSEND", SEND, 0, ON(PLAYER)},
    {"SL_IID_ANDROIDCONFIGURATION", CONFIG, 0, ON(PLAYER) | ON(RECORDER)},
#undef ON
};
enum { ITFS = sizeof itfs / sizeof itfs[0] };

static int slot_of(enum Kind kind, Iid id) {
  for (int i = 0; i < ITFS; i++) {
    if (((itfs[i].always | itfs[i].on_request) >> kind & 1) && same(id, *iid_named(itfs[i].iid))) return itfs[i].slot;
  }
  return -1;
}

static Result object_get_interface(Self self, Iid id, void *out) {
  if (!out) return INVALID;
  *(const void **)out = NULL;
  if (!id) return INVALID;
  Object *o = self->o;
  int slot = slot_of(o->kind, id);
  if (slot < 0) return UNSUPPORTED;
  lock(o);
  Result r = o->state != REALIZED && slot != OBJECT && slot != DYNAMIC && slot != CONFIG ? PRECONDITIONS
      : !(o->exposed >> slot & 1) ? UNSUPPORTED : OK;
  if (r == OK) {
    o->gotten |= 1u << slot;
    *(const void **)out = &o->itf[slot];
  }
  unlock(o);
  return r;
}
static Result object_register(Self self, ObjectCallback fn, void *context) {
  lock(self->o);
  self->o->on_object = fn;
  self->o->on_object_context = context;
  unlock(self->o);
  return OK;
}
static void object_abort(Self self) { (void)self; }  // nothing here is under way for long
// Returns once no callback of the app's runs, unless one of them called this, and no buffer of the app's is touched again.
static void object_destroy(Self self) {
  Object *o = self->o;
  lock(o);
  if (o->users) {  // a mix that players still play into stays, as AOSP ignores this Destroy
    unlock(o);
    return;
  }
  o->dead = 1;
  pthread_cond_broadcast(&o->changed);
  while (o->running > (calling == o)) pthread_cond_wait(&o->changed, &o->lock);
  unlock(o);
  if (o->mix) {
    lock(o->mix);
    o->mix->users--;
    unlock(o->mix);
  }
  unref(o);
}
static Result object_set_priority(Self self, int32_t priority, uint32_t preemptable) {
  self->o->priority = priority;
  self->o->preemptable = preemptable != 0;
  return OK;
}
static Result object_get_priority(Self self, int32_t *priority, uint32_t *preemptable) {
  if (!priority || !preemptable) return INVALID;
  *priority = self->o->priority;
  *preemptable = (uint32_t)self->o->preemptable;
  return OK;
}
static Result object_set_loss(Self self, int32_t n, Iid *ids, uint32_t enabled) {
  (void)self; (void)n; (void)ids; (void)enabled;
  return OK;
}
#define F(fn) ((const void *)(fn))
static const void *const object_vtbl[] = {F(object_realize), F(object_resume), F(object_get_state), F(object_get_interface),
    F(object_register), F(object_abort), F(object_destroy), F(object_set_priority), F(object_get_priority), F(object_set_loss)};

// SLDynamicInterfaceManagementItf: an object has the interfaces it was made with.
static Result dynamic_add(Self self, Iid id, uint32_t async) { (void)self; (void)async; return id ? UNSUPPORTED : INVALID; }
static Result dynamic_remove(Self self, Iid id) { (void)self; return id ? PRECONDITIONS : INVALID; }
static Result dynamic_register(Self self, void *fn, void *context) { (void)self; (void)fn; (void)context; return OK; }
static const void *const dynamic_vtbl[] = {F(dynamic_add), F(dynamic_remove), F(dynamic_add), F(dynamic_register)};

// ---- SLOutputMixItf and its reverb --------------------------------------------------------------------------------------

static Result mix_devices(Self self, int32_t *n, uint32_t *ids) {
  (void)self;
  if (!n) return INVALID;
  if (ids) {
    if (*n < 1) return INSUFFICIENT;
    ids[0] = DEFAULT_OUTPUT;
  }
  *n = 1;
  return OK;
}
static Result mix_register(Self self, void *fn, void *context) { (void)self; (void)fn; (void)context; return OK; }
static Result mix_reroute(Self self, int32_t n, const uint32_t *ids) {
  (void)self;
  if (n == 0) return OK;
  return n == 1 && ids && ids[0] == DEFAULT_OUTPUT ? OK : INVALID;
}
static const void *const mix_vtbl[] = {F(mix_devices), F(mix_register), F(mix_reroute)};

// The effect itself is not here: every setting answers what a device does when another app has the effect.
static Result reverb_set(Self self, uint32_t v) { (void)self; (void)v; return CONTROL_LOST; }
static Result reverb_get(Self self, void *out) { (void)self; return out ? CONTROL_LOST : INVALID; }
static const void *const reverb_vtbl[] = {
#define PAIR F(reverb_set), F(reverb_get)
    PAIR, PAIR, PAIR, PAIR, PAIR, PAIR, PAIR, PAIR, PAIR, PAIR, F(reverb_get), F(reverb_get)};
#undef PAIR

// ---- SLPlayItf and SLRecordItf ------------------------------------------------------------------------------------------

static Result set_mode(Self self, uint32_t mode) {
  if (mode < STOPPED || mode > PLAYING) return INVALID;
  Object *o = self->o;
  lock(o);
  if (o->mode != mode) {
    if (o->kind == PLAYER && mode == STOPPED) o->ended = 1;
    if (o->mode == STOPPED) {
      o->marker_passed = 0;
      o->next_period = o->period;
      o->recorded = 0;
    }
    o->mode = mode;
    pthread_cond_broadcast(&o->changed);
  }
  unlock(o);
  return OK;
}
static Result get_mode(Self self, uint32_t *out) {
  if (!out) return INVALID;
  lock(self->o);
  *out = self->o->mode;
  unlock(self->o);
  return OK;
}
static Result play_duration(Self self, uint32_t *out) {
  (void)self;
  if (!out) return INVALID;
  *out = TIME_UNKNOWN;
  return OK;
}
static Result play_position(Self self, uint32_t *out) {
  if (!out) return INVALID;
  Object *o = self->o;
  jthrowable held = java_hold(vm);
  JNIEnv *env = env_for_call();
  lock(o);
  int zero = o->ended || !env;
  unlock(o);
  uint32_t head = zero ? 0 : played(env, o);
  java_throw_again(vm, held);
  lock(o);
  int32_t at = zero || o->ended ? 0 : (int32_t)(head - o->base);
  unlock(o);
  *out = to_ms(o, at > 0 ? (uint32_t)at : 0);
  return OK;
}
static Result record_position(Self self, uint32_t *out) {
  if (!out) return INVALID;
  lock(self->o);
  *out = to_ms(self->o, self->o->recorded);
  unlock(self->o);
  return OK;
}
static Result event_register(Self self, EventCallback fn, void *context) {
  lock(self->o);
  self->o->on_event = fn;
  self->o->on_event_context = context;
  unlock(self->o);
  return OK;
}
static Result set_events(Self self, uint32_t mask) {
  Object *o = self->o;
  if (mask & ~(uint32_t)(o->kind == PLAYER ? EVENTS : RECORD_EVENTS)) return INVALID;
  lock(o);
  o->events = mask;
  unlock(o);
  return OK;
}
static Result get_events(Self self, uint32_t *out) {
  if (!out) return INVALID;
  *out = self->o->events;
  return OK;
}
static Result set_marker(Self self, uint32_t ms) {
  lock(self->o);
  self->o->marker = ms;
  self->o->marker_set = 1;
  self->o->marker_passed = 0;
  unlock(self->o);
  return OK;
}
static Result clear_marker(Self self) {
  lock(self->o);
  self->o->marker_set = 0;
  unlock(self->o);
  return OK;
}
static Result get_marker(Self self, uint32_t *out) {
  if (!out) return INVALID;
  if (!self->o->marker_set) return PRECONDITIONS;
  *out = self->o->marker;
  return OK;
}
static Result set_period(Self self, uint32_t ms) {
  if (!ms) return INVALID;
  lock(self->o);
  self->o->period = self->o->next_period = ms;
  unlock(self->o);
  return OK;
}
static Result get_period(Self self, uint32_t *out) {
  if (!out) return INVALID;
  *out = self->o->period;
  return OK;
}
static Result record_limit(Self self, uint32_t ms) {  // kept and not acted on, as Android's
  self->o->limit = ms;
  return OK;
}
static const void *const play_vtbl[] = {F(set_mode), F(get_mode), F(play_duration), F(play_position), F(event_register), F(set_events),
    F(get_events), F(set_marker), F(clear_marker), F(get_marker), F(set_period), F(get_period)};
static const void *const record_vtbl[] = {F(set_mode), F(get_mode), F(record_limit), F(record_position), F(event_register), F(set_events),
    F(get_events), F(set_marker), F(clear_marker), F(get_marker), F(set_period), F(get_period)};

// ---- SLBufferQueueItf, SLAndroidSimpleBufferQueueItf --------------------------------------------------------------------

static Result queue_enqueue(Self self, const void *data, uint32_t size) {
  if (!data || !size) return INVALID;
  Object *o = self->o;
  lock(o);
  Result r = INSUFFICIENT;
  if (o->count < o->capacity) {
    o->queue[(o->front + o->count++) % o->capacity] = (Buffer){data, size};
    pthread_cond_broadcast(&o->changed);
    r = OK;
  }
  unlock(o);
  return r;
}
static Result queue_clear(Self self) {
  Object *o = self->o;
  lock(o);
  o->front = o->count = o->index = o->consumed = 0;
  o->pending = 0;
  if (o->kind == PLAYER && o->mode != PLAYING) o->flush = 1;  // AudioTrack::flush does nothing while playing
  pthread_cond_broadcast(&o->changed);
  unlock(o);
  return OK;
}
static Result queue_state(Self self, uint32_t *out) {
  if (!out) return INVALID;
  lock(self->o);
  out[0] = self->o->count;
  out[1] = self->o->index;
  unlock(self->o);
  return OK;
}
static Result queue_register(Self self, QueueCallback fn, void *context) {
  Object *o = self->o;
  lock(o);
  Result r = o->mode == STOPPED ? OK : PRECONDITIONS;
  if (r == OK) {
    o->on_queue = fn;
    o->on_queue_context = context;
  }
  unlock(o);
  return r;
}
static const void *const queue_vtbl[] = {F(queue_enqueue), F(queue_clear), F(queue_state), F(queue_register)};

// ---- SLVolumeItf, SLEffectSendItf ----------------------------------------------------------------------------------------

static void volume_changed(Object *o) {
  o->new_volume = 1;
  pthread_cond_broadcast(&o->changed);
}
static Result volume_set(Self self, int32_t level) {
  level = (int16_t)level;
  if (level > 0) return INVALID;
  lock(self->o);
  self->o->level = level;
  volume_changed(self->o);
  unlock(self->o);
  return OK;
}
static Result volume_get(Self self, int16_t *out) {
  if (!out) return INVALID;
  *out = (int16_t)self->o->level;
  return OK;
}
static Result volume_max(Self self, int16_t *out) {
  (void)self;
  if (!out) return INVALID;
  *out = 0;
  return OK;
}
static Result volume_mute(Self self, uint32_t mute) {
  lock(self->o);
  self->o->muted = mute != 0;
  volume_changed(self->o);
  unlock(self->o);
  return OK;
}
static Result volume_muted(Self self, uint32_t *out) {
  if (!out) return INVALID;
  *out = (uint32_t)self->o->muted;
  return OK;
}
static Result volume_stereo(Self self, uint32_t on) {
  self->o->stereo = on != 0;
  return OK;
}
static Result volume_is_stereo(Self self, uint32_t *out) {
  if (!out) return INVALID;
  *out = (uint32_t)self->o->stereo;
  return OK;
}
static Result volume_position(Self self, int32_t at) {
  at = (int16_t)at;
  if (at < -1000 || at > 1000) return INVALID;
  self->o->position = at;  // kept, not heard
  return OK;
}
static Result volume_get_position(Self self, int16_t *out) {
  if (!out) return INVALID;
  *out = (int16_t)self->o->position;
  return OK;
}
static const void *const volume_vtbl[] = {F(volume_set), F(volume_get), F(volume_max), F(volume_mute), F(volume_muted), F(volume_stereo),
    F(volume_is_stereo), F(volume_position), F(volume_get_position)};

// The one effect a mix has is its reverb, once the app has its interface.
static int is_aux(Object *o, const void *aux) { return aux && aux == &o->mix->itf[REVERB] && (o->mix->gotten >> REVERB & 1); }
static Result send_enable(Self self, const void *aux, uint32_t on, int32_t level) {
  level = (int16_t)level;
  if (level > 0 || !is_aux(self->o, aux)) return INVALID;
  if (on) return RESOURCE;  // no effect to send to
  self->o->send_level = level;
  return OK;
}
static Result send_enabled(Self self, const void *aux, uint32_t *out) {
  if (!out) return INVALID;
  *out = 0;
  return is_aux(self->o, aux) ? OK : INVALID;
}
static Result send_set_direct(Self self, int32_t level) {
  level = (int16_t)level;
  if (level > 0) return INVALID;
  self->o->send_direct = level;
  return OK;
}
static Result send_get_direct(Self self, int16_t *out) {
  if (!out) return INVALID;
  *out = (int16_t)self->o->send_direct;
  return OK;
}
static Result send_set(Self self, const void *aux, int32_t level) {
  level = (int16_t)level;
  if (level > 0 || !is_aux(self->o, aux)) return INVALID;
  self->o->send_level = level;
  return OK;
}
static Result send_get(Self self, const void *aux, int16_t *out) {
  if (!out || !is_aux(self->o, aux)) return INVALID;
  *out = (int16_t)self->o->send_level;
  return OK;
}
static const void *const send_vtbl[] = {F(send_enable), F(send_enabled), F(send_set_direct), F(send_get_direct), F(send_set), F(send_get)};

// ---- SLAndroidConfigurationItf ------------------------------------------------------------------------------------------

static int32_t *config_value(Object *o, const char *key) {
  if (!strcmp(key, "androidPerformanceMode")) return &o->performance;
  if (o->kind == PLAYER && !strcmp(key, "androidPlaybackStreamType")) return &o->stream;
  if (o->kind == RECORDER && !strcmp(key, "androidRecordingPreset")) return &o->preset;
  return NULL;
}
// AudioSource's of a preset: generic, camcorder, recognition, communication, unprocessed.
static const uint8_t preset_source[] = {0, 0, 5, 6, 7, 9};
static Result config_set(Self self, const char *key, const void *value, uint32_t size) {
  Object *o = self->o;
  if (!key || !value || !size) return INVALID;
  int32_t *at = config_value(o, key);
  if (!at) return INVALID;
  if (size < 4) return INSUFFICIENT;
  int32_t v;
  memcpy(&v, value, 4);
  if (at == &o->performance) {
    if (v < 0 || v > 3) return INVALID;
  } else if (at == &o->stream ? v < 0 || v > 5 : v < 1 || v > 5) {
    return INVALID;
  }
  lock(o);
  Result r = o->state == UNREALIZED ? OK : PRECONDITIONS;
  if (r == OK) *at = at == &o->preset ? preset_source[v] : v;
  unlock(o);
  return r;
}
static Result config_get(Self self, const char *key, uint32_t *size, void *value) {
  Object *o = self->o;
  if (!key || !size) return INVALID;
  int32_t *at = config_value(o, key);
  if (!at) return INVALID;
  uint32_t room = *size;
  *size = 4;
  if (!value) return OK;
  if (room < 4) return INSUFFICIENT;
  int32_t v = *at;
  for (int i = 1; at == &o->preset && i < 6; i++) {
    if (preset_source[i] == *at) v = i;
  }
  memcpy(value, &v, 4);
  return OK;
}
static Result config_proxy(Self self, uint32_t type, void **out) {
  (void)self; (void)type;
  if (!out) return INVALID;
  *out = NULL;
  return UNSUPPORTED;
}
static Result config_release_proxy(Self self, uint32_t type) { (void)self; (void)type; return UNSUPPORTED; }
static const void *const config_vtbl[] = {F(config_set), F(config_get), F(config_proxy), F(config_release_proxy)};

// ---- SLEngineItf ----------------------------------------------------------------------------------------------------------

static const void *const engine_vtbl[];
static const void *const *const vtbls[SLOTS] = {object_vtbl, dynamic_vtbl, engine_vtbl, mix_vtbl, reverb_vtbl, play_vtbl, queue_vtbl,
    volume_vtbl, send_vtbl, config_vtbl, record_vtbl};

// Which slots an object gets for the interfaces an app lists: one it requires and cannot have fails the call.
static Result wanted(enum Kind kind, uint32_t n, const Iid *ids, const uint32_t *required, uint32_t *slots) {
  *slots = 0;
  for (int i = 0; i < ITFS; i++) {
    if (itfs[i].always >> kind & 1) *slots |= 1u << itfs[i].slot;
  }
  if (!n) return OK;
  if (!ids || !required) return INVALID;
  Result r = OK;
  for (uint32_t i = 0; i < n; i++) {
    if (!ids[i]) return INVALID;
    int slot = slot_of(kind, ids[i]);
    if (slot >= 0) *slots |= 1u << slot;
    else if (required[i]) r = UNSUPPORTED;
  }
  return r;
}

static Object *new_object(enum Kind kind, uint32_t slots) {
  Object *o = calloc(1, sizeof *o);
  if (!o) return NULL;
  o->kind = kind;
  o->exposed = slots;
  o->state = UNREALIZED;
  o->refs = 1;
  for (int i = 0; i < SLOTS; i++) o->itf[i] = (Itf){vtbls[i], o};
  pthread_mutex_init(&o->lock, NULL);
  pthread_cond_init(&o->changed, NULL);
  return o;
}

// A SLDataFormat_PCM, or the Android one with a representation.
static Result pcm_format(Object *o, const uint32_t *f) {
  if (!f) return INVALID;
  if (f[0] != 2 && f[0] != 4) return CONTENT_UNSUPPORTED;
  uint32_t channels = f[1], mhz = f[2], bits = f[3], container = f[4], mask = f[5], endian = f[6];
  uint32_t kind = f[0] == 4 ? f[7] : bits == 8 ? 2 : 1;  // 1 signed, 2 unsigned, 3 float
  if (!channels) return INVALID;
  if (channels > MAX_CHANNELS) return CONTENT_UNSUPPORTED;
  if (!mhz) return INVALID;
  if (mhz < 8000000 || mhz > 192000000) return CONTENT_UNSUPPORTED;
  if (!bits || container < bits) return INVALID;
  if (kind < 1 || kind > 3) return INVALID;
  if (container != bits || endian != 2) return endian == 1 || endian == 2 ? CONTENT_UNSUPPORTED : INVALID;
  if (kind == 3 ? bits != 32 : kind == 2 ? bits != 8 : bits != 16 && bits != 24 && bits != 32) return CONTENT_UNSUPPORTED;
  if (mask && (uint32_t)__builtin_popcount(mask & 0x3fffffff) != channels) return INVALID;
  o->rate = mhz / 1000;
  o->channels = channels;
  o->bits = bits;
  o->is_float = kind == 3;
  o->encoding = bits == 8 ? 3 : bits == 16 ? 2 : 4;  // AudioFormat.ENCODING_PCM_8BIT, _16BIT, _FLOAT
  o->frame_in = channels * bits / 8;
  o->frame_out = channels * (bits == 8 ? 1 : bits == 16 ? 2 : 4);
  return OK;
}

static Result buffer_queue(Object *o, const uint32_t *locator) {
  if (!locator) return INVALID;
  if (locator[0] != 6 && locator[0] != 0x800007bd) return CONTENT_UNSUPPORTED;
  if (!locator[1] || locator[1] > 0xffff) return INVALID;
  o->capacity = locator[1];
  o->queue = calloc(o->capacity, sizeof *o->queue);
  return o->queue ? OK : NO_MEMORY;
}

typedef struct { const uint32_t *locator; const uint32_t *format; } Data;  // SLDataSource, SLDataSink
typedef struct { uint32_t type, device, id; Self object; } InputLocator;   // SLDataLocator_IODevice
typedef struct { uint32_t type; Self mix; } MixLocator;                    // SLDataLocator_OutputMix

static Result create(enum Kind kind, Self *out, const Data *source, const Data *sink, uint32_t n, const Iid *ids, const uint32_t *required) {
  if (!out) return INVALID;
  *out = NULL;
  uint32_t slots;
  Result r = wanted(kind, n, ids, required, &slots);
  if (r != OK) return r;
  Object *o = new_object(kind, slots);
  if (!o) return NO_MEMORY;
  o->mode = STOPPED;
  o->stream = 3;  // music
  o->preset = 6;  // voice recognition, Android's default for a recorder
  if (kind == PLAYER) {
    const MixLocator *to = sink ? (const MixLocator *)sink->locator : NULL;
    if (!source || !to || to->type != 4 || !to->mix || to->mix->o->kind != MIX) r = INVALID;
    else if (to->mix->o->state != REALIZED) r = PRECONDITIONS;
    else o->mix = to->mix->o;
    if (r == OK) r = buffer_queue(o, source->locator);
    if (r == OK) r = pcm_format(o, source->format);
  } else if (kind == RECORDER) {
    const InputLocator *from = source ? (const InputLocator *)source->locator : NULL;
    if (!sink || !from || from->type != 3 || from->device != 1 || from->id != DEFAULT_INPUT) r = INVALID;
    if (r == OK) r = buffer_queue(o, sink->locator);
    if (r == OK) r = pcm_format(o, sink->format);
    if (r == OK && o->frame_in != o->frame_out) r = CONTENT_UNSUPPORTED;
    if (r == OK && o->bits == 32 && !o->is_float) r = CONTENT_UNSUPPORTED;
  }
  if (r != OK) {
    unref(o);
    return r;
  }
  if (o->mix) {
    lock(o->mix);
    o->mix->users++;
    unlock(o->mix);
  }
  *out = &o->itf[OBJECT];
  return r;
}
static Result engine_player(Self self, Self *out, const Data *source, const Data *sink, uint32_t n, const Iid *ids, const uint32_t *required) {
  (void)self;
  return create(PLAYER, out, source, sink, n, ids, required);
}
static Result engine_recorder(Self self, Self *out, const Data *source, const Data *sink, uint32_t n, const Iid *ids, const uint32_t *required) {
  (void)self;
  return create(RECORDER, out, source, sink, n, ids, required);
}
static Result engine_mix(Self self, Self *out, uint32_t n, const Iid *ids, const uint32_t *required) {
  (void)self;
  return create(MIX, out, NULL, NULL, n, ids, required);
}
// LEDs, vibrators, MIDI, listeners, 3D groups, metadata extractors, extensions.
static Result engine_refuse(Self self, Self *out) {
  (void)self;
  if (!out) return INVALID;
  *out = NULL;
  return UNSUPPORTED;
}

static int kind_of(uint32_t id) { return id == 0x1001 ? ENGINE : id == 0x1009 ? MIX : id == 0x1004 ? PLAYER : id == 0x1005 ? RECORDER : -1; }
static Result supported(uint32_t object, uint32_t index, uint32_t *count, Iid *id) {
  int kind = kind_of(object);
  if (count) *count = 0;
  if (id) *id = NULL;
  if (kind < 0) return UNSUPPORTED;
  uint32_t n = 0;
  for (int i = 0; i < ITFS; i++) {
    if (!((itfs[i].always | itfs[i].on_request) >> kind & 1)) continue;
    if (id && n == index) {
      *id = *iid_named(itfs[i].iid);
      return OK;
    }
    n++;
  }
  if (id) return INVALID;
  *count = n;
  return OK;
}
static Result engine_count(Self self, uint32_t object, uint32_t *out) { (void)self; return out ? supported(object, 0, out, NULL) : INVALID; }
static Result engine_interface(Self self, uint32_t object, uint32_t i, Iid *out) { (void)self; return out ? supported(object, i, NULL, out) : INVALID; }
static Result engine_extensions(Self self, uint32_t *out) {
  (void)self;
  if (!out) return INVALID;
  *out = 0;
  return OK;
}
static Result engine_extension(Self self, uint32_t i, char *name, int16_t *length) { (void)self; (void)i; (void)name; (void)length; return INVALID; }
static Result engine_has_extension(Self self, const char *name, uint32_t *out) {
  (void)self;
  if (!name || !out) return INVALID;
  *out = 0;
  return OK;
}
static const void *const engine_vtbl[] = {F(engine_refuse), F(engine_refuse), F(engine_player), F(engine_recorder), F(engine_refuse),
    F(engine_refuse), F(engine_refuse), F(engine_mix), F(engine_refuse), F(engine_refuse), F(engine_count), F(engine_interface),
    F(engine_extensions), F(engine_extension), F(engine_has_extension)};

static Result create_engine(Self *out, uint32_t options, const void *option, uint32_t n, const Iid *ids, const uint32_t *required) {
  if (!out) return INVALID;
  *out = NULL;
  if (options && !option) return INVALID;
  return create(ENGINE, out, NULL, NULL, n, ids, required);
}
static Result engine_itfs(uint32_t *out) { return out ? supported(0x1001, 0, out, NULL) : INVALID; }
static Result engine_itf(uint32_t i, Iid *out) { return out ? supported(0x1001, i, NULL, out) : INVALID; }

// ---- the library's names --------------------------------------------------------------------------------------------------

// SL_IID_*: each a variable that points to an id. The values are the specification's and Android's.
#define E(name, low, mid, high, seq, ...) {name, &(const struct { uint32_t l; uint16_t m, h, s; uint8_t n[6]; }){low, mid, high, seq, __VA_ARGS__}}
static struct { const char *name; const void *id; } ids[] = {
    E("SL_IID_3DCOMMIT", 0x3564ad80, 0xdd0f, 0x11db, 0x9e19, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_3DDOPPLER", 0xb45c9a80, 0xddd2, 0x11db, 0xb028, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_3DGROUPING", 0xebe844e0, 0xddd2, 0x11db, 0xb510, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_3DLOCATION", 0x2b878020, 0xddd3, 0x11db, 0x8a01, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_3DMACROSCOPIC", 0x5089aec0, 0xddd3, 0x11db, 0x9ad3, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_3DSOURCE", 0x70bc7b00, 0xddd3, 0x11db, 0xa873, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_ANDROIDACOUSTICECHOCANCELLATION", 0x7b491460, 0x8d4d, 0x11e0, 0xbd61, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_ANDROIDAUTOMATICGAINCONTROL", 0x0a8abfe0, 0x654c, 0x11e0, 0xba26, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_ANDROIDBUFFERQUEUESOURCE", 0x7fc1a460, 0xeec1, 0x11df, 0xa306, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_ANDROIDCONFIGURATION", 0x89f6a7e0, 0xbeac, 0x11df, 0x8b5c, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_ANDROIDEFFECT", 0xae12da60, 0x99ac, 0x11df, 0xb456, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_ANDROIDEFFECTCAPABILITIES", 0x6a4f6d60, 0xb5e6, 0x11df, 0xbb3b, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_ANDROIDEFFECTSEND", 0x7be462c0, 0xbc43, 0x11df, 0x8670, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_ANDROIDSIMPLEBUFFERQUEUE", 0x198e4940, 0xc5d7, 0x11df, 0xa2a6, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_ANDROIDNOISESUPPRESSION", 0x58b4b260, 0x8e06, 0x11e0, 0xaa8e, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_AUDIODECODERCAPABILITIES", 0x3fe5a3a0, 0xfcc6, 0x11db, 0x94ac, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_AUDIOENCODER", 0xd7d5af7a, 0x351c, 0x41a6, 0x94ec, {0x1a, 0xc9, 0x5c, 0x71, 0x82, 0x2c}),
    E("SL_IID_AUDIOENCODERCAPABILITIES", 0x0f52a340, 0xfcd1, 0x11db, 0xa993, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_AUDIOIODEVICECAPABILITIES", 0xb2564dc0, 0xddd3, 0x11db, 0xbd62, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_BASSBOOST", 0x0634f220, 0xddd4, 0x11db, 0xa0fc, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_BUFFERQUEUE", 0x2bc99cc0, 0xddd4, 0x11db, 0x8d99, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_DEVICEVOLUME", 0xe1634760, 0xf3e2, 0x11db, 0x9ca9, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_DYNAMICINTERFACEMANAGEMENT", 0x63936540, 0xf775, 0x11db, 0x9cc4, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_DYNAMICSOURCE", 0xc55cc100, 0x038b, 0x11dc, 0xbb45, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_EFFECTSEND", 0x56e7d200, 0xddd4, 0x11db, 0xaefb, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_ENGINE", 0x8d97c260, 0xddd4, 0x11db, 0x958f, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_ENGINECAPABILITIES", 0x8320d0a0, 0xddd5, 0x11db, 0xa1b1, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_ENVIRONMENTALREVERB", 0xc2e5d5f0, 0x94bd, 0x4763, 0x9cac, {0x4e, 0x23, 0x4d, 0x6, 0x83, 0x9e}),
    E("SL_IID_EQUALIZER", 0x0bed4300, 0xddd6, 0x11db, 0x8f34, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_LED", 0x2cc1cd80, 0xddd6, 0x11db, 0x807e, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_METADATAEXTRACTION", 0xaa5b1f80, 0xddd6, 0x11db, 0xac8e, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_METADATATRAVERSAL", 0xc43662c0, 0xddd6, 0x11db, 0xa7ab, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_MIDIMESSAGE", 0xddf4a820, 0xddd6, 0x11db, 0xb174, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_MIDIMUTESOLO", 0x039eaf80, 0xddd7, 0x11db, 0x9a02, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_MIDITEMPO", 0x1f347400, 0xddd7, 0x11db, 0xa7ce, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_MIDITIME", 0x3da51de0, 0xddd7, 0x11db, 0xaf70, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_MUTESOLO", 0x5a28ebe0, 0xddd7, 0x11db, 0x8220, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_NULL", 0xec7178ec, 0xe5e1, 0x4432, 0xa3f4, {0x46, 0x57, 0xe6, 0x79, 0x52, 0x10}),
    E("SL_IID_OBJECT", 0x79216360, 0xddd7, 0x11db, 0xac16, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_OUTPUTMIX", 0x97750f60, 0xddd7, 0x11db, 0x92b1, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_PITCH", 0xc7e8ee00, 0xddd7, 0x11db, 0xa42c, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_PLAY", 0xef0bd9c0, 0xddd7, 0x11db, 0xbf49, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_PLAYBACKRATE", 0x2e3b2a40, 0xddda, 0x11db, 0xa349, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_PREFETCHSTATUS", 0x2a41ee80, 0xddd8, 0x11db, 0xa41f, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_PRESETREVERB", 0x47382d60, 0xddd8, 0x11db, 0xbf3a, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_RATEPITCH", 0x61b62e60, 0xddda, 0x11db, 0x9eb8, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_RECORD", 0xc5657aa0, 0xdddb, 0x11db, 0x82f7, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_SEEK", 0xd43135a0, 0xdddc, 0x11db, 0xb458, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_THREADSYNC", 0xf6ac6b40, 0xdddc, 0x11db, 0xa62e, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_VIBRA", 0x169a8d60, 0xdddd, 0x11db, 0x923d, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_VIRTUALIZER", 0x37cc2c00, 0xdddd, 0x11db, 0x8577, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_VISUALIZATION", 0xe46b26a0, 0xdddd, 0x11db, 0x8afd, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
    E("SL_IID_VOLUME", 0x09e8ede0, 0xddde, 0x11db, 0xb4f6, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}),
};
#undef E
static Iid const *iid_named(const char *name) {
  for (size_t i = 0; i < sizeof ids / sizeof ids[0]; i++) {
    if (!strcmp(ids[i].name, name)) return (Iid const *)&ids[i].id;
  }
  return NULL;
}

void *opensles_lookup(const char *name) {
  if (strncmp(name, "SL_IID_", 7) && strncmp(name, "sl", 2)) return NULL;
#define E(name, fn) {name, (void *)(fn)}
  static const struct { const char *name; void *fn; } table[] = {
      E("slCreateEngine", create_engine), E("slQueryNumSupportedEngineInterfaces", engine_itfs),
      E("slQuerySupportedEngineInterfaces", engine_itf),
  };
#undef E
  for (size_t i = 0; i < sizeof table / sizeof table[0]; i++) {
    if (!strcmp(name, table[i].name)) return table[i].fn;
  }
  for (size_t i = 0; i < sizeof ids / sizeof ids[0]; i++) {
    if (!strcmp(name, ids[i].name)) return &ids[i].id;
  }
  return NULL;
}
