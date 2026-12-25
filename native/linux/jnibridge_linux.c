// JNI for loaded ELF code on Linux (x86_64 or arm64). Android and the host JVM share the calling convention (SysV on
// x86_64, AAPCS64 on arm64, varargs included), so unlike ../jnibridge.c (macOS) nothing needs translating: the JVM's
// own JNI table and function pointers work, but for class lookups (install_table) and @CriticalNative methods.
#include <jni.h>
#include <jvmti.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include "../critical.h"
#include "../elfloader.h"
#include "../jniclasses.h"
#include "../jninames.h"
#include "../jniload.h"

static JavaVM *vm;
static jvmtiEnv *jvmti;
static char search[1024];
const char *elf_search_dir(void) { return search; }

// Methods currently registered to ELF code, recorded by weak class reference plus name and
// descriptor so RegisterNatives stays O(1) per entry and works on fresh, unprepared classes
// without touching JVMTI or triggering class initialization. On the rare load/map fallback when
// an ELF native tail-calls JNI (leaving the JVM wrapper's return address), jni_guest_frame
// resolves the topmost Java frame against this table.
typedef struct ElfNativeEntry {
  jweak cls;
  char *name;
  char *sig;
  uint64_t hash;
  struct ElfNativeEntry *next;
} ElfNativeEntry;

static pthread_mutex_t elf_natives_lock = PTHREAD_MUTEX_INITIALIZER;
static ElfNativeEntry **elf_natives;
static size_t elf_natives_cap, elf_natives_len;

static uint64_t elf_native_hash(const char *name, const char *sig) {
  uint64_t h = 14695981039346656037ULL;
  for (const unsigned char *p = (const unsigned char *)name; *p; p++) h = (h ^ *p) * 1099511628211ULL;
  h = (h ^ 0xffU) * 1099511628211ULL;
  for (const unsigned char *p = (const unsigned char *)sig; *p; p++) h = (h ^ *p) * 1099511628211ULL;
  return h;
}

static void elf_native_free(JNIEnv *env, ElfNativeEntry *e) {
  if (e->cls) (*env)->DeleteWeakGlobalRef(env, e->cls);
  free(e->name);
  free(e->sig);
  free(e);
}

static int elf_natives_rehash(size_t next_cap) {
  ElfNativeEntry **next = calloc(next_cap, sizeof *next);
  if (!next) return 0;
  for (size_t i = 0; i < elf_natives_cap; i++) {
    ElfNativeEntry *e = elf_natives[i];
    while (e) {
      ElfNativeEntry *after = e->next;
      size_t idx = (size_t)(e->hash & (next_cap - 1));
      e->next = next[idx];
      next[idx] = e;
      e = after;
    }
  }
  free(elf_natives);
  elf_natives = next;
  elf_natives_cap = next_cap;
  return 1;
}

static int elf_natives_empty(void) {
  pthread_mutex_lock(&elf_natives_lock);
  int empty = elf_natives_len == 0;
  pthread_mutex_unlock(&elf_natives_lock);
  return empty;
}

