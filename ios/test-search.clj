(require '[clojure.edn :as edn] '[datom.maps.query :as query])
(load-file "../public/search.clj")
(let [rows (edn/read-string (slurp "resources/search.edn"))
      expected (mapv #(nth (nth rows %) 4) (matching-indices rows "noodles" "" "" ""))
      actual (query/place-ids rows "noodles")]
  (assert (seq expected))
  (assert (= expected actual))
  (assert (= actual (query/place-ids rows "  NOODLES  ")))
  (assert (empty? (query/place-ids rows "zzzz-no-such-place-zzzz")))
  (doseq [[q category source status] [["" "" "" ""]
                                       ["noodles" "Food & Drink" "datom.maps" ""]
                                       ["" "" "" "unknown"]
                                       ["" "Shopping" "" "open"]
                                       ["" "" "wrong-source" ""]]]
    (assert (= (matching-indices rows q category source status)
               (query/matching-indices rows q category source status))))
  (assert (= 80 (count (query/place-ids (vec (repeat 90 ["noodles" "" "" "" "id"])) "noodles"))))
  (println "Jolt search and filter parity passed; matching place IDs:" (count actual)))
