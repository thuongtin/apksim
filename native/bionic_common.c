// What the two bionic shims (bionic.c on macOS, linux/bionic_linux.c) share: imports nothing implements, signals, and
// the dynamic loader's calls.
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <pthread.h>
#include <signal.h>
#include <stdatomic.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>
#ifdef __linux__
#include <sys/syscall.h>
#endif

#include "elfloader.h"
#include "ndk_returns.h"

// TODO (December 2026): remove it, its reader (ElfLoader, the launcher's list) and bionic_host_has one release after the
// first that has the census.
volatile int native_fallthrough;
int bionic_host_has(const char *name) {
#ifdef __APPLE__
  // Never bound, census or not: the desktop's OpenGL needs a CGL context, and glGetString crashed without (issue 811).
  if (!strncmp(name, "gl", 2) && name[2] >= 'A' && name[2] <= 'Z') return 0;
#endif
  return dlsym(RTLD_DEFAULT, name) != NULL;
}

#define A_ENOSYS 38  // Linux's and Android's number, whatever the host's is

// A failed host call's errno, also where Android code keeps a pointer to it (bionic.c's set_errno).
static int fail(int host_errno) {
  bionic_set_errno(host_errno);
  return -1;
}
static int result(int r) { return r < 0 ? fail(errno) : r; }

// ---------------------------------------------------------------- missing imports
// An import nobody provides gets a stub: calling it prints the function's name and returns what that function's failure
// is (ndk_returns.h): NULL from one that returns a pointer, 0 as GL's and EGL's false, an error number from pthread_*,
// else -1 with errno ENOSYS. One slot per name for the whole process; past the last slot each kind of failure has one
// stub all further names share. A gl* or egl* stub is that only where nothing answers the call: with a real GLES context
// current on the thread, or for EGL a GLES library to load, it calls the real function (gles_target, jnigraphics.c).
enum { STUBS = 1024, KINDS = 3 };
static const char kinds[KINDS] = {'-', '0', 'E'};

// What a failing call leaves in variables a caller reads without looking at the result first (GL calls return
// nothing): zeros, as a GL without objects, extensions or a compiled shader would answer. count: 0 is one element, N
// the number in argument N - 1, -N one element if argument N - 1 (a buffer's size) is above 0.
// Each name's entries are together.
typedef struct { const char *name; signed char arg, size, count; } Out;
static const Out outs[] = {
    {"eglChooseConfig", 4, 4, 0}, {"eglGetConfigAttrib", 3, 4, 0}, {"eglGetConfigs", 3, 4, 0}, {"eglInitialize", 1, 4, 0},
    {"eglInitialize", 2, 4, 0}, {"eglQueryContext", 3, 4, 0}, {"eglQuerySurface", 3, 4, 0},
    {"glGetActiveAttrib", 3, 4, 0}, {"glGetActiveAttrib", 4, 4, 0}, {"glGetActiveAttrib", 5, 4, 0}, {"glGetActiveAttrib", 6, 1, -3},
    {"glGetActiveUniform", 3, 4, 0}, {"glGetActiveUniform", 4, 4, 0}, {"glGetActiveUniform", 5, 4, 0}, {"glGetActiveUniform", 6, 1, -3},
    {"glGetBooleani_v", 2, 1, 0}, {"glGetBooleanv", 1, 1, 0}, {"glGetBufferParameteriv", 2, 4, 0}, {"glGetBufferPointerv", 2, 8, 0},
    {"glGetFloatv", 1, 4, 0}, {"glGetFramebufferAttachmentParameteriv", 3, 4, 0}, {"glGetInteger64i_v", 2, 8, 0}, {"glGetInteger64v", 1, 8, 0},
    {"glGetIntegeri_v", 2, 4, 0}, {"glGetIntegerv", 1, 4, 0}, {"glGetInternalformativ", 4, 4, -4}, {"glGetProgramInfoLog", 2, 4, 0},
    {"glGetProgramInfoLog", 3, 1, -2}, {"glGetProgramiv", 2, 4, 0}, {"glGetQueryObjectuiv", 2, 4, 0}, {"glGetQueryiv", 2, 4, 0},
    {"glGetRenderbufferParameteriv", 2, 4, 0}, {"glGetShaderInfoLog", 2, 4, 0}, {"glGetShaderInfoLog", 3, 1, -2},
    {"glGetShaderPrecisionFormat", 2, 8, 0}, {"glGetShaderPrecisionFormat", 3, 4, 0}, {"glGetShaderiv", 2, 4, 0}, {"glGetSynciv", 3, 4, 0},
    {"glGetSynciv", 4, 4, -3}, {"glGetTexParameterfv", 2, 4, 0}, {"glGetTexParameteriv", 2, 4, 0},
    {"glGenBuffers", 1, 4, 1}, {"glGenFramebuffers", 1, 4, 1}, {"glGenFramebuffersOES", 1, 4, 1}, {"glGenProgramPipelines", 1, 4, 1},
    {"glGenQueries", 1, 4, 1}, {"glGenRenderbuffers", 1, 4, 1}, {"glGenRenderbuffersOES", 1, 4, 1}, {"glGenSamplers", 1, 4, 1},
    {"glGenTextures", 1, 4, 1}, {"glGenTransformFeedbacks", 1, 4, 1}, {"glGenVertexArrays", 1, 4, 1}, {"glGenVertexArraysOES", 1, 4, 1},
};

enum { OUTS = sizeof outs / sizeof outs[0] };

// out: its entries in outs. gl: a gl* or egl* function ('g'), or eglGetProcAddress ('e').
typedef struct { const char *name; char kind, gl; unsigned char out, out_end; _Atomic int calls; GlesCall real; } Stub;
_Static_assert(OUTS < 256, "Stub's out");
static Stub stubs[STUBS + KINDS];
static int stub_count;

