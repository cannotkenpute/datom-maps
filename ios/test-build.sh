#!/bin/sh
# Verify the build plan and archive packaging without an iOS SDK.
set -eu
cd "$(dirname "$0")"
ios_dir=$(pwd -P)
work=$(mktemp -d "${TMPDIR:-/tmp}/datom-maps-test.XXXXXX")
trap 'rm -rf "$work"' EXIT
build_plan=$(cd "$work" && sh "$ios_dir/build.sh" --dry-run)
for value in "$ios_dir" 'datom.maps.ios' 'tpb64l' 'iphoneos' 'places.json' 'search.edn'; do
    printf '%s\n' "$build_plan" | grep -Fq "$value" || { echo "Missing from build plan: $value" >&2; exit 1; }
done

app="$work/Fixture Maps.app"
mkdir "$app"
cat > "$app/Info.plist" <<'PLIST'
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
<key>CFBundleExecutable</key><string>Fixture</string>
<key>CFBundlePackageType</key><string>APPL</string>
</dict></plist>
PLIST
printf '[]\n' > "$app/places.json"
printf '{}\n' > "$app/search.edn"
printf '.globl _main\n.p2align 2\n_main:\n mov w0, #0\n ret\n' > "$work/main.s"
xcrun clang -target arm64-apple-ios15.0 -isysroot / -c "$work/main.s" -o "$work/main.o"
xcrun ld -arch arm64 -platform_version ios 15.0 17.0 -no_adhoc_codesign -o "$app/Fixture" "$work/main.o"
sh ./ipa.sh "$app" "$work/Fixture.ipa"
unzip -tq "$work/Fixture.ipa"
unzip -q "$work/Fixture.ipa" -d "$work/unpacked"
unpacked="$work/unpacked/Payload/Fixture Maps.app"
[ -x "$unpacked/Fixture" ]
for f in Fixture Info.plist places.json search.edn; do cmp "$app/$f" "$unpacked/$f"; done

# Repackaging must not accidentally drop verification or accept a signed app.
codesign -s - "$app/Fixture"
if sh ./ipa.sh "$app" "$work/Signed.ipa" || [ -e "$work/Signed.ipa" ]; then
    echo 'Signed fixture was not rejected' >&2
    exit 1
fi

# Matching CPU alone is insufficient: reject both arm64 simulator and macOS.
for platform in ios-simulator macos; do
    case "$platform" in
        ios-simulator) triple=arm64-apple-ios15.0-simulator ;;
        macos) triple=arm64-apple-macos15.0 ;;
    esac
    xcrun clang -target "$triple" -isysroot / -c "$work/main.s" -o "$work/other.o"
    xcrun ld -arch arm64 -platform_version "$platform" 15.0 17.0 -no_adhoc_codesign -o "$app/Fixture" "$work/other.o"
    if sh ./ipa.sh "$app" "$work/$platform.ipa" || [ -e "$work/$platform.ipa" ]; then
        echo "$platform fixture was not rejected" >&2
        exit 1
    fi
done
printf '%s\n' 'Build plan and unsigned IPA fixture passed.'
