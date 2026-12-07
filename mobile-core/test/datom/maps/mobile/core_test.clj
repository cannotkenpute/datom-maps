(ns datom.maps.mobile.core-test
  (:require [clojure.test :refer [deftest is run-tests]]
            [datom.maps.mobile.catalog :as catalog]
            [datom.maps.mobile.search :as search]
            [datom.maps.mobile.contributions :as contributions]
            [datom.maps.mobile.wallet :as wallet]
            [datom.maps.mobile.state :as state]
            [datom.maps.mobile.ffi]))
(def places [{"id" "p1" "name" "Café Đẹp" "lat" 39.9 "lon" -75.1 "category_group" "Food & Drink" "status" "open"}
             {"id" "p2" "name" "Market" "lat" 40.0 "lon" -75.2 "category_group" "Shopping" "status" "closed"}])
(deftest catalog-test
  (is (= "p1" (get (catalog/by-id places "p1") "id")))
  (is (= "p1" (catalog/deep-link-id "/maps/mobile/p1")))
  (is (= "a b" (catalog/deep-link-id "/maps/a%20b")))
  (is (= "Food & Drink" (second (catalog/categories places))))
  (is (= 39.95 (:lat (catalog/center places)))))
(deftest search-test
  (is (= ["p1"] (:place_ids (search/matching places [] {:query "cafe dep"}))))
  (is (= ["p1"] (:place_ids (search/matching places [] {:query "CAFE" :category "Food & Drink"}))))
  (is (= ["p2"] (:place_ids (search/matching places [] {:source nil :status "closed"}))))
  (is (= "d" (search/normalize "Đ"))))
(deftest contributions-test
  (let [good {"place" "p1" "rating" 5 "text" "Nice"}]
    (is (:ok (contributions/validate #{"p1"} good)))
    (is (:error (contributions/validate #{"p1"} (assoc good "rating" 6))))
    (let [queued (get-in (contributions/submit #{"p1"} [] (assoc good "photo" "data:image/png;base64,YQ==") 1 "u") [:ok])]
      (is (= "quarantined" (:status queued)))
      (is (= "approved" (:status (first (contributions/moderate [queued] (:id queued) "approved")))))
      (is (= 1 (count (contributions/read-for-place [(assoc queued :status "approved")] "p1")))))))
(deftest wallet-test
  (is (= "guest" (:mode wallet/initial)))
  (is (wallet/valid-address? (apply str (repeat 58 "A"))))
  (is (= "disabled-no-live-funds" (:status (first (:payment_intents (wallet/payment-intent wallet/initial (apply str (repeat 58 "A")) 1 nil)))))))
(deftest state-test
  (let [s (state/reduce-state state/initial {"type" "select-place" "id" "p1"} places)
        vm (state/view-model s places [] wallet/initial)
        encoded (state/view-model-json s places [] wallet/initial)]
    (is (get-in vm [:place_sheet :visible]))
    (is (= "p1" (get-in vm [:map :selected_place_id])))
    (is (string? encoded))
    (is (= "you" (get-in (state/reduce-state s {"type" "tab" "value" "you"} places) [:active_tab])))))
(defn -main [& _] (let [r (run-tests 'datom.maps.mobile.core-test)] (when (pos? (+ (:fail r) (:error r))) (System/exit 1))))
