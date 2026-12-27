#!/bin/bash
# Builds the native window. The app's own dylib must be arm64 like the JVM.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"   # JNI headers
mkdir -p "$ROOT/work/runtime"
# The compilers run side by side; a failure of any fails the build once all are done.
pids=()
cc() { "$@" & pids+=("$!"); }
cc clang -O2 -fobjc-arc -dynamiclib -I"$JDK/include" -I"$JDK/include/darwin" \
  -framework Cocoa -framework Accelerate -framework QuartzCore -framework Metal -framework SceneKit -framework IOSurface -framework AVFoundation -framework CoreMedia -framework CoreVideo -framework UniformTypeIdentifiers -framework AuthenticationServices \
  -o "$ROOT/work/runtime/libsimwindow.dylib.new" "$ROOT/native/simwindow.m" "$ROOT/native/canvas.m" "$ROOT/native/agentsession.m"
MSUN="$(mktemp -d)"
libelfloader() { "$ROOT/scripts/build-msun.sh" "$MSUN/msun.a" && "$@"; }
cc libelfloader clang -O2 -dynamiclib -Wno-deprecated-declarations -I"$JDK/include" -I"$JDK/include/darwin" "$MSUN/msun.a" \
  -lresolv -framework AudioToolbox -framework SystemConfiguration -framework CoreFoundation "$ROOT/native/aaudio.c" -o "$ROOT/work/runtime/libelfloader.dylib.new" "$ROOT/native/elfloader.c" "$ROOT/native/bionic.c" "$ROOT/native/bionic_common.c" "$ROOT/native/bionic_signals.c" "$ROOT/native/bionic_libc.c" "$ROOT/native/bionic_quad.c" "$ROOT/native/bionic_fts.c" "$ROOT/native/bionic_sys.c" "$ROOT/native/bionic_wchar.c" "$ROOT/native/bionic_net.c" "$ROOT/native/bionic_ifaces.c" "$ROOT/native/bionic_names.c" "$ROOT/native/bionic_events.c" "$ROOT/native/bionic_inotify.c" "$ROOT/native/fileobserver.c" "$ROOT/native/jnibridge.c" "$ROOT/native/jnigraphics.c" "$ROOT/native/nativegl.c" "$ROOT/native/msaaresolve.c" "$ROOT/native/externaltex.c" "$ROOT/native/hwbuffer.c" "$ROOT/native/opensles.c" "$ROOT/native/sensors.c" "$ROOT/native/assets.c" "$ROOT/native/alooper.c" "$ROOT/native/atrace.c" "$ROOT/native/sharedmem.c" "$ROOT/native/icu.c" "$ROOT/native/crashnotes.c" "$ROOT/native/rawsyscalls.c" "$ROOT/native/dbt.c" "$ROOT/native/nativeactivity.c"
cc clang -O2 -fobjc-arc -dynamiclib -I"$JDK/include" -I"$JDK/include/darwin" -framework Metal -framework Foundation \
  -o "$ROOT/work/runtime/libgpushader.dylib.new" "$ROOT/native/gpushader.m"
# ANGLE's compiled shaders kept between launches: loaded with ANGLE (nativegl.c).
cc clang -O2 -fobjc-arc -dynamiclib -Wall -lz -framework Metal -framework Foundation \
  -o "$ROOT/work/runtime/libglcache.dylib.new" "$ROOT/native/glcache.m"
cc clang -O2 -fobjc-arc -dynamiclib -I"$JDK/include" -I"$JDK/include/darwin" \
  -framework VideoToolbox -framework CoreMedia -framework CoreVideo -framework CoreFoundation -framework Accelerate \
  -o "$ROOT/work/runtime/libvtdecoder.dylib.new" "$ROOT/native/videotoolbox.m"
# apksim serve's H.264 stream (dev.apksim.video.H264Encoder).
cc clang -O2 -fobjc-arc -dynamiclib -I"$JDK/include" -I"$JDK/include/darwin" \
  -framework VideoToolbox -framework CoreMedia -framework CoreVideo -framework CoreFoundation \
  -o "$ROOT/work/runtime/libh264enc.dylib.new" "$ROOT/native/h264enc.m"
cc clang -O2 -fobjc-arc -dynamiclib -I"$JDK/include" -I"$JDK/include/darwin" \
  -framework AudioToolbox -framework CoreAudio -framework Foundation \
  -o "$ROOT/work/runtime/libsimaudio.dylib.new" "$ROOT/native/audio.m"
# apksim serve's sound as Opus (dev.apksim.video.OpusEncoder): AudioToolbox's own Opus encoder.
cc clang -O2 -fobjc-arc -dynamiclib -I"$JDK/include" -I"$JDK/include/darwin" -framework AudioToolbox \
  -o "$ROOT/work/runtime/libaudioenc.dylib.new" "$ROOT/native/opusenc.m"
# android.webkit.WebView's pages (dev.apksim.webview): loaded when an app first loads one.
cc clang -O2 -fobjc-arc -Wall -dynamiclib -I"$JDK/include" -I"$JDK/include/darwin" -framework Cocoa -framework Network -framework Security -framework WebKit -framework Carbon \
  -o "$ROOT/work/runtime/libwebview.dylib.new" "$ROOT/native/webview.m"