static void elf_natives_set(JNIEnv *env, jclass cls, const char *name, const char *sig, int is_elf) {
  uint64_t h = elf_native_hash(name, sig);
  pthread_mutex_lock(&elf_natives_lock);
  if (is_elf) {
    if (!elf_natives_cap || (elf_natives_len + 1) * 4 >= elf_natives_cap * 3) {
      size_t next_cap = elf_natives_cap ? elf_natives_cap * 2 : 64;
      if (!elf_natives_rehash(next_cap)) {
        pthread_mutex_unlock(&elf_natives_lock);
        return;
      }
    }
    ElfNativeEntry **pp = &elf_natives[(size_t)(h & (elf_natives_cap - 1))];
    while (*pp) {
      ElfNativeEntry *e = *pp;
      if ((*env)->IsSameObject(env, e->cls, NULL)) {
        *pp = e->next;
        elf_natives_len--;
        elf_native_free(env, e);
        continue;
      }
      if (e->hash == h && !strcmp(e->name, name) && !strcmp(e->sig, sig) && (*env)->IsSameObject(env, e->cls, cls)) {
        pthread_mutex_unlock(&elf_natives_lock);
        return;
      }
      pp = &e->next;
    }
    ElfNativeEntry *e = malloc(sizeof *e);
    jweak weak = e ? (*env)->NewWeakGlobalRef(env, cls) : NULL;
    char *ncopy = weak ? strdup(name) : NULL;
    char *scopy = ncopy ? strdup(sig) : NULL;
    if (!scopy) {
      free(ncopy);
      if (weak) (*env)->DeleteWeakGlobalRef(env, weak);
      free(e);
      pthread_mutex_unlock(&elf_natives_lock);
      return;
    }
    e->cls = weak;
    e->name = ncopy;
    e->sig = scopy;
    e->hash = h;
    size_t idx = (size_t)(h & (elf_natives_cap - 1));
    e->next = elf_natives[idx];
    elf_natives[idx] = e;
    elf_natives_len++;
  } else if (elf_natives_cap && elf_natives_len) {
    ElfNativeEntry **pp = &elf_natives[(size_t)(h & (elf_natives_cap - 1))];
    while (*pp) {
      ElfNativeEntry *e = *pp;
      if ((*env)->IsSameObject(env, e->cls, NULL)) {
        *pp = e->next;
        elf_natives_len--;
        elf_native_free(env, e);
        continue;
      }
      if (e->hash == h && !strcmp(e->name, name) && !strcmp(e->sig, sig) && (*env)->IsSameObject(env, e->cls, cls)) {
        *pp = e->next;
        elf_natives_len--;
        elf_native_free(env, e);
        break;
      }
      pp = &e->next;
    }
  }
  pthread_mutex_unlock(&elf_natives_lock);
}

static void elf_natives_clear_class(JNIEnv *env, jclass cls) {
  pthread_mutex_lock(&elf_natives_lock);
  if (elf_natives_cap && elf_natives_len) {
    for (size_t i = 0; i < elf_natives_cap; i++) {
      ElfNativeEntry **pp = &elf_natives[i];
      while (*pp) {
        ElfNativeEntry *e = *pp;
        if ((*env)->IsSameObject(env, e->cls, NULL) || (*env)->IsSameObject(env, e->cls, cls)) {
          *pp = e->next;
          elf_natives_len--;
          elf_native_free(env, e);
        } else {
          pp = &e->next;
        }
      }
    }
  }
  pthread_mutex_unlock(&elf_natives_lock);
}

static int elf_natives_has(JNIEnv *env, jclass cls, const char *name, const char *sig) {
  uint64_t h = elf_native_hash(name, sig);
  int found = 0;
  pthread_mutex_lock(&elf_natives_lock);
  if (elf_natives_cap && elf_natives_len) {
    ElfNativeEntry **pp = &elf_natives[(size_t)(h & (elf_natives_cap - 1))];
    while (*pp) {
      ElfNativeEntry *e = *pp;
      if ((*env)->IsSameObject(env, e->cls, NULL)) {
        *pp = e->next;
        elf_natives_len--;
        elf_native_free(env, e);
        continue;
      }
      if (e->hash == h && !strcmp(e->name, name) && !strcmp(e->sig, sig) && (*env)->IsSameObject(env, e->cls, cls)) {
        found = 1;
        break;
      }
      pp = &e->next;
    }
  }
  pthread_mutex_unlock(&elf_natives_lock);
  return found;
}

static int jni_guest_frame(JNIEnv *env) {
  if (!jvmti || elf_natives_empty()) return 0;
  jvmtiFrameInfo frame;
  jint count = 0;
  if ((*jvmti)->GetStackTrace(jvmti, NULL, 0, 1, &frame, &count) != JVMTI_ERROR_NONE || count < 1) return 0;
  jclass declaring = NULL;
  if ((*jvmti)->GetMethodDeclaringClass(jvmti, frame.method, &declaring) != JVMTI_ERROR_NONE || !declaring) return 0;
  char *mname = NULL, *msig = NULL;
  int found = 0;
  if ((*jvmti)->GetMethodName(jvmti, frame.method, &mname, &msig, NULL) == JVMTI_ERROR_NONE && mname && msig) {
    found = elf_natives_has(env, declaring, mname, msig);
  }
  if (mname) (*jvmti)->Deallocate(jvmti, (unsigned char *)mname);
  if (msig) (*jvmti)->Deallocate(jvmti, (unsigned char *)msig);
  (*env)->DeleteLocalRef(env, declaring);
  return found;
}