// eglGetError is a loop's condition (until EGL_SUCCESS), and the reason for the call that failed before it.
static __thread int egl_failed;

// What stub_common (below) saves a call in: the arguments in registers, then the caller's stack with the rest. A real
// function is called from the same frame: with x and d back in the registers, and stack arguments from out.
typedef struct {
  uint64_t out[GLES_STACK];
  uint64_t x[STUB_REGISTERS], d[8];
  uint64_t locked, pad;
  uint64_t fp, ret, stack[];
} Frame;
_Static_assert(offsetof(Frame, fp) == (STUB_REGISTERS == 8 ? 224 : 208) && offsetof(Frame, x) == 80, "stub_common's frame");

typedef struct { uint64_t result; void *call; } Hit;  // both in registers; call, if any, is the function to call for the result

Hit stub_hit(int i, Frame *f) {
  Stub *s = &stubs[i];
  if (s->gl == 'e') {
    const char *wanted = (const char *)f->x[0];
    void *p = gles_symbol(wanted);
    // NULL is an answer, not a failure, where there is a GLES that lacks the function.
    if (p || (wanted && is_gl(wanted) && gles_has(NULL))) return (Hit){(uint64_t)p, NULL};
  } else if (s->gl) {
    void *real = gles_target(s->name, &s->real);
    if (real) {
      f->locked = (uint64_t)gles_enter(&s->real, f->x, f->stack, f->out);
      return (Hit){0, real};
    }
  }
  int calls = atomic_fetch_add(&s->calls, 1);
  // A GL call that only lacks its context: a device logs it too.
  int no_context = s->gl && is_gl(s->name) && !gles_current() && nativegl_available();
  if (calls < 20) {
    fprintf(stderr, no_context && gles_stand_in() ? "[apksim] native code called %s in a context of Java's EGL, which is a stand-in without --gles on%s\n"
                    : no_context ? "[apksim] native code called %s with no GLES context current on its thread%s\n"
                               : "[apksim] native code called unsupported function: %s%s\n",
            s->name ? s->name : "one of those past the first 1024 with no implementation (named as their library loaded)",
            calls == 19 ? " (further calls are not logged)" : "");
  }
  if (s->name) {
    if (!no_context) crash_note_called(s->name);  // for a crash's summary
    for (const Out *out = &outs[s->out]; out < &outs[s->out_end]; out++) {
      int n = out->count > 0 ? (int)f->x[out->count - 1] : out->count < 0 ? (int)f->x[-out->count - 1] > 0 : 1;
      uint64_t to = out->arg < STUB_REGISTERS ? f->x[out->arg] : f->stack[out->arg - STUB_REGISTERS];
      if (to && n > 0) memset((void *)to, 0, (size_t)n * (size_t)out->size);
    }
    if (!strcmp(s->name, "eglGetError")) {
      int failed = egl_failed;
      egl_failed = 0;
      return (Hit){failed ? 0x3001 /* EGL_NOT_INITIALIZED */ : 0x3000 /* EGL_SUCCESS */, NULL};
    }
    if (is_egl(s->name)) egl_failed = 1;
  }
  if (s->kind == 'E') return (Hit){A_ENOSYS, NULL};
  fail(ENOSYS);
  return (Hit){s->kind == '0' ? 0 : (uint64_t)-1, NULL};
}
void stub_left(Frame *f) { if (f->locked) gles_unlock(); }  // the real function has returned

// The stubs: each loads its number and jumps to stub_common, which hands stub_hit the argument registers (Frame), calls
// the real function if that names one, and zeroes the other result registers (a floating-point function's failure is
// 0, a struct's is zeros; no GL function returns either).
extern char stub_table[];
#define STR_(x) #x
#define STR(x) STR_(x)
#define STUB_TOTAL 1027  // STUBS + KINDS, for the assembler
_Static_assert(STUB_TOTAL == STUBS + KINDS, "stub_table's size");
#ifdef __APPLE__
#define SYM(x) "_" #x
#else
#define SYM(x) #x
#endif
#ifdef __x86_64__
#define STUB_SIZE 16
#define EACH(xs, ds) xs("rdi", 80) xs("rsi", 88) xs("rdx", 96) xs("rcx", 104) xs("r8", 112) xs("r9", 120) \
  ds("xmm0", 128) ds("xmm1", 136) ds("xmm2", 144) ds("xmm3", 152) ds("xmm4", 160) ds("xmm5", 168) ds("xmm6", 176) ds("xmm7", 184)
#define SAVE_X(r, at) "  mov %" r ", " #at "(%rsp)\n"
#define SAVE_D(r, at) "  movsd %" r ", " #at "(%rsp)\n"
#define LOAD_X(r, at) "  mov " #at "(%rsp), %" r "\n"
#define LOAD_D(r, at) "  movsd " #at "(%rsp), %" r "\n"
__asm__(".text\nstub_common:\n  push %rbp\n  mov %rsp, %rbp\n  sub $208, %rsp\n" EACH(SAVE_X, SAVE_D)
        "  mov %eax, %edi\n  mov %rsp, %rsi\n  call stub_hit@PLT\n  test %rdx, %rdx\n  je 1f\n  mov %rdx, %r11\n" EACH(LOAD_X, LOAD_D)
        "  call *%r11\n  mov %rax, 80(%rsp)\n  mov %rsp, %rdi\n  call stub_left@PLT\n  mov 80(%rsp), %rax\n"
        "1:\n  xor %edx, %edx\n  xorps %xmm0, %xmm0\n  xorps %xmm1, %xmm1\n"
        "  leave\n  ret\n.balign 16\n.globl stub_table\nstub_table:\n"
        ".set i, 0\n.rept " STR(STUB_TOTAL) "\n  .balign 16\n  mov $i, %eax\n  jmp stub_common\n.set i, i+1\n.endr\n");
