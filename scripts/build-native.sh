#!/bin/bash
# Builds the native window. The app's own dylib must be arm64 like the JVM.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"   # JNI headers
mkdir -p "$ROOT/work/runtime"
clang -O2 -fobjc-arc -dynamiclib -I"$JDK/include" -I"$JDK/include/darwin" \
  -framework Cocoa -framework Accelerate -framework QuartzCore -framework Metal -framework SceneKit -framework IOSurface -framework AVFoundation -framework CoreMedia -framework CoreVideo -framework UniformTypeIdentifiers -framework AuthenticationServices \
  -o "$ROOT/work/runtime/libsimwindow.dylib.new" "$ROOT/native/simwindow.m" "$ROOT/native/canvas.m"
clang -O2 -dynamiclib -Wno-deprecated-declarations -I"$JDK/include" -I"$JDK/include/darwin" \
  -framework AudioToolbox "$ROOT/native/aaudio.c" -o "$ROOT/work/runtime/libelfloader.dylib.new" "$ROOT/native/elfloader.c" "$ROOT/native/bionic.c" "$ROOT/native/bionic_common.c" "$ROOT/native/bionic_libc.c" "$ROOT/native/bionic_sys.c" "$ROOT/native/bionic_wchar.c" "$ROOT/native/bionic_net.c" "$ROOT/native/bionic_events.c" "$ROOT/native/jnibridge.c" "$ROOT/native/jnigraphics.c" "$ROOT/native/nativegl.c" "$ROOT/native/assets.c" "$ROOT/native/alooper.c" "$ROOT/native/atrace.c" "$ROOT/native/icu.c" "$ROOT/native/crashnotes.c" "$ROOT/native/rawsyscalls.c"
clang -O2 -fobjc-arc -dynamiclib -I"$JDK/include" -I"$JDK/include/darwin" -framework Metal -framework Foundation \
  -o "$ROOT/work/runtime/libgpushader.dylib.new" "$ROOT/native/gpushader.m"
clang -O2 -fobjc-arc -dynamiclib -I"$JDK/include" -I"$JDK/include/darwin" \
  -framework VideoToolbox -framework CoreMedia -framework CoreVideo -framework CoreFoundation -framework Accelerate \
  -o "$ROOT/work/runtime/libvtdecoder.dylib.new" "$ROOT/native/videotoolbox.m"
# apksim serve's H.264 stream (dev.apksim.video.H264Encoder).
clang -O2 -fobjc-arc -dynamiclib -I"$JDK/include" -I"$JDK/include/darwin" \
  -framework VideoToolbox -framework CoreMedia -framework CoreVideo -framework CoreFoundation \
  -o "$ROOT/work/runtime/libh264enc.dylib.new" "$ROOT/native/h264enc.m"
clang -O2 -fobjc-arc -dynamiclib -I"$JDK/include" -I"$JDK/include/darwin" \
  -framework AudioToolbox -framework CoreAudio -framework Foundation \
  -o "$ROOT/work/runtime/libsimaudio.dylib.new" "$ROOT/native/audio.m"
# apksim serve's sound as Opus (dev.apksim.video.OpusEncoder): AudioToolbox's own Opus encoder.
clang -O2 -fobjc-arc -dynamiclib -I"$JDK/include" -I"$JDK/include/darwin" -framework AudioToolbox \
  -o "$ROOT/work/runtime/libaudioenc.dylib.new" "$ROOT/native/opusenc.m"
# Warm launches (Standby.java): the standby's socket hand-off and the launcher's client.
clang -O2 -dynamiclib -I"$JDK/include" -I"$JDK/include/darwin" -o "$ROOT/work/runtime/libstandby.dylib.new" "$ROOT/native/standby.c"
clang -O2 -o "$ROOT/work/runtime/apksim-client.new" "$ROOT/native/apksim-client.c"
# Unused heap pages given back while idle (HeapTrim.java).
clang -O2 -dynamiclib -I"$JDK/include" -I"$JDK/include/darwin" -o "$ROOT/work/runtime/libheaptrim.dylib.new" "$ROOT/native/heaptrim.c"
# The screen as shared IOSurfaces for a host on the same Mac (SharedSurface.java, `surfacewatch`).
clang -O2 -fobjc-arc -dynamiclib -I"$JDK/include" -I"$JDK/include/darwin" -framework Foundation -framework IOSurface \
  -o "$ROOT/work/runtime/libsharedsurface.dylib.new" "$ROOT/native/sharedsurface.m"
# The scheduling class of the threads a launch waits for (ThreadQos.java).
clang -O2 -dynamiclib -I"$JDK/include" -I"$JDK/include/darwin" -o "$ROOT/work/runtime/libthreadqos.dylib.new" "$ROOT/native/threadqos.c"
# --no-network: refuses this Mac's own network addresses, which the sandbox cannot tell from loopback, and connects
# Java's IPv4 loopback over IPv4 sockets, which the sandbox allows (loopback.c).
clang -O2 -dynamiclib -o "$ROOT/work/runtime/libloopback.dylib.new" "$ROOT/native/loopback.c"
# External storage at /storage/emulated/0 (DevicePaths): file calls on it reach the data slot's sdcard folder.
clang -O2 -dynamiclib -I"$JDK/include" -I"$JDK/include/darwin" -o "$ROOT/work/runtime/libdevicepaths.dylib.new" "$ROOT/native/devicepaths.c"
# The system shell (`apksim os`, docs/multi-app.md): several apps' screens in one window, from their shared surfaces.
clang -O2 -fobjc-arc -Wall -framework Cocoa -framework QuartzCore -framework IOSurface -framework ImageIO \
  -framework CoreText -framework CoreImage -framework UniformTypeIdentifiers -lbsm -o "$ROOT/work/runtime/apksim-shell.new" "$ROOT/native/shell.m" "$ROOT/native/surfaceclient.m"
# An instance's own browser (docs/internals/browser.md). It runs outside the app's sandbox: the hardened runtime's
# signature makes the loader ignore the app's DYLD_INSERT_LIBRARIES. The engine's names come from the pins.
BROWSER_H="$(mktemp -d)"
awk -F'\t' '!/^#/ { n = toupper($1); printf "#define ENGINE_%s_DIR \"%s-%s\"\n#define ENGINE_%s_EXE \"%s\"\n", n, $1, $2, n, $7 }' \
  "$ROOT/scripts/browser-engine.tsv" > "$BROWSER_H/browser_engine.h"
clang -O2 -fobjc-arc -Wall -I"$BROWSER_H" -framework AppKit -o "$ROOT/work/runtime/apksim-browser.new" "$ROOT/native/browser.m"
rm -rf "$BROWSER_H"
codesign -f -s - -o runtime -i dev.apksim.browser "$ROOT/work/runtime/apksim-browser.new" 2>/dev/null
mv -f "$ROOT/work/runtime/apksim-browser.new" "$ROOT/work/runtime/apksim-browser"
mv -f "$ROOT/work/runtime/apksim-client.new" "$ROOT/work/runtime/apksim-client"
mv -f "$ROOT/work/runtime/apksim-shell.new" "$ROOT/work/runtime/apksim-shell"
# Rename into place, so running instances keep the libraries they mapped.
for l in libsimwindow libelfloader libgpushader libvtdecoder libh264enc libsimaudio libaudioenc libstandby libheaptrim libthreadqos libloopback libdevicepaths libsharedsurface; do mv -f "$ROOT/work/runtime/$l.dylib.new" "$ROOT/work/runtime/$l.dylib"; done