JNIEXPORT void JNICALL Java_dev_apksim_ElfLoader_nativeSetFallthrough(JNIEnv *env, jclass c, jboolean on) {
  native_fallthrough = on;
}

JNIEXPORT void JNICALL Java_dev_apksim_ElfLoader_nativeSetSyslibDir(JNIEnv *env, jclass c, jstring jdir) {
  (void)c;
  const char *dir = jdir ? (*env)->GetStringUTFChars(env, jdir, NULL) : NULL;
  elf_set_syslib_dir(dir);
  if (dir) (*env)->ReleaseStringUTFChars(env, jdir, dir);
}

// Native code asks the app's class loader for classes by JNI name: libwebrtc for "[I" before any call to a Java
// VideoEncoder. ART's loadClass takes slashes and array descriptors, the JDK's throws, so as on the Mac the calls of
// ClassLoader.loadClass go through JniNames, for the app's loader and those it wrote (../jninames.h).
static jobject(JNICALL *call_object_method_v)(JNIEnv *, jobject, jmethodID, va_list);
static jobject(JNICALL *call_object_method_a)(JNIEnv *, jobject, jmethodID, const jvalue *);
static jobject(JNICALL *call_nonvirtual_object_method_v)(JNIEnv *, jobject, jclass, jmethodID, va_list);
static jobject(JNICALL *call_nonvirtual_object_method_a)(JNIEnv *, jobject, jclass, jmethodID, const jvalue *);

static jobject JNICALL s_call_object_method_a(JNIEnv *env, jobject o, jmethodID m, const jvalue *args) {
  jobject found;
  if (jni_names_loads(m) && jni_names_load(env, o, m, 0, args, &found)) return found;
  return call_object_method_a(env, o, m, args);
}

static jobject JNICALL s_call_nonvirtual_object_method_a(JNIEnv *env, jobject o, jclass c, jmethodID m, const jvalue *args) {
  jobject found;
  if (jni_names_loads(m) && jni_names_load(env, o, m, 1, args, &found)) return found;
  return call_nonvirtual_object_method_a(env, o, c, m, args);
}

// jni_names_load for a va_list, which is left as it was for the call the caller may still make.
static int load_v(JNIEnv *env, jobject o, jmethodID m, int nonvirtual, va_list args, jobject *found) {
  va_list copy;
  va_copy(copy, args);
  jvalue values[2] = {{.l = va_arg(copy, jobject)}};
  if (jni_names_resolves(m)) values[1].z = (jboolean)va_arg(copy, int);
  va_end(copy);
  return jni_names_load(env, o, m, nonvirtual, values, found);
}

static jobject JNICALL s_call_object_method_v(JNIEnv *env, jobject o, jmethodID m, va_list args) {
  jobject found;
  if (jni_names_loads(m) && load_v(env, o, m, 0, args, &found)) return found;
  return call_object_method_v(env, o, m, args);
}

static jobject JNICALL s_call_nonvirtual_object_method_v(JNIEnv *env, jobject o, jclass c, jmethodID m, va_list args) {
  jobject found;
  if (jni_names_loads(m) && load_v(env, o, m, 1, args, &found)) return found;
  return call_nonvirtual_object_method_v(env, o, c, m, args);
}

static jobject JNICALL s_call_object_method(JNIEnv *env, jobject o, jmethodID m, ...) {
  va_list args;
  va_start(args, m);
  jobject r = s_call_object_method_v(env, o, m, args);
  va_end(args);
  return r;
}

static jobject JNICALL s_call_nonvirtual_object_method(JNIEnv *env, jobject o, jclass c, jmethodID m, ...) {
  va_list args;
  va_start(args, m);
  jobject r = s_call_nonvirtual_object_method_v(env, o, c, m, args);
  va_end(args);
  return r;
}

static void (JNICALL *call_static_void_v)(JNIEnv *, jclass, jmethodID, va_list);

