#!/bin/bash
# Compiles native/msun, Android's long double functions, into the static library $1 (build-native.sh links it into
# libelfloader). Android's long double on arm64 is an IEEE quad in one vector register; macOS's is a double, and Apple's
# compilers have no other for it. So each file is compiled twice: for Android's kind of target into LLVM's own code,
# where the type is spelled out (fp128), and that for macOS. Both keep a quad in q0 to q7 and at 16 bytes on the stack.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
export OUT="$1" M="$ROOT/native/msun"
export TMP_MSUN="$(mktemp -d)"; trap 'rm -rf "$TMP_MSUN"' EXIT
one() {
  local o="$TMP_MSUN/$(basename "$(dirname "$1")")-$(basename "$1" .c)" flags=()
  case "$1" in
    */builtins/*) flags=(-DCRT_HAS_128BIT) ;;
    *) flags=(-include "$M/include/quad_names.h" -I "$M/src" -I "$M/ld128") ;;
  esac
  clang -target aarch64-linux-gnu -ffreestanding -nostdlibinc -O2 -w -fno-math-errno -fvisibility=hidden "${flags[@]}" -I "$M/include" -I "$M" \
    -S -emit-llvm -o "$o.ll" "$1"
  clang -target arm64-apple-macos13 -O2 -Wno-override-module -x ir -c -o "$o.o" "$o.ll"
}
export -f one
# s_lrint.c is no file of its own: s_lrintl.c includes it.
find "$M" -name '*.c' ! -name s_lrint.c | sort | xargs -P 8 -I{} bash -euc 'one "$1"' _ {}
rm -f "$OUT"
libtool -static -no_warning_for_no_symbols -o "$OUT" "$TMP_MSUN"/*.o
