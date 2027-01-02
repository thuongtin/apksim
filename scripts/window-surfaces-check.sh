#!/bin/bash
# The window's surfaces (nativePresent in native/simwindow.m), without a window: no frame is drawn into a surface the
# screen still reads or the layer still shows, frames presented while the main thread is busy are one commit of the
# newest, and two threads that present at once get a surface each. Mac only.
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
static _Thread_local uint32_t *own;  // a presenting thread's frame, of the big size
static int size = W * H * 4, failed;
static void *address(JNIEnv *e, jobject b) { return own ? own : frame; }
static jlong capacity(JNIEnv *e, jobject b) { return own ? (jlong)devW * devH * 4 : size; }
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

    // And the fourth one, made for frame 41, too: with a frame waiting, and with none.
    for (int i = 0; i < SURFACES; i++) if (surfaces[i]) IOSurfaceIncrementUseCount(held[n++] = surfaces[i]);
    on = shown();
    present(42);
    present(43);
    check(first(on) == 41, "nor when the fourth is in use as well");
    turn();
    check(first(shown()) == 43, "the newest is shown then");
    while (n) IOSurfaceDecrementUseCount(held[--n]);

    // The frame that waits is replaced in place when it is the only surface nobody reads.
    present(44);
    IOSurfaceRef waiting = surfaces[pendingSurface];
    for (int i = 0; i < SURFACES; i++) if (surfaces[i] && surfaces[i] != waiting) IOSurfaceIncrementUseCount(held[n++] = surfaces[i]);
    present(45);
    turn();
    check(shown() == waiting && first(waiting) == 45, "a waiting frame gives its surface to a newer one");
    while (n) IOSurfaceDecrementUseCount(held[--n]);

    // The drawing thread and a lock screen's present at once: each frame on the layer is one frame.
    frameLayer.contents = nil;
    devW = 1080;
    devH = 2340;
    for (int i = 0; i < SURFACES; i++) {
      if (surfaces[i]) CFRelease(surfaces[i]);
      surfaces[i] = i < SURFACES_AT_OPEN ? makeSurface(devW, devH) : NULL;
    }
    lastSurface = pendingSurface = showingSurface = layerSurface = -1;
    dispatch_group_t both = dispatch_group_create();
    for (uint32_t t = 1; t <= 2; t++) {
      dispatch_group_async(both, dispatch_get_global_queue(QOS_CLASS_USER_INTERACTIVE, 0), ^{
        JNIEnv e = &table;
        own = malloc((size_t)devW * devH * 4);
        for (uint32_t v = 1; v <= 300; v++) {
          uint32_t value = t << 16 | v;
          memset_pattern4(own, &value, (size_t)devW * devH * 4);
          Java_dev_apksim_SimWindow_nativePresent(&e, NULL, NULL, devW, devH);
        }
        free(own);
        own = NULL;
      });
    }
    int mixed = 0, seen = 0;
    BOOL done;
    do {
      done = !dispatch_group_wait(both, DISPATCH_TIME_NOW);
      turn();
      IOSurfaceRef s = shown();
      if (!s) continue;
      uint32_t *px = IOSurfaceGetBaseAddress(s);
      size_t stride = IOSurfaceGetBytesPerRow(s) / 4;
      seen++;
      for (int y = 0; y < devH; y += 13) if (px[y * stride] != px[0]) { mixed++; break; }
    } while (!done);
    check(seen && !mixed, "two threads presenting at once never mix their frames");
  }
  return failed != 0;
}
PROBE
clang -O2 -fobjc-arc -Inative -I"$JDK/include" -I"$JDK/include/darwin" \
  -framework Cocoa -framework Accelerate -framework QuartzCore -framework Metal -framework SceneKit \
  -framework IOSurface -framework AVFoundation -framework CoreMedia -framework CoreVideo \
  -framework UniformTypeIdentifiers -framework AuthenticationServices \
  "$tmp/probe.m" native/canvas.m native/agentsession.m native/macclipboard.m -o "$tmp/probe"
"$tmp/probe"
