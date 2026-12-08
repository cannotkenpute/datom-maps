#!/bin/sh
set -eu
project=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd -P); out=${BUILD_DIR:-$project/build}
if [ "${1:-}" = --check ]; then
    [ $# -eq 2 ] || { echo 'usage: ipa.sh --check APP_PATH' >&2; exit 1; }
    app=$2; case "$app" in /*);; *) app="$PWD/$app";; esac
    [ -d "$app" ] && [ -s "$app/Info.plist" ] && [ -x "$app/DatomMaps" ] && [ -s "$app/places.json" ] && [ -s "$app/search.edn" ]
    exit
fi
app=${1:-$out/DatomMaps.app}; ipa=${2:-$out/DatomMaps-unsigned.ipa}
case "$app" in /*);; *) app="$PWD/$app";; esac; case "$ipa" in /*);; *) ipa="$PWD/$ipa";; esac
[ -d "$app" ] || { echo "ipa.sh: app bundle missing: $app" >&2; exit 1; }; [ -s "$app/Info.plist" ] || { echo 'ipa.sh: missing Info.plist' >&2; exit 1; }
mkdir -p "$(dirname -- "$ipa")"; work=$(mktemp -d "$(dirname -- "$ipa")/.datom-osm-ipa.XXXXXX"); trap 'rm -rf "$work"' EXIT; mkdir "$work/Payload"; cp -pR "$app" "$work/Payload/"; (cd "$work" && /usr/bin/zip -qry9 -X archive.ipa Payload); mv -f "$work/archive.ipa" "$ipa"; ls -lh "$ipa"; printf 'Wrote unsigned IPA: %s\n' "$ipa"
