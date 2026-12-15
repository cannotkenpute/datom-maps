# Cities catalog — `datom.world/d5` design

"Staff picks" = a small editorial list of **cities** (not places) with a stock photo each. Unlike
`ios/resources/places.json` (flat place records), the cities catalog is stored *as datoms*: every
city field is an immutable `[entity attribute value tx metadata]` 5-tuple, matching `wallet.clj`
`user-datoms-json` (lines ~88-108) and the remote node (`blake3-<hex>` head, `count`). Existing
catalog: 1344 places, lat 39.951–39.959, lon -75.161–-75.152 (one city: Philadelphia).

## 1. Entity / attribute scheme

Entity id `"city:<key>"`, key = lowercase slug (`"city:philadelphia"`). Attributes are plain
strings (d5 values may be string/number/vector, like `user/saved_places`):

| attribute | value | example |
|---|---|---|
| `city/name` | string | `"Philadelphia"` |
| `city/country` | ISO 3166-1 alpha-2 | `"US"` |
| `city/region` | string, optional | `"Pennsylvania"` |
| `city/lat` / `city/lng` | number (deg) | `39.9526` / `-75.1652` |
| `city/blurb` | 1–2 sentence string | `"Chinatown, Arch St, and the Delaware waterfront."` |
| `city/photo_url` | https URL (stock photo) | `"https://images.unsplash.com/photo-...?w=1200"` |
| `city/photo_credit` | string, photographer | `"Photo: Jane Doe / Unsplash"` |
| `city/photo_page` | https URL, attribution page | `"https://unsplash.com/photos/..."` |
| `city/source` | string, provenance | `"editorial:staff-picks"` |

tx = seconds since epoch (`(quot (System/currentTimeMillis) 1000)`), one tx per catalog build so the
document is one immutable snapshot. Metadata map `{"protocol":"datom.world/d5","datom/maps":"cities/v1"}`
(`datom/maps` = per-app schema tag). One city = 10 consecutive datoms; order by `city:name` then attr order.

```json
{"protocol":"datom.world/d5","version":1,"entity":"catalog:cities","datoms":[
  ["city:philadelphia","city/name","Philadelphia",1765152000,{"protocol":"datom.world/d5","datom/maps":"cities/v1"}],
  ["city:philadelphia","city/country","US",1765152000,{"protocol":"datom.world/d5","datom/maps":"cities/v1"}],
  ["city:philadelphia","city/region","Pennsylvania",1765152000,{"protocol":"datom.world/d5","datom/maps":"cities/v1"}],
  ["city:philadelphia","city/lat",39.9526,1765152000,{"protocol":"datom.world/d5","datom/maps":"cities/v1"}],
  ["city:philadelphia","city/lng",-75.1652,1765152000,{"protocol":"datom.world/d5","datom/maps":"cities/v1"}],
  ["city:philadelphia","city/blurb","Chinatown, Arch St, and the Delaware waterfront.",1765152000,{"protocol":"datom.world/d5","datom/maps":"cities/v1"}],
  ["city:philadelphia","city/photo_url","https://images.unsplash.com/photo-1?w=1200",1765152000,{"protocol":"datom.world/d5","datom/maps":"cities/v1"}],
  ["city:philadelphia","city/photo_credit","Photo: Jane Doe / Unsplash",1765152000,{"protocol":"datom.world/d5","datom/maps":"cities/v1"}],
  ["city:philadelphia","city/photo_page","https://unsplash.com/photos/1",1765152000,{"protocol":"datom.world/d5","datom/maps":"cities/v1"}],
  ["city:philadelphia","city/source","editorial:staff-picks",1765152000,{"protocol":"datom.world/d5","datom/maps":"cities/v1"}]
]}
```

## 2. Storage + Clojure core (`cities.clj` → `ffi.clj` → `http_server.clj`)

Persist as **`ios/resources/cities.d5.json`** (the exact `catalog:cities` doc above; the `.d5` suffix
marks it as datoms, not a flat array). A flat `ios/resources/cities.json` (array of `{"id","name",
"country","region","lat","lng","blurb","photo_url","photo_credit","photo_page","source"}`) can be
derived for non-datom clients; the d5 file is the source of truth. New `mobile-core/src/datom/maps/mobile/cities.clj`:

```clojure
(ns datom.maps.mobile.cities (:require [clojure.data.json :as json] [clojure.string :as str]))
(def catalog-entity "catalog:cities")
(def catalog-meta {"protocol" "datom.world/d5" "datom/maps" "cities/v1"})
(defn load-cities [path]
  (let [doc (json/read-str (slurp path :encoding "UTF-8"))]
    (when-not (and (map? doc) (= "datom.world/d5" (get doc "protocol"))
                   (vector? (get doc "datoms"))
                   (every? #(and (vector? %) (= 5 (count %))) (get doc "datoms")))
      (throw (ex-info "Invalid cities datoms document" {})))
    doc))
(defn city-id [key] (str "city:" key))
;; one city record -> datoms in attr-order; nil fields dropped (sparse facts)
(defn city-datoms [{:keys [id name country region lat lng blurb photo_url photo_credit photo_page source]} tx]
  (let [e (city-id (str/lower-case id))]
    (->> [["city/name" name] ["city/country" country] ["city/region" region] ["city/lat" lat]
          ["city/lng" lng] ["city/blurb" blurb] ["city/photo_url" photo_url]
          ["city/photo_credit" photo_credit] ["city/photo_page" photo_page] ["city/source" source]]
         (keep (fn [[a v]] (when (some? v) [e a v tx catalog-meta]))) vec)))
(defn build-doc [cities tx]   ;; cities: keyword-keyed maps
  {"protocol" "datom.world/d5" "version" 1 "entity" catalog-entity
   "datoms" (vec (mapcat #(city-datoms % tx) (sort-by :name cities)))})
(defn cities-json [doc] (json/write-str doc))
```

`ffi.clj`: require `[datom.maps.mobile.cities :as cities]`, load once in `initialize!` beside `places`
(`(cities/load-cities (or (System/getenv "DATOM_CITIES_PATH") "../ios/resources/cities.d5.json"))` → `:cities`
in `runtime`; if absent keep `:cities nil` so `/api/cities` serves an empty doc), then add
`(defn cities-json [] (when-let [{:keys [cities]} @runtime] (cities/cities-json cities)))`.

`http_server.clj` `handler` `cond` — add right after the `/api/places` branch (~line 58):

```clojure
(and (= method :get) (= path "/api/cities"))
{:status 200
 :headers {"Content-Type" "application/json; charset=utf-8"
           "X-Datom-Protocol" "datom.world/d5"}
 :body (or (ffi/cities-json)
           "{\"protocol\":\"datom.world/d5\",\"version\":1,\"entity\":\"catalog:cities\",\"datoms\":[]}")}
```

`GET /api/cities` returns the whole `catalog:cities` d5 doc. For the Python static server (`serve.py`
`do_GET`), add `path == '/api/cities'` serving `ROOT/'ios/resources/cities.d5.json'` with the same header.

## 3. "Explicitly datoms" in the UI

- JSON carries `"protocol":"datom.world/d5"` top-level and in every datom's 5th element, plus the
  `X-Datom-Protocol` response header, so a consumer sees the d5 marker before parsing.
- Cities card (Staff picks list / city detail header): photo + name + country/region + blurb, and a
  small mono footer `<div class="d5-note">d5 datom · blake3 9f2c…a1</div>` with `title="catalog:cities · N datoms · tx 1765152000"`.
- Head after building the doc: canonical bytes `json.dumps(doc, sort_keys=True, separators=(',',':'),
  ensure_ascii=False).encode('utf-8')` (as stored), hash with **blake3** (`blake3` Python pkg / `b3sum`)
  → `blake3-<64hex>`; fallback `hashlib.sha256(...).hexdigest()` → `sha256-<64hex>`. Write it top-level
  as `"head":"blake3-<hex>"` and `"count":<n>` beside `protocol`/`version` (mirrors the live node
  `{"protocol":"datom.world/d5","head":"blake3-5871…","count":N}`). In Jolt `java.security.MessageDigest`
  is unavailable (verified), so ship the head computed at build time (Python) or add a `:jolt/provides`
  crypto lib — never hash inside the request handler.

## Touch list (design only — only this file was written)

1. `ios/resources/cities.d5.json` — new d5 doc (`catalog:cities`, incl. `head`/`count`).
2. `mobile-core/src/datom/maps/mobile/cities.clj` — new ns above.
3. `mobile-core/src/datom/maps/mobile/ffi.clj` — require, load in `initialize!`, `cities-json`.
4. `mobile-core/src/datom/maps/mobile/http_server.clj` — `GET /api/cities` branch + card note.
5. `serve.py` — optional `/api/cities` passthrough.