static void static_void(JNIEnv *env, jclass cls, jmethodID method, va_list args, const void *caller) {
  if ((method == jni_load.system_load || method == jni_load.system_library) && jni_guest_call(env, caller)) {
    jni_redirect_load(&cls, &method);
  }
  call_static_void_v(env, cls, method, args);
}

static void JNICALL s_call_static_void_v(JNIEnv *env, jclass cls, jmethodID method, va_list args) {
  static_void(env, cls, method, args, __builtin_return_address(0));
}

static void JNICALL s_call_static_void(JNIEnv *env, jclass cls, jmethodID method, ...) {
  va_list args;
  va_start(args, method);
  static_void(env, cls, method, args, __builtin_return_address(0));
  va_end(args);
}

static jobject (JNICALL *original_StaticObject)(JNIEnv *env, jclass cls, jmethodID method, va_list args);

static jobject guest_StaticObject(JNIEnv *env, jclass cls, jmethodID method, va_list args, const void *caller) {
  if (method == jni_load.system_map && jni_guest_call(env, caller))
    return original_StaticObject(env, jni_load.natives, jni_load.map, args);
  return original_StaticObject(env, cls, method, args);
}

static jobject JNICALL guest_StaticObjectV(JNIEnv *env, jclass cls, jmethodID method, va_list args) {
  return guest_StaticObject(env, cls, method, args, __builtin_return_address(0));
}

static jobject JNICALL guest_StaticObject_args(JNIEnv *env, jclass cls, jmethodID method, ...) {
  va_list args;
  va_start(args, method);
  jobject result = guest_StaticObject(env, cls, method, args, __builtin_return_address(0));
  va_end(args);
  return result;
}

static void (JNICALL *original_Void)(JNIEnv *env, jobject obj, jmethodID method, va_list args);

static void guest_Void(JNIEnv *env, jobject obj, jmethodID method, va_list args, const void *caller) {
  jmethodID target = runtime_load_target(method);
  if (target && jni_guest_call(env, caller)) {
    call_static_void_v(env, jni_load.natives, target, args);
    return;
  }
  original_Void(env, obj, method, args);
}

static void JNICALL guest_VoidV(JNIEnv *env, jobject obj, jmethodID method, va_list args) {
  guest_Void(env, obj, method, args, __builtin_return_address(0));
}

static void JNICALL guest_Void_args(JNIEnv *env, jobject obj, jmethodID method, ...) {
  va_list args;
  va_start(args, method);
  guest_Void(env, obj, method, args, __builtin_return_address(0));
  va_end(args);
}

static void (JNICALL *original_NonvirtualVoid)(JNIEnv *env, jobject obj, jclass cls, jmethodID method, va_list args);

static void guest_NonvirtualVoid(JNIEnv *env, jobject obj, jclass cls, jmethodID method, va_list args, const void *caller) {
  jmethodID target = runtime_load_target(method);
  if (target && jni_guest_call(env, caller)) {
    call_static_void_v(env, jni_load.natives, target, args);
    return;
  }
  original_NonvirtualVoid(env, obj, cls, method, args);
}

static void JNICALL guest_NonvirtualVoidV(JNIEnv *env, jobject obj, jclass cls, jmethodID method, va_list args) {
  guest_NonvirtualVoid(env, obj, cls, method, args, __builtin_return_address(0));
}

static void JNICALL guest_NonvirtualVoid_args(JNIEnv *env, jobject obj, jclass cls, jmethodID method, ...) {
  va_list args;
  va_start(args, method);
  guest_NonvirtualVoid(env, obj, cls, method, args, __builtin_return_address(0));
  va_end(args);
}

static jint (JNICALL *orig_unregister_natives)(JNIEnv *, jclass);

static jint JNICALL s_unregister_natives(JNIEnv *env, jclass cls) {
  jint r = orig_unregister_natives(env, cls);
  if (r == JNI_OK) elf_natives_clear_class(env, cls);
  return r;
}

static jniNativeInterface *jni_orig;  // the JVM's table, before install_table
static jclass elf_loader;

