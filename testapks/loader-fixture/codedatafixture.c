// Read-only data in the executable segment, as linkers without a segment for it leave it (libcodedatafixture.so,
// NativeLoaderTest.dataBetweenCodeIsLeftAlone). The words are arm64 instructions a loader may have to change in code: a
// library that writes code (Superpack, which unpacks others) has them in its tables, and needs them as they are.
#include <jni.h>
#include <stdint.h>

static const uint32_t words[] = {
    0xd53bd040,  // mrs x0, tpidr_el0
    0xd53bd053,  // mrs x19, tpidr_el0
    0xd53b0020,  // mrs x0, ctr_el0
};

__attribute__((noinline)) static uint32_t word(const volatile uint32_t *from, int i) { return from[i]; }

JNIEXPORT jint JNICALL Java_dev_apksim_composeapp_CodeDataFixture_word(JNIEnv *env, jclass c, jint i) { return (jint)word(words, i); }

// Built with a stack guard, which code reads through the thread pointer: that one is to be changed.
__attribute__((noinline)) static void fill(volatile char *to, int n) {
  for (int i = 0; i < n; i++) to[i] = (char)i;
}
JNIEXPORT jint JNICALL Java_dev_apksim_composeapp_CodeDataFixture_guarded(JNIEnv *env, jclass c, jint n) {
  volatile char room[64];
  fill(room, n);
  return room[n - 1];
}
