(ns datom.maps.mobile.core-test
  (:require [clojure.test :refer [deftest is run-tests]]
            [clojure.string :as str]
            [datom.maps.mobile.catalog :as catalog]
            [datom.maps.mobile.search :as search]
            [datom.maps.mobile.contributions :as contributions]
            [datom.maps.mobile.wallet :as wallet]
            [datom.maps.mobile.state :as state]
            [datom.maps.mobile.ffi]))
(def places [{"id" "p1" "name" "Café Đẹp" "lat" 39.9 "lon" -75.1 "category_group" "Food & Drink" "status" "open" "phone" "+1 (215) 555-0100" "website" "cafe.example"}
             {"id" "p2" "name" "Market" "lat" 40.0 "lon" -75.2 "category_group" "Shopping" "status" "closed"}])
(deftest catalog-test
  (is (= "p1" (get (catalog/by-id places "p1") "id")))
  (is (= "p1" (catalog/deep-link-id "/maps/mobile/p1")))
  (is (= "a b" (catalog/deep-link-id "/maps/a%20b")))
  (is (= "Food & Drink" (second (catalog/categories places))))
  (is (= 39.95 (:lat (catalog/center places)))))
(deftest search-test
  (let [global [{"id" "world:1" "name" "World place" "lat" 1.0 "lon" 2.0}]
        synced (state/reduce-state state/initial {"type" "sync-places" "places" global} places)]
    (is (= ["p1" "p2" "world:1"] (mapv #(get % "id") (:synced_places synced))))
    (is (= state/initial (state/reduce-state state/initial {"type" "sync-places" "places" [{"name" "bad"}]} places))))
  (is (= ["p1"] (:place_ids (search/matching places [] {:query "cafe dep"}))))
  (is (= ["p1"] (:place_ids (search/matching places [] {:query "CAFE" :category "Food & Drink"}))))
  (is (= ["p2"] (:place_ids (search/matching places [] {:source nil :status "closed"}))))
  (is (= "d" (search/normalize "Đ"))))
(deftest contributions-test
  (let [good {"place" "p1" "rating" 5 "text" "Nice"}]
    (is (:ok (contributions/validate #{"p1"} good)))
    (is (:error (contributions/validate #{"p1"} (assoc good "rating" 6))))
    (let [queued (get-in (contributions/submit #{"p1"} [] (assoc good "photo" "data:image/png;base64,YQ==") 1 "u") [:ok])]
      (is (= "approved" (:status queued)))
      (is (= 1 (count (contributions/read-for-place [queued] "p1"))))
      (is (= "rejected" (:status (first (contributions/moderate [queued] (:id queued) "rejected")))))
      (is (= 0 (count (contributions/read-for-place [(assoc queued :status "rejected")] "p1")))))))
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
(deftest saved-recents-filters-and-map-layer-test
  (let [s1 (state/reduce-state state/initial {"type" "toggle-save" "id" "p1"} places)
        s2 (state/reduce-state s1 {"type" "toggle-save" "id" "p1"} places)
        rec (-> state/initial
                (state/reduce-state {"type" "search-submit" "value" "cafe"} places)
                (state/reduce-state {"type" "search-submit" "value" "market"} places)
                (state/reduce-state {"type" "select-place" "id" "p1"} places))
        vm (state/view-model (state/reduce-state (assoc s1 :map {:center {:lat 39.9 :lng -75.1} :zoom 13}) {"type" "select-place" "id" "p1"} places) places [] wallet/initial)
        filtered (state/view-model (state/reduce-state state/initial {"type" "open-now"} places) places [] wallet/initial)
        contact (state/reduce-state state/initial {"type" "open-contact" "id" "p1"} places)]
    (is (= ["p1"] (:saved_ids s1)))
    (is (empty? (:saved_ids s2)))
    (is (= ["p1"] (mapv #(get % "id") (get-in vm [:you_sheet :saved_places]))))
    (is (true? (get-in vm [:place_sheet :saved])))
    (is (= ["Café Đẹp" "market" "cafe"] (:recent_searches rec)))
    (is (= 0.0 (get-in vm [:place_sheet :distance_meters])))
    (is (= 0 (get-in vm [:place_sheet :walk_minutes])))
    (is (= ["p1"] (mapv :id (get-in filtered [:map :markers]))))
    (is (= "cycle" (get-in (state/reduce-state state/initial {"type" "map-layer" "value" "cycle"} places) [:map_layer])))
    (is (= :open-url (first (first (:effects contact)))))
    (is (= "tel:+12155550100" (second (first (:effects contact)))))))
(deftest recent-limit-test
  (let [s (reduce (fn [acc n] (state/reduce-state acc {"type" "search-submit" "value" (str "q" n)} places)) state/initial (range 12))]
    (is (= 10 (count (:recent_searches s))))
    (is (= "q11" (first (:recent_searches s))))
    (is (= "q2" (last (:recent_searches s))))))
(deftest clear-recents-and-distance-test
  (let [s (-> state/initial
              (state/reduce-state {"type" "search-submit" "value" "Cafe"} places)
              (state/reduce-state {"type" "clear-recents"} places))
        selected (state/reduce-state (assoc state/initial :map {:center {:lat 39.9 :lng -75.1} :zoom 13}) {"type" "select-place" "id" "p2"} places)
        ps (:place_sheet (state/view-model selected places [] wallet/initial))]
    (is (empty? (:recent_searches s)))
    (is (> (:distance_meters ps) 1000.0))
    (is (pos? (:drive_minutes ps)))))
(deftest wallet-and-user-data-test
  (let [addr (apply str (repeat 58 "A"))
        w1 (wallet/connect wallet/initial addr "pera")
        w2 (-> (wallet/update-profile w1 "  Alice  ")
               (wallet/update-avatar "preset:compass")
               (wallet/set-balances 2.5 420))
        djson (wallet/user-datoms-json w2 ["p1"] ["pho"] [{:place "p1" :rating 5}])
        s1 (state/reduce-state state/initial {"type" "settings-update" "distance_unit" "km" "haptics" false} places)]
    (is (= "connected" (:mode w1)))
    (is (= "pera" (:method w1)))
    (is (= "Alice" (get-in w2 [:profile :name])))
    (is (= "preset:compass" (get-in w2 [:profile :avatar])))
    (is (= 3804567837 (get-in w2 [:balances :atls_asset_id])))
    (is (= 420 (get-in w2 [:balances :atls])))
    (is (str/includes? djson "user:algo:"))
    (is (str/includes? djson "preset:compass"))
    (is (str/includes? djson addr))
    (is (= "km" (get-in s1 [:settings :distance_unit])))
    (is (false? (get-in s1 [:settings :haptics])))
    (is (false? (:ok (wallet/review-eligibility wallet/initial))))
    (is (false? (:ok (wallet/review-eligibility (wallet/set-balances w1 1.0 4)))))
    (is (true? (:ok (wallet/review-eligibility w2))))
    (is (wallet/valid-address? wallet/treasury-address))
    (is (= "57NTVFQXZ6TQCVK4QR6EGXLRXKUZEOYQRBCTYIOW2CPX6UV64YARV33734" wallet/treasury-address))
    (let [w3 (wallet/record-atls-payment w2 wallet/review-cost-atls "review:p1" "TX12345678")]
      (is (= 415 (get-in w3 [:balances :atls])))
      (is (= wallet/treasury-address (:to (last (:payment_intents w3)))))
      (is (= "TX12345678" (:tx_id (last (:payment_intents w3))))))
    (is (thrown? Exception (wallet/connect wallet/initial "bad-addr" "pera")))))
(defn -main [& _] (let [r (run-tests 'datom.maps.mobile.core-test)] (when (pos? (+ (:fail r) (:error r))) (System/exit 1))))
