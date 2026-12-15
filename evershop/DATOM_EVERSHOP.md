# datom-mode EverShop (zero SQL)

EverShop's storefront data layer backed entirely by the datom HTTP store (`datom.world/d5` datoms). No Postgres, no `@evershop/postgres-query-builder`.

## Files (`packages/evershop/src/modules/datom/`)
- `client.ts` — fetch client for the datom HTTP API (`DATOM_URL`, default `http://127.0.0.1:8789`): `health/getEntity/getAttr/txMany/putEntity/retract/queryPrefix/queryEntities/d5`.
- `store.ts` — data layer: settings, products, categories, customers (= `user:<algorand-address>`), admins, carts, cart items, checkout, orders, order items, activities, payment transactions, addresses. All via datoms.
- `standalone.ts` — standalone Express server (port `PORT`, default 3006) exposing `POST /api/graphql` (datom schema: `products`, `product(id|uuid|sku)`, `productSearch`, `setting`, `cart`, `order`, `orders`, `customers`; mutations `createProduct/updateProduct/deleteProduct`, `createCart/addCartItem/updateCartItemQty/removeCartItem/setCartPaymentMethod`, `checkout`, `updateOrderStatus`, `markOrderAlgorandPaid`, `saveSetting`) and REST `/api/carts`, `/api/cart/:id/items`, `/api/cart/:id/paymentMethods`, `/api/carts/:id/checkout`, `/api/orders`, `/api/orders/:uuid`, `/api/setting`, `/api/products`, `/health`. Imports express + graphql only — no pg.
- `seed.ts` — writes `setting:store` + 3 demo products (SKUs `ALGO-COFFEE`, `DATOM-TEE-M`, `LEDGER-HW`) as datoms.

## Run
```bash
export PATH="$HOME/.hermes/tools/node-26.12.1-linux-x64/bin:$PATH"
# compile (swc, no tsc; .swcrc is at /tmp/dm-ed-b/.swcrc): see build note below
cd /tmp/dm-ed-b/evershop/packages/evershop
DATOM_URL=http://127.0.0.1:8789 node dist/modules/datom/seed.js
DATOM_URL=http://127.0.0.1:8789 PORT=3006 node dist/modules/datom/standalone.js
```
Compile: `../../node_modules/.bin/swc src/modules/datom -d /tmp/dm-ed-b/swctmp --config-file /tmp/dm-ed-b/.swcrc` then copy `swctmp/src/modules/datom/*.js` to `dist/modules/datom/` (swc keeps the `src/modules/datom` path prefix in -d output).

## Datom schema (entity -> attrs)
- `setting:store` -> `setting/storeName`, `setting/storeEmail`, `setting/algorandPaymentStatus` (1=enabled), `setting/algorandMerchantAddress`, `setting/algorandNetwork`, `setting/algorandUsdcAssetId`, ...
- `product:<uuid>` (or `shop:<slug>/product:<uuid>` when `DATOM_STORE_SLUG` set) -> `product/uuid|name|sku|status|price|price_algo|price_usdc|no_shipping_required|description|thumbnail|inventory|...` (prices in ALGO/USDC micro units ints)
- `category:<uuid>` -> `category/uuid|name|...`
- `user:<algorand-address>` -> `customer/address|email|full_name|created_at|updated_at`
- `admin:<uuid>` -> `admin/uuid|email|name|status`
- `cart:<uuid>` -> `cart/uuid|status|currency|customer_email|customer_full_name|customer_address|payment_method|sub_total|grand_total|total_qty|no_shipping_required|item_uuids`; items at `cart:<uuid>/item:<itemUuid>` -> `cart_item/product_id|product_sku|product_name|product_price|qty|line_total|...`
- `order:<uuid>` -> `order/uuid|order_number|status|payment_status|payment_method|payment_method_name|pay_asset|total|total_algo|total_usdc|grand_total|customer_id|customer_address|customer_email|no_shipping_required|items|activities|payment_transactions|placed_at|created_at|updated_at`
  - algorand checkout: `status=processing`, `payment_status=algorand_pending`, `payment_method=algorand`, `payment_transactions[0] = {transaction_id: "algorand-pending-<uuid>", payment_action: "authorize", status: "pending"}`; `markOrderAlgorandPaid(uuid, txId)` appends a capture tx and sets `algorand_paid`.
- Addresses are embedded in cart/order `customer_address`; a `customer_address` is the wallet identity carried through the flow.

## Verified E2E (curl, against a throwaway stub of the wire API at :8789 — no Postgres running)
1. `GET /health` -> `{"ok":true,"mode":"datom",...}`
2. `{ products { items { sku uuid name price { regular { value } } } total } }` -> 3 seeded products from datoms.
3. `{ setting { storeName storeEmail algorandPaymentStatus algorandMerchantAddress } }` -> values from `setting:store`.
4. `mutation createCart` -> uuid; `addCartItem(ALGO-COFFEE,2)` (+24), `addCartItem(DATOM-TEE-M,1)` -> grandTotal 49, totalQty 3, noShippingRequired true.
5. `setCartPaymentMethod(algorand)` -> availablePaymentMethods `[{code: algorand, ...}]`.
6. `checkout(cartId, paymentMethod:"algorand", payAsset:"USDC")` -> order `f62aff25...` status processing / paymentStatus algorand_pending / totalAlgo 49000000 / items / activity / authorize transaction.
7. `GET http://127.0.0.1:8789/entity/order:<uuid>` -> all `order/*` datoms; `/d5/order:<uuid>` d5 doc; `/query?prefix=order:&attr=order/status` -> `["order:..","order/status","processing",tx]`; `user:<address>` entity written; cart status set to 0 (replay checkout -> "Cart is not active").
8. `{ order(uuid) { ... } }` + `{ orders { total items } }` read back from datoms.

## NOT converted yet (still SQL-bound in the full EverShop app)
- The full `packages/evershop/dist/bin/start/index.js` boot path: `lib/postgres/connection.js` pool is initialised at module load, all core resolvers in `modules/*/graphql/types/**/*.resolvers*.ts` and REST services (`modules/checkout/services/*`, `modules/oms/services/*`, `modules/catalog/services/*`), admin GraphQL (`/api/admin/graphql`), sessions/auth, pricing/tax/shipping/promotions, `setting/services/setting.ts`, `bootstrap.ts` hooks (incl. algorand module hooks — the algorand logic is re-implemented in `datom/store.ts checkoutCart`), on-chain verification endpoint `/algorand/verify`, SSR page middleware (`pages/global/[buildQuery]graphql[response].js`), and all SQL schema/migrations/seed.
- Datom-mode GraphQL is served by `datom/standalone.ts` on its own port, not by mounting into the existing `/api/graphql` route inside the pg-initialised app. The original EverShop app still needs Postgres to boot.
- Multi-tenant `shop:<slug>/product:<uuid>` prefix support exists in `store.ts` (`DATOM_STORE_SLUG`) but is not wired to per-wallet storefront routing/admin auth.
- Order addresses are embedded, not `order_address` entities; shipments, refunds, coupons/promotions, tax classes, metafields, variants/options, images beyond `thumbnail` are not modelled.
- No cart merging / `myCart` session cookie flow (carts are addressed by uuid).