#else
#define STUB_SIZE 8
#define EACH(op) "  " op " x0, x1, [sp, #80]\n  " op " x2, x3, [sp, #96]\n  " op " x4, x5, [sp, #112]\n  " op " x6, x7, [sp, #128]\n" \
  "  " op " d0, d1, [sp, #144]\n  " op " d2, d3, [sp, #160]\n  " op " d4, d5, [sp, #176]\n  " op " d6, d7, [sp, #192]\n"
__asm__(".text\n.p2align 2\n" SYM(stub_common) ":\n  stp x29, x30, [sp, #-16]!\n  mov x29, sp\n  sub sp, sp, #224\n" EACH("stp")
        "  mov x0, x16\n  mov x1, sp\n  bl " SYM(stub_hit) "\n  cbz x1, 1f\n  mov x16, x1\n" EACH("ldp")
        "  blr x16\n  str x0, [sp, #80]\n  mov x0, sp\n  bl " SYM(stub_left) "\n  ldr x0, [sp, #80]\n"
        "1:\n  mov x1, #0\n  movi v0.2d, #0\n  movi v1.2d, #0\n  movi v2.2d, #0\n  movi v3.2d, #0\n  mov sp, x29\n  ldp x29, x30, [sp], #16\n  ret\n"
        ".p2align 2\n.globl " SYM(stub_table) "\n" SYM(stub_table) ":\n"
        ".set i, 0\n.rept " STR(STUB_TOTAL) "\n  mov x16, #i\n  b " SYM(stub_common) "\n.set i, i+1\n.endr\n");
#endif

// What an imported variable nothing defines (SL_IID_ENGINE, AMEDIAFORMAT_KEY_MIME) reads as: NULL.
static char no_data[4096];

// Never NULL: a call through it would crash with nothing to say what was missing.
static void *stub_for(const char *name) {
  char kind = ndk_failure(name);
  if (kind == 'D') return no_data;
  // Extensions and functions the NDK does not declare: GL and EGL functions fail with 0.
  if (!kind) kind = is_gl(name) || is_egl(name) ? '0' : '-';
  for (int i = 0; i < stub_count; i++) {
    if (!strcmp(stubs[i].name, name)) return stub_table + STUB_SIZE * i;
  }
  if (stub_count < STUBS) {
    char *copy = strdup(name);
    if (copy) {
      stubs[stub_count].name = copy;
      stubs[stub_count].kind = kind;
      stubs[stub_count].gl = !strcmp(name, "eglGetProcAddress") ? 'e' : is_gl(name) || is_egl(name) ? 'g' : 0;
      int out = 0;
      while (out < OUTS && strcmp(outs[out].name, name)) out++;
      stubs[stub_count].out = stubs[stub_count].out_end = (unsigned char)out;
      while (out < OUTS && !strcmp(outs[out].name, name)) stubs[stub_count].out_end = (unsigned char)++out;
      return stub_table + STUB_SIZE * stub_count++;
    }
  }
  int k = 0;
  while (kinds[k] != kind) k++;
  stubs[STUBS + k].kind = kind;
  return stub_table + STUB_SIZE * (STUBS + k);
}
static pthread_mutex_t stub_lock = PTHREAD_MUTEX_INITIALIZER;
void *missing_stub(const char *name) {
  pthread_mutex_lock(&stub_lock);
  void *p = stub_for(name);
  pthread_mutex_unlock(&stub_lock);
  return p;
}

// A GL or EGL function for dlsym and eglGetProcAddress: its stub if the real GLES library has it, which this loads if
// there is one for native code, else NULL (an app that finds none takes another path). Without native EGL its functions
// are not there, but for eglGetProcAddress once Java has loaded a real GLES, for a loader that looks that up first.
// NULL too past the last slot, whose stubs do not know which function they are.
void *gles_symbol(const char *name) {
  if (!name) return NULL;
  int there = is_gl(name) || (is_egl(name) && nativegl_available()) ? gles_has(name)
                                                                    : !strcmp(name, "eglGetProcAddress") && gles_has(NULL);
  if (!there) return NULL;
  char *stub = missing_stub(name);
  return stub < stub_table + STUB_SIZE * STUBS ? stub : NULL;
}

// ---------------------------------------------------------------- signals
// They belong to the JVM: registering handlers from a library would break it. What an app sets is only remembered, but
// for Go's handler of a fault in its own code (rawsyscalls.c, raw_handler).
// Bionic's sigset_t is 8 bytes (glibc's 128, macOS's 4).
static _Atomic char handled[65];  // has a handler of the app's (or is ignored)
static int s_sigaction(int s, const void *a, void *o) {
  if (o) memset(o, 0, 32);
  if (a && s > 0 && s <= 64) {
    void *handler = *(void *const *)((const char *)a + 8);  // after the flags
    handled[s] = handler != NULL;
#ifdef __APPLE__
    if (s == 7 || s == 11) raw_handler(s, handler, __builtin_return_address(0));
#endif
  }
  return 0;
}
static void *s_signal(int s, void *h) {
  if (s > 0 && s <= 64) handled[s] = h != NULL;
  return NULL;
}
static int s_sigemptyset(uint64_t *m) { *m = 0; return 0; }
static int s_sigfillset(uint64_t *m) { *m = ~0ULL; return 0; }
static int s_sigaddset(uint64_t *m, int s) { *m |= 1ULL << (s - 1); return 0; }
static int s_sigdelset(uint64_t *m, int s) { *m &= ~(1ULL << (s - 1)); return 0; }
static int s_sigismember(const uint64_t *m, int s) { return (int)((*m >> (s - 1)) & 1); }
static int s_sigprocmask(int h, const uint64_t *m, uint64_t *o) {
  if (o) *o = 0;
  return 0;
}
static int s_sigpending(uint64_t *m) { *m = 0; return 0; }

