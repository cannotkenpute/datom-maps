# datom.maps

**`datom.maps`** is an open, decentralized global map and place-discovery application built on the **[datom.world](https://datom.world)** architecture and compiled natively with **[Jolt](https://github.com/jolt-lang/jolt)** (Clojure compiled to native code on Chez Scheme — **zero JVM**) and **[dao-http](https://github.com/cannotkenpute/dao-http)**.

One pure Clojure core (`mobile-core/`) drives three thin client shells:
1. **`dao-http` Web & Desktop Server** — Pure native Jolt HTTP/1.1 server (`dao-http.server`) serving a full Google Maps-class Leaflet + Pera WalletConnect web application with zero Node.js or JVM runtime required.
2. **Native iOS (`ios-uikit-osm/`)** — Pure `UIKit` + custom OpenStreetMap tile/gesture engine (`OSMMapView`), zero Apple `MapKit`, cross-compiled via Jolt (`tpb64l`, `--closed-world --no-trace`) into a **~9.2 MB** `.ipa`.
3. **Native Android (`android/`)** — Kotlin + `OSMDroid` + JNI bridge (`libdatom_mobile.so`).

---

## Table of Contents

- [Features](#features)
- [How `datom.maps` Fits Into `datom.world`](#how-datommaps-fits-into-datomworld)
- [Architecture & How It Works](#architecture--how-it-works)
- [ATLS Token Economy & Pera Wallet](#atls-token-economy--pera-wallet)
- [Clone, Compile & Run on Your Own Devices with `dao-http`](#clone-compile--run-on-your-own-devices-with-dao-http)
  - [1. Install Jolt](#1-install-jolt)
  - [2. Option A — Quick Clone & Run (`dao-http` via Git)](#2-option-a--quick-clone--run-dao-http-via-git)
  - [3. Option B — Clone Side-by-Side with `dao-http` & Compile a Native Binary](#3-option-b--clone-side-by-side-with-dao-http--compile-a-native-binary)
  - [4. Access from Phones, Tablets & Other Devices on Your Network](#4-access-from-phones-tablets--other-devices-on-your-network)
  - [5. Build & Sideload the Native iOS App (`.ipa`)](#5-build--sideload-the-native-ios-app-ipa)
  - [6. Build the Native Android App](#6-build-the-native-android-app)
- [Data & Map Attributions](#data--map-attributions)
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
- **Community Map Population (`Contribute 50 mi / 100 mi`)**: Populate public Overture Maps & OpenStreetMap data within a 50-mile or 100-mile radius of any coordinate on Earth directly into global `datom.world/d5` segments.
- **User Profiles & Portable Datom Export**: Customize your display name, upload a cropped `256×256` profile photo or pick vector avatar badges, save places, and export your personal graph as canonical `datom.world/d5` JSON at any time.

---

## How `datom.maps` Fits Into `datom.world`

`datom.maps` is a domain application in the **`datom.world`** ecosystem — built around the philosophy that **everything is data, streams are the universal I/O boundary, and semantics emerge from interpreters over immutable tuples**:

1. **Canonical `d5` Datoms (`[e a v t m]`)**:
   - In `datom.world`, persistent facts are immutable 5-tuples `[entity attribute value tx metadata]` (`datom.world/d5`), projecting down to the `d3` semantic floor `[subject attribute value]` and the `d1` content-addressing floor (`blake3` / `sha256` hashes).
   - Map tiles from Overture Maps, OpenStreetMap, and civic datasets are ingested into content-addressed `datom.world/d5` segments (`head: blake3-...`) served by the global `datom.maps` datom node.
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
   - `datom.maps.mobile.state/view-model` projects that state into a single canonical JSON view-model interpreted simultaneously by `dao-http` (Web), `UIKit` (iOS), and `OSMDroid` (Android).
3. **Zero-JVM Native Execution via Jolt & `dao-http`**:
   - Instead of pulling in a JVM runtime or Node.js backend, `datom.maps` runs on **Jolt** (Clojure on Chez Scheme) and **[`dao-http`](https://github.com/cannotkenpute/dao-http)** (HTTP/1.1 client & server built directly over `jolt.socket.native` and OpenSSL via `jolt.ffi`).

```mermaid
flowchart TD
    D5["Global datom.world/d5 Node<br/>(Overture + OSM + Community Datoms)"]
    ALGO["Algorand Mainnet<br/>Pera Wallet · ATLS (ASA 3804567837)"]
    CORE["mobile-core (Jolt Clojure)<br/>state · search · catalog · contributions · wallet · ffi"]
    WEB["dao-http Web/Desktop App<br/>(dao-http.server + Leaflet + Pera Connect)"]
    IOS["iOS Native App (ios-uikit-osm)<br/>(UIKit + OSMMapView · ~9.2 MB IPA)"]
    AND["Android Native App (android)<br/>(Kotlin + OSMDroid + JNI)"]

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
├── mobile-core/                         # Shared pure-Clojure Jolt core + dao-http web server
│   ├── deps.edn                         # Jolt paths & :http / :http-local aliases for dao-http
│   ├── include/datom_mobile.h           # C FFI header shared by iOS and Android
│   ├── src/datom/maps/mobile/
│   │   ├── catalog.clj                  # Place loading, categories, deep-link parsing
│   │   ├── search.clj                   # Unicode NFD/diacritic-normalized place search
│   │   ├── state.clj                    # Pure event reducer & view-model projection
│   │   ├── contributions.clj            # Review & photo validation, rate limiting, persistence
│   │   ├── wallet.clj                   # Algorand/Pera state, ATLS (3804567837), d5 datom export
│   │   ├── ffi.cljc                     # C FFI exports (Jolt) + local persistence orchestration
│   │   ├── http_server.cljc             # Shared handler + dao-http (Jolt) web app & /api/* datom proxy
│   │   └── http_dao.clj                 # JVM server on the datom.world dao.stream.http boundary
│   └── test/datom/maps/mobile/
│       └── core_test.clj                # 9 test suites (61 assertions) covering the core
├── ios-uikit-osm/                       # Native iOS UIKit + custom OSM renderer (zero MapKit)
│   ├── AppMain.m                        # UIKit shell, sheets, directions, settings, Pera login
│   ├── OSMMapView.h / OSMMapView.m      # Multi-layer tile engine, gestures, route/measure layers
│   ├── Info.plist                       # iOS bundle configuration & URL schemes
│   ├── build.sh                         # Cross-compiles Jolt (tpb64l) + ObjC into DatomMaps.app
│   └── ipa.sh                           # Packages unsigned ~9.2 MB DatomMaps-unsigned.ipa
├── ios/resources/                       # Seed catalog (places.json), search.edn, and app icons
├── android/                             # Native Android Kotlin + OSMDroid shell
└── .github/workflows/ios-uikit-osm.yml  # Automated macOS arm64 CI building the iOS IPA
```

---

## ATLS Token Economy & Pera Wallet

- **Native Token**: **ATLS** (Algorand Standard Asset **`3804567837`**, *Atlas*, `0` decimals, `100,000` total supply on Algorand Mainnet).
- **Wallet Login**: Connect via **Pera Wallet** (WalletConnect QR code on desktop or deep-link on mobile) or paste any 58-character Algorand address to view live on-chain **ATLS** and **ALGO** balances.
- **Reviews & Rewards Treasury**:
  - Posting a place review requires a connected wallet and costs **5 ATLS**.
  - All ATLS payments are routed to **`57NTVFQXZ6TQCVK4QR6EGXLRXKUZEOYQRBCTYIOW2CPX6UV64YARV33734`**, which also serves as the distribution pool for contributor rewards.

---

## Clone, Compile & Run on Your Own Devices with `dao-http`

You can run `datom.maps` locally or compile it into a **self-contained native binary** on macOS or Linux using **[Jolt](https://github.com/jolt-lang/jolt)** and **[`cannotkenpute/dao-http`](https://github.com/cannotkenpute/dao-http)** — no JVM, no Docker, and no Node.js required.

### 1. Install Jolt

Download the prebuilt `jolt` binary (`v0.8.32+`) for your platform from [`jolt-lang/jolt` Releases](https://github.com/jolt-lang/jolt/releases) and place it on your `PATH` (for example `~/.local/bin/jolt`):

```bash
# Example for macOS Apple Silicon (arm64)
mkdir -p ~/.local/bin
cd /tmp
curl -fLsSO https://github.com/jolt-lang/jolt/releases/download/v0.8.32/jolt-v0.8.32-aarch64-macos.tar.gz
tar -xzf jolt-v0.8.32-aarch64-macos.tar.gz
cp jolt-v0.8.32-aarch64-macos/jolt ~/.local/bin/jolt
export PATH="$HOME/.local/bin:$PATH"
jolt --version
```

*(On Linux `x86_64` or `aarch64`, download the matching Linux tarball from the same release page and ensure system `libssl` / `libcrypto` and `curl` are installed.)*

---

### 2. Option A — Quick Clone & Run (`dao-http` via Git)

`mobile-core/deps.edn` includes an `:http` alias pointing directly to [`https://github.com/cannotkenpute/dao-http`](https://github.com/cannotkenpute/dao-http), so Jolt will fetch `dao-http` automatically:

```bash
git clone https://github.com/cannotkenpute/datom-maps.git
cd datom-maps/mobile-core

# 1. Run the shared core test suite
jolt run -m datom.maps.mobile.core-test

# 2. Start the dao-http web server on port 8788
jolt -M:http -m datom.maps.mobile.http-server 8788
```

Open **`http://127.0.0.1:8788`** in your browser.

### 2b. Option A′ — Run on the JVM with datom.world `dao.stream.http`

The HTTP server can also run on the JVM Clojure runtime using the **`dao.stream.http`** boundary from the [datom.world](https://github.com/sonwh98/datomworld) repo (`dao.stream.http`, `dao.stream.http.wire`, `dao.stream.http.jvm` over http-kit, `dao.stream` + `dao.stream.ringbuffer` media, `dao.host.bytes` / `dao.host.text`). Those seven namespaces are vendored verbatim under `mobile-core/vendor/dao-stream/` (see `NOTICE.md`). Requests arrive as `:http/request` events on an ingress ringbuffer; the owner loop answers each via the same `http-server/handler` by appending `:http/head` / `:http/chunk` / `:http/end` effects to the egress ringbuffer, and `dao.stream.http/egress-step` writes them to http-kit sockets.

*(`dao.stream.http` needs `java.nio` via `dao.host.text`, so this path is JVM-only; Jolt keeps the `dao-http` server above.)*

```bash
cd datom-maps/mobile-core

# With the Clojure CLI:
clojure -M:dao-stream -m datom.maps.mobile.http-dao 8788
```

Without the CLI, run it straight from the jars (Clojure 1.11.1, data.json 2.5.0, http-kit 2.8.0):

```bash
CP="src:../ios/resources:vendor/dao-stream:$HOME/.m2/repository/org/clojure/clojure/1.11.1/clojure-1.11.1.jar:$HOME/.m2/repository/org/clojure/spec.alpha/0.3.218/spec.alpha-0.3.218.jar:$HOME/.m2/repository/org/clojure/core.specs.alpha/0.2.62/core.specs.alpha-0.2.62.jar:$HOME/.m2/repository/org/clojure/data.json/2.5.0/data.json-2.5.0.jar:$HOME/.m2/repository/http-kit/http-kit/2.8.0/http-kit-2.8.0.jar"
DATOM_STORAGE_DIR=/tmp/datom-maps java -cp "$CP" clojure.main -m datom.maps.mobile.http-dao 8788
```

Open **`http://127.0.0.1:8788`** in your browser.

---

### 3. Option B — Clone Side-by-Side with `dao-http` & Compile a Native Binary

If you want to hack on [`dao-http`](https://github.com/cannotkenpute/dao-http) alongside `datom-maps`, use the `dao-http` CLI process manager, or compile `datom.maps` into a standalone native executable:

```bash
# 1. Clone both repositories side-by-side in the same parent folder
git clone https://github.com/cannotkenpute/dao-http.git
git clone https://github.com/cannotkenpute/datom-maps.git

# 2. (Optional) Compile the standalone dao-http CLI binary
cd dao-http
jolt build -m dao-http.cli -o dao-http
cd ..

# 3. Run datom-maps directly against your local ../dao-http checkout
cd datom-maps/mobile-core
jolt -M:http-local -m datom.maps.mobile.http-server 8788
```

#### Compile `datom.maps` Into a Standalone Native Binary

Using Jolt's native compiler (`--closed-world --no-trace --boot small --opt`), you can compile the entire Clojure core + `dao-http` server into a single native binary (~10 MB) that starts instantly without source files or `jolt` installed:

```bash
cd datom-maps/mobile-core

jolt -A:http-local build \
  -m datom.maps.mobile.http-server \
  -o datom-maps-server \
  --boot small --opt --closed-world --no-trace

# Run your compiled native binary from anywhere inside mobile-core/
./datom-maps-server 8788
```

*(Note: Run `./datom-maps-server` from `mobile-core/` so relative paths to `../ios/resources/places.json` and `../ios/resources/search.edn` resolve cleanly, and optionally set `DATOM_STORAGE_DIR="$HOME/.datom-maps"` to choose where local state is stored.)*

---

### 4. Access from Phones, Tablets & Other Devices on Your Network

To use your self-hosted `dao-http` instance from your phone or tablet over Wi-Fi / Tailscale:
- In `mobile-core/src/datom/maps/mobile/http_server.clj`, change `:host "127.0.0.1"` to `:host "0.0.0.0"` (or expose port `8788` over **Tailscale Serve** / **Caddy** / **ngrok** with HTTPS so mobile browsers enable the `navigator.geolocation` GPS prompt on non-localhost origins).

---

### 5. Build & Sideload the Native iOS App (`.ipa`)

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

### 6. Build the Native Android App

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
- **Overture Maps Foundation** — Open place & map datasets
- **OpenStreetMap** — © OpenStreetMap contributors (ODbL)
- **Public Routing, Tiles & Geocoding** — Esri World Imagery, OpenTopoMap, OSRM, Nominatim, and open civic datasets

---

## License

Released into the public domain with **no conditions** under **[The Unlicense](LICENSE)** (`SPDX: Unlicense`). Third-party map datasets (such as OpenStreetMap under ODbL and Overture Maps datasets) retain their respective upstream data licenses.
