(ns datom.maps.mobile.search
  (:require [clojure.edn :as edn]
            [clojure.string :as str])
  (:import (java.text Normalizer Normalizer$Form)))

(defn normalize [s]
  (-> (Normalizer/normalize (str/lower-case (str (or s ""))) Normalizer$Form/NFD)
      (str/replace #"\p{M}+" "")
      (str/replace "đ" "d")
      (str/trim)))

(defn load-index [path] (edn/read-string (slurp path :encoding "UTF-8")))

(defn- score-place [p row q tokens]
  (let [name-str (normalize (get p "name" ""))
        cat-str (normalize (or (get p "category_group") (get p "category") ""))
        addr-str (normalize (get p "address" ""))
        brand-str (normalize (get p "brand" ""))
        full-text (if row
                    (str (first row) " " name-str " " cat-str " " addr-str)
                    (str name-str " " brand-str " " cat-str " " (normalize (get p "category" "")) " " addr-str))]
    (when (every? #(str/includes? full-text %) tokens)
      (cond
        (= name-str q) 100
        (str/starts-with? name-str q) 70
        (str/includes? (str " " name-str) (str " " q)) 50
        (str/includes? name-str q) 35
        (every? #(str/includes? name-str %) tokens) 25
        (str/includes? cat-str q) 15
        :else 5))))

(defn matching [places rows {:keys [query category source status]}]
  (let [q (normalize query)
        tokens (if (empty? q) [] (str/split q #"\s+"))
        indexed (into {} (keep (fn [r] (when (and (vector? r) (<= 5 (count r))) [(nth r 4) r])) rows))
        scored (keep (fn [p]
                       (let [id (get p "id")
                             row (get indexed id)
                             cat (or (second row) (get p "category_group" ""))
                             src (or (nth row 2 nil) (get p "source" ""))
                             st (or (nth row 3 nil) (get p "status" ""))]
                         (when (and (or (nil? category) (= "All categories" category) (= category cat))
                                    (or (nil? source) (= source src))
                                    (or (nil? status) (= status st)))
                           (if (empty? tokens)
                             [0 p]
                             (when-let [sc (score-place p row q tokens)]
                               [sc p])))))
                     places)
        ordered (if (empty? tokens)
                  (map second scored)
                  (map second (sort-by (fn [[sc p]] [(- sc) (get p "name" "")]) scored)))]
    {:place_ids (mapv #(get % "id") ordered)
     :places (vec ordered)
     :count (count ordered)}))