// What SIGRTMIN and SIGRTMAX are: bionic keeps the first ten real-time signals (32 to 41) for itself (Android 16's; nine
// before), glibc two. As any other signal's, a handler for one is remembered and never run, on the Mac, which has no such
// signals, as on Linux: sent to this process with one set it is dropped, without one it is EINVAL on the Mac.
static int s_sigrtmin(void) { return 42; }
static int s_sigrtmax(void) { return 64; }

// Linux's signal number as the host's; -1 for one macOS lacks (SIGSTKFLT, SIGPWR, the real-time ones).
static int signal_a2d(int s) {
#ifndef __APPLE__
  return s;
#else
  switch (s) {
    case 7: return SIGBUS;
    case 10: return SIGUSR1;
    case 12: return SIGUSR2;
    case 16: case 30: return -1;
    case 17: return SIGCHLD;
    case 18: return SIGCONT;
    case 19: return SIGSTOP;
    case 20: return SIGTSTP;
    case 23: return SIGURG;
    case 29: return SIGIO;
    case 31: return SIGSYS;
    default: return s >= 0 && s < 32 ? s : -1;
  }
#endif
}
// A signal sent to this process that the app has a handler for would meet the default action here, which ends the
// process for most: it is dropped. One that ends the process on purpose still does.
static int dropped(int s) {
  int fatal = s == 4 || s == 5 || s == 6 || s == 7 || s == 8 || s == 9 || s == 11 || s == 15;  // ILL TRAP ABRT BUS FPE KILL SEGV TERM
  return s > 0 && s <= 64 && handled[s] && !fatal;
}
static int s_kill(int pid, int s) {
  if (s < 0 || s > 64) return fail(EINVAL);
  if (pid == getpid() && dropped(s)) return 0;
  int h = signal_a2d(s);
  return h < 0 ? fail(EINVAL) : result(kill(pid, h));
}
static int s_raise(int s) {
  if (s < 0 || s > 64) return fail(EINVAL);
  if (dropped(s)) return 0;
  int h = signal_a2d(s);
  return h < 0 ? fail(EINVAL) : result(raise(h));
}
static int s_pthread_kill(pthread_t t, int s) {
  if (s < 0 || s > 64) return EINVAL;  // 22 on both
  if (dropped(s)) return 0;
  int h = signal_a2d(s);
  return h < 0 ? EINVAL : bionic_errno_to_android(pthread_kill(t, h));
}
// macOS has no tgkill, and no thread for a Linux tid: nothing is sent there.
static int s_tgkill(int tgid, int tid, int s) {
  if (s < 0 || s > 64) return fail(EINVAL);
#ifdef __linux__
  if (tgid != getpid() || !dropped(s)) return result((int)syscall(SYS_tgkill, tgid, tid, s));
#endif
  return 0;
}
static const char *const signal_names[65] = {
    [1] = "HUP", "INT", "QUIT", "ILL", "TRAP", "ABRT", "BUS", "FPE", "KILL", "USR1", "SEGV", "USR2", "PIPE", "ALRM", "TERM",
    "STKFLT", "CHLD", "CONT", "STOP", "TSTP", "TTIN", "TTOU", "URG", "XCPU", "XFSZ", "VTALRM", "PROF", "WINCH", "IO", "PWR", "SYS"};
static const char *const signal_texts[65] = {
    [1] = "Hangup", "Interrupt", "Quit", "Illegal instruction", "Trap", "Aborted", "Bus error", "Floating point exception",
    "Killed", "User signal 1", "Segmentation fault", "User signal 2", "Broken pipe", "Alarm clock", "Terminated", "Stack fault",
    "Child exited", "Continue", "Stopped (signal)", "Stopped", "Stopped (tty input)", "Stopped (tty output)",
    "Urgent I/O condition", "CPU time limit exceeded", "File size limit exceeded", "Virtual timer expired",
    "Profiling timer expired", "Window size changed", "I/O possible", "Power failure", "Bad system call"};
static char *s_strsignal(int s) {
  static __thread char text[32];
  if (s > 0 && s < 32) return (char *)signal_texts[s];
  snprintf(text, sizeof text, s >= 32 && s <= 64 ? "Real-time signal %d" : "Unknown signal %d", s >= 32 && s <= 64 ? s - 32 : s);
  return text;
}

// ---------------------------------------------------------------- dynamic loader, for libraries that look things up

const char *elf_search_dir(void);
static __thread char dl_error[512];
static __thread int dl_failed;
#define DL_FAIL(...) (snprintf(dl_error, sizeof dl_error, __VA_ARGS__), dl_failed = 1, (void *)NULL)

// dlopen's handles for what is not a library of the APK: everything loaded (dlopen(NULL)), and a system library, whose
// symbols the shim has.
static char all_libraries, system_library;
#define A_RTLD_NOLOAD 4
#define A_RTLD_NEXT ((void *)-1L)  // LP64 bionic: RTLD_DEFAULT is 0 and RTLD_NEXT -1, whatever the host's are

