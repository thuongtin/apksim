#!/bin/bash
# Builds the translator's test into $1 (outside the checkout). NDK: $ANDROID_NDK, or the newest installed one.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd); out=$1; mkdir -p "$out"
ndk=${ANDROID_NDK:-$(ls -d "$HOME"/Library/Android/sdk/ndk/* | sort -V | tail -1)}
"$ndk"/toolchains/llvm/prebuilt/darwin-x86_64/bin/aarch64-linux-android29-clang -O2 -shared -fPIC -Wall -ffixed-x18 -fstack-protector-strong \
  -Wl,-z,max-page-size=16384 -Wl,--hash-style=sysv -Wl,--pack-dyn-relocs=none -o "$out/guest.so" "$here/guest.c"
clang -O2 -g -Wall -Wno-unused-parameter \
  -fsanitize=array-bounds -fsanitize-trap=array-bounds -o "$out/host" "$here/host.c" "$here/../../native/dbt.c"
