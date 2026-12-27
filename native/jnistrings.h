// JNI's UTF-8 as ART has it. HotSpot's string functions speak the specification's modified UTF-8, in which a character
// outside the BMP (an emoji) is a surrogate pair of 3 bytes each: nothing that reads UTF-8 takes those, and HotSpot reads
// no 4-byte sequence back. ART writes the 4 bytes of plain UTF-8 and reads both (libdexfile/dex/utf-inl.h), and apps'
// native code counts on it. The rest is the same in both: a NUL is C0 80, and half a pair keeps its 3 bytes. Both JNI
// bridges (jnibridge.c, linux/jnibridge_linux.c) include this file. The JDK's own libraries share the table and hand
// such strings back to the JVM (a class name, in Class.forName), which wants its own form: they get HotSpot's.
#pragma once
#include <dlfcn.h>
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

static struct {
  const struct JNINativeInterface_ *jvm;  // the JVM's own table
  char jdk[1024];                         // the folder of the JDK's libraries, with its slash
} jni_strings;

// Whether [caller] is code of the JDK's. Asked only of a string with a surrogate pair, which is rare.
static int jni_strings_jdk(const void *caller) {
  Dl_info i;
  return jni_strings.jdk[0] && dladdr(caller, &i) && i.dli_fname && !strncmp(i.dli_fname, jni_strings.jdk, strlen(jni_strings.jdk));
}

// The next surrogate pair HotSpot wrote as ED A0..AF xx ED B0..BF xx, or NULL.
static char *jni_strings_pair(const char *s) {
  for (const unsigned char *p = (const unsigned char *)s; (p = (const unsigned char *)strchr((const char *)p, 0xed)); p++) {
    if ((p[1] & 0xf0) == 0xa0 && p[2] && p[3] == 0xed && (p[4] & 0xf0) == 0xb0) return (char *)p;
  }
  return NULL;
}

// In place, so the pointer stays the one HotSpot's ReleaseStringUTFChars frees.
static const char *JNICALL s_get_string_utf_chars(JNIEnv *env, jstring s, jboolean *copy) {
  char *u = (char *)jni_strings.jvm->GetStringUTFChars(env, s, copy), *from = u ? jni_strings_pair(u) : NULL, *to = from;
  if (!from || jni_strings_jdk(__builtin_return_address(0))) return u;
  while (from) {
    const unsigned char *p = (const unsigned char *)from;
    uint32_t c = 0x10000 + (((p[1] & 0x0fu) << 16) | ((p[2] & 0x3fu) << 10) | ((p[4] & 0x0fu) << 6) | (p[5] & 0x3fu));
    *to++ = (char)(0xf0 | c >> 18);
    *to++ = (char)(0x80 | (c >> 12 & 0x3f));
    *to++ = (char)(0x80 | (c >> 6 & 0x3f));
    *to++ = (char)(0x80 | (c & 0x3f));
    from += 6;
    char *next = jni_strings_pair(from);
    size_t between = next ? (size_t)(next - from) : strlen(from) + 1;  // the last stretch with its NUL
    memmove(to, from, between);
    to += between;
    from = next;
  }
  return u;
}

// HotSpot's count, less 2 for each pair. A stack's worth of the string at a time, so nothing is allocated.
static jsize JNICALL s_get_string_utf_length(JNIEnv *env, jstring s) {
  jsize n = jni_strings.jvm->GetStringUTFLength(env, s), length = jni_strings.jvm->GetStringLength(env, s);
  if (n == length) return n;  // ASCII
  jchar chars[256], last = 0;
  jsize pairs = 0;
  for (jsize done = 0, k; done < length; done += k) {
    k = length - done < 256 ? length - done : 256;
    jni_strings.jvm->GetStringRegion(env, s, done, k, chars);
    for (jsize i = 0; i < k; last = chars[i++]) pairs += (last & 0xfc00) == 0xd800 && (chars[i] & 0xfc00) == 0xdc00;
  }
  return pairs && !jni_strings_jdk(__builtin_return_address(0)) ? n - 2 * pairs : n;
}

// Never HotSpot's and then made shorter: buf may be of the size s_get_string_utf_length says. A stack's worth of the
// string at a time, so nothing is allocated that could fail.
static void JNICALL s_get_string_utf_region(JNIEnv *env, jstring s, jsize start, jsize length, char *buf) {
  const void *caller = __builtin_return_address(0);
  // A range outside the string is HotSpot's to throw for.
  if (start < 0 || length < 0 || length > jni_strings.jvm->GetStringLength(env, s) - start) {
    jni_strings.jvm->GetStringUTFRegion(env, s, start, length, buf);
    return;
  }
  jchar chars[256];
  char *to = buf;
  int asked = 0;  // whether the caller is the JDK's: at the first pair
  for (jsize done = 0, n; done < length; done += n) {
    n = length - done < 256 ? length - done : 256;
    jni_strings.jvm->GetStringRegion(env, s, start + done, n, chars);
    if (done + n < length && (chars[n - 1] & 0xfc00) == 0xd800) n--;  // a pair stays in one piece
    for (jsize i = 0; i < n; i++) {
      uint32_t c = chars[i];
      if ((c & 0xfc00) == 0xd800 && i + 1 < n && (chars[i + 1] & 0xfc00) == 0xdc00) {
        if (!asked++ && jni_strings_jdk(caller)) {
          jni_strings.jvm->GetStringUTFRegion(env, s, start, length, buf);
          return;
        }
        c = 0x10000 + ((c & 0x3ff) << 10 | (chars[++i] & 0x3ffu));
        *to++ = (char)(0xf0 | c >> 18);
        *to++ = (char)(0x80 | (c >> 12 & 0x3f));
        *to++ = (char)(0x80 | (c >> 6 & 0x3f));
      } else if (c >= 0x800) {
        *to++ = (char)(0xe0 | c >> 12);
        *to++ = (char)(0x80 | (c >> 6 & 0x3f));
      } else if (c >= 0x80 || !c) {
        *to++ = (char)(0xc0 | c >> 6);
      } else {
        *to++ = (char)c;
        continue;
      }
      *to++ = (char)(0x80 | (c & 0x3f));
    }
  }
  *to = 0;
}