// file: a library's file that is open already (android_dlopen_ext), or NULL.
static void *open_library(const char *name, int flags, const ElfFile *file, const void *from) {
  if (!name) return &all_libraries;
  const char *base = strrchr(name, '/');
  base = base ? base + 1 : name;
  Module *m;
  // From a library of a class loader the app made (a plugin's): the file it names, or its neighbour, before the app's.
  Module *caller = elf_module_for(from);
  // A file of its own; for a second copy by a plain name bionic too finds the loaded one first.
  if (file && (file->fd >= 0 || (base != name && !access(name, F_OK)))) {
    char why[400] = "";
    ElfFile asked = *file;
    asked.loaded_only = (flags & A_RTLD_NOLOAD) != 0;
    if ((m = elf_load_file(caller ? caller->space : 0, name, caller && file->fd >= 0 ? caller->dir : NULL, &asked, why, sizeof why))) return m;
    return DL_FAIL("dlopen failed: %s", why);
  }
  if (caller && caller->space && elf_system_lib(base) != ELF_SYSTEM) {
    char own[1200], why[400] = "";
    if (base != name) strlcpy(own, name, sizeof own);
    else if ((m = elf_loaded_for(caller->space, base))) return m;
    else if (!elf_in_runpath(caller, base, own, sizeof own)) snprintf(own, sizeof own, "%s/%s", caller->dir, base);
    if (!access(own, F_OK)) {
      if ((m = elf_load_for(caller->space, own, base == name ? caller->dir : NULL, why, sizeof why))) return m;
      return DL_FAIL("dlopen failed: %s", why);
    }
  }
  if ((m = elf_loaded(base))) return m;
  // A system library, by name or from where a device keeps them. One apksim has nothing of is not there: an app that
  // asks for libvulkan.so or libaaudio.so this way takes another path when it gets NULL (Oboe: OpenSL ES), where a
  // handle without one working function left it calling NULL.
  int system = elf_system_lib(base);
  char path[1200], err[400] = "";
  // Beside the caller, where its DT_RUNPATH says so, or in the APK, whose own copy goes ahead of a system library, as on a device.
  int packaged = base == name && system != ELF_SYSTEM && elf_in_runpath(caller, base, path, sizeof path);
  if (!packaged) {
    snprintf(path, sizeof path, "%s/%s", elf_search_dir(), base);
    packaged = !access(path, F_OK);
  }
  if (system && !packaged && (base == name || !strncmp(name, "/system/", 8) || !strncmp(name, "/apex/", 6))) {
    if (system != ELF_SYSTEM_UNIMPLEMENTED) return &system_library;
    static _Atomic int said;
    if (atomic_fetch_add(&said, 1) < 20) fprintf(stderr, "[apksim] dlopen(\"%s\") fails: apksim has no implementation of it\n", name);
    return DL_FAIL("dlopen failed: library \"%s\" not found", name);
  }
  if (flags & A_RTLD_NOLOAD) return DL_FAIL("dlopen failed: library \"%s\" wasn't loaded and RTLD_NOLOAD prevented it", name);
  if (base != name) {
    if ((m = elf_load(name, err, sizeof err))) return m;
    // Not at that path (an app may build it from a device's folders): the APK's own library of that name.
    if (access(name, F_OK) == 0) return DL_FAIL("dlopen failed: %s", err);
  }
  if (!packaged) return DL_FAIL("dlopen failed: library \"%s\" not found", name);
  if ((m = elf_load(path, err, sizeof err))) return m;
  return DL_FAIL("dlopen failed: %s", err);
}

static void *s_dlopen(const char *name, int flags) { return open_library(name, flags, NULL, __builtin_return_address(0)); }

// android_dlextinfo and its flags (android/dlext.h).
typedef struct {
  uint64_t flags;
  void *reserved_addr;
  size_t reserved_size;
  int relro_fd, library_fd;
  int64_t library_fd_offset;
  void *library_namespace;
} DlExtInfo;
enum { EXT_RESERVED = 0x1, EXT_LIBRARY_FD = 0x10, EXT_FD_OFFSET = 0x20, EXT_FORCE_LOAD = 0x40, EXT_NAMESPACE = 0x200, EXT_VALID = 0x67f };

// Without info it is dlopen. Its own file or a second copy of a library is loaded as asked. The address hint and the
// shared RELRO only save memory, and are left; a namespace can only be one that an app cannot get here.
static void *open_ext(const char *name, int flags, const DlExtInfo *info, const void *caller) {
  if (!info || !name) return open_library(name, flags, NULL, caller);
  uint64_t f = info->flags;
  if (f & ~(uint64_t)EXT_VALID) return DL_FAIL("dlopen failed: invalid extended flags to android_dlopen_ext: 0x%llx", (unsigned long long)f);
  if ((f & EXT_FD_OFFSET) && !(f & EXT_LIBRARY_FD)) {
    return DL_FAIL("dlopen failed: invalid extended flag combination (ANDROID_DLEXT_USE_LIBRARY_FD_OFFSET without ANDROID_DLEXT_USE_LIBRARY_FD): 0x%llx", (unsigned long long)f);
  }
  if ((f & EXT_NAMESPACE) && !info->library_namespace) return DL_FAIL("dlopen failed: ANDROID_DLEXT_USE_NAMESPACE is set but extinfo->library_namespace is null");
  if (f & EXT_RESERVED) {
    fprintf(stderr, "[apksim] android_dlopen_ext(\"%s\") fails: apksim loads no library at an address the app chose\n", name);
    return DL_FAIL("dlopen failed: library \"%s\" cannot be loaded in the reserved address space", name);
  }
  if (!(f & (EXT_LIBRARY_FD | EXT_FORCE_LOAD))) return open_library(name, flags, NULL, caller);
  struct stat st;
  if ((f & EXT_LIBRARY_FD) && fstat(info->library_fd, &st)) {
    return DL_FAIL("dlopen failed: unable to stat file for the library \"%s\" fd %d: %s", name, info->library_fd, strerror(errno));
  }
  ElfFile file = {.fd = f & EXT_LIBRARY_FD ? info->library_fd : -1, .offset = f & EXT_FD_OFFSET ? info->library_fd_offset : 0, .again = (f & EXT_FORCE_LOAD) != 0};
  if (file.offset < 0) return DL_FAIL("dlopen failed: file offset for the library \"%s\" is negative: %lld", name, (long long)file.offset);
  if (file.offset % 4096) return DL_FAIL("dlopen failed: file offset for the library \"%s\" is not page-aligned: %lld", name, (long long)file.offset);
  return open_library(name, flags, &file, caller);
}
static void *s_dlopen_ext(const char *name, int flags, const DlExtInfo *info) { return open_ext(name, flags, info, __builtin_return_address(0)); }

