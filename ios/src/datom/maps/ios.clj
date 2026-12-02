(ns datom.maps.ios
  (:require [clojure.edn :as edn]
            [datom.maps.query :as query]
            [jolt.ffi :as ffi]))

(ffi/defcfn index-path "datom_maps_search_index_path" [] :string)
(ffi/defcfn set-search "datom_maps_set_search" [:pointer] :void)
(ffi/defcfn search-result "datom_maps_search_result" [:string] :void)
(ffi/defcfn run-map "datom_maps_run" [] :void)

(defn -main [& _]
  (when-let [path (index-path)]
    (try
      (let [rows (edn/read-string (slurp path))]
        (when (seq rows)
          (set-search
            (ffi/foreign-callable
              (fn [text]
                (doseq [id (query/place-ids rows text)]
                  (search-result id)))
              [:string] :void))))
      (catch Exception error
        (binding [*out* *err*]
          (println "Could not load datom.maps search index:" (.getMessage error))))))
  (run-map))
