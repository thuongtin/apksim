// libslesfixture.so: OpenSL ES as media libraries use it: an engine and a mix, a player fed by its buffer queue's
// callback, a recorder that fills a queue. What a player gets here is silence; what is checked is that its callbacks
// come as fast as sound plays, its states, its positions and what each wrong call answers.
#include <SLES/OpenSLES.h>
#include <SLES/OpenSLES_Android.h>
#include <SLES/OpenSLES_AndroidConfiguration.h>
#include <dlfcn.h>
#include <jni.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

static char err[400];
#define FAIL(...) do { snprintf(err, sizeof err, __VA_ARGS__); return err; } while (0)
#define IS(want, call) do {                                                                          \
    SLresult r_ = (call);                                                                            \
    if (r_ != (want)) FAIL("line %d: %s is %d, not %d", __LINE__, #call, (int)r_, (int)(want));      \
  } while (0)
#define DO(call) IS(SL_RESULT_SUCCESS, call)
#define TRUE(x) do { if (!(x)) FAIL("line %d: not so: %s", __LINE__, #x); } while (0)
#define PART(call) do { const char *e_ = (call); if (e_) return e_; } while (0)

static double now(void) {
  struct timespec t;
  clock_gettime(CLOCK_MONOTONIC, &t);
  return (double)t.tv_sec * 1000 + (double)t.tv_nsec / 1e6;
}

typedef struct {
  SLObjectItf engine, mix, player;
  SLEngineItf make;
  SLPlayItf play;
  SLAndroidSimpleBufferQueueItf queue;
  SLVolumeItf volume;
  _Atomic int callbacks, events, stop;
  void *data;
  SLuint32 size;
  SLresult enqueue;
  double gone, ended;  // when the last buffer left the queue, and when its end was told
} Sound;

static const char *open_engine(Sound *s) {
  DO(slCreateEngine(&s->engine, 0, NULL, 0, NULL, NULL));
  DO((*s->engine)->Realize(s->engine, SL_BOOLEAN_FALSE));
  DO((*s->engine)->GetInterface(s->engine, SL_IID_ENGINE, &s->make));
  const SLInterfaceID ids[] = {SL_IID_ENVIRONMENTALREVERB};
  const SLboolean no[] = {SL_BOOLEAN_FALSE};
  DO((*s->make)->CreateOutputMix(s->make, &s->mix, 1, ids, no));
  DO((*s->mix)->Realize(s->mix, SL_BOOLEAN_FALSE));
  return NULL;
}
static void close_engine(Sound *s) {
  (*s->mix)->Destroy(s->mix);
  (*s->engine)->Destroy(s->engine);
}

static void refill(SLAndroidSimpleBufferQueueItf queue, void *context) {
  Sound *s = context;
  if (atomic_load(&s->stop)) {
    s->gone = now();
    return;
  }
  s->enqueue = (*queue)->Enqueue(queue, s->data, s->size);
  atomic_fetch_add(&s->callbacks, 1);
}
static void on_event(SLPlayItf play, void *context, SLuint32 event) {
  (void)play;
  if (event & SL_PLAYEVENT_HEADATEND) ((Sound *)context)->ended = now();
  atomic_fetch_or(&((Sound *)context)->events, (int)event);
}

