#!/bin/sh
# Build a standalone, unsigned device app. Requires full Xcode, a host Jolt,
# and a compatible iPhoneOS tpb64l target pack (e.g. raylib-ios tools/ios/pack.sh).
# Usage: JOLT=/path/to/jolt PACK=/path/to/pack/device sh ios/build.sh [--dry-run]
set -eu

die() { printf 'build.sh: %s\n' "$*" >&2; exit 1; }
caller=$PWD
ios_dir=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd -P)
pack=${PACK:-${PACK_DEVICE:-${TMPDIR:-/tmp}/datom-maps-jolt/pack/device}}
output=${BUILD_DIR:-$ios_dir/build}
jolt=${JOLT:-jolt}
bundle_id=${BUNDLE_ID:-world.datom.maps}
case "$pack" in /*) ;; *) pack="$caller/$pack" ;; esac
case "$output" in /*) ;; *) output="$caller/$output" ;; esac
case "$jolt" in /*) ;; */*) jolt="$caller/$jolt" ;; esac
app="$output/DatomMaps.app"
dry_run=${DRY_RUN:-0}
case $#:$* in 0:) ;; 1:--dry-run) dry_run=1 ;; *) die 'usage: build.sh [--dry-run]' ;; esac
if [ "$dry_run" = 1 ]; then
    printf '%s\n' "project: $ios_dir" "Jolt: $jolt build -m datom.maps.ios --target tpb64l --target-pack $pack" \
        "SDK: iphoneos (arm64)" "bundle: $app ($bundle_id)" \
        "resources: $ios_dir/resources/places.json $ios_dir/resources/search.edn"
    exit 0
fi

sdk=$(xcrun --sdk iphoneos --show-sdk-path) || die 'Full Xcode with the iPhoneOS SDK is required; select it with xcode-select or DEVELOPER_DIR.'
command -v "$jolt" >/dev/null || die 'Jolt not found; set JOLT=/path/to/jolt or put it on PATH.'
for f in link-libs libkernel.a petite.boot scheme.boot scheme.h xpatch lib/libffi.a; do
    [ -s "$pack/$f" ] || die "target pack missing $f at $pack; set PACK to the raylib-ios tpb64l device pack (not sim)."
done
link_libs=$(tr '\r\n' '  ' < "$pack/link-libs")
for f in deps.edn NativeMap.m Info.plist resources/places.json resources/search.edn; do
    [ -s "$ios_dir/$f" ] || die "missing $ios_dir/$f"
done

# Jolt interpolates target flags into a shell command and single-quotes its
# internally generated paths. Preserve spaces and reject paths it cannot quote.
case "$pack:$output:$sdk:$ios_dir" in *"'"*) die 'build paths must not contain apostrophes' ;; esac
mkdir -p "$output"
work=$(mktemp -d "$output/.datom-maps.XXXXXX")
trap 'rm -rf "$work"' EXIT
stage="$work/DatomMaps.app"
mkdir "$stage"
cp "$ios_dir/Info.plist" "$stage/Info.plist"
plist="$stage/Info.plist"
/usr/libexec/PlistBuddy -c 'Set :CFBundleExecutable DatomMaps' "$plist"
case "$bundle_id" in ''|*[!A-Za-z0-9.-]*) die 'BUNDLE_ID must contain only alphanumerics, dots and hyphens' ;; esac
/usr/libexec/PlistBuddy -c "Set :CFBundleIdentifier $bundle_id" "$plist"
minos=$(/usr/libexec/PlistBuddy -c 'Print :MinimumOSVersion' "$plist")
case "$minos" in ''|*[!0-9.]*) die 'invalid MinimumOSVersion in Info.plist' ;; esac
triple="arm64-apple-ios$minos"
plutil -lint "$plist"
cp "$ios_dir/resources/places.json" "$ios_dir/resources/search.edn" "$stage/"

for adapter in NativeMap NativeContributions NativeWallet; do
    xcrun --sdk iphoneos clang -target "$triple" -isysroot "$sdk" -fobjc-arc -fvisibility=default \
        -O2 -c "$ios_dir/$adapter.m" -o "$work/$adapter.o"
done
# Link the object directly (not a lazy archive), and export symbols for Jolt's
# dlsym lookups. Suppress the linker's automatic ad-hoc signature.
cd "$ios_dir"
JOLT_TARGET_CC='xcrun --sdk iphoneos clang' \
JOLT_TARGET_ARCH_FLAG="-target $triple -isysroot '$sdk'" \
JOLT_TARGET_LINK_LIBS="'$work/NativeMap.o' '$work/NativeContributions.o' '$work/NativeWallet.o' -L'$pack/lib' $link_libs -Wl,-export_dynamic -Wl,-no_adhoc_codesign -framework Foundation -framework UIKit -framework MapKit -framework CoreLocation -framework PhotosUI -framework ImageIO -framework CoreGraphics -framework Security -lobjc" \
    "$jolt" build -m datom.maps.ios -o "$stage/DatomMaps" --target tpb64l --target-pack "$pack"
rm -rf "$stage/DatomMaps.build"
sh "$ios_dir/ipa.sh" --check "$stage"
if [ -e "$app" ] || [ -L "$app" ]; then
    [ -d "$app" ] && [ ! -L "$app" ] || die "refusing to replace $app"
    mv "$app" "$work/previous.app"
    if ! mv "$stage" "$app"; then
        mv "$work/previous.app" "$app"
        die "could not replace $app"
    fi
else
    mv "$stage" "$app"
fi
printf 'Wrote unsigned iPhoneOS app: %s\n' "$app"
