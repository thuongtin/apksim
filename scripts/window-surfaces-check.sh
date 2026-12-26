#!/bin/bash
# The window's surfaces (nativePresent in native/simwindow.m), without a window: no frame is drawn into a surface the
# screen still reads or the layer still shows, frames presented while the main thread is busy are one commit of the
# newest. Mac only.
set -euo pipefail
cd "$(dirname "$0")/.."
ROOT=$PWD
source scripts/jdk.sh
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
cat >"$tmp/probe.m" <<'PROBE'
#import "simwindow.m"

enum { W = 64, H = 48 };
static uint32_t frame[W * H];
static int size = W * H * 4, failed;
static void *address(JNIEnv *e, jobject b) { return frame; }
static jlong capacity(JNIEnv *e, jobject b) { return size; }
static struct JNINativeInterface_ table = {.GetDirectBufferAddress = address, .GetDirectBufferCapacity = capacity};
static JNIEnv env = &table;

static void check(BOOL ok, const char *what) {
  printf("%s %s\n", ok ? "ok  " : "FAIL", what);
  failed += !ok;
}
static void present(uint32_t value) {
  for (int i = 0; i < W * H; i++) frame[i] = value;
  Java_dev_apksim_SimWindow_nativePresent(&env, NULL, NULL, W, H);
}
static uint32_t first(IOSurfaceRef s) { return s ? *(uint32_t *)IOSurfaceGetBaseAddress(s) : 0; }
static IOSurfaceRef shown(void) { return (__bridge IOSurfaceRef)frameLayer.contents; }
static void turn(void) {
  while (CFRunLoopRunInMode(kCFRunLoopDefaultMode, 0, true) == kCFRunLoopRunHandledSource) {}
}

int main(void) {
  @autoreleasepool {
    devW = W;
    devH = H;
    deviceScale = 1;
    frameLayer = [CALayer layer];
    for (int i = 0; i < 3; i++) {
      surfaces[i] = IOSurfaceCreate((__bridge CFDictionaryRef) @{
        (id)kIOSurfaceWidth : @(W), (id)kIOSurfaceHeight : @(H), (id)kIOSurfaceBytesPerElement : @4,
        (id)kIOSurfacePixelFormat : @((uint32_t)'BGRA')});
    }
    present(1);
    turn();
    check(first(shown()) == 1, "a frame reaches the layer");

    // The window server reads frame 1 for longer than it takes to draw the next ones.
    IOSurfaceRef read = shown();
    IOSurfaceIncrementUseCount(read);
    BOOL whole = YES, newest = YES;
    for (uint32_t v = 2; v <= 20; v++) {
      present(v);
      turn();
      whole &= first(read) == 1;
      newest &= first(shown()) == v;
    }
    check(whole, "no frame is drawn into a surface in use");
    check(newest, "each frame is shown meanwhile");
    IOSurfaceDecrementUseCount(read);

    // The main thread is busy for 20 frames.
    IOSurfaceRef on = shown();
    long before = commits;
    whole = YES;
    for (uint32_t v = 21; v <= 40; v++) {
      present(v);
      whole &= first(on) == 20;
    }
    check(whole, "no frame is drawn into the one on the layer while the main thread is busy");
    turn();
    check(first(shown()) == 40, "the newest frame is shown after it");
    check(commits - before == 20, "every frame is counted");

    // Everything but the layer's surface is in use: a frame still comes through, and not into the layer's.
    IOSurfaceRef held[8];
    int n = 0;
    for (int i = 0; i < SURFACES; i++) if (surfaces[i] && surfaces[i] != shown()) IOSurfaceIncrementUseCount(held[n++] = surfaces[i]);
    on = shown();
    present(41);
    check(first(on) == 40, "the layer's surface is never drawn into");
    turn();
    check(first(shown()) == 41, "a frame is shown when all are in use");
    while (n) IOSurfaceDecrementUseCount(held[--n]);
  }
  return failed != 0;
}
PROBE
clang -O2 -fobjc-arc -Inative -I"$JDK/include" -I"$JDK/include/darwin" \
  -framework Cocoa -framework Accelerate -framework QuartzCore -framework Metal -framework SceneKit \
  -framework IOSurface -framework AVFoundation -framework CoreMedia -framework CoreVideo \
  -framework UniformTypeIdentifiers -framework AuthenticationServices \
  "$tmp/probe.m" native/canvas.m native/agentsession.m -o "$tmp/probe"
"$tmp/probe"
