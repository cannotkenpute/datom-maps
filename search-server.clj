(require '[clojure.edn :as edn])
(load-file "public/search.clj")
(def rows (edn/read-string (slurp "places-index.edn")))
(println "READY")
(flush)
(loop []
  (when-let [line (read-line)]
    (try
      (let [[q category source status] (edn/read-string line)]
        (prn (matching-indices rows q category source status)))
      (catch Exception e (println "ERROR" (.getMessage e))))
    (flush)
    (recur)))