# Warm launches (Standby.java): the standby's socket hand-off and the launcher's client.
cc clang -O2 -dynamiclib -I"$JDK/include" -I"$JDK/include/darwin" -o "$ROOT/work/runtime/libstandby.dylib.new" "$ROOT/native/standby.c"
cc clang -O2 -o "$ROOT/work/runtime/apksim-client.new" "$ROOT/native/apksim-client.c"
# The executable of an instance's app shell, which names it in the Dock (apksim-client shell).
cc clang -O2 -Wall -framework Foundation -framework CoreFoundation -lobjc -o "$ROOT/work/runtime/apksim-app.new" "$ROOT/native/apksim-app.c"
# Unused heap pages given back while idle (HeapTrim.java).
cc clang -O2 -dynamiclib -I"$JDK/include" -I"$JDK/include/darwin" -o "$ROOT/work/runtime/libheaptrim.dylib.new" "$ROOT/native/heaptrim.c"
# The screen as shared IOSurfaces for a host on the same Mac (SharedSurface.java, `surfacewatch`).
cc clang -O2 -fobjc-arc -dynamiclib -I"$JDK/include" -I"$JDK/include/darwin" -framework Foundation -framework IOSurface \
  -o "$ROOT/work/runtime/libsharedsurface.dylib.new" "$ROOT/native/sharedsurface.m"
# The scheduling class of the threads a launch waits for (ThreadQos.java).
cc clang -O2 -dynamiclib -I"$JDK/include" -I"$JDK/include/darwin" -o "$ROOT/work/runtime/libthreadqos.dylib.new" "$ROOT/native/threadqos.c"
# Hardware layers and blurred shadows that did not change are not drawn again (HwuiPatch.java).
cc clang -O2 -Wall -dynamiclib -I"$JDK/include" -I"$JDK/include/darwin" -o "$ROOT/work/runtime/libhwuipatch.dylib.new" "$ROOT/native/hwuipatch.c"
# --no-network: refuses this Mac's own network addresses, which the sandbox cannot tell from loopback, and connects
# Java's IPv4 loopback over IPv4 sockets, which the sandbox allows (loopback.c).
cc clang -O2 -dynamiclib -o "$ROOT/work/runtime/libloopback.dylib.new" "$ROOT/native/loopback.c"
# External storage at /storage/emulated/0 (DevicePaths): file calls on it reach the data slot's sdcard folder.
cc clang -O2 -dynamiclib -I"$JDK/include" -I"$JDK/include/darwin" -o "$ROOT/work/runtime/libdevicepaths.dylib.new" "$ROOT/native/devicepaths.c"
# android.util.Xml.parse with a SAX handler (NativeExpat.java): Android's ExpatParser over macOS's Expat.
cc clang -O2 -Wall -dynamiclib -I"$JDK/include" -I"$JDK/include/darwin" -lexpat -o "$ROOT/work/runtime/libexpatparser.dylib.new" "$ROOT/native/expatparser.c"
# The system shell (`apksim os`, docs/multi-app.md): several apps' screens in one window, from their shared surfaces.
cc clang -O2 -fobjc-arc -Wall -framework Cocoa -framework QuartzCore -framework IOSurface -framework ImageIO \
  -framework CoreText -framework CoreImage -framework UniformTypeIdentifiers -lbsm -o "$ROOT/work/runtime/apksim-shell.new" "$ROOT/native/shell.m" "$ROOT/native/surfaceclient.m"
# An instance's own browser (docs/internals/browser.md). It runs outside the app's sandbox: the hardened runtime's
# signature makes the loader ignore the app's DYLD_INSERT_LIBRARIES. The engine's names come from the pins.
BROWSER_H="$(mktemp -d)"; trap 'rm -rf "$BROWSER_H" "$MSUN"' EXIT
awk -F'\t' '!/^#/ { n = toupper($1); printf "#define ENGINE_%s_DIR \"%s-%s\"\n#define ENGINE_%s_EXE \"%s\"\n", n, $1, $2, n, $7 }' \
  "$ROOT/scripts/browser-engine.tsv" > "$BROWSER_H/browser_engine.h"
cc clang -O2 -fobjc-arc -Wall -I"$BROWSER_H" -framework AppKit -o "$ROOT/work/runtime/apksim-browser.new" "$ROOT/native/browser.m"
failed=""
for p in "${pids[@]}"; do wait "$p" || failed=1; done
[[ -z "$failed" ]] || { echo "build-native.sh: a library did not compile (above)" >&2; exit 1; }
codesign -f -s - -o runtime -i dev.apksim.browser "$ROOT/work/runtime/apksim-browser.new" 2>/dev/null
mv -f "$ROOT/work/runtime/apksim-browser.new" "$ROOT/work/runtime/apksim-browser"
mv -f "$ROOT/work/runtime/apksim-client.new" "$ROOT/work/runtime/apksim-client"
mv -f "$ROOT/work/runtime/apksim-app.new" "$ROOT/work/runtime/apksim-app"
mv -f "$ROOT/work/runtime/apksim-shell.new" "$ROOT/work/runtime/apksim-shell"
# Rename into place, so running instances keep the libraries they mapped.
for l in libsimwindow libelfloader libgpushader libglcache libvtdecoder libh264enc libsimaudio libaudioenc libstandby libheaptrim libthreadqos libhwuipatch libloopback libdevicepaths libsharedsurface libexpatparser libwebview; do mv -f "$ROOT/work/runtime/$l.dylib.new" "$ROOT/work/runtime/$l.dylib"; done
