// The device's ICU for an app's native code, on a Mac: libicuuc.so and libicui18n.so, which Android lets every app open
// (AOSP's public.libraries.android.txt), though the NDK has neither. Their C functions have ICU's major version in
// their names (u_strToUTF8_78), and an app takes that number from android.icu.util.VersionInfo or tries several. macOS
// has the same C functions, without the number, in libicucore. A name with another number, or none, is undefined, as on
// a device. ICU's C++ classes are not there: Apple does not export them.
#include <dlfcn.h>
#include <jni.h>
#include <pthread.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

// The framework's ICU (VersionInfo.ICU_VERSION); NativeLoaderTest.theDevicesIcuIsThere compares the two.
#define ICU_SUFFIX "_78"

// ---------------------------------------------------------------- arguments
// Apple's callee expects an argument narrower than an int extended to one, where Android leaves the rest of its register
// alone, and finds what goes on the stack packed, where Android gives each eight bytes (gles_enter does it for GL).
// The letters are the arguments': b an unsigned byte, c a signed one (UBool, int8_t), h a UChar, '.' anything else. These
// are all the functions of ICU 78's C headers with one; none of them takes or returns a floating-point number.
typedef uint64_t (*Fn8)(uint64_t, uint64_t, uint64_t, uint64_t, uint64_t, uint64_t, uint64_t, uint64_t);
static inline uint64_t wide(const char *kinds, size_t i, uint64_t v) {
  char k = i < __builtin_strlen(kinds) ? kinds[i] : '.';
  return k == 'b' ? (uint8_t)v : k == 'c' ? (uint32_t)(int8_t)v : k == 'h' ? (uint16_t)v : v;
}

#define NARROW(X) \
  X(u_digit, ".c") X(u_forDigit, ".c") X(u_memchr, ".h") X(u_memrchr, ".h") X(u_memset, ".h") \
  X(u_strCompare, "....c") X(u_strCompareIter, "..c") X(u_strchr, ".h") X(u_strrchr, ".h") \
  X(ubidi_orderParagraphsLTR, ".c") X(ubidi_setInverse, ".c") X(ubidi_setPara, "...b") \
  X(ubidi_writeReordered, "...h") X(ubidi_writeReverse, "....h") X(ucal_getKeywordValuesForLocale, "..c") \
  X(ucnv_fromUnicode, "......c") X(ucnv_getAlias, ".h") X(ucnv_getStandard, "h") X(ucnv_setFallback, ".c") \
  X(ucnv_setSubstChars, "..c") X(ucnv_toUnicode, "......c") X(ucol_getContractionsAndExpansions, "...c") \
  X(ucol_getKeywordValuesForLocale, "..c") X(ucol_openFromShortString, ".c") X(ucol_prepareShortStringOpen, ".c") \
  X(ucptrie_internalSmallU8Index, "..bb") X(ucsdet_enableInputFilter, ".c") X(ucsdet_setDetectableCharset, "..c") \
  X(ucurr_getKeywordValuesForLocale, "..c") X(udat_applyPattern, ".c") X(udat_getNumberFormatForField, ".h") \
  X(udat_setBooleanAttribute, "..c") X(udat_setLenient, ".c") X(udat_toPattern, ".c") X(udatpg_addPattern, "...c") \
  X(uloc_toLanguageTag, "...c") X(ulocbld_setExtension, ".c") X(ulocdata_setNoSubstitute, ".c") \
  X(unorm_next, ".....c") X(unorm_previous, ".....c") X(unum_applyPattern, ".c") X(unum_toPattern, ".c") \
  X(uregex_useAnchoringBounds, ".c") X(uregex_useTransparentBounds, ".c") X(ures_getUTF8String, "...c") \
  X(ures_getUTF8StringByIndex, "....c") X(ures_getUTF8StringByKey, "....c") X(uset_toPattern, "...c") \
  X(utext_clone, "..cc") X(utext_copy, "....c") X(utf8_nextCharSafeBody, "....c") X(utf8_prevCharSafeBody, "....c") \
  X(utrans_getSourceSet, ".c") X(utrans_toRules, ".c")

#define WRAPPER(name, kinds) \
  static void *host_##name; \
  static uint64_t i_##name(uint64_t a, uint64_t b, uint64_t c, uint64_t d, uint64_t e, uint64_t f, uint64_t g, uint64_t h) { \
    return ((Fn8)host_##name)(wide(kinds, 0, a), wide(kinds, 1, b), wide(kinds, 2, c), wide(kinds, 3, d), wide(kinds, 4, e), \
                              wide(kinds, 5, f), wide(kinds, 6, g), wide(kinds, 7, h)); \
  }
NARROW(WRAPPER)

// Those with narrow arguments on the stack. A 64-bit parameter is where Android puts any.
static void *host_ucnv_convertEx, *host_ubiditransform_transform;
static void i_ucnv_convertEx(void *to, void *from, char **target, const char *target_end, const char **source, const char *source_end,
                             uint16_t *pivot, uint16_t **pivot_source, uint16_t **pivot_target, const uint16_t *pivot_end,
                             uint64_t reset, uint64_t flush, int *status) {
  ((void (*)(void *, void *, char **, const char *, const char **, const char *, uint16_t *, uint16_t **, uint16_t **,
             const uint16_t *, int8_t, int8_t, int *))host_ucnv_convertEx)(
      to, from, target, target_end, source, source_end, pivot, pivot_source, pivot_target, pivot_end, (int8_t)reset, (int8_t)flush, status);
}
static uint32_t i_ubiditransform_transform(void *transform, const uint16_t *src, int32_t length, uint16_t *dest, int32_t size,
                                           uint64_t in_level, int32_t in_order, uint64_t out_level, uint64_t out_order,
                                           uint64_t mirroring, uint64_t shaping, int *status) {
  return ((uint32_t (*)(void *, const uint16_t *, int32_t, uint16_t *, int32_t, uint8_t, int32_t, uint8_t, int32_t, int32_t, uint32_t,
                        int *))host_ubiditransform_transform)(
      transform, src, length, dest, size, (uint8_t)in_level, in_order, (uint8_t)out_level, (int32_t)out_order, (int32_t)mirroring,
      (uint32_t)shaping, status);
}

