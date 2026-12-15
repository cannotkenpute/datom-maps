# datom.maps — Privacy Policy

**Last updated:** 2026-12-15

datom.maps is open-source software (The Unlicense) with **no central server, no accounts and no analytics**. Privacy here is not a promise about how a company handles your data — it is a structural property: your data stays where you put it, and **no one except you can control it**.

## 1. The short version

- **We do not collect your data.** There is no datom.maps account system, no tracking pixels, no ad SDKs, no telemetry.
- **Your state lives on the node you use**, in files on that machine, and nothing is shared with us.
- **Your wallet is self-custodied (Pera Wallet).** We never see your seed phrase or private key; the app only ever holds your public address.
- **You can export everything as a `datom.world/d5` datom document, and delete local files at any time.**
- **If you choose to publish to datom.world, published datoms are public and permanent** (append-only, content-addressed — they cannot be edited or un-published).

## 2. What the app keeps, where, and who controls it

Identity is your Algorand wallet address. There is no email, phone number, or name unless you type one.

| Data | Where it lives | Who can see / change it |
| --- | --- | --- |
| Display name, avatar (256×256 data URL), saved places, recent searches, settings (distance unit, etc.) | Node local storage (`settings.edn`, `saved.edn`, `recents.edn`, `wallet.edn`) | **Only you** (via this node's UI); the node operator holds the file and can read/reset their copy, but cannot change what you export |
| Connected wallet address, connection method | Local `wallet.edn` + the Pera WalletConnect session (stored by the SDK in your browser's local storage) | Only you |
| Reviews and contributions | Local `contributions.edn`; when submitted through a datom node, they enter datom.world streams | You; published datoms are public |
| Storefronts and orders (local-first onboarding) | Local `storefronts/<slug>.edn` and `storefronts/<slug>.orders.edn` | You (the merchant wallet); draft/first publish is local unless you publish to datom.world |
| Export ("Your data in datom.maps (d5)") | A `datom.world/d5` JSON document you download | You — you can take it to any other node or app |

**What is not collected:** there is no device fingerprinting, no crash reporting, no usage analytics, no cookies set by datom.maps itself, no server-side user table. The node serves HTML/JSON to whoever asks; it does not build profiles of visitors.

## 3. Nobody else can control your data

- **Not the operator.** Running a node does not grant any administrative capability over your wallet, your exports or your identity. A node operator can stop or wipe *their* copy of the software and its storage directory, but that is all they can touch — anything you exported or published survives elsewhere.
- **Not us** (there is no "us" with a database).
- **You can always take it or delete it.** Export your state as d5 datoms from the account menu; delete the node's `DATOM_STORAGE_DIR` to remove local data. Note that deletion is irreversible and unrecoverable — no one has a backup to restore for you.
- **Only you can move money.** Payments (ALGO, USDC ASA 31566704, ATLS) are signed by your wallet on your device. No one can authorize, reverse or recover a transaction for you.

## 4. Third parties your browser contacts directly

To render the map and work with payments, the interface fetches public resources straight from these services — we do not proxy them, and we never receive that traffic. Each sees what any web request reveals (IP address, browser headers, and the URL): 

- **Tiles / map data:** Esri (`server.arcgisonline.com`), OpenTopoMap, OpenStreetMap France, OpenStreetMap contributors. Your map viewport (a tile coordinate range) is visible to the tile host.
- **Reverse geocoding / search / routing:** `nominatim.openstreetmap.org` (your search text and the coordinates you drop a pin at are sent), `router.project-osrm.org` (origin/destination you route), Overture/OSM data.
- **Algorand:** `mainnet-api.algonode.cloud` (you query your account and ATLS/USDC balances; you broadcast signed transactions), the Pera WalletConnect bridge (pair your session with the Pera app; the bridge sees the encrypted WalletConnect messages and your IP).
- **CDNs:** unpkg, jsDelivr/esm.sh (Leaflet, algosdk, `@perawallet/connect`, Datastar/dao client bundles), Unsplash (curated city photos). **External image URLs you or a storefront embed** load from their hosts.
- **The datom.world node(s) you configure** as data sources: they receive your queries (e.g. bbox requests) and anything you publish to them.
- **Blockchain:** any payment or published datom is public forever by design.

If your threat model cannot tolerate any of these, run the software offline / fork it and remove the relevant resource — the code is open.

## 5. WalletConnect and the Pera app

The login uses Pera Wallet's WalletConnect v1 flow (`@perawallet/connect`). A pairing session is established with the Pera-hosted bridge; the session URI (a pairing QR) and session identifier are kept in browser storage until you sign out or the Pera app revokes the session. The app never sees your keys. Signing out (`disconnectPeraWallet`) clears the local session. Pera Wallet's own privacy policy governs the wallet app.

## 6. Children

The software is not directed at children. Nothing verifies age; node operators and publishers are responsible for what they make accessible.

## 7. Changes

This policy is a file in the repository (`PRIVACY.md`); its full history is visible in git. Because there is no central service, changes take effect only in copies of the software that adopt them.

## 8. Contact

Open an issue at https://github.com/cannotkenpute/datom-maps — there is no other datom.maps recipient, by design.
