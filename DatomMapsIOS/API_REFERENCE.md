# Datom Maps — Native Swift iOS App: API & Architecture Reference

Authoritative contract for the native Swift iOS app. Every agent reads this.

## Backend (unchanged, already deployed at https://map.datom.world)

Base URL is configurable; production default `https://map.datom.world`.

### Place data (JSON object shape)
```json
{"id":"place:overture:336aa7a0-...","name":"Adrienne Ross","lat":39.95377997,"lon":-75.16042939,
 "category":"diagnostics_imaging_or_lab_service","category_group":"Health & Wellness",
 "address":"1216 Arch St","status":"open","phone":"+121****0088",
 "website":"http://ActionWellness.org/","opening_hours":"Mo-Su 11:00-22:00",
 "source":"overture" | "community",
 "photo_urls":["https://..."],
 "description":"...",
 "overture_id":"place:overture:..."}
```

### Endpoints
- `GET /health` -> `ok`
- `GET /api/places` -> JSON array of places (full catalog; fields above). Not paginated.
- `GET /api/places/suggestions?lat=<f>&lon=<f>` -> `{"places":[...]}` nearest ~8 Overture places with full fields (`category_group`, `address`, `phone`, `website`, `opening_hours`, `status`, `source`, etc.)
- `GET /api/places/community?south=&west=&north=&east=` -> `{"places":[...]}` community-contributed places in bbox
- `POST /api/places` body `{name, category, lat, lon, category_group?, address?, phone?, website?, opening_hours?, description?, photo_urls?:[..<=6 http urls], overture_id?}` -> `201 {"place":{...}}` or `400 {"error":...}`. Anonymous allowed. Validation rejects `<`/`>`/control chars in text, >6 photos, non-http photo URLs, >30/min.
- `GET /api/cities` -> `{"protocol":"datom.world/d5","version":1,"entity":"catalog:cities","count":N,"datoms":[[e,a,v],...],"head":...}`. Fold datoms by entity; attrs are `city/name`, `city/key`, `city/country`, `city/region`, `city/lat`, `city/lng`, `city/blurb`, `city/photo_url`, `city/photo_credit`, `city/photo_page`, `city/photos`.
- `GET /api/datoms/query?bbox=south,west,north,east&limit=N` (and `?id=<id>&limit=1`) -> `{"places":[...]}`; each place may carry `served_by:{node_id,label,...}`.

### Account / login (Pera / Algorand)
Self-custodied, challenge/response Ed25519:
- `GET /api/account/nonce?address=<58-char base32 Algorand addr>` -> `{"nonce":"(b64url 24 bytes)","message":"datom.maps login\naddress: <addr>\nnonce: <nonce>","expires_in":300}`
- `POST /api/account/verify` body `{"address","signature","nonce"}` -> `{"ok":true,"token":"session-token","address":...,...}`. **signature**: Ed25519 over the exact UTF-8 `message` string (the `message` field verbatim), base64/base64url encoded. The signer must be the Algorand address's private key (Pera Wallet signs this via its `algo_signTxn`-style or a generic message-sign RFC). Pera mobile deep-links back with the signed payload.
- `GET /api/account/me` (send `Authorization: Bearer <token>` or `Cookie: token=...`) -> `{"account":{...},"keys":[...]}`
- `POST /api/account/keys` `{name}` -> `{"ok":true,"key":"dm_...",...}` (secret shown once)
- `GET /api/account/keys` -> `{"keys":[...metadata...]}`
- `DELETE /api/account/keys/:id` -> `{"ok":true,"revoked":...}`
- `POST /api/account/delete` -> `{"ok":true,"deleted":...}`
- API-key auth header: `X-API-Key: dm_...` or `Authorization: Bearer dm_...`

### Pera Wallet integration (mobile)
Pera is an Algorand wallet app. Mobile flow options:
1. **Pera Connect deep link**: open `perawallet://` (or the Pera Connect web) to request a signature over the login `message`; Pera returns the signed `data` (base64). Implement an `ASWebAuthenticationSession` / URL-scheme callback to receive it.
2. **Fallback "Enter Address" mode**: if the user has no Pera but holds the key elsewhere, accept manual address entry (still needs a signature — keep it simple: primary path is Pera).

## App architecture (native Swift, SwiftUI + OpenStreetMap)
- Min iOS 16.0, Swift 5.9+. Build with `xcodebuild` on `macos-15` runner.
- Use a pure-Swift OpenStreetMap tile/gesture engine (`OSMMapView.swift` via `UIViewRepresentable`, zero Apple MapKit) supporting Standard OSM, Satellite (Esri), Terrain (OpenTopoMap), Humanitarian (HOT), Cycle, and Dark mode, with OSRM routing and Nominatim search/reverse-geocoding. Keep the Web app's visual language and layout.
- Networking via `URLSession` `async/await`. Models `Codable`.
- Keychain for the session token (`Authorization: Bearer`).
- Location: `CoreLocation`, request When In Use, show a pulsing "you are here" dot; never upload GPS except by explicit contribution.

## Repo layout for the Swift project (new dir at repo root)
```
DatomMapsIOS/
  project.yml  (XcodeGen) OR .xcodeproj (checked in)
  DatomMaps/            # app source
    App/DatomMapsApp.swift
    Models/Place.swift, City.swift, Account.swift
    Networking/APIClient.swift
    Auth/PeraLogin.swift, KeychainStore.swift
    Views/MapView.swift, PlaceCardView.swift, ... 
    Info.plist
  DatomMapsTests/
  .github/workflows/ios-swift-ipa.yml
```
Use **XcodeGen** (`project.yml`) so agents write declarative config, not hand-edit pbxproj. The workflow installs xcodegen and generates + builds.

## Build / IPA (GitHub Actions)
- Runner `macos-15`, `xcodebuild -project ... -scheme DatomMaps -sdk iphoneos -configuration Release CODE_SIGNING_ALLOWED=NO CODE_SIGN_IDENTITY="" CODE_SIGNING_REQUIRED=NO`.
- Package unsigned `.ipa`: build a `Payload/DatomMaps.app` dir + `zip` + rename `.ipa` (same as existing `ios/ipa.sh` pattern). Upload as artifact.
- **Hard limitation: without an Apple Distribution certificate + provisioning profile, the IPA is unsigned and cannot be installed via normal means.** The workflow MUST therefore produce an unsigned IPA (mirroring the existing `ios-device.yml`). Document this; do NOT promise an installable IPA. Signing secrets go in GitHub Secrets (`IOS_CERT_P12`, `IOS_CERT_PASSWORD`, `IOS_PROVISION_PROFILE`) and the workflow can optionally sign if those secrets are present.

## Existing assets you may reuse
- `ios/resources/icons/AppIcon*.png` (already sized app icons).
- `ios/resources/places.json`, `ios/resources/cities.d5.json`, `ios/resources/search.edn` (bundle for offline first-load).
