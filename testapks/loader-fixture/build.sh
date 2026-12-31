#!/bin/bash
# Rebuilds libloaderfixture.so (loaderfixture.c, libcfixture.c, hostfixture.c, processorfixture.c, ftsfixture.c, sharedfixture.c, signalfixture.c, futexfixture.c, threadendfixture.c, utffixture.c), libmissingfixture.so (missingfixture.c, glesfixture.c), librawfixture.so (rawfixture.c, threadidfixture.c), libgofixture.so (gofixture.c), libunwind{runtime,fixture}.so (unwindfixture.cpp, unwinderfixture.c), libeglfixture.so (eglfixture.c), libcodefixture.so (codefixture.c), libpropfixture.so (propfixture.c), libinotifyfixture.so (inotifyfixture.c), libmapsfixture.so (mapsfixture.c), libfortifyfixture.so (fortifyfixture.c), libfposfixture.so (fposfixture.c), libfdfieldfixture.so (fdfieldfixture.c), libquadfixture.so (quadfixture.c), libslesfixture.so (slesfixture.c), libndkthreadfixture.so (ndkthreadfixture.c), libsensorfixture.so (sensorfixture.c), libpendingfixture.so (pendingfixture.c), libstringfixture.so (stringfixture.c), libjavapackagefixture.so (javapackagefixture.c), libcodedata{,overlap}fixture.so (codedatafixture.c), libhookedjnifixture.so (hookedjnifixture.c), libicufixture.so (icufixture.c), libonload{grand,child,later1,later2,ext,extuser,parent}.so (onloadfixture.c), libonloaddep{near,deep,mid,root,own}.so (onloaddepsfixture.c), libonloadresult{err,version,throws,pending}.so (onloadresultfixture.c), libcriticalfixture.so (criticalfixture.c), libdepjava{grand,child,parent,other,reg,reguser}.so (depjavafixture.c), libsoname{dep,dep_dup,user,dep2,user2,dep3,clash_v2,clash}.so (sonamefixture.c) for arm64-v8a and x86_64 with the Android NDK, into the test app's
# jniLibs, where NativeLoaderTest loads it, and lib{pluginfixture,onloadgrand}.so (pluginfixture.c) into the :plugin module's (DexLoadingTest), lib{icuuc,icui18n,ownicu}.so (ownicufixture.c) and librunpath{part,late,first,last,deep,needs,renamed,asks,none,user}.so (runpathfixture.c) into the test app's assets. The libraries are committed so the test app builds without an NDK.
# NDK: $ANDROID_NDK_HOME, else the one below (sdkmanager --install "ndk;29.0.14206865"). Not the newest installed: NDK
# 30's stdlib.h turns strtod_l and strtold_l into strtod and strtold, and the loader tests then missed those two.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
NDK="${ANDROID_NDK_HOME:-$SDK/ndk/29.0.14206865}"
[ -d "$NDK" ] || { echo "no Android NDK at $NDK (install it, or set ANDROID_NDK_HOME)" >&2; exit 1; }
BIN="$(ls -d "$NDK"/toolchains/llvm/prebuilt/*/bin | head -1)"
OUT="$HERE/../composeapp/app/src/main/jniLibs"
PLUGIN_OUT="$HERE/../composeapp/plugin/src/main/jniLibs"
ASSETS="$HERE/../composeapp/app/src/main/assets"
# Which libraries an import is looked up in (scopefixture.c): libscope{needed,global,other,user,loose,late,child,root,stray}.so of the app and
# libscope{other,plugin}.so of the :plugin module, for one ABI ($1) and its clang target ($2).
scope_libraries() {
  local linked; linked="$(mktemp -d)"
  scope() {  # FOLDER NAME PART [linker options]
    local file="$1/libscope$2.so" name="$2" part="$3"; shift 3
    "$BIN/clang" --target="$SCOPE_TARGET" -O2 -fPIC -shared -Wall -Werror "-D$part" -Wl,-z,max-page-size=16384 -Wl,--build-id=none \
      -Wl,-soname,"libscope$name.so" -o "$file" "$HERE/scopefixture.c" "$@"
    "$BIN/llvm-strip" --strip-unneeded "$file"
  }
  local SCOPE_TARGET="$2" app="$OUT/$1" plugin="$PLUGIN_OUT/$1"
  mkdir -p "$app" "$plugin"
  scope "$app" needed NEEDED
  scope "$app" global GLOBAL -Wl,-z,global
  scope "$app" other OTHER
  scope "$app" user USER -L"$app" -lscopeneeded
  scope "$linked" other OTHER_AS_LINKED
  scope "$app" loose LOOSE -L"$linked" -lscopeother
  scope "$app" late LATE
  scope "$app" child CHILD
  scope "$app" root ROOT -Wl,--no-as-needed -L"$app" -lscopeneeded -lscopechild
  scope "$app" stray STRAY
  scope "$plugin" other OTHER -DANSWER=777
  scope "$plugin" plugin PLUGIN -Wl,--no-as-needed -L"$plugin" -lscopeother -L"$app" -lscopelate
  rm -r "$linked"
}
# Whether the last 16 KB page of a library's code also holds the start of its first writable segment.
shares_page() {
  local end=0 rw=0 type off va pa fsz msz f1 f2
  while read -r type off va pa fsz msz f1 f2 _; do
    [[ "$type" == LOAD ]] || continue
    if [[ "$f2" == E ]]; then end=$((va + msz - 1)); fi
    if [[ "$f1" == RW && $rw == 0 ]]; then rw=$((va)); fi
  done < <("$BIN/llvm-readelf" -lW "$1")
  (( end && rw && end / 16384 == rw / 16384 ))
}
for pair in arm64-v8a:aarch64 x86_64:x86_64; do
  abi="${pair%%:*}" arch="${pair##*:}"
  mkdir -p "$OUT/$abi"
  scope_libraries "$abi" "$arch-linux-android29"
  # 16 KB pages: macOS refuses 4 KB-aligned libraries (no W+X pages). No debug info, so no build paths inside.
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -fstack-protector-all -Wall -Werror \
    -Wl,-z,max-page-size=16384 -Wl,--build-id=none -o "$OUT/$abi/libloaderfixture.so" "$HERE/loaderfixture.c" "$HERE/libcfixture.c" "$HERE/hostfixture.c" "$HERE/processorfixture.c" "$HERE/ftsfixture.c" "$HERE/sharedfixture.c" "$HERE/signalfixture.c" "$HERE/futexfixture.c" "$HERE/threadendfixture.c" "$HERE/utffixture.c" -lz -landroid -lGLESv2 -llog
  "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libloaderfixture.so"
  # Imports nothing here implements (missingfixture.c), and GL in a context of Java's (glesfixture.c).
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -Wl,-z,max-page-size=16384 -Wl,--build-id=none \
    -o "$OUT/$abi/libmissingfixture.so" "$HERE/missingfixture.c" "$HERE/glesfixture.c" -lEGL -lGLESv3 -lmediandk -landroid
  "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libmissingfixture.so"
  # A library that makes its own system calls (rawfixture.c, threadidfixture.c); API 29 on is what makes its __thread a TLSDESC.
  "$BIN/clang" --target="$arch-linux-android30" -O2 -fPIC -shared -fstack-protector-all -Wall -Werror -Wl,-z,max-page-size=16384 -Wl,--build-id=none \
    -o "$OUT/$abi/librawfixture.so" "$HERE/rawfixture.c" "$HERE/threadidfixture.c" -llog
  "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/librawfixture.so"
  # What a Go library does on x86_64 (gofixture.c).
  "$BIN/clang" --target="$arch-linux-android30" -O2 -fPIC -shared -Wall -Werror -Wl,-z,max-page-size=16384 -Wl,--build-id=none \
    -o "$OUT/$abi/libgofixture.so" "$HERE/gofixture.c" -llog
  "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libgofixture.so"
  # A C++ library without an unwinder, and the NDK's C++ runtime, whose own is hidden (unwindfixture.cpp).
  target="$arch-linux-android29" sysroot="$BIN/../sysroot/usr/lib/$arch-linux-android"
  "$BIN/clang" --target="$target" -fPIC -shared -nostdlib -Wl,-z,max-page-size=16384 -Wl,--build-id=none \
    -Wl,-soname,libunwindruntime.so -o "$OUT/$abi/libunwindruntime.so" -Wl,--whole-archive "$sysroot/libc++abi.a" -Wl,--no-whole-archive \
    "$sysroot/libc++_static.a" "$("$BIN/clang" --target="$target" --print-file-name=libunwind.a)" -Wl,--exclude-libs,libunwind.a \
    "$("$BIN/clang" --target="$target" -print-libgcc-file-name)" -llog -ldl -lm -lc
  "$BIN/clang" --target="$target" -O2 -fPIC -fexceptions -c -Wall -Werror -o "$OUT/$abi/unwinderfixture.o" "$HERE/unwinderfixture.c"
  "$BIN/clang" --target="$target" -O2 -fPIC -shared -nostdlib -Wall -Werror -Wl,-z,max-page-size=16384 -Wl,--build-id=none \
    -o "$OUT/$abi/libunwindfixture.so" "$HERE/unwindfixture.cpp" "$OUT/$abi/unwinderfixture.o" -L"$OUT/$abi" -lunwindruntime \
    "$("$BIN/clang" --target="$target" -print-libgcc-file-name)" -lc
  rm "$OUT/$abi/unwinderfixture.o"
  for name in runtime fixture; do "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libunwind$name.so"; done
  # Code written at run time, and native log lines (codefixture.c).
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -Wl,-z,max-page-size=16384 -Wl,--build-id=none \
    -o "$OUT/$abi/libcodefixture.so" "$HERE/codefixture.c" -llog
  "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libcodefixture.so"
  # Native environment calls shared with Java's android.system.Os (envfixture.c).
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -Wl,-z,max-page-size=16384 -Wl,--build-id=none \
    -o "$OUT/$abi/libenvfixture.so" "$HERE/envfixture.c"
  "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libenvfixture.so"
  # System properties as native code reads them (propfixture.c).
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -Wl,-z,max-page-size=16384 -Wl,--build-id=none \
    -o "$OUT/$abi/libpropfixture.so" "$HERE/propfixture.c"
  "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libpropfixture.so"
  # Native EGL, GLES and ANativeWindow, as an engine uses them (eglfixture.c).
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -Wl,-z,max-page-size=16384 -Wl,--build-id=none \
    -o "$OUT/$abi/libeglfixture.so" "$HERE/eglfixture.c" -lEGL -lGLESv3 -landroid
  "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libeglfixture.so"
  # Long doubles (quadfixture.c), built so that the functions' names are imports, not the compiler's own answers.
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fno-builtin -fPIC -shared -Wall -Werror -Wl,-z,max-page-size=16384 -Wl,--build-id=none \
    -o "$OUT/$abi/libquadfixture.so" "$HERE/quadfixture.c" -lm
  "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libquadfixture.so"
  # OpenSL ES players and recorders (slesfixture.c).
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -Wl,-z,max-page-size=16384 -Wl,--build-id=none \
    -o "$OUT/$abi/libslesfixture.so" "$HERE/slesfixture.c" -lOpenSLES
  "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libslesfixture.so"
  # NDK calls from threads that end afterwards (ndkthreadfixture.c); API 26 has AHardwareBuffer.
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -Wl,-z,max-page-size=16384 -Wl,--build-id=none \
    -o "$OUT/$abi/libndkthreadfixture.so" "$HERE/ndkthreadfixture.c" -landroid -lOpenSLES
  "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libndkthreadfixture.so"
  # libandroid's sensors (sensorfixture.c).
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -Wl,-z,max-page-size=16384 -Wl,--build-id=none \
    -o "$OUT/$abi/libsensorfixture.so" "$HERE/sensorfixture.c" -landroid -lm
  "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libsensorfixture.so"
  # A library that replaces the thread's JNI function table (hookedjnifixture.c).
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -Wl,-z,max-page-size=16384 -Wl,--build-id=none \
    -o "$OUT/$abi/libhookedjnifixture.so" "$HERE/hookedjnifixture.c" -landroid
  "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libhookedjnifixture.so"
  # NDK calls with an exception of the app's pending (pendingfixture.c); API 30 has AndroidBitmap_compress.
  "$BIN/clang" --target="$arch-linux-android30" -O2 -fPIC -shared -Wall -Werror -Wl,-z,max-page-size=16384 -Wl,--build-id=none \
    -o "$OUT/$abi/libpendingfixture.so" "$HERE/pendingfixture.c" -landroid -ljnigraphics
  "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libpendingfixture.so"
  # JNI's UTF-8 functions (stringfixture.c).
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -Wl,-z,max-page-size=16384 -Wl,--build-id=none \
    -o "$OUT/$abi/libstringfixture.so" "$HERE/stringfixture.c"
  "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libstringfixture.so"
  # The native methods of a class in a package under java (javapackagefixture.c).
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -Wl,-z,max-page-size=16384 -Wl,--build-id=none \
    -o "$OUT/$abi/libjavapackagefixture.so" "$HERE/javapackagefixture.c"
  "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libjavapackagefixture.so"
  # The device's ICU, by dlopen (icufixture.c).
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -Wl,-z,max-page-size=16384 -Wl,--build-id=none \
    -o "$OUT/$abi/libicufixture.so" "$HERE/icufixture.c"
  "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libicufixture.so"
  # An app's own ICU, under the device's names (ownicufixture.c): assets, so that the APK's own folder does not have it.
  mkdir -p "$ASSETS/ownicu/$abi"
  for v in icuuc:-DUC icui18n:-DI18N ownicu:-licuuc; do
    "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -Wl,-z,max-page-size=16384 -Wl,--build-id=none \
      -Wl,-soname,"lib${v%%:*}.so" -o "$ASSETS/ownicu/$abi/lib${v%%:*}.so" "$HERE/ownicufixture.c" -L"$ASSETS/ownicu/$abi" "${v#*:}"
    "$BIN/llvm-strip" --strip-unneeded "$ASSETS/ownicu/$abi/lib${v%%:*}.so"
  done
  # inotify (inotifyfixture.c). The same checks as a program, to hold them against a Linux kernel:
  #   clang --target=aarch64-linux-android29 -static -DMAIN inotifyfixture.c
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -Wl,-z,max-page-size=16384 -Wl,--build-id=none \
    -o "$OUT/$abi/libinotifyfixture.so" "$HERE/inotifyfixture.c"
  "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libinotifyfixture.so"
  # /proc/self/maps (mapsfixture.c).
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -Wl,-z,max-page-size=16384 -Wl,--build-id=none \
    -o "$OUT/$abi/libmapsfixture.so" "$HERE/mapsfixture.c"
  "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libmapsfixture.so"
  # The network interfaces and socket addresses native code sees (netfixture.c).
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -Wl,-z,max-page-size=16384 -Wl,--build-id=none \
    -o "$OUT/$abi/libnetfixture.so" "$HERE/netfixture.c"
  "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libnetfixture.so"
  # What _FORTIFY_SOURCE makes of ordinary calls, by name (fortifyfixture.c).
  "$BIN/clang" --target="$arch-linux-android30" -O2 -U_FORTIFY_SOURCE -fPIC -shared -Wall -Werror -Wl,-z,max-page-size=16384 -Wl,--build-id=none \
    -o "$OUT/$abi/libfortifyfixture.so" "$HERE/fortifyfixture.c"
  "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libfortifyfixture.so"
  # fgetpos/fsetpos and their 64-bit forms (fposfixture.c): 8-byte bionic fpos_t against glibc's 16-byte struct.
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -Wl,-z,max-page-size=16384 -Wl,--build-id=none \
    -o "$OUT/$abi/libfposfixture.so" "$HERE/fposfixture.c"
  "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libfposfixture.so"
  # A library first loaded as another's dependency, then by the app (onloadfixture.c): its JNI_OnLoad must still run.
  # With dlsym(RTLD_NEXT) cases: a grandchild only the child needs, two libraries the parent opens later, and one for android_dlopen_ext.
  for v in grand:-DGRAND later1:-DLATER=1 later2:-DLATER=2 ext:-DEXT; do
    "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror "${v#*:}" -Wl,-z,max-page-size=16384 \
      -Wl,--build-id=none -Wl,-soname,libonload${v%%:*}.so -o "$OUT/$abi/libonload${v%%:*}.so" "$HERE/onloadfixture.c"
  done
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -DCHILD -Wl,-z,max-page-size=16384 \
    -Wl,--build-id=none -Wl,-soname,libonloadchild.so -o "$OUT/$abi/libonloadchild.so" "$HERE/onloadfixture.c" -L"$OUT/$abi" -lonloadgrand
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -Wl,-z,max-page-size=16384 \
    -Wl,--build-id=none -o "$OUT/$abi/libonloadparent.so" "$HERE/onloadfixture.c" -L"$OUT/$abi" -lonloadchild
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -DEXTUSER -Wl,-z,max-page-size=16384 \
    -Wl,--build-id=none -Wl,-soname,libonloadextuser.so -o "$OUT/$abi/libonloadextuser.so" "$HERE/onloadfixture.c" -L"$OUT/$abi" -lonloadext
  for name in grand later1 later2 ext extuser child parent; do "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libonload$name.so"; done
  # Whose JNI_OnLoad runs when a library that has none is loaded (onloaddepsfixture.c). NAME, or - for none, then what it needs.
  for v in near:near: deep:deep: mid:-:deep root:-:mid,near own:own:near; do
    IFS=: read -r name says needs <<< "$v"
    args=() ; [[ "$says" == - ]] || args+=(-DNAME="\"$says\"")
    for n in ${needs//,/ }; do args+=("-lonloaddep$n"); done
    "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -Wl,-z,max-page-size=16384 -Wl,--build-id=none \
      -Wl,--no-as-needed -Wl,-soname,"libonloaddep$name.so" -o "$OUT/$abi/libonloaddep$name.so" "$HERE/onloaddepsfixture.c" -L"$OUT/$abi" ${args[@]+"${args[@]}"}
    "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libonloaddep$name.so"
  done
  # A JNI_OnLoad that fails, or leaves an exception (onloadresultfixture.c).
  for v in err:JNI_ERR version:JNI_VERSION_1_1 throws:JNI_ERR:-DTHROWS pending:JNI_VERSION_1_6:-DTHROWS; do
    IFS=: read -r name result throws <<< "$v"
    "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -DRESULT="$result" ${throws:+"$throws"} -Wl,-z,max-page-size=16384 \
      -Wl,--build-id=none -Wl,-soname,"libonloadresult$name.so" -o "$OUT/$abi/libonloadresult$name.so" "$HERE/onloadresultfixture.c"
    "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libonloadresult$name.so"
  done
  # @CriticalNative methods, whose functions get no JNIEnv* and class (criticalfixture.c).
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -Wl,-z,max-page-size=16384 \
    -Wl,--build-id=none -Wl,-soname,libcriticalfixture.so -o "$OUT/$abi/libcriticalfixture.so" "$HERE/criticalfixture.c"
  "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libcriticalfixture.so"
  # JNI lookup of ART's java.io.FileDescriptor.descriptor field (fdfieldfixture.c).
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -Wl,-z,max-page-size=16384 \
    -Wl,--build-id=none -o "$OUT/$abi/libfdfieldfixture.so" "$HERE/fdfieldfixture.c"
  "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libfdfieldfixture.so"
  # Exported Java_* symbols in direct and transitive DT_NEEDED dependencies (depjavafixture.c).
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -DGRAND -Wl,-z,max-page-size=16384 \
    -Wl,--build-id=none -Wl,-soname,libdepjavagrand.so -o "$OUT/$abi/libdepjavagrand.so" "$HERE/depjavafixture.c"
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -DCHILD -Wl,-z,max-page-size=16384 \
    -Wl,--build-id=none -Wl,-soname,libdepjavachild.so -o "$OUT/$abi/libdepjavachild.so" "$HERE/depjavafixture.c" -L"$OUT/$abi" -ldepjavagrand
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -Wl,-z,max-page-size=16384 \
    -Wl,--build-id=none -o "$OUT/$abi/libdepjavaparent.so" "$HERE/depjavafixture.c" -L"$OUT/$abi" -ldepjavachild
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -DOTHER -Wl,-z,max-page-size=16384 \
    -Wl,--build-id=none -Wl,-soname,libdepjavaother.so -o "$OUT/$abi/libdepjavaother.so" "$HERE/depjavafixture.c"
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -DREG -Wl,-z,max-page-size=16384 \
    -Wl,--build-id=none -Wl,-soname,libdepjavareg.so -o "$OUT/$abi/libdepjavareg.so" "$HERE/depjavafixture.c"
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -DREGUSER -Wl,-z,max-page-size=16384 \
    -Wl,--build-id=none -o "$OUT/$abi/libdepjavareguser.so" "$HERE/depjavafixture.c" -L"$OUT/$abi" -ldepjavareg
  for name in grand child parent other reg reguser; do "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libdepjava$name.so"; done
  # Libraries the app loads from a folder of its own, which find each other by DT_RUNPATH (runpathfixture.c): assets, so
  # that the APK's own folder does not have them.
  mkdir -p "$ASSETS/runpath/$abi"
  # FILE:DEFINE:LINK options[:SONAME]
  for v in part:-DPART: late:-DLATE=2: first:-DLATE=3::late last:-DLAST: deep:-DDEEP:-lrunpathlast needs:-DNEEDS:-lrunpathdeep,-rpath,'$ORIGIN/more' \
      renamed:-DRENAMED: asks:-DASKS:-lrunpathrenamed renamed:-DRENAMED::other none::-lrunpathpart user::-lrunpathpart,-rpath,'$ORIGIN:${ORIGIN}/more'; do
    name="${v%%:*}" rest="${v#*:}"
    define="${rest%%:*}" link="${rest#*:}" soname="$name"
    if [[ "$link" == :* ]]; then soname="${link#:}" link=""; fi
    "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror ${define:+"$define"} -Wl,-z,max-page-size=16384 \
      -Wl,--build-id=none -Wl,-soname,librunpath$soname.so -o "$ASSETS/runpath/$abi/librunpath$name.so" "$HERE/runpathfixture.c" \
      ${link:+-L"$ASSETS/runpath/$abi" "-Wl,$link"}
    "$BIN/llvm-strip" --strip-unneeded "$ASSETS/runpath/$abi/librunpath$name.so"
  done
  # Data between the code that has the bytes of instructions (codedatafixture.c): .rodata in the executable segment.
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -fstack-protector-all -Wall -Werror -Wl,-z,max-page-size=16384 \
    -Wl,--build-id=none -Wl,--no-rosegment -o "$OUT/$abi/libcodedatafixture.so" "$HERE/codedatafixture.c"
  "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libcodedatafixture.so"
  # The same with a section header of data that covers the code, as a tool that hides a library's code leaves behind.
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -DOVERLAP -Wall -Werror -Wl,-z,max-page-size=16384 \
    -Wl,--build-id=none -Wl,--no-rosegment -o "$OUT/$abi/libcodedataoverlapfixture.so" "$HERE/codedatafixture.c"
  "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libcodedataoverlapfixture.so"
  python3 - "$OUT/$abi/libcodedataoverlapfixture.so" <<'PY'
import struct, sys
elf = bytearray(open(sys.argv[1], "rb").read())
at, count = struct.unpack_from("<Q", elf, 40)[0], struct.unpack_from("<H", elf, 60)[0]
sections = [(at + i * 64, *struct.unpack_from("<QQQQ", elf, at + i * 64 + 8)) for i in range(count)]
code_end = max(address + size for _, flags, address, _, size in sections if flags & 4)
header, _, address, _, _ = next(s for s in sections if s[1] & 2)
struct.pack_into("<Q", elf, header + 32, code_end - address)
open(sys.argv[1], "wb").write(elf)
PY
  # Libraries packaged as lib*.so whose DT_SONAME differs from their filename, referenced by DT_NEEDED and dlopen.
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -DDEP1 -Wl,-z,max-page-size=16384 \
    -Wl,--build-id=none -Wl,-soname,libsonamedep.so.1 -o "$OUT/$abi/libsonamedep.so" "$HERE/sonamefixture.c"
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -DDEP1DUP -Wl,-z,max-page-size=16384 \
    -Wl,--build-id=none -Wl,-soname,libsonamedep.so.1 -o "$OUT/$abi/libsonamedep_dup.so" "$HERE/sonamefixture.c"
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -DUSER1 -Wl,-z,max-page-size=16384 \
    -Wl,--build-id=none -o "$OUT/$abi/libsonameuser.so" "$HERE/sonamefixture.c" -L"$OUT/$abi" -lsonamedep
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -DDEP2 -Wl,-z,max-page-size=16384 \
    -Wl,--build-id=none -Wl,-soname,libsonamedep2.so.2 -o "$OUT/$abi/libsonamedep2.so" "$HERE/sonamefixture.c"
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -DUSER2 -Wl,-z,max-page-size=16384 \
    -Wl,--build-id=none -o "$OUT/$abi/libsonameuser2.so" "$HERE/sonamefixture.c" -L"$OUT/$abi" -lsonamedep2
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -DDEP3 -Wl,-z,max-page-size=16384 \
    -Wl,--build-id=none -Wl,-soname,libsonamedep3.so.3 -o "$OUT/$abi/libsonamedep3.so" "$HERE/sonamefixture.c"
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -DCLASH_V2 -Wl,-z,max-page-size=16384 \
    -Wl,--build-id=none -Wl,-soname,libsonameclash.so -o "$OUT/$abi/libsonameclash_v2.so" "$HERE/sonamefixture.c"
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -DCLASH -Wl,-z,max-page-size=16384 \
    -Wl,--build-id=none -Wl,-soname,libsonameclash.so -o "$OUT/$abi/libsonameclash.so" "$HERE/sonamefixture.c"
  for name in dep dep_dup user dep2 user2 dep3 clash_v2 clash; do "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libsoname$name.so"; done
  # 4 KB pages on purpose (pagefixture.c): code sharing a 16 KB page with RELRO, and with writable data (-z norelro),
  # which the loader moves on macOS.
  for v in 4k:check4k: norelro:checkNoRelro:-Wl,-z,norelro; do
    name="${v%%:*}" rest="${v#*:}"
    method="${rest%%:*}" extra="${rest#*:}"
    "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -DFIXTURE_METHOD="$method" -DFIXTURE_LIB="libpagefixture$name.so" \
      -Wl,-z,max-page-size=4096 ${extra:+"$extra"} -Wl,--build-id=none -o "$OUT/$abi/libpagefixture$name.so" "$HERE/pagefixture.c"
    "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libpagefixture$name.so"
  done
  # Moved data an adr can no longer reach (pagefixturefar.c), and C++ exceptions through a moved personality slot
  # (pagefixturecxx.cpp, libc++ linked in).
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -Wl,-z,max-page-size=4096 \
    -Wl,-z,norelro -Wl,--build-id=none -o "$OUT/$abi/libpagefixturefar.so" "$HERE/pagefixturefar.c"
  for pad in 0 4096; do
    "$BIN/clang++" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -static-libstdc++ -DTEXT_PAD=$pad \
      -Wl,-z,max-page-size=4096 -Wl,-z,norelro -Wl,--build-id=none -o "$OUT/$abi/libpagefixturecxx.so" "$HERE/pagefixturecxx.cpp"
    shares_page "$OUT/$abi/libpagefixturecxx.so" && break
  done
  # The :plugin module's own libraries (pluginfixture.c): code loaded at run time loads them from its loader's path.
  mkdir -p "$PLUGIN_OUT/$abi"
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -DPART -Wl,-z,max-page-size=16384 \
    -Wl,--build-id=none -Wl,-soname,libonloadgrand.so -o "$PLUGIN_OUT/$abi/libonloadgrand.so" "$HERE/pluginfixture.c"
  "$BIN/clang" --target="$arch-linux-android29" -O2 -fPIC -shared -Wall -Werror -Wl,-z,max-page-size=16384 \
    -Wl,--build-id=none -Wl,-soname,libpluginfixture.so -o "$PLUGIN_OUT/$abi/libpluginfixture.so" "$HERE/pluginfixture.c" \
    -L"$PLUGIN_OUT/$abi" -lonloadgrand
  for name in onloadgrand pluginfixture; do "$BIN/llvm-strip" --strip-unneeded "$PLUGIN_OUT/$abi/lib$name.so"; done
  for name in far cxx; do "$BIN/llvm-strip" --strip-unneeded "$OUT/$abi/libpagefixture$name.so"; done
  # The point of each: code and data on one 16 KB page (on arm64; x86_64's are stand-ins built the same way).
  for name in 4k norelro far cxx; do
    shares_page "$OUT/$abi/libpagefixture$name.so" || { echo "libpagefixture$name.so ($abi): no 16 KB page with code and data" >&2; exit 1; }
  done
done
echo "wrote libloaderfixture.so, libmissingfixture.so, librawfixture.so, libgofixture.so, libunwind{runtime,fixture}.so, libeglfixture.so, libcodefixture.so, libenvfixture.so, libpropfixture.so, libinotifyfixture.so, libmapsfixture.so, libfortifyfixture.so, libfposfixture.so, libfdfieldfixture.so, libstringfixture.so, libhookedjnifixture.so, libicufixture.so, libslesfixture.so, libndkthreadfixture.so, libsensorfixture.so, libpendingfixture.so, libjavapackagefixture.so, libcodedata{,overlap}fixture.so, libonload{grand,child,later1,later2,ext,extuser,parent}.so, libonloaddep{near,deep,mid,root,own}.so, libonloadresult{err,version,throws,pending}.so, libcriticalfixture.so, libdepjava{grand,child,parent,other,reg,reguser}.so, libsoname{dep,dep_dup,user,dep2,user2,dep3,clash_v2,clash}.so and libpagefixture{4k,norelro,far,cxx}.so (and the :plugin module's libpluginfixture.so, libonloadgrand.so, lib{icuuc,icui18n,ownicu}.so and librunpath{part,late,first,last,deep,needs,renamed,asks,none,user}.so in the assets) for arm64-v8a and x86_64 with NDK $(basename "$NDK")"
