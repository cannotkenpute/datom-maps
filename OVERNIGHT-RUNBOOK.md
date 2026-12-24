# Overnight datom.maps native port — round runbook

Each 15-minute round works autonomously in this checkout. No chat context is carried between rounds; this file is the only standing instruction.

## Where you work

- Repo checkout: `/Users/kingkendrew/Downloads/datom-maps-overnight-20261203`
- Branch: `overnight/datom-maps-20261203` (already pushed to `origin`)
- Push target: `origin overnight/datom-maps-20261203`

## Goal

Continue the native Android port toward web-mobile feature/UI parity, and add iOS + Android optimizations. The web mobile app is the reference (serve.py at `/maps/`, Explore/You/Contribute bottom nav, floating search + category chips, half-screen place sheet with rating/photos/reviews/details). No WebView; Jolt stays compiled on-device. UIKit/SwiftUI (iOS) and MapLibre+Android widgets (Android) are thin platform adapters only.

## Current state (do not redo)

- **Android Jolt core (verified):** `android/native/jolt/src/datom/maps/android_core.clj` — `start`/`event`, offline catalog, Unicode search, category grouping, viewport pins, selection, transactional errors. Exports `datom_start`/`datom_event`/`datom_event_free`. Tests pass (46 assertions) via `android/native/jolt/test/datom/maps/android_core_test.clj`. ABI contract in `android/native/jolt/test/abi_smoke.c`.
- **Android UI (bridge wired; resources still pending):** `android/native/app/src/main/java/world/datom/maps/MapsActivity.java` — MapLibre 11.11.0 + OSM raster, Explore/search/chips/sheet/You/Contribute. `NativeCore.java`, `native_core.c`, and `CMakeLists.txt` provide the static synchronized JNI facade, C-string copy/free bridge, and Jolt library linkage. Tab drawables/resources (`ic_explore`, `ic_person`, `ic_contribute`, strings, theme) are still pending.
- **Android scaffold:** `android/native/settings.gradle`, `app/build.gradle` (minSdk 26, arm64-v8a, NDK 28.2.13676358), `app/src/main/AndroidManifest.xml`.
- **iOS OSM basemap (verified):** `ios/src/datom/maps/basemap.clj` + wiring in `ios.clj` + `DMStreetTiles` in `NativeMap.m`. Test `ios/src/datom/maps/test_basemap.clj` passes.
- **Contract:** `android/NATIVE_CONTRACT.md` and `android/PORT_SPEC.md` (acceptance gates + file ownership). The `%` Clojure gate in `ios/PORT_SPEC.md` is separate from feature parity.

## Round protocol

1. `git pull --ff-only` then `git log --oneline -8` to see what prior rounds did.
2. Pick ONE coherent increment from the priority list below; do not start a second while the first is half-done.
3. Implement, then verify. Available local verification (no Android SDK on this Mac):
   - Jolt: `~/.hermes/cache/scratch/jolt-probe-0832/jolt-v0.8.32-aarch64-macos/jolt -M -m datom.maps.android-core-test` (run from `android/native/jolt/`).
   - iOS host smoke: `JOLT_BIN=~/.hermes/cache/scratch/jolt-probe-0832/jolt-v0.8.32-aarch64-macos/jolt sh ios/smoke-host.sh` and `... jolt -M -m datom.maps.test-basemap` (from `ios/`).
   - Static checks: `git diff --check`; `python3 -c "import xml.etree.ElementTree as E; E.parse('<manifest xml>')"` for any XML you edit; eyeball Java for missing imports/braces.
4. Commit every coherent change immediately with a descriptive message (author `-c user.name="overnight" -c user.email="overnight@datom.maps"`), then `git push origin overnight/datom-maps-20261203`. Never `git add -A`; add only your paths. Never merge, rebase, or touch other branches.
5. Report in your final message: increment done, files changed, exact verification output, what is left unverified.

## Priority list (top first)

1. **DONE — Wire the Android native bridge** (unblocks the APK): `NativeCore.java` JNI wrapper (calls `datom_start`/`datom_event`/`datom_event_free`, copies the returned C string immediately to Java and releases it), the JNI C shim under `android/native/app/src/main/cpp/` (JNIEXPORTs that forward to the Jolt library symbols), and `CMakeLists.txt` linking the Jolt Android target-pack library. Verified by commits `1925ab5` and `8d2e4b4`.
2. **DONE — Add missing Android resources** so it compiles: `strings.xml`, a Material-free theme, and vector drawables `ic_explore`, `ic_person`, `ic_contribute`. Verified by commit `66ea510`.
3. **DONE — Add a CI workflow** for the native app (branch `overnight/datom-maps-20261203`), modeled on `.github/workflows/android-native.yml`: install SDK, download the Jolt x86_64-linux release for host compile + `jolt-v0.8.32-aarch64-android.tar.gz` target pack, build the Jolt shared library for `tarm64le`/API 26, then `gradle assembleDebug`, verify `apksigner` + `aapt` (package `world.datom.maps`, ABI `arm64-v8a`) + `readelf` AArch64, upload the APK artifact. See `.github/workflows/android-native-port.yml`.
4. **DONE — Android parity increment:** `MapsActivity` wires search/category/select/dismiss/nav/viewport to `NativeCore`, renders results/pins/selected/categories from Jolt responses, supports pin/result tap-to-select and the place sheet, and routes share-link generation through Jolt before opening the Android chooser. Verified in the current implementation (`MapsActivity.java`); continue to regression-check with the Android core Jolt tests and iOS host smoke.
5. **NEXT — Core refinements:** match web search/category ordering exactly; share event already returns the canonical `/maps/mobile/{id}` path and is covered by core tests; add/expand ordering tests.
6. **iOS/Android optimizations:** OSM tile caching/retry tuning, pin clustering, and category-chip lazy rendering; keep them additive and tested.

## Hard rules

- No production writes, no real payments, no Sol deploy, no deleting files, no `git add -A`, no force-push.
- Android SDK is absent locally: do not claim an APK built/launched; the CI workflow (step 3) is the only place the APK is built until one is installed on a device.
- If a round's verification fails, commit the fix for the failure (not unrelated work) and report it; never soften a test to turn it green.
- If `git pull` conflicts (only the user or another agent should have pushed), stop, commit nothing over the conflict, and report the conflict exactly.

## Report shape (every round)

`increment:` one line · `files:` paths · `verification:` exact command output · `unverified:` honest list · `next:` suggested next increment.
