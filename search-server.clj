(require '[clojure.edn :as edn] '[datom.maps.query :as query])
(def rows (edn/read-string (slurp "places-index.edn")))
(println "READY")
(flush)
(loop []
  (when-let [line (read-line)]
    (try
      (let [[q category source status] (edn/read-string line)]
        (prn (query/matching-indices rows q category source status)))
      (catch Exception e (println "ERROR" (.getMessage e))))
    (flush)
    (recur)))