// A player of buffers of 20 ms, with 4 of them, as an app makes one: configured before it is realized.
static const char *open_player(Sound *s, void *format, SLuint32 frame, SLuint32 rate) {
  SLDataLocator_AndroidSimpleBufferQueue from = {SL_DATALOCATOR_ANDROIDSIMPLEBUFFERQUEUE, 4};
  SLDataLocator_OutputMix to = {SL_DATALOCATOR_OUTPUTMIX, s->mix};
  SLDataSource source = {&from, format};
  SLDataSink sink = {&to, NULL};
  const SLInterfaceID ids[] = {SL_IID_ANDROIDSIMPLEBUFFERQUEUE, SL_IID_VOLUME, SL_IID_ANDROIDCONFIGURATION};
  const SLboolean yes[] = {SL_BOOLEAN_TRUE, SL_BOOLEAN_TRUE, SL_BOOLEAN_TRUE};
  DO((*s->make)->CreateAudioPlayer(s->make, &s->player, &source, &sink, 3, ids, yes));
  SLAndroidConfigurationItf config;
  DO((*s->player)->GetInterface(s->player, SL_IID_ANDROIDCONFIGURATION, &config));
  SLint32 stream = SL_ANDROID_STREAM_MEDIA;
  SLuint32 latency = SL_ANDROID_PERFORMANCE_LATENCY;
  DO((*config)->SetConfiguration(config, SL_ANDROID_KEY_STREAM_TYPE, &stream, sizeof stream));
  DO((*config)->SetConfiguration(config, SL_ANDROID_KEY_PERFORMANCE_MODE, &latency, sizeof latency));
  IS(SL_RESULT_PARAMETER_INVALID, (*config)->SetConfiguration(config, (const SLchar *)"unknown", &stream, sizeof stream));
  DO((*s->player)->Realize(s->player, SL_BOOLEAN_FALSE));
  IS(SL_RESULT_PRECONDITIONS_VIOLATED, (*config)->SetConfiguration(config, SL_ANDROID_KEY_STREAM_TYPE, &stream, sizeof stream));
  DO((*s->player)->GetInterface(s->player, SL_IID_PLAY, &s->play));
  DO((*s->player)->GetInterface(s->player, SL_IID_ANDROIDSIMPLEBUFFERQUEUE, &s->queue));
  DO((*s->player)->GetInterface(s->player, SL_IID_VOLUME, &s->volume));
  DO((*s->queue)->RegisterCallback(s->queue, refill, s));
  DO((*s->play)->RegisterCallback(s->play, on_event, s));
  DO((*s->play)->SetCallbackEventsMask(s->play, SL_PLAYEVENT_HEADATEND | SL_PLAYEVENT_HEADATMARKER));
  s->size = rate / 50 * frame;
  s->data = calloc(1, s->size);
  if (((SLDataFormat_PCM *)format)->bitsPerSample == 8) memset(s->data, 0x80, s->size);
  return NULL;
}

