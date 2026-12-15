# Wallet auth + multi-tenant storefronts (datom-only, no SQL)

EverShop fork modules (working copy `/tmp/dm-ed-c/evershop`):

- `packages/evershop/src/modules/wallet/services/auth.ts` — nonce + ed25519
  verify + HMAC-signed `shop_sid` session cookie + datom session store.
- `packages/evershop/src/modules/storefronts/services/storefrontRepo.ts` —
  the ONLY place that reads/writes storefront, item, order, tx datoms.
- `packages/evershop/src/modules/storefronts/services/verifyPayment.ts` —
  Algorand indexer tx verification (no SQL; replay guard via `tx:<txid>`).
- `packages/evershop/src/modules/storefronts/services/pages.ts` — server
  rendered HTML for `/`, `/s/:slug`, `/account/storefronts` (Pera
  WalletConnect + algosdk from esm.sh, mainnet).
- `packages/evershop/src/modules/storefronts/standalone.ts` — standalone
  Express app that mounts ONLY these routes (no pg import, no EverShop core).
- `packages/evershop/src/modules/datom/client.ts` — datom store client.

## Run

```
bash rebuild.sh          # swc compile wallet/storefronts/datom -> dist/modules
DATOM_STORE_DIR=./datoms PORT=3007 node packages/evershop/dist/modules/storefronts/standalone.js
node verify.mjs http://127.0.0.1:3007   # 46 checks including 403 ownership
```

## Storage: datoms only

`client.ts` speaks the sibling datom store wire API when `DATOM_STORE_URL` is
set (`POST /tx`, `POST /retract`, `GET /entity/<e>`, `GET /query?prefix=&attr=`,
`GET /d5/<e>`), default `http://127.0.0.1:8789`. When it is unset it writes
the SAME `[e a v]` datoms to `DATOM_STORE_DIR/datoms.jsonl` (last write wins,
retract lines drop an attr). Verified in `jsonl` mode (the 8789 service was
not up during verification); switching to the HTTP store is just setting
`DATOM_STORE_URL` — no other code changes.

Entities: `shop:<slug>`, `shop:<slug>/item:<id>`, `order:<slug>/<id>`,
`order:<slug>/<id>/event:<ts>-<status>`, `tx:<txid>`, `user:<addr>`,
`nonce:<addr>`, `session:<sid>`.
Attrs: `shop/{slug,name,blurb,template,owner,status,branding,payments,items,
created_at,updated_at,published_at}`, `item/{id,name,group,desc,price_algo,
price_usdc,price_atls}`, `order/{id,shop,status,items,total,pay_asset,pay_to,
buyer,tx_id,note,created_at,updated_at}`, `wallet/{nonce,nonce_expires,
nonce_consumed_at,last_login}`, `session/{address,created_at,expires_at}`.

## Routes

Wallet: `POST /api/wallet/nonce {address}` · `POST /api/wallet/verify
{address,signature,nonce}` → Set-Cookie `shop_sid` · `GET /api/wallet/me` ·
`POST /api/wallet/logout`.

Storefronts (owner-scoped via the cookie; wallet must equal `shop:owner`):
`GET /api/storefronts?owner=<addr>` · `POST /api/storefronts` ·
`GET /api/storefronts/:slug` · `POST /api/storefronts/:slug/items` ·
`DELETE /api/storefronts/:slug/items/:id` · `POST /api/storefronts/:slug/publish` ·
`POST /api/storefronts/:slug/orders` · `GET /api/storefronts/:slug/orders` ·
`POST /api/storefronts/:slug/orders/:id/status` ·
`POST /api/storefronts/:slug/orders/:id/tx`.

Pages: `GET /s/:slug` (public storefront + Pera checkout; draft only visible
to owner) · `GET /account/storefronts` (merchant console, signed-in wallet).
