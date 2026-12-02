(defn matching-indices [rows q category source status]
  (->> rows
       (keep-indexed
         (fn [i [hay c s st]]
           (when (and (or (= category "") (= c category))
                      (or (= source "") (= s source))
                      (or (= status "") (= st status)
                          (and (= status "unknown") (= st "")))
                      (or (= q "") (clojure.string/includes? hay q)))
             i)))
       (into [])))