// It would empty what macOS's own frameworks have open in the same library.
static void i_u_cleanup(void) {}

static const struct { const char *name; void *fn, **host; } wrapped[] = {
#define ENTRY(name, kinds) {#name, (void *)i_##name, &host_##name},
    NARROW(ENTRY)
    {"ucnv_convertEx", (void *)i_ucnv_convertEx, &host_ucnv_convertEx},
    {"ubiditransform_transform", (void *)i_ubiditransform_transform, &host_ubiditransform_transform},
    {"u_cleanup", (void *)i_u_cleanup, NULL},
};

// Variable arguments, a va_list or a callback that takes one: laid out differently on the two systems, and only the
// message's text says of what types they are. Undefined, which an app can handle, rather than wrong.
static const char *const variadic[] = {
    "u_formatMessage", "u_formatMessageWithError", "u_parseMessage", "u_parseMessageWithError", "u_vformatMessage",
    "u_vformatMessageWithError", "u_vparseMessage", "u_vparseMessageWithError", "umsg_format", "umsg_parse", "umsg_vformat",
    "umsg_vparse", "utrace_format", "utrace_vformat", "utrace_setFunctions",
    "u_printf", "u_printf_u", "u_fprintf", "u_fprintf_u", "u_sprintf", "u_sprintf_u", "u_snprintf", "u_snprintf_u",
    "u_sscanf", "u_sscanf_u", "u_fscanf", "u_fscanf_u", "u_vfprintf", "u_vfprintf_u", "u_vfscanf", "u_vfscanf_u",
    "u_vsnprintf", "u_vsnprintf_u", "u_vsprintf", "u_vsprintf_u", "u_vsscanf", "u_vsscanf_u",
};

// ---------------------------------------------------------------- defaults
// The locale and the time zone a call without one of its own takes. Android's framework keeps ICU's at Java's; macOS's
// library starts at en_US_POSIX, which orders text by its bytes, and at the Mac's zone. ElfLoader gives Java's at each
// load of a library, so a change of language is seen at the next one.
static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static void *icu;
static char *locale_tag;
static uint16_t *zone_id;

static void apply_defaults(void) {
  int status = 0;
  int32_t (*from_tag)(const char *, char *, int32_t, int32_t *, int *) = dlsym(icu, "uloc_forLanguageTag");
  void (*set_locale)(const char *, int *) = dlsym(icu, "uloc_setDefault");
  char id[160];  // ULOC_FULLNAME_CAPACITY is 157
  if (locale_tag && from_tag && set_locale) {
    int32_t n = from_tag(locale_tag, id, sizeof id, NULL, &status);
    if (status <= 0 && n > 0 && n < (int32_t)sizeof id) set_locale(id, &status);
  }
  void (*set_zone)(const uint16_t *, int *) = dlsym(icu, "ucal_setDefaultTimeZone");
  status = 0;
  if (zone_id && set_zone) set_zone(zone_id, &status);
}

JNIEXPORT void JNICALL Java_dev_apksim_ElfLoader_nativeSetIcuDefaults(JNIEnv *env, jclass c, jstring tag, jstring zone) {
  const char *t = (*env)->GetStringUTFChars(env, tag, NULL);
  jsize n = (*env)->GetStringLength(env, zone);
  uint16_t *z = calloc((size_t)n + 1, sizeof *z);
  if (z) (*env)->GetStringRegion(env, zone, 0, n, z);
  pthread_mutex_lock(&lock);
  free(locale_tag);
  free(zone_id);
  locale_tag = t ? strdup(t) : NULL;
  zone_id = z;
  if (icu) apply_defaults();
  pthread_mutex_unlock(&lock);
  if (t) (*env)->ReleaseStringUTFChars(env, tag, t);
}

void *icu_lookup(const char *name) {
  size_t n = strlen(name), suffix = sizeof ICU_SUFFIX - 1;
  char plain[96];
  if (name[0] != 'u' || n <= suffix || n - suffix >= sizeof plain || strcmp(name + n - suffix, ICU_SUFFIX)) return NULL;
  memcpy(plain, name, n - suffix);
  plain[n - suffix] = 0;
  for (size_t i = 0; i < sizeof variadic / sizeof variadic[0]; i++) {
    if (!strcmp(plain, variadic[i])) return NULL;
  }
  pthread_mutex_lock(&lock);
  if (!icu && (icu = dlopen("/usr/lib/libicucore.dylib", RTLD_LAZY | RTLD_LOCAL))) apply_defaults();
  void *fn = icu ? dlsym(icu, plain) : NULL;
  for (size_t i = 0; fn && i < sizeof wrapped / sizeof wrapped[0]; i++) {
    if (strcmp(plain, wrapped[i].name)) continue;
    if (wrapped[i].host) *wrapped[i].host = fn;
    fn = wrapped[i].fn;
    break;
  }
  pthread_mutex_unlock(&lock);
  return fn;
}
