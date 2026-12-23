# Datom Maps — Native Swift iOS App

SwiftUI + OpenStreetMap client for [datom.maps](https://map.datom.world). This
is the native Swift port matching the Web app's UI look and feature set (zero
Apple MapKit), distinct from the Objective-C prototypes under `ios/`
(Jolt-in-a-shell) and `ios-uikit-osm/` (UIKit + OSM).

The single source of truth for the API contract and app architecture is
[`API_REFERENCE.md`](API_REFERENCE.md) — read that first. This README covers the
developer workflow, the build/run path, the API surface, and the IPA packaging
rules.

> **Status note:** this project is defined by `API_REFERENCE.md` first. The
> Swift sources and `project.yml` are authored from that contract; when in
> doubt about any endpoint shape, field name, or architecture decision, the
> reference wins.

---

## Architecture

- **UI & Map:** SwiftUI matching the Web app's design tokens and layout (top bar
  with `◈ datom.maps`, search dropdown, gold Curated toggle, category pills,
  floating Layers/Measure/Location controls, OSRM Directions panel, and place/city
  detail sheets), powered by a pure-Swift OpenStreetMap tile engine
  (`OSMMapView.swift`, zero Apple MapKit). Supports Standard OSM, Satellite
  (Esri), Terrain (OpenTopoMap), Humanitarian (HOT), Cycle, and Dark mode.
- **Networking:** `URLSession` with Swift `async/await`. All models are
  `Codable` and decode the JSON shapes documented in `API_REFERENCE.md`.
- **Login / identity:** Pera Wallet (Algorand) self-custody, challenge/response
  Ed25519. The app requests a nonce, asks Pera to sign the exact `message`
  string, and posts `{address, signature, nonce}` to receive a session token.
- **Secrets:** the session token is stored in the Keychain and sent as
  `Authorization: Bearer <token>`; nothing else is persisted insecurely.
- **Location:** `CoreLocation` When In Use only — a pulsing "you are here" dot.
  GPS is never uploaded except on explicit user contribution.
- **Minimum target:** iOS 16.0, Swift 5.9+. Project generated with **XcodeGen**
  (`project.yml`), not a hand-edited `.xcodeproj`.

## Local build & run

Prereqs: macOS with Xcode (matching the CI `macos-15` runner),
[XcodeGen](https://github.com/yonaskolb/XcodeGen) (`brew install xcodegen`).

```sh
cd DatomMapsIOS

# 1. Generate the Xcode project from the declarative spec
xcodegen generate

# 2. Build for the simulator
xcodebuild \
  -project DatomMaps.xcodeproj \
  -scheme DatomMaps \
  -sdk iphonesimulator \
  -configuration Debug \
  -destination 'platform=iOS Simulator,name=iPhone 16' \
  build

# 3. (Alternative) open in Xcode and Run normally
open DatomMaps.xcodeproj
```

Bundle offline first-load data by copying the reusable assets into the app
target if desired:

- `ios/resources/icons/AppIcon*.png` — pre-sized app icons.
- `ios/resources/places.json`, `ios/resources/cities.d5.json`,
  `ios/resources/search.edn` — catalog for offline first load.

The base URL is configurable and defaults to `https://map.datom.world` in
production.

## API surface (summary)

Base URL: `https://map.datom.world`. Full field-by-field contract lives in
`API_REFERENCE.md`; this is the quick map.

**Places**

| Method | Path | Returns |
| --- | --- | --- |
| GET | `/health` | `ok` |
| GET | `/api/places` | JSON array of all places (not paginated) |
| GET | `/api/places/suggestions?lat=&lon=` | `{"places":[...]}` nearest ~8 Overture places |
| GET | `/api/places/community?south=&west=&north=&east=` | community places in bbox |
| POST | `/api/places` | `201 {"place":...}` (anonymous allowed; validation rejects `<`/`>`, >6 photos, >30/min) |
| GET | `/api/cities` | `{"datoms":[[e,a,v],...]}` datom-d5 catalog |
| GET | `/api/datoms/query?bbox=&limit=` (or `?id=`) | `{"places":[...]}` with optional `served_by` origin node |

**Account / Pera (Algorand) login**

| Method | Path | Notes |
| --- | --- | --- |
| GET | `/api/account/nonce?address=` | `{"nonce","message","expires_in":300}` |
| POST | `/api/account/verify` | body `{address,signature,nonce}` → `{"ok":true,"token","address"}` |
| GET | `/api/account/me` | `Authorization: Bearer <token>` |
| POST | `/api/account/keys` | `{name}` → `{"ok":true,"key":"dm_..."}` (secret shown once) |
| GET | `/api/account/keys` | key metadata |
| DELETE | `/api/account/keys/:id` | revoke |
| POST | `/api/account/delete` | delete account |

The `signature` is Ed25519 over the exact UTF-8 `message` string (the field,
verbatim), base64/base64url encoded. Pera Wallet signs it and deep-links back
via Pera Connect / an ASWebAuthenticationSession or URL-scheme callback.

## IPA build

CI workflow: `.github/workflows/ios-swift-ipa.yml`, runner `macos-15`.

```sh
xcodegen generate
xcodebuild \
  -project DatomMaps.xcodeproj \
  -scheme DatomMaps \
  -sdk iphoneos \
  -configuration Release \
  CODE_SIGNING_ALLOWED=NO CODE_SIGN_IDENTITY="" CODE_SIGNING_REQUIRED=NO \
  build
```

Packaging follows the existing `ios/ipa.sh` pattern: assemble a
`Payload/DatomMaps.app` directory, `zip` it, and rename to `.ipa`. The workflow
uploads it as an artifact.

### Limitations — read before promising a device install

- **The workflow produces an *unsigned* IPA.** Without an Apple Distribution
  certificate and a provisioning profile, the IPA cannot be installed on a
  physical device through normal means. Do not present it as installable.
- Signing is optional and secrets-gated: if `IOS_CERT_P12`,
  `IOS_CERT_PASSWORD`, and `IOS_PROVISION_PROFILE` are present in GitHub
  Secrets, the workflow can sign. Otherwise it emits unsigned only.
- A locally built IPA is an archive, not proof that an app installs. To sideload
  for real, sign/provision with your own Apple account and tooling, never by
  uploading credentials to CI.

## Swift project file map

```
DatomMapsIOS/
  README.md            # this file
  API_REFERENCE.md     # authoritative API + architecture contract
  project.yml          # XcodeGen spec (generates the .xcodeproj)
  DatomMaps/
    App/DatomMapsApp.swift      # @main entry point
    Models/Place.swift          # Codable place model
    Models/City.swift           # Codable city model
    Models/Account.swift        # login/session/keys models
    Networking/APIClient.swift  # URLSession async/await client
    Auth/PeraLogin.swift        # Pera Connect deep-link + verify flow
    Auth/KeychainStore.swift    # session token storage
    Views/MapView.swift         # MapKit map + annotations
    Views/PlaceCardView.swift   # place detail card
    Views/...                   # remaining UI
    Info.plist
  DatomMapsTests/               # unit tests
  .github/workflows/ios-swift-ipa.yml   # CI: xcodegen + build + unsigned IPA
```

## Reusable assets (from the repo root)

- `ios/resources/icons/AppIcon*.png` — app icon set, pre-sized.
- `ios/resources/places.json`, `ios/resources/cities.d5.json`,
  `ios/resources/search.edn` — offline first-load data.