static const char *objects(void) {
  // As Oboe and others find it.
  void *lib = dlopen("libOpenSLES.so", RTLD_NOW);
  TRUE(lib);
  TRUE(dlsym(lib, "slCreateEngine") == (void *)slCreateEngine);
  const SLInterfaceID *play = dlsym(lib, "SL_IID_PLAY");
  TRUE(play && (*play)->time_low == 0xef0bd9c0 && (*play)->time_hi_and_version == 0x11db && (*play)->node[5] == 0x1b);
  Sound s = {0};
  SLuint32 n = 0, state = 0;
  IS(SL_RESULT_PARAMETER_INVALID, slCreateEngine(NULL, 0, NULL, 0, NULL, NULL));
  DO(slQueryNumSupportedEngineInterfaces(&n));
  TRUE(n >= 3);
  PART(open_engine(&s));
  DO((*s.engine)->GetState(s.engine, &state));
  TRUE(state == SL_OBJECT_STATE_REALIZED);
  void *itf = &s;
  IS(SL_RESULT_FEATURE_UNSUPPORTED, (*s.engine)->GetInterface(s.engine, SL_IID_PLAY, &itf));
  TRUE(!itf);
  // An id is its value, not its address.
  struct SLInterfaceID_ copy = *SL_IID_ENGINE;
  DO((*s.engine)->GetInterface(s.engine, &copy, &itf));
  TRUE(itf == s.make);
  SLOutputMixItf mix;
  DO((*s.mix)->GetInterface(s.mix, SL_IID_OUTPUTMIX, &mix));
  SLint32 devices = 1;
  SLuint32 device = 0;
  DO((*mix)->GetDestinationOutputDeviceIDs(mix, &devices, &device));
  TRUE(devices == 1 && device == SL_DEFAULTDEVICEID_AUDIOOUTPUT);

  SLDataLocator_AndroidSimpleBufferQueue from = {SL_DATALOCATOR_ANDROIDSIMPLEBUFFERQUEUE, 2};
  SLDataFormat_PCM pcm = {SL_DATAFORMAT_PCM, 2, SL_SAMPLINGRATE_44_1, 16, 16, SL_SPEAKER_FRONT_LEFT | SL_SPEAKER_FRONT_RIGHT, SL_BYTEORDER_LITTLEENDIAN};
  SLDataLocator_OutputMix to = {SL_DATALOCATOR_OUTPUTMIX, s.mix};
  SLDataSource source = {&from, &pcm};
  SLDataSink sink = {&to, NULL};
  const SLboolean yes[] = {SL_BOOLEAN_TRUE}, no[] = {SL_BOOLEAN_FALSE};
  const SLInterfaceID led[] = {SL_IID_LED};
  IS(SL_RESULT_FEATURE_UNSUPPORTED, (*s.make)->CreateAudioPlayer(s.make, &s.player, &source, &sink, 1, led, yes));
  TRUE(!s.player);
  pcm.channelMask = SL_SPEAKER_FRONT_LEFT;
  IS(SL_RESULT_PARAMETER_INVALID, (*s.make)->CreateAudioPlayer(s.make, &s.player, &source, &sink, 0, NULL, NULL));
  pcm.channelMask = 0;
  pcm.endianness = SL_BYTEORDER_BIGENDIAN;
  IS(SL_RESULT_CONTENT_UNSUPPORTED, (*s.make)->CreateAudioPlayer(s.make, &s.player, &source, &sink, 0, NULL, NULL));
  pcm.endianness = SL_BYTEORDER_LITTLEENDIAN;
  DO((*s.make)->CreateAudioPlayer(s.make, &s.player, &source, &sink, 1, led, no));
  IS(SL_RESULT_PRECONDITIONS_VIOLATED, (*s.player)->GetInterface(s.player, SL_IID_PLAY, &s.play));
  DO((*s.player)->Realize(s.player, SL_BOOLEAN_FALSE));
  IS(SL_RESULT_PRECONDITIONS_VIOLATED, (*s.player)->Realize(s.player, SL_BOOLEAN_FALSE));
  DO((*s.player)->GetInterface(s.player, SL_IID_PLAY, &s.play));
  IS(SL_RESULT_FEATURE_UNSUPPORTED, (*s.player)->GetInterface(s.player, SL_IID_VOLUME, &s.volume));  // not asked for
  IS(SL_RESULT_PARAMETER_INVALID, (*s.play)->SetPlayState(s.play, 4));
  (*s.player)->Destroy(s.player);
  close_engine(&s);
  return "ok";
}

