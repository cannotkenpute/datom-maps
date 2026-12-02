(ns datom.maps.query
  (:require [clojure.string :as str]))

(defn- matcher [q category source status]
  (fn [[hay c s st]]
    (and (or (empty? category) (= c category))
         (or (empty? source) (= s source))
         (or (empty? status) (= st status) (and (= status "unknown") (= st "")))
         (or (empty? q) (str/includes? hay q)))))

(defn matching-indices [rows q category source status]
  (let [match? (matcher q category source status)]
    (into [] (keep-indexed (fn [index row] (when (match? row) index))) rows)))

(defn place-ids
  ([rows input] (place-ids rows input (constantly true)))
  ([rows input visible?]
   (let [q (str/lower-case (str/trim (or input "")))]
     (if (empty? q)
       []
       (into [] (comp (filter (matcher q "" "" ""))
                      (map #(nth % 4))
                      (filter visible?)
                      (distinct)
                      (take 80)) rows)))))
