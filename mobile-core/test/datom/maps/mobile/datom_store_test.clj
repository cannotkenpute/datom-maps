(ns datom.maps.mobile.datom-store-test
  "Tests for the dao.space-backed datom store adapter."
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.java.io :as io]
            [datom.maps.mobile.datom-store :as ds])
  (:import [java.io File]))

(defn- tmp-dir [] (str "/tmp/dm-ed-a-store-test-" (System/nanoTime)))

(defn- rm-rf! [^String d]
  (let [f (File. d)]
    (when (.exists f)
      (doseq [x (reverse (file-seq f))] (.delete x)))))

(defn- fresh! []
  (let [d (tmp-dir)]
    (ds/open-store! {:dir d})
    d))

(defn- close [d] (ds/close-store!) (rm-rf! d))

;; ---------------------------------------------------------------------------
;; tests
;; ---------------------------------------------------------------------------

(deftest open-transact-entity-map-test
  (let [d (fresh!)]
    (try
      (testing "transaction returns tx/head/count"
        (let [r (ds/transact! [{:db/id 16 :shop/name "Pho" :shop/price 5}
                               {:db/id 17 :shop/name "Bun"}])]
          (is (pos? (:tx r)))
          (is (re-matches #"sha256-[0-9a-f]{64}" (:head r)))
          (is (pos? (:count r)))))
      (testing "entity->map reflects the fold"
        (is (= {"shop/name" "Pho" "shop/price" 5} (dissoc (ds/entity->map 16) "entity/id")))
        (is (= "Bun" (ds/entity-attr 17 "shop/name")))
        (is (= #{16 17} (ds/all-entities))))
      (finally (close d)))))

(deftest transact-raw-datoms-test
  (let [d (fresh!)]
    (try
      (ds/transact! [[16 "shop/name" "Pho"] [16 "shop/price" 5]])
      (is (= "Pho" (ds/entity-attr 16 "shop/name")))
      (is (= 5 (ds/entity-attr 16 "shop/price")))
      (finally (close d)))))

(deftest last-write-wins-test
  (let [d (fresh!)]
    (try
      (ds/transact! [{:db/id 16 :shop/name "First"}])
      (ds/transact! [[16 "shop/name" "Second"]])
      (ds/transact! [{:db/id 16 :shop/name "Third"}])
      (is (= "Third" (ds/entity-attr 16 "shop/name")))
      (finally (close d)))))

(deftest retract-test
  (let [d (fresh!)]
    (try
      (ds/transact! [{:db/id 16 :shop/name "Pho" :shop/price 5}])
      (ds/retract! 16 "shop/name" "Pho")
      (is (= {"shop/price" 5} (dissoc (ds/entity->map 16) "entity/id")))
      (is (nil? (ds/entity-attr 16 "shop/name")))
      (testing "a later assertion re-adds the attr"
        (ds/transact! [[16 "shop/name" "Pho again"]])
        (is (= "Pho again" (ds/entity-attr 16 "shop/name"))))
      (finally (close d)))))

(deftest eavt-and-scan-test
  (let [d (fresh!)]
    (try
      (ds/transact! [{:db/id 16 :shop/name "Pho" :shop/price 5}
                     {:db/id 17 :shop/name "Bun" :shop/price 3}])
      (testing "eavt-query by entity / attr / value"
        (is (= [[16 "shop/name" "Pho"]] (ds/eavt-query {:entity 16 :attr "shop/name"})))
        (is (= [[17 "shop/name" "Bun"]] (ds/eavt-query {:attr "shop/name" :value "Bun"}))))
      (testing "scan prefix / attr"
        (is (= 2 (count (ds/scan "16" nil))))
        (is (= [[16 "shop/name" "Pho"]] (ds/scan "16" "shop/name")))
        (is (= 2 (count (ds/scan nil "shop/name")))))
      (finally (close d)))))

(deftest datalog-query-test
  (let [d (fresh!)]
    (try
      (ds/transact! [{:db/id 16 :shop/name "Pho" :shop/price 5}
                     {:db/id 17 :shop/name "Bun" :shop/price 3}])
      (let [rows (ds/query '[:find ?e ?n :where [?e :shop/name ?n]])]
        (is (= #{[16 "Pho"] [17 "Bun"]} (set (map vec rows)))))
      (let [rows (ds/query '[:find ?e :where [?e :shop/price ?p] [(> ?p 4)]])]
        (is (= #{[16]} (set (map vec rows)))))
      (finally (close d)))))

(deftest d5-doc-test
  (let [d (fresh!)]
    (try
      (ds/transact! [{:db/id 16 :shop/name "Pho" :shop/price 5}])
      (let [doc (ds/d5-doc 16)]
        (is (= "datom.world/d5" (get doc "protocol")))
        (is (= 1 (get doc "version")))
        (is (= 16 (get doc "entity")))
        (is (re-matches #"sha256-[0-9a-f]{64}" (get doc "head")))
        (is (= (get doc "count") (count (get doc "datoms"))))
        (is (some (fn [d] (= ["shop/name" "Pho"] [(nth d 1) (nth d 2)])) (get doc "datoms"))))
      (finally (close d)))))

(deftest head-changes-test
  (let [d (fresh!)]
    (try
      (let [h0 (ds/head)]
        (ds/transact! [{:db/id 16 :shop/name "A"}])
        (let [h1 (ds/head)]
          (is (not= h0 h1))
          (ds/transact! [{:db/id 16 :shop/name "B"}])
          (is (not= h1 (ds/head)))))
      (finally (close d)))))

(deftest replay-from-disk-test
  (let [d (fresh!)]
    (ds/transact! [{:db/id 16 :shop/name "Pho" :shop/price 5}])
    (ds/transact! [{:db/id 17 :shop/name "Bun"}])
    (ds/retract! 17 "shop/name" "Bun")
    (let [head (ds/head) cnt (ds/log-count)]
      (ds/close-store!)
      (let [r (ds/open-store! {:dir d})]
        (is (= head (:head r)))
        (is (= cnt (:count r)))
        (is (= "Pho" (ds/entity-attr 16 "shop/name")))
        (is (nil? (ds/entity-attr 17 "shop/name"))))
      (close d))))

(deftest reopen-same-dir-test
  (let [d (fresh!)]
    (try
      (ds/transact! [{:db/id 16 :shop/name "X"}])
      (ds/close-store!)
      ;; reopening a second instance sees the persisted state
      (ds/open-store! {:dir d})
      (is (= "X" (ds/entity-attr 16 "shop/name")))
      (finally (close d)))))

(deftest fold-test
  (testing "fold datoms via dao.space current interpreter"
    (let [ds* [[16 :shop/name "Pho" 1 1]
               [16 :shop/name "Pho" 2 0]
               [16 :shop/name "Pho2" 2 1]
               [17 :shop/name "Bun" 1 1]]]
      (let [f (ds/fold ds*)]
        (is (= "Pho2" (get-in f [16 :shop/name])))
        (is (= "Bun" (get-in f [17 :shop/name])))))))
