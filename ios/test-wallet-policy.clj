(require '[clojure.test :refer [deftest is run-tests]])
(require '[datom.maps.wallet-policy :as wallet])

(def known-address "I3345FUQQ2GRBHFZQPLYQQX5HJMMRZMABCHRLWV6RCJYC6OO4MOLEUBEGU")
;; From the oracle's Base32 decode and SHA-512/256 of the decoded public key.
(def known-key [70 247 206 150 144 134 141 16 156 185 131 215 136 66 253 58
                88 200 229 128 8 143 21 218 190 136 147 129 121 206 227 28])
(defn known-checksum [key]
  (when (= known-key key) [178 80 36 53]))

(deftest address-validation
  (is (= known-key (wallet/address-public-key known-checksum known-address)))
  (doseq [bad [nil "bad" (str known-address "=")
               (str (subs known-address 0 57) "V") ; noncanonical padding bits
               (str (subs known-address 0 57) "Q")]] ; different checksum
    (is (= {:status 400} (try (wallet/address-public-key known-checksum bad)
                              (catch Exception e (ex-data e)))))))

(defn rejected [f]
  (try (f) nil (catch Exception e (ex-message e))))

(deftest payment-inputs
  (doseq [[x expected] [["1" 1000000] [0.5 500000] ["1.234567" 1234567]
                        [" +.25 " 250000] ["1_0e-6" 10] ["0008" 8000000]
                        ["0.0000025" 2] ["0.0000035" 4]
                        ["10000000000000" 10000000000000000000N]]]
    (is (= expected (wallet/micro-from-algo x))))
  (doseq [[x message] [[true "Invalid amount"] [nil "Invalid amount"] ["abc" "Invalid amount"]
                       ["0" "Amount must be positive"] [-1 "Amount must be positive"]
                       ["0.0000005" "Amount is too small"] ["1e99" "Amount is too large"]]]
    (is (= message (rejected #(wallet/micro-from-algo x)))))
  (is (= {:to known-address :micro 2 :note "é"}
         (wallet/payment-input known-checksum known-address "0.0000025" "é")))
  (is (= "Invalid recipient" (rejected #(wallet/payment-input known-checksum nil 1 nil))))
  (is (= "Invalid note" (rejected #(wallet/payment-input known-checksum known-address 1 5))))
  (let [note (apply str (repeat 250 "🙂"))]
    (is (= note (:note (wallet/payment-input known-checksum known-address 1 note))))
    (is (= "Note is too long" (rejected #(wallet/payment-input known-checksum known-address 1 (str note "x")))))))

(deftest wallet-profile
  (is (= "東京 🙂" (wallet/profile-name {:name "\u3000東京 🙂\u00a0"})))
  (is (= "" (wallet/profile-name {:name " \n\t "})))
  (is (= (apply str (repeat 100 "🙂")) (wallet/profile-name {:name (apply str (repeat 100 "🙂"))})))
  (doseq [data [nil {} {:name nil} {:name "Ada" :role "admin"} {:name (str " " (apply str (repeat 100 "🙂")))}]]
    (is (= "Invalid profile" (rejected #(wallet/profile-name data))))))

(deftest account-projection
  (let [iso (fn [seconds] (when (= 0 seconds) "1970-01-01T00:00:00Z"))
        raw [{"id" "p" "tx-type" "pay" "sender" known-address "round-time" "0"
              "payment-transaction" {"amount" 1234567 "receiver" "pay-to"}}
             {"id" "a" "tx-type" "axfer" "round-time" "invalid"
              "asset-transfer-transaction" {"amount" 42 "receiver" "asset-to"}}
             {"id" "u" "tx-type" ""}]
        projected [{:id "p" :type "pay" :amount 1.234567 :sender known-address
                    :receiver "pay-to" :timestamp_iso "1970-01-01T00:00:00Z"}
                   {:id "a" :type "axfer" :amount 0.0 :sender nil :receiver "asset-to" :timestamp_iso nil}
                   {:id "u" :type "unknown" :amount 0.0 :sender nil :receiver nil :timestamp_iso nil}]]
    (is (= {:address known-address :balance 2.5 :transactions projected}
           (wallet/project-account iso known-address {:data {"amount" 2500000}}
                                   {:data {"transactions" raw}})))
    (is (= {:address known-address :balance 0.0 :transactions []}
           (wallet/project-account iso known-address {:data {"amount" "bad"}} {:data {}})))
    (is (= {:address known-address :balance 0.0 :transactions projected :warnings ["balance: timeout"]}
           (wallet/project-account iso known-address {:error "timeout"} {:data {"transactions" raw}})))
    ;; The oracle fails if there is any upstream error and no usable transactions.
    (is (= "transactions: unavailable"
           (rejected #(wallet/project-account iso known-address {:data {"amount" 1}} {:error "unavailable"}))))
    (is (= "balance: timeout; transactions: unavailable"
           (rejected #(wallet/project-account iso known-address {:error "timeout"} {:error "unavailable"}))))))

(let [{:keys [fail error]} (run-tests)]
  (when (pos? (+ fail error)) (throw (ex-info "Wallet policy tests failed" {}))))