static const char *plays(void *format, SLuint32 frame, SLuint32 rate) {
  Sound *kept = calloc(1, sizeof *kept);  // a player left behind by a failure goes on with it
#define s (*kept)
  PART(open_engine(&s));
  PART(open_player(&s, format, frame, rate));
  IS(SL_RESULT_PARAMETER_INVALID, (*s.volume)->SetVolumeLevel(s.volume, 1));
  DO((*s.volume)->SetVolumeLevel(s.volume, -600));
  SLmillibel level = 0;
  DO((*s.volume)->GetVolumeLevel(s.volume, &level));
  TRUE(level == -600);
  IS(SL_RESULT_PARAMETER_INVALID, (*s.queue)->Enqueue(s.queue, NULL, 4));
  for (int i = 0; i < 4; i++) DO((*s.queue)->Enqueue(s.queue, s.data, s.size));
  IS(SL_RESULT_BUFFER_INSUFFICIENT, (*s.queue)->Enqueue(s.queue, s.data, s.size));
  SLAndroidSimpleBufferQueueState q;
  DO((*s.queue)->GetState(s.queue, &q));
  TRUE(q.count == 4 && q.index == 0);
  usleep(60000);
  TRUE(atomic_load(&s.callbacks) == 0);  // nothing plays before it is told to
  DO((*s.play)->SetMarkerPosition(s.play, 200));

  double start = now();
  DO((*s.play)->SetPlayState(s.play, SL_PLAYSTATE_PLAYING));
  while (atomic_load(&s.callbacks) < 1 && now() - start < 5000) usleep(1000);
  double opened = now() - start;
  if (opened > 250) FAIL("the first buffer took %.0f ms", opened);
  start = now();
  while (atomic_load(&s.callbacks) < 51 && now() - start < 5000) usleep(1000);  // a second of sound
  double took = now() - start;
  if (took < 850 || took > 1300) FAIL("50 buffers of 20 ms took %.0f ms (%d played)", took, atomic_load(&s.callbacks));
  DO(s.enqueue);
  SLmillisecond at = 0;
  DO((*s.play)->GetPosition(s.play, &at));
  if (at < 800 || at > 1060) FAIL("position %u after 51 buffers of 20 ms", at);
  TRUE(atomic_load(&s.events) & SL_PLAYEVENT_HEADATMARKER);
  TRUE(!(atomic_load(&s.events) & SL_PLAYEVENT_HEADATEND));

  DO((*s.play)->SetPlayState(s.play, SL_PLAYSTATE_PAUSED));
  usleep(80000);
  int then = atomic_load(&s.callbacks);
  DO((*s.play)->GetPosition(s.play, &at));
  usleep(120000);
  SLmillisecond still = 0;
  DO((*s.play)->GetPosition(s.play, &still));
  TRUE(atomic_load(&s.callbacks) == then && at == still && at > 700);
  DO((*s.play)->SetPlayState(s.play, SL_PLAYSTATE_PLAYING));
  usleep(200000);
  TRUE(atomic_load(&s.callbacks) >= then + 4);

  // The app gives no more: the end is told, and a stopped player is at 0.
  atomic_store(&s.stop, 1);
  start = now();
  while (!(atomic_load(&s.events) & SL_PLAYEVENT_HEADATEND) && now() - start < 2000) usleep(2000);
  TRUE(atomic_load(&s.events) & SL_PLAYEVENT_HEADATEND);
  DO((*s.queue)->GetState(s.queue, &q));
  TRUE(q.count == 0 && q.index > 50);
  // And it goes on with the next buffer, still in the playing state.
  atomic_store(&s.stop, 0);
  then = atomic_load(&s.callbacks);
  DO((*s.queue)->Enqueue(s.queue, s.data, s.size));
  usleep(300000);
  TRUE(atomic_load(&s.callbacks) >= then + 3);
  DO((*s.play)->SetPlayState(s.play, SL_PLAYSTATE_STOPPED));
  DO((*s.play)->GetPosition(s.play, &at));
  TRUE(at == 0);
  DO((*s.queue)->Clear(s.queue));
  DO((*s.queue)->GetState(s.queue, &q));
  TRUE(q.count == 0 && q.index == 0);

  // The end is told once the last buffer has been heard: well after it left the queue, written ahead of the output.
  atomic_store(&s.stop, 1);
  atomic_store(&s.events, 0);
  void *tail = calloc(10, s.size);  // 200 ms
  if (((SLDataFormat_PCM *)format)->bitsPerSample == 8) memset(tail, 0x80, 10 * s.size);
  DO((*s.queue)->Enqueue(s.queue, tail, 10 * s.size));
  s.gone = s.ended = 0;
  start = now();
  DO((*s.play)->SetPlayState(s.play, SL_PLAYSTATE_PLAYING));
  while (!(atomic_load(&s.events) & SL_PLAYEVENT_HEADATEND) && now() - start < 2000) usleep(1000);
  TRUE(atomic_load(&s.events) & SL_PLAYEVENT_HEADATEND);
  if (s.gone == 0 || s.ended - s.gone < 20) FAIL("the end was told %.0f ms after the last buffer was written", s.ended - s.gone);
  DO((*s.play)->SetPlayState(s.play, SL_PLAYSTATE_STOPPED));
  free(tail);
  atomic_store(&s.stop, 0);

  // Destroyed while it plays: no callback comes once Destroy is back.
  DO((*s.queue)->Enqueue(s.queue, s.data, s.size));
  DO((*s.play)->SetPlayState(s.play, SL_PLAYSTATE_PLAYING));
  usleep(100000);
  (*s.player)->Destroy(s.player);
  then = atomic_load(&s.callbacks);
  free(s.data);
  usleep(80000);
  TRUE(atomic_load(&s.callbacks) == then);
  close_engine(&s);
  free(kept);
#undef s
  return "ok";
}

