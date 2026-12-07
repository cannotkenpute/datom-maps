(ns datom.maps.mobile.catalog
  (:require [clojure.data.json :as json]
            [clojure.string :as str])
  (:import (java.io File)
           (java.net URLDecoder)))

(def default-center {:lat 39.9552 :lng -75.1560})
(def ^:private featured ["Food & Drink" "Shopping" "Groceries & Markets" "Health & Wellness" "Travel & Transport"])
(defn load-places [path]
  (let [places (json/read-str (slurp path :encoding "UTF-8"))]
    (when-not (and (vector? places) (every? #(and (map? %) (string? (get % "id"))) places))
      (throw (ex-info "Invalid places catalog" {})))
    places))
(defn categories [places]
  (let [found (into #{} (keep #(let [c (get % "category_group")] (when (and (string? c) (not (str/blank? c))) c))) places)]
    (vec (concat ["All categories"] (filter found featured) (sort (remove (set featured) found))))))
(defn bounds [places]
  (let [coords (keep (fn [p] (let [a (get p "lat") o (or (get p "lng") (get p "lon"))]
                               (when (and (number? a) (number? o)) [a o]))) places)]
    (when (seq coords) {:south (apply min (map first coords)) :north (apply max (map first coords))
                        :west (apply min (map second coords)) :east (apply max (map second coords))})) )
(defn center [places]
  (if-let [b (bounds places)] {:lat (/ (+ (:south b) (:north b)) 2.0) :lng (/ (+ (:west b) (:east b)) 2.0)} default-center))
(defn by-id [places id] (first (filter #(= id (get % "id")) places)))
(defn decode [s] (URLDecoder/decode (str/replace (or s "") "+" "%2B") "UTF-8"))
(defn deep-link-id [url]
  (let [path (try (if (str/starts-with? url "/") url (.getRawPath (java.net.URI. url))) (catch Exception _ url))
        parts (remove str/blank? (str/split (or path "") #"/"))]
    (when (and (= "maps" (first parts)) (contains? #{2 3} (count parts))
               (or (= 2 (count parts)) (= "mobile" (second parts))))
      (decode (last parts)))))