// ---------------------------------------------------------------- @CriticalNative (../critical.h)
// The JVM's call has JNIEnv* and the class before the arguments and the ELF function takes the arguments alone, so each
// such method gets a stub of its own, whose number critical_call finds the function and the arguments' kinds by.
#define MAX_CRITICAL 4096
#define MAX_STACK 24  // words of arguments on the stack
#ifdef __x86_64__
#define GP 6
#else
#define GP 8
#endif
#define STR_IMPL(x) #x
#define STR(x) STR_IMPL(x)
typedef struct { uint64_t gp[8]; double fp[8]; } CriticalRegisters;
typedef struct { void *target; char *sig; } Critical;
static Critical criticals[MAX_CRITICAL];
static int critical_count;
static pthread_mutex_t critical_lock = PTHREAD_MUTEX_INITIALIZER;

static int is_float(char type) { return type == 'F' || type == 'D'; }

__attribute__((visibility("hidden"))) uint64_t critical_call(uint64_t slot, CriticalRegisters *r, const uint64_t *in) {
  uint64_t g[8] = {0}, s[MAX_STACK] = {0};
  double f[8] = {0};
  int from_gp = 2, from_fp = 0, gp = 0, fp = 0, stack = 0;
  const char *p = criticals[slot].sig + 1;
  for (; *p != ')'; p++) {
    if (is_float(*p)) {
      uint64_t v;
      if (from_fp < 8) memcpy(&v, &r->fp[from_fp++], sizeof v);
      else v = *in++;
      if (fp < 8) memcpy(&f[fp++], &v, sizeof v);
      else s[stack++] = v;
    } else {
      uint64_t v = from_gp < GP ? r->gp[from_gp++] : *in++;
      if (gp < GP) g[gp++] = v;
      else s[stack++] = v;
    }
  }
#ifdef __x86_64__
#define INTEGERS uint64_t, uint64_t, uint64_t, uint64_t, uint64_t, uint64_t
#define INTEGER_VALUES g[0], g[1], g[2], g[3], g[4], g[5]
#else
#define INTEGERS uint64_t, uint64_t, uint64_t, uint64_t, uint64_t, uint64_t, uint64_t, uint64_t
#define INTEGER_VALUES g[0], g[1], g[2], g[3], g[4], g[5], g[6], g[7]
#endif
#define FOUR uint64_t, uint64_t, uint64_t, uint64_t
#define FOUR_VALUES(i) s[i], s[i + 1], s[i + 2], s[i + 3]
#define CALL(T) \
  ((T(*)(INTEGERS, double, double, double, double, double, double, double, double, FOUR, FOUR, FOUR, FOUR, FOUR, FOUR))criticals[slot].target)( \
      INTEGER_VALUES, f[0], f[1], f[2], f[3], f[4], f[5], f[6], f[7], FOUR_VALUES(0), FOUR_VALUES(4), FOUR_VALUES(8), FOUR_VALUES(12), \
      FOUR_VALUES(16), FOUR_VALUES(20))
  if (!is_float(p[1])) return CALL(uint64_t);
  r->fp[0] = CALL(double);  // a float is the register's low half, kept as it is
  return 0;
}

#ifdef __x86_64__
__asm__(
    ".text\n.p2align 4\ncritical_common:\n"
    "  push %rbp\n  mov %rsp, %rbp\n  sub $128, %rsp\n"
    "  mov %rdi, 0(%rsp)\n  mov %rsi, 8(%rsp)\n  mov %rdx, 16(%rsp)\n  mov %rcx, 24(%rsp)\n  mov %r8, 32(%rsp)\n  mov %r9, 40(%rsp)\n"
    "  movsd %xmm0, 64(%rsp)\n  movsd %xmm1, 72(%rsp)\n  movsd %xmm2, 80(%rsp)\n  movsd %xmm3, 88(%rsp)\n"
    "  movsd %xmm4, 96(%rsp)\n  movsd %xmm5, 104(%rsp)\n  movsd %xmm6, 112(%rsp)\n  movsd %xmm7, 120(%rsp)\n"
    "  mov %r11, %rdi\n  mov %rsp, %rsi\n  lea 16(%rbp), %rdx\n  call critical_call\n"
    "  movsd 64(%rsp), %xmm0\n  leave\n  ret\n"
    ".p2align 4\ncritical_stubs:\n"
    ".set i, 0\n.rept " STR(MAX_CRITICAL) "\n.p2align 4\n  mov $i, %r11d\n  jmp critical_common\n.set i, i+1\n.endr\n");