// The bytes as ART reads them where one starts a 4-byte sequence, which no text of HotSpot's form has.
static jstring JNICALL s_new_string_utf(JNIEnv *env, const char *utf) {
  const unsigned char *p = (const unsigned char *)utf;
  while (p && *p && *p < 0xf0) p++;
  if (!p || !*p) return jni_strings.jvm->NewStringUTF(env, utf);
  jchar *chars = malloc(strlen(utf) * sizeof *chars);
  if (!chars) return jni_strings.jvm->NewStringUTF(env, utf);
  jsize n = 0;
  for (p = (const unsigned char *)utf; *p;) {
    uint32_t c = *p++;
    int more = c < 0x80 ? 0 : !(c & 0x20) ? 1 : !(c & 0x10) ? 2 : 3;
    c &= more == 0 ? 0x7f : more == 1 ? 0x1f : 0x0f;
    int left = more;
    for (; left && *p; left--) c = c << 6 | (*p++ & 0x3f);
    if (left) {
      chars[n++] = '?';  // cut short
    } else if (more == 3) {
      chars[n++] = (jchar)((c >> 10) + 0xd7c0);
      chars[n++] = (jchar)((c & 0x3ff) + 0xdc00);
    } else {
      chars[n++] = (jchar)c;
    }
  }
  jstring s = jni_strings.jvm->NewString(env, chars, n);
  free(chars);
  return s;
}

// The 3 bytes of half a surrogate pair.
static char *jni_strings_half(char *to, uint32_t c) {
  *to++ = (char)0xed;
  *to++ = (char)(0x80 | (c >> 6 & 0x3f));
  *to++ = (char)(0x80 | (c & 0x3f));
  return to;
}

// HotSpot's ThrowNew reads its own form only, and a message may be what GetStringUTFChars gave: each 4-byte sequence goes
// to it as the pair. None of the JDK's own strings has one.
static jint JNICALL s_throw_new(JNIEnv *env, jclass clazz, const char *message) {
  const unsigned char *p = (const unsigned char *)message;
  while (p && *p && *p < 0xf0) p++;
  if (!p || !*p) return jni_strings.jvm->ThrowNew(env, clazz, message);
  char *own = malloc(strlen(message) * 2 + 1), *to = own;  // 4 bytes become 6
  if (!own) return jni_strings.jvm->ThrowNew(env, clazz, message);
  for (p = (const unsigned char *)message; *p;) {
    if (*p >= 0xf0 && (p[1] & 0xc0) == 0x80 && (p[2] & 0xc0) == 0x80 && (p[3] & 0xc0) == 0x80) {
      uint32_t c = ((p[0] & 0x07u) << 18 | (p[1] & 0x3fu) << 12 | (p[2] & 0x3fu) << 6 | (p[3] & 0x3fu)) - 0x10000;
      to = jni_strings_half(jni_strings_half(to, 0xd800 + (c >> 10)), 0xdc00 + (c & 0x3ff));
      p += 4;
    } else {
      *to++ = (char)*p++;
    }
  }
  *to = 0;
  jint thrown = jni_strings.jvm->ThrowNew(env, clazz, own);
  free(own);
  return thrown;
}

// Puts them into table, a copy of jvm, HotSpot's, which stays as it is.
static void jni_strings_install(const struct JNINativeInterface_ *jvm, struct JNINativeInterface_ *table) {
  jni_strings.jvm = jvm;
  Dl_info i;  // JDK/lib/server/libjvm: the others are in JDK/lib
  if (dladdr((const void *)jvm->GetVersion, &i) && i.dli_fname && strlen(i.dli_fname) < sizeof jni_strings.jdk) {
    strcpy(jni_strings.jdk, i.dli_fname);
    char *slash = strrchr(jni_strings.jdk, '/');
    if (slash) *slash = 0, slash = strrchr(jni_strings.jdk, '/');
    jni_strings.jdk[slash ? slash + 1 - jni_strings.jdk : 0] = 0;
  }
  table->GetStringUTFChars = s_get_string_utf_chars;
  table->GetStringUTFLength = s_get_string_utf_length;
  table->GetStringUTFRegion = s_get_string_utf_region;
  table->NewStringUTF = s_new_string_utf;
  table->ThrowNew = s_throw_new;
}