static void *symbol(void *handle, const char *name, const void *caller) {
  void *p = NULL;
  if (handle == A_RTLD_NEXT) {
    // Only what comes after the caller's library (elf_find_next), never its own definition (issue 875).
    p = elf_find_next(caller, name);
  } else if (handle == &system_library) {
    // The library's own function ahead of one an app's library defines by that name (an interposer looks up libc's).
    p = bionic_lookup(name);
    if (!p) p = elf_find_visible(elf_module_for(caller), name);
  } else {
    if (handle && handle != &all_libraries) p = elf_find_in_group(handle, name);
    if (!p) p = elf_find_visible(elf_module_for(caller), name);
#ifdef __APPLE__
    // An app that carries an ICU asks that library for one version after another: the device's is not its answer.
    if (!p && handle && handle != &all_libraries && icu_lookup(name) && !elf_group_needs(handle, ELF_SYSTEM_AFTER_APP)) {
      return DL_FAIL("undefined symbol: %s", name);
    }
#endif
  }
  if (!p) p = bionic_lookup(name);
  if (!p) p = gles_symbol(name);
  return p ? p : DL_FAIL("undefined symbol: %s", name);
}

static void *s_dlsym(void *handle, const char *name) { return symbol(handle, name, __builtin_return_address(0)); }
// The libraries' version definitions are not read. The host's own would take apksim's handles for its.
static void *s_dlvsym(void *handle, const char *name, const char *version) { return symbol(handle, name, __builtin_return_address(0)); }

// The dynamic linker's own entrances, which take the caller's address: crash reporters and hooking libraries look them up
// in libdl.so to load a library as if from another one. The two that differ by host are in its table.
static void *loader_dlopen(const char *name, int flags, const void *caller) { return open_library(name, flags, NULL, caller); }
static void *loader_dlvsym(void *handle, const char *name, const char *version, const void *caller) { return symbol(handle, name, caller); }

static int s_dlclose(void *handle) { return 0; }

// The message is good until the next dl* call of the thread, as bionic's.
static const char *s_dlerror(void) {
  if (!dl_failed) return NULL;
  dl_failed = 0;
  return dl_error;
}

// ---------------------------------------------------------------- standard output
// A library that sends its stdout and stderr to the log (gomobile, many an app's JNI_OnLoad) puts a pipe over 1 and 2
// and logs what a thread reads from it. On a device the two are /dev/null and the log is elsewhere; here they are
// apksim's and the JVM's own, and the log is written to 2: every line went into the pipe it had come from, and once that
// was full, whoever printed next (the main thread) waited for ever. So they stay where they are, and what the library
// prints shows there without the detour.
int bionic_keeps_output(int oldfd, int newfd) { return (newfd == 1 || newfd == 2) && oldfd != newfd && fcntl(oldfd, F_GETFD) >= 0; }

// ---------------------------------------------------------------- system properties
// The CPU's names, as Java's Build has them (DeviceIdentity.cpu): the ABI of the libraries this loader runs, and no 32-bit
// one; the Android version; and what Java gives (ElfLoader.device: Build.VERSION's and the named device's), which comes
// first. Every other name is absent. A prop_info is an entry of either table.
#ifdef __aarch64__
#define ABI "arm64-v8a"
#else
#define ABI "x86_64"
#endif
typedef struct { const char *name, *value; } Property;
static const Property properties[] = {
    {"ro.product.cpu.abi", ABI}, {"ro.product.cpu.abilist", ABI}, {"ro.product.cpu.abilist64", ABI},
    {"ro.build.version.sdk", "37"},
};
Device bionic_device;
static Property *_Atomic device_properties;  // up to one without a name; an older table stays, as a library may hold its entries
enum { PROPERTY_MAX = 91 };                  // PROP_VALUE_MAX less the 0: what a caller's buffer has room for

static char *java_text(JNIEnv *env, jstring s, size_t most) {
  const char *u = s ? (*env)->GetStringUTFChars(env, s, NULL) : NULL;
  char *copy = u ? strndup(u, most) : NULL;
  if (u) (*env)->ReleaseStringUTFChars(env, s, u);
  return copy;
}

JNIEXPORT void JNICALL Java_dev_apksim_ElfLoader_nativeSetDevice(JNIEnv *env, jclass c, jobjectArray names, jobjectArray values, jint cpus,
                                                                  jlong memory, jstring release) {
  jsize n = (*env)->GetArrayLength(env, names), count = 0;
  Property *table = calloc((size_t)n + 1, sizeof *table);
  if (!table) return;
  for (jsize i = 0; i < n; i++) {
    jstring name = (*env)->GetObjectArrayElement(env, names, i), value = (*env)->GetObjectArrayElement(env, values, i);
    char *k = java_text(env, name, 1024), *v = java_text(env, value, PROPERTY_MAX);
    if (k && v) table[count++] = (Property){k, v};
    (*env)->DeleteLocalRef(env, name);
    (*env)->DeleteLocalRef(env, value);
  }
  atomic_store(&device_properties, table);
  atomic_store(&bionic_device.cpus, cpus);
  atomic_store(&bionic_device.memory, memory);
  char *r = java_text(env, release, sizeof bionic_device.release - 1);
  strcpy(bionic_device.release, r ? r : "");
  free(r);
}

