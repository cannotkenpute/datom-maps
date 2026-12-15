# datom.maps

**`datom.maps`** is an open, decentralized global map and place-discovery application built on the **[datom.world](https://datom.world)** architecture. Its HTTP server runs on **`dao.stream.http`** — the HTTP boundary from the **[datom.world](https://github.com/sonwh98/datomworld)** repository — with a shared Clojure core (`mobile-core/`) that also compiles natively for iOS and Android via **[Jolt](https://github.com/jolt-lang/jolt)** (Clojure on Chez Scheme).

One pure Clojure core (`mobile-core/`) drives three thin client shells:
1. **`dao.stream.http` Web & Desktop Server (JVM)** — the same handler runs behind the datom.world `dao.stream.http` boundary: requests arrive as `:http/request` events on an immutable-log ringbuffer medium, the owner loop applies the handler and appends `:http/head` / `:http/chunk` / `:http/end` effects to the egress ringbuffer, and `dao.stream.http.jvm` writes them to sockets via http-kit. Serves a full Google Maps-class Leaflet + Pera WalletConnect desktop web application.
2. **Native iOS (`ios-uikit-osm/`)** — Pure `UIKit` + custom OpenStreetMap tile/gesture engine (`OSMMapView`), zero Apple `MapKit`, cross-compiled via Jolt (`tpb64l`, `--closed-world --no-trace`) into a **~9.2 MB** `.ipa`.
3. **Native Android (`android/`)** — Kotlin + `OSMDroid` + JNI bridge (`libdatom_mobile.so`).

---

## Table of Contents

- [Features](#features)
- [How `datom.maps` Fits Into `datom.world`](#how-datommaps-fits-into-datomworld)
- [Architecture & How It Works](#architecture--how-it-works)
- [The `dao.stream.http` Boundary](#the-daostreamhttp-boundary)
- [ATLS Token Economy & Pera Wallet](#atls-token-economy--pera-wallet)
- [Clone & Run](#clone--run)
  - [1. Prerequisites](#1-prerequisites)
  - [2. Run the `dao.stream.http` Server](#2-run-the-daostreamhttp-server)
  - [3. Access from Phones, Tablets & Other Devices on Your Network](#3-access-from-phones-tablets--other-devices-on-your-network)
  - [4. Build & Sideload the Native iOS App (`.ipa`)](#4-build--sideload-the-native-ios-app-ipa)
  - [5. Build the Native Android App](#5-build-the-native-android-app)
- [Data & Map Attributions](#data--map-attributions)
- [Terms of Service & Privacy Policy](#terms-of-service--privacy-policy)
- [License](#license)

---

## Features

- **Multi-Layer Global Map**: Switch seamlessly between **Default (OSM)**, **Satellite** (Esri World Imagery), **Terrain** (OpenTopoMap), **Humanitarian (HOT)**, **Cycle**, and **Dark Map** modes, with street-level POI labels and category-colored pins.
- **In-App Turn-by-Turn Directions**: Real-time **Drive**, **Walk**, and **Bike** routing powered by OSRM with blue-and-white route polylines, ETA, `mi`/`km` unit support, and turn-by-turn maneuver steps.
- **Tap-Anywhere Dropped Pin & Measure Distance**: Tap anywhere on the map to drop a pin with automatic Nominatim reverse-geocoding and one-tap coordinate copy, or toggle the multi-segment **Measure Distance** ruler.
- **Area-Scoped Search**: Instant normalized/diacritic-insensitive local search (`Café Đẹp` matches `cafe dep`) plus viewbox-bounded Nominatim area search sorted by distance from your current map view.
- **Rich Place Sheets (`Overview` | `Reviews` | `Photos` | `About`)**:
  - Expandable bottom sheet with horizontal photo carousel, client-side photo upload, and full-screen lightbox.
  - Structured address, opening hours, phone, website, walk/drive ETA, and 5★–1★ review breakdown histogram.
- **Curated / Staff Picks (`/curated`)**: An editorial list of cities encoded as `datom.world/d5` datoms with stock photos, share links, and per-city Open Graph / Twitter card embeds; plus curated places in Chinatown, Philadelphia.
- **Community Map Population (`Contribute 50 mi / 100 mi`)**: Populate public Overture Maps & OpenStreetMap data within a 50-mile or 100-mile radius of any coordinate on Earth directly into global `datom.world/d5` segments.
- **User Profiles & Portable Datom Export**: Customize your display name, upload a cropped `256×256` profile photo or pick vector avatar badges, save places, and export your personal graph as canonical `datom.world/d5` JSON at any time.

---

## How `datom.maps` Fits Into `datom.world`

`datom.maps` is a domain application in the **`datom.world`** ecosystem — built around the philosophy that **everything is data, streams are the universal I/O boundary, and semantics emerge from interpreters over immutable tuples**:

1. **Canonical `d5` Datoms (`[e a v t m]`)**:
   - In `datom.world`, persistent facts are immutable 5-tuples `[entity attribute value tx metadata]` (`datom.world/d5`), projecting down to the `d3` semantic floor `[subject attribute value]` and the `d1` content-addressing floor (`blake3` / `sha256` hashes).
   - Map tiles from Overture Maps, OpenStreetMap, and civic datasets are ingested into content-addressed `datom.world/d5` segments (`head: blake3-...`) served by the global `datom.maps` datom node.
   - The curated cities catalog itself is a single `datom.world/d5` document (`ios/resources/cities.d5.json`, entity `catalog:cities`, 11 cities / 117 datoms) served at `/api/cities` with the `X-Datom-Protocol: datom.world/d5` header.
   - User state (profile name, avatar, connected Algorand wallet, saved places, recent searches, and contributions) exports directly as a self-contained `datom.world/d5` document:
     ```json
     {
       "protocol": "datom.world/d5",
       "version": 1,
       "entity": "user:algo:<ALGORAND_ADDRESS>",
       "datoms": [
         ["user:algo:<ADDR>", "profile/name", "Alice", 1765152000, {"protocol": "datom.world/d5"}],
         ["user:algo:<ADDR>", "wallet/algorand", "<ADDR>", 1765152000, {"protocol": "datom.world/d5"}],
         ["user:algo:<ADDR>", "user/saved_places", ["place:overture:..."], 1765152000, {"protocol": "datom.world/d5"}]
       ]
     }
     ```
2. **Interpretation Creates Semantics (One Core, Many Perspectives)**:
   - UI shells do not own business logic. Every user interaction is emitted as a plain data event (`{"type": "select-place", "id": "..."}`, `{"type": "settings-update", "distance_unit": "km"}`, etc.).
   - `datom.maps.mobile.state/reduce-state` folds events into immutable state and emits declarative `:effects` (`[:open-url ...]`, `[:share-text ...]`, `[:pick-photo]`, `[:request-location]`).
   - `datom.maps.mobile.state/view-model` projects that state into a single canonical JSON view-model interpreted simultaneously by the web shell (`dao.stream.http`), `UIKit` (iOS), and `OSMDroid` (Android).
3. **HTTP as a DaoStream boundary (`dao.stream.http`)**:
   - The web server does not embed a bespoke HTTP framework. It is a **boundary** from the datom.world repository: HTTP frames in, effect tuples out, mediated by the same `dao.stream` media abstraction used elsewhere in the datom.world architecture.
   - `dao.stream.http` is a JVM Clojure library (`dao.host.bytes` / `dao.host.text` use `java.nio` and `java.text.Normalizer`), so the web server runs on the JVM (Clojure 1.11 + http-kit). The shared core — `state`, `search`, `catalog`, `contributions`, `wallet`, `cities` — is plain Clojure and compiles natively with **Jolt** for the iOS and Android shells.

```mermaid
flowchart TD
    D5["Global datom.world/d5 Node<br/>(Overture + OSM + Community Datoms)"]
    ALGO["Algorand Mainnet<br/>Pera Wallet · ATLS (ASA 3804567837)"]
    CORE["mobile-core (Clojure)<br/>state · search · catalog · contributions · wallet · cities"]
    WEB["Web/Desktop App via dao.stream.http<br/>(ingress ringbuffer → handler → egress ringbuffer → http-kit)"]
    IOS["iOS Native App (ios-uikit-osm)<br/>(UIKit + OSMMapView · ~9.2 MB IPA, Jolt)"]
    AND["Android Native App (android)<br/>(Kotlin + OSMDroid + JNI, Jolt)"]

    D5 <-->|"d5 bbox query & radius ingest"| WEB
    D5 <-->|"d5 bbox query & radius ingest"| IOS
    ALGO <-->|"WalletConnect & 5 ATLS review tx"| WEB
    ALGO <-->|"Pera login & ASA balance"| IOS
    CORE <-->|"POST /dispatch & GET /view-model"| WEB
    CORE <-->|"C FFI (datom_mobile.h)"| IOS
    CORE <-->|"JNI (libdatom_mobile.so)"| AND
```

---

## Architecture & How It Works

```text
datom-maps/
├── mobile-core/                          # Shared Clojure core + dao.stream.http web server
│   ├── deps.edn                          # Paths + :dao-stream alias (clojure, data.json, http-kit)
│   ├── include/datom_mobile.h            # C FFI header shared by iOS and Android
│   ├── src/datom/maps/mobile/
│   │   ├── catalog.clj                   # Place loading, categories, deep-link parsing
│   │   ├── search.clj                    # Unicode NFD/diacritic-normalized place search
│   │   ├── state.clj                     # Pure event reducer & view-model projection
│   │   ├── contributions.clj             # Review & photo validation, rate limiting, persistence
│   │   ├── wallet.clj                    # Algorand/Pera state, ATLS (3804567837), d5 datom export
│   │   ├── cities.clj                    # d5 cities catalog loader (datom.world/d5)
│   │   ├── ffi.cljc                      # State machine orchestration; C FFI exports on Jolt only
│   │   ├── http_server.clj              # Route handler + desktop web app (HTML/CSS/JS) + /api/* proxy
│   │   └── http_dao.clj                  # JVM entry: dao.stream.http boundary over two ringbuffers
│   ├── vendor/dao-stream/                # Verbatim copies from sonwh98/datomworld (see NOTICE.md)
│   │   └── dao/
│   │       ├── stream.cljc               # Media / medium protocols
│   │       ├── stream/ringbuffer.cljc    # Ringbuffer medium (ingress & egress queues)
│   │       ├── stream/http.cljc          # HTTP boundary core: accept!, egress-step, effects
│   │       ├── stream/http/wire.cljc     # HTTP/1.1 wire parser (limits, framing, refusals)
│   │       ├── stream/http/jvm.clj       # JVM host edge (http-kit listener)
│   │       └── host/{bytes,text}.cljc    # Host byte-array and UTF-8 string primitives
│   └── test/datom/maps/mobile/
│       └── core_test.clj                 # 9 test suites (61 assertions) covering the core
├── ios-uikit-osm/                        # Native iOS UIKit + custom OSM renderer (zero MapKit)
│   ├── AppMain.m                         # UIKit shell, sheets, directions, settings, Pera login
│   ├── OSMMapView.h / OSMMapView.m       # Multi-layer tile engine, gestures, route/measure layers
│   ├── Info.plist                        # iOS bundle configuration & URL schemes
│   ├── build.sh                          # Cross-compiles Jolt (tpb64l) + ObjC into DatomMaps.app
│   └── ipa.sh                            # Packages unsigned ~9.2 MB DatomMaps-unsigned.ipa
├── ios/resources/                        # places.json, search.edn, cities.d5.json, app icons
├── android/                              # Native Android Kotlin + OSMDroid shell
└── .github/workflows/ios-uikit-osm.yml   # Automated macOS arm64 CI building the iOS IPA
```

---

## The `dao.stream.http` Boundary

The web server is built on `dao.stream.http` from the datom.world repository (`github.com/sonwh98/datomworld`). Seven namespaces are vendored verbatim under `mobile-core/vendor/dao-stream/` with a `NOTICE.md` recording their origin (commit `0c0c96e4`) and license (GPL-2.0 with the datom.world license exception).

How a request flows:

1. **Host edge** — `dao.stream.http.jvm/listen!` binds an http-kit listener. When a complete, valid HTTP/1.1 request arrives, it calls `dao.stream.http/accept!`.
2. **Framing & admission** — `dao.stream.http.wire` parses the request under explicit limits (head bytes, target bytes, body bytes, body-connection count). Over-limit or malformed requests are refused at the edge (400 / 413 / 503) and never enter the stream.
3. **Ingress medium** — an accepted request is deposited as an event on the **ingress ringbuffer** (`dao.stream.ringbuffer`):
   `{:http/event :http/request :http/exchange id :http/method :get :http/path "/curated" :http/query "city=venice" :http/headers {...} :http/body <bytes>}`
4. **Owner loop** — `http_dao.clj` drains the ingress, converts the event to the handler's input shape, and calls `http-server/handler`. The handler is pure with respect to HTTP: it returns `{:status :headers :body}`.
5. **Egress medium** — the response is expressed as ordered effects appended to the **egress ringbuffer**: `:http/head` (status + headers), zero or more `:http/chunk` bodies, then `:http/end`.
6. **Egress step** — `dao.stream.http/egress-step` performs the effects against the stored socket seam, writing to the http-kit channel. Client disconnects deposit `:http/closed` events back on the ingress so the loop can release the exchange.

Swap points: a different medium (e.g. a durable log instead of a ringbuffer), a different host edge (`dao.stream.http.jvm` vs. another `:jvm`/`:jolt`/`:cljs` listener implementing the same socket seam `{:head! :write! :end! :close!}`), or a different consumer of the ingress events all compose without touching the handler or the boundary.

Routes exposed by the handler:

| Route | Method | Purpose |
| --- | --- | --- |
| `/` | GET | Desktop web application (Leaflet map, rail, detail panel, Pera account) |
| `/curated` | GET | Same app opened in Curated / Staff picks mode with per-city OG/Twitter meta |
| `/api/cities` | GET | `datom.world/d5` cities catalog (`X-Datom-Protocol: datom.world/d5`) |
| `/api/places` | GET | Full place catalog JSON |
| `/view-model` | GET | Current canonical view-model JSON |
| `/dispatch` | POST | Apply a UI event (plain JSON body) → updated view-model |
| `/api/datoms/query`, `/api/contribute/*` | GET/POST | Proxied to the global datom.world node |
| `/health` | GET | `ok` |
| `/storefront/new` | GET | Storefront onboarding wizard (logged-in Pera wallet user) |
| `/api/storefront/draft` | GET/POST | Read/save a local storefront draft (`?slug=`) |
| `/api/storefront/publish` | POST | Publish a draft locally (`{slug}`) |
| `/api/storefronts` | GET | Local storefronts list (`?wallet=` filter, `X-Datom-Protocol: datom.world/d5`) |
| `/api/storefront/<slug>` | GET | Storefront record + its d5 document |
| `/shop/<slug>/` | GET | Storefront page (draft `?preview=1` or published) |

---

## ATLS Token Economy & Pera Wallet

- **Native Token**: **ATLS** (Algorand Standard Asset **`3804567837`**, *Atlas*, `0` decimals, `100,000` total supply on Algorand Mainnet).
- **Wallet Login**: Connect via **Pera Wallet** (WalletConnect QR code on desktop or deep-link on mobile) or paste any 58-character Algorand address to view live on-chain **ATLS** and **ALGO** balances.
- **Reviews & Rewards Treasury**:
  - Posting a place review requires a connected wallet and costs **5 ATLS**.
  - All ATLS payments are routed to **`57NTVFQXZ6TQCVK4QR6EGXLRXKUZEOYQRBCTYIOW2CPX6UV64YARV33734`**, which also serves as the distribution pool for contributor rewards.

---

## Clone & Run

The web server runs on the JVM (Clojure 1.11 + http-kit); the iOS and Android shells cross-compile the same core with Jolt.

### 1. Prerequisites

- **Java 17+** (JDK/JRE) for the `dao.stream.http` web server.
- **[Clojure CLI](https://clojure.org/guides/install_clojure)** (optional; you can run from jars directly instead).
- **[Jolt](https://github.com/jolt-lang/jolt) `v0.8.32+`** only if you build the iOS/Android shells or want to compile the core tests natively (`~/.local/bin/jolt`).

### 2. Run the `dao.stream.http` Server

The `:dao-stream` alias in `mobile-core/deps.edn` pulls `org.clojure/clojure 1.11.1`, `org.clojure/data.json 2.5.0` and `http-kit/http-kit 2.8.0` — the only runtime dependencies of the vendored `dao.stream.http` boundary:

```bash
git clone https://github.com/cannotkenpute/datom-maps.git
cd datom-maps/mobile-core

# Start the dao.stream.http server on port 8788
clojure -M:dao-stream -m datom.maps.mobile.http-dao 8788
```

Without the Clojure CLI, run it straight from the jars (for example from a local `~/.m2` cache):

```bash
CP="src:../ios/resources:vendor/dao-stream:$HOME/.m2/repository/org/clojure/clojure/1.11.1/clojure-1.11.1.jar:$HOME/.m2/repository/org/clojure/spec.alpha/0.3.218/spec.alpha-0.3.218.jar:$HOME/.m2/repository/org/clojure/core.specs.alpha/0.2.62/core.specs.alpha-0.2.62.jar:$HOME/.m2/repository/org/clojure/data.json/2.5.0/data.json-2.5.0.jar:$HOME/.m2/repository/http-kit/http-kit/2.8.0/http-kit-2.8.0.jar"
DATOM_STORAGE_DIR=/tmp/datom-maps java -cp "$CP" clojure.main -m datom.maps.mobile.http-dao 8788
```

Open **`http://127.0.0.1:8788`** in your browser.

Environment variables:

| Variable | Default | Meaning |
| --- | --- | --- |
| `DATOM_STORAGE_DIR` | `/tmp/datom-mobile-dao-stream` | Local state: contributions, wallet, saved places, settings (EDN files) |
| `DATOM_MAPS_HOST` | `0.0.0.0` | Bind address |
| `DATOM_PLACES_PATH` | `../ios/resources/places.json` | Place catalog |
| `DATOM_CITIES_PATH` | `../ios/resources/cities.d5.json` | Curated cities `datom.world/d5` document |

Run from `mobile-core/` so the relative paths to `../ios/resources/…` resolve.

**Core tests** (pure Clojure; run with Jolt or the Clojure CLI):

```bash
jolt run -m datom.maps.mobile.core-test
# or with the Clojure CLI:
clojure -M:dao-stream:test -e "(require 'datom.maps.mobile.core-test) (clojure.test/run-tests 'datom.maps.mobile.core-test)"
```

### 3. Access from Phones, Tablets & Other Devices on Your Network

- Bind to all interfaces with `DATOM_MAPS_HOST=0.0.0.0` (the default in `http_dao.clj`), or expose port `8788` over **Tailscale Serve** / **Caddy** / **ngrok** with HTTPS so mobile browsers enable the `navigator.geolocation` GPS prompt on non-localhost origins.

---

### 4. Build & Sideload the Native iOS App (`.ipa`)

The native iOS app (`ios-uikit-osm/`) compiles Clojure (`mobile-core`) + Objective-C (`AppMain.m`, `OSMMapView.m`) into a single **~9.2 MB** unsigned `.ipa` with zero Apple `MapKit` dependencies.

#### Via GitHub Actions (No Local Xcode Setup Needed)
1. Fork this repository (or push to `datom-maps-global`) and open **Actions → Build unsigned UIKit-OSM iPhone IPA** ([`.github/workflows/ios-uikit-osm.yml`](.github/workflows/ios-uikit-osm.yml)).
2. Click **Run workflow** (or wait for the push build to finish) and download the **`datom-maps-uikit-osm-unsigned-iphone`** artifact (`DatomMaps-unsigned.ipa`).
3. Sideload `DatomMaps-unsigned.ipa` onto your iPhone or iPad using **AltStore**, **SideStore**, or **Sideloadly**.

#### Locally on macOS (Apple Silicon + Full Xcode)
1. Install Chez Scheme `10.4.1` (`brew install chezscheme`) and `jolt` (`v0.8.32`).
2. Build the `tpb64l` iPhoneOS target pack once (see `.github/workflows/ios-uikit-osm.yml` step *"Build the iPhoneOS Jolt target pack"*), exporting `PACK=/path/to/pack/device`.
3. Compile and package the `.ipa`:
   ```bash
   sh ios-uikit-osm/test-uikit-osm.sh
   PACK=/path/to/pack/device sh ios-uikit-osm/build.sh
   sh ios-uikit-osm/ipa.sh
   # Output: ios-uikit-osm/build/DatomMaps-unsigned.ipa (~9.2 MB)
   ```

---

### 5. Build the Native Android App

1. Cross-compile `mobile-core` as a shared library (`libdatom_mobile.so`) with `jolt build --library` for your Android ABI and place it under `android/app/src/main/jniLibs/<abi>/libdatom_mobile.so`.
2. Build and install the debug APK with Gradle / Android Studio:
   ```bash
   cd android
   ./gradlew assembleDebug
   ```

---

## Data & Map Attributions

**© datom.maps**
- **datom.maps / datom.world** — Global `datom.world/d5` map datoms & community contributions
- **dao.stream** — HTTP boundary vendored from [sonwh98/datomworld](https://github.com/sonwh98/datomworld) (GPL-2.0 with license exception)
- **Overture Maps Foundation** — Open place & map datasets
- **OpenStreetMap** — © OpenStreetMap contributors (ODbL)
- **Public Routing, Tiles & Geocoding** — Esri World Imagery, OpenTopoMap, OSRM, Nominatim, and open civic datasets
- **Stock city photos** — Unsplash

---

## Terms of Service & Privacy Policy

datom.maps has no central operator, no account database and no analytics. Your data lives on the node you use (or in the datom.world streams you choose to publish to), is identified by your self-custodied Algorand wallet, and is exportable as `datom.world/d5` datoms at any time. **No one except you can control it** — not us, not a node operator — and no one can recover it for you if you lose your wallet or delete your storage, so keep your own backups. Published datoms and on-chain payments are public and permanent.

- **[Terms of Service](TERMS.md)**
- **[Privacy Policy](PRIVACY.md)**

---

## License

Released into the public domain with **no conditions** under **[The Unlicense](LICENSE)** (`SPDX: Unlicense`). The vendored `mobile-core/vendor/dao-stream/` files retain their upstream datom.world license (GPL-2.0 with license exception). Third-party map datasets (such as OpenStreetMap under ODbL and Overture Maps datasets) retain their respective upstream data licenses.
