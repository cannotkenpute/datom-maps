#!/bin/sh
set -eu
cd "$(dirname "$0")"
JOLT="${JOLT:-/Users/kingkendrew/.local/bin/jolt}"
"$JOLT" run -m datom.maps.mobile.core-test
"$JOLT" build -m datom.maps.mobile.ffi --library -o /tmp/libdatom_mobile_test.dylib