const void *bionic_property_find(const char *name) {
  const Property *own = atomic_load(&device_properties);
  for (; name && own && own->name; own++) {
    if (!strcmp(name, own->name)) return own;
  }
  for (size_t i = 0; name && i < sizeof properties / sizeof *properties; i++) {
    if (!strcmp(name, properties[i].name)) return &properties[i];
  }
  return NULL;
}
// The readers take the NULL a caller should not pass them: Flutter's did, with find's answer for an absent name.
int bionic_property_read(const void *pi, char *name, char *value) {
  const Property *p = pi;
  if (name) strcpy(name, p ? p->name : "");
  if (value) strcpy(value, p ? p->value : "");
  return p ? (int)strlen(p->value) : 0;
}
int bionic_property_get(const char *name, char *value) { return bionic_property_read(bionic_property_find(name), NULL, value); }
// android_get_device_api_level: bionic's reads the property too, and says -1 when that is no level.
int bionic_api_level(void) {
  char v[PROPERTY_MAX + 1];
  int level = bionic_property_get("ro.build.version.sdk", v) ? atoi(v) : 0;
  return level > 0 ? level : -1;
}
void bionic_property_read_callback(const void *pi, void (*cb)(void *, const char *, const char *, uint32_t), void *cookie) {
  const Property *p = pi;
  if (p && cb) cb(cookie, p->name, p->value, (uint32_t)strlen(p->value) << 24);  // bionic keeps the length in the serial's top byte
}

// ---------------------------------------------------------------- liblog's levels
// With no log.tag property set: the app's own minimum if it set one, else the caller's default. Answering yes to
// everything made native code format (and print) every verbose and debug line.
enum { LOG_UNSET = 1 };  // ANDROID_LOG_DEFAULT
static _Atomic int log_minimum = LOG_UNSET;
static int s_log_set_minimum(int priority) { return atomic_exchange(&log_minimum, priority); }
static int s_log_get_minimum(void) { return atomic_load(&log_minimum); }
static int s_log_is_loggable(int priority, const char *tag, int otherwise) {
  int minimum = atomic_load(&log_minimum);
  return priority >= (minimum == LOG_UNSET ? otherwise : minimum);
}
static int s_log_is_loggable_len(int priority, const char *tag, size_t n, int otherwise) { return s_log_is_loggable(priority, tag, otherwise); }

// ---------------------------------------------------------------- the environment
// What init gives every app process, which native code reads with no fallback (Skia's Android font manager opens
// getenv("ANDROID_ROOT") + "/fonts/" + each file of fonts.xml; DevicePaths maps /system/fonts). The rest is the host's.
static char *s_getenv(const char *name) {
  if (name && !strncmp(name, "ANDROID_", 8)) {
    if (!strcmp(name, "ANDROID_ROOT")) return "/system";
    if (!strcmp(name, "ANDROID_DATA")) return "/data";
    if (!strcmp(name, "ANDROID_STORAGE")) return "/storage";
  }
  return getenv(name);
}

// ---------------------------------------------------------------- FORTIFY's names
// What NDK code built with FORTIFY calls instead of poll, recvfrom, umask and the rest when the compiler knew the
// buffer's size (Cronet, WebRTC and most of what is built with _FORTIFY_SOURCE=2). As in bionic, a call that would go
// past that size ends the process; any other is the plain call, made through the shim's own function of that name, so
// addresses, flags and folders are converted as in one that was not fortified. The older ones (memcpy to readlink)
// are in each host's file.
static void fortify_fatal(const char *fn, size_t n, size_t c) {
  fprintf(stderr, "F/libc: FORTIFY: %s: prevented %zu-byte access past a %zu-byte buffer\n", fn, n, c);
  abort();
}
// The shim's function [name], looked up once.
#define SHIM(type, name) ({ static _Atomic(void *) at; void *f_ = atomic_load(&at); if (!f_) atomic_store(&at, f_ = bionic_lookup(name)); (type)f_; })
// pthread_cleanup_push and pop, which are macros over these two, with the caller's 24 bytes for the entry. An exiting
// thread runs what is left, before its keys' destructors.
typedef struct Cleanup { struct Cleanup *before; void (*run)(void *); void *arg; } Cleanup;
static __thread Cleanup *cleanups;
static void s_cleanup_push(Cleanup *c, void (*run)(void *), void *arg) {
  *c = (Cleanup){cleanups, run, arg};
  cleanups = c;
}
static void s_cleanup_pop(Cleanup *c, int execute) {
  cleanups = c->before;
  if (execute) c->run(c->arg);
}
static void s_pthread_exit(void *result) {
  while (cleanups) s_cleanup_pop(cleanups, 1);
  pthread_exit(result);
}
struct pollfd;
// bionic's nfds_t is an unsigned int, its sigset_t 8 bytes.
static int s_ppoll(struct pollfd *fds, unsigned n, const struct timespec *t, const uint64_t *mask) {
#ifdef __linux__
  // The kernel writes what is left of the time to its argument, which is the caller's const one.
  struct timespec left = t ? *t : (struct timespec){0};
  return result((int)syscall(SYS_ppoll, fds, n, t ? &left : NULL, mask, sizeof *mask));
#else
  if (t && (t->tv_sec < 0 || t->tv_nsec < 0 || t->tv_nsec > 999999999)) return fail(EINVAL);
  // No such call on macOS: poll, whose milliseconds are the time rounded up. The signal mask is the JVM's (rawsyscalls.c).
  int ms = !t ? -1 : t->tv_sec > 2000000 ? 2000000000 : (int)(t->tv_sec * 1000 + (t->tv_nsec + 999999) / 1000000);
  return SHIM(int (*)(struct pollfd *, unsigned, int), "poll")(fds, n, ms);
#endif
}
enum { POLLFD_SIZE = 8 };
static int s_ppoll_chk(struct pollfd *fds, unsigned n, const struct timespec *t, const uint64_t *mask, size_t c) {
  if (c / POLLFD_SIZE < n) fortify_fatal("ppoll", (size_t)n * POLLFD_SIZE, c);
  return s_ppoll(fds, n, t, mask);
}
static ssize_t s_pread64_chk(int fd, void *b, size_t n, int64_t at, size_t c) {
  if (n > c) fortify_fatal("pread64", n, c);
  return SHIM(ssize_t (*)(int, void *, size_t, int64_t), "pread64")(fd, b, n, at);
}
static ssize_t s_pwrite64_chk(int fd, const void *b, size_t n, int64_t at, size_t c) {
  if (n > c) fortify_fatal("pwrite64", n, c);
  return SHIM(ssize_t (*)(int, const void *, size_t, int64_t), "pwrite64")(fd, b, n, at);
}
static ssize_t s_readlinkat_chk(int dir, const char *path, char *b, size_t n, size_t c) {
  if (n > c) fortify_fatal("readlinkat", n, c);
  return SHIM(ssize_t (*)(int, const char *, char *, size_t), "readlinkat")(dir, path, b, n);
}
static ssize_t s_recvfrom_chk(int s, void *b, size_t n, size_t c, int flags, void *from, void *from_size) {
  if (n > c) fortify_fatal("recvfrom", n, c);
  return SHIM(ssize_t (*)(int, void *, size_t, int, void *, void *), "recvfrom")(s, b, n, flags, from, from_size);
}
static ssize_t s_sendto_chk(int s, const void *b, size_t n, size_t c, int flags, const void *to, unsigned to_size) {
  if (n > c) fortify_fatal("sendto", n, c);
  return SHIM(ssize_t (*)(int, const void *, size_t, int, const void *, unsigned), "sendto")(s, b, n, flags, to, to_size);
}
static char *s_getcwd_chk(char *b, size_t n, size_t c) {
  if (n > c) fortify_fatal("getcwd", n, c);
  return SHIM(char *(*)(char *, size_t), "getcwd")(b, n);
}
static mode_t s_umask_chk(mode_t mode) {
  if ((mode & 0777) != mode) {
    fprintf(stderr, "F/libc: FORTIFY: umask: called with invalid mask %o\n", (unsigned)mode);
    abort();
  }
  return umask(mode);
}
static void *s_mempcpy(void *d, const void *s, size_t n) { return (char *)memcpy(d, s, n) + n; }
static void *s_mempcpy_chk(void *d, const void *s, size_t n, size_t c) {
  if (n > c) fortify_fatal("mempcpy", n, c);
  return s_mempcpy(d, s, n);
}
static void *s_memrchr_chk(const void *s, int ch, size_t n, size_t c) {
  if (n > c) fortify_fatal("memrchr", n, c);
  const unsigned char *p = s;
  while (n--) if (p[n] == (unsigned char)ch) return (void *)(p + n);
  return NULL;
}
static char *s_stpncpy_chk2(char *d, const char *s, size_t n, size_t dst_size, size_t src_size) {
  if (n > dst_size) fortify_fatal("stpncpy", n, dst_size);
  if (n > src_size && strnlen(s, src_size) == src_size) fortify_fatal("stpncpy (read)", n, src_size);
  return stpncpy(d, s, n);
}