#else
__asm__(
    ".text\n.p2align 4\ncritical_common:\n"
    "  stp x29, x30, [sp, #-16]!\n  mov x29, sp\n  sub sp, sp, #128\n"
    "  stp x0, x1, [sp, #0]\n  stp x2, x3, [sp, #16]\n  stp x4, x5, [sp, #32]\n  stp x6, x7, [sp, #48]\n"
    "  stp d0, d1, [sp, #64]\n  stp d2, d3, [sp, #80]\n  stp d4, d5, [sp, #96]\n  stp d6, d7, [sp, #112]\n"
    "  mov x0, x16\n  mov x1, sp\n  add x2, x29, #16\n  bl critical_call\n"
    "  ldr d0, [sp, #64]\n  mov sp, x29\n  ldp x29, x30, [sp], #16\n  ret\n"
    ".p2align 4\ncritical_stubs:\n"
    ".set i, 0\n.rept " STR(MAX_CRITICAL) "\n.p2align 4\n  mov x16, #i\n  b critical_common\n.set i, i+1\n.endr\n");
#endif
extern char critical_stubs[] __attribute__((visibility("hidden")));

// The stub for target, the same one when a library's natives are bound again; NULL when there is no room for it.
static void *critical_entry(const char *sig, void *target) {
  int gp = 0, fp = 0;
  for (const char *p = sig + 1; *p != ')'; p++) is_float(*p) ? fp++ : gp++;
  if ((gp > GP ? gp - GP : 0) + (fp > 8 ? fp - 8 : 0) > MAX_STACK) return NULL;
  void *stub = NULL;
  pthread_mutex_lock(&critical_lock);
  int i = 0;
  while (i < critical_count && (criticals[i].target != target || strcmp(criticals[i].sig, sig))) i++;
  if (i < critical_count) {
    stub = critical_stubs + 16 * i;
  } else if (i < MAX_CRITICAL && (criticals[i].sig = strdup(sig))) {
    criticals[i].target = target;
    critical_count++;
    stub = critical_stubs + 16 * i;
  }
  pthread_mutex_unlock(&critical_lock);
  return stub;
}

static jmethodID link_class;  // ElfLoader.link
static jint(JNICALL *register_natives)(JNIEnv *, jclass, const JNINativeMethod *, jint);

// What ELF code registered, by the functions it gave, not the @CriticalNative stubs put in their place.
static void note_elf_natives(JNIEnv *env, jclass cls, const JNINativeMethod *methods, jint n) {
  if (n <= 0 || !methods) return;
  for (jint i = 0; i < n; i++) {
    if (!methods[i].name || !methods[i].signature) continue;
    int is_elf = elf_module_for(methods[i].fnPtr) != NULL;
    if (!is_elf && elf_natives_empty()) continue;
    elf_natives_set(env, cls, methods[i].name, methods[i].signature, is_elf);
  }
}

static jint JNICALL s_register_natives(JNIEnv *env, jclass c, const JNINativeMethod *methods, jint n) {
  char *critical = critical_methods(env, jvmti, elf_loader, link_class, c, methods, n);
  JNINativeMethod *copy = critical ? malloc(sizeof *copy * (size_t)n) : NULL;
  if (!copy) {
    free(critical);
    jint plain = register_natives(env, c, methods, n);
    if (plain == JNI_OK) note_elf_natives(env, c, methods, n);
    return plain;
  }
  jint r = JNI_OK;
  for (jint i = 0; i < n; i++) {
    copy[i] = methods[i];
    if (critical[i] && methods[i].fnPtr && !(copy[i].fnPtr = critical_entry(methods[i].signature, methods[i].fnPtr))) r = JNI_ERR;
  }
  if (r == JNI_OK) r = register_natives(env, c, copy, n);
  else (*env)->ThrowNew(env, (*env)->FindClass(env, "java/lang/UnsatisfiedLinkError"), "out of native JNI trampolines");
  if (r == JNI_OK) note_elf_natives(env, c, methods, n);
  free(copy);
  free(critical);
  return r;
}

