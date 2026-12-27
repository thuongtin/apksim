// The device's ICU, as an app that carries none of its own finds it: libicuuc.so and libicui18n.so by dlopen, and the
// functions by names with the version in them. Built into libicufixture.so.
#include <dirent.h>
#include <dlfcn.h>
#include <jni.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>

// An argument narrower than an int leaves the rest of its register undefined on arm64: here it is not zero.
#ifdef __aarch64__
#define REST 0x5a5a5a5a5a5a0000ull
#define REST8 0x5a5a5a5a5a5a5a00ull
#else
#define REST 0ull
#define REST8 0ull
#endif

static char wrong[2048];
__attribute__((format(printf, 1, 2))) static void fail(const char *format, ...) {
  size_t used = strlen(wrong);
  va_list args;
  va_start(args, format);
  vsnprintf(wrong + used, sizeof wrong - used, format, args);
  va_end(args);
}

static void *symbol(void *library, const char *name, int version) {
  char full[96];
  snprintf(full, sizeof full, "%s_%d", name, version);
  void *p = dlsym(library, full);
  if (!p) fail("no %s; ", full);
  return p;
}
#define CALL(library, name, result, ...) ((result (*)(__VA_ARGS__))symbol(library, name, version))

// Empty when all is as it should be. defaults: the locale and the time zone ICU takes when a call names none.
JNIEXPORT jstring JNICALL Java_dev_apksim_composeapp_IcuFixture_check(JNIEnv *env, jclass c, jint version, jobjectArray defaults) {
  wrong[0] = 0;
  void *uc = dlopen("libicuuc.so", RTLD_NOW), *i18n = dlopen("libicui18n.so", RTLD_NOW);
  if (!uc || !i18n) return (*env)->NewStringUTF(env, "dlopen failed");
  char other[32];
  snprintf(other, sizeof other, "u_foldCase_%d", version - 1);
  if (dlsym(uc, "u_foldCase")) fail("u_foldCase without a version; ");
  if (dlsym(uc, other)) fail("%s; ", other);
  // Variable arguments or a va_list: macOS has them, laid out otherwise.
  static const char *const variadic[] = {"u_formatMessage", "umsg_vformat", "u_printf", "u_sprintf_u", "u_vsnprintf", "u_sscanf"};
  for (size_t i = 0; i < sizeof variadic / sizeof variadic[0]; i++) {
    char full[96];
    snprintf(full, sizeof full, "%s_%d", variadic[i], version);
    if (dlsym(uc, full) || dlsym(i18n, full)) fail("%s; ", full);
  }

  int32_t (*fold)(int32_t, uint32_t) = CALL(uc, "u_foldCase", int32_t, int32_t, uint32_t);
  int32_t (*digit)(int32_t, uint64_t) = CALL(uc, "u_digit", int32_t, int32_t, uint64_t);
  uint16_t *(*find)(const uint16_t *, uint64_t, int32_t) = CALL(uc, "u_memchr", uint16_t *, const uint16_t *, uint64_t, int32_t);
  int32_t (*compare)(const uint16_t *, int32_t, const uint16_t *, int32_t, uint64_t) =
      CALL(uc, "u_strCompare", int32_t, const uint16_t *, int32_t, const uint16_t *, int32_t, uint64_t);
  void *(*open_converter)(const char *, int *) = CALL(uc, "ucnv_open", void *, const char *, int *);
  void (*close_converter)(void *) = CALL(uc, "ucnv_close", void, void *);
  void (*convert)(void *, void *, char **, const char *, const char **, const char *, uint16_t *, uint16_t **, uint16_t **,
                  const uint16_t *, uint64_t, uint64_t, int *) =
      CALL(uc, "ucnv_convertEx", void, void *, void *, char **, const char *, const char **, const char *, uint16_t *, uint16_t **,
           uint16_t **, const uint16_t *, uint64_t, uint64_t, int *);
  uint32_t (*transform)(void *, const uint16_t *, int32_t, uint16_t *, int32_t, uint64_t, int32_t, uint64_t, uint64_t, uint64_t,
                        uint64_t, int *) =
      CALL(uc, "ubiditransform_transform", uint32_t, void *, const uint16_t *, int32_t, uint16_t *, int32_t, uint64_t, int32_t,
           uint64_t, uint64_t, uint64_t, uint64_t, int *);
  void *(*open_collator)(const char *, int *) = CALL(i18n, "ucol_open", void *, const char *, int *);
  int (*collate)(const void *, const uint16_t *, int32_t, const uint16_t *, int32_t) =
      CALL(i18n, "ucol_strcoll", int, const void *, const uint16_t *, int32_t, const uint16_t *, int32_t);
  void (*close_collator)(void *) = CALL(i18n, "ucol_close", void, void *);
  const char *(*locale)(void) = CALL(uc, "uloc_getDefault", const char *, void);
  int32_t (*zone)(uint16_t *, int32_t, int *) = CALL(i18n, "ucal_getDefaultTimeZone", int32_t, uint16_t *, int32_t, int *);
  if (wrong[0]) return (*env)->NewStringUTF(env, wrong);

  if (fold(0xc4, 0) != 0xe4) fail("u_foldCase: %x; ", (unsigned)fold(0xc4, 0));
  if (digit('z', REST8 | 36) != 35) fail("u_digit: %d; ", digit('z', REST8 | 36));
  static const uint16_t text[] = {'a', 0xe9, 'b'};
  if (find(text, REST | 0xe9, 3) != text + 1) fail("u_memchr; ");
  // By code units U+FF61 comes after the surrogates of U+10002, by code points before.
  static const uint16_t bmp[] = {0xff61}, supplementary[] = {0xd800, 0xdc02};
  if (compare(bmp, 1, supplementary, 2, REST8) <= 0) fail("u_strCompare by units; ");
  if (compare(bmp, 1, supplementary, 2, REST8 | 1) >= 0) fail("u_strCompare by points; ");

  int status = 0;
  void *utf8 = open_converter("UTF-8", &status), *latin1 = open_converter("ISO-8859-1", &status);
  char out[8] = "", *target = out;
  const char *in = "\xc3\xa9t", *source = in;
  uint16_t pivot[16], *pivot_source = pivot, *pivot_target = pivot;
  convert(latin1, utf8, &target, out + sizeof out, &source, in + 3, pivot, &pivot_source, &pivot_target, pivot + 16, REST8 | 1,
          REST8 | 1, &status);
  if (status > 0 || target != out + 2 || memcmp(out, "\xe9t", 2)) fail("ucnv_convertEx: status %d, %d bytes; ", status, (int)(target - out));
  close_converter(utf8);
  close_converter(latin1);

  // Two Hebrew letters in a left-to-right line, from the order they are read in to the one they are drawn in.
  static const uint16_t hebrew[] = {0x5d0, 0x5d1};
  uint16_t drawn[4] = {0};
  status = 0;
  transform(NULL, hebrew, 2, drawn, 4, REST8, 0 /* UBIDI_LOGICAL */, REST8, 1 /* UBIDI_VISUAL */, 0, 0, &status);
  if (status > 0 || drawn[0] != 0x5d1 || drawn[1] != 0x5d0) fail("ubiditransform_transform: status %d, %x %x; ", status, drawn[0], drawn[1]);

  // A language's order, where the C locale's has every capital first.
  status = 0;
  void *collator = open_collator(NULL, &status);
  static const uint16_t small[] = {'a'}, capital[] = {'B'};
  if (status > 0 || collate(collator, small, 1, capital, 1) != -1) fail("ucol_strcoll: status %d; ", status);
  close_collator(collator);

  uint16_t id[64];
  status = 0;
  int32_t length = zone(id, 64, &status);
  (*env)->SetObjectArrayElement(env, defaults, 0, (*env)->NewStringUTF(env, locale()));
  if (status <= 0) (*env)->SetObjectArrayElement(env, defaults, 1, (*env)->NewString(env, id, length));
  return (*env)->NewStringUTF(env, wrong);
}

// The version ICU's data file in [folder] is named by, as WCDB's SQLite finds it: -1 without the folder, 0 without the file.
JNIEXPORT jint JNICALL Java_dev_apksim_composeapp_IcuFixture_dataVersion(JNIEnv *env, jclass c, jstring folder) {
  const char *path = (*env)->GetStringUTFChars(env, folder, NULL);
  DIR *d = opendir(path);
  (*env)->ReleaseStringUTFChars(env, folder, path);
  if (!d) return -1;
  int version = 0;
  for (struct dirent *e; !version && (e = readdir(d));) {
    if (e->d_type == DT_REG && strlen(e->d_name) == 12) sscanf(e->d_name, "icudt%2dl.dat", &version);
  }
  closedir(d);
  return version;
}