typedef struct { const char *name; void *fn; } Entry;
#define E(a, b) {a, (void *)b}
void *common_lookup(const char *name) {
  static const Entry table[] = {
      E("dlopen", s_dlopen), E("dlsym", s_dlsym), E("dlvsym", s_dlvsym), E("dlclose", s_dlclose), E("dlerror", s_dlerror),
      E("android_dlopen_ext", s_dlopen_ext),
      E("__loader_dlopen", loader_dlopen), E("__loader_android_dlopen_ext", open_ext), E("__loader_dlsym", symbol),
      E("__loader_dlvsym", loader_dlvsym), E("__loader_dlclose", s_dlclose), E("__loader_dlerror", s_dlerror),
      E("sigaction", s_sigaction), E("sigaction64", s_sigaction), E("signal", s_signal), E("bsd_signal", s_signal),
      E("sigemptyset", s_sigemptyset), E("sigemptyset64", s_sigemptyset), E("sigfillset", s_sigfillset), E("sigfillset64", s_sigfillset),
      E("sigaddset", s_sigaddset), E("sigaddset64", s_sigaddset), E("sigdelset", s_sigdelset), E("sigdelset64", s_sigdelset),
      E("sigismember", s_sigismember), E("sigismember64", s_sigismember), E("sigpending", s_sigpending),
      E("sigprocmask", s_sigprocmask), E("sigprocmask64", s_sigprocmask), E("pthread_sigmask", s_sigprocmask), E("pthread_sigmask64", s_sigprocmask),
      E("kill", s_kill), E("raise", s_raise), E("pthread_kill", s_pthread_kill), E("tgkill", s_tgkill), E("strsignal", s_strsignal),
      E("__libc_current_sigrtmin", s_sigrtmin), E("__libc_current_sigrtmax", s_sigrtmax),
      E("sys_siglist", signal_texts), E("sys_signame", signal_names),
      E("__android_log_is_loggable", s_log_is_loggable), E("__android_log_is_loggable_len", s_log_is_loggable_len),
      E("__android_log_set_minimum_priority", s_log_set_minimum), E("__android_log_get_minimum_priority", s_log_get_minimum),
      E("getenv", s_getenv),
      E("__pthread_cleanup_push", s_cleanup_push), E("__pthread_cleanup_pop", s_cleanup_pop), E("pthread_exit", s_pthread_exit),
      E("ppoll", s_ppoll), E("ppoll64", s_ppoll), E("mempcpy", s_mempcpy),
      E("__ppoll_chk", s_ppoll_chk), E("__ppoll64_chk", s_ppoll_chk),
      E("__pread64_chk", s_pread64_chk), E("__pwrite64_chk", s_pwrite64_chk), E("__readlinkat_chk", s_readlinkat_chk),
      E("__recvfrom_chk", s_recvfrom_chk), E("__sendto_chk", s_sendto_chk), E("__getcwd_chk", s_getcwd_chk),
      E("__umask_chk", s_umask_chk), E("__mempcpy_chk", s_mempcpy_chk), E("__memrchr_chk", s_memrchr_chk),
      E("__stpncpy_chk2", s_stpncpy_chk2),
  };
  for (size_t i = 0; i < sizeof table / sizeof table[0]; i++) {
    if (!strcmp(table[i].name, name)) return table[i].fn;
  }
  return NULL;
}