static void install_table(JNIEnv *env, jclass cls) {
  jniNativeInterface *table;
  if ((*vm)->GetEnv(vm, (void **)&jvmti, JVMTI_VERSION_1_2) != JNI_OK) {
    jvmti = NULL;
    return;
  }
  elf_loader = (*env)->NewGlobalRef(env, cls);
  link_class = (*env)->GetStaticMethodID(env, cls, "link", "(Ljava/lang/Class;)V");
  if (jni_names_init(env) && (*jvmti)->GetJNIFunctionTable(jvmti, &jni_orig) == JVMTI_ERROR_NONE &&
      (*jvmti)->GetJNIFunctionTable(jvmti, &table) == JVMTI_ERROR_NONE) {
    jni_load_install(env, table);
    orig_unregister_natives = table->UnregisterNatives;
    table->UnregisterNatives = s_unregister_natives;
    call_static_void_v = table->CallStaticVoidMethodV;
    table->CallStaticVoidMethodV = s_call_static_void_v;
    table->CallStaticVoidMethod = s_call_static_void;
    original_StaticObject = table->CallStaticObjectMethodV;
    table->CallStaticObjectMethodV = guest_StaticObjectV;
    table->CallStaticObjectMethod = guest_StaticObject_args;
    original_Void = table->CallVoidMethodV;
    table->CallVoidMethodV = guest_VoidV;
    table->CallVoidMethod = guest_Void_args;
    original_NonvirtualVoid = table->CallNonvirtualVoidMethodV;
    table->CallNonvirtualVoidMethodV = guest_NonvirtualVoidV;
    table->CallNonvirtualVoidMethod = guest_NonvirtualVoid_args;
    jni_classes_install(env, cls, jni_orig, table);
    call_object_method_a = table->CallObjectMethodA;
    table->CallObjectMethodA = s_call_object_method_a;
    call_object_method_v = table->CallObjectMethodV;
    table->CallObjectMethod = s_call_object_method;
    table->CallObjectMethodV = s_call_object_method_v;
    call_nonvirtual_object_method_a = table->CallNonvirtualObjectMethodA;
    table->CallNonvirtualObjectMethodA = s_call_nonvirtual_object_method_a;
    call_nonvirtual_object_method_v = table->CallNonvirtualObjectMethodV;
    table->CallNonvirtualObjectMethodV = s_call_nonvirtual_object_method_v;
    table->CallNonvirtualObjectMethod = s_call_nonvirtual_object_method;
    register_natives = table->RegisterNatives;
    table->RegisterNatives = s_register_natives;
    (*jvmti)->SetJNIFunctionTable(jvmti, table);
    (*jvmti)->Deallocate(jvmti, (unsigned char *)table);
  } else {
    (*jvmti)->DisposeEnvironment(jvmti);
    jvmti = NULL;
  }
}

JNIEXPORT jlong JNICALL Java_dev_apksim_ElfLoader_nativeLoad(JNIEnv *env, jclass c, jstring jpath, jstring jdir, jlong space) {
  if (!vm) {
    (*env)->GetJavaVM(env, &vm);
    install_table(env, c);
  }
  jnigraphics_init(env);
  assets_init(env);
  alooper_init(env);
  atrace_init(env);
  nativegl_init(env);
  const char *dir = (*env)->GetStringUTFChars(env, jdir, NULL);
  strlcpy(search, dir, sizeof search);
  elf_set_search_dir(dir);
  (*env)->ReleaseStringUTFChars(env, jdir, dir);
  const char *path = (*env)->GetStringUTFChars(env, jpath, NULL);
  char err[512] = "";
  Module *m = space ? elf_load_for((uint64_t)space, path, NULL, err, sizeof err) : elf_load(path, err, sizeof err);
  (*env)->ReleaseStringUTFChars(env, jpath, path);
  if (!m) {
    (*env)->ThrowNew(env, (*env)->FindClass(env, "java/lang/UnsatisfiedLinkError"), err);
    return 0;
  }
  return (jlong)m;
}

