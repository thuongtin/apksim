// What the two bionic shims (bionic.c on macOS, linux/bionic_linux.c) share: imports nothing implements and the dynamic
// loader's calls (and bionic_signals.c, which common_lookup asks).
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#ifdef __APPLE__
#include <crt_externs.h>
#else
#include <sys/syscall.h>
#endif
#include <time.h>
#include <unistd.h>
#ifdef __linux__
#include <malloc.h>
#else
#include <malloc/malloc.h>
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
#define A_ENOMEM 12
#define A_EINVAL 22

// A failed host call's errno, also where Android code keeps a pointer to it (bionic.c's set_errno).
static int fail(int host_errno) {
  bionic_set_errno(host_errno);
  return -1;
}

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
    dprintf(bionic_log_fd(), no_context && gles_stand_in() ? "[apksim] native code called %s in a context of Java's EGL, which is a stand-in without --gles on%s\n"
                    : no_context ? "[apksim] native code called %s with no GLES context current on its thread%s\n"
                               : "[apksim] native code called unsupported function: %s%s\n",
            s->name ? s->name : "one of those past the first 1024 with no implementation (named as their library loaded)",
            calls == 19 ? " (further calls are not logged)" : "");
  }
  if (s->name) {
    if (!no_context) crash_note_called(s->name);  // for a crash's summary
    if (s->gl && !nativegl_available()) crash_note_gles(nativegl_problem());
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

// What an imported variable nothing defines (AMEDIAFORMAT_KEY_MIME) reads as: NULL.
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
  if (!there) {
    // On a Mac without the library. The names were not imported, so nothing was said as the app's library loaded.
    if ((is_gl(name) || is_egl(name)) && !nativegl_available() && nativegl_problem()[0]) {
      static _Atomic int said;
      if (!atomic_exchange(&said, 1)) {
        dprintf(bionic_log_fd(), "[apksim] dlsym(\"%s\") fails: it is a function of OpenGL ES%s\n", name, nativegl_problem());
      }
      crash_note_gles(nativegl_problem());
    }
    return NULL;
  }
  char *stub = missing_stub(name);
  return stub < stub_table + STUB_SIZE * STUBS ? stub : NULL;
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
  const char *sysdir = elf_syslib_dir();
  size_t syslen = sysdir ? strlen(sysdir) : 0;
  int in_syslib = syslen > 0 && !strncmp(name, sysdir, syslen) && name[syslen] == '/' && !strchr(name + syslen + 1, '/');
  // A file of its own; for a second copy by a plain name bionic too finds the loaded one first.
  if (file && (file->fd >= 0 || (base != name && !in_syslib && !access(name, F_OK)))) {
    char why[400] = "";
    ElfFile asked = *file;
    asked.loaded_only = (flags & A_RTLD_NOLOAD) != 0;
    if ((m = elf_load_file(caller ? caller->space : 0, name, caller && file->fd >= 0 ? caller->dir : NULL, &asked, why, sizeof why))) return m;
    return DL_FAIL("dlopen failed: %s", why);
  }
  if (caller && caller->space && elf_system_lib(base) != ELF_SYSTEM) {
    if (base == name) {
      if ((m = elf_loaded_in(caller->space, base))) return m;
    } else if (!in_syslib && (m = elf_loaded_file(caller->space, name))) {
      return m;
    }
    char own[1200], why[400] = "";
    if (base != name) strlcpy(own, name, sizeof own);
    else if (!elf_in_runpath(caller, base, own, sizeof own)) snprintf(own, sizeof own, "%s/%s", caller->dir, base);
    if (!in_syslib && !access(own, F_OK)) {
      if (flags & A_RTLD_NOLOAD) return DL_FAIL("dlopen failed: library \"%s\" wasn't loaded and RTLD_NOLOAD prevented it", name);
      if ((m = elf_load_for(caller->space, own, base == name ? caller->dir : NULL, why, sizeof why))) return m;
      return DL_FAIL("dlopen failed: %s", why);
    }
  }
  if (base == name) {
    if ((m = elf_loaded(base))) return m;
  } else if (!in_syslib) {
    if ((m = elf_loaded_file(0, name))) return m;
    if (access(name, F_OK) == 0) {
      if (flags & A_RTLD_NOLOAD) return DL_FAIL("dlopen failed: library \"%s\" wasn't loaded and RTLD_NOLOAD prevented it", name);
      char err[400] = "";
      if ((m = elf_load(name, err, sizeof err))) return m;
      return DL_FAIL("dlopen failed: %s", err);
    }
  }
  // A system library, by name or from where a device keeps them. One apksim has nothing of is not there: an app that
  // asks for libvulkan.so or libaaudio.so this way takes another path when it gets NULL (Oboe: OpenSL ES), where a
  // handle without one working function left it calling NULL.
  int system = elf_system_lib(base);
  char path[1200], err[2000] = "";
  // Beside the caller, where its DT_RUNPATH says so, or in the APK, whose own copy goes ahead of a system library, as on a device.
  int packaged = base == name && system != ELF_SYSTEM && elf_in_runpath(caller, base, path, sizeof path);
  if (!packaged) {
    snprintf(path, sizeof path, "%s/%s", elf_search_dir(), base);
    packaged = !access(path, F_OK);
  }
  if (base != name && !in_syslib && packaged && (m = elf_loaded_file(0, path))) return m;
  if (system && !packaged && (base == name || in_syslib || !strncmp(name, "/system/", 8) || !strncmp(name, "/apex/", 6))) {
    if (system != ELF_SYSTEM_UNIMPLEMENTED || in_syslib) return &system_library;
    static _Atomic int said;
    if (atomic_fetch_add(&said, 1) < 20) dprintf(bionic_log_fd(), "[apksim] dlopen(\"%s\") fails: apksim has no implementation of it\n", name);
    return DL_FAIL("dlopen failed: library \"%s\" not found", name);
  }
  if (flags & A_RTLD_NOLOAD) return DL_FAIL("dlopen failed: library \"%s\" wasn't loaded and RTLD_NOLOAD prevented it", name);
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
#if defined(__linux__) && defined(__x86_64__)
  if (bionic_is_go_asking(name, caller)) return DL_FAIL("undefined symbol: %s", name);
#endif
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
// prints shows there without the detour. A child process is not apksim: what it puts there is for the program it becomes.
static pid_t own_pid;
__attribute__((constructor)) static void find_own_pid(void) { own_pid = getpid(); }
int bionic_in_child(void) { return getpid() != own_pid; }
int bionic_keeps_output(int oldfd, int newfd) { return !bionic_in_child() && (newfd == 1 || newfd == 2) && oldfd != newfd && fcntl(oldfd, F_GETFD) >= 0; }

// ---------------------------------------------------------------- system properties
// The CPU's names, as Java's Build has them (DeviceIdentity.cpu): the ABI of the libraries this loader runs, and no 32-bit
// one; the Android version; and what Java gives (ElfLoader.device: Build.VERSION's and the named device's), which comes
// first. Over all of them, what --prop and setprop set (SysProps.java). Every other name is absent. A prop_info is an entry
// of any of these, and each starts with its name.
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

// What --prop and setprop set. A caller may keep what find gave it for as long as it runs: an entry stays once made (a
// cleared property reads "", as bionic's does), and a handle from a table above reads the newer value too.
enum { PROP_NAME_SIZE = 32, PROP_VALUE_SIZE = 92 };  // PROP_NAME_MAX and PROP_VALUE_MAX: the size of a caller's buffers
typedef struct Override {
  const char *name;
  char *value;  // under overrides_lock
  uint32_t serial;
  struct Override *next;
} Override;
static pthread_mutex_t overrides_lock = PTHREAD_MUTEX_INITIALIZER;
static Override *overrides;

static Override *override_locked(const char *name) {
  for (Override *o = overrides; o; o = o->next) {
    if (!strcmp(o->name, name)) return o;
  }
  return NULL;
}
static const Override *override_find(const char *name) {
  if (!name) return NULL;
  pthread_mutex_lock(&overrides_lock);
  const Override *o = override_locked(name);
  pthread_mutex_unlock(&overrides_lock);
  return o;
}

// A caller may cache the handle from __system_property_find. Keep it stable, and publish only
// the changing integer, not a new property table for every fold or density change.
static const Property density = {"ro.sf.lcd_density", NULL};
static _Atomic int display_dpi;

JNIEXPORT void JNICALL Java_dev_apksim_ElfLoader_nativeSetDensity(JNIEnv *env, jclass c, jint dpi) {
  (void)env, (void)c;
  atomic_store(&display_dpi, dpi);
}

static const void *table_property(const char *name) {
  if (name && !strcmp(name, density.name) && atomic_load(&display_dpi)) return &density;
  const Property *own = atomic_load(&device_properties);
  for (; name && own && own->name; own++) {
    if (!strcmp(name, own->name)) return own;
  }
  for (size_t i = 0; name && i < sizeof properties / sizeof *properties; i++) {
    if (!strcmp(name, properties[i].name)) return &properties[i];
  }
  return NULL;
}
const void *bionic_property_find(const char *name) {
  const Override *set = override_find(name);
  return set ? (const void *)set : table_property(name);
}
// The readers take the NULL a caller should not pass them: Flutter's did, with find's answer for an absent name.
int bionic_property_read(const void *pi, char *name, char *value) {
  const Property *p = pi;
  if (name) snprintf(name, PROP_NAME_SIZE, "%s", p ? p->name : "");
  const Override *set = p ? override_find(p->name) : NULL;
  if (set) {
    pthread_mutex_lock(&overrides_lock);
    const char *text = set->value;
    // Only a ro. property's is this long, and only the callback gives it whole: bionic says so in its place.
    if (strlen(text) >= PROP_VALUE_SIZE) text = "Must use __system_property_read_callback() to read";
    int length = (int)strlen(text);
    if (value) memcpy(value, text, (size_t)length + 1);
    pthread_mutex_unlock(&overrides_lock);
    return length;
  }
  if (p == &density) return snprintf(value, value ? PROPERTY_MAX + 1 : 0, "%d", atomic_load(&display_dpi));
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
  if (!p || !cb) return;
  const Override *set = override_find(p->name);
  if (set) {
    pthread_mutex_lock(&overrides_lock);
    char *value = strdup(set->value);  // the callback may read or wait for another one
    uint32_t serial = set->serial;
    pthread_mutex_unlock(&overrides_lock);
    if (value) cb(cookie, set->name, value, serial);
    free(value);
    return;
  }
  if (p == &density) {
    char value[PROPERTY_MAX + 1];
    int length = bionic_property_read(p, NULL, value);
    cb(cookie, p->name, value, (uint32_t)length << 24);
    return;
  }
  cb(cookie, p->name, p->value, (uint32_t)strlen(p->value) << 24);  // bionic keeps the length in the serial's top byte
}

static char *bytes_to_cstr(JNIEnv *env, jbyteArray arr);
JNIEXPORT void JNICALL Java_dev_apksim_ElfLoader_nativeSetProperty(JNIEnv *env, jclass c, jbyteArray jname, jbyteArray jvalue) {
  (void)c;
  char *name = bytes_to_cstr(env, jname), *value = bytes_to_cstr(env, jvalue);
  if (name && value) {
    int tabled = table_property(name) != NULL;  // one of the tables' is cleared by an empty entry over it
    pthread_mutex_lock(&overrides_lock);
    Override *o = override_locked(name);
    if (o) {
      free(o->value);
      o->value = value;
      o->serial += 2;  // odd is bionic's mark of one being written
      value = NULL;
    } else if ((*value || tabled) && (o = malloc(sizeof *o))) {
      *o = (Override){name, value, 2, overrides};
      overrides = o;
      name = value = NULL;
    }
    pthread_mutex_unlock(&overrides_lock);
  }
  free(name);
  free(value);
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
// The environment of the app: one for loaded ELF code (getenv, setenv, unsetenv, putenv, clearenv, environ) and Java's
// android.system.Os (OsEnv, over ElfLoader's natives). It starts as Java's snapshot of the host's (ElfLoader.extracted ->
// OsEnv.attachNative) and is then its own, so that the app's changes stay away from the simulator's settings and from
// host threads that call setenv (GTK's in native/linux/webview_linux.c). TZ alone goes to the host as well
// (env_time_zone_locked). The defaults are what init gives every app process, which native code reads with no fallback
// (Skia's Android font manager opens getenv("ANDROID_ROOT") + "/fonts/" + each file of fonts.xml; DevicePaths maps
// /system/fonts).
// As in bionic, `environ` is the environment, whoever made the array and its strings, and nothing is freed: native code
// may keep what getenv returned, or an `environ` it means to put back.
static pthread_mutex_t env_lock = PTHREAD_MUTEX_INITIALIZER;
static int env_initialized;
static char **env_table;    // the array made here last, with room for env_cap entries and the NULL
static char **app_environ;  // bionic's `environ`: env_table, until native code assigns an array of its own (or NULL)
static size_t env_cap;
static char *env_zone;      // the TZ the host has been given, or had

static int env_is(const char *entry, const char *name, size_t nlen) { return !strncmp(entry, name, nlen) && entry[nlen] == '='; }

static size_t env_count_locked(void) {
  size_t n = 0;
  while (app_environ && app_environ[n]) n++;
  return n;
}

// A new array of ours for `environ`, with n entries and room for `more`. The old one is left as it is.
static int env_table_locked(char *const *entries, size_t n, size_t more) {
  size_t cap = 64;
  while (cap < n + more) cap *= 2;
  char **t = malloc((cap + 1) * sizeof *t);
  if (!t) return -1;
  if (n) memcpy(t, entries, n * sizeof *t);
  t[n] = NULL;
  app_environ = env_table = t;
  env_cap = cap;
  return 0;
}

// Before a change: `environ` is an array of ours with room for `more`. One that native code assigned is copied.
static int env_ours_locked(size_t more) {
  size_t n = env_count_locked();
  return env_table && app_environ == env_table && n + more <= env_cap ? 0 : env_table_locked(app_environ, n, more);
}

static char *env_value_locked(const char *name, size_t nlen) {
  for (char **e = app_environ; e && *e; e++) {
    if (env_is(*e, name, nlen)) return *e + nlen + 1;
  }
  return NULL;
}

// The time functions are the host's and read its TZ: that one variable is the host's too, so that a library's
// setenv("TZ", "UTC", 1) counts for its localtime and mktime. bionic's localtime_r looks at TZ each time, glibc's does not.
static void env_time_zone_locked(void) {
  const char *zone = env_value_locked("TZ", 2);
  if (zone && env_zone ? !strcmp(zone, env_zone) : !zone && !env_zone) return;
  char *copy = zone ? strdup(zone) : NULL;
  if (zone && !copy) return;
  free(env_zone);
  env_zone = copy;
  if (copy) setenv("TZ", copy, 1);
  else unsetenv("TZ");
  tzset();
}

static int env_put_entry_locked(char *entry, size_t nlen) {
  if (env_ours_locked(1)) return -1;
  char **e = app_environ;
  while (*e && !env_is(*e, entry, nlen)) e++;
  if (!*e) e[1] = NULL;
  *e = entry;
  env_time_zone_locked();
  return 0;
}

static int env_put_locked(const char *name, size_t nlen, const char *value, int overwrite) {
  if (!overwrite && env_value_locked(name, nlen)) return 0;
  size_t vlen = strlen(value);
  char *entry = malloc(nlen + 1 + vlen + 1);
  if (!entry) return -1;
  memcpy(entry, name, nlen);
  entry[nlen] = '=';
  memcpy(entry + nlen + 1, value, vlen + 1);
  if (!env_put_entry_locked(entry, nlen)) return 0;
  free(entry);
  return -1;
}

static int env_remove_locked(const char *name, size_t nlen) {
  if (env_ours_locked(0)) return -1;
  char **to = app_environ;
  for (char **e = to; *e; e++) {
    if (!env_is(*e, name, nlen)) *to++ = *e;
  }
  *to = NULL;
  env_time_zone_locked();
  return 0;
}

static void env_hold(void) { pthread_mutex_lock(&env_lock); }
static void env_let_go(void) { pthread_mutex_unlock(&env_lock); }

// What the environment starts with: "NAME=VALUE" n times, each behind the last one's NUL. Java gives it again after each
// test, the same as a rule, so the strings are kept and found again.
static void env_start_locked(const char *packed, size_t size) {
  static char **kept;
  static size_t kept_n, kept_cap;
  if (!env_initialized) {
    pthread_atfork(env_hold, env_let_go, env_let_go);  // a forked child asks for the environment before its exec
    const char *zone = getenv("TZ");
    env_zone = zone ? strdup(zone) : NULL;
  }
  env_initialized = 1;
  size_t count = 0, n = 0;
  for (size_t i = 0; i < size; i++) count += packed[i] == '\0';
  char **list = malloc((count + 1) * sizeof *list);
  if (!list) return;
  for (const char *entry = packed, *end = packed + size; entry < end; entry += strlen(entry) + 1) {
    const char *eq = strchr(entry, '=');
    if (!eq || eq == entry) continue;
    char *string = NULL;
    for (size_t i = 0; i < kept_n && !string; i++) {
      if (!strcmp(kept[i], entry)) string = kept[i];
    }
    if (!string) {
      if (kept_n == kept_cap) {
        char **more = realloc(kept, (kept_cap ? kept_cap * 2 : 64) * sizeof *kept);
        if (!more) break;
        kept = more, kept_cap = kept_cap ? kept_cap * 2 : 64;
      }
      if (!(string = strdup(entry))) break;
      kept[kept_n++] = string;
    }
    list[n++] = string;
  }
  int same = env_table && app_environ == env_table && env_count_locked() == n && !memcmp(list, env_table, n * sizeof *list);
  if (!same) env_table_locked(list, n, 0);
  free(list);
  env_time_zone_locked();
}

// Without the JVM (native-stubs-check.py): the host's own. Inside apksim ElfLoader.extracted has called nativeEnvInit
// before anything can ask.
static void env_ensure_init_locked(void) {
  if (env_initialized) return;
#ifdef __APPLE__
  char ***ep = _NSGetEnviron();
  char **host = ep ? *ep : NULL;
#else
  extern char **environ;
  char **host = environ;
#endif
  size_t size = 0, at = 0;
  for (char **e = host; e && *e; e++) size += strlen(*e) + 1;
  char *packed = malloc(size ? size : 1);
  for (char **e = host; packed && e && *e && at < size; e++) {
    size_t len = strlen(*e) + 1;
    memcpy(packed + at, *e, len);
    at += len;
  }
  env_start_locked(packed ? packed : "", at);
  free(packed);
  env_put_locked("ANDROID_ROOT", 12, "/system", 1);
  env_put_locked("ANDROID_DATA", 12, "/data", 1);
  env_put_locked("ANDROID_STORAGE", 15, "/storage", 1);
}

static char *s_getenv(const char *name) {
  if (!name || !*name || strchr(name, '=')) return NULL;
  size_t nlen = strlen(name);
  pthread_mutex_lock(&env_lock);
  env_ensure_init_locked();
  char *val = env_value_locked(name, nlen);
  pthread_mutex_unlock(&env_lock);
  return val;
}

static int s_setenv(const char *name, const char *value, int overwrite) {
  if (!name || !*name || strchr(name, '=') || !value) return fail(EINVAL);
  size_t nlen = strlen(name);
  pthread_mutex_lock(&env_lock);
  env_ensure_init_locked();
  int r = env_put_locked(name, nlen, value, overwrite);
  pthread_mutex_unlock(&env_lock);
  return r ? fail(ENOMEM) : 0;
}

static int s_unsetenv(const char *name) {
  if (!name || !*name || strchr(name, '=')) return fail(EINVAL);
  size_t nlen = strlen(name);
  pthread_mutex_lock(&env_lock);
  env_ensure_init_locked();
  int r = env_remove_locked(name, nlen);
  pthread_mutex_unlock(&env_lock);
  return r ? fail(ENOMEM) : 0;
}

static int s_putenv(char *str) {
  if (!str || !*str || *str == '=') return fail(EINVAL);
  char *eq = strchr(str, '=');
  if (!eq) return s_unsetenv(str);
  size_t nlen = (size_t)(eq - str);
  pthread_mutex_lock(&env_lock);
  env_ensure_init_locked();
  int r = env_put_entry_locked(str, nlen);
  pthread_mutex_unlock(&env_lock);
  return r ? fail(ENOMEM) : 0;
}

static int s_clearenv(void) {
  pthread_mutex_lock(&env_lock);
  env_ensure_init_locked();
  for (char **e = app_environ; e && *e; e++) *e = NULL;  // in the array it is, as bionic
  env_time_zone_locked();
  pthread_mutex_unlock(&env_lock);
  return 0;
}

static char *bytes_to_cstr(JNIEnv *env, jbyteArray arr) {
  jsize n = (*env)->GetArrayLength(env, arr);
  char *buf = malloc((size_t)n + 1);
  if (!buf) return NULL;
  if (n > 0) (*env)->GetByteArrayRegion(env, arr, 0, n, (jbyte *)buf);
  buf[n] = '\0';
  return buf;
}

JNIEXPORT void JNICALL Java_dev_apksim_ElfLoader_nativeEnvInit(JNIEnv *env, jclass c, jbyteArray jpacked) {
  (void)c;
  jsize n = jpacked ? (*env)->GetArrayLength(env, jpacked) : 0;
  char *buf = n > 0 ? malloc((size_t)n) : NULL;
  if (n > 0 && !buf) return;
  if (n > 0) (*env)->GetByteArrayRegion(env, jpacked, 0, n, (jbyte *)buf);
  pthread_mutex_lock(&env_lock);
  env_start_locked(buf ? buf : "", (size_t)n);
  pthread_mutex_unlock(&env_lock);
  free(buf);
}

JNIEXPORT jbyteArray JNICALL Java_dev_apksim_ElfLoader_nativeGetenv(JNIEnv *env, jclass c, jbyteArray jname) {
  (void)c;
  char *name = bytes_to_cstr(env, jname);
  if (!name) return NULL;
  if (!*name || strchr(name, '=')) {
    free(name);
    return NULL;
  }
  size_t nlen = strlen(name);
  char *copy = NULL;
  size_t vlen = 0;
  pthread_mutex_lock(&env_lock);
  env_ensure_init_locked();
  const char *val = env_value_locked(name, nlen);
  if (val) {
    vlen = strlen(val);
    copy = malloc(vlen ? vlen : 1);
    if (copy && vlen) memcpy(copy, val, vlen);
  }
  pthread_mutex_unlock(&env_lock);
  free(name);
  if (!copy) return NULL;
  jbyteArray out = (*env)->NewByteArray(env, (jsize)vlen);
  if (out && vlen > 0) (*env)->SetByteArrayRegion(env, out, 0, (jsize)vlen, (const jbyte *)copy);
  free(copy);
  return out;
}

JNIEXPORT jint JNICALL Java_dev_apksim_ElfLoader_nativeSetenv(
    JNIEnv *env, jclass c, jbyteArray jname, jbyteArray jvalue, jboolean overwrite) {
  (void)c;
  char *name = bytes_to_cstr(env, jname);
  char *value = bytes_to_cstr(env, jvalue);
  if (!name || !value) {
    free(name);
    free(value);
    return A_ENOMEM;
  }
  if (!*name || strchr(name, '=')) {
    free(name);
    free(value);
    return A_EINVAL;
  }
  size_t nlen = strlen(name);
  pthread_mutex_lock(&env_lock);
  env_ensure_init_locked();
  int r = env_put_locked(name, nlen, value, overwrite ? 1 : 0);
  pthread_mutex_unlock(&env_lock);
  free(name);
  free(value);
  return r ? A_ENOMEM : 0;
}

JNIEXPORT jint JNICALL Java_dev_apksim_ElfLoader_nativeUnsetenv(JNIEnv *env, jclass c, jbyteArray jname) {
  (void)c;
  char *name = bytes_to_cstr(env, jname);
  if (!name) return A_ENOMEM;
  if (!*name || strchr(name, '=')) {
    free(name);
    return A_EINVAL;
  }
  size_t nlen = strlen(name);
  pthread_mutex_lock(&env_lock);
  env_ensure_init_locked();
  int r = env_remove_locked(name, nlen);
  pthread_mutex_unlock(&env_lock);
  free(name);
  return r ? A_ENOMEM : 0;
}

JNIEXPORT jbyteArray JNICALL Java_dev_apksim_ElfLoader_nativeEnviron(JNIEnv *env, jclass c) {
  (void)c;
  pthread_mutex_lock(&env_lock);
  env_ensure_init_locked();
  size_t total = 0;
  for (char **e = app_environ; e && *e; e++) total += strlen(*e) + 1;
  char *buf = total ? malloc(total) : NULL;
  size_t at = 0;
  if (buf) {
    for (char **e = app_environ; e && *e; e++) {
      size_t len = strlen(*e) + 1;
      if (len > total - at) break;  // native code changed it meanwhile
      memcpy(buf + at, *e, len);
      at += len;
    }
  }
  pthread_mutex_unlock(&env_lock);
  if (!total) return (*env)->NewByteArray(env, 0);
  if (!buf) return NULL;
  jbyteArray out = (*env)->NewByteArray(env, (jsize)at);
  if (out) (*env)->SetByteArrayRegion(env, out, 0, (jsize)at, (const jbyte *)buf);
  free(buf);
  return out;
}

// ---------------------------------------------------------------- libc's names that neither host's file has
static void *s_mempcpy(void *d, const void *s, size_t n) { return (char *)memcpy(d, s, n) + n; }
// FORTIFY's stpncpy: as in bionic, a call that would go past the size the compiler knew ends the process. The other
// checked names are in each host's file, and on macOS the sockets' in bionic_net.c.
static void fortify_fatal(const char *fn, size_t n, size_t c) {
  fprintf(stderr, "F/libc: FORTIFY: %s: prevented %zu-byte access past a %zu-byte buffer\n", fn, n, c);
  abort();
}
static char *s_stpncpy_chk2(char *d, const char *s, size_t n, size_t dst_size, size_t src_size) {
  if (n > dst_size) fortify_fatal("stpncpy", n, dst_size);
  if (n > src_size && strnlen(s, src_size) == src_size) fortify_fatal("stpncpy (read)", n, src_size);
  return stpncpy(d, s, n);
}

// ---------------------------------------------------------------- libdl's CFI check, and the heap's figures

// A library built with -fsanitize=cfi-cross-dso asks libdl here about each indirect call to a function that is not its
// own. A device looks up the library that has it: one built without CFI, as most are, says nothing against any call.
// Here that is so of every library: the check guards against an attacker, and no call an app makes depends on it.
static void s_cfi_slowpath(uint64_t type, void *function) {}
static void s_cfi_slowpath_diag(uint64_t type, void *function, void *details) {}

// Bionic's mallinfo has size_t fields (glibc's of that name int ones), and Android's allocator fills these.
typedef struct { size_t arena, ordblks, smblks, hblks, hblkhd, usmblks, fsmblks, uordblks, fordblks, keepcost; } AMallinfo;
static AMallinfo s_mallinfo(void) {
#ifdef __linux__
  struct mallinfo2 m = mallinfo2();
  size_t mapped = m.arena + m.hblkhd, used = m.uordblks + m.hblkhd;
#else
  malloc_statistics_t m = {0};
  malloc_zone_statistics(NULL, &m);  // of all zones
  size_t mapped = m.size_allocated, used = m.size_in_use;
  if (mapped < used) mapped = used;  // macOS 15's zones do not count all they mapped
#endif
  size_t unused = mapped > used ? mapped - used : 0;
  return (AMallinfo){.hblkhd = mapped, .usmblks = mapped, .fsmblks = unused, .uordblks = used, .fordblks = unused};
}

// ---------------------------------------------------------------- the log
// A line native code logs (liblog, syslog, an abort's last words) goes to stderr at once, as "L/tag: message", and is
// kept for logcat with its time and thread: dev.apksim.AdbLog takes the lines (ElfLoader.nativeTakeLog) before it reads
// or adds one of its own. Kept from the first library on, as a tool reads what the app logged before it looked (Flutter's
// looks for its engine's "The Dart VM service is listening on"); the oldest go when nobody takes them. Nothing here
// calls into the VM: a library logs from threads it does not know, and while it holds what Java code may wait for.
typedef struct LogLine {
  struct LogLine *next;
  size_t size;  // of what follows, in memory and in nativeTakeLog's answer
  struct __attribute__((packed)) { int32_t size, priority; int64_t thread, nanos; int32_t tag, message; } head;
  char text[];  // the tag, the message
} LogLine;
enum { LOG_KEPT = 256 * 1024, LOG_PAYLOAD = 4068 };  // liblog's LOGGER_ENTRY_MAX_PAYLOAD: a longer message is cut
static LogLine *log_first, **log_end = &log_first;
static size_t log_size;
static pthread_mutex_t log_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t log_came = PTHREAD_COND_INITIALIZER;

#ifdef APKSIM_STANDALONE_ART
// Each VM loads a private bridge. Publish before the first APK module's constructors run.
static int art_main_tid, art_pid;  // of the process the VM is in: a forked child names its parent's threads too
JNIEXPORT void JNICALL Java_dev_apksim_ElfLoader_nativeMainTid(JNIEnv *env, jclass owner, jint tid) {
  art_pid = getpid();
  art_main_tid = tid;
}
int art_guest_tid(int tid) { return !art_main_tid ? tid : tid == art_main_tid ? art_pid : tid == art_pid ? art_main_tid : tid; }
#endif

static int64_t log_thread(void) {
  return bionic_gettid();
}

int bionic_log(int priority, const char *tag, const char *message) {
  int saved = errno;
  if (!tag) tag = "";
  if (!message) message = "";
  FILE *out = stderr;
#if defined(__linux__) && defined(__x86_64__)
  FILE *kept = atomic_load(&bionic_log_output);
  if (kept) out = kept;
#endif
  fprintf(out, "%c/%s: %s\n", priority >= 0 && priority < 8 ? "??VDIWEF"[priority] : '?', tag, message);
  size_t t = strnlen(tag, LOG_PAYLOAD - 3), n = strnlen(message, LOG_PAYLOAD - 3 - t);
  LogLine *l = malloc(sizeof *l + t + n);
  if (l) {
    struct timespec now;
    clock_gettime(CLOCK_REALTIME, &now);
    l->next = NULL;
    l->size = sizeof l->head + t + n;
    l->head.size = (int32_t)l->size;
    l->head.priority = priority;
    l->head.thread = log_thread();
    l->head.nanos = (int64_t)now.tv_sec * 1000000000 + now.tv_nsec;
    l->head.tag = (int32_t)t;
    l->head.message = (int32_t)n;
    memcpy(l->text, tag, t);
    memcpy(l->text + t, message, n);
    pthread_mutex_lock(&log_lock);
    *log_end = l;
    log_end = &l->next;
    log_size += l->size;
    while (log_size > LOG_KEPT) {
      LogLine *old = log_first;
      log_first = old->next;
      log_size -= old->size;
      free(old);
    }
    pthread_cond_signal(&log_came);
    pthread_mutex_unlock(&log_lock);
  }
  errno = saved;
  return 1;
}

// Every line kept, each as `head` and its text in this machine's byte order, or NULL. They are no longer kept.
JNIEXPORT jbyteArray JNICALL Java_dev_apksim_ElfLoader_nativeTakeLog(JNIEnv *env, jclass c) {
  (void)c;
  pthread_mutex_lock(&log_lock);
  LogLine *l = log_first;
  size_t size = log_size;
  log_first = NULL;
  log_end = &log_first;
  log_size = 0;
  pthread_mutex_unlock(&log_lock);
  if (!l) return NULL;
  jbyteArray out = (*env)->NewByteArray(env, (jsize)size);
  jsize at = 0;
  while (l) {
    LogLine *next = l->next;
    if (out) {
      (*env)->SetByteArrayRegion(env, out, at, sizeof l->head, (const jbyte *)&l->head);
      (*env)->SetByteArrayRegion(env, out, at + (jsize)sizeof l->head, (jsize)(l->size - sizeof l->head), (const jbyte *)l->text);
    }
    at += (jsize)l->size;
    free(l);
    l = next;
  }
  return out;
}

// Returns once a line is kept: AdbLog's thread waits here, so that a `logcat` that follows the log gets it at once.
JNIEXPORT void JNICALL Java_dev_apksim_ElfLoader_nativeAwaitLog(JNIEnv *env, jclass c) {
  (void)env;
  (void)c;
  pthread_mutex_lock(&log_lock);
  while (!log_first) pthread_cond_wait(&log_came, &log_lock);
  pthread_mutex_unlock(&log_lock);
}

// ---------------------------------------------------------------- the end of a thread
// pthread_cleanup_push and pop are calls in bionic's <pthread.h> (glibc's and macOS's are code of their own, whose handlers
// their pthread_exit runs). Android cannot cancel a thread, so a handler runs when pop says so, or when its thread ends by
// pthread_exit with it still pushed.
typedef struct Cleanup {  // __pthread_cleanup_t, in the caller's frame
  struct Cleanup *previous;
  void (*routine)(void *);
  void *arg;
} Cleanup;
static __thread Cleanup *cleanups;

static void s_cleanup_push(Cleanup *c, void (*routine)(void *), void *arg) {
  *c = (Cleanup){cleanups, routine, arg};
  cleanups = c;
}
static void s_cleanup_pop(Cleanup *c, int execute) {
  cleanups = c->previous;
  if (execute) c->routine(c->arg);
}
void bionic_pthread_exit(void *value) {
  while (cleanups) {
    Cleanup *c = cleanups;
    cleanups = c->previous;
    c->routine(c->arg);
  }
#ifdef __linux__
  leave_thread(value);
#endif
  pthread_exit(value);
}

// The number of another thread, as gettid gives it there; -1 when there is none.
static int s_pthread_gettid_np(pthread_t t) {
  if (!t) return -1;
#ifdef __APPLE__
  return (int)bionic_gettid_of(t);
#else
  if (pthread_equal(t, pthread_self())) return (int)bionic_gettid();
  // The kernel's clock of a thread has its number in it: ~number << 3, and the kind of clock.
  clockid_t clock;
  return pthread_getcpuclockid(t, &clock) ? -1 : (int)bionic_tid_swap((pid_t)~(clock >> 3));
#endif
}

typedef struct { const char *name; void *fn; } Entry;
#define E(a, b) {a, (void *)b}
void *common_lookup(const char *name) {
  void *signals = signals_lookup(name);
  if (signals) return signals;
  if (!strcmp(name, "environ")) {
    pthread_mutex_lock(&env_lock);
    env_ensure_init_locked();
    pthread_mutex_unlock(&env_lock);
    return &app_environ;
  }
  static const Entry table[] = {
      E("dlopen", s_dlopen), E("dlsym", s_dlsym), E("dlvsym", s_dlvsym), E("dlclose", s_dlclose), E("dlerror", s_dlerror),
      E("android_dlopen_ext", s_dlopen_ext),
      E("__loader_dlopen", loader_dlopen), E("__loader_android_dlopen_ext", open_ext), E("__loader_dlsym", symbol),
      E("__loader_dlvsym", loader_dlvsym), E("__loader_dlclose", s_dlclose), E("__loader_dlerror", s_dlerror),
      E("__android_log_is_loggable", s_log_is_loggable), E("__android_log_is_loggable_len", s_log_is_loggable_len),
      E("__android_log_set_minimum_priority", s_log_set_minimum), E("__android_log_get_minimum_priority", s_log_get_minimum),
      E("getenv", s_getenv), E("setenv", s_setenv), E("unsetenv", s_unsetenv), E("putenv", s_putenv), E("clearenv", s_clearenv),
      E("__pthread_cleanup_push", s_cleanup_push), E("__pthread_cleanup_pop", s_cleanup_pop),
      E("pthread_exit", bionic_pthread_exit), E("pthread_gettid_np", s_pthread_gettid_np),
      E("mempcpy", s_mempcpy), E("__stpncpy_chk2", s_stpncpy_chk2),
      E("__cfi_slowpath", s_cfi_slowpath), E("__cfi_slowpath_diag", s_cfi_slowpath_diag), E("mallinfo", s_mallinfo),
  };
  for (size_t i = 0; i < sizeof table / sizeof table[0]; i++) {
    if (!strcmp(table[i].name, name)) return table[i].fn;
  }
  return NULL;
}
