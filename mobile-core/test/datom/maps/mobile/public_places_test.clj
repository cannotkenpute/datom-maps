(ns datom.maps.mobile.public-places-test
  (:require [clojure.data.json :as json]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is]]
            [datom.maps.mobile.public-places :as places]))

(def sample {"name" "Local Library" "category" "Library" "lat" 40 "lon" -75})
(defn temp-dir [] (.toFile (java.nio.file.Files/createTempDirectory
                             "public-places-test" (make-array java.nio.file.attribute.FileAttribute 0))))
(defmacro with-dir [[d] & body]
  `(let [~d (temp-dir)] (try ~@body (finally (doseq [f# (reverse (file-seq ~d))] (io/delete-file f#))))))

(deftest anonymous-place-survives-reopening
  (with-dir [dir]
    (let [store (places/open-store dir [])
          resp (places/create-response! store (json/write-str sample))
          place (get (json/read-str (:body resp)) "place")
          events (json/read-str (slurp (first (filter #(.endsWith (.getName %) ".d5.json") (file-seq dir)))))]
      (is (= 201 (:status resp)))
      (is (= sample (select-keys place (keys sample))))
      (is (= "community" (get place "source")))
      (is (= [place] (places/created-places (places/open-store dir []))))
      (is (every? #(and (= 5 (count %)) (= (get place "id") (first %))
                        (= "anonymous" (get (last %) "actor"))) events)))))
