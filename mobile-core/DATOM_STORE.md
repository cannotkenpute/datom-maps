# datom store — datom.world dao.space over EverShop data

Everything is a datom. The store engine is **datom.world's own `dao.space`**
(vendored verbatim in `vendor/dao-space`, see its NOTICE.md); no SQL, no bespoke
log format. `mobile-core/src/datom/maps/mobile/datom_store.clj` is a thin
adapter; `datom_http.clj` is the JSON wire over it.

## Engine (vendored)
`dao.space.transact/prepare-tx` (tx-data -> canonical d5 datoms `[e a v t m]`,
tempids, cardinality-one implicit retractions, unique checks, monotonic `t`) ·
`dao.space.query` (`relation`, `current`, `match`, `q`, `pull`) ·
`dao.space.query.datomic/q` (Datalog `[:find ?e ?n :where [?e :shop/name ?n]]`) ·
`dao.space.store/open` (durable dir: `content.jing`, `HEAD`, `lock`) ·
`dao.jing/materialize!` · `dao.datom` (`:db/retract 0`, `:db/assert 1`, 16+).

## Entities and attributes
- Entity ids are **integers** (>= 16; `dao.datom/first-user-id`). The map
  `shop:<slug>` -> id, `shop:<slug>/item:<itemId>` -> id, `order:<slug>/<orderId>`
  -> id lives in the `:entity/id` / `:entity/kind` attrs of that entity (e.g.
  `{:db/id 16 :entity/id "shop:pho" :entity/kind "shop" :shop/slug "pho"}`).
- Attributes are **namespaced keywords**; on the wire they are strings.
  Shops `:shop/name :shop/blurb :shop/slug :shop/template :shop/status
  :shop/pay :shop/branding :shop/attachment`; items `:item/id :item/name
  :item/group :item/desc :item/price_algo :item/price_usdc :item/shop`;
  orders `:order/id :order/shop :order/items :order/total :order/pay_asset
  :order/pay_to :order/buyer :order/status :order/tx_id :order/created_at`;
  schema: `:db/ident :db/valueType :db/cardinality :db/unique` (schema wrapper
  in `dao.space.schema`, not required for the embedded store).
- Values: string / number / bool / string-keyed maps / vectors.

## Adapter API (`datom.maps.mobile.datom-store`)
`(open-store! {:dir d})` · `(transact! [{:db/id 16 :shop/name "Pho"}])` or
`(transact! [[16 "shop/name" "Pho"]])` -> `{:tx n :head sha256-.. :count k}` ·
`(retract! e a v)` (explicit `:db/retract` datom) · `(entity->map e)` ·
`(entity-attr e a)` · `(eavt-query {:entity e :attr a :value v})` ·
`(scan prefix attr)` · `(all-entities)` · `(query '[:find ...])` ·
`(fold datoms)` · `(d5-doc e)` · `(head)` · `(log-count)`.

## Persistence choice
The full d5 datom history (`[e a v t m]`, current + retracted) is written as
one content-addressed payload through `dao.space.store` (`dao.jing/materialize!`
-> `content.jing`) and `<dir>/datom-store.head` atomically replaces to
`{:address ..}`. Open = `dao.space.store/open` + `dao.jing/get` + wrap in
`dao.space.query/relation`; current state = `dao.space.query/current`. Full
snapshot per tx (O(n), crash-safe); `dao.space.store/HEAD` is left unused
because it expects a covered-index manifest.

## HTTP API (`datom.maps.mobile.datom-http`, port 8789, dir `DATOM_STORE_DIR` or `--dir`)
`GET /health` · `POST /tx {"datoms":[[16,"shop/name","Pho"]]}` ·
`POST /retract {"e":16,"a":"shop/name","v":"Pho"}` · `GET /entity/16` ·
`GET /entity/16/shop/name` · `GET /query?prefix=16&attr=shop/name` ·
`GET /q?q=[:find ?e ?n :where [?e :shop/name ?n]]` · `GET /d5/16`.
JSON keys are strings; attrs are `"shop/name"`; entity ids are integers.
Run: `java -cp "$CP" clojure.main -m datom.maps.mobile.datom-http 8789 --dir /path`.

## EverShop side (Node, sibling agent)
Node never opens the files. It talks to the HTTP API and maps EverShop
records: shop -> entity `:entity/id "shop:<slug>"`; item -> `:entity/id
"shop:<slug>/item:<itemId>"`; order -> `:entity/id "order:<slug>/<orderId>"`;
attribute `shop/name` <-> EverShop column `shop.name`. Reads: `GET /entity/<id>`
or `GET /q`; writes: `POST /tx` (batch datoms); deletes: `POST /retract`.