static const char *player(const char *what) {
  SLuint32 both = SL_SPEAKER_FRONT_LEFT | SL_SPEAKER_FRONT_RIGHT;
  if (!strcmp(what, "shorts")) {
    SLDataFormat_PCM pcm = {SL_DATAFORMAT_PCM, 2, SL_SAMPLINGRATE_44_1, 16, 16, both, SL_BYTEORDER_LITTLEENDIAN};
    return plays(&pcm, 4, 44100);
  }
  if (!strcmp(what, "bytes")) {
    SLDataFormat_PCM pcm = {SL_DATAFORMAT_PCM, 1, SL_SAMPLINGRATE_16, 8, 8, SL_SPEAKER_FRONT_CENTER, SL_BYTEORDER_LITTLEENDIAN};
    return plays(&pcm, 1, 16000);
  }
  int packed = !strcmp(what, "24 bits");
  SLuint32 bits = packed ? 24 : 32;
  SLAndroidDataFormat_PCM_EX pcm = {SL_ANDROID_DATAFORMAT_PCM_EX, 2, SL_SAMPLINGRATE_48, bits, bits, both, SL_BYTEORDER_LITTLEENDIAN,
                                   packed ? SL_ANDROID_PCM_REPRESENTATION_SIGNED_INT : SL_ANDROID_PCM_REPRESENTATION_FLOAT};
  return plays(&pcm, packed ? 6 : 8, 48000);
}

// ---- recording

typedef struct {
  int16_t buffers[4][320];
  _Atomic int filled, next;
  _Atomic int peak;
} Recording;
static void on_filled(SLAndroidSimpleBufferQueueItf queue, void *context) {
  Recording *r = context;
  int i = atomic_load(&r->next) % 4;
  for (int j = 0; j < 320; j++) {
    if (r->buffers[i][j] > atomic_load(&r->peak)) atomic_store(&r->peak, r->buffers[i][j]);
  }
  atomic_fetch_add(&r->next, 1);
  atomic_fetch_add(&r->filled, 1);
  (*queue)->Enqueue(queue, r->buffers[i], sizeof r->buffers[i]);
}

