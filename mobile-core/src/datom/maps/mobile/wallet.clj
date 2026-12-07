(ns datom.maps.mobile.wallet
  (:require [clojure.edn :as edn] [clojure.java.io :as io] [clojure.string :as str]))
(def initial {:mode "guest" :address nil :profile {:name ""} :session nil :payment_intents []})
(defn valid-address? [s] (and (string? s) (boolean (re-matches #"[A-Z2-7]{58}" s))))
(defn connect [state address]
  (if (valid-address? address) (assoc state :mode "connected" :address address :session {:connected true})
      (throw (ex-info "Invalid Algorand address" {:field "address"}))))
(defn update-profile [state name]
  (when-not (and (string? name) (<= (count name) 100)) (throw (ex-info "Invalid profile name" {:field "name"})))
  (assoc-in state [:profile :name] (str/trim name)))
(defn payment-intent [state to amount note]
  (when-not (valid-address? to) (throw (ex-info "Invalid recipient" {:field "to"})))
  (when-not (and (number? amount) (pos? amount)) (throw (ex-info "Invalid amount" {:field "amount"})))
  (let [intent {:to to :amount amount :note (or note "") :status "disabled-no-live-funds"}]
    (update state :payment_intents conj intent)))
(defn load-store [dir]
  (let [f (io/file dir "wallet.edn")] (if (.exists f) (edn/read-string (slurp f :encoding "UTF-8")) initial)))
(defn persist! [dir state] (let [d (io/file dir)] (.mkdirs d) (spit (io/file d "wallet.edn") (pr-str state) :encoding "UTF-8") state))
