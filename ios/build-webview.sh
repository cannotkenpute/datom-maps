#!/bin/sh
# Build a standalone, unsigned WebView app loading the live datom.maps backend.
# Requires full Xcode. Usage: BUNDLE_ID=... sh ios/build-webview.sh [--dry-run]
set -eu

die() { printf 'build-webview.sh: %s\n' "$*" >&2; exit 1; }
caller=$PWD
ios_dir=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd -P)
output=${BUILD_DIR:-$ios_dir/build-webview}
bundle_id=${BUNDLE_ID:-world.datom.maps}
app="$output/DatomMaps.app"
dry_run=${DRY_RUN:-0}
case $#:$* in 0:) ;; 1:--dry-run) dry_run=1 ;; *) die 'usage: build-webview.sh [--dry-run]' ;; esac
case "$output" in /*) ;; *) output="$caller/$output" ;; esac

if [ "$dry_run" = 1 ]; then
    printf '%s\n' "project: $ios_dir" "SDK: iphoneos (arm64)" \
        "bundle: $app ($bundle_id)" "entry: WebViewApp.m -> DatomMaps"
    exit 0
fi

sdk=$(xcrun --sdk iphoneos --show-sdk-path) || die 'Full Xcode with the iPhoneOS SDK is required; select it with xcode-select or DEVELOPER_DIR.'
for f in WebViewApp.m Info-WebView.plist; do
    [ -s "$ios_dir/$f" ] || die "missing $ios_dir/$f"
done
case "$ios_dir:$output:$sdk" in *"'"*) die 'build paths must not contain apostrophes' ;; esac
mkdir -p "$output"
work=$(mktemp -d "$output/.datom-webview.XXXXXX")
trap 'rm -rf "$work"' EXIT
stage="$work/DatomMaps.app"
mkdir "$stage"
cp "$ios_dir/Info-WebView.plist" "$stage/Info.plist"
plist="$stage/Info.plist"
case "$bundle_id" in ''|*[!A-Za-z0-9.-]*) die 'BUNDLE_ID must contain only alphanumerics, dots and hyphens' ;; esac
/usr/libexec/PlistBuddy -c "Set :CFBundleIdentifier $bundle_id" "$plist"
minos=$(/usr/libexec/PlistBuddy -c 'Print :MinimumOSVersion' "$plist")
case "$minos" in ''|*[!0-9.]*) die 'invalid MinimumOSVersion in Info.plist' ;; esac
triple="arm64-apple-ios$minos"
plutil -lint "$plist"

# Link the app directly and suppress the linker's automatic ad-hoc signature
# so ipa.sh accepts it as unsigned.
xcrun --sdk iphoneos clang -target "$triple" -isysroot "$sdk" -fobjc-arc -O2 \
    -framework UIKit -framework WebKit -framework Foundation \
    -Wl,-no_adhoc_codesign \
    "$ios_dir/WebViewApp.m" -o "$stage/DatomMaps"

IPA_RESOURCES='' sh "$ios_dir/ipa.sh" --check "$stage"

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
printf 'Wrote unsigned iPhoneOS WebView app: %s\n' "$app"