static const char *records(int microphone) {
  Sound s = {0};
  static Recording r;
  memset(&r, 0, sizeof r);
  PART(open_engine(&s));
  SLDataLocator_IODevice from = {SL_DATALOCATOR_IODEVICE, SL_IODEVICE_AUDIOINPUT, SL_DEFAULTDEVICEID_AUDIOINPUT, NULL};
  SLDataLocator_AndroidSimpleBufferQueue to = {SL_DATALOCATOR_ANDROIDSIMPLEBUFFERQUEUE, 4};
  SLDataFormat_PCM pcm = {SL_DATAFORMAT_PCM, 1, SL_SAMPLINGRATE_16, 16, 16, SL_SPEAKER_FRONT_CENTER, SL_BYTEORDER_LITTLEENDIAN};
  SLDataSource source = {&from, NULL};
  SLDataSink sink = {&to, &pcm};
  const SLInterfaceID ids[] = {SL_IID_ANDROIDSIMPLEBUFFERQUEUE, SL_IID_ANDROIDCONFIGURATION};
  const SLboolean yes[] = {SL_BOOLEAN_TRUE, SL_BOOLEAN_TRUE};
  SLObjectItf recorder;
  DO((*s.make)->CreateAudioRecorder(s.make, &recorder, &source, &sink, 2, ids, yes));
  SLAndroidConfigurationItf config;
  DO((*recorder)->GetInterface(recorder, SL_IID_ANDROIDCONFIGURATION, &config));
  SLuint32 preset = SL_ANDROID_RECORDING_PRESET_CAMCORDER, got = 0, size = sizeof got;
  DO((*config)->SetConfiguration(config, SL_ANDROID_KEY_RECORDING_PRESET, &preset, sizeof preset));
  DO((*config)->GetConfiguration(config, SL_ANDROID_KEY_RECORDING_PRESET, &size, &got));
  TRUE(got == preset && size == 4);
  if (!microphone) {
    IS(SL_RESULT_CONTENT_UNSUPPORTED, (*recorder)->Realize(recorder, SL_BOOLEAN_FALSE));
    (*recorder)->Destroy(recorder);
    close_engine(&s);
    return "ok";
  }
  DO((*recorder)->Realize(recorder, SL_BOOLEAN_FALSE));
  SLRecordItf record;
  SLAndroidSimpleBufferQueueItf queue;
  DO((*recorder)->GetInterface(recorder, SL_IID_RECORD, &record));
  DO((*recorder)->GetInterface(recorder, SL_IID_ANDROIDSIMPLEBUFFERQUEUE, &queue));
  DO((*queue)->RegisterCallback(queue, on_filled, &r));
  for (int i = 0; i < 4; i++) DO((*queue)->Enqueue(queue, r.buffers[i], sizeof r.buffers[i]));
  double start = now();
  DO((*record)->SetRecordState(record, SL_RECORDSTATE_RECORDING));
  while (atomic_load(&r.filled) < 50 && now() - start < 5000) usleep(2000);  // a second of it
  double took = now() - start;
  if (took < 800 || took > 2500) FAIL("50 buffers of 20 ms took %.0f ms (%d filled)", took, atomic_load(&r.filled));
  if (atomic_load(&r.peak) < 500) FAIL("the loudest sample is %d", atomic_load(&r.peak));
  SLmillisecond at = 0;
  DO((*record)->GetPosition(record, &at));
  if (at < 900 || at > took + 200) FAIL("position %u after %.0f ms", at, took);
  DO((*record)->SetRecordState(record, SL_RECORDSTATE_STOPPED));
  usleep(100000);
  int then = atomic_load(&r.filled);
  usleep(100000);
  TRUE(atomic_load(&r.filled) == then);
  (*recorder)->Destroy(recorder);
  close_engine(&s);
  return "ok";
}

static JavaVM *java;

// A callback that calls into Java, as an app's does, and leaves the thread attached.
static void attaches(SLObjectItf self, const void *context, SLuint32 event, SLresult result, SLuint32 param, void *itf) {
  (void)self, (void)event, (void)result, (void)param, (void)itf;
  JNIEnv *env;
  (*java)->AttachCurrentThreadAsDaemon(java, &env, NULL);
  atomic_store((_Atomic int *)context, 1);
}

// A player and a recorder's worth of threads made and ended, on a thread of the app's own that ends too.
static void *one_sound(void *out) {
  static _Atomic int told;
  atomic_store(&told, 0);
  Sound s = {0};
  SLDataFormat_PCM pcm = {SL_DATAFORMAT_PCM, 1, SL_SAMPLINGRATE_16, 16, 16, SL_SPEAKER_FRONT_CENTER, SL_BYTEORDER_LITTLEENDIAN};
  const char *e = open_engine(&s);
  if (!e) e = open_player(&s, &pcm, 2, 16000);
  if (!e) {
    SLObjectItf mix;
    const SLInterfaceID none[] = {SL_IID_ENVIRONMENTALREVERB};
    const SLboolean no[] = {SL_BOOLEAN_FALSE};
    if ((*s.make)->CreateOutputMix(s.make, &mix, 0, none, no) == SL_RESULT_SUCCESS) {
      (*mix)->RegisterCallback(mix, attaches, &told);
      (*mix)->Realize(mix, SL_BOOLEAN_TRUE);  // told on a thread made for it
      for (int i = 0; i < 2000 && !atomic_load(&told); i++) usleep(1000);
      (*mix)->Destroy(mix);
    }
    (*s.player)->Destroy(s.player);
    close_engine(&s);
  }
  if (!e && !atomic_load(&told)) e = "no callback for a realize that is asynchronous";
  free(s.data);
  *(const char **)out = e;
  return NULL;
}
static const char *threads(void) {
  for (int i = 0; i < 30; i++) {
    const char *e = NULL;
    pthread_t t;
    TRUE(!pthread_create(&t, NULL, one_sound, &e));
    pthread_join(t, NULL);
    if (e) return e;
  }
  return "ok";
}

