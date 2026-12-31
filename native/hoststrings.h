// Java text for apksim's own host code, and its text for Java, through UTF-16.
//
// HotSpot's GetStringUTFChars and NewStringUTF speak modified UTF-8, which spells a character above U+FFFF (an emoji) as
// two surrogates of three bytes each. Cocoa and the file calls read standard UTF-8 only, and once an app has loaded a
// library the table's replacements (jnistrings.h) keep HotSpot's answers for the host's callers. So host code must not
// use the two for text that is not apksim's own ASCII. What the app's libraries get is jniutf.h's, not this.
#pragma once
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>

// s in standard UTF-8, to free(), or NULL (s is NULL, or no memory). As in Java's file names, half a surrogate pair is
// a '?'. U+0000 keeps its two bytes, so that it cuts no text short.
static inline char *host_utf8(JNIEnv *env, jstring s) {
  if (!s) return NULL;
  jsize n = (*env)->GetStringLength(env, s);
  const jchar *chars = (*env)->GetStringChars(env, s, NULL);
  if (!chars) return NULL;
  char *utf = malloc((size_t)n * 3 + 1), *out = utf;
  for (jsize i = 0; utf && i < n; i++) {
    uint32_t c = chars[i];
    if ((c & 0xFC00) == 0xD800 && i + 1 < n && (chars[i + 1] & 0xFC00) == 0xDC00) {
      c = 0x10000 + ((c & 0x3FF) << 10 | (chars[++i] & 0x3FFu));
      *out++ = (char)(0xF0 | c >> 18);
      *out++ = (char)(0x80 | (c >> 12 & 0x3F));
      *out++ = (char)(0x80 | (c >> 6 & 0x3F));
    } else if ((c & 0xF800) == 0xD800) {
      *out++ = '?';
      continue;
    } else if (c >= 0x800) {
      *out++ = (char)(0xE0 | c >> 12);
      *out++ = (char)(0x80 | (c >> 6 & 0x3F));
    } else if (c >= 0x80 || !c) {
      *out++ = (char)(0xC0 | c >> 6);
    } else {
      *out++ = (char)c;
      continue;
    }
    *out++ = (char)(0x80 | (c & 0x3F));
  }
  if (utf) *out = 0;
  (*env)->ReleaseStringChars(env, s, chars);
  return utf;
}

// The UTF-16 of the UTF-8 at utf, to free(), its length in *length. A byte that fits no character is U+FFFD.
static inline jchar *host_utf16(const char *utf, size_t *length) {
  const unsigned char *p = (const unsigned char *)utf;
  size_t n = 0;
  while (p[n]) n++;
  jchar *chars = n < INT32_MAX ? (jchar *)malloc((n + 1) * sizeof *chars) : NULL, *out = chars;
  while (chars && *p) {
    uint32_t c = *p++;
    int more = c < 0x80 ? 0 : (c & 0xE0) == 0xC0 ? 1 : (c & 0xF0) == 0xE0 ? 2 : (c & 0xF8) == 0xF0 ? 3 : -1;
    c = more < 0 ? 0xFFFD : more ? c & (0x3Fu >> more) : c;
    for (int i = 0; i < more; i++) {
      if ((*p & 0xC0) != 0x80) {
        c = 0xFFFD;
        break;
      }
      c = c << 6 | (*p++ & 0x3Fu);
    }
    if (c > 0x10FFFF) c = 0xFFFD;
    if (c >= 0x10000) {
      *out++ = (jchar)(0xD800 | ((c - 0x10000) >> 10));
      c = 0xDC00 | (c & 0x3FF);
    }
    *out++ = (jchar)c;
  }
  *length = chars ? (size_t)(out - chars) : 0;
  return chars;
}

// NewStringUTF for standard UTF-8. NULL for NULL, and with no memory.
static inline jstring host_string(JNIEnv *env, const char *utf) {
  size_t n = 0;
  jchar *chars = utf ? host_utf16(utf, &n) : NULL;
  jstring s = chars ? (*env)->NewString(env, chars, (jsize)n) : NULL;
  free(chars);
  return s;
}

// ThrowNew for a message in standard UTF-8 (a path's, say): HotSpot reads it in its modified form.
static inline void host_throw(JNIEnv *env, jclass type, const char *utf) {
  size_t n = 0;
  jchar *chars = host_utf16(utf, &n);
  char *message = chars ? (char *)malloc(n * 3 + 1) : NULL, *out = message;
  for (size_t i = 0; message && i < n; i++) {
    jchar c = chars[i];
    if (c && c < 0x80) {
      *out++ = (char)c;
    } else if (c < 0x800) {
      *out++ = (char)(0xC0 | c >> 6);
      *out++ = (char)(0x80 | (c & 0x3F));
    } else {
      *out++ = (char)(0xE0 | c >> 12);
      *out++ = (char)(0x80 | (c >> 6 & 0x3F));
      *out++ = (char)(0x80 | (c & 0x3F));
    }
  }
  if (message) *out = 0;
  (*env)->ThrowNew(env, type, message ? message : utf);
  free(message);
  free(chars);
}

#ifdef __OBJC__
#import <Foundation/Foundation.h>

// s as an NSString, or nil for NULL. Half a surrogate pair is U+FFFD: Cocoa has no bytes for one.
static inline NSString *host_nsstring(JNIEnv *env, jstring s) {
  char *utf = host_utf8(env, s);
  if (!utf) return nil;
  NSString *r = [NSString stringWithUTF8String:utf];
  if (!r) {  // a U+0000, whose two bytes Cocoa does not take
    size_t n = 0;
    jchar *chars = host_utf16(utf, &n);
    r = chars ? [NSString stringWithCharacters:chars length:n] : @"";
    free(chars);
  }
  free(utf);
  return r;
}

// NULL for nil.
static inline jstring host_jstring(JNIEnv *env, NSString *s) {
  if (!s) return NULL;
  NSUInteger n = s.length;
  jchar *chars = (jchar *)malloc((n ? n : 1) * sizeof *chars);
  if (!chars) return NULL;
  [s getCharacters:chars range:NSMakeRange(0, n)];
  jstring r = (*env)->NewString(env, chars, (jsize)n);
  free(chars);
  return r;
}
#endif
