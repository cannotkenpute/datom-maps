(ns datom.maps.android-core-test
  (:require [clojure.data.json :as json]
            [clojure.test :refer [deftest is run-tests]]
            [datom.maps.android-core :as core]))

(def places-path (str (System/getProperty "user.dir") "/../../../ios/resources/places.json"))
(def search-path (str (System/getProperty "user.dir") "/../../../ios/resources/search.edn"))
(def sang-kee "place:osm:node1702834404")
(defn event [type args]
  (json/read-str (core/event type (json/write-str args)) :key-fn keyword))
(defn ids [places] (mapv :id places))

(deftest real-catalog-start-and-search
  (is (= 0 (core/start places-path search-path)))
  (let [{:keys [tab query category categories results pins selected]} (event "start" {})]
    (is (= ["explore" "" "" nil] [tab query category selected]))
    (is (= ["Food & Drink" "Shopping" "Groceries & Markets" "Health & Wellness" "Travel & Transport"]
           (take 5 categories)))
    (is (= 80 (count results)))
    (is (= (ids (json/read-str (slurp places-path) :key-fn keyword)) (ids pins))))
  (let [matches (:results (event "search" {:query "  SÁNG KEE  "}))]
    (is (some #(= sang-kee (:id %)) matches)))
  (is (= [] (:results (event "search" {:query "no such place zzzzzzz"})))))

(deftest category-and-viewport
  (is (= 0 (core/start places-path search-path)))
  (let [food (event "category" {:group "Food & Drink"})
        in-bounds (event "viewport" {:south 39.95 :west -75.16 :north 39.954 :east -75.15})]
    (is (= "Food & Drink" (:category food)))
    (is (pos? (count (:pins in-bounds))))
    (is (< (count (:pins in-bounds)) (count (:pins food))))
    (is (= (:results food) (:results in-bounds)))
    (is (every? #(and (= "Food & Drink" (:category_group %))
                      (<= 39.95 (:lat %) 39.954) (<= -75.16 (:lon %) -75.15))
                (:pins in-bounds)))
    (is (= "" (:category (event "category" {:group ""}))))))

(deftest selection-and-invalid-events-are-transactional
  (is (= 0 (core/start places-path search-path)))
  (event "search" {:query "zzz"})
  (event "category" {:group "Shopping"})
  (let [good (event "select" {:id sang-kee})]
    (is (= sang-kee (get-in good [:selected :id])))
    (is (= "osm" (get-in good [:selected :origin])))
    (is (string? (get-in good [:selected :opening_hours])))
    (doseq [[type payload] [["select" {:id (str " " sang-kee)}]
                            ["select" {:id "place%3Aosm%3Anode1702834404"}]
                            ["category" {:group "food & drink"}]
                            ["search" {:query 3}]
                            ["search" []]
                            ["nav" {:tab "invalid"}]
                            ["viewport" {:south 10 :west -75 :north -10 :east 75}]
                            ["viewport" {:south 0 :west -75 :north 15}]
                            ["start" {:unexpected true}]
                            ["unknown" {}]]]
      (let [bad (event type payload)]
        (is (string? (:error bad)))
        (is (= good (dissoc bad :error)))))
    (let [bad (json/read-str (core/event "nav" "{") :key-fn keyword)]
      (is (string? (:error bad)))
      (is (= good (dissoc bad :error))))
    (is (= 1 (core/start "/not/a/catalog.json" search-path)))
    (is (= good (event "start" {})))
    (is (nil? (:selected (event "dismiss" {}))))
    (is (= "you" (:tab (event "nav" {:tab "you"}))))
    (is (= "contribute" (:tab (event "nav" {:tab "contribute"}))))
    (is (= "explore" (:tab (event "nav" {:tab "explore"}))))))

(defn -main [& _]
  (let [{:keys [fail error]} (run-tests 'datom.maps.android-core-test)]
    (System/exit (if (zero? (+ fail error)) 0 1))))
