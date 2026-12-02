#!/bin/sh
# Exercise the same Jolt entry point and C ABI on a macOS host.
set -eu
here=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
work=$(mktemp -d "${TMPDIR:-/tmp}/datom-maps-bridge.XXXXXX")
trap 'rm -rf "$work"' EXIT
jolt=${JOLT_BIN:-jolt}
cc -c "$here/bridge-smoke.c" -o "$work/bridge.o"
ar rcs "$work/libbridge.a" "$work/bridge.o"
cp -R "$here/src" "$work/src"
cp -R "$here/resources" "$work/resources"
printf '{:paths ["src"] :jolt/native [{:name "bridge" :static {:archive "%s/libbridge.a"}}]}\n' "$work" > "$work/deps.edn"
cd "$work"
"$jolt" build -m datom.maps.ios --signable -o datom-bridge
./datom-bridge
