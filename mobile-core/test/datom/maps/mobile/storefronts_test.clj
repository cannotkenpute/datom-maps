(ns datom.maps.mobile.storefronts-test
  (:require [clojure.test :refer [deftest is testing use-fixtures run-tests]]
            [clojure.string :as str]
            [clojure.java.io :as io]
            [clojure.data.json :as json]
            [datom.maps.mobile.storefronts :as sf])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(def ^:dynamic *dir* nil)

(defn- tmp-dir []
  (str (Files/createTempDirectory "sf-test-" (into-array FileAttribute []))))

(defn- cleanup! [d]
  (when d
    (let [f (io/file d)]
      (when (.isDirectory f)
        (doseq [c (.listFiles f)]
          (when (.isDirectory c) (doseq [cc (.listFiles c)] (.delete cc)))
          (.delete c))
        (.delete f)))))

(defn- with-store [f]
  (let [d (tmp-dir)]
    (binding [*dir* d]
      (sf/init! d)
      (try (f) (finally (cleanup! d))))))

(use-fixtures :each with-store)

(def merchant (apply str (repeat 58 "A")))
(def buyer (apply str (repeat 58 "B")))
(def txid (apply str (repeat 52 "A")))

(defn- mk-shop! [slug]
  (sf/save-draft! {:slug slug :name "Test Café" :blurb "hi" :template "counter"
                   :payments {:merchant merchant :assets [0 sf/usdc-asset-id] :network "mainnet"}}))

(defn- ex-data-of [f]
  (try (f) nil (catch clojure.lang.ExceptionInfo e (ex-data e))))

(defn- sample-items []
  [{:id "pho" :name "Phở" :group "Soup" :desc "beef" :price_algo 14000000 :price_usdc 12000000}
   {:id "tea" :name "Trà đá" :group "Drinks" :price_algo 1500000 :price_usdc 1000000}])

;; ---------------------------------------------------------------------------
;; items
;; ---------------------------------------------------------------------------

(deftest set-items-good-test
  (mk-shop! "cafe")
  (let [r (sf/set-items! "cafe" (sample-items))]
    (is (= 2 (count (:items r))))
    (is (= ["pho" "tea"] (mapv :id (:items r))))
    (is (= 14000000 (get-in r [:items 0 :price_algo])))
    (is (= 12000000 (get-in r [:items 0 :price_usdc])))
    (is (pos? (:tx r)))
    (is (= (:tx r) (:updated_at r)))
    (is (= "draft" (:status r)))
    (is (= (:items r) (:items (sf/get-record "cafe"))))
    ;; items defaults
    (let [r2 (sf/set-items! "cafe" [{:name "Only name" :price_algo 5}])]
      (is (= "cafe-i0" (get-in r2 [:items 0 :id])))
      (is (= "Menu" (get-in r2 [:items 0 :group])))
      (is (= "" (get-in r2 [:items 0 :desc])))
      (is (= 0 (get-in r2 [:items 0 :price_usdc])))
      (is (= 5 (get-in r2 [:items 0 :price_algo]))))))

(deftest set-items-micro-alias-test
  (mk-shop! "cafe")
  (let [r (sf/set-items! "cafe" [{:id "x" :name "X" :price_algo_micro 7 :price_usdc_micro 9}])]
    (is (= 7 (get-in r [:items 0 :price_algo])))
    (is (= 9 (get-in r [:items 0 :price_usdc])))))

(deftest set-items-generated-ids-test
  (mk-shop! "cafe")
  (let [r (sf/set-items! "cafe" [{:name "A" :price_algo 1}
                                 {:id "" :name "B" :price_algo 2}
                                 {:id "bad id!" :name "C" :price_algo 3}
                                 {:id "kept" :name "D" :price_algo 4}])]
    (is (= ["cafe-i0" "cafe-i1" "cafe-i2" "kept"] (mapv :id (:items r))))))

(deftest set-items-validation-test
  (mk-shop! "cafe")
  (testing "missing/blank name"
    (let [e (ex-data-of #(sf/set-items! "cafe" [{:price_algo 1}]))]
      (is (= 422 (:status e)))
      (is (contains? (:errors e) "items.0.name"))))
  (testing "blank name"
    (let [e (ex-data-of #(sf/set-items! "cafe" [{:name "  " :price_algo 1}]))]
      (is (contains? (:errors e) "items.0.name"))))
  (testing "too long name"
    (let [e (ex-data-of #(sf/set-items! "cafe" [{:name (apply str (repeat 81 "x")) :price_algo 1}]))]
      (is (contains? (:errors e) "items.0.name"))))
  (testing "no price > 0"
    (let [e (ex-data-of #(sf/set-items! "cafe" [{:name "A" :price_algo 0 :price_usdc 0}]))]
      (is (= 422 (:status e)))
      (is (re-find #"at least one price" (get-in e [:errors "items.0.price_algo"])))))
  (testing "negative price"
    (let [e (ex-data-of #(sf/set-items! "cafe" [{:name "A" :price_algo -1 :price_usdc 5}]))]
      (is (contains? (:errors e) "items.0.price_algo"))))
  (testing "non-integer price"
    (let [e (ex-data-of #(sf/set-items! "cafe" [{:name "A" :price_algo 1.5 :price_usdc 5}]))]
      (is (contains? (:errors e) "items.0.price_algo"))))
  (testing "desc too long"
    (let [e (ex-data-of #(sf/set-items! "cafe" [{:name "A" :desc (apply str (repeat 201 "x")) :price_algo 1}]))]
      (is (contains? (:errors e) "items.0.desc"))))
  (testing "group too long"
    (let [e (ex-data-of #(sf/set-items! "cafe" [{:name "A" :group (apply str (repeat 41 "x")) :price_algo 1}]))]
      (is (contains? (:errors e) "items.0.group"))))
  (testing "duplicate ids"
    (let [e (ex-data-of #(sf/set-items! "cafe" [{:id "dup" :name "A" :price_algo 1}
                                                {:id "dup" :name "B" :price_algo 1}]))]
      (is (contains? (:errors e) "items.1.id"))))
  (testing "bad id format is replaced by a generated id (no error)"
    (let [r (sf/set-items! "cafe" [{:id "bad id!" :name "A" :price_algo 1}])]
      (is (= "cafe-i0" (get-in r [:items 0 :id])))))
  (testing "max 200 items"
    (let [ok (sf/set-items! "cafe" (vec (for [i (range 200)] {:name (str "i" i) :price_algo 1})))
          e (ex-data-of #(sf/set-items! "cafe" (vec (for [i (range 201)] {:name (str "i" i) :price_algo 1}))))]
      (is (= 200 (count (:items ok))))
      (is (contains? (:errors e) "items"))))
  (testing "existing items untouched on error"
    (sf/set-items! "cafe" (sample-items))
    (is (ex-data-of #(sf/set-items! "cafe" [{:name "  " :price_algo 1}])))
    (is (= ["pho" "tea"] (mapv :id (:items (sf/get-record "cafe"))))))
  (testing "unknown shop"
    (let [e (ex-data-of #(sf/set-items! "nope" (sample-items)))]
      (is (= 404 (:status e))))))

;; ---------------------------------------------------------------------------
;; update-record!
;; ---------------------------------------------------------------------------

(deftest update-record-partial-merge-test
  (mk-shop! "cafe")
  (sf/set-items! "cafe" (sample-items))
  (let [before (sf/get-record "cafe")
        r (sf/update-record! "cafe" {:blurb "new blurb" :template "shelf"
                                     :branding {:accent "#ff0000" :bg "dark" :align "center"}
                                     :attachment {:kind "place" :place_id "p1" :place_name "Market"}})]
    (is (= "new blurb" (:blurb r)))
    (is (= "shelf" (:template r)))
    (is (= "dark" (get-in r [:branding :bg])))
    (is (= "center" (get-in r [:branding :align])))
    (is (= "#ff0000" (get-in r [:branding :accent])))
    (is (= "place" (get-in r [:attachment :kind])))
    (is (= "p1" (get-in r [:attachment :place_id])))
    ;; preserved
    (is (= "Test Café" (:name r)))
    (is (= merchant (get-in r [:payments :merchant])))
    (is (= [0 sf/usdc-asset-id] (vec (get-in r [:payments :assets]))))
    (is (= "draft" (:status r)))
    (is (= (:created_at before) (:created_at r)))
    (is (= (:items before) (:items r)))
    (is (> (:tx r) (:tx before)))
    (is (= (:tx r) (:updated_at r)))
    ;; persisted
    (is (= "new blurb" (:blurb (sf/get-record "cafe"))))))

(deftest update-record-keeps-published-test
  (mk-shop! "cafe")
  (sf/set-items! "cafe" (sample-items))
  (let [pub (sf/publish! "cafe")
        _ (is (= "published" (:status pub)))
        r (sf/update-record! "cafe" {:name "Renamed"})]
    (is (= "Renamed" (:name r)))
    (is (= "published" (:status r)))
    (is (= (:published_at pub) (:published_at r)))
    (is (= (:created_at pub) (:created_at r)))
    (is (= ["pho" "tea"] (mapv :id (:items r))))
    ;; cannot make a published storefront invalid
    (let [e (ex-data-of #(sf/update-record! "cafe" {:payments {:merchant "bad" :assets [0]}}))]
      (is (= 422 (:status e)))
      (is (contains? (:errors e) "payments.merchant")))))

(deftest update-record-unknown-and-untouched-test
  (let [e (ex-data-of #(sf/update-record! "missing" {:name "x"}))]
    (is (= 404 (:status e)))
    (is (= "slug" (:field e))))
  (mk-shop! "cafe")
  (let [r (sf/update-record! "cafe" {:template "bogus"})]
    ;; invalid template falls back to normalize-draft default
    (is (= "counter" (:template r)))
    (is (= "draft" (:status r)))))

;; ---------------------------------------------------------------------------
;; orders
;; ---------------------------------------------------------------------------

(defn- setup-shop!
  ([] (setup-shop! "cafe"))
  ([slug]
   (mk-shop! slug)
   (sf/set-items! slug (sample-items))
   slug))

(deftest append-order-totals-test
  (setup-shop!)
  (testing "ALGO pricing"
    (let [{:keys [order doc]} (sf/append-order! "cafe" {:id "ord-0001"
                                                        :items [["pho" 2] ["tea" 1]]
                                                        :asset 0
                                                        :buyer buyer
                                                        :note "no herbs"})]
      (is (= "ord-0001" (get order "order/id")))
      (is (= "cart" (get order "order/status")))
      (is (= (+ (* 2 14000000) 1500000) (get order "order/total")))
      (is (= 0 (get order "order/pay_asset")))
      (is (= merchant (get order "order/pay_to")))
      (is (= buyer (get order "order/buyer")))
      (is (= "no herbs" (get order "order/note")))
      (is (= [["pho" 2] ["tea" 1]] (get order "order/items")))
      (is (= "shop:cafe/order:ord-0001" (get order "order/entity")))
      (is (integer? (get order "order/created_at")))
      (is (= 1 (count (get doc "orders"))))
      (is (= 11 (count (get doc "datoms")))) ; 9 + buyer + note
      (is (= (count (get doc "datoms")) (get doc "count")))
      (is (= "datom.world/d5" (get doc "protocol")))
      (is (= 1 (get doc "version")))
      (is (= "shop:cafe/orders" (get doc "entity")))
      (is (str/starts-with? (get doc "head") "sha256-"))
      (is (every? #(and (= 5 (count %)) (= "shop:cafe/order:ord-0001" (first %)) (number? (nth % 3))) (get doc "datoms"))))
  (testing "USDC pricing"
    (let [{:keys [order]} (sf/append-order! "cafe" {:id "ord-0002-no-buyer"
                                                    :items [["tea" 3]]
                                                    :asset sf/usdc-asset-id})]
      (is (= (* 3 1000000) (get order "order/total")))
      (is (= sf/usdc-asset-id (get order "order/pay_asset")))
      (is (nil? (get order "order/buyer")))
      (is (nil? (get order "order/note")))))
  (testing "string-keyed body"
    (let [{:keys [order]} (sf/append-order! "cafe" {"id" "ord-string1"
                                                    "items" [["pho" "1"]]
                                                    "asset" "0"})]
      (is (= 14000000 (get order "order/total")))))
  (testing "qty bounds"
    (let [e (ex-data-of #(sf/append-order! "cafe" {:id "ord-qty000" :items [["pho" 0]] :asset 0}))]
      (is (= 422 (:status e)))
      (is (contains? (:errors e) "items.0.qty")))
    (let [e (ex-data-of #(sf/append-order! "cafe" {:id "ord-qty001" :items [["pho" 1000]] :asset 0}))]
      (is (contains? (:errors e) "items.0.qty"))))
  (testing "unknown item"
    (let [e (ex-data-of #(sf/append-order! "cafe" {:id "ord-bad001" :items [["nope" 1]] :asset 0}))]
      (is (= 422 (:status e)))
      (is (contains? (:errors e) "items.0"))))
  (testing "no price in asset"
    (sf/set-items! "cafe" [{:id "algo-only" :name "A" :price_algo 5 :price_usdc 0}])
    (let [e (ex-data-of #(sf/append-order! "cafe" {:id "ord-noprice" :items [["algo-only" 1]] :asset sf/usdc-asset-id}))]
      (is (= 422 (:status e)))
      (is (contains? (:errors e) "items.0")))
    (let [e (ex-data-of #(sf/append-order! "cafe" {:id "ord-zero000" :items [["algo-only" 1]] :asset 0
                                                   :note (apply str (repeat 201 "x"))}))]
      (is (= 422 (:status e)))
      (is (contains? (:errors e) "note")))
    ;; zero total -> error (no price in asset)
    (sf/set-items! "cafe" [{:id "free" :name "Free" :price_algo 1 :price_usdc 0}])
    (let [e (ex-data-of #(sf/append-order! "cafe" {:id "ord-zero001" :items [["free" 1]] :asset sf/usdc-asset-id}))]
      (is (= 422 (:status e)))
      (is (contains? (:errors e) "items.0")))))
  (testing "bad asset / bad buyer / bad id / empty items"
    (is (contains? (:errors (ex-data-of #(sf/append-order! "cafe" {:id "ord-bad002" :items [["pho" 1]] :asset 42}))) "asset"))
    (is (contains? (:errors (ex-data-of #(sf/append-order! "cafe" {:id "ord-bad003" :items [["pho" 1]] :asset 0 :buyer "nope"}))) "buyer"))
    (is (contains? (:errors (ex-data-of #(sf/append-order! "cafe" {:id "x" :items [["pho" 1]] :asset 0}))) "id"))
    (is (contains? (:errors (ex-data-of #(sf/append-order! "cafe" {:id "ord-bad004" :items [] :asset 0}))) "items")))
  (testing "unknown shop"
    (let [e (ex-data-of #(sf/append-order! "ghost" {:id "ord-ghost1" :items [["pho" 1]] :asset 0}))]
      (is (= 404 (:status e))))))

(deftest append-order-idempotent-test
  (setup-shop!)
  (let [first (sf/append-order! "cafe" {:id "ord-idem01" :items [["pho" 1]] :asset 0})
        n-before (get-in first [:doc "count"])
        again (sf/append-order! "cafe" {:id "ord-idem01" :items [["pho" 2]] :asset 0})]
    (is (not (:duplicate? first)))
    (is (true? (:duplicate? again)))
    (is (= [["pho" 1]] (get-in again [:order "order/items"])))
    (is (= n-before (get-in again [:doc "count"])))
    (is (= 1 (count (get-in again [:doc "orders"]))))
    (is (= (get-in first [:order "order/total"]) (get-in again [:order "order/total"])))))

(deftest transition-happy-path-test
  (setup-shop!)
  (let [oid "ord-happy1"
        _ (sf/append-order! "cafe" {:id oid :items [["pho" 1]] :asset 0})
        txid2 (apply str (repeat 52 "B"))]
    (testing "cart -> paying requires tx_id"
      (let [e (ex-data-of #(sf/transition-order! "cafe" oid {:status "paying"}))]
        (is (= 422 (:status e)))
        (is (str/includes? (get-in e [:errors "tx_id"]) "tx_id required"))))
    (testing "bad tx_id format rejected"
      (let [e (ex-data-of #(sf/transition-order! "cafe" oid {:status "paying" :tx_id "short"}))]
        (is (= 422 (:status e)))))
    (testing "cart -> paying with tx"
      (let [r (sf/transition-order! "cafe" oid {:status "paying" :tx_id txid})]
        (is (= "paying" (get-in r [:order "order/status"])))
        (is (= txid (get-in r [:order "order/tx_id"])))))
    (testing "paying -> paid with tx (also accepting txId key)"
      (let [r (sf/transition-order! "cafe" oid {:status "paid" :txId txid2})]
        (is (= "paid" (get-in r [:order "order/status"])))
        (is (= txid2 (get-in r [:order "order/tx_id"])))))
    (testing "paid -> preparing -> ready -> done"
      (is (= "preparing" (get-in (sf/transition-order! "cafe" oid {:status "preparing"}) [:order "order/status"])))
      (is (= "ready" (get-in (sf/transition-order! "cafe" oid {:status "ready"}) [:order "order/status"])))
      (let [r (sf/transition-order! "cafe" oid {:status "done"})]
        (is (= "done" (get-in r [:order "order/status"])))
        ;; append-only: 9 cart datoms + 2 paying + 2 paid + 1 + 1 + 1
        (is (= 16 (get-in r [:doc "count"])))
        (is (= (get-in r [:doc "count"]) (count (get-in r [:doc "datoms"]))))
        (is (= (get-in r [:doc "head"]) (sf/sha256-head (pr-str (get-in r [:doc "datoms"])))))))
    (testing "done is terminal"
      (let [e (ex-data-of #(sf/transition-order! "cafe" oid {:status "cancelled"}))]
        (is (= 409 (:status e)))
        (is (= "status" (:field e)))))))

(deftest transition-illegal-test
  (setup-shop!)
  (let [oid "ord-illeg1"]
    (sf/append-order! "cafe" {:id oid :items [["pho" 1]] :asset 0})
    (testing "cart -> preparing/ready/done rejected"
      (doseq [st ["preparing" "ready" "done"]]
        (is (= 409 (:status (ex-data-of #(sf/transition-order! "cafe" oid {:status st})))))))
    (testing "cart -> paid accepted (direct)"
      (let [r (sf/transition-order! "cafe" oid {:status "paid" :txid txid})]
        (is (= "paid" (get-in r [:order "order/status"])))))
    (testing "paid -> paying rejected"
      (is (= 409 (:status (ex-data-of #(sf/transition-order! "cafe" oid {:status "paying" :tx_id txid}))))))
    (testing "paid -> ready rejected"
      (is (= 409 (:status (ex-data-of #(sf/transition-order! "cafe" oid {:status "ready"}))))))
    (testing "paid -> done rejected"
      (is (= 409 (:status (ex-data-of #(sf/transition-order! "cafe" oid {:status "done"}))))))
    (testing "unknown status is 422"
      (is (= 422 (:status (ex-data-of #(sf/transition-order! "cafe" oid {:status "shipped"}))))))
    (testing "unknown order is 404"
      (is (= 404 (:status (ex-data-of #(sf/transition-order! "cafe" "ord-missing" {:status "cancelled"}))))))
    (testing "unknown shop is 404"
      (is (= 404 (:status (ex-data-of #(sf/transition-order! "ghost" oid {:status "cancelled"}))))))))

(deftest transition-cancel-from-each-state-test
  (setup-shop!)
  (let [make (fn [oid]
               (sf/append-order! "cafe" {:id oid :items [["pho" 1]] :asset 0})
               oid)]
    ;; from cart
    (let [o (make "ord-can0001")]
      (is (= "cancelled" (get-in (sf/transition-order! "cafe" o {:status "cancelled"}) [:order "order/status"]))))
    ;; from paying
    (let [o (make "ord-can0002")]
      (sf/transition-order! "cafe" o {:status "paying" :tx_id txid})
      (is (= "cancelled" (get-in (sf/transition-order! "cafe" o {:status "cancelled"}) [:order "order/status"]))))
    ;; from paid
    (let [o (make "ord-can0003")]
      (sf/transition-order! "cafe" o {:status "paid" :tx_id txid})
      (is (= "cancelled" (get-in (sf/transition-order! "cafe" o {:status "cancelled"}) [:order "order/status"]))))
    ;; from preparing
    (let [o (make "ord-can0004")]
      (sf/transition-order! "cafe" o {:status "paid" :tx_id txid})
      (sf/transition-order! "cafe" o {:status "preparing"})
      (is (= "cancelled" (get-in (sf/transition-order! "cafe" o {:status "cancelled"}) [:order "order/status"]))))
    ;; from ready: NOT allowed
    (let [o (make "ord-can0005")]
      (sf/transition-order! "cafe" o {:status "paid" :tx_id txid})
      (sf/transition-order! "cafe" o {:status "preparing"})
      (sf/transition-order! "cafe" o {:status "ready"})
      (is (= 409 (:status (ex-data-of #(sf/transition-order! "cafe" o {:status "cancelled"}))))))
    ;; from cancelled: terminal
    (let [o (make "ord-can0006")]
      (sf/transition-order! "cafe" o {:status "cancelled"})
      (is (= 409 (:status (ex-data-of #(sf/transition-order! "cafe" o {:status "cancelled"}))))))))

(deftest paying-without-tx-rejected-test
  (setup-shop!)
  (let [oid "ord-notx01"]
    (sf/append-order! "cafe" {:id oid :items [["pho" 1]] :asset 0})
    (is (= 422 (:status (ex-data-of #(sf/transition-order! "cafe" oid {:status "paying"})))))
    ;; still in cart, nothing appended
    (is (= "cart" (get-in (sf/orders-doc "cafe") ["orders" 0 "order/status"])))
    (is (= 9 (count (get-in (sf/orders-doc "cafe") ["datoms"]))))))

(deftest orders-doc-empty-test
  (mk-shop! "cafe")
  (let [doc (sf/orders-doc "cafe")]
    (is (= 0 (get doc "count")))
    (is (= [] (get doc "datoms")))
    (is (= [] (get doc "orders")))
    (is (= (sf/sha256-head (pr-str [])) (get doc "head")))
    (is (string? (sf/list-orders-json "cafe")))))

(deftest fold-order-datoms-last-wins-test
  (let [ds [["shop:x/order:o1" "order/id" "o1" 1 "m"]
            ["shop:x/order:o1" "order/status" "cart" 1 "m"]
            ["shop:x/order:o1" "order/items" [["pho" 1]] 1 "m"]
            ["shop:x/order:o1" "order/items" [["pho" 2]] 3 "m"]
            ["shop:x/order:o1" "order/status" "paid" 3 "m"]
            ["shop:x/order:o2" "order/id" "o2" 2 "m"]]
        folded (sf/fold-order-datoms ds)]
    (is (= 2 (count folded)))
    (is (= "paid" (get (first folded) "order/status")))
    (is (= {"pho" 2} (get (first folded) "order/item_lines")))
    (is (= [["pho" 2]] (get (first folded) "order/items")))
    (is (= "o2" (get (second folded) "order/id")))
    (is (= "shop:x/order:o2" (get (second folded) "order/entity")))
    ;; same tx: later position wins
    (let [f2 (sf/fold-order-datoms [["e" "order/status" "a" 5 "m"] ["e" "order/status" "b" 5 "m"]])]
      (is (= "b" (get (first f2) "order/status"))))
    (is (= [] (sf/fold-order-datoms [])))))

;; ---------------------------------------------------------------------------
;; unpublish / delete
;; ---------------------------------------------------------------------------

(deftest unpublish-test
  (setup-shop!)
  (let [p (sf/publish! "cafe")]
    (is (= "published" (:status p)))
    (is (integer? (:published_at p)))
    (sf/append-order! "cafe" {:id "ord-unpub1" :items [["pho" 1]] :asset 0})
    (let [u (sf/unpublish! "cafe")]
      (is (= "draft" (:status u)))
      (is (= (:published_at p) (:published_at u)))
      (is (= (:created_at p) (:created_at u)))
      (is (= "draft" (:status (sf/get-record "cafe"))))
      (is (= ["pho" "tea"] (mapv :id (:items u)))))
    ;; unpublished store does not count as published in listing
    (let [listed (get (json/read-str (sf/list-json nil)) "storefronts")]
      (is (= "draft" (get (first listed) "status"))))
    ;; orders survive unpublish
    (is (= 1 (count (get (sf/orders-doc "cafe") "orders"))))
    (is (= 404 (:status (ex-data-of #(sf/unpublish! "missing")))))))

(deftest delete-store-test
  (setup-shop!)
  (sf/append-order! "cafe" {:id "ord-del001" :items [["pho" 1]] :asset 0})
  (is (.exists (io/file *dir* "storefronts" "cafe.edn")))
  (is (.exists (io/file *dir* "storefronts" "cafe.orders.edn")))
  (is (true? (sf/delete-store! "cafe")))
  (is (nil? (sf/get-record "cafe")))
  (is (not (.exists (io/file *dir* "storefronts" "cafe.edn"))))
  (is (not (.exists (io/file *dir* "storefronts" "cafe.orders.edn"))))
  (is (= [] (get (sf/orders-doc "cafe") "datoms")))
  (is (false? (sf/delete-store! "cafe")))
  (is (false? (sf/delete-store! "bad slug!")))
  ;; list-json ignores orders files and deleted shops
  (is (= 0 (get (json/read-str (sf/list-json nil)) "count"))))

(deftest list-json-ignores-orders-test
  (setup-shop!)
  (sf/append-order! "cafe" {:id "ord-list01" :items [["pho" 1]] :asset 0})
  (let [parsed (json/read-str (sf/list-json nil))]
    (is (= 1 (get parsed "count")))
    (is (= "cafe" (get-in parsed ["storefronts" 0 "slug"])))))

(defn -main [& _]
  (let [r (run-tests 'datom.maps.mobile.storefronts-test)]
    (when (pos? (+ (:fail r) (:error r))) (System/exit 1))))