static _Atomic int slow_in, slow_out;
static void slow(SLAndroidSimpleBufferQueueItf queue, void *context) {
  (void)queue, (void)context;
  if (atomic_exchange(&slow_in, 1)) return;
  usleep(300000);
  atomic_store(&slow_out, 1);
}
static const char *destroy_waits(void) {
  Sound s = {0};
  SLDataFormat_PCM pcm = {SL_DATAFORMAT_PCM, 1, SL_SAMPLINGRATE_16, 16, 16, SL_SPEAKER_FRONT_CENTER, SL_BYTEORDER_LITTLEENDIAN};
  PART(open_engine(&s));
  PART(open_player(&s, &pcm, 2, 16000));
  atomic_store(&slow_in, 0);
  atomic_store(&slow_out, 0);
  DO((*s.queue)->RegisterCallback(s.queue, slow, &s));
  DO((*s.queue)->Enqueue(s.queue, s.data, s.size));
  DO((*s.play)->SetPlayState(s.play, SL_PLAYSTATE_PLAYING));
  for (int i = 0; i < 5000 && !atomic_load(&slow_in); i++) usleep(1000);
  TRUE(atomic_load(&slow_in) && !atomic_load(&slow_out));
  (*s.player)->Destroy(s.player);
  TRUE(atomic_load(&slow_out));  // Destroy came back after the callback did
  close_engine(&s);
  return "ok";
}

// Calls made with an exception pending leave it pending.
static const char *pending(JNIEnv *env) {
  Sound s = {0};
  SLDataFormat_PCM pcm = {SL_DATAFORMAT_PCM, 1, SL_SAMPLINGRATE_16, 16, 16, SL_SPEAKER_FRONT_CENTER, SL_BYTEORDER_LITTLEENDIAN};
  PART(open_engine(&s));
  (*env)->ThrowNew(env, (*env)->FindClass(env, "java/lang/IllegalStateException"), "the caller's");
  const char *e = open_player(&s, &pcm, 2, 16000);  // Realize makes the AudioTrack
  SLmillisecond at = 0;
  SLresult position = e ? 0 : (*s.play)->GetPosition(s.play, &at);
  if (!e) (*s.player)->Destroy(s.player);  // releases it
  int kept = (*env)->ExceptionCheck(env);
  (*env)->ExceptionClear(env);
  close_engine(&s);
  if (e) return e;
  TRUE(position == SL_RESULT_SUCCESS && kept);
  return "ok";
}

// A mix a player plays into outlives a Destroy.
static const char *mix_stays(void) {
  Sound s = {0};
  SLDataFormat_PCM pcm = {SL_DATAFORMAT_PCM, 1, SL_SAMPLINGRATE_16, 16, 16, SL_SPEAKER_FRONT_CENTER, SL_BYTEORDER_LITTLEENDIAN};
  PART(open_engine(&s));
  PART(open_player(&s, &pcm, 2, 16000));
  (*s.mix)->Destroy(s.mix);
  SLuint32 state = 0;
  DO((*s.mix)->GetState(s.mix, &state));
  TRUE(state == SL_OBJECT_STATE_REALIZED);
  (*s.player)->Destroy(s.player);
  close_engine(&s);
  return "ok";
}

JNIEXPORT jstring JNICALL Java_dev_apksim_composeapp_SlesFixture_check(JNIEnv *env, jobject thiz, jstring part) {
  (void)thiz;
  const char *p = (*env)->GetStringUTFChars(env, part, NULL);
  const char *r = !strcmp(p, "objects") ? objects() : !strcmp(p, "threads") ? ((*env)->GetJavaVM(env, &java), threads())
      : !strcmp(p, "destroy waits") ? destroy_waits() : !strcmp(p, "exception") ? pending(env) : !strcmp(p, "mix") ? mix_stays() : !strcmp(p, "record") ? records(1) : !strcmp(p, "no microphone") ? records(0) : player(p);
  (*env)->ReleaseStringUTFChars(env, part, p);
  return (*env)->NewStringUTF(env, r);
}