// Once per library, at its first load from Java, even when it came in earlier as another's dependency: ART keeps its
// own list of libraries System.load'ed and runs JNI_OnLoad for one not on it (fbjni registers its natives there). It
// asks bionic's dlsym for it, which finds that of a library it needs when it has none (issue 1135).
JNIEXPORT void JNICALL Java_dev_apksim_ElfLoader_nativeOnLoad(JNIEnv *env, jclass c, jlong handle, jobject loader) {
  Module *m = (Module *)handle;
  if (!m->jni_onload_done) {
    m->jni_onload_done = 1;
    jint (*onload)(JavaVM *, void *) = elf_find_in_group(m, "JNI_OnLoad");
    if (onload) {
      jobject outer = onload_loader;
      onload_loader = loader;
      onload(vm, NULL);
      onload_loader = outer;
    }
  }
}

// The module and its transitive DT_NEEDED dependencies, breadth first, for binding exported Java_* symbols.
JNIEXPORT jlongArray JNICALL Java_dev_apksim_ElfLoader_nativeLocalGroup(JNIEnv *env, jclass c, jlong handle) {
  Module *group[256];
  int n = elf_local_group((Module *)handle, group, 256);
  jlongArray out = (*env)->NewLongArray(env, n);
  if (!out) return NULL;
  jlong handles[256];
  for (int i = 0; i < n; i++) handles[i] = (jlong)group[i];
  (*env)->SetLongArrayRegion(env, out, 0, n, handles);
  return out;
}

// Exported Java_* names, newline-separated, for the Java side to bind.
JNIEXPORT jstring JNICALL Java_dev_apksim_ElfLoader_nativeJavaSymbols(JNIEnv *env, jclass c, jlong handle) {
  Module *m = (Module *)handle;
  size_t start = 1, count = 0;
  if (m->gnu_hash) {
    const uint32_t *h = m->gnu_hash;
    uint32_t nbuckets = h[0], symoff = h[1], bloom = h[2];
    const uint32_t *buckets = (const uint32_t *)((const uint64_t *)(h + 4) + bloom);
    const uint32_t *chain = buckets + nbuckets;
    uint32_t last = 0;
    for (uint32_t i = 0; i < nbuckets; i++) {
      if (buckets[i] > last) last = buckets[i];
    }
    if (symoff > 1) start = symoff;
    if (last >= symoff) {
      while (!(chain[last - symoff] & 1)) last++;
      count = last + 1;
    } else {
      count = symoff;
    }
  } else if (m->sysv_hash) {
    count = m->sysv_hash[1];
  }
  typedef struct { uint32_t name; uint8_t info, other; uint16_t shndx; uint64_t value, size; } Sym;
  const Sym *syms = m->symtab;
  if (!syms || !m->strtab) count = 0;
  size_t cap = 4096, len = 0;
  char *out = malloc(cap);
  out[0] = 0;
  for (size_t i = start; i < count; i++) {
    if (!syms[i].shndx) continue;
    const char *n = m->strtab + syms[i].name;
    if (strncmp(n, "Java_", 5)) continue;
    size_t l = strlen(n);
    if (len + l + 2 > cap) {
      cap = (len + l + 2) * 2;
      out = realloc(out, cap);
    }
    memcpy(out + len, n, l);
    len += l;
    out[len++] = '\n';
    out[len] = 0;
  }
  jstring r = (*env)->NewStringUTF(env, out);
  free(out);
  return r;
}

JNIEXPORT void JNICALL Java_dev_apksim_ElfLoader_nativeBind(JNIEnv *env, jclass c, jlong handle, jclass target, jstring jname, jstring jsig, jstring jsym) {
  const char *name = (*env)->GetStringUTFChars(env, jname, NULL);
  const char *sig = (*env)->GetStringUTFChars(env, jsig, NULL);
  const char *sym = (*env)->GetStringUTFChars(env, jsym, NULL);
  void *fn = elf_find((Module *)handle, sym);
  if (fn) {
    JNINativeMethod method = {(char *)name, (char *)sig, fn};
    (*env)->RegisterNatives(env, target, &method, 1);
  }
  (*env)->ReleaseStringUTFChars(env, jname, name);
  (*env)->ReleaseStringUTFChars(env, jsig, sig);
  (*env)->ReleaseStringUTFChars(env, jsym, sym);
}
