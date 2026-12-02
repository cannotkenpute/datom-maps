#!/bin/sh
# Package an unsigned iPhoneOS app without Xcode export or signing credentials.
# Usage: sh ios/ipa.sh [APP_PATH [IPA_PATH]]
set -eu

die() { printf 'ipa.sh: %s\n' "$*" >&2; exit 1; }
ios_dir=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd -P)
out=${BUILD_DIR:-$ios_dir/build}
# Required bundle resources, space-separated. Empty means none (e.g. the
# WebView shell has no bundled data). Unset falls back to the native app set.
if [ "${IPA_RESOURCES+x}" = x ]; then
    required=$IPA_RESOURCES
else
    required='places.json search.edn'
fi
check_only=0
if [ "${1:-}" = --check ]; then
    [ $# -eq 2 ] || die 'usage: ipa.sh --check APP_PATH'
    check_only=1
    shift
fi
[ $# -le 2 ] || die 'usage: ipa.sh [APP_PATH [IPA_PATH]]'
app=${1:-$out/DatomMaps.app}
ipa=${2:-$out/DatomMaps-unsigned.ipa}
case "$app" in /*) ;; *) app="$PWD/$app" ;; esac
case "$ipa" in /*) ;; *) ipa="$PWD/$ipa" ;; esac
case "$app" in *.app) ;; *) die 'app path must end in .app' ;; esac
[ -d "$app" ] && [ ! -L "$app" ] || die "app bundle not found or is a symlink: $app"
app=$(CDPATH='' cd -- "$app" && pwd -P)
plist="$app/Info.plist"
plutil -lint "$plist" >/dev/null || die "invalid $plist"
[ "$(/usr/libexec/PlistBuddy -c 'Print :CFBundlePackageType' "$plist")" = APPL ] || die 'bundle is not an application'
name=$(/usr/libexec/PlistBuddy -c 'Print :CFBundleExecutable' "$plist") || die 'CFBundleExecutable missing'
case "$name" in ''|.|..|*/*) die 'invalid CFBundleExecutable' ;; esac
binary="$app/$name"
[ -f "$binary" ] && [ -x "$binary" ] && [ ! -L "$binary" ] || die "missing regular executable: $binary"
[ "$(xcrun lipo -archs "$binary")" = arm64 ] || die 'expected a thin arm64 executable'
platforms=$(xcrun vtool -show-build "$binary" | awk '$1 == "platform" { print $2 }')
case "$platforms" in IOS|2) ;; *) die "expected iPhoneOS device platform, got: $platforms" ;; esac
headers=$(xcrun otool -hv "$binary")
case "$headers" in *' EXECUTE '*) ;; *) die 'expected a Mach-O executable' ;; esac
commands=$(xcrun otool -l "$binary")
case "$commands" in *LC_CODE_SIGNATURE*) die 'executable is signed' ;; esac
for f in _CodeSignature embedded.mobileprovision; do
    [ ! -e "$app/$f" ] && [ ! -L "$app/$f" ] || die "unexpected signing data: $f"
done
for f in $required; do
    [ -s "$app/$f" ] && [ ! -L "$app/$f" ] || die "missing bundle resource: $f"
done
[ "$check_only" = 0 ] || exit 0

case "$ipa" in *.ipa) ;; *) die 'output path must end in .ipa' ;; esac
parent=$(dirname -- "$ipa")
mkdir -p "$parent"
parent=$(CDPATH='' cd -- "$parent" && pwd -P)
case "$parent/" in "$app/"*) die 'output must be outside the app' ;; esac
ipa="$parent/$(basename -- "$ipa")"
[ ! -d "$ipa" ] || die 'IPA output is a directory'
work=$(mktemp -d "$parent/.datom-ipa.XXXXXX")
trap 'rm -rf "$work"' EXIT
mkdir "$work/Payload"
cp -pR "$app" "$work/Payload/"
(cd "$work" && /usr/bin/zip -qry -X archive.ipa Payload)
/usr/bin/unzip -tq "$work/archive.ipa" >/dev/null
mv -f "$work/archive.ipa" "$ipa"
printf 'Wrote unsigned IPA: %s\n' "$ipa"
