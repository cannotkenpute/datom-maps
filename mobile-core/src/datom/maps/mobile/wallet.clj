(ns datom.maps.mobile.wallet
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.data.json :as json]))

(def atls-asset-id 3804567837)
(def review-cost-atls 5)
(def treasury-address "57NTVFQXZ6TQCVK4QR6EGXLRXKUZEOYQRBCTYIOW2CPX6UV64YARV33734")

(def initial {:mode "guest" :address nil :method nil :profile {:name "" :avatar nil} :balances {:algo nil :atls nil :atls_asset_id atls-asset-id} :treasury_address treasury-address :session nil :payment_intents []})

(defn valid-address? [s]
  (and (string? s) (boolean (re-matches #"[A-Z2-7]{58}" (str/trim s)))))

(defn short-address [s]
  (when (valid-address? s)
    (let [a (str/trim s)]
      (str (subs a 0 6) "..." (subs a (- (count a) 6))))))

(defn connect
  ([state address] (connect state address "address"))
  ([state address method]
   (let [addr (str/trim (str (or address "")))]
     (if (valid-address? addr)
       (assoc state
              :mode "connected"
              :address addr
              :method (or method "pera")
              :session {:connected true :connected_at (quot (System/currentTimeMillis) 1000)})
       (throw (ex-info "Invalid Algorand address (expected 58 base32 chars)" {:field "address"}))))))

(defn set-balances [state algo atls]
  (assoc state :balances {:algo algo :atls atls :atls_asset_id atls-asset-id}))

(defn review-eligibility [state]
  (let [connected (and (= "connected" (:mode state)) (valid-address? (:address state)))
        atls (get-in state [:balances :atls])]
    (cond
      (not connected) {:ok false :error "Connect Pera Wallet to post a review (5 ATLS)."}
      (not (number? atls)) {:ok false :error "Refresh ATLS balance first (5 ATLS required)."}
      (< (long atls) review-cost-atls) {:ok false :error (str "Insufficient ATLS balance: " (long atls) " ATLS (5 ATLS required).")}
      :else {:ok true})))

(defn deduct-atls [state amount]
  (update-in state [:balances :atls] (fn [cur] (max 0 (- (long (or cur 0)) (long amount))))))

(defn record-atls-payment [state amount note tx-id]
  (let [entry {:to treasury-address
               :asset_id atls-asset-id
               :amount (long amount)
               :note (or note "")
               :tx_id tx-id
               :status (if (seq tx-id) "submitted" "recorded")
               :at (quot (System/currentTimeMillis) 1000)}]
    (-> state
        (assoc :treasury_address treasury-address)
        (deduct-atls amount)
        (update :payment_intents (fn [xs] (conj (vec (or xs [])) entry))))))

(defn disconnect [_state]
  initial)

(defn update-profile
  ([state name]
   (let [n (str/trim (str (or name "")))]
     (when (> (count n) 100)
       (throw (ex-info "Display name must be 100 chars or less" {:field "name"})))
     (assoc-in state [:profile :name] n)))
  ([state name avatar]
   (let [s1 (if (some? name) (update-profile state name) state)]
     (if (= avatar ::keep)
       s1
       (let [av (when (and (string? avatar) (not (str/blank? avatar)))
                  (str/trim avatar))]
         (when (and av (> (count av) 300000))
           (throw (ex-info "Profile picture is too large (max 300KB)" {:field "avatar"})))
         (assoc-in s1 [:profile :avatar] av))))))

(defn update-avatar [state avatar]
  (update-profile state nil avatar))

(defn payment-intent [state to amount note]
  (when-not (valid-address? to) (throw (ex-info "Invalid recipient" {:field "to"})))
  (when-not (and (number? amount) (pos? amount)) (throw (ex-info "Invalid amount" {:field "amount"})))
  (let [intent {:to to :amount amount :note (or note "") :status "disabled-no-live-funds"}]
    (update state :payment_intents conj intent)))

(defn user-datoms-json [wallet saved-ids recent-searches contributions]
  (let [e (if (valid-address? (:address wallet))
            (str "user:algo:" (:address wallet))
            "user:guest:local")
        tx (quot (System/currentTimeMillis) 1000)
        meta {:protocol "datom.world/d5" :exported_at tx}
        datoms (cond-> []
                 (seq (get-in wallet [:profile :name]))
                 (conj [e "profile/name" (get-in wallet [:profile :name]) tx meta])
                 (seq (get-in wallet [:profile :avatar]))
                 (conj [e "profile/avatar" (get-in wallet [:profile :avatar]) tx meta])
                 (:address wallet)
                 (conj [e "wallet/algorand" (:address wallet) tx meta])
                 (seq saved-ids)
                 (conj [e "user/saved_places" (vec saved-ids) tx meta])
                 (seq recent-searches)
                 (conj [e "user/recent_searches" (vec recent-searches) tx meta])
                 (seq contributions)
                 (conj [e "user/contributions" (vec contributions) tx meta]))]
    (json/write-str {:protocol "datom.world/d5" :version 1 :entity e :datoms datoms})))

(defn load-store [dir]
  (let [f (io/file dir "wallet.edn")]
    (if (.exists f) (edn/read-string (slurp f :encoding "UTF-8")) initial)))

(defn persist! [dir state]
  (let [d (io/file dir)]
    (.mkdirs d)
    (spit (io/file d "wallet.edn") (pr-str state) :encoding "UTF-8")
    state))
