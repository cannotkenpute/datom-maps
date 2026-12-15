# datom.maps — Terms of Service

**Last updated:** 2026-12-15

datom.maps is open-source software published under **The Unlicense** (public domain, `SPDX: Unlicense`): https://github.com/cannotkenpute/datom-maps. It is built on **datom.world** — an architecture in which data lives in append-only streams of immutable tuples (`datom.world/d5` datoms) and is interpreted by many independent clients. There is no company, no account database and no central operator behind datom.maps. These terms describe what the software does, what you control, and what you are responsible for.

## 1. No central operator; you run your own copy

Anyone may run, fork, modify, host or delete datom.maps at any time. Each running instance is operated by whoever runs it (a "node"), not by us. A node stores its own data on its own machine and answers its own URLs. When you use a node, you are using the software as deployed by that operator.

## 2. Your data is yours — and no one else can control it

You are the only party who controls the data associated with your wallet and your device:

- **Nothing is written to a central account database.** Your profile, saved places, recent searches, settings, wallet connection, contributions and storefronts are kept in local files on the node you use (or, where you choose to publish, in the datom.world streams you publish to).
- **You are identified by your self-custodied Algorand wallet.** With Pera Wallet, the private keys never leave your device or the wallet app; neither we nor the node ever receive your seed phrase. Connecting a wallet tells the app only your public address.
- **You can export everything at any time.** "Your data in datom.maps (d5)" in the account menu exports your personal state as a canonical `datom.world/d5` document — content-addressed datoms you can take elsewhere.
- **You can delete your local data** by deleting the node's storage directory (`DATOM_STORAGE_DIR`, e.g. `wallet.edn`, `saved.edn`, `recents.edn`, `settings.edn`, `contributions.edn`, `storefronts/`). Nobody can do this for you or to you.
- **Nobody else can change your data.** There is no admin override. What you write, you own; a node operator can disable, reset or delete its own copy of the software, but they cannot alter what you already exported or published.

The same rule cuts both ways: **no one can recover data for you either**. If you lose your wallet, your device, or a node's storage, the data in those places is gone. We cannot reset a wallet, restore a lost key, or undelete a deleted database. Keep your own backups (the d5 export is the portable form).

## 3. What is stored, and where

- **Local node storage:** the node you use persists your state in EDN/JSON files under its storage directory, plus the static catalog resources shipped with the software (`ios/resources/`).
- **datom.world publication (optional):** when you publish content to a datom.world stream or node (for example a storefront, an order, a contribution), it becomes a content-addressed immutable datom that other nodes may index, mirror or replicate. **Published datoms are permanent by design: append-only means they cannot be edited or deleted from the stream.** Publish only what you are willing to make public forever.
- **The Algorand blockchain:** payments (ALGO, USDC ASA 31566704, or ATLS for reviews) are public, permanent, and outside anyone's control. Transactions are signed by your wallet and broadcast to Algorand — not to us.

## 4. Third-party services the software talks to

To work, the interface fetches public resources directly from third parties (listed here so you know, not because we control them):

- **Map tiles and geodata:** Esri World Imagery / World Street Map, OpenTopoMap, OpenStreetMap France (HOT / Cycle), OpenStreetMap contributors.
- **Geocoding, routing and search:** Nominatim, OSRM, public Overture/OSM datasets.
- **Algorand:** public AlgoNode endpoints (`mainnet-api.algonode.cloud`), the Algorand network, and the Pera WalletConnect bridge (Pera-hosted).
- **Libraries:** Leaflet, algosdk, `@perawallet/connect`, the datom.world JS client bundles (served from CDNs on demand).
- **Photos:** Unsplash stock images for curated cities.

Your browser contacts these services directly; we do not proxy or receive that traffic. Each has its own terms and privacy practices. If you cannot accept one, do not deploy or use a node that loads it (the software is open — remove or replace the resource in your copy).

## 5. Wallet, payments and financial activity

- The software never holds, custodies or transmits your keys or funds. Pera Wallet and the Algorand network execute transactions; you (your wallet) authorize every one.
- ALGO, USDC (ASA 31566704) and ATLS prices, orders and storefront payments are between buyer and merchant directly on-chain. **We are not a party to any sale, are not a payment processor, and cannot reverse, refund or recover a transaction.** Disputes are between the parties; the blockchain record is the evidence.
- Review contributions cost 5 ATLS, sent directly from your wallet to the treasury address shown in the app.
- Nothing here is financial, legal or tax advice. You are responsible for complying with the laws that apply to you (including sales, consumer, tax and sanctions rules relevant to anything you sell or publish).

## 6. Acceptable use

You may use, fork and modify the software freely under the Unlicense. When you run a node or publish to datom.world, you agree not to use it to publish or transact unlawful content (including content that infringes others' rights, or that harms minors), to defraud, or to impersonate another person or wallet. Since the software is uncontrolled, these obligations bind **you as the publisher**, not an operator.

## 7. No warranty; limitation of liability

The software is provided **"as is", without warranty of any kind**, express or implied, including merchantability, fitness for a particular purpose, and non-infringement. Data may be lost (storage failure, operator reset, your own deletion); third-party services may be unavailable or change; published datoms cannot be withdrawn. To the maximum extent permitted by law, no contributor or node operator is liable for damages arising from use of the software — direct, indirect, incidental or consequential.

## 8. Changes; license

These terms may be updated in the repository's history; the current version lives at `TERMS.md` in the repo. The software itself remains under The Unlicense. Vendored `mobile-core/vendor/dao-stream/` files retain their upstream license (GPL-2.0 with the datom.world exception). If any part of these terms conflicts with the Unlicense, the Unlicense governs the software's use.

Questions or proposals: open an issue or pull request at https://github.com/cannotkenpute/datom-maps.
