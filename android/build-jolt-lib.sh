#!/bin/sh
set -eu
here=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd -P)
root=$(CDPATH='' cd -- "$here/.." && pwd -P)
jolt=${JOLT:-jolt}
abi=${ANDROID_ABI:-arm64-v8a}
target=${JOLT_TARGET:-tarm64le}
api=${ANDROID_API:-26}
out=${OUTPUT_DIR:-$here/app/src/main/jniLibs/$abi}
mkdir -p "$out"

if [ -z "${JOLT_TARGET_PACK:-}" ]; then
  echo "Set JOLT_TARGET_PACK to a Chez/Jolt target pack built for $target (including scheme.h, libkernel.a, and link-libs)." >&2
  exit 2
fi
for f in scheme.h libkernel.a petite.boot scheme.boot xpatch link-libs; do
  if [ ! -s "$JOLT_TARGET_PACK/$f" ]; then
    echo "Target pack missing $f at $JOLT_TARGET_PACK" >&2
    exit 2
  fi
done

ndk=${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}
if [ -z "$ndk" ]; then
  echo "Set ANDROID_NDK_HOME or ANDROID_NDK_ROOT" >&2
  exit 2
fi
toolchain=$(find "$ndk/toolchains/llvm/prebuilt" -maxdepth 1 -mindepth 1 -type d | head -n 1)
if [ -z "$toolchain" ] || [ ! -x "$toolchain/bin/aarch64-linux-android${api}-clang" ]; then
  echo "Android NDK clang toolchain not found under $ndk/toolchains/llvm/prebuilt" >&2
  exit 2
fi

work=$(mktemp -d "${TMPDIR:-/tmp}/datom-jolt-android.XXXXXX")
trap 'rm -rf "$work"' EXIT INT TERM
tmp_lib="$work/libdatom_mobile.so"

cd "$root/mobile-core"
JOLT_TARGET_CC="$toolchain/bin/aarch64-linux-android${api}-clang" \
JOLT_TARGET_LINK_LIBS="-L$JOLT_TARGET_PACK/lib $(tr '\r\n' '  ' < "$JOLT_TARGET_PACK/link-libs")" \
  "$jolt" build -m datom.maps.mobile.ffi --library --boot small --opt --no-trace \
    -o "$tmp_lib" --target "$target" --target-pack "$JOLT_TARGET_PACK"

readelf_bin="$toolchain/bin/llvm-readelf"
nm_bin="$toolchain/bin/llvm-nm"
if ! "$readelf_bin" -d "$tmp_lib" | grep -q 'Shared library: \[libc\.so\]'; then
  echo "$tmp_lib does not depend on Bionic libc.so" >&2
  "$readelf_bin" -d "$tmp_lib" | grep 'Shared library' >&2 || true
  exit 1
fi
for sym in jolt_library_init jolt_lookup; do
  if ! "$nm_bin" --dynamic --defined-only "$tmp_lib" | grep -q " $sym\$"; then
    echo "$tmp_lib does not export $sym" >&2
    exit 1
  fi
done

cp "$tmp_lib" "$out/libdatom_mobile.so"
chmod 755 "$out/libdatom_mobile.so"
ls -lh "$out/libdatom_mobile.so"
