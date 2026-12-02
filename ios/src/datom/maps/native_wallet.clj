(ns datom.maps.native-wallet
  (:require [clojure.data.json :as json]
            [clojure.string :as str]
            [datom.maps.wallet-policy :as policy]
            [jolt.ffi :as ffi]))

(defn initial [] {:phase :closed :serial 0})
(defn- text? [s] (and (string? s) (not (str/blank? s))))
(defn- token? [s] (and (string? s) (re-matches #"[A-Za-z0-9_-]{43}" s)))
(defn- address! [checksum s] (policy/address-public-key checksum s) s)
(defn- effect [s phase kind args]
  (let [id (inc (:serial s))]
    (assoc s :phase phase :serial id :pending id :message nil
           :effect (merge {:kind kind :id id} args))))
(defn- http [s phase method path body auth?]
  (effect s phase :http (cond-> {:method method :path path}
                         body (assoc :body body)
                         auth? (assoc :bearer (:token s)))))
(defn- signed-out [s message clear?]
  (cond-> (assoc (select-keys s [:origin :signing :serial]) :phase :signed-out :message message)
    clear? (assoc :effect {:kind :clear-token})))
(defn- failure [s message]
  (if (and (:profile s) (:token s))
    (assoc (dissoc s :review :build) :phase :ready :message message)
    (signed-out s message false)))
(defn- response [s status body checksum]
  (let [s (dissoc s :pending)
        phase (:phase s)]
    (cond
      (= phase :broadcasting)
      (let [expected (get-in s [:build :txid])]
        (cond
          (and (= status 200) (= expected (get body "txid")))
          (assoc (dissoc s :review :build) :phase :ready :receipt expected :message "Payment submitted (not yet confirmed on chain).")
          (= status 401) (signed-out s "Session expired before payment could be submitted." true)
          :else (assoc (dissoc s :review :build) :phase :uncertain :receipt expected
                       :message "Payment submission could not be verified. Check this transaction ID before sending again.")))
      (and (= status 401) (:token s))
      (signed-out s (if (= phase :logging-out) "Signed out." "Session expired. Sign in again.") true)
      (not= status 200)
      (cond
        (= phase :restoring) (assoc s :phase :restore-failed :message "Could not check the saved session. Try again.")
        (= phase :logging-out) (assoc s :phase (:return-phase s) :message "Could not sign out. Try again.")
        :else (failure s "Wallet request failed."))
      :else
      (let [{:strs [address name challenge message token unsigned txid to amount]} body]
        (case phase
          :challenge
          (if (and (string? challenge) (re-matches #"[0-9a-f]{64}" challenge)
                   (= message (str "Sign in to datom.maps as " (:paired s) "\nOrigin: " (:origin s) "\n\n" challenge)))
            (effect (assoc s :challenge challenge) :signing-auth :sign-auth {:address (:paired s) :message message})
            (failure s "Invalid sign-in challenge."))
          :verifying
          (if (and (= address (:paired s)) (token? token))
            (effect (assoc s :token token) :saving-token :save-token {:bearer token})
            (failure s "Invalid sign-in response."))
          (:restoring :updating)
          (if (and (string? name) (or (nil? (:paired s)) (= address (:paired s)))
                   (or (nil? (:address s)) (= address (:address s))))
            (do (address! checksum address)
                (assoc (dissoc s :paired :challenge) :address address :profile {:name name} :phase :ready))
            (failure s "Invalid wallet profile response."))
          :account (if (and (= address (:address s)) (number? (get body "balance"))
                            (vector? (get body "transactions")))
                     (assoc s :phase :ready :account (select-keys body ["balance" "transactions" "warnings"]))
                     (failure s "Invalid wallet account response."))
          :logging-out (signed-out s "Signed out." true)
          :building
          (if (and (text? unsigned) (text? txid) (= to (get-in s [:review :to]))
                   (= (policy/micro-from-algo amount) (get-in s [:review :micro])))
            (effect (assoc s :build {:txid txid}) :signing-payment :sign-payment
                    {:unsigned unsigned :txid txid :address (:address s) :review (:review s)})
            (failure s "Payment builder did not match the review."))
          s)))))

(defn step [s event data checksum]
  (let [s (dissoc s :effect)
        phase (:phase s)
        current? (and (:pending s) (= (:pending s) (get data "id")))
        result (get data "body")]
    (try
      (case event
        "open" (let [origin (get data "origin") token (get data "token")
                     base {:serial (:serial s) :origin origin :signing (true? (get data "signing"))}]
                 (cond
                   (not (text? origin)) (assoc base :phase :unavailable :message "Wallet requires a configured HTTPS API origin.")
                   (text? (get data "storageError")) (assoc base :phase :unavailable :message "Could not read the saved wallet session.")
                   (token? token) (http (assoc base :token token) :restoring "GET" "/v1/me" nil true)
                   :else (signed-out base nil (some? token))))
        "close" (assoc (initial) :serial (:serial s))
        "clear-failed" (if (= :signed-out phase)
                         (assoc s :message "Could not remove the saved session from Keychain.") s)
        "retry" (if (= :restore-failed phase) (http s :restoring "GET" "/v1/me" nil true) s)
        "connect" (if (= :signed-out phase)
                     (if (:signing s) (effect s :pairing :pair {})
                       (assoc s :message "Pera pairing and signing are not available in this build.")) s)
        "profile" (if (= :ready phase)
                     (http s :updating "PATCH" "/v1/me" {:name (policy/profile-name {:name (get data "name")})} true) s)
        "account" (if (contains? #{:ready :uncertain} phase)
                     (http (assoc s :return-phase phase) :account "GET" "/v1/wallet/account" nil true) s)
        "logout" (if (contains? #{:ready :uncertain :restore-failed} phase)
                    (http (assoc s :return-phase phase) :logging-out "POST" "/v1/logout" nil true) s)
        "review" (if (= :ready phase)
                     (assoc (dissoc s :receipt) :phase :review :message nil
                            :review (assoc (policy/payment-input checksum (get data "to") (get data "amount") (get data "note"))
                                           :amount (get data "amount"))) s)
        "cancel" (if (= :review phase) (assoc (dissoc s :review) :phase :ready :message nil) s)
        "confirm" (if (= :review phase)
                      (if (:signing s)
                        (http s :building "POST" "/v1/wallet/build-payment" (select-keys (:review s) [:to :amount :note]) true)
                        (assoc s :message "Signing unavailable; no payment was sent.")) s)
        "response" (if current?
                     (let [next (response s (get data "status") result checksum)]
                       (if (and (= :account phase) (= :uncertain (:return-phase s)) (= :ready (:phase next)))
                         (assoc next :phase :uncertain :message "Check the transaction ID before sending again.") next)) s)
        "transport" (if current?
                      (if-not (true? (get data "ok"))
                        (failure (dissoc s :pending) (case phase
                                                      :saving-token "Could not securely save the session."
                                                      "Wallet operation cancelled or unavailable. Nothing was submitted."))
                        (case phase
                          :pairing (let [address (address! checksum (get result "address"))]
                                     (http (assoc s :paired address) :challenge "POST" "/v1/auth/algorand/challenge" {:address address} false))
                          :signing-auth (let [sig (get result "signature")]
                                          (if (and (string? sig) (re-matches #"[A-Za-z0-9+/]{86}==" sig))
                                            (http s :verifying "POST" "/v1/auth/algorand/verify"
                                                  {:address (:paired s) :challenge (:challenge s) :signature sig} false)
                                            (failure (dissoc s :pending) "Invalid wallet signature.")))
                          :saving-token (http s :restoring "GET" "/v1/me" nil true)
                          :signing-payment (let [signed (get result "signed")]
                                             (if (and (true? (get result "matchesReview")) (text? signed)
                                                      (= (get result "txid") (get-in s [:build :txid])))
                                               (http s :broadcasting "POST" "/v1/wallet/broadcast" {:signed signed} true)
                                               (failure (dissoc s :pending) "Signed payment did not match the review.")))
                          s)) s)
        s)
      (catch Exception e
        (let [message (if (contains? #{"profile" "review"} event) (ex-message e) "Invalid wallet response.")]
          (if (contains? #{"profile" "review"} event) (assoc s :message message)
            (failure (dissoc s :pending) message)))))))

(defn view [s]
  {:phase (name (:phase s)) :message (:message s) :address (:address s)
   :profile (get-in s [:profile :name]) :account (:account s) :receipt (:receipt s)
   :review (when-let [r (:review s)] (assoc (select-keys r [:to :note :amount]) :micro (str (:micro r))))
   :canSign (:signing s)})

(ffi/defcfn set-handler "datom_maps_set_wallet_handler" [:pointer] :void)
(ffi/defcfn send-view "datom_maps_wallet_view" [:string] :void)
(ffi/defcfn checksum-hex "datom_maps_wallet_checksum" [:string] :string)

(defn- checksum [bytes]
  (let [hex (checksum-hex (apply str (map #(format "%02x" %) bytes)))]
    (when (and (string? hex) (= 8 (count hex)))
      (mapv (fn [i]
              (+ (* 16 (str/index-of "0123456789abcdef" (subs hex i (inc i))))
                 (str/index-of "0123456789abcdef" (subs hex (inc i) (+ i 2)))))
            [0 2 4 6]))))

(defn install! []
  (let [state (atom (initial))]
    (set-handler
      (ffi/foreign-callable
        (fn [event payload]
          (try
            (let [next (swap! state step event (json/read-str payload) checksum)]
              (send-view (json/write-str {:view (view next) :effect (:effect next)})))
            (catch Exception _
              (send-view "{\"view\":{\"phase\":\"unavailable\",\"message\":\"Wallet could not be processed.\"}}"))))
        [:string :string] :void))))
