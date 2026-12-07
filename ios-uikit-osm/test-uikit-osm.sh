#!/bin/sh
set -eu
project=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd -P)
# Build the forbidden framework token without including it in this checker's source text.
token='Map''Kit'
if grep -rnEi --exclude=test-uikit-osm.sh "$token|MKMapView|MKTileOverlay|MKAnnotation|MKCoordinate" "$project"; then echo 'UIKit OSM check failed: forbidden mapping API reference found' >&2; exit 1; fi
grep -Fq '"../mobile-core/src"' "$project/deps.edn"
grep -Fq '"../ios/resources"' "$project/deps.edn"
grep -Fq 'datom.maps.mobile.ffi' "$project/src/datom/maps/ios_uikit_osm.clj"
sh "$project/build.sh" --dry-run >/dev/null
echo 'UIKit OSM checks passed.'
