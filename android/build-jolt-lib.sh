#!/bin/sh
set -eu
here=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd -P)
root=$(CDPATH='' cd -- "$here/.." && pwd -P)
jolt=${JOLT:-jolt}
abi=${ANDROID_ABI:-arm64-v8a}
target=${JOLT_TARGET:-tarm64le}
out=${OUTPUT_DIR:-$here/app/src/main/jniLibs/$abi}
mkdir -p "$out"
if [ -z "${JOLT_TARGET_PACK:-}" ]; then
  echo "Set JOLT_TARGET_PACK to a Chez/Jolt target pack built for $target (including scheme.h, libkernel.a, and libffi.a)." >&2
  exit 2
fi
cd "$root/mobile-core"
toolchain="${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME}/toolchains/llvm/prebuilt/linux-x86_64"
JOLT_TARGET_CC="$toolchain/bin/clang" \
JOLT_TARGET_ARCH_FLAG="--target=aarch64-linux-android26 --sysroot=$toolchain/sysroot" \
  "$jolt" build -m datom.maps.mobile.ffi --library -o "$out/libdatom_mobile.so" --target "$target" --target-pack "$JOLT_TARGET_PACK"
