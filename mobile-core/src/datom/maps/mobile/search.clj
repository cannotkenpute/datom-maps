(ns datom.maps.mobile.search
  (:require [clojure.edn :as edn]
            [clojure.string :as str])
  (:import (java.text Normalizer Normalizer$Form)))
(defn normalize [s]
  (-> (Normalizer/normalize (str/lower-case (str (or s ""))) Normalizer$Form/NFD)
      (str/replace #"\p{M}+" "") (str/replace "đ" "d")))
(defn load-index [path] (edn/read-string (slurp path :encoding "UTF-8")))
(defn matching [places rows {:keys [query category source status]}]
  (let [q (normalize query)
        indexed (into {} (keep (fn [r] (when (and (vector? r) (<= 5 (count r))) [(nth r 4) r])) rows))
        hits (filter (fn [p]
                       (let [id (get p "id") row (get indexed id)
                             text (if row (first row) (normalize (str/join " " (map #(get p %) ["name" "brand" "category" "address"]))))
                             cat (or (second row) (get p "category_group" ""))
                             src (or (nth row 2 nil) (get p "source" ""))
                             st (or (nth row 3 nil) (get p "status" ""))]
                         (and (or (empty? q) (str/includes? text q))
                              (or (nil? category) (= "All categories" category) (= category cat))
                              (or (nil? source) (= source src)) (or (nil? status) (= status st))))) places)]
    {:place_ids (mapv #(get % "id") hits) :count (count hits)}))
