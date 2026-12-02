(ns datom.maps.query
  (:require [clojure.string :as str]))

(defn place-ids [rows input]
  (let [q (str/lower-case (str/trim (or input "")))]
    (if (empty? q)
      []
      (into [] (comp (keep (fn [[hay _category _source _status id]]
                             (when (str/includes? hay q) id)))
                     (take 80)) rows))))
