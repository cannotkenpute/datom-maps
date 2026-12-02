# datom.maps for iPhone

This is the native iOS port of the map/search slice, not the Python web server in a shell. UIKit and MapKit render the app; a statically linked Jolt executable loads the bundled index once and returns exact place IDs to the UI. Search does not need a server. Apple Maps basemap imagery can require network access. Wallet, submissions, and web deep links are not ported in this slice.

## Catalog

The checked-in `resources/` directory contains a public place projection, not the raw datom export or private contribution/wallet stores. Refresh both files together from the repository root:

```sh
python3 -m ios.catalog --places ../chinatown-maps-data/webapp/places.json --snapshot current-datoms.json
```

The source is read-only; hours are projected from the most recent non-retracted datom for each exact ID. The snapshot flag is optional if publishing a catalog that doesn't use projected hours. The app does not collect or store location: it asks for When In Use access only from the location control, and search remains available if the system denies access.

## Verification before sideloading

1. Run `python3 -m unittest test_ios_catalog`, `(cd ios && jolt test-search.clj)`, and `sh ios/smoke-host.sh` (or set `JOLT_BIN` for the last command). The host smoke is real compiled Jolt and C, but **does not** validate iOS runtime behavior.
2. In GitHub, run **Build unsigned iPhone IPA** from the Actions tab. The workflow tests the host bridge, builds the Chez/Jolt iPhoneOS target pack, links the native app, and uploads `datom-maps-unsigned-iphone`. It needs no signing secrets. For a local device build with full Xcode and a compatible pack, run `PACK=/path/to/pack/device sh ios/build.sh` followed by `sh ios/ipa.sh`.
3. Download the unsigned IPA artifact. Use your local signing tool and Apple account to sign/provision it for your device; do not upload your signing credentials to GitHub. A local IPA is an archive, not proof that an app installs.
4. On a physical iPhone, verify launch, a search for “noodles,” selecting a result, and the location control with both permission granted and denied. This is also the test of the Jolt/C bridge on iOS, independently of macOS smoke results.
