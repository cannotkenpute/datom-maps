#!/bin/sh
# Compile and exercise the real Jolt callback ABI against an offline C fixture.
set -eu
here=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
work=$(mktemp -d "${TMPDIR:-/tmp}/native-contributions.XXXXXX")
trap 'rm -rf "$work"' EXIT
jolt=${JOLT_BIN:-jolt}
mkdir -p "$work/src/datom/maps"
cp "$here/src/datom/maps/native_contributions.clj" "$here/src/datom/maps/contribution_policy.clj" "$work/src/datom/maps/"
cat > "$work/src/datom/maps/contribution_smoke.clj" <<'CLJ'
(ns datom.maps.contribution-smoke
  (:require [datom.maps.native-contributions :as native]
            [jolt.ffi :as ffi]))
(ffi/defcfn exercise "exercise_native_contributions" [] :void)
(defn -main [& _] (native/install!) (exercise))
CLJ
printf '%s\n' '[{"id":"a+ 福&"}]' > "$work/places.json"
cat > "$work/stub.c" <<'C'
#include <assert.h>
#include <stdio.h>
#include <string.h>
static void (*handler)(const char *, const char *);
static char view[4096];
const char *datom_maps_contributions_catalog_path(void) { return "places.json"; }
void datom_maps_set_contributions_handler(void (*cb)(const char *, const char *)) { handler = cb; }
void datom_maps_contributions_view(const char *json) {
    int bytes = snprintf(view, sizeof view, "%s", json);
    assert(bytes > 0 && (size_t)bytes < sizeof view);
}
static void event(const char *name, const char *payload, const char *expected) {
    view[0] = 0;
    handler(name, payload);
    if (!strstr(view, expected)) fprintf(stderr, "%s: expected %s from %s\n", name, expected, view);
    assert(strstr(view, expected));
}
void exercise_native_contributions(void) {
    assert(handler);
    event("open", "{\"place\":\"a+ 福&\",\"available\":false}", "\"phase\":\"unavailable\"");
    event("open", "{\"place\":\"a+ 福&\",\"available\":true}", "\"method\":\"GET\"");
    event("response", "{\"id\":1,\"status\":200,\"body\":{\"reviews\":[],\"photos\":[],\"count\":0,\"average\":null}}", "\"phase\":\"ready\"");
    event("submit", "{\"text\":\"not a rating\"}", "\"request\":null");
    event("submit", "{\"stars\":5,\"text\":\"  好吃  \"}", "\"method\":\"POST\"");
    assert(strstr(view, "\"stars\":5"));
    event("response", "{\"id\":2,\"status\":201,\"body\":{\"id\":\"stub-receipt\",\"status\":\"pending\"}}", "\"receipt\":\"stub-receipt\"");
    event("close", "{}", "\"phase\":\"closed\"");
    puts("Compiled Jolt native contributions callback ABI passed (offline fixture)");
}
C
cc -c "$work/stub.c" -o "$work/stub.o"
ar rcs "$work/libstub.a" "$work/stub.o"
printf '{:paths ["src"] :jolt/native [{:name "stub" :static {:archive "%s/libstub.a"}}]}\n' "$work" > "$work/deps.edn"
cd "$work"
"$jolt" build -m datom.maps.contribution-smoke --signable -o smoke
./smoke
