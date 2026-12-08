#!/bin/sh
set -eu
die(){ printf 'build.sh: %s\n' "$*" >&2; exit 1; }
caller=$PWD; project=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd -P)
pack=${PACK:-${PACK_DEVICE:-${TMPDIR:-/tmp}/datom-maps-jolt/pack/device}}
output=${BUILD_DIR:-$project/build}; jolt=${JOLT:-jolt}; bundle=${BUNDLE_ID:-world.datom.maps.osm}
case "$pack" in /*);; *) pack="$caller/$pack";; esac
case "$output" in /*);; *) output="$caller/$output";; esac
case "$jolt" in /*|*/*);; *) jolt=$(command -v "$jolt" 2>/dev/null || printf '%s' "$jolt");; esac
dry=0; case $#:$* in 0:) ;; 1:--dry-run) dry=1;; *) die 'usage: build.sh [--dry-run]';; esac
app="$output/DatomMaps.app"
if [ "$dry" = 1 ]; then printf '%s\n' "project: $project" "Jolt: $jolt build -m datom.maps.ios-uikit-osm --boot small --opt --closed-world --no-trace --target tpb64l --target-pack $pack" "SDK: iphoneos (arm64)" "bundle: $app ($bundle)" "resources: $project/../ios/resources/places.json $project/../ios/resources/search.edn" "frameworks: Foundation UIKit CoreGraphics QuartzCore CoreLocation PhotosUI ImageIO Security AuthenticationServices"; exit 0; fi
sdk=$(xcrun --sdk iphoneos --show-sdk-path) || die 'Full Xcode with the iPhoneOS SDK is required.'
command -v "$jolt" >/dev/null || die 'Jolt not found; set JOLT=/path/to/jolt.'
for f in link-libs libkernel.a petite.boot scheme.boot scheme.h xpatch lib/libffi.a; do [ -s "$pack/$f" ] || die "target pack missing $f at $pack"; done
for f in deps.edn AppMain.m OSMMapView.m OSMMapView.h Info.plist ../ios/resources/places.json ../ios/resources/search.edn ../mobile-core/include/datom_mobile.h; do [ -s "$project/$f" ] || die "missing $project/$f"; done
case "$pack:$output:$sdk:$project" in *"'"*) die "build paths must not contain apostrophes";; esac
case "$bundle" in ''|*[!A-Za-z0-9.-]*) die 'BUNDLE_ID must contain only alphanumerics, dots and hyphens';; esac
mkdir -p "$output"; work=$(mktemp -d "$output/.datom-osm.XXXXXX"); trap 'rm -rf "$work"' EXIT
stage="$work/DatomMaps.app"; mkdir "$stage"; cp "$project/Info.plist" "$stage/Info.plist"; /usr/libexec/PlistBuddy -c "Set :CFBundleIdentifier $bundle" "$stage/Info.plist"
cp "$project/../ios/resources/places.json" "$project/../ios/resources/search.edn" "$project/../ios/resources/icons/AppIcon60x60"*".png" "$project/../ios/resources/icons/AppIcon76x76"*".png" "$project/../ios/resources/icons/AppIcon83.5x83.5"*".png" "$stage/"
minos=$(/usr/libexec/PlistBuddy -c 'Print :MinimumOSVersion' "$stage/Info.plist"); triple="arm64-apple-ios$minos"
xcrun --sdk iphoneos clang -target "$triple" -isysroot "$sdk" -fobjc-arc -fvisibility=default -Os -I"$project/../mobile-core/include" -c "$project/AppMain.m" -o "$work/AppMain.o"
xcrun --sdk iphoneos clang -target "$triple" -isysroot "$sdk" -fobjc-arc -fvisibility=default -Os -I"$project/../mobile-core/include" -c "$project/OSMMapView.m" -o "$work/OSMMapView.o"
cd "$project"
JOLT_TARGET_CC='xcrun --sdk iphoneos clang' JOLT_TARGET_ARCH_FLAG="-target $triple -isysroot '$sdk'" \
JOLT_TARGET_LINK_LIBS="'$work/AppMain.o' '$work/OSMMapView.o' -L'$pack/lib' $(tr '\r\n' '  ' < "$pack/link-libs") -Wl,-dead_strip -Wl,-export_dynamic -Wl,-no_adhoc_codesign -framework Foundation -framework UIKit -framework CoreGraphics -framework QuartzCore -framework CoreLocation -framework PhotosUI -framework ImageIO -framework Security -framework AuthenticationServices -lobjc" \
 "$jolt" build -m datom.maps.ios-uikit-osm -o "$work/DatomMaps" --boot small --opt --closed-world --no-trace --target tpb64l --target-pack "$pack"
cp "$work/DatomMaps" "$stage/DatomMaps"
chmod +x "$stage/DatomMaps"
rm -rf "$stage/DatomMaps.build"
xcrun strip -x "$stage/DatomMaps" || true
ls -lh "$stage"
du -sh "$stage"
sh "$project/ipa.sh" --check "$stage"
if [ -e "$app" ] || [ -L "$app" ]; then [ -d "$app" ] && [ ! -L "$app" ] || die "refusing to replace $app"; rm -rf "$app"; fi
mv "$stage" "$app"; printf 'Wrote unsigned iPhoneOS app: %s\n' "$app"
