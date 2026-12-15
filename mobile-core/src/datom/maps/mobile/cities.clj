(ns datom.maps.mobile.cities
  "Editorial 'Staff picks' cities catalog stored as datom.world/d5 datoms.

  A datom is a 5-tuple [entity attribute value tx metadata]; the whole
  catalog is one immutable document
    {\"protocol\":\"datom.world/d5\", \"version\":1, \"entity\":\"catalog:cities\",
     \"head\":\"blake3-...\", \"count\":N, \"datoms\":[[...], ...]}"
  (:require [clojure.data.json :as json]
            [clojure.string :as str]))

(def catalog-entity "catalog:cities")
(def catalog-meta {"protocol" "datom.world/d5" "datom/maps" "cities/v1"})

(def attr-order
  ["city/name" "city/country" "city/region" "city/lat" "city/lng"
   "city/blurb" "city/photo_url" "city/photo_credit" "city/photo_page" "city/source"])

(defn load-cities [path]
  (let [f (java.io.File. path)]
    (when (.exists f)
      (let [doc (json/read-str (slurp f :encoding "UTF-8"))]
        (when-not (and (map? doc)
                       (= "datom.world/d5" (get doc "protocol"))
                       (vector? (get doc "datoms"))
                       (every? #(and (vector? %) (= 5 (count %))) (get doc "datoms")))
          (throw (ex-info "Invalid cities datoms document" {:path path})))
        doc))))

(defn cities-json [doc]
  (if doc
    (json/write-str doc)
    (json/write-str {"protocol" "datom.world/d5" "version" 1
                     "entity" catalog-entity "count" 0 "datoms" []})))
