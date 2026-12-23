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

(deftest rich-fields-and-photos-persist
  (with-dir [dir]
    (let [store (places/open-store dir [])
          rich {"name" "Cafe Test" "category" "restaurant" "lat" 39.95 "lon" -75.16
                "category_group" "Food & Drink" "address" "123 Main St"
                "phone" "+12151230000" "website" "https://example.com"
                "opening_hours" "Mo-Su 09:00-18:00" "description" "A test cafe."
                "photo_urls" ["https://example.com/a.jpg" "https://example.com/b.jpg"]}
          resp (places/create-response! store (json/write-str rich))
          place (get (json/read-str (:body resp)) "place")]
      (is (= 201 (:status resp)))
      (is (= "Food & Drink" (get place "category_group")))
      (is (= "123 Main St" (get place "address")))
      (is (= "+12151230000" (get place "phone")))
      (is (= "https://example.com" (get place "website")))
      (is (= "Mo-Su 09:00-18:00" (get place "opening_hours")))
      (is (= "A test cafe." (get place "description")))
      (is (= ["https://example.com/a.jpg" "https://example.com/b.jpg"] (get place "photo_urls"))))))

(deftest invalid-fields-rejected
  (with-dir [dir]
    (let [store (places/open-store dir [])
          bad-phone {"name" "X" "category" "Y" "lat" 40 "lon" -75 "phone" "<script>"}
          bad-photo {"name" "X" "category" "Y" "lat" 40 "lon" -75 "photo_urls" ["not-a-url"]}
          bad-photo2 {"name" "X" "category" "Y" "lat" 40 "lon" -75 "photo_urls" ["a" "b" "c" "d" "e" "f" "g"]}]
      (is (= 400 (:status (places/create-response! store (json/write-str bad-phone)))))
      (is (nil? (get (json/read-str (:body (places/create-response! store (json/write-str bad-photo)))) "place")))
      (is (= 400 (:status (places/create-response! store (json/write-str bad-photo2))))))))

